package tech.seexun.jknow.web.knowledge.import_;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.IntConsumer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.extract.ExtractLib;
import tech.seexun.jknow.store.GraphWriteService;
import tech.seexun.jknow.store.LedgerReplayService;
import tech.seexun.jknow.store.Names;
import tech.seexun.jknow.store.NamesService;
import tech.seexun.jknow.store.temporal.TemporalService;
import tech.seexun.jknow.store.temporal.Validity;
import tech.seexun.jknow.store.temporal.WorldTime;
import tech.seexun.jknow.web.knowledge.export.RdfLiterals;
import tech.seexun.jknow.web.knowledge.import_.ImportOntology.Clazz;
import tech.seexun.jknow.web.knowledge.import_.ImportOntology.Prop;
import tech.seexun.jknow.web.knowledge.import_.ImportOntology.Snapshot;
import tech.seexun.jknow.web.knowledge.import_.ImportPlanner.PropertyShape;
import tech.seexun.jknow.web.knowledge.import_.ImportPlanner.Vocabulary;
import tech.seexun.jknow.web.knowledge.import_.InstanceProjector.Instance;
import tech.seexun.jknow.web.knowledge.import_.InstanceProjector.InstanceFact;
import tech.seexun.jknow.web.knowledge.import_.InstanceProjector.Literal;
import tech.seexun.jknow.web.knowledge.import_.InstanceProjector.Projection;
import tech.seexun.jknow.web.knowledge.import_.InstanceProjector.SameAs;
import tech.seexun.jknow.web.knowledge.import_.InstanceProjector.Statement;

/**
 * 实例数据对本体、对库里已有的东西算出去向（计划），并落库。预览与落库走同一个计划。
 *
 * <p><b>身份按 IRI</b>：{@code entities.iri} 认出同一个实体——第一次建，再导更新。名字不是
 * 身份（0001 P0 的两个张伟）：文件里的实体与库里已有的同名实体并存，预览里报数，合并
 * 由人做。
 *
 * <p><b>{@code owl:sameAs} 并身份</b>（原系统没有，从前这条三元组按未知谓词丢掉）：文件里用
 * {@code owl:sameAs} 连起来的一组 IRI 是一个实体——主 IRI 取文件里最早出现的，其余的落成它的
 * 别名（{@code entity_iri_aliases}），按 IRI 认实体时别名一起查；组里的类型、名字并在一起，
 * 事实的主宾都指到它。一组撞上库里几个<b>不同</b>的实体时自动合并：最早创建的留下，其余在
 * 数据落完之后并进去（{@link RdfImportService}，走 {@code ResolutionService.mergeEntities}，
 * 审核页可撤销）。预览里报「同一身份几组」「将合并几对」。
 *
 * <p><b>本体怎么卡</b>：落库前把不可能对的挡掉并报出来；要人判断的照现有规矩进审核。
 * <ul>
 *   <li>谓词不在本体里 → 那条事实不导（本体是事实的谓词表，没有谓词的行只能是带原文
 *       的开放陈述，文件没有原文）；</li>
 *   <li>宾语形状不对（关系给了字面量、属性给了 IRI、宾语是词表里的概念）→ 不导；</li>
 *   <li>字面量不合属性的数据类型 → 不导；</li>
 *   <li>类不在本体里 → 实体照建、不带类型，文件说的那个类记成它的类别词（对齐从类别词
 *       出发，类进了本体会被归上去）；</li>
 *   <li>定义域/值域不符 → 照导，落完跑公理检查进审核（与库里其它事实同一待遇）。</li>
 * </ul>
 *
 * <p>事实走现有的落库闸门（{@link GraphWriteService#insertOnTx}）：同一断言已有活行就并进去，
 * 不绕开去重与时态归并。导入的行 {@code import_id} 记来源；类型记成人工来源，自动归类
 * 不改它。
 *
 * <p><b>具体化语句按账本回放</b>（与原系统的偏离——原系统把 rdf:Statement 整体跳过，导回来的
 * 只剩此刻的边）：系统自己的导出把有效区间、置信度、记录与撤销时间、订正链、限定词挂在
 * rdf:Statement 上（{@code RdfEmitter.emitFact}）。这些语句不走写入闸门——闸门是「新观察
 * 到来」的语义（并区间、闭合旧行），拿来重放历史会随文件里的顺序而变——原样写回账本，
 * 也不参与时间线对账。出处导不回（导出里是三份平行清单，没有分块 id），如实报数。
 * <ul>
 *   <li>重导不重复：IRI 是本库铸的且那一行还在 → 已存在；行不在 → 沿用原 id 写回。
 *       别的库的 IRI：现行语句按「同主谓宾的现行行」判重，已撤销的按
 *       （主, 谓, 宾, 记录时间）判重；</li>
 *   <li>实体同理：本库铸的实体 IRI 且实体还在 → 就是它，并把 IRI 记到 {@code entities.iri}
 *       （同库恢复不再把每个实体复制一遍）；</li>
 *   <li>派生语句不回放：落完重新推导（断言优先于派生，0002）。</li>
 * </ul>
 *
 * <p><b>名字按语言</b>：指定了语言（{@code name_lang}）就先取那种语言的标签，其次无语言
 * 标记的，最后文件里第一个；不指定还是文件里第一个非空的标签（原系统的做法）。别的标签
 * 进别名。
 */
@Component
public class EntityImportPlanner {

    /** 落库时一批一个事务：批太长占着行锁，批太短白费提交。 */
    static final int CHUNK = 2_000;

    /** 未导入清单在界面里最多列这么多条（计数是全的）。 */
    private static final int LIST_LIMIT = 50;

    private static final String INTEGER = "[+-]?\\d+";
    private static final String DECIMAL = "[+-]?(\\d+\\.\\d*|\\.\\d+|\\d+)([eE][+-]?\\d+)?";

    private static final String XSD = "http://www.w3.org/2001/XMLSchema#";

    private final JdbcTemplate jdbc;
    private final GraphWriteService writes;
    private final NamesService names;
    private final TemporalService temporal;
    private final LedgerReplayService replay;
    private final TransactionTemplate tx;

    public EntityImportPlanner(JdbcTemplate jdbc, GraphWriteService writes, NamesService names,
                               TemporalService temporal, LedgerReplayService replay,
                               PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.writes = writes;
        this.names = names;
        this.temporal = temporal;
        this.replay = replay;
        this.tx = new TransactionTemplate(txManager);
    }

    // ---- 本体与库里的现状 ----

    /**
     * 库里带这个 IRI 的实体：主 IRI 或别名，合并链已走到存活的那一个。
     * {@code createdAt}：一组身份撞上几个实体时，最早创建的留下；{@code iri}：它的主 IRI（没有为 null）。
     */
    record Existing(UUID id, UUID typeId, String name, OffsetDateTime createdAt, String iri) {
    }

    private Map<String, Existing> loadExisting(UUID kbId) {
        // IRI → 带着它的实体：主 IRI 与别名同等对待
        Map<String, UUID> holder = new HashMap<>();
        jdbc.query("SELECT iri, id FROM entities WHERE kb_id = ? AND iri IS NOT NULL "
                        + "UNION ALL SELECT iri, entity_id FROM entity_iri_aliases WHERE kb_id = ?",
                (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                        holder.put(rs.getString(1), rs.getObject(2, UUID.class)), kbId, kbId);
        // 合并链：先全取出来再在内存里走——链上每一环都可能是被合并的那一个
        Map<UUID, UUID> merged = new HashMap<>();
        jdbc.query("SELECT id, merged_into FROM entities WHERE kb_id = ? AND merged_into IS NOT NULL",
                (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                        merged.put(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)), kbId);
        Map<UUID, Existing> rows = new HashMap<>();
        jdbc.query(con -> {
            java.sql.PreparedStatement ps = con.prepareStatement(
                    "SELECT id, type_id, canonical_name, created_at, iri FROM entities "
                            + "WHERE id = ANY(?::uuid[])");
            ps.setArray(1, con.createArrayOf("uuid", holder.values().toArray(new UUID[0])));
            return ps;
        }, (org.springframework.jdbc.core.RowCallbackHandler) rs -> rows.put(
                rs.getObject("id", UUID.class),
                new Existing(rs.getObject("id", UUID.class), rs.getObject("type_id", UUID.class),
                        rs.getString("canonical_name"),
                        rs.getObject("created_at", OffsetDateTime.class), rs.getString("iri"))));
        Map<String, Existing> out = new HashMap<>();
        holder.forEach((iri, id) -> out.put(iri, rows.get(survivorOf(id, merged))));
        return out;
    }

    /** 沿合并链走到活着的那个实体（别名不随合并搬动，靠走链解析）。 */
    private static UUID survivorOf(UUID id, Map<UUID, UUID> merged) {
        Set<UUID> seen = new HashSet<>();
        while (merged.containsKey(id) && seen.add(id)) {
            id = merged.get(id);
        }
        return id;
    }

    /** 一次将执行的合并：{@code merged} 并进 {@code survivor}（库里最早创建的那个）。 */
    public record MergeOp(Existing merged, Existing survivor) {
    }

    /** 落库时记的一条别名：{@code iri} 指到身份 {@code key}（计划里的键）的那个实体。 */
    record AliasOp(String iri, String key) {
    }

    // ---- 计划 ----

    /**
     * 一个实体的去向：新建（{@code existing} 为空）或更新已有的那一个。{@code key} 是它在
     * 这份计划里的身份（事实的主语、宾语按它指过来）：RDF 导入是 IRI，表格导入是自己编的键。
     * {@code iri} 是新建时记到 {@code entities.iri} 的外部身份（并了组的取组里第一个还没在库里
     * 落下身份的 IRI）；已有的实体不因为它改主 IRI。
     * {@code ownIri}：IRI 是本库铸的、靠反解认出的已有实体——它的 {@code entities.iri} 还空着，
     * 落库时补上。
     */
    record EntityOp(String key, String iri, Existing existing, String name, List<String> extraNames,
                    UUID typeId, String specificType, UUID previousTypeId, boolean ownIri) {

        boolean create() {
            return existing == null;
        }

        /** 落库之后的类型（签名检查用）。 */
        UUID effectiveType() {
            return typeId != null ? typeId : existing == null ? null : existing.typeId();
        }
    }

    /**
     * 一条事实：主语、宾语是计划里实体的 {@link EntityOp#key()}（新建的实体落库时才拿到 id），
     * 谓词与值已对好本体。{@code ledger} 非空 = 它来自一条具体化语句，带着账本字段原样回放；
     * 为空 = 普通事实，走写入闸门，当作此刻的观察。
     */
    record FactOp(String subject, Prop prop, String object, JsonNode value,
                  Validity validity, Ledger ledger) {
    }

    /**
     * 一条语句带的账本字段。{@code iri}：语句自己的 IRI（订正链靠它对上另一条语句）。
     * {@code validity}：语句上的有效区间（没写就是字面量自带的起点）。{@code ownId}：语句 IRI
     * 是本库铸的时反解出的事实 id（那一行还在就是已存在；不在就沿用它的 id 写回）。
     * {@code supersedesIri}：订正链指向的那条语句。
     */
    record Ledger(String iri, Validity validity, OffsetDateTime recordedAt,
                  OffsetDateTime invalidatedAt, float confidence, boolean implied, UUID ownId,
                  String supersedesIri, List<QualifierOp> qualifiers) {

        boolean retracted() {
            return invalidatedAt != null;
        }
    }

    /** 语句上的一条限定词：限定关系已对上本体，宾语是文件里的实体 IRI 或值。 */
    record QualifierOp(UUID qualifierTypeId, String objectIri, JsonNode value) {
    }

    /** 计划。计数的键就是界面读的键（见 {@link #toJson}）。 */
    public static final class Plan {
        long created;
        long updated;
        long sameName;
        long untyped;
        long namesFromIri;
        long signatureBreaks;
        long extraTypes;
        long statementsLive;
        long statementsRetracted;
        long statementsExisting;
        long evidenceNotRestored;
        long qualifiersUnknown;
        Map<String, Integer> labelLanguages = Map.of();
        String nameLang;
        final Map<String, Long> skipped = new TreeMap<>();
        final Map<String, Integer> unknownClasses = new TreeMap<>();
        final Map<String, Integer> unknownPredicates = new TreeMap<>();
        final Map<String, Integer> datatypeMismatches = new TreeMap<>();
        final List<EntityOp> entityOps = new ArrayList<>();
        final List<FactOp> factOps = new ArrayList<>();
        /** 只被事实指到、这次不写的已有实体（表格导入里连上的库内宾语）：计划里的键 → 实体 id。 */
        final Map<String, UUID> knownIds = new HashMap<>();
        /** owl:sameAs 并成一个实体的身份数。 */
        long identityGroups;
        /** 撞上库里几个不同实体的身份：落完数据要合并的对。 */
        final List<MergeOp> merges = new ArrayList<>();
        /** 库里还没落下身份的 IRI：落库时记成它那个实体的别名。 */
        final List<AliasOp> aliases = new ArrayList<>();
        /** 并了组的身份：组里每个 IRI → 组的主 IRI（事实的主宾、限定词按它找到那一个实体）。 */
        final Map<String, String> identityOf = new HashMap<>();

        public long entities() {
            return entityOps.size();
        }

        public long facts() {
            return factOps.size() + skipped.values().stream().mapToLong(Long::longValue).sum();
        }

        public long factsSkipped() {
            return skipped.values().stream().mapToLong(Long::longValue).sum();
        }

        /** 数据落完之后要合并的对（{@code owl:sameAs} 撞上库里几个不同的实体）。 */
        public List<MergeOp> merges() {
            return List.copyOf(merges);
        }

        /** 要落库的条数（实体 + 事实）：进度的分母。 */
        public int opCount() {
            return entityOps.size() + factOps.size();
        }

        /** 预览用的那一份（落库前的事实数不带「新增 / 已存在」的拆分——那要跑了闸门才知道）。 */
        public ObjectNode toJson() {
            ObjectNode n = JsonNodeFactory.instance.objectNode();
            n.put("entities", entities());
            n.put("entities_created", created);
            n.put("entities_updated", updated);
            n.put("same_name", sameName);
            n.put("untyped", untyped);
            n.put("names_from_iri", namesFromIri);
            n.put("facts", facts());
            n.put("signature_breaks", signatureBreaks);
            n.put("extra_types", extraTypes);
            ObjectNode sk = n.putObject("skipped");
            skipped.forEach(sk::put);
            // 具体化语句：现行 / 已撤销 / 库里已有（只认得出本库铸的 IRI 那一部分）
            ObjectNode st = n.putObject("statements");
            st.put("live", statementsLive);
            st.put("retracted", statementsRetracted);
            st.put("existing", statementsExisting);
            n.put("evidence_not_restored", evidenceNotRestored);
            n.put("qualifiers_unknown", qualifiersUnknown);
            n.put("identity_groups", identityGroups);
            // 将合并的对（被并方, 存活方），按名字；自动合并是重操作，导入前要看得见是哪几个
            ArrayNode merges = n.putArray("merges");
            this.merges.stream().limit(LIST_LIMIT)
                    .forEach(m -> merges.addArray().add(m.merged().name()).add(m.survivor().name()));
            if (nameLang != null) {
                n.put("name_lang", nameLang);
            }
            var langs = n.putArray("label_languages");
            labelLanguages.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue(
                            java.util.Comparator.reverseOrder()).thenComparing(Map.Entry.comparingByKey()))
                    .forEach(e -> langs.addArray().add(e.getKey()).add(e.getValue()));
            putList(n, "unknown_classes", unknownClasses);
            putList(n, "unknown_predicates", unknownPredicates);
            putList(n, "datatype_mismatches", datatypeMismatches);
            return n;
        }

        private static void putList(ObjectNode n, String field, Map<String, Integer> source) {
            var arr = n.putArray(field);
            source.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue(
                    java.util.Comparator.reverseOrder()).thenComparing(Map.Entry.comparingByKey()))
                    .limit(LIST_LIMIT)
                    .forEach(e -> arr.addArray().add(e.getKey()).add(e.getValue()));
        }
    }

    /** 不指定语言：取文件里第一个非空的标签（建库装本体包、测试走这里）。 */
    public Plan plan(UUID kbId, Projection proj, Vocabulary overlay) {
        return plan(kbId, proj, overlay, null);
    }

    /**
     * 对本体算计划，不写任何东西。{@code overlay} 是同一文件里的词表落库之后会多出来的那部分
     * （预览时本体还没落）；落库时本体已落，传空。{@code nameLang}：名字用哪种语言，可空。
     */
    public Plan plan(UUID kbId, Projection proj, Vocabulary overlay, String nameLang) {
        Snapshot onto = ImportOntology.load(jdbc, kbId);
        Map<String, Existing> existing = loadExisting(kbId);
        Plan plan = new Plan();
        plan.labelLanguages = proj.labelLanguages();
        plan.nameLang = nameLang == null || nameLang.isBlank() ? null
                : nameLang.strip().toLowerCase(java.util.Locale.ROOT);
        // 身份：owl:sameAs 并了组的一组是一个实体，认库里是谁也在这一步定下来
        List<Unit> units = units(proj, existing, recognizeOwn(kbId, existing, proj), plan);
        Map<String, EntityOp> ops = new LinkedHashMap<>();

        // 纯三元组与语句说的是同一条（导出对现行事实两样都写）：只按语句导一次，带着账本字段
        Set<String> stated = new HashSet<>();
        for (Statement st : proj.statements()) {
            if (complete(st)) {
                stated.add(factKey(st.subject(),
                        st.predicate() != null ? st.predicate() : st.proposedPredicate(),
                        st.objectIri(), st.object()));
            }
        }

        // 第一遍先判事实导不导。一个资源要是只在导不进的三元组里出现过（谓词不在本体的
        // 那条边的两头、注释里挂的网址），它就不是实体——导不进的三元组不该顺手造出实体来
        List<KeptFact> kept = new ArrayList<>();
        Set<String> inKeptFacts = new HashSet<>();
        for (InstanceFact f : proj.facts()) {
            if (stated.contains(factKey(f.subject(), f.predicate(), f.objectIri(), f.value()))) {
                continue;
            }
            KeptFact k = classify(f, onto, overlay, proj.vocabulary(), plan);
            if (k == null) {
                continue;
            }
            kept.add(new KeptFact(f, k.prop(), k.objectIri(), k.value(), k.validity(), null));
            inKeptFacts.add(f.subject());
            if (k.objectIri() != null) {
                inKeptFacts.add(k.objectIri());
            }
        }

        // 具体化语句：本库铸的事实 IRI 里哪几行还在——它们是「已存在」，同库重导不重复
        Set<UUID> ownPresent = ownFactsPresent(kbId, proj);
        for (Statement st : proj.statements()) {
            if (st.meta().derived()) {
                // 推导出来的不回放：落完重新推导
                plan.skipped.merge("derived_statement", 1L, Long::sum);
                continue;
            }
            if (!complete(st)) {
                plan.skipped.merge("incomplete_statement", 1L, Long::sum);
                continue;
            }
            // 谓词不在本体（导出只留了原话）时拿原话去对：结果仍是「谓词不在本体」，报的是那个词
            InstanceFact f = new InstanceFact(st.subject(),
                    st.predicate() != null ? st.predicate() : st.proposedPredicate(),
                    st.objectIri(), st.object());
            KeptFact k = classify(f, onto, overlay, proj.vocabulary(), plan);
            if (k == null) {
                continue;
            }
            Ledger ledger = ledgerOf(kbId, st, k, onto, plan);
            kept.add(new KeptFact(f, k.prop(), k.objectIri(), k.value(), k.validity(), ledger));
            inKeptFacts.add(f.subject());
            if (k.objectIri() != null) {
                inKeptFacts.add(k.objectIri());
            }
            if (ledger == null) {
                continue;
            }
            if (ledger.ownId() != null && ownPresent.contains(ledger.ownId())) {
                plan.statementsExisting++;
            } else if (ledger.retracted()) {
                plan.statementsRetracted++;
            } else {
                plan.statementsLive++;
            }
        }

        // 文件里的名字哪些与库里活着的实体重名（同一个身份的不算）
        Set<String> wantedNames = new HashSet<>();
        Map<String, List<String>> namesByIri = new HashMap<>();
        for (Unit u : units) {
            Instance in = u.in();
            if (!supported(u, inKeptFacts)) {
                continue;
            }
            if (u.existing() == null) {
                wantedNames.add(nameOf(u.primary(), in.iri(), plan.nameLang)
                        .toLowerCase(java.util.Locale.ROOT));
            }
            List<String> all = new ArrayList<>();
            for (InstanceProjector.Label l : in.labels()) {
                String t = l.text().strip();
                if (!t.isEmpty()) {
                    all.add(t);
                }
            }
            // SKOS 的 altLabel：别名，只当其余名字（名字事实），主名字仍从标签里取
            for (InstanceProjector.Label l : in.altLabels()) {
                String t = l.text().strip();
                if (!t.isEmpty()) {
                    all.add(t);
                }
            }
            namesByIri.put(in.iri(), all);
        }
        Set<String> takenNames = new HashSet<>();
        if (!wantedNames.isEmpty()) {
            jdbc.query("SELECT DISTINCT lower(canonical_name) FROM entities "
                            + "WHERE kb_id = ? AND merged_into IS NULL "
                            + "AND lower(canonical_name) = ANY(?::text[])",
                    rs -> {
                        takenNames.add(rs.getString(1));
                    }, kbId, wantedNames.toArray(new String[0]));
        }

        for (Unit u : units) {
            Instance in = u.in();
            if (!supported(u, inKeptFacts)) {
                continue;
            }
            Existing ex = u.existing();
            List<String> allNames = namesByIri.get(in.iri());
            // 显示名：新建的取文件里第一个标签（一个都没有就从 IRI 推）；已有的只跟它主 IRI 上的标签走，
            // 文件没给它写标签名字就不动（从前拿 IRI 推出来的名字顶上去：只加一条事实的文件会把
            // 「星辰智造」改成「acme」，真机才撞见）
            String normalizedName = ex != null && u.primary().isEmpty()
                    ? Names.normalizeName(ex.name())
                    : nameOf(u.primary(), in.iri(), plan.nameLang);
            List<String> extraNames = new ArrayList<>();
            for (String n : allNames) {
                // 同一个名字只记一次：主名字另有名字事实
                if (!Names.normalizeName(n).equals(normalizedName)
                        && !extraNames.contains(n)) {
                    extraNames.add(n);
                }
            }
            if (ex == null && u.primary().isEmpty()) {
                plan.namesFromIri++;
            }

            // 类型：对得上的里取最具体的；一个都对不上就没有类型
            List<Clazz> known = new ArrayList<>();
            String firstUnknown = null;
            for (String typeIri : in.types()) {
                Clazz c = onto.classesByIri().get(typeIri);
                if (c == null) {
                    String key = overlay == null ? null : overlay.classKeys().get(typeIri);
                    c = key == null ? null : new Clazz(null, key, typeIri);
                }
                if (c == null) {
                    plan.unknownClasses.merge(typeIri, 1, Integer::sum);
                    if (firstUnknown == null) {
                        firstUnknown = iriName(typeIri);
                    }
                } else if (!known.contains(c)) {
                    known.add(c);
                }
            }
            Clazz chosen = null;
            for (Clazz c : known) {
                boolean covered = false;
                for (Clazz other : known) {
                    if (other != c && descends(other, c, onto, overlay)) {
                        covered = true;
                        break;
                    }
                }
                if (!covered) {
                    if (chosen == null) {
                        chosen = c;
                    } else {
                        // 互不相干的多个类型：库只存一个，取文件里先出现的
                        plan.extraTypes++;
                    }
                }
            }
            UUID typeId = chosen == null ? null : chosen.id();
            UUID previous = ex == null ? null : ex.typeId();
            // 再导入时文件里的类对不上：不动已有的类型（不把判好的类抹掉）
            String specificType = chosen == null && firstUnknown != null
                    ? firstUnknown.substring(0, Math.min(80, firstUnknown.length())) : null;
            // 「无类型」说的是落库之后没有类型：只被事实指到、文件没重写类型的已有实体带着库里的类型，
            // 不算（它们从前整组被跳过，不计这个数；现在算进实体数了，不能顺带报成无类型）
            if (chosen == null && (ex == null || ex.typeId() == null)) {
                plan.untyped++;
            }
            if (ex == null) {
                plan.created++;
                if (takenNames.contains(normalizedName.toLowerCase(java.util.Locale.ROOT))) {
                    plan.sameName++;
                }
            } else {
                plan.updated++;
            }
            // 主 IRI。新建的实体、靠本库铸的 IRI 认出来的实体（还没有主 IRI）：取组里第一个还没在
            // 库里落下身份的 IRI，一个都没有就取认出它的那个；其余没落下身份的 IRI 记成别名。
            // 已有的实体自己的主 IRI 不动
            String main = null;
            if (ex == null || u.own() != null) {
                main = u.unstored().isEmpty() ? u.own() : u.unstored().get(0);
            }
            boolean ownIri = u.own() != null;
            EntityOp op = new EntityOp(in.iri(), main == null ? in.iri() : main, ex, normalizedName,
                    List.copyOf(extraNames), typeId, specificType, previous, ownIri);
            ops.put(in.iri(), op);
            plan.entityOps.add(op);
            for (String iri : u.iris()) {
                // 组里的 IRI 都指到这一个：事实的主宾、限定词按文件里的 IRI 来找
                ops.put(iri, op);
                plan.identityOf.put(iri, in.iri());
            }
            for (String iri : u.unstored()) {
                if (!iri.equals(main)) {
                    plan.aliases.add(new AliasOp(iri, in.iri()));
                }
            }
            if (u.iris().size() > 1) {
                plan.identityGroups++;
            }
        }

        for (KeptFact k : kept) {
            Prop prop = k.prop();
            EntityOp subject = ops.get(k.fact().subject());
            EntityOp object = k.objectIri() == null ? null : ops.get(k.objectIri());
            // 签名（定义域/值域）只报数不挡：是数据错还是本体错要人判，落完进审核
            UUID subjectType = subject.effectiveType();
            if (!prop.domains().isEmpty() && subjectType != null
                    && !under(subjectType, prop.domains(), onto)) {
                plan.signatureBreaks++;
            } else if (object != null && !prop.ranges().isEmpty()) {
                UUID objectType = object.effectiveType();
                if (objectType != null && !under(objectType, prop.ranges(), onto)) {
                    plan.signatureBreaks++;
                }
            }
            Ledger ledger = k.ledger();
            if (ledger != null && !ledger.qualifiers().isEmpty()) {
                // 限定词指着的实体不在这次导的实体里（只在不导的三元组里被点到过）：接不上，报数
                List<QualifierOp> keptQualifiers = new ArrayList<>();
                for (QualifierOp q : ledger.qualifiers()) {
                    if (q.objectIri() == null || ops.containsKey(q.objectIri())) {
                        keptQualifiers.add(q);
                    } else {
                        plan.qualifiersUnknown++;
                    }
                }
                ledger = new Ledger(ledger.iri(), ledger.validity(), ledger.recordedAt(),
                        ledger.invalidatedAt(), ledger.confidence(), ledger.implied(),
                        ledger.ownId(), ledger.supersedesIri(), List.copyOf(keptQualifiers));
            }
            // 语句带着区间就用语句上的；普通三元组用字面量自带的起点
            plan.factOps.add(new FactOp(k.fact().subject(), prop, k.objectIri(), k.value(),
                    ledger == null ? k.validity() : ledger.validity(), ledger));
        }
        for (Map.Entry<String, Integer> e : proj.skipped().entrySet()) {
            plan.skipped.merge(e.getKey(), e.getValue().longValue(), Long::sum);
        }
        return plan;
    }

    /** 一条会落库的事实：谓词与宾语的形状已对好本体；{@code ledger} 非空时它来自一条具体化语句。 */
    private record KeptFact(InstanceFact fact, Prop prop, String objectIri, JsonNode value,
                            Validity validity, Ledger ledger) {
    }

    /**
     * 谓词 IRI 对上本体的关系：先按 IRI；对不上再看是不是系统导出给本库自己长出来的关系铸的
     * IRI（{@code …:relation:{key}}，尾段就是 key）。内建的名字关系没有定义域，词表那一半不会
     * 替它接 IRI——不按 key 对的话，名字事实永远认不出谓词。
     */
    private static Prop propFor(String predicate, Snapshot onto) {
        Prop prop = onto.propsByIri().get(predicate);
        if (prop != null) {
            return prop;
        }
        var minted = tech.seexun.jknow.web.knowledge.export.Names.ownTerm(predicate);
        if (minted == null || !"relation".equals(minted.kind())) {
            return null;
        }
        prop = onto.propsByKey().get(minted.key());
        if (prop == null && NamesService.KNOWN_AS.equals(minted.key())) {
            // 内建的名字关系这个库还没建过（建库时不铺，第一次要时才建；预览不写库）：
            // 先给一个没有 id 的，落库前 ensureKnownAs 会建出来，那时再取 id
            prop = new Prop(null, NamesService.KNOWN_AS, predicate, true, "text", List.of(), List.of());
        }
        return prop;
    }

    /**
     * 这条事实导不导：导，就带着对好本体的形状回来；不导，记下原因、回空。谓词按 IRI 对
     * 本体——库里的，或同一文件里的词表落库之后会有的（{@code overlay}）。
     */
    private static KeptFact classify(InstanceFact f, Snapshot onto, Vocabulary overlay,
                                     Set<String> vocabulary, Plan plan) {
        Prop prop = propFor(f.predicate(), onto);
        if (prop == null && overlay != null) {
            PropertyShape s = overlay.properties().get(f.predicate());
            if (s != null) {
                prop = new Prop(null, s.key(), f.predicate(), s.attribute(), s.datatype(),
                        List.of(), List.of());
            }
        }
        if (prop == null) {
            plan.skipped.merge("unknown_predicate", 1L, Long::sum);
            plan.unknownPredicates.merge(f.predicate(), 1, Integer::sum);
            return null;
        }
        if (f.objectIri() != null) {
            if (prop.attribute()) {
                plan.skipped.merge("object_shape", 1L, Long::sum);
                return null;
            }
            // 宾语是词表里的概念（拿类当实例用）
            if (vocabulary.contains(f.objectIri())) {
                plan.skipped.merge("vocabulary_object", 1L, Long::sum);
                return null;
            }
            return new KeptFact(f, prop, f.objectIri(), null, Validity.empty(), null);
        }
        if (!prop.attribute()) {
            plan.skipped.merge("object_shape", 1L, Long::sum);
            return null;
        }
        Object[] mapped = mapLiteral(f.value(), prop.datatype());
        if (mapped == null) {
            plan.skipped.merge("datatype_mismatch", 1L, Long::sum);
            plan.datatypeMismatches.merge(f.predicate(), 1, Integer::sum);
            return null;
        }
        return new KeptFact(f, prop, null, (JsonNode) mapped[0], (Validity) mapped[1], null);
    }

    /**
     * 文件对这个身份说过什么：有名字、有类型，或者参与了一条会导的事实（并了组的，哪个成员
     * 说的都算）。三样都没有的，只是在导不进的三元组里被点到过——除非它是库里已有的实体：
     * {@code owl:sameAs} 说它就是文件里那一个，这本身就是一句话（要合并的、要记别名的都在这里）。
     */
    private static boolean supported(Unit u, Set<String> inKeptFacts) {
        if (u.existing() != null) {
            return true;
        }
        for (String iri : u.iris()) {
            if (inKeptFacts.contains(iri)) {
                return true;
            }
        }
        if (!u.in().types().isEmpty()) {
            return true;
        }
        for (InstanceProjector.Label l : u.in().labels()) {
            if (!l.text().isBlank()) {
                return true;
            }
        }
        return false;
    }

    // ---- 身份：owl:sameAs 并组 ----

    /**
     * 计划里的一个身份：当成的那个实例、指它的全部 IRI（第一个是主 IRI）、库里认出来的实体。
     * {@code own}：靠哪个成员的本库 IRI 认出了它（{@code entities.iri} 还空着）；不是为 null。
     * {@code primary}：显示名跟谁走的那些标签——新建的是文件里的全部标签，已有的只有它主 IRI
     * （或认出它的本库 IRI）身上的。
     */
    private record Unit(Instance in, List<String> iris, List<String> unstored, Existing existing,
                        String own, List<InstanceProjector.Label> primary) {
    }

    /**
     * 把文件里的实例归成身份，并对着库里认一遍。撞上几个<b>不同</b>实体的身份：最早创建的留下
     * （{@code existing}），其余记进 {@code plan.merges}——合并在数据落完之后做，这里只登记。
     * {@code unstored}：库里还没有任何实体带着的 IRI（主 IRI、别名都不是），落库时除了当主 IRI 的
     * 那个都记成别名；{@code own}：靠反解认出存活实体的本库 IRI（它的 {@code entities.iri} 还空着）。
     */
    private static List<Unit> units(Projection proj, Map<String, Existing> existing,
                                    Map<String, UUID> ownEntities, Plan plan) {
        List<Unit> out = new ArrayList<>();
        for (List<Instance> members : Identities.of(proj).members(proj)) {
            Instance in = merged(members);
            List<String> iris = members.stream().map(Instance::iri).toList();
            List<Existing> hits = new ArrayList<>();
            for (String iri : iris) {
                Existing hit = existing.get(iri);
                if (hit != null && hits.stream().noneMatch(h -> h.id().equals(hit.id()))) {
                    hits.add(hit);
                }
            }
            hits.sort(Comparator.comparing(Existing::createdAt).thenComparing(Existing::id));
            for (int i = 1; i < hits.size(); i++) {
                plan.merges.add(new MergeOp(hits.get(i), hits.get(0)));
            }
            Existing ex = hits.isEmpty() ? null : hits.get(0);
            String own = null;
            List<String> unstored = new ArrayList<>();
            for (String iri : iris) {
                if (ex != null && ex.id().equals(ownEntities.get(iri))) {
                    own = iri;
                }
                if (!existing.containsKey(iri)) {
                    unstored.add(iri);
                }
            }
            // 显示名跟谁走：新建的取文件里第一个标签；已有的只认它主 IRI（靠反解认出来的是那个本库
            // IRI）上的标签——别名上的标签是它的另一个名字（名字事实），不改显示名
            String named = ex == null ? iris.get(0)
                    : ex.iri() != null && iris.contains(ex.iri()) ? ex.iri() : own;
            List<InstanceProjector.Label> primary = ex == null ? in.labels() : labelsOf(members, named);
            out.add(new Unit(in, iris, List.copyOf(unstored), ex, own, List.copyOf(primary)));
        }
        return out;
    }

    /** 组里某个成员身上的标签；它不在组里就是空。 */
    private static List<InstanceProjector.Label> labelsOf(List<Instance> members, String iri) {
        if (iri != null) {
            for (Instance m : members) {
                if (m.iri().equals(iri)) {
                    return m.labels();
                }
            }
        }
        return List.of();
    }

    /** 一个身份当成的那个实例：组里成员的名字与类型按文件里的顺序并在一起（类型去重）。 */
    private static Instance merged(List<Instance> members) {
        List<InstanceProjector.Label> labels = new ArrayList<>();
        List<InstanceProjector.Label> altLabels = new ArrayList<>();
        Set<String> types = new LinkedHashSet<>();
        for (Instance m : members) {
            labels.addAll(m.labels());
            altLabels.addAll(m.altLabels());
            types.addAll(m.types());
        }
        return new Instance(members.get(0).iri(), List.copyOf(labels), List.copyOf(types),
                List.copyOf(altLabels));
    }

    /**
     * {@code owl:sameAs} 并出来的身份。{@code groups}：主 IRI（文件里最早出现的那个）→ 组里全部
     * 成员（文件里的顺序），只收两个成员以上的组；{@code keyOf}：组员 → 主 IRI。
     */
    private record Identities(LinkedHashMap<String, List<Instance>> groups,
                              Map<String, String> keyOf) {

        /** 并查集：一对 {@code owl:sameAs} 一条边，取连通分量——传递、对称、成环都对。 */
        static Identities of(Projection proj) {
            LinkedHashMap<String, List<Instance>> groups = new LinkedHashMap<>();
            Map<String, String> keyOf = new HashMap<>();
            List<Instance> all = proj.instances();
            if (!proj.sameAs().isEmpty()) {
                Map<String, Integer> index = new HashMap<>();
                for (int i = 0; i < all.size(); i++) {
                    index.put(all.get(i).iri(), i);
                }
                int[] parent = new int[all.size()];
                for (int i = 0; i < parent.length; i++) {
                    parent[i] = i;
                }
                for (SameAs p : proj.sameAs()) {
                    union(parent, index.get(p.subject()), index.get(p.object()));
                }
                // 按文件里的顺序过一遍：一组在它第一个成员出现的地方成形，成员也是文件里的顺序
                Map<Integer, List<Instance>> byRoot = new LinkedHashMap<>();
                for (int i = 0; i < all.size(); i++) {
                    byRoot.computeIfAbsent(find(parent, i), k -> new ArrayList<>()).add(all.get(i));
                }
                for (List<Instance> members : byRoot.values()) {
                    if (members.size() > 1) {
                        groups.put(members.get(0).iri(), members);
                    }
                }
                groups.values().forEach(m -> m.forEach(in -> keyOf.put(in.iri(), m.get(0).iri())));
            }
            return new Identities(groups, keyOf);
        }

        /** 每个身份一行（文件里的顺序）：并了组的是组里全部成员，没并组的就是它自己。 */
        List<List<Instance>> members(Projection proj) {
            List<List<Instance>> out = new ArrayList<>();
            for (Instance in : proj.instances()) {
                List<Instance> group = groups.get(in.iri());
                if (group != null) {
                    out.add(group);
                } else if (!keyOf.containsKey(in.iri())) {
                    out.add(List.of(in));
                }
            }
            return out;
        }

        private static int find(int[] parent, int i) {
            while (parent[i] != i) {
                parent[i] = parent[parent[i]];
                i = parent[i];
            }
            return i;
        }

        private static void union(int[] parent, int a, int b) {
            parent[find(parent, a)] = find(parent, b);
        }
    }

    /**
     * 主名字：指定了语言就先取那种语言的标签（{@code zh-hant} 也算 {@code zh}），其次无语言标记
     * 的，最后文件里第一个非空的；没指定语言取第一个非空的。一个标签都没有就取 IRI 推出来的
     * 名字（RDF 实例数据里不写标签是常态）。
     */
    private static String primaryName(List<InstanceProjector.Label> labels, String iri,
                                      String nameLang) {
        if (nameLang != null) {
            for (InstanceProjector.Label l : labels) {
                if (!l.text().isBlank() && l.lang() != null && l.lang().startsWith(nameLang)) {
                    return l.text().strip();
                }
            }
            for (InstanceProjector.Label l : labels) {
                if (!l.text().isBlank() && l.lang() == null) {
                    return l.text().strip();
                }
            }
        }
        for (InstanceProjector.Label l : labels) {
            if (!l.text().isBlank()) {
                return l.text().strip();
            }
        }
        return iriName(iri);
    }

    /**
     * {@code child} 是不是 {@code parent} 的下级：库里的父链（两边都已在本体里）或文件里
     * 声明的父链（预览时类还没落库）。两条都查——同一个实体可以既带库里的类又带文件里的新类。
     */
    private static boolean descends(Clazz child, Clazz parent, Snapshot onto, Vocabulary overlay) {
        if (child.id() != null && parent.id() != null
                && onto.ancestors().getOrDefault(child.id(), Set.of()).contains(parent.id())) {
            return true;
        }
        if (overlay == null) {
            return false;
        }
        Set<String> seen = new HashSet<>();
        List<String> agenda = new ArrayList<>(
                overlay.classParents().getOrDefault(child.key(), List.of()));
        while (!agenda.isEmpty()) {
            String key = agenda.remove(agenda.size() - 1);
            if (key.equals(parent.key())) {
                return true;
            }
            if (seen.add(key)) {
                agenda.addAll(overlay.classParents().getOrDefault(key, List.of()));
            }
        }
        return false;
    }

    /** 库里用的名字：归一（与抽取、名字事实同一套归一）；归一成空的（整串标点）还是用 IRI 推出来的名字。 */
    private static String nameOf(List<InstanceProjector.Label> labels, String iri, String nameLang) {
        String n = Names.normalizeName(primaryName(labels, iri, nameLang));
        return n.isEmpty() ? iriName(iri) : n;
    }

    /**
     * IRI 推出来的名字。{@link OwlProjector#localName} 取最后一个「/」「#」之后的那段——链接
     * 数据的网址多以「/」收尾（{@code https://www.w3.org/People/Berners-Lee/}），那样取出来是
     * 空串：没写标签、没写类型的资源只要被一条会导的事实指到，就建成了一个空名字的实体
     * （2026-12-15 拿真实的 FOAF 名片试导发现，三个以「/」结尾的网址各建了一个空白实体）。
     * 这里先去掉结尾的「/」「#」再取；还取不到（整串都是分隔符）就用整串 IRI。名字不为空。
     * 只管实体与类别词的名字；词表的键仍走 {@code localName}，那里另有一套规矩。
     */
    static String iriName(String iri) {
        String trimmed = iri;
        while (trimmed.endsWith("/") || trimmed.endsWith("#")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        String local = trimmed.isEmpty() ? "" : OwlProjector.localName(trimmed);
        return local.isEmpty() ? iri : local;
    }

    private static boolean under(UUID type, List<UUID> allowed, Snapshot onto) {
        return onto.under(type, allowed);
    }

    // ---- 具体化语句与同库认身 ----

    /** 主谓宾齐全才算一条语句：缺一头的读不出是哪条事实。 */
    private static boolean complete(Statement st) {
        return st.subject() != null
                && (st.predicate() != null || st.proposedPredicate() != null)
                && (st.objectIri() != null || st.object() != null);
    }

    /** 一条事实的身份键（纯三元组与语句对得上号用）。 */
    private static String factKey(String subject, String predicate, String objectIri, Literal value) {
        String object = objectIri != null ? "<" + objectIri + ">"
                : "\"" + value.lexical() + "\"@" + value.lang() + "^^" + value.datatype();
        return subject + "|" + predicate + "|" + object;
    }

    /** 本系统铸的 IRI 的反解（{@code export.Names.own}；那里是这套 IRI 的唯一出处）。 */
    private static tech.seexun.jknow.web.knowledge.export.Names.Own ownOf(String iri) {
        return tech.seexun.jknow.web.knowledge.export.Names.own(iri);
    }

    /** 语句 IRI 是本库铸的事实 IRI 时，反解出的事实 id；别的不算。 */
    private static UUID ownFactId(UUID kbId, String iri) {
        var own = ownOf(iri);
        return own != null && own.kbId().equals(kbId) && "fact".equals(own.kind()) ? own.id() : null;
    }

    /**
     * 同库认身（实体）：文件里的实体 IRI 是本库铸的（{@code …:entity:{uuid}}），那个 id 的实体
     * 还在、{@code entities.iri} 还空着——它就是导出时的那一个。不认的话，同库恢复会把每个
     * 实体再建一遍。认出的记进 {@code existing}（与按 IRI 认出的同一条路），返回 IRI → 实体 id。
     */
    private Map<String, UUID> recognizeOwn(UUID kbId, Map<String, Existing> existing,
                                           Projection proj) {
        Map<UUID, String> iriById = new LinkedHashMap<>();
        for (Instance in : proj.instances()) {
            var own = ownOf(in.iri());
            if (own != null && own.kbId().equals(kbId) && "entity".equals(own.kind())) {
                iriById.putIfAbsent(own.id(), in.iri());
            }
        }
        Map<String, UUID> out = new HashMap<>();
        if (iriById.isEmpty()) {
            return out;
        }
        jdbc.query(con -> {
            java.sql.PreparedStatement ps = con.prepareStatement(
                    "SELECT id, type_id, canonical_name, created_at FROM entities "
                            + "WHERE kb_id = ? AND id = ANY(?::uuid[]) "
                            + "AND merged_into IS NULL AND iri IS NULL");
            ps.setObject(1, kbId);
            ps.setArray(2, con.createArrayOf("uuid", iriById.keySet().toArray(new UUID[0])));
            return ps;
        }, (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
            UUID id = rs.getObject("id", UUID.class);
            String iri = iriById.get(id);
            existing.put(iri, new Existing(id, rs.getObject("type_id", UUID.class),
                    rs.getString("canonical_name"), rs.getObject("created_at", OffsetDateTime.class),
                    null));
            out.put(iri, id);
        });
        return out;
    }

    /** 本库铸的事实 IRI 里，哪几行还在库里。 */
    private Set<UUID> ownFactsPresent(UUID kbId, Projection proj) {
        Set<UUID> wanted = new HashSet<>();
        for (Statement st : proj.statements()) {
            UUID own = ownFactId(kbId, st.iri());
            if (own != null) {
                wanted.add(own);
            }
        }
        Set<UUID> out = new HashSet<>();
        if (wanted.isEmpty()) {
            return out;
        }
        jdbc.query(con -> {
            java.sql.PreparedStatement ps = con.prepareStatement(
                    "SELECT id FROM facts WHERE id = ANY(?::uuid[])");
            ps.setArray(1, con.createArrayOf("uuid", wanted.toArray(new UUID[0])));
            return ps;
        }, (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                out.add(rs.getObject("id", UUID.class)));
        return out;
    }

    /**
     * 一条语句的账本字段：区间、记录与撤销时间、置信度、限定词、订正链、本库的行 id。
     * 一个账本字段都没带的语句回 null——它就是一条普通事实，照旧走写入闸门（那里有按谓词
     * 时间语义的归一，回放这条路没有）。
     */
    private Ledger ledgerOf(UUID kbId, Statement st, KeptFact k, Snapshot onto, Plan plan) {
        InstanceProjector.Meta meta = st.meta();
        // 没写记录时间的语句，当作此刻记下（账本的 recorded_at 不为空）
        OffsetDateTime recordedAt = instant(meta.recordedAt());
        if (recordedAt == null && meta.invalidatedAt() != null) {
            recordedAt = instant(meta.invalidatedAt());
        }
        OffsetDateTime invalidatedAt = instant(meta.invalidatedAt());
        Validity validity = validityOf(meta, recordedAt);
        if (!meta.relative() && validity == null && meta.recordedAt() == null
                && meta.invalidatedAt() == null && meta.confidence() == null
                && meta.qualifiers().isEmpty()) {
            // 出处只是账：带了出处的语句其余照普通事实走，出处那笔账照样报数
            if (meta.evidenceDocuments() + meta.quotes() > 0) {
                plan.evidenceNotRestored++;
            }
            return null;
        }
        if (recordedAt == null) {
            recordedAt = OffsetDateTime.now();
        }
        float confidence = meta.confidence() == null ? 1.0f
                : new BigDecimal(meta.confidence().lexical()).floatValue();
        if (validity == null) {
            // 没写区间的语句：按字面量自己带的起点（日期属性的值本身就是一段时间）
            validity = k.validity();
        }
        // 只相对一件事给出的值（「触发日后 45 天」）：导出用一个标记说它不是日期
        if (meta.relative() && k.value() instanceof ObjectNode obj) {
            obj.put("relative", true);
        }
        List<QualifierOp> qualifiers = new ArrayList<>();
        for (InstanceProjector.Qualifier q : meta.qualifiers()) {
            // 限定关系：与事实的谓词同一个对法（IRI，再看本库铸的 key）
            Prop qp = propFor(q.predicate(), onto);
            if (q.objectIri() != null) {
                if (qp != null) {
                    qualifiers.add(new QualifierOp(qp.id(), q.objectIri(), null));
                } else {
                    plan.qualifiersUnknown++;
                }
            } else {
                Object[] mapped = qp == null ? null : mapLiteral(q.object(), qp.datatype());
                if (mapped == null) {
                    plan.qualifiersUnknown++;
                } else {
                    qualifiers.add(new QualifierOp(qp.id(), null, (JsonNode) mapped[0]));
                }
            }
        }
        // 出处：导出里是三份平行清单（文档、引文、来源），证据行却必须挂在分块上——对不上，不恢复
        if (meta.evidenceDocuments() + meta.quotes() > 0) {
            plan.evidenceNotRestored++;
        }
        return new Ledger(st.iri(), validity, recordedAt, invalidatedAt, confidence, meta.implied(),
                ownFactId(kbId, st.iri()), meta.supersedes(), List.copyOf(qualifiers));
    }

    /**
     * 有效区间读回（{@code RdfLiterals.worldTime} 的逆）：gYear / gYearMonth / xsd:date 各带
     * 自己的精度；xsd:dateTime 是小时以下的精度，导出另写了一条 {@code utopia:*Precision}。
     * 两头都没写回 null。
     */
    private static Validity validityOf(InstanceProjector.Meta meta, OffsetDateTime recordedAt) {
        String[] precision = new String[1];
        OffsetDateTime from = worldTime(meta.validFrom(), meta.validFromPrecision(), precision);
        String fromPrecision = from == null ? null : precision[0];
        OffsetDateTime to = worldTime(meta.validThrough(), meta.validThroughPrecision(), precision);
        String toPrecision;
        if (to == null) {
            // 「结束了，但不知道哪天」：导出用一个标记说它结束了，没说哪天
            toPrecision = meta.endedUnknown() ? WorldTime.ENDED_UNKNOWN : null;
        } else {
            // 账本的结束端只到日（facts_to_precision_matches_date），小时以下的精度存不下
            toPrecision = RdfLiterals.subDay(precision[0]) != null ? "day" : precision[0];
        }
        if (from == null && to == null && toPrecision == null) {
            return null;
        }
        return new Validity(from, fromPrecision, to, toPrecision, recordedAt, null);
    }

    /** 导出的时间字面量读回 UTC 的桶起点，精度经 {@code precision[0]} 带出；不是这几种类型回 null。 */
    static OffsetDateTime worldTime(Literal lit, String subDayPrecision, String[] precision) {
        if (lit == null || lit.datatype() == null) {
            return null;
        }
        String lex = lit.lexical().strip();
        try {
            switch (lit.datatype()) {
                case XSD + "gYear" -> {
                    precision[0] = "year";
                    return Year.parse(lex).atDay(1).atStartOfDay().atOffset(ZoneOffset.UTC);
                }
                case XSD + "gYearMonth" -> {
                    precision[0] = "month";
                    return YearMonth.parse(lex).atDay(1).atStartOfDay().atOffset(ZoneOffset.UTC);
                }
                case XSD + "date" -> {
                    precision[0] = "day";
                    return LocalDate.parse(lex).atStartOfDay().atOffset(ZoneOffset.UTC);
                }
                case XSD + "dateTime" -> {
                    String p = subDayPrecision == null ? "" : subDayPrecision.strip();
                    precision[0] = RdfLiterals.subDay(p) != null ? p : "second";
                    return OffsetDateTime.parse(lex).withOffsetSameInstant(ZoneOffset.UTC);
                }
                default -> {
                    return null;
                }
            }
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    /** 导出的时刻（xsd:dateTime）读回 UTC；没写或写得不合式回 null。 */
    static OffsetDateTime instant(Literal lit) {
        if (lit == null || lit.datatype() == null || !lit.datatype().equals(XSD + "dateTime")) {
            return null;
        }
        try {
            return OffsetDateTime.parse(lit.lexical().strip()).withOffsetSameInstant(ZoneOffset.UTC);
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    /** RDF 字面量按属性的数据类型落成值；只看它的字面（语言标记在这里没有用）。 */
    static Object[] mapLiteral(Literal lit, String datatype) {
        return mapLiteral(lit.lexical(), datatype);
    }

    /**
     * 一格文字按属性的数据类型落成值：[JsonNode 值, 有效期]。类型对不上返回 null。
     * 日期的值保留原文，同时按它的精度起点有效期（属性日期在账本里一直是这个形状）。
     * RDF 导入的字面量与表格导入的格子走这同一个函数。
     */
    static Object[] mapLiteral(String lexical, String datatype) {
        String dt = datatype == null ? "text" : datatype;
        switch (dt) {
            case "number" -> {
                String s = lexical.strip();
                if (s.isEmpty()) {
                    return null;
                }
                try {
                    if (s.matches(INTEGER)) {
                        BigInteger n = new BigInteger(s);
                        JsonNode v = n.bitLength() < 64
                                ? JsonNodeFactory.instance.numberNode(n.longValueExact())
                                : JsonNodeFactory.instance.numberNode(n);
                        return new Object[]{value(v), Validity.empty()};
                    }
                    if (s.matches(DECIMAL)) {
                        // 带指数的展开成普通写法：1.5e3 落成 1500，不是 1.5E+3
                        return new Object[]{
                                value(JsonNodeFactory.instance.numberNode(
                                        new BigDecimal(new BigDecimal(s).toPlainString()))),
                                Validity.empty()};
                    }
                } catch (NumberFormatException e) {
                    return null;
                }
                return null;
            }
            case "bool" -> {
                Boolean b = switch (lexical.strip()) {
                    case "true", "1" -> Boolean.TRUE;
                    case "false", "0" -> Boolean.FALSE;
                    default -> null;
                };
                return b == null ? null : new Object[]{value(JsonNodeFactory.instance.booleanNode(b)),
                        Validity.empty()};
            }
            case "date" -> {
                // 属性日期的值保留原文，同时按它的精度起有效期；认不出日期的就不是一个日期
                ExtractLib.ParsedTime t = ExtractLib.parseTime(lexical);
                if (t == null) {
                    return null;
                }
                return new Object[]{value(JsonNodeFactory.instance.textNode(lexical.strip())),
                        Validity.starting(t.time(), t.precision())};
            }
            default -> {
                return new Object[]{value(JsonNodeFactory.instance.textNode(lexical)),
                        Validity.empty()};
            }
        }
    }

    /** 账本里值的形状：{@code {"value": …}}。 */
    private static JsonNode value(JsonNode scalar) {
        return JsonNodeFactory.instance.objectNode().set("value", scalar);
    }

    // ---- 落库 ----

    /**
     * 落库的产出。{@code factsExisting} 里含具体化语句中「库里已有」的那些；
     * {@code supersedesUnresolved}：订正链指向的语句不在文件里、接不上的条数。
     */
    public record Outcome(long entitiesCreated, long entitiesUpdated, long factsNew,
                          long factsExisting, long statementsLive, long statementsRetracted,
                          long supersedesUnresolved) {

        public ObjectNode toJson() {
            ObjectNode n = JsonNodeFactory.instance.objectNode();
            n.put("entities_created", entitiesCreated);
            n.put("entities_updated", entitiesUpdated);
            n.put("facts_new", factsNew);
            n.put("facts_existing", factsExisting);
            ObjectNode st = n.putObject("statements");
            st.put("replayed_live", statementsLive);
            st.put("replayed_retracted", statementsRetracted);
            n.put("supersedes_unresolved", supersedesUnresolved);
            return n;
        }
    }

    /**
     * 执行计划。新建的实体与其名字事实一批插完；事实按批提交：普通三元组走闸门、每批提交后
     * 做一次时态对账（唯一性属性的时间线），具体化语句按账本回放（不对账）。订正链在全部
     * 落完之后接——被订正的那条可能在另一批里。{@code progress} 每落一条收一次累计数。
     *
     * <p>身份别名跟着实体那一批写；{@link Plan#merges} 里登记的合并不在这里做——合并要搬事实，
     * 得等事实都落到位（{@link RdfImportService}）。
     */
    public Outcome apply(UUID kbId, UUID importId, Plan plan, IntConsumer progress) {
        UUID knownAs = names.ensureKnownAs(kbId);
        Map<String, UUID> ids = new HashMap<>();
        for (EntityOp op : plan.entityOps) {
            ids.put(op.key(), op.create() ? Uuids.nowV7() : op.existing().id());
        }
        plan.knownIds.forEach(ids::put);
        // 并了组的身份：组里每个 IRI 都指到那一个实体
        plan.identityOf.forEach((iri, key) -> ids.put(iri, ids.get(key)));
        // owl:sameAs 并进来的其余 IRI：库里还没落下身份的，记成它那个实体的别名
        List<Object[]> aliasRows = new ArrayList<>();
        for (AliasOp a : plan.aliases) {
            aliasRows.add(new Object[]{a.iri(), kbId, ids.get(a.key()), importId});
        }

        long created = 0;
        long updated = 0;
        List<Object[]> entityRows = new ArrayList<>();
        List<Object[]> nameRows = new ArrayList<>();
        List<Object[]> claimRows = new ArrayList<>();
        List<Runnable> touchups = new ArrayList<>();
        int seen = 0;
        for (EntityOp op : plan.entityOps) {
            UUID id = ids.get(op.key());
            if (op.create()) {
                created++;
                entityRows.add(new Object[]{id, kbId, op.typeId(), op.name(),
                        op.typeId() == null ? "extracted" : "human", op.specificType(),
                        op.iri(), importId});
                // 名字是事实：主名字与别的标签各一条（抽取建出来的实体也是这个形状）
                List<String> all = new ArrayList<>();
                all.add(op.name());
                all.addAll(op.extraNames());
                for (String n : all) {
                    String normalized = Names.normalizeName(n);
                    if (!normalized.isEmpty()) {
                        nameRows.add(new Object[]{Uuids.nowV7(), kbId, id, knownAs, normalized,
                                importId});
                    }
                }
            } else {
                // 「更新」= 按 IRI 认出的已有实体（与预览同一个口径），名字或类型真变了的才动笔
                updated++;
                if (op.ownIri()) {
                    // 靠本库铸的 IRI 认出来的：把那个 IRI 记到它身上，下次按 IRI 就认得
                    claimRows.add(new Object[]{op.iri(), id});
                }
                String current = Names.normalizeName(op.existing().name());
                boolean renamed = !current.equals(op.name());
                boolean retyped = op.typeId() != null && !op.typeId().equals(op.previousTypeId());
                if (renamed || retyped) {
                    UUID type = retyped ? op.typeId() : null;
                    String name = renamed ? op.name() : null;
                    touchups.add(() -> writes.updateEntity(kbId, id, type, name));
                }
                // 新名字各多一条名字事实（名字是事实，旧名字的留着）——走闸门，已有的并进去
                List<String> freshNames = new ArrayList<>(renamed ? List.of(op.name()) : List.of());
                freshNames.addAll(op.extraNames());
                for (String n : freshNames) {
                    touchups.add(() -> names.record(kbId, id, n, null, null));
                }
            }
            progress.accept(++seen);
        }
        tx.executeWithoutResult(status -> {
            if (!entityRows.isEmpty()) {
                jdbc.batchUpdate(
                        "INSERT INTO entities (id, kb_id, type_id, canonical_name, type_source, "
                                + "specific_type, iri, import_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        entityRows);
                jdbc.batchUpdate(
                        "INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_value, "
                                + "confidence, import_id) VALUES (?, ?, ?, ?, "
                                + "jsonb_build_object('value', ?::text), 1.0, ?)",
                        nameRows);
            }
            if (!claimRows.isEmpty()) {
                jdbc.batchUpdate("UPDATE entities SET iri = ? WHERE id = ? AND iri IS NULL",
                        claimRows);
            }
            if (!aliasRows.isEmpty()) {
                jdbc.batchUpdate("INSERT INTO entity_iri_aliases (iri, kb_id, entity_id, import_id) "
                        + "VALUES (?, ?, ?, ?)", aliasRows);
            }
            touchups.forEach(Runnable::run);
        });

        long factsNew = 0;
        long factsExisting = 0;
        // 事务里累计的回放账：[已存在, 现行, 已撤销]（lambda 里只能动数组）
        long[] tally = new long[3];
        Map<String, UUID> factOf = new HashMap<>();
        Map<String, UUID> createdStatements = new HashMap<>();
        int done = plan.entityOps.size();
        for (int from = 0; from < plan.factOps.size(); from += CHUNK) {
            List<FactOp> chunk = plan.factOps.subList(from, Math.min(from + CHUNK, plan.factOps.size()));
            List<UUID> reconciled = new ArrayList<>();
            List<UUID> fresh = new ArrayList<>();
            // 走闸门的行：[写了多少, 其中新建多少]（lambda 里只能动数组）
            int[] gate = new int[2];
            List<LedgerReplayService.Row> rows = new ArrayList<>();
            List<FactOp> rowOps = new ArrayList<>();
            tx.executeWithoutResult(status -> {
                for (FactOp f : chunk) {
                    UUID subject = ids.get(f.subject());
                    UUID object = f.object() == null ? null : ids.get(f.object());
                    // 名字关系在预览时还没有 id（见 propFor）：落库前上面已经建出来了
                    UUID predicate = f.prop().id() == null ? knownAs : f.prop().id();
                    if (f.ledger() == null) {
                        GraphWriteService.FactWrite w = writes.insertOnTx(kbId, subject,
                                predicate, object, f.value(), f.validity(), 1.0f);
                        reconciled.add(w.id());
                        gate[0]++;
                        if (w.created()) {
                            gate[1]++;
                            fresh.add(w.id());
                        }
                    } else {
                        rows.add(toRow(ids, f, subject, object, predicate));
                        rowOps.add(f);
                    }
                }
                if (!rows.isEmpty()) {
                    List<LedgerReplayService.Written> written = replay.replay(kbId, importId, rows);
                    for (int i = 0; i < written.size(); i++) {
                        Ledger ledger = rowOps.get(i).ledger();
                        LedgerReplayService.Written w = written.get(i);
                        factOf.put(ledger.iri(), w.id());
                        if (!w.created()) {
                            tally[0]++;
                            continue;
                        }
                        fresh.add(w.id());
                        createdStatements.put(ledger.iri(), w.id());
                        if (ledger.retracted()) {
                            tally[2]++;
                        } else {
                            tally[1]++;
                        }
                    }
                }
                List<Object[]> marks = new ArrayList<>(fresh.size());
                for (UUID id : fresh) {
                    marks.add(new Object[]{importId, id});
                }
                if (!marks.isEmpty()) {
                    jdbc.batchUpdate("UPDATE facts SET import_id = ? WHERE id = ?", marks);
                }
            });
            factsNew += fresh.size();
            factsExisting += gate[0] - gate[1];
            if (!reconciled.isEmpty()) {
                temporal.reconcileFacts(kbId, reconciled);
            }
            done += chunk.size();
            progress.accept(done);
        }

        // 订正链：这次新写的行才接；被订正的那条不在文件里就接不上，报数
        long unresolved = 0;
        List<UUID[]> links = new ArrayList<>();
        for (FactOp f : plan.factOps) {
            if (f.ledger() == null || f.ledger().supersedesIri() == null) {
                continue;
            }
            UUID self = createdStatements.get(f.ledger().iri());
            if (self == null) {
                continue;
            }
            UUID target = factOf.get(f.ledger().supersedesIri());
            if (target == null) {
                unresolved++;
            } else {
                links.add(new UUID[]{self, target});
            }
        }
        replay.linkSupersedes(links);
        return new Outcome(created, updated, factsNew, factsExisting + tally[0], tally[1], tally[2],
                unresolved);
    }

    /** 一条语句换成回放用的一行：主宾换成库里 / 这一批新建的实体 id。 */
    private static LedgerReplayService.Row toRow(Map<String, UUID> ids, FactOp f, UUID subject,
                                                 UUID object, UUID predicate) {
        Ledger l = f.ledger();
        List<LedgerReplayService.Qualifier> qualifiers = new ArrayList<>();
        for (QualifierOp q : l.qualifiers()) {
            qualifiers.add(new LedgerReplayService.Qualifier(q.qualifierTypeId(),
                    q.objectIri() == null ? null : ids.get(q.objectIri()), q.value()));
        }
        return new LedgerReplayService.Row(l.ownId(), subject, predicate, object, f.value(),
                f.validity(), l.recordedAt(), l.invalidatedAt(), l.confidence(), l.implied(),
                List.copyOf(qualifiers));
    }
}
