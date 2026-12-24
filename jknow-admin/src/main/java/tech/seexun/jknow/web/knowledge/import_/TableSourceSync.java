package tech.seexun.jknow.web.knowledge.import_;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.common.jobs.TerminalFailure;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.DatasourcesService;
import tech.seexun.jknow.store.GraphWriteService;
import tech.seexun.jknow.store.Names;
import tech.seexun.jknow.store.NamesService;
import tech.seexun.jknow.store.ReasoningService;
import tech.seexun.jknow.store.SourcesService;
import tech.seexun.jknow.store.entity.KbRow;
import tech.seexun.jknow.store.entity.SourceRow;
import tech.seexun.jknow.store.mapper.DataImportsMapper;
import tech.seexun.jknow.store.mapper.KbMapper;
import tech.seexun.jknow.store.temporal.TemporalService;
import tech.seexun.jknow.store.temporal.Validity;
import tech.seexun.jknow.web.knowledge.events.AppEventBus;
import tech.seexun.jknow.web.knowledge.import_.TableSourceBinder.BoundColumn;
import tech.seexun.jknow.web.knowledge.import_.TableSourceBinder.BoundTable;
import tech.seexun.jknow.web.knowledge.import_.TableSourceRows.Named;
import tech.seexun.jknow.web.knowledge.import_.TableSourceRows.State;
import tech.seexun.jknow.web.knowledge.query.QueryEngines;
import tech.seexun.jknow.web.knowledge.query.SchemaColumn;

/**
 * 数据库表来源的一次同步（V0127）。分三轮，每一轮都在所有表上做完才进下一轮：
 *
 * <p><b>第一轮，逐页比对</b>（表的顺序同配置）：按主键游标每页 200 行读出来，与
 * {@code source_table_rows} 里上次存的比。新行建实体；摘要变了的行把这个来源写给它的属性事实
 * 撤掉重写（名字变了就改名，旧名字留作别名）；没变的只记「本次见到」。实体身份是
 * 「来源 + 表 + 主键值」，不按名字——一行改了名字还是同一行。写入前顺着 {@code merged_into}
 * 找到合并后活着的那个实体，人并过的不会被同步拆开。
 *
 * <p><b>第二轮，消失的行</b>：<b>整张表读完之后</b>才判定（上次有、本次没见到）——中途断了
 * 绝不会把没读到的行当成消失。先让派生事实随前提收回，再撤掉这个来源写的、沾着这个实体的事实；
 * 实体是这个来源建的、没被合并、已经没有任何事实，就一并删掉；否则留着（名字也留着），记上
 * missing_since。这一行被并进了别的实体、而同一个实体上还有别的行活着（表里的重复数据被人
 * 并成了一个）的不撤——实体上的事实是那些行的。
 *
 * <p><b>第三轮，连关系</b>：被指向的表排在前面还是后面都一样。只处理这次新建或变了的行
 * （{@code needs_link}）。按主键连的，格子里是本来源另一张表某一行的主键值，连到那一行的实体；
 * 按名字连的，与表格导入同口径（值域类里按名字找，恰好一个连上，找不到且值域只有一个类就
 * 替它建一个）。
 *
 * <p>每页一个事务：撤回与写入同生共死。写入走表格导入同一条路（{@code insertOnTx} 落库闸门，
 * 新事实盖上这个来源的锚点）。配置与数据的错（列没了、主键重复或为空、超上限）抛
 * {@link TerminalFailure}——重试不会变好；连接类错误原样上抛，任务框架退避重试。
 */
@Service
public class TableSourceSync {

    /** 一张表单次同步的行数上限：超了直接失败，不悄悄截断（与表格导入同一条规矩）。 */
    static final int MAX_ROWS = 2_000_000;

    /** 一次同步的产出：新建、更新、失效的实体数。 */
    public record Result(int created, int updated, int removed) {
    }

    /** 一张表这一轮的账。 */
    static final class TableCount {
        final String table;
        long created;
        long updated;
        long removed;
        long relations;
        long objectsCreated;
        long objectNotFound;
        long objectAmbiguous;
        long valueMismatch;
        long rowWithoutName;

        TableCount(String table) {
            this.table = table;
        }

        ObjectNode toJson() {
            ObjectNode n = JsonNodeFactory.instance.objectNode();
            n.put("table", table);
            n.put("created", created);
            n.put("updated", updated);
            n.put("removed", removed);
            n.put("relations", relations);
            n.put("objects_created", objectsCreated);
            n.put("object_not_found", objectNotFound);
            n.put("object_ambiguous", objectAmbiguous);
            n.put("value_mismatch", valueMismatch);
            n.put("row_without_name", rowWithoutName);
            return n;
        }
    }

    /** 要写的一条属性事实。 */
    private record Fact(UUID entity, ImportOntology.Prop prop, JsonNode value, Validity validity) {
    }

    /** 变了的一行，等这一页的实体都落了再改行状态（换了实体时外键要求实体先在）。 */
    private record ChangedRow(String key, String hash, UUID rebind) {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final TableSourceRows rows;
    private final TableSourceBinder binder;
    private final GraphWriteService writes;
    private final NamesService names;
    private final TemporalService temporal;
    private final ReasoningService reasoning;
    private final TableSourceReader reader;
    private final DatasourcesService datasources;
    private final SourcesService sources;
    private final DataImportsMapper imports;
    private final KbMapper kbs;
    private final ImportRunner importRunner;
    private final AppEventBus events;

    public TableSourceSync(JdbcTemplate jdbc, PlatformTransactionManager txManager,
                           TableSourceRows rows, TableSourceBinder binder, GraphWriteService writes,
                           NamesService names, TemporalService temporal, ReasoningService reasoning,
                           TableSourceReader reader, DatasourcesService datasources, SourcesService sources,
                           DataImportsMapper imports, KbMapper kbs, ImportRunner importRunner,
                           AppEventBus events) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.rows = rows;
        this.binder = binder;
        this.writes = writes;
        this.names = names;
        this.temporal = temporal;
        this.reasoning = reasoning;
        this.reader = reader;
        this.datasources = datasources;
        this.sources = sources;
        this.imports = imports;
        this.kbs = kbs;
        this.importRunner = importRunner;
        this.events = events;
    }

    /** 一次同步。{@code runId} 是 SyncSourceJob 开好的运行记录；实体计数与逐表明细由这里写上去。 */
    public Result sync(SourceRow source, UUID runId) throws Exception {
        TableSourceConfig cfg;
        try {
            cfg = TableSourceConfig.parse(source.config());
        } catch (AppException e) {
            throw terminal("Invalid config: " + e.getMessage(), e);
        }
        UUID kbId = source.kbId();
        UUID anchor = imports.selectAnchorIdBySource(source.id());
        if (anchor == null) {
            throw terminal("This source has no import anchor", null);
        }
        Run c = new Run(kbId, source.id(), runId, anchor, cfg);
        // 引擎与表结构：连不上是连接的事，原样上抛让任务框架重试
        DatasourcesService.EngineAndConn ec = datasources.engineAndConn(cfg.dataSourceId);
        String engine = ec.engine();
        List<SchemaColumn> schema = QueryEngines.engineFor(engine, ec.conn()).fetchSchema();
        c.onto = ImportOntology.load(jdbc, kbId);
        int created = 0;
        int updated = 0;
        int removed = 0;
        try {
            c.bound = binder.bind(cfg, schema, c.onto);
            c.knownAs = names.ensureKnownAs(kbId);
            // 每张表先读一行：列被删了、筛选条件写错了，在写任何东西之前就说清楚
            for (BoundTable bt : c.bound.tables()) {
                c.read(TableSourceSql.first(engine, bt.table(), 1));
            }
            // 三轮，每一轮都在所有表上做完才进下一轮：关系要指向另一张表的实体；一行消失了
            // 要不要撤事实，得看同一个合并实体上别的表还有没有活着的行
            for (BoundTable bt : c.bound.tables()) {
                TableCount tc = new TableCount(bt.table().table());
                c.counts.put(bt.table().table(), tc);
                phaseCompare(c, engine, bt, tc);
            }
            for (BoundTable bt : c.bound.tables()) {
                phaseVanished(c, bt, c.counts.get(bt.table().table()));
            }
            for (BoundTable bt : c.bound.tables()) {
                phaseLink(c, engine, bt, c.counts.get(bt.table().table()));
            }
            for (TableCount tc : c.counts.values()) {
                created += tc.created;
                updated += tc.updated;
                removed += tc.removed;
            }
        } catch (AppException e) {
            throw terminal(e.getMessage(), e);
        }
        if (created + updated + removed > 0) {
            // 与导入落完之后同一套后续：规则重算、公理检查、SHACL、名字向量
            importRunner.afterData(kbId);
        }
        sources.recordEntityCounts(runId, created, updated, removed, c.detail());
        if (created + updated + removed > 0) {
            events.emitGraph(kbId);
        }
        return new Result(created, updated, removed);
    }

    // ---- 第一轮 逐页比对 ----

    private void phaseCompare(Run c, String engine, BoundTable bt, TableCount tc) throws Exception {
        TableSourceConfig.Table t = bt.table();
        requireNoEmptyKey(c.read(TableSourceSql.nullKeyCount(engine, t)), t);
        List<JsonNode> cursor = null;
        long seen = 0;
        for (;;) {
            List<ObjectNode> page = c.read(TableSourceSql.page(engine, t, cursor));
            if (page.isEmpty()) {
                return;
            }
            seen += page.size();
            if (seen > MAX_ROWS) {
                throw terminal("More than " + MAX_ROWS + " rows in " + t.table()
                        + ": sync a subset with a filter", null);
            }
            applyPage(c, bt, tc, page);
            if (page.size() < TableSourceSql.PAGE) {
                return;
            }
            cursor = keyValues(t, page.get(page.size() - 1));
        }
    }

    /**
     * 主键为空的行按游标永远翻不到：开读之前先数一遍（{@link TableSourceSql#nullKeyCount} 的结果），
     * 有就报错，不悄悄跳过。
     */
    static void requireNoEmptyKey(List<ObjectNode> count, TableSourceConfig.Table t) {
        for (ObjectNode row : count) {
            long n = row.get("n").asLong();
            if (n > 0) {
                throw AppException.invalid("null_key", n + " rows in " + t.table()
                        + " have an empty primary key column");
            }
        }
    }

    private void applyPage(Run c, BoundTable bt, TableCount tc, List<ObjectNode> page) {
        TableSourceConfig.Table t = bt.table();
        List<String> keys = new ArrayList<>(page.size());
        for (ObjectNode row : page) {
            String key = TableSourceSql.rowKey(keyValues(t, row));
            if (keys.contains(key)) {
                throw terminal("Two rows share the primary key " + key + " in " + t.table(), null);
            }
            keys.add(key);
        }
        Map<String, State> states = rows.states(c.sourceId, t.table(), keys);
        List<Object[]> entityRows = new ArrayList<>();
        List<Object[]> nameRows = new ArrayList<>();
        List<Object[]> stateRows = new ArrayList<>();
        List<ChangedRow> changedRows = new ArrayList<>();
        List<String> unchanged = new ArrayList<>();
        List<Fact> facts = new ArrayList<>();
        List<UUID> reconciled = new ArrayList<>();
        tx.executeWithoutResult(status -> {
            for (int i = 0; i < page.size(); i++) {
                ObjectNode row = page.get(i);
                String key = keys.get(i);
                State st = states.get(key);
                String rawName = cellText(row.get(t.nameColumn()));
                if (rawName.isBlank()) {
                    // 没有名字当不了实体。上次有、这次名字空了：不记「见到」，第 ② 步按消失处理
                    tc.rowWithoutName++;
                    continue;
                }
                String name = Names.normalizeName(rawName);
                String hash = hash(t, row);
                if (st != null && st.rowHash().equals(hash) && !st.missing()) {
                    unchanged.add(key);
                    continue;
                }
                UUID entity;
                UUID rebind = null;
                if (st == null) {
                    entity = Uuids.nowV7();
                    tc.created++;
                } else {
                    // 变了，或消失后原样回来（事实上次已经撤了）：都按现在的行重写
                    entity = rows.survivor(st.entityId());
                    tc.updated++;
                    if (entity == null) {
                        // 实体行已经彻底没了（被别的路删了）：重新建一个，这一行改指向它
                        entity = rebind = Uuids.nowV7();
                    } else {
                        // 撤的是这个来源写给它的全部属性事实，不只是现在映射里的那几种：
                        // 改映射后不再映射的那一列也是它写的
                        for (UUID f : rows.ownedLiveFactsOfKind(c.kbId, c.anchor, entity,
                                "attribute", c.knownAs)) {
                            temporal.retractInTx(c.kbId, f);
                        }
                        if (!name.equals(rows.entityName(entity))) {
                            writes.updateEntity(c.kbId, entity, null, name);
                            // 名字是事实：新名字多一条，旧名字的留着当别名。这笔记在本来源名下——
                            // 行消失、来源删除时跟着撤，不留一个只有名字的空壳实体
                            rows.claimName(names.record(c.kbId, entity, name, null, null), c.anchor);
                        }
                    }
                    changedRows.add(new ChangedRow(key, hash, rebind));
                }
                if (st == null || rebind != null) {
                    entityRows.add(new Object[]{entity, c.kbId, bt.mapping().entityType().id(), name,
                            "human", null, null, c.anchor});
                    nameRows.add(new Object[]{Uuids.nowV7(), c.kbId, entity, c.knownAs, name,
                            c.anchor});
                }
                if (st == null) {
                    stateRows.add(new Object[]{c.sourceId, t.table(), key, hash, entity, c.runId,
                            t.hasRelations()});
                }
                for (BoundColumn col : bt.attributes()) {
                    JsonNode cell = row.get(col.column().column());
                    if (cell == null || cell.isNull()) {
                        continue;
                    }
                    Object[] mapped = EntityImportPlanner.mapLiteral(cellText(cell),
                            col.prop().datatype());
                    if (mapped == null) {
                        tc.valueMismatch++;
                        continue;
                    }
                    facts.add(new Fact(entity, col.prop(), (JsonNode) mapped[0], (Validity) mapped[1]));
                }
            }
            if (!entityRows.isEmpty()) {
                jdbc.batchUpdate("INSERT INTO entities (id, kb_id, type_id, canonical_name, "
                        + "type_source, specific_type, iri, import_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        entityRows);
                jdbc.batchUpdate("INSERT INTO facts (id, kb_id, subject_id, predicate_id, "
                                + "object_value, confidence, import_id) VALUES (?, ?, ?, ?, "
                                + "jsonb_build_object('value', ?::text), 1.0, ?)", nameRows);
            }
            rows.insert(stateRows);
            for (ChangedRow changed : changedRows) {
                rows.changed(c.sourceId, t.table(), changed.key(), changed.hash(), changed.rebind(),
                        c.runId, t.hasRelations());
            }
            rows.seen(c.sourceId, t.table(), unchanged, c.runId);
            List<Object[]> marks = new ArrayList<>();
            for (Fact f : facts) {
                GraphWriteService.FactWrite w = writes.insertOnTx(c.kbId, f.entity(), f.prop().id(),
                        null, f.value(), f.validity(), 1.0f);
                reconciled.add(w.id());
                if (w.created()) {
                    marks.add(new Object[]{c.anchor, w.id()});
                }
            }
            if (!marks.isEmpty()) {
                jdbc.batchUpdate("UPDATE facts SET import_id = ? WHERE id = ?", marks);
            }
        });
        if (!reconciled.isEmpty()) {
            temporal.reconcileFacts(c.kbId, reconciled);
        }
    }

    // ---- 第二轮 消失的行 ----

    private void phaseVanished(Run c, BoundTable bt, TableCount tc) {
        TableSourceConfig.Table t = bt.table();
        List<State> gone = rows.vanished(c.sourceId, t.table(), c.runId);
        if (gone.isEmpty()) {
            return;
        }
        int[] retracted = new int[1];
        tx.executeWithoutResult(status -> {
            for (State st : gone) {
                // 事实在合并时搬到了活着的那个实体上：顺着找过去撤
                UUID live = rows.survivor(st.entityId());
                if (live == null) {
                    continue;
                }
                // 这个来源里还有别的行也指着这个实体（表里的重复数据被人并成了一个）：实体上
                // 的事实分不清是哪一行的，都是活着的行的，不能撤
                if (rows.hasLiveRowReaching(c.sourceId, live, st.entityId())) {
                    continue;
                }
                for (UUID f : rows.ownedLiveFactsTouching(c.kbId, c.anchor, live)) {
                    if (temporal.retractInTx(c.kbId, f)) {
                        retracted[0]++;
                    }
                }
            }
        });
        if (retracted[0] > 0) {
            // 前提撤了，派生出来的跟着作废——不然「还有没有事实」会数到已经不该在的派生事实
            settleDerivations(c.kbId);
        }
        tx.executeWithoutResult(status -> {
            for (State st : gone) {
                // 这个来源建的、没被合并、已经没有任何事实：随行一起删（行状态随实体级联删）。
                // 别的来源还有它的事实，或人并过它：实体留着，这一行记上「已消失」
                if (rows.deletable(st.entityId(), c.anchor) && !rows.hasLiveFacts(c.kbId, st.entityId())) {
                    rows.deleteEntity(st.entityId());
                } else {
                    rows.markMissing(c.sourceId, t.table(), st.rowKey());
                    if (!st.merged() && !rows.hasLiveName(c.kbId, st.entityId(), c.knownAs)) {
                        // 实体留下，名字也得留下：召回靠现行的名字事实。原来那条是这个来源
                        // 写的、刚才撤了，补一条不属于任何来源的（并进别的实体的不算，名字在
                        // 那个实体上）
                        names.record(c.kbId, st.entityId(), rows.entityName(st.entityId()), null,
                                null);
                    }
                }
            }
        });
        tc.removed += gone.size();
    }

    // ---- 第三轮 连关系 ----

    private void phaseLink(Run c, String engine, BoundTable bt, TableCount tc) throws Exception {
        TableSourceConfig.Table t = bt.table();
        List<BoundColumn> relations = bt.relations();
        // 这张表已经一个关系列都不映射了（改映射去掉了）：待连的行只剩上次写的关系要撤
        String after = null;
        for (;;) {
            List<String> keys = rows.needsLink(c.sourceId, t.table(), after, TableSourceSql.PAGE);
            if (keys.isEmpty()) {
                return;
            }
            Map<String, List<JsonNode>> keyValues = new HashMap<>();
            for (String key : keys) {
                keyValues.put(key, parseKey(key));
            }
            Map<String, ObjectNode> byKey = new HashMap<>();
            if (!relations.isEmpty()) {
                for (ObjectNode row : c.read(TableSourceSql.byKeys(engine, t,
                        new ArrayList<>(keyValues.values())))) {
                    byKey.put(TableSourceSql.rowKey(keyValues(t, row)), row);
                }
            }
            Map<String, State> states = rows.states(c.sourceId, t.table(), keys);
            // 按名字连的：这一页里要找的名字先一次查出来
            Map<ImportOntology.Prop, Set<String>> wanted = new LinkedHashMap<>();
            for (BoundColumn col : relations) {
                if (!col.column().byKey()) {
                    for (ObjectNode row : byKey.values()) {
                        String text = cellText(row.get(col.column().column()));
                        if (!text.isBlank()) {
                            wanted.computeIfAbsent(col.prop(), p -> new HashSet<>())
                                    .add(TableImportPlanner.keyOf(text));
                        }
                    }
                }
            }
            Map<ImportOntology.Prop, Map<String, List<Named>>> found = new HashMap<>();
            wanted.forEach((prop, names) -> found.put(prop,
                    rows.findByName(c.kbId, names, familyOf(prop, c.onto))));
            List<UUID> reconciled = new ArrayList<>();
            tx.executeWithoutResult(status -> {
                List<Object[]> marks = new ArrayList<>();
                for (String key : keys) {
                    State st = states.get(key);
                    if (st == null) {
                        continue;
                    }
                    ObjectNode row = byKey.get(key);
                    UUID entity = rows.survivor(st.entityId());
                    if (entity == null) {
                        continue;
                    }
                    // 这一行变了：这个来源上次写给它的事实里，关系的全部撤掉（不限谓语——改映射
                    // 后不再映射的那一种也是它写的），按现在的行重连
                    for (UUID f : rows.ownedLiveFactsOfKind(c.kbId, c.anchor, entity, "relation",
                            c.knownAs)) {
                        temporal.retractInTx(c.kbId, f);
                    }
                    if (row == null) {
                        continue;
                    }
                    for (BoundColumn col : relations) {
                        JsonNode cell = row.get(col.column().column());
                        if (cell == null || cell.isNull()) {
                            continue;
                        }
                        UUID object;
                        if (col.column().byKey()) {
                            // 格子里的值就是目标那一行的身份键（JSON 写法两边一致）
                            object = rows.rowEntity(c.sourceId, col.column().table(), cell.toString());
                            if (object == null) {
                                tc.objectNotFound++;
                                continue;
                            }
                        } else {
                            String text = cellText(cell);
                            if (text.isBlank()) {
                                continue;
                            }
                            String nameKey = TableImportPlanner.keyOf(text);
                            List<Named> known = found.getOrDefault(col.prop(), Map.of())
                                    .getOrDefault(nameKey, List.of());
                            if (known.size() == 1) {
                                object = known.get(0).id();
                            } else if (known.size() > 1) {
                                // 好几个同名：不猜
                                tc.objectAmbiguous++;
                                continue;
                            } else if (col.prop().ranges().size() == 1) {
                                // 找不到、值域只有一个类：替它建一个。这次同步里已经为同一个
                                // 名字建过的不再建（与表格导入同一个口径：一个名字一个）
                                UUID range = col.prop().ranges().get(0);
                                object = c.loose.computeIfAbsent(range, r -> new HashMap<>())
                                        .get(nameKey);
                                if (object == null) {
                                    object = rows.createLooseEntity(c.kbId, range,
                                            Names.normalizeName(text), c.knownAs, c.anchor);
                                    c.loose.get(range).put(nameKey, object);
                                    tc.objectsCreated++;
                                }
                            } else {
                                // 找不到、值域有好几个类（或没声明）：定不了类型，不建
                                tc.objectNotFound++;
                                continue;
                            }
                        }
                        GraphWriteService.FactWrite w = writes.insertOnTx(c.kbId, entity,
                                col.prop().id(), object, null, Validity.empty(), 1.0f);
                        reconciled.add(w.id());
                        if (w.created()) {
                            marks.add(new Object[]{c.anchor, w.id()});
                        }
                        tc.relations++;
                    }
                }
                if (!marks.isEmpty()) {
                    jdbc.batchUpdate("UPDATE facts SET import_id = ? WHERE id = ?", marks);
                }
                rows.linked(c.sourceId, t.table(), keys);
            });
            if (!reconciled.isEmpty()) {
                temporal.reconcileFacts(c.kbId, reconciled);
            }
            after = keys.get(keys.size() - 1);
        }
    }

    // ---- 共用 ----

    /** 一次运行的上下文。 */
    private final class Run {
        final UUID kbId;
        final UUID sourceId;
        final UUID runId;
        final UUID anchor;
        final TableSourceConfig cfg;
        final Map<String, TableCount> counts = new LinkedHashMap<>();
        /** 这次同步里替缺失的宾语建过的实体：值域类 → 名字的身份键 → 实体。 */
        final Map<UUID, Map<String, UUID>> loose = new HashMap<>();
        UUID knownAs;
        ImportOntology.Snapshot onto;
        TableSourceBinder.Bound bound;

        Run(UUID kbId, UUID sourceId, UUID runId, UUID anchor, TableSourceConfig cfg) {
            this.kbId = kbId;
            this.sourceId = sourceId;
            this.runId = runId;
            this.anchor = anchor;
            this.cfg = cfg;
        }

        /** 读一批行：每行一个 JSON 对象，键是列名。 */
        List<ObjectNode> read(String sql) throws Exception {
            return reader.read(cfg.dataSourceId, sql);
        }

        ObjectNode detail() {
            ObjectNode n = JsonNodeFactory.instance.objectNode();
            ArrayNode tables = n.putArray("tables");
            counts.values().forEach(tc -> tables.add(tc.toJson()));
            return n;
        }
    }

    /** 这一行的主键值，按配置里主键列的顺序。 */
    static List<JsonNode> keyValues(TableSourceConfig.Table t, ObjectNode row) {
        List<JsonNode> out = new ArrayList<>(t.keyColumns().size());
        for (String column : t.keyColumns()) {
            out.add(row.get(column));
        }
        return out;
    }

    /** 身份键读回带类型的主键值（与 {@link TableSourceSql#rowKey} 相反）。 */
    private static List<JsonNode> parseKey(String rowKey) throws Exception {
        JsonNode node = JSON.readTree(rowKey);
        List<JsonNode> out = new ArrayList<>();
        if (node.isArray()) {
            node.forEach(out::add);
        } else {
            out.add(node);
        }
        return out;
    }

    /** 行内容的摘要：名字与每一个被映射的列。没映射的列变了不算变化。 */
    static String hash(TableSourceConfig.Table t, ObjectNode row) {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        md.update((t.nameColumn() + "=" + valueText(row.get(t.nameColumn())) + "\n")
                .getBytes(StandardCharsets.UTF_8));
        for (TableSourceConfig.Column c : t.columns()) {
            md.update((c.column() + "=" + valueText(row.get(c.column())) + "\n")
                    .getBytes(StandardCharsets.UTF_8));
        }
        return HexFormat.of().formatHex(md.digest());
    }

    static String valueText(JsonNode v) {
        return v == null || v.isNull() ? "null" : v.toString();
    }

    /** 一个格子当文字用：文本取原文，数与布尔取写法，JSON 列取序列化后的样子。 */
    static String cellText(JsonNode v) {
        if (v == null || v.isNull()) {
            return "";
        }
        return v.isTextual() ? v.textValue() : v.toString();
    }

    /** 关系的值域类（含下级）合在一起（与表格导入同口径）。 */
    static Set<UUID> familyOf(ImportOntology.Prop prop, ImportOntology.Snapshot onto) {
        Set<UUID> out = new HashSet<>();
        for (UUID range : prop.ranges()) {
            out.addAll(onto.family(range));
        }
        return out;
    }

    /**
     * 前提变了就重推一遍，让派生跟上——开关关着的库不推（与文档删除后的收尾同一段语义：
     * SourcesController#settleDerivations）。
     */
    private void settleDerivations(UUID kbId) {
        KbRow kb = kbs.selectById(kbId);
        if (kb != null && kb.materializeInferences()) {
            reasoning.materialize(kbId);
        }
    }

    /**
     * 不会因为重试而变好的失败。说明只写一遍：落进运行记录的失败文本是错误链逐层拼起来的
     * （{@link tech.seexun.jknow.common.jobs.JobFailures#chainText}），把原异常挂在 cause 上会
     * 同义反复（「X: X」）——原异常挂成 suppressed，只留给日志。
     */
    private static TerminalFailure terminal(String message, Throwable original) {
        TerminalFailure failure = new TerminalFailure(message, null);
        if (original != null) {
            failure.addSuppressed(original);
        }
        return failure;
    }
}
