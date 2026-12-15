package tech.seexun.jknow.web.knowledge.import_;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
import tech.seexun.jknow.store.Names;
import tech.seexun.jknow.store.NamesService;
import tech.seexun.jknow.store.temporal.TemporalService;
import tech.seexun.jknow.store.temporal.Validity;
import tech.seexun.jknow.web.knowledge.import_.ImportPlanner.PropertyShape;
import tech.seexun.jknow.web.knowledge.import_.ImportPlanner.Vocabulary;
import tech.seexun.jknow.web.knowledge.import_.InstanceProjector.Instance;
import tech.seexun.jknow.web.knowledge.import_.InstanceProjector.InstanceFact;
import tech.seexun.jknow.web.knowledge.import_.InstanceProjector.Literal;
import tech.seexun.jknow.web.knowledge.import_.InstanceProjector.Projection;

/**
 * 实例数据对本体、对库里已有的东西算出去向（计划），并落库。预览与落库走同一个计划。
 *
 * <p><b>身份按 IRI</b>：{@code entities.iri} 认出同一个实体——第一次建，再导更新。名字不是
 * 身份（0001 P0 的两个张伟）：文件里的实体与库里已有的同名实体并存，预览里报数，合并
 * 由人做。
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
 */
@Component
public class EntityImportPlanner {

    /** 落库时一批一个事务：批太长占着行锁，批太短白费提交。 */
    static final int CHUNK = 2_000;

    /** 未导入清单在界面里最多列这么多条（计数是全的）。 */
    private static final int LIST_LIMIT = 50;

    private static final String INTEGER = "[+-]?\\d+";
    private static final String DECIMAL = "[+-]?(\\d+\\.\\d*|\\.\\d+|\\d+)([eE][+-]?\\d+)?";

    private final JdbcTemplate jdbc;
    private final GraphWriteService writes;
    private final NamesService names;
    private final TemporalService temporal;
    private final TransactionTemplate tx;

    public EntityImportPlanner(JdbcTemplate jdbc, GraphWriteService writes, NamesService names,
                               TemporalService temporal, PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.writes = writes;
        this.names = names;
        this.temporal = temporal;
        this.tx = new TransactionTemplate(txManager);
    }

    // ---- 本体与库里的现状 ----

    record Clazz(UUID id, String key, String iri) {
    }

    record Prop(UUID id, String key, String iri, boolean attribute, String datatype,
                List<UUID> domains, List<UUID> ranges) {
    }

    /** 本体现状：按 IRI 与按 key 各一份索引（key 是落库后的查找键），父链闭包给「最具体的类型」与签名检查用。 */
    record Ontology(Map<String, Clazz> classesByIri, Map<String, Clazz> classesByKey,
                    Map<UUID, Set<UUID>> ancestors, Map<String, Prop> propsByIri,
                    Map<String, Prop> propsByKey) {
    }

    /** 库里已带这个 IRI 的实体（合并链已走到存活的那一个）。 */
    record Existing(UUID id, UUID typeId, String name) {
    }

    private Ontology loadOntology(UUID kbId) {
        Map<String, Clazz> byIri = new HashMap<>();
        Map<String, Clazz> byKey = new HashMap<>();
        List<Clazz> all = jdbc.query(
                "SELECT id, key, iri FROM entity_types WHERE kb_id = ?",
                (rs, i) -> new Clazz(rs.getObject("id", UUID.class), rs.getString("key"),
                        rs.getString("iri")), kbId);
        Map<UUID, Set<UUID>> parents = new HashMap<>();
        for (Clazz c : all) {
            byKey.put(c.key(), c);
            if (c.iri() != null) {
                byIri.put(c.iri(), c);
            }
            parents.put(c.id(), new HashSet<>());
        }
        jdbc.query(
                "SELECT p.child_id, p.parent_id FROM entity_type_parents p "
                        + "JOIN entity_types t ON t.id = p.child_id WHERE t.kb_id = ?",
                rs -> {
                    parents.get(rs.getObject("child_id", UUID.class))
                            .add(rs.getObject("parent_id", UUID.class));
                }, kbId);
        // 闭包：库里的类以千计、父链很短，逐类上行即可
        Map<UUID, Set<UUID>> ancestors = new HashMap<>();
        for (Clazz c : all) {
            Set<UUID> seen = new HashSet<>();
            List<UUID> agenda = new ArrayList<>(parents.get(c.id()));
            while (!agenda.isEmpty()) {
                UUID p = agenda.remove(agenda.size() - 1);
                if (seen.add(p) && parents.containsKey(p)) {
                    agenda.addAll(parents.get(p));
                }
            }
            ancestors.put(c.id(), seen);
        }
        Map<UUID, Prop> props = new LinkedHashMap<>();
        Map<String, Prop> propsByIri = new HashMap<>();
        Map<String, Prop> propsByKey = new HashMap<>();
        jdbc.query(
                "SELECT id, key, iri, kind, datatype FROM relation_types WHERE kb_id = ?",
                rs -> {
                    Prop p = new Prop(rs.getObject("id", UUID.class), rs.getString("key"),
                            rs.getString("iri"), "attribute".equals(rs.getString("kind")),
                            rs.getString("datatype"), new ArrayList<>(), new ArrayList<>());
                    props.put(p.id(), p);
                }, kbId);
        jdbc.query(
                "SELECT d.relation_type_id, d.entity_type_id FROM relation_type_domains d "
                        + "JOIN relation_types r ON r.id = d.relation_type_id WHERE r.kb_id = ?",
                rs -> {
                    Prop p = props.get(rs.getObject("relation_type_id", UUID.class));
                    if (p != null) {
                        p.domains().add(rs.getObject("entity_type_id", UUID.class));
                    }
                }, kbId);
        jdbc.query(
                "SELECT g.relation_type_id, g.entity_type_id FROM relation_type_ranges g "
                        + "JOIN relation_types r ON r.id = g.relation_type_id WHERE r.kb_id = ?",
                rs -> {
                    Prop p = props.get(rs.getObject("relation_type_id", UUID.class));
                    if (p != null) {
                        p.ranges().add(rs.getObject("entity_type_id", UUID.class));
                    }
                }, kbId);
        for (Prop p : props.values()) {
            propsByKey.put(p.key(), p);
            if (p.iri() != null) {
                propsByIri.put(p.iri(), p);
            }
        }
        return new Ontology(byIri, byKey, Map.copyOf(ancestors), propsByIri, propsByKey);
    }

    private Map<String, Existing> loadExisting(UUID kbId) {
        // 先全取出来再在内存里走合并链：链上每一环都可能是被合并的那一个
        Map<String, Existing> out = new HashMap<>();
        Map<UUID, UUID> merged = new HashMap<>();
        Map<UUID, Existing> rows = new HashMap<>();
        jdbc.query("SELECT id, iri, type_id, canonical_name, merged_into FROM entities "
                        + "WHERE kb_id = ? AND iri IS NOT NULL",
                rs -> {
                    UUID id = rs.getObject("id", UUID.class);
                    rows.put(id, new Existing(id, rs.getObject("type_id", UUID.class),
                            rs.getString("canonical_name")));
                    UUID into = rs.getObject("merged_into", UUID.class);
                    if (into != null) {
                        merged.put(id, into);
                    }
                    out.put(rs.getString("iri"), rows.get(id));
                }, kbId);
        for (Map.Entry<String, Existing> e : out.entrySet()) {
            UUID id = e.getValue().id();
            Set<UUID> guard = new HashSet<>();
            while (merged.containsKey(id) && guard.add(id)) {
                id = merged.get(id);
            }
            e.setValue(rows.get(id));
        }
        return out;
    }

    // ---- 计划 ----

    /** 一个实体的去向：新建（{@code existing} 为空）或按 IRI 更新。 */
    record EntityOp(String iri, Existing existing, String name, List<String> extraNames,
                    UUID typeId, String specificType, UUID previousTypeId) {

        boolean create() {
            return existing == null;
        }

        /** 落库之后的类型（签名检查用）。 */
        UUID effectiveType() {
            return typeId != null ? typeId : existing == null ? null : existing.typeId();
        }
    }

    /** 一条事实：主语按 IRI（新建的实体落库时才拿到 id），谓词与值已对好本体。 */
    record FactOp(String subjectIri, Prop prop, String objectIri, JsonNode value,
                  Validity validity) {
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
        final Map<String, Long> skipped = new TreeMap<>();
        final Map<String, Integer> unknownClasses = new TreeMap<>();
        final Map<String, Integer> unknownPredicates = new TreeMap<>();
        final Map<String, Integer> datatypeMismatches = new TreeMap<>();
        final List<EntityOp> entityOps = new ArrayList<>();
        final List<FactOp> factOps = new ArrayList<>();

        public long entities() {
            return entityOps.size();
        }

        public long facts() {
            return factOps.size() + skipped.values().stream().mapToLong(Long::longValue).sum();
        }

        public long factsSkipped() {
            return skipped.values().stream().mapToLong(Long::longValue).sum();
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

    /**
     * 对本体算计划，不写任何东西。{@code overlay} 是同一文件里的词表落库之后会多出来的那部分
     * （预览时本体还没落）；落库时本体已落，传空。
     */
    public Plan plan(UUID kbId, Projection proj, Vocabulary overlay) {
        Ontology onto = loadOntology(kbId);
        Map<String, Existing> existing = loadExisting(kbId);
        Plan plan = new Plan();
        Map<String, EntityOp> ops = new LinkedHashMap<>();

        // 第一遍先判事实导不导。一个资源要是只在导不进的三元组里出现过（谓词不在本体的
        // 那条边的两头、注释里挂的网址），它就不是实体——导不进的三元组不该顺手造出实体来
        List<KeptFact> kept = new ArrayList<>();
        Set<String> inKeptFacts = new HashSet<>();
        for (InstanceFact f : proj.facts()) {
            KeptFact k = classify(f, onto, overlay, proj.vocabulary(), plan);
            if (k == null) {
                continue;
            }
            kept.add(k);
            inKeptFacts.add(f.subject());
            if (k.objectIri() != null) {
                inKeptFacts.add(k.objectIri());
            }
        }

        // 文件里的名字哪些与库里活着的实体重名（同一个 IRI 的不算）
        Set<String> wantedNames = new HashSet<>();
        Map<String, List<String>> namesByIri = new HashMap<>();
        for (Instance in : proj.instances()) {
            if (!supported(in, inKeptFacts)) {
                continue;
            }
            if (!existing.containsKey(in.iri())) {
                wantedNames.add(nameOf(in).toLowerCase(java.util.Locale.ROOT));
            }
            List<String> all = new ArrayList<>();
            for (InstanceProjector.Label l : in.labels()) {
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

        for (Instance in : proj.instances()) {
            if (!supported(in, inKeptFacts)) {
                continue;
            }
            Existing ex = existing.get(in.iri());
            List<String> allNames = namesByIri.get(in.iri());
            String normalizedName = nameOf(in);
            List<String> extraNames = new ArrayList<>();
            for (String n : allNames) {
                // 同一个名字只记一次：主名字另有名字事实
                if (!Names.normalizeName(n).equals(normalizedName)
                        && !extraNames.contains(n)) {
                    extraNames.add(n);
                }
            }
            if (allNames.isEmpty()) {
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
            if (chosen == null) {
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
            EntityOp op = new EntityOp(in.iri(), ex, normalizedName, List.copyOf(extraNames),
                    typeId, specificType, previous);
            ops.put(in.iri(), op);
            plan.entityOps.add(op);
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
            plan.factOps.add(new FactOp(k.fact().subject(), prop, k.objectIri(), k.value(),
                    k.validity()));
        }
        for (Map.Entry<String, Integer> e : proj.skipped().entrySet()) {
            plan.skipped.merge(e.getKey(), e.getValue().longValue(), Long::sum);
        }
        return plan;
    }

    /** 一条会落库的事实：谓词与宾语的形状已对好本体。 */
    private record KeptFact(InstanceFact fact, Prop prop, String objectIri, JsonNode value,
                            Validity validity) {
    }

    /**
     * 这条事实导不导：导，就带着对好本体的形状回来；不导，记下原因、回空。谓词按 IRI 对
     * 本体——库里的，或同一文件里的词表落库之后会有的（{@code overlay}）。
     */
    private static KeptFact classify(InstanceFact f, Ontology onto, Vocabulary overlay,
                                     Set<String> vocabulary, Plan plan) {
        Prop prop = onto.propsByIri().get(f.predicate());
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
            return new KeptFact(f, prop, f.objectIri(), null, Validity.empty());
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
        return new KeptFact(f, prop, null, (JsonNode) mapped[0], (Validity) mapped[1]);
    }

    /**
     * 文件对这个资源说过什么：有名字、有类型，或者参与了一条会导的事实。三样都没有的，
     * 只是在导不进的三元组里被点到过。
     */
    private static boolean supported(Instance in, Set<String> inKeptFacts) {
        if (inKeptFacts.contains(in.iri()) || !in.types().isEmpty()) {
            return true;
        }
        for (InstanceProjector.Label l : in.labels()) {
            if (!l.text().isBlank()) {
                return true;
            }
        }
        return false;
    }

    /** 第一个非空的 rdfs:label；一个都没有就取 IRI 推出来的名字（RDF 实例数据里不写标签是常态）。 */
    private static String primaryName(Instance in) {
        for (InstanceProjector.Label l : in.labels()) {
            if (!l.text().isBlank()) {
                return l.text().strip();
            }
        }
        return iriName(in.iri());
    }

    /**
     * {@code child} 是不是 {@code parent} 的下级：库里的父链（两边都已在本体里）或文件里
     * 声明的父链（预览时类还没落库）。两条都查——同一个实体可以既带库里的类又带文件里的新类。
     */
    private static boolean descends(Clazz child, Clazz parent, Ontology onto, Vocabulary overlay) {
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
    private static String nameOf(Instance in) {
        String n = Names.normalizeName(primaryName(in));
        return n.isEmpty() ? iriName(in.iri()) : n;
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

    private static boolean under(UUID type, List<UUID> allowed, Ontology onto) {
        return allowed.contains(type)
                || onto.ancestors().getOrDefault(type, Set.of()).stream().anyMatch(allowed::contains);
    }

    /**
     * 字面量按属性的数据类型落成值：[JsonNode 值, 有效期]。类型对不上返回 null。
     * 日期的值保留原文，同时按它的精度起点有效期（属性日期在账本里一直是这个形状）。
     */
    static Object[] mapLiteral(Literal lit, String datatype) {
        String lexical = lit.lexical();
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

    /** 落库的产出。 */
    public record Outcome(long entitiesCreated, long entitiesUpdated, long factsNew,
                          long factsExisting) {

        public ObjectNode toJson() {
            ObjectNode n = JsonNodeFactory.instance.objectNode();
            n.put("entities_created", entitiesCreated);
            n.put("entities_updated", entitiesUpdated);
            n.put("facts_new", factsNew);
            n.put("facts_existing", factsExisting);
            return n;
        }
    }

    /**
     * 执行计划。新建的实体与其名字事实一批插完；事实走闸门、按批提交，每批提交后做一次
     * 时态对账（唯一性属性的时间线）。{@code progress} 每落一条收一次累计数。
     */
    public Outcome apply(UUID kbId, UUID importId, Plan plan, IntConsumer progress) {
        UUID knownAs = names.ensureKnownAs(kbId);
        Map<String, UUID> ids = new HashMap<>();
        for (EntityOp op : plan.entityOps) {
            ids.put(op.iri(), op.create() ? Uuids.nowV7() : op.existing().id());
        }

        long created = 0;
        long updated = 0;
        List<Object[]> entityRows = new ArrayList<>();
        List<Object[]> nameRows = new ArrayList<>();
        List<Runnable> touchups = new ArrayList<>();
        int seen = 0;
        for (EntityOp op : plan.entityOps) {
            UUID id = ids.get(op.iri());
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
                String current = Names.normalizeName(op.existing().name());
                boolean renamed = !current.equals(op.name());
                boolean retyped = op.typeId() != null && !op.typeId().equals(op.previousTypeId());
                if (renamed || retyped) {
                    UUID type = retyped ? op.typeId() : null;
                    String name = renamed ? op.name() : null;
                    touchups.add(() -> writes.updateEntity(kbId, id, type, name));
                }
                // 新名字各多一条名字事实（名字是事实，旧名字的留着）——走闸门，已有的并进去
                List<String> fresh = new ArrayList<>(renamed ? List.of(op.name()) : List.of());
                fresh.addAll(op.extraNames());
                for (String n : fresh) {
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
            touchups.forEach(Runnable::run);
        });

        long factsNew = 0;
        long factsExisting = 0;
        int done = plan.entityOps.size();
        for (int from = 0; from < plan.factOps.size(); from += CHUNK) {
            List<FactOp> chunk = plan.factOps.subList(from, Math.min(from + CHUNK, plan.factOps.size()));
            List<UUID> written = new ArrayList<>();
            List<UUID> fresh = new ArrayList<>();
            tx.executeWithoutResult(status -> {
                for (FactOp f : chunk) {
                    GraphWriteService.FactWrite w = writes.insertOnTx(kbId, ids.get(f.subjectIri()),
                            f.prop().id(), f.objectIri() == null ? null : ids.get(f.objectIri()),
                            f.value(), f.validity(), 1.0f);
                    written.add(w.id());
                    if (w.created()) {
                        fresh.add(w.id());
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
            factsExisting += written.size() - fresh.size();
            if (!written.isEmpty()) {
                temporal.reconcileFacts(kbId, written);
            }
            done += chunk.size();
            progress.accept(done);
        }
        return new Outcome(created, updated, factsNew, factsExisting);
    }
}
