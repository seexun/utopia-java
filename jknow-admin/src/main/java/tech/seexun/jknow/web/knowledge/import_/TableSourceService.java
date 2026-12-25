package tech.seexun.jknow.web.knowledge.import_;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.framework.web.service.PermissionService;
import tech.seexun.jknow.store.DatasourcesService;
import tech.seexun.jknow.store.JobsService;
import tech.seexun.jknow.store.NamesService;
import tech.seexun.jknow.store.ReasoningService;
import tech.seexun.jknow.store.SourcesService;
import tech.seexun.jknow.store.entity.DataSourceView;
import tech.seexun.jknow.store.entity.KbRow;
import tech.seexun.jknow.store.entity.SourceRow;
import tech.seexun.jknow.store.entity.UserRow;
import tech.seexun.jknow.store.mapper.DataImportsMapper;
import tech.seexun.jknow.store.mapper.KbMapper;
import tech.seexun.jknow.store.temporal.TemporalService;
import tech.seexun.jknow.web.knowledge.events.AppEventBus;
import tech.seexun.jknow.web.knowledge.import_.TableSourceBinder.BoundColumn;
import tech.seexun.jknow.web.knowledge.import_.TableSourceBinder.BoundTable;
import tech.seexun.jknow.web.knowledge.import_.TableSourceRows.EntityRow;
import tech.seexun.jknow.web.knowledge.import_.TableSourceRows.Named;
import tech.seexun.jknow.web.knowledge.import_.TableSourceRows.State;
import tech.seexun.jknow.web.knowledge.query.QueryEngines;
import tech.seexun.jknow.web.knowledge.query.SchemaColumn;
import tech.seexun.jknow.web.knowledge.query.SchemaSync;
import tech.seexun.jknow.web.knowledge.rbac.KbAccess;
import tech.seexun.jknow.web.knowledge.rbac.Role;

/**
 * 数据库表来源的接口面与守卫（V0127，原系统没有这个功能）：向导要的可选数据源、表结构、
 * 单表预演；来源的建 / 改 / 删（{@code kind = database} 时 {@code SourcesController} 转到这里）；
 * 右侧的实体列表；图谱重建后的重新排队。同步本体在 {@link TableSourceSync}。
 *
 * <p>权限统一为：库角色不低于编辑者，且有 {@code knowledge:ingest:edit} 与
 * {@code knowledge:graph:edit}——它往图谱里写实，与表格导入同一个门槛。
 */
@Service
public class TableSourceService {

    static final String INGEST_EDIT = "knowledge:ingest:edit";
    static final String GRAPH_EDIT = "knowledge:graph:edit";
    /** 挂载数据源的门槛（与「库设置 → 数据源」里点挂载同一步）。 */
    static final String SETTINGS_EDIT = "knowledge:settings:edit";

    /** 预演最多扫这么多行（查询通道的单页上限）；样例与问题清单各有一个小得多的上限。 */
    static final int PREVIEW_ROWS = TableSourceSql.PAGE;
    static final int PREVIEW_SAMPLE = 20;
    static final int PREVIEW_PROBLEMS = 50;

    static final int PAGE_SIZE = 20;
    static final int PAGE_SIZE_MAX = 100;

    private static final ObjectMapper JSON = new ObjectMapper();

    /** 一个数据源的引擎与读出来的全部列。 */
    record Schema(String engine, List<SchemaColumn> columns) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final SourcesService sources;
    private final DatasourcesService datasources;
    private final DataImportsMapper imports;
    private final JobsService jobs;
    private final TableSourceReader reader;
    private final TableSourceBinder binder;
    private final TableSourceRows rows;
    private final TemporalService temporal;
    private final NamesService names;
    private final ReasoningService reasoning;
    private final KbMapper kbs;
    private final KbAccess rbac;
    private final PermissionService perms;
    private final AppEventBus events;

    public TableSourceService(JdbcTemplate jdbc, PlatformTransactionManager txManager,
                              SourcesService sources, DatasourcesService datasources,
                              DataImportsMapper imports, JobsService jobs, TableSourceReader reader,
                              TableSourceBinder binder, TableSourceRows rows,
                              TemporalService temporal, NamesService names, ReasoningService reasoning,
                              KbMapper kbs,
                              KbAccess rbac, PermissionService perms, AppEventBus events) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.sources = sources;
        this.datasources = datasources;
        this.imports = imports;
        this.jobs = jobs;
        this.reader = reader;
        this.binder = binder;
        this.rows = rows;
        this.temporal = temporal;
        this.names = names;
        this.reasoning = reasoning;
        this.kbs = kbs;
        this.rbac = rbac;
        this.perms = perms;
        this.events = events;
    }

    // ---- 向导 ----

    /**
     * 向导第一步的下拉：本库已挂载的数据源；能挂载的人（库管理员）还能看到授给了本工作区、
     * 还没挂载的——建来源时顺手挂上。
     */
    public ObjectNode options(KbRow kb, UserRow user) {
        Set<UUID> mounted = new HashSet<>();
        Map<UUID, DataSourceView> all = new LinkedHashMap<>();
        for (DataSourceView d : datasources.mounted(kb.id())) {
            mounted.add(d.id());
            all.put(d.id(), d);
        }
        if (canMount(kb, user)) {
            for (DataSourceView d : datasources.grantedToWorkspace(kb.workspaceId())) {
                all.putIfAbsent(d.id(), d);
            }
        }
        ObjectNode out = JSON.createObjectNode();
        ArrayNode arr = out.putArray("datasources");
        for (DataSourceView d : all.values()) {
            ObjectNode n = arr.addObject();
            n.put("id", d.id().toString());
            n.put("name", d.name());
            n.put("engine", d.engine());
            n.put("summary", d.summary());
            n.put("mounted", mounted.contains(d.id()));
        }
        return out;
    }

    /**
     * 一个数据源的表与列，按表归拢。表名是 {@code schema.table}，列保持读出来的顺序。
     * 表的注释跟着表走（PostgreSQL、MySQL 读得出，别的引擎是 null）。
     */
    public ObjectNode schema(KbRow kb, UserRow user, UUID dataSourceId) {
        requireAccessible(kb, user, dataSourceId);
        Schema schema = readSchema(dataSourceId);
        ObjectNode out = JSON.createObjectNode();
        out.put("engine", schema.engine());
        Map<String, List<ObjectNode>> tables = new LinkedHashMap<>();
        for (SchemaColumn c : schema.columns()) {
            List<ObjectNode> columns = tables.computeIfAbsent(TableSourceBinder.tableKey(c),
                    k -> new ArrayList<>());
            ObjectNode n = JSON.createObjectNode();
            n.put("name", c.column());
            n.put("type", c.dataType());
            n.put("comment", c.comment());
            n.put("primary_key", c.isPrimaryKey());
            n.put("references_table", c.referencesTable());
            columns.add(n);
        }
        Map<String, String> comments = tableComments(dataSourceId, schema.engine(), tables.keySet());
        ArrayNode arr = out.putArray("tables");
        tables.forEach((table, columns) -> {
            ObjectNode t = arr.addObject();
            t.put("table", table);
            t.put("comment", comments.get(table));
            ArrayNode cols = t.putArray("columns");
            columns.forEach(cols::add);
        });
        return out;
    }

    /**
     * 各表的注释，没写注释的表不在结果里。查询通道一次最多回一页（{@link TableSourceSql#PAGE} 行）：
     * 表多的数据源分几批问，后几批的注释不丢。
     */
    private Map<String, String> tableComments(UUID dataSourceId, String engine, Set<String> tableKeys) {
        boolean mysql = "mysql".equals(engine);
        if (!mysql && !"postgres".equals(engine)) {
            return Map.of();
        }
        List<String> keys = new ArrayList<>();
        for (String key : tableKeys) {
            if (key.indexOf('.') > 0) {
                keys.add(key);
            }
        }
        Map<String, String> out = new HashMap<>();
        for (int from = 0; from < keys.size(); from += TableSourceSql.PAGE) {
            List<String> where = new ArrayList<>();
            for (String key : keys.subList(from, Math.min(from + TableSourceSql.PAGE, keys.size()))) {
                int dot = key.indexOf('.');
                String schema = literal(key.substring(0, dot));
                String table = literal(key.substring(dot + 1));
                where.add("(" + (mysql ? "table_schema = " : "n.nspname = ") + schema
                        + " AND " + (mysql ? "table_name = " : "c.relname = ") + table + ")");
            }
            String sql = mysql
                    ? "SELECT CAST(table_schema AS CHAR) AS t_schema, CAST(table_name AS CHAR) AS t_name, "
                            + "CAST(table_comment AS CHAR) AS t_comment, CAST(table_type AS CHAR) AS t_type "
                            + "FROM information_schema.tables WHERE " + String.join(" OR ", where)
                    : "SELECT n.nspname AS t_schema, c.relname AS t_name, "
                            + "obj_description(c.oid, 'pg_class') AS t_comment, 'BASE TABLE' AS t_type "
                            + "FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace "
                            + "WHERE c.relkind IN ('r', 'v', 'm', 'p') AND " + String.join(" OR ", where);
            for (ObjectNode row : readRows(dataSourceId, sql)) {
                String comment = row.path("t_comment").isTextual()
                        ? row.path("t_comment").textValue().trim() : "";
                // MySQL 给视图的 table_comment 固定写 VIEW，不是谁写的注释
                boolean placeholder = "VIEW".equals(row.path("t_type").asText()) && "VIEW".equals(comment);
                if (!comment.isEmpty() && !placeholder) {
                    out.put(row.path("t_schema").asText() + "." + row.path("t_name").asText(), comment);
                }
            }
        }
        return out;
    }

    private static String literal(String s) {
        return "'" + s.replace("'", "''") + "'";
    }

    /**
     * 映射一步要的两样：能选的实体类；带了 {@code entityType} 再给这个类能映射的属性与关系
     * （与表格导入的预览同一个口径——两边下拉里的选项一致）。
     */
    public ObjectNode ontology(UUID kbId, String entityType) {
        ObjectNode out = JSON.createObjectNode();
        ArrayNode types = out.putArray("entity_types");
        jdbc.query("SELECT key, label FROM entity_types WHERE kb_id = ? ORDER BY key",
                rs -> {
                    ObjectNode t = types.addObject();
                    t.put("key", rs.getString("key"));
                    t.put("label", rs.getString("label"));
                }, kbId);
        if (entityType != null && !entityType.isBlank()) {
            ImportOntology.Snapshot onto = ImportOntology.load(jdbc, kbId);
            ArrayNode targets = TableImportService.targets(jdbc, kbId, onto, entityType);
            // 关系的值域（含下级类）写成类的 key：向导给「按主键连接」挑默认的目标表时用——
            // 值域是哪个类，就指到映射成那个类的表上，而不是来源里的第一张表
            for (JsonNode t : targets) {
                if (!"relation".equals(t.path("kind").asText())) {
                    continue;
                }
                ImportOntology.Prop p = onto.propsByKey().get(t.path("key").asText());
                ArrayNode ranges = ((ObjectNode) t).putArray("ranges");
                if (p != null) {
                    for (UUID range : p.ranges()) {
                        for (UUID id : onto.family(range)) {
                            String key = classKey(onto, id);
                            if (key != null) {
                                ranges.add(key);
                            }
                        }
                    }
                }
            }
            out.set("targets", targets);
        }
        return out;
    }

    private static String classKey(ImportOntology.Snapshot onto, UUID id) {
        for (ImportOntology.Clazz c : onto.classesByKey().values()) {
            if (c.id().equals(id)) {
                return c.key();
            }
        }
        return null;
    }

    /**
     * 单表预演：读最前面的一页，按同步同一套规则算会建多少、哪些格子有问题、主键有没有重复。
     * 只读不写。带了 {@code source_id} 是改映射时的预演——与这个来源上次存的行比对。
     * 映射还没配齐（刚勾上这张表）就只读最前面几行给向导看样子，不算账（{@code counts} 为 null）。
     *
     * <p>请求里的 {@code tables} 是本来源里<b>其余几张表</b>现在的映射（向导每次都带）：按主键连的
     * 关系指着它们，要对着它们校验。新建时来源还不存在，只能从这里知道；没带、又是改映射，
     * 就退到这个来源存着的那份配置。
     */
    public ObjectNode preview(KbRow kb, UserRow user, JsonNode body) {
        UUID dataSourceId = uuid(body.get("data_source_id"), "data_source_id");
        requireAccessible(kb, user, dataSourceId);
        TableSourceConfig.Table table = TableSourceConfig.parseTable(body.get("table"));
        UUID sourceId = body.hasNonNull("source_id") ? uuid(body.get("source_id"), "source_id") : null;
        SourceRow source = null;
        if (sourceId != null) {
            source = sources.require(sourceId);
            if (!source.kbId().equals(kb.id()) || !TableSourceConfig.KIND.equals(source.kind())) {
                throw AppException.NOT_FOUND;
            }
        }
        List<TableSourceConfig.Table> others = new ArrayList<>();
        JsonNode siblings = body.get("tables");
        if (siblings != null && !siblings.isNull()) {
            if (!siblings.isArray()) {
                throw AppException.invalid("bad_mapping", "tables must be an array");
            }
            for (JsonNode t : siblings) {
                others.add(TableSourceConfig.parseTable(t));
            }
        } else if (source != null) {
            others.addAll(TableSourceConfig.parse(source.config()).tables);
        }
        Schema schema = readSchema(dataSourceId);
        boolean mapped = !table.keyColumns().isEmpty() && table.entityType() != null
                && table.nameColumn() != null && !table.columns().isEmpty();
        if (!mapped) {
            List<ObjectNode> rows = readRows(dataSourceId,
                    TableSourceSql.sample(schema.engine(), table.table(), PREVIEW_SAMPLE));
            ObjectNode out = JSON.createObjectNode();
            out.put("table", table.table());
            out.put("scanned", rows.size());
            out.put("truncated", false);
            ArrayNode sample = out.putArray("sample");
            rows.forEach(sample::add);
            out.putNull("counts");
            out.putArray("problems");
            out.put("problems_truncated", false);
            return out;
        }
        ImportOntology.Snapshot onto = ImportOntology.load(jdbc, kb.id());
        BoundTable bound = binder.bindFirst(TableSourceConfig.of(dataSourceId, table, others),
                schema.columns(), onto);
        TableSourceSync.requireNoEmptyKey(readRows(dataSourceId,
                TableSourceSql.nullKeyCount(schema.engine(), table)), table);
        // 样例读整行：还没映射的列也得让人看见长什么样
        List<ObjectNode> page = readRows(dataSourceId,
                TableSourceSql.firstAll(schema.engine(), table, PREVIEW_ROWS));
        return previewOf(kb.id(), bound, onto, sourceId, page);
    }

    /** 读一批行，把连接类的错说成「数据源读不出来」。 */
    private List<ObjectNode> readRows(UUID dataSourceId, String sql) {
        try {
            return reader.read(dataSourceId, sql);
        } catch (SQLException e) {
            throw unreachable(e);
        } catch (AppException e) {
            throw e;
        } catch (Exception e) {
            throw AppException.other(String.valueOf(e.getMessage()), e);
        }
    }

    /** 预演的账：与同步逐页比对同一套判法，只是不写。 */
    private ObjectNode previewOf(UUID kbId, BoundTable bt, ImportOntology.Snapshot onto,
                                 UUID sourceId, List<ObjectNode> page) {
        TableSourceConfig.Table t = bt.table();
        List<String> keys = new ArrayList<>(page.size());
        Set<String> distinct = new HashSet<>();
        for (int i = 0; i < page.size(); i++) {
            String key = TableSourceSql.rowKey(TableSourceSync.keyValues(t, page.get(i)));
            if (!distinct.add(key)) {
                throw AppException.invalid("duplicate_key",
                        "Two rows share the primary key " + key + " in " + t.table());
            }
            keys.add(key);
        }
        Map<String, State> states = sourceId == null ? Map.of() : rows.states(sourceId, t.table(), keys);
        Map<ImportOntology.Prop, Set<String>> wanted = new LinkedHashMap<>();
        for (BoundColumn col : bt.relations()) {
            if (!col.column().byKey()) {
                for (ObjectNode row : page) {
                    String text = TableSourceSync.cellText(row.get(col.column().column()));
                    if (!text.isBlank()) {
                        wanted.computeIfAbsent(col.prop(), p -> new HashSet<>())
                                .add(TableImportPlanner.keyOf(text));
                    }
                }
            }
        }
        Map<ImportOntology.Prop, Map<String, List<Named>>> found = new HashMap<>();
        wanted.forEach((prop, names) -> found.put(prop,
                rows.findByName(kbId, names, TableSourceSync.familyOf(prop, onto))));

        ObjectNode out = JSON.createObjectNode();
        out.put("table", t.table());
        out.put("scanned", page.size());
        out.put("truncated", page.size() >= PREVIEW_ROWS);
        ArrayNode sample = out.putArray("sample");
        ObjectNode counts = out.putObject("counts");
        ArrayNode problems = out.putArray("problems");
        int[] problemCount = new int[1];
        TableSourceSync.TableCount tc = new TableSourceSync.TableCount(t.table());
        Set<String> loose = new HashSet<>();
        for (int i = 0; i < page.size(); i++) {
            ObjectNode row = page.get(i);
            if (i < PREVIEW_SAMPLE) {
                sample.add(row);
            }
            String rawName = TableSourceSync.cellText(row.get(t.nameColumn()));
            if (rawName.isBlank()) {
                tc.rowWithoutName++;
                problem(problems, problemCount, i, t.nameColumn(), "row_without_name");
                continue;
            }
            State st = states.get(keys.get(i));
            String hash = TableSourceSync.hash(t, row);
            if (st == null) {
                tc.created++;
            } else if (!st.rowHash().equals(hash) || st.missing()) {
                tc.updated++;
            }
            for (BoundColumn col : bt.attributes()) {
                JsonNode cell = row.get(col.column().column());
                if (cell == null || cell.isNull()) {
                    continue;
                }
                if (EntityImportPlanner.mapLiteral(TableSourceSync.cellText(cell),
                        col.prop().datatype()) == null) {
                    tc.valueMismatch++;
                    problem(problems, problemCount, i, col.column().column(), "value_mismatch");
                }
            }
            for (BoundColumn col : bt.relations()) {
                JsonNode cell = row.get(col.column().column());
                if (cell == null || cell.isNull()) {
                    continue;
                }
                if (col.column().byKey()) {
                    // 目标表的行要等同步落了才在库里：新建时这里不判，改映射时按已存的行判
                    if (sourceId != null
                            && rows.rowEntity(sourceId, col.column().table(), cell.toString()) == null) {
                        tc.objectNotFound++;
                        problem(problems, problemCount, i, col.column().column(), "object_not_found");
                    } else {
                        tc.relations++;
                    }
                    continue;
                }
                String text = TableSourceSync.cellText(cell);
                if (text.isBlank()) {
                    continue;
                }
                String nameKey = TableImportPlanner.keyOf(text);
                List<Named> known = found.getOrDefault(col.prop(), Map.of())
                        .getOrDefault(nameKey, List.of());
                if (known.size() == 1) {
                    tc.relations++;
                } else if (known.size() > 1) {
                    tc.objectAmbiguous++;
                    problem(problems, problemCount, i, col.column().column(), "object_ambiguous");
                } else if (col.prop().ranges().size() == 1) {
                    tc.relations++;
                    if (loose.add(col.prop().ranges().get(0) + "/" + nameKey)) {
                        tc.objectsCreated++;
                    }
                } else {
                    tc.objectNotFound++;
                    problem(problems, problemCount, i, col.column().column(), "object_not_found");
                }
            }
        }
        ObjectNode c = tc.toJson();
        c.remove("removed");
        counts.setAll(c);
        out.put("problems_truncated", problemCount[0] > PREVIEW_PROBLEMS);
        return out;
    }

    // ---- 来源的建 / 改 / 删 ----

    /**
     * 建一个数据库来源：配置对上数据源的表结构、表的列、本库的本体，每张表读得出一行，
     * 再落来源与它的导入锚点。名字没填就用数据源的名字。
     */
    public SourceRow create(KbRow kb, UserRow user, String name, JsonNode config, String icon,
                            Integer syncIntervalMinutes, String syncCron) {
        TableSourceConfig cfg = TableSourceConfig.parse(config);
        DataSourceView ds = ensureMounted(kb, user, cfg.dataSourceId);
        verify(cfg, kb.id());
        String sourceName = name == null || name.isBlank() ? ds.name() : name;
        ObjectNode normalized = cfg.toJson();
        return tx.execute(status -> {
            SourceRow source = sources.create(kb.id(), TableSourceConfig.KIND, sourceName,
                    normalized, icon, syncIntervalMinutes, syncCron);
            imports.insertAnchor(Uuids.nowV7(), kb.id(), source.id(), sha256(normalized),
                    source.name(), user.id(), normalized);
            return source;
        });
    }

    /**
     * 改一个数据库来源。带了 {@code config} 就是改映射：同步进行中不接受（正在写的那一轮
     * 用的是旧映射），改之前对着最新的表结构再校验一遍；只改名字或同步计划不受同步影响。
     * 映射真的变了就与建好一样立即同步一次——不然保存之后图谱里还是旧映射的样子。
     */
    public SourceRow update(KbRow kb, UserRow user, SourceRow existing, String name, JsonNode config,
                            String icon, Integer syncIntervalMinutes, String syncCron,
                            boolean scheduleTouched) {
        if (config == null) {
            return renameAnchor(kb.id(), user, existing,
                    sources.update(existing.id(), name, null, icon, syncIntervalMinutes,
                            syncCron, scheduleTouched));
        }
        if (!config.isObject()) {
            throw AppException.invalid("bad_mapping", "config must be a JSON object");
        }
        requireNotSyncing(existing);
        TableSourceConfig cfg = TableSourceConfig.parse(config);
        ensureMounted(kb, user, cfg.dataSourceId);
        TableSourceBinder.Bound bound = verify(cfg, kb.id());
        ObjectNode normalized = cfg.toJson();
        // 比对出哪几张表的映射变了、哪几张表被去掉
        Map<String, JsonNode> oldTables = tablesByName(TableSourceConfig.parse(existing.config()).toJson());
        Map<String, JsonNode> newTables = tablesByName(normalized);
        List<String> rewritten = new ArrayList<>();
        for (TableSourceBinder.BoundTable bt : bound.tables()) {
            if (!Objects.equals(oldTables.get(bt.table().table()), newTables.get(bt.table().table()))) {
                rewritten.add(bt.table().table());
            }
        }
        List<String> dropped = new ArrayList<>(oldTables.keySet());
        dropped.removeAll(newTables.keySet());
        SourceRow row = tx.execute(status -> {
            SourceRow saved = sources.update(existing.id(), name, normalized, icon,
                    syncIntervalMinutes, syncCron, scheduleTouched);
            imports.updateAnchor(existing.id(), saved.name(), normalized, user.id());
            applyMappingChange(existing.id(), kb.id(), bound, rewritten, oldTables, dropped);
            return saved;
        });
        if (!rewritten.isEmpty() || !dropped.isEmpty()) {
            sources.markQueued(existing.id());
            jobs.enqueue("sync_source",
                    JSON.createObjectNode().put("source_id", existing.id().toString()));
        }
        return row;
    }

    /** 配置里的表按表名归拢（归一后的 JSON，拿来比对改没改）。 */
    private static Map<String, JsonNode> tablesByName(JsonNode config) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        for (JsonNode t : config.get("tables")) {
            out.put(t.get("table").asText(), t);
        }
        return out;
    }

    /**
     * 改映射落库的收尾（与保存同一个事务）：
     * <ul>
     *   <li>映射变了的表——行摘要清空、标上关系待连，下一轮同步整表重写（摘要只算映射了的列，
     *       改名称列、改关系的连法、去掉一列都不会动它）；映射里换了类的，这张表的实体当场
     *       换成新的类；</li>
     *   <li>去掉的表——它同步进来的东西跟着清，口径与删来源一样，只是不等下一次同步。</li>
     * </ul>
     */
    private void applyMappingChange(UUID sourceId, UUID kbId, TableSourceBinder.Bound bound,
                                    List<String> rewritten, Map<String, JsonNode> oldTables,
                                    List<String> dropped) {
        for (String table : rewritten) {
            rows.invalidateHashes(sourceId, table);
        }
        for (TableSourceBinder.BoundTable bt : bound.tables()) {
            JsonNode was = oldTables.get(bt.table().table());
            String oldType = was == null ? null : was.path("entity_type").asText(null);
            if (rewritten.contains(bt.table().table())
                    && !bt.mapping().entityType().key().equals(oldType)) {
                rows.retype(sourceId, bt.table().table(), bt.mapping().entityType().id());
            }
        }
        forgetTables(kbId, sourceId, imports.selectAnchorIdBySource(sourceId), dropped);
    }

    /**
     * 去掉的那几张表同步进来的东西跟着清：它写的事实全撤；它建的实体里已经没有事实、也没被
     * 合并过的删掉；别的来源还有它的事实、或人并过的留着（保住名字，召回靠它）。
     */
    private void forgetTables(UUID kbId, UUID sourceId, UUID anchor, List<String> tables) {
        if (tables.isEmpty()) {
            return;
        }
        List<UUID> entities = rows.rowEntities(sourceId, tables);
        rows.deleteRows(sourceId, tables);
        Map<UUID, UUID> liveOf = new HashMap<>();
        boolean retracted = false;
        for (UUID id : entities) {
            // 事实在合并时搬到了活着的那个实体上：顺着找过去撤
            UUID live = rows.survivor(id);
            liveOf.put(id, live);
            // 这个来源里还有别的行指着这个实体（并进来的）：事实是活着的行的，不撤
            if (live != null && !rows.hasLiveRowReaching(sourceId, live, null)) {
                for (UUID f : rows.ownedLiveFactsTouching(kbId, anchor, live)) {
                    retracted |= temporal.retractInTx(kbId, f);
                }
            }
        }
        if (retracted) {
            settleDerivations(kbId);
        }
        UUID knownAs = names.ensureKnownAs(kbId);
        for (UUID id : entities) {
            if (!id.equals(liveOf.get(id))) {
                // 并进别的实体的：名字在那个实体上，这里不动
                continue;
            }
            if (rows.deletable(id, anchor) && !rows.hasLiveFacts(kbId, id)) {
                rows.deleteEntity(id);
            } else if (!rows.hasLiveName(kbId, id, knownAs)) {
                names.record(kbId, id, rows.entityName(id), null, null);
            }
        }
    }

    /**
     * 删一个数据库来源：<b>先清掉它同步进来的东西</b>——它写的事实全部撤回；它建的实体里
     * 已经没有任何事实、也没被合并过的删掉（行状态随实体级联）；被别的来源写进了事实的、
     * 人并过的，实体留着。最后删来源本身（锚点随之外键级联删除）。清完重推一遍、发图谱事件。
     */
    public void delete(UUID kbId, SourceRow source) {
        requireNotSyncing(source);
        UUID anchor = imports.selectAnchorIdBySource(source.id());
        if (anchor != null) {
            List<UUID> facts = rows.ownedLiveFactIds(kbId, anchor);
            if (!facts.isEmpty()) {
                tx.executeWithoutResult(status -> {
                    for (UUID id : facts) {
                        temporal.retractInTx(kbId, id);
                    }
                });
                settleDerivations(kbId);
            }
            tx.executeWithoutResult(status -> rows.deleteOrphans(kbId, anchor));
            // 留下来的实体（别的来源还有它的事实、或被人并过）保住自己的名字：召回靠现行的
            // 名字事实，原来那条是这个来源写的、刚才撤了
            UUID knownAs = names.ensureKnownAs(kbId);
            for (Named e : rows.ownedEntities(kbId, anchor)) {
                if (!rows.hasLiveName(kbId, e.id(), knownAs)) {
                    names.record(kbId, e.id(), e.name(), null, null);
                }
            }
        }
        sources.delete(source.id());
        events.emitGraph(kbId);
    }

    /** 图谱重建清空图层之后：数据库来源的状态置回「从未同步」，逐个重新排队（数据在数据库里，不花模型调用）。 */
    public int resyncAfterRebuild(UUID kbId) {
        int queued = 0;
        for (SourceRow source : sources.databaseSourcesOf(kbId)) {
            sources.resetSyncState(source.id());
            sources.markQueued(source.id());
            jobs.enqueue("sync_source", JSON.createObjectNode().put("source_id", source.id().toString()));
            queued++;
        }
        return queued;
    }

    // ---- 实体列表 ----

    /**
     * 这个实体是不是数据库来源的某一行同步进来的：是就带回来源与表（实体面板据此打「数据表」
     * 标记、链回来源），不是返回 null。
     */
    public ObjectNode originOf(UUID kbId, UUID entityId) {
        List<ObjectNode> found = jdbc.query("SELECT s.id, s.name, r.table_key FROM source_table_rows r "
                        + "JOIN sources s ON s.id = r.source_id WHERE r.entity_id = ? AND s.kb_id = ?",
                (rs, i) -> {
                    ObjectNode n = JSON.createObjectNode();
                    n.put("source_id", rs.getObject("id", UUID.class).toString());
                    n.put("source_name", rs.getString("name"));
                    n.put("table", rs.getString("table_key"));
                    return n;
                }, entityId, kbId);
        return found.isEmpty() ? null : found.get(0);
    }

    /** 右侧的实体列表：按名称模糊、按类的 key、按表筛，分页。 */
    public ObjectNode entities(SourceRow source, String q, String typeKey, String tableKey,
                               int page, int size) {
        int p = Math.max(page, 1);
        int s = size <= 0 ? PAGE_SIZE : Math.min(size, PAGE_SIZE_MAX);
        ObjectNode out = JSON.createObjectNode();
        ArrayNode arr = out.putArray("entities");
        for (EntityRow e : rows.entities(source.id(), q, typeKey, tableKey, (p - 1) * s, s)) {
            ObjectNode n = arr.addObject();
            n.put("id", e.id().toString());
            n.put("name", e.name());
            n.put("type_key", e.typeKey());
            n.put("type_label", e.typeLabel());
            n.put("table", e.table());
            n.put("updated_at", e.updatedAt().toString());
        }
        out.put("total", rows.countEntities(source.id(), q, typeKey, tableKey));
        out.put("page", p);
        out.put("size", s);
        return out;
    }

    // ==== 共用 ====

    /** 能不能替这个人挂载数据源：与「库设置 → 数据源」里点挂载同一个门槛。 */
    private boolean canMount(KbRow kb, UserRow user) {
        return rbac.kbRole(user, kb).rank() >= Role.ADMIN.rank() && perms.hasPermi(SETTINGS_EDIT);
    }

    /**
     * 这个数据源这个库用得了吗：已挂载，或者这个人本来就能挂（只看不写——看表结构与预演
     * 不留副作用，真挂载发生在建来源那一步）。都不然 422 {@code source_not_mounted}。
     */
    private void requireAccessible(KbRow kb, UserRow user, UUID dataSourceId) {
        if (isMounted(kb.id(), dataSourceId)) {
            return;
        }
        if (canMount(kb, user) && datasources.isGranted(kb.id(), dataSourceId)) {
            return;
        }
        throw notMounted();
    }

    /**
     * 同上，但没挂载而这个人能挂时就地挂上：建 / 改数据库来源与挂载数据源是一件事的两步，
     * 不然建完第一个同步就因为读不到表而失败。
     */
    private DataSourceView ensureMounted(KbRow kb, UserRow user, UUID dataSourceId) {
        for (DataSourceView d : datasources.mounted(kb.id())) {
            if (d.id().equals(dataSourceId)) {
                return d;
            }
        }
        if (canMount(kb, user) && datasources.isGranted(kb.id(), dataSourceId)) {
            datasources.mount(kb.id(), dataSourceId);
            for (DataSourceView d : datasources.grantedToWorkspace(kb.workspaceId())) {
                if (d.id().equals(dataSourceId)) {
                    return d;
                }
            }
        }
        throw notMounted();
    }

    private boolean isMounted(UUID kbId, UUID dataSourceId) {
        return datasources.mounted(kbId).stream().anyMatch(d -> d.id().equals(dataSourceId));
    }

    private static AppException notMounted() {
        return AppException.invalid("source_not_mounted",
                "This data source is not mounted to this knowledge base");
    }

    private Schema readSchema(UUID dataSourceId) {
        DatasourcesService.EngineAndConn ec = datasources.engineAndConn(dataSourceId);
        List<SchemaColumn> columns;
        try {
            columns = QueryEngines.engineFor(ec.engine(), ec.conn()).fetchSchema();
        } catch (Exception e) {
            // 与「刷新结构」同一个出口：连接串或权限的事，回给点按钮的人 422 带引擎原话
            throw AppException.invalidDetail("schema_sync_failed",
                    "The data source's schema could not be read",
                    SchemaSync.bounded(String.valueOf(e.getMessage()), 600));
        }
        return new Schema(ec.engine(), columns);
    }

    /** 对上表结构与本体，再每张表读一行：列被删了、筛选条件写错了，在落库之前就说清楚。 */
    private TableSourceBinder.Bound verify(TableSourceConfig cfg, UUID kbId) {
        Schema schema = readSchema(cfg.dataSourceId);
        TableSourceBinder.Bound bound = binder.bind(cfg, schema.columns(),
                ImportOntology.load(jdbc, kbId));
        for (TableSourceConfig.Table t : cfg.tables) {
            TableSourceSync.requireNoEmptyKey(
                    readRows(cfg.dataSourceId, TableSourceSql.nullKeyCount(schema.engine(), t)), t);
            readRows(cfg.dataSourceId, TableSourceSql.first(schema.engine(), t, 1));
        }
        return bound;
    }

    /** 连接断了、超时这类：不是这个人配置的错，但要说清楚是数据源读不出来。 */
    private static AppException unreachable(SQLException e) {
        return AppException.invalidDetail("data_source_unreachable",
                "The data source could not be read",
                SchemaSync.bounded(String.valueOf(e.getMessage()), 600));
    }

    /** 同步进行中不改映射、不删：正在写的那一轮用的是旧映射、旧行状态。 */
    private static void requireNotSyncing(SourceRow source) {
        if ("queued".equals(source.lastSyncStatus()) || "running".equals(source.lastSyncStatus())) {
            throw AppException.invalid("source_syncing",
                    "This source is syncing; try again when the sync finishes");
        }
    }

    private SourceRow renameAnchor(UUID kbId, UserRow user, SourceRow existing, SourceRow row) {
        if (row.name() != null && !row.name().equals(existing.name())) {
            imports.updateAnchor(existing.id(), row.name(), null, user.id());
        }
        return row;
    }

    /** 前提变了就重推一遍，让派生跟上——开关关着的库不推（与文档删除后的收尾同一段语义）。 */
    private void settleDerivations(UUID kbId) {
        KbRow kb = kbs.selectById(kbId);
        if (kb != null && kb.materializeInferences()) {
            reasoning.materialize(kbId);
        }
    }

    private static UUID uuid(JsonNode node, String field) {
        if (node == null || !node.isTextual()) {
            throw AppException.invalid("bad_mapping", field + " must be a UUID");
        }
        try {
            return UUID.fromString(node.asText());
        } catch (IllegalArgumentException e) {
            throw AppException.invalid("bad_mapping", field + " must be a UUID");
        }
    }

    private static String sha256(JsonNode node) {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        return HexFormat.of().formatHex(
                md.digest(node.toString().getBytes(StandardCharsets.UTF_8)));
    }

    /** 问题清单最多列 {@link #PREVIEW_PROBLEMS} 条，{@code total} 一直往上数（判断有没有截掉）。 */
    private static void problem(ArrayNode problems, int[] total, int row, String column,
                                String reason) {
        total[0]++;
        if (problems.size() < PREVIEW_PROBLEMS) {
            ObjectNode n = problems.addObject();
            n.put("row", row + 1);
            n.put("column", column);
            n.put("reason", reason);
        }
    }
}
