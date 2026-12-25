package tech.seexun.jknow.web.knowledge.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.common.core.domain.entity.SysUser;
import tech.seexun.jknow.common.core.domain.model.LoginUser;
import tech.seexun.jknow.common.jobs.TerminalFailure;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.DatasourcesService;
import tech.seexun.jknow.store.GraphWriteService;
import tech.seexun.jknow.store.JobsService;
import tech.seexun.jknow.store.OntologyService;
import tech.seexun.jknow.store.ResolutionService;
import tech.seexun.jknow.store.SourcesService;
import tech.seexun.jknow.store.temporal.Validity;
import tech.seexun.jknow.web.knowledge.import_.RdfImportService;
import tech.seexun.jknow.web.knowledge.pipeline.SyncSourceJob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;


/**
 * 数据库表来源（V0127，原系统没有这个功能）：行按「表 + 主键值」落实体，属性与关系跟到图谱里；
 * 之后行的新增、变更、消失都跟得上，且只动这个来源自己的东西。真库 + 真的查询通道：数据源
 * 指向一台真的服务器，表建在自建的一个库（schema）里。任务 worker 关着，同步由测试自己触发。
 * 每例重置表里的数据、用一座新库。
 *
 * <p>这一套与引擎无关：PostgreSQL、MySQL 各有一个子类，同一套行为在两台真服务器上各跑一遍——
 * 引号的写法、按主键翻页的游标、取值的类型、主键与外键怎么读，都因引擎而异。建表、灌数这几处
 * 方言由子类给出（见文末「引擎方言」）。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class TableSourceSyncContract extends ApiTestBase {

    /** 这次运行的编号：库名、组织名、账号名都带着它。 */
    protected static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    /** 表所在的地方：PostgreSQL 是一个 schema，MySQL 是一个库。表名在配置里写成 {@code 它.表名}。 */
    protected static final String S = "ts_" + RUN;
    /** 测试账号的登录名（{@code sys_user.user_name} 只放得下 30 个字符，邮箱截断后就是它）。 */
    private String ownerName;
    private String editorName;

    /** 本体：公司 / 人物 / 工厂 / 设备 / 零件，属性四个，关系两个（按名字连的、按主键连的）。 */
    private static final String ONTOLOGY = """
            @prefix owl: <http://www.w3.org/2002/07/owl#> .
            @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
            @prefix ex: <http://example.org/vocab#> .

            ex:Company a owl:Class ; rdfs:label "公司" .
            ex:Person a owl:Class ; rdfs:label "人物" .
            ex:Plant a owl:Class ; rdfs:label "工厂" .
            ex:Machine a owl:Class ; rdfs:label "设备" .
            ex:Part a owl:Class ; rdfs:label "零件" .
            ex:ceo a owl:ObjectProperty ; rdfs:label "首席执行官" ;
                rdfs:domain ex:Company ; rdfs:range ex:Person .
            ex:located_in a owl:ObjectProperty ; rdfs:label "所在工厂" ;
                rdfs:domain ex:Machine ; rdfs:range ex:Plant .
            ex:founded a owl:DatatypeProperty ; rdfs:domain ex:Company ; rdfs:range xsd:gYear .
            ex:headcount a owl:DatatypeProperty ; rdfs:domain ex:Company ; rdfs:range xsd:integer .
            ex:email a owl:DatatypeProperty ; rdfs:domain ex:Person ; rdfs:range xsd:string .
            ex:city a owl:DatatypeProperty ; rdfs:domain ex:Plant ; rdfs:range xsd:string .
            ex:price a owl:DatatypeProperty ; rdfs:domain ex:Part ; rdfs:range xsd:decimal .
            ex:note a owl:DatatypeProperty ; rdfs:domain ex:Company ; rdfs:range xsd:string .
            """;

    private static final String COMPANIES = table("company", "\"id\"", "company", null,
            attr("founded", "founded"), attr("headcount", "headcount"), relByName("ceo", "ceo"));
    private static final String PERSONS = table("person", "\"id\"", "person", null,
            attr("email", "email"));
    /** 设备排在工厂前面：按主键连的关系指向的表排在后面也连得上。 */
    private static final String MACHINES = table("machine", "\"id\"", "machine", null,
            relByKey("plant_id", "located_in", "plant"));
    private static final String PLANTS = table("plant", "\"id\"", "plant", null,
            attr("city", "city"));
    private static final String PARTS = table("part", "\"region\",\"sn\"", "part", null,
            attr("price", "price"));

    @Autowired
    SyncSourceJob syncJob;
    @Autowired
    RdfImportService rdf;
    @Autowired
    DatasourcesService datasources;
    @Autowired
    ResolutionService resolution;
    @Autowired
    GraphWriteService writes;
    @Autowired
    OntologyService ontology;
    @Autowired
    SourcesService sourcesService;
    @Autowired
    JobsService jobsService;

    private UUID orgId;
    protected UUID ownerId;
    private UUID editorId;
    private UUID wsId;
    /** 挂到了库上的数据源。 */
    protected UUID ds;
    /** 只授了权、没挂载的数据源（建来源时顺手挂载用）。 */
    private UUID dsIdle;
    private final List<UUID> kbs = new ArrayList<>();

    @BeforeAll
    void fixture() {
        // 两个子类共用这一份静态编号：登录名里带上引擎，两个子类的账号不撞
        String ownerEmail = "t-ts-" + tag() + "-" + RUN + "@test.local";
        String editorEmail = "t-ts-" + tag() + "-e-" + RUN + "@test.local";
        ownerName = ownerEmail.substring(0, Math.min(30, ownerEmail.length()));
        editorName = editorEmail.substring(0, Math.min(30, editorEmail.length()));
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-t-tablesource-" + tag()
                + "-" + RUN + "')", orgId);
        ownerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Table Source Owner')", ownerId, orgId,
                ownerEmail);
        editorId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Table Source Editor')", editorId, orgId,
                editorEmail);
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, ?)", wsId, orgId,
                "ws-t-tablesource-" + tag() + "-" + RUN);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'owner')",
                ownerId, wsId);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'editor')",
                editorId, wsId);
        // 源表在另一台（或同一台的另一个库里）服务器上；数据源指向它
        createTables();
        ds = datasources.create("表来源 " + tag() + " " + RUN, engine(), connString(), ownerId);
        datasources.grant(ds, wsId, ownerId);
        dsIdle = datasources.create("表来源（未挂载）" + tag() + " " + RUN, engine(), connString(),
                ownerId);
        datasources.grant(dsIdle, wsId, ownerId);
    }

    @AfterAll
    void cleanup() {
        for (UUID kb : kbs) {
            jdbc.update("DELETE FROM jobs WHERE kind = 'sync_source' AND payload->>'source_id' IN "
                    + "(SELECT id::text FROM sources WHERE kb_id = ?)", kb);
            jdbc.update("DELETE FROM jobs WHERE payload->>'kb_id' = ?", kb.toString());
            jdbc.update("DELETE FROM knowledge_bases WHERE id = ?", kb);
        }
        dropTables();
        jdbc.update("DELETE FROM data_sources WHERE id IN (?, ?)", ds, dsIdle);
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?, ?)", ownerName, editorName);
    }

    /** 每例从同一份数据出发。 */
    @BeforeEach
    void resetData() {
        resetRows();
    }

    // ---- 引擎方言（子类给出） ----

    /** 账号名、数据源名里带的短标记，区分两个子类。 */
    protected abstract String tag();

    /** 数据源登记用的引擎名与连接串。 */
    protected abstract String engine();

    protected abstract String connString();

    /** 源库的连接：测试自己往表里灌数据、改数据。 */
    protected abstract JdbcTemplate src();

    /**
     * 建七张表，列照这份来（别的测试按列名和类型取值）：
     * company(id, name, founded, headcount, ceo)、person(id, name, email)、plant(id, name, city)、
     * machine(id, name, plant_id → plant.id)、part(region, sn, name, price；主键是 region + sn)、
     * big(id, name, headcount 文本, active 布尔)、dup(id 可放小数, name, headcount；没有主键)。
     */
    protected abstract void createTables();

    /** 测完删表：连同库（schema）一起。 */
    protected abstract void dropTables();

    /** 把七张表清空，再灌回同一份数据：公司 3、人物 1、工厂 2、设备 3、零件 2。 */
    protected abstract void resetRows();

    /** 清空几张表。给了顺序：有外键指来指去的引擎按这个顺序删就不违反约束。 */
    protected abstract void truncate(String... tables);

    /**
     * 往 {@code big} 或 {@code dup} 里灌编了号的行：id 与 headcount 都是编号，名字是「行 + 编号」。
     * {@code oddIsActive} 为真时多灌一列 active（奇数编号为真）。{@code dup} 没有 active 列。
     */
    protected abstract void insertNumbered(String table, int from, int to, boolean oddIsActive);

    /** 把 machine.plant_id 指向 plant 的外键去掉、再放回去（放回去之前先清空这两张表）。 */
    protected abstract void dropMachinePlantFk();

    protected abstract void restoreMachinePlantFk();

    /** 向导里 {@code machine.plant_id} 这一列显示的类型名（各个引擎叫法不同）。 */
    protected abstract String integerType();

    /**
     * 在 {@code dup} 的末尾（主键值最大、按主键排序排在最后一页）塞进会让同步读到它时出错的行。
     * 各引擎用它放得下的那一种：主键是小数的最自然；数值列定标、放不进小数的引擎换成主键重复的一对。
     */
    protected abstract void insertLateBadRows();

    /** {@link #insertLateBadRows()} 那种出错，说明里该有的字样。 */
    protected abstract String lateFailureMessage();

    /** 把 {@link #insertLateBadRows()} 塞进去的行删掉。 */
    protected abstract void removeLateBadRows();

    // ---- 配置 JSON ----

    protected static String table(String name, String keys, String type, String filter,
                                String... columns) {
        return "{\"table\":\"" + S + "." + name + "\",\"key_columns\":[" + keys
                + "],\"entity_type\":\"" + type + "\",\"name_column\":\"name\""
                + (filter == null ? "" : ",\"filter\":\"" + filter + "\"")
                + ",\"columns\":[" + String.join(",", columns) + "]}";
    }

    protected static String attr(String column, String key) {
        return "{\"column\":\"" + column + "\",\"target\":{\"kind\":\"attribute\",\"key\":\"" + key
                + "\"}}";
    }

    protected static String relByName(String column, String key) {
        return "{\"column\":\"" + column + "\",\"target\":{\"kind\":\"relation\",\"key\":\"" + key
                + "\",\"by\":\"name\"}}";
    }

    protected static String relByKey(String column, String key, String targetTable) {
        return "{\"column\":\"" + column + "\",\"target\":{\"kind\":\"relation\",\"key\":\"" + key
                + "\",\"by\":\"key\",\"table\":\"" + S + "." + targetTable
                + "\",\"column\":\"id\"}}";
    }

    protected String config(UUID dataSource, String... tables) {
        return "{\"data_source_id\":\"" + dataSource + "\",\"tables\":[" + String.join(",", tables)
                + "]}";
    }

    // ---- 夹具 ----

    /** 一座新库，带着那套本体；建库的人是库管理员。 */
    protected UUID freshKb() {
        UUID kb = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, ?)",
                kb, wsId, "kb-t-tablesource-" + RUN);
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')",
                kb, ownerId);
        kbs.add(kb);
        datasources.mount(kb, ds);
        rdf.importNow(kb, ownerId, "onto.ttl", ONTOLOGY.getBytes(StandardCharsets.UTF_8));
        return kb;
    }

    protected UUID createSource(UUID kb, String name, String config) throws Exception {
        ApiTestBase.Resp r = post(base(kb) + "/sources", ownerId,
                "{\"kind\":\"database\",\"name\":\"" + name + "\",\"config\":" + config + "}");
        assertEquals(200, r.status(), r.raw());
        assertEquals("database", r.body().get("source").get("kind").asText(), r.raw());
        return UUID.fromString(r.body().get("source").get("id").asText());
    }

    protected void run(UUID sourceId) throws Exception {
        syncJob.sync(sourceId);
    }

    protected Map<String, Object> lastRun(UUID sourceId) {
        return jdbc.queryForMap("SELECT status, error, created_entities, updated_entities, "
                + "removed_entities, detail FROM source_sync_runs WHERE source_id = ? "
                + "ORDER BY started_at DESC LIMIT 1", sourceId);
    }

    protected int counts(UUID sourceId, String field) {
        return ((Number) lastRun(sourceId).get(field)).intValue();
    }

    /** 逐表的明细：表名 → 那张表的账。 */
    protected JsonNode tableCount(UUID sourceId, String table) throws Exception {
        JsonNode detail = mapper.readTree(String.valueOf(lastRun(sourceId).get("detail")));
        for (JsonNode t : detail.get("tables")) {
            if (t.get("table").asText().equals(S + "." + table)) {
                return t;
            }
        }
        throw new AssertionError("明细里没有 " + table + "：" + detail);
    }

    protected int rowCount(UUID sourceId) {
        return jdbc.queryForObject("SELECT count(*) FROM source_table_rows WHERE source_id = ?",
                Integer.class, sourceId);
    }

    protected String status(UUID sourceId) {
        return jdbc.queryForObject("SELECT last_sync_status FROM sources WHERE id = ?", String.class,
                sourceId);
    }

    protected int entities(UUID kb, String typeKey) {
        return jdbc.queryForObject("SELECT count(*) FROM entities e JOIN entity_types t "
                + "ON t.id = e.type_id WHERE e.kb_id = ? AND e.merged_into IS NULL AND t.key = ?",
                Integer.class, kb, typeKey);
    }

    protected UUID entity(UUID kb, String name) {
        return jdbc.queryForObject("SELECT id FROM entities WHERE kb_id = ? AND canonical_name = ? "
                + "AND merged_into IS NULL", UUID.class, kb, name);
    }

    /**
     * 一个实体现行的事实：谓词的 key → 值（关系写成「→ 对方的名字」，值事实是归一后的 JSON）。
     * 名字事实不算。
     */
    protected Map<String, String> facts(UUID kb, UUID entity) {
        Map<String, String> out = new TreeMap<>();
        jdbc.query("SELECT r.key, f.object_value, oe.canonical_name AS object_name FROM facts f "
                + "JOIN relation_types r ON r.id = f.predicate_id "
                + "LEFT JOIN entities oe ON oe.id = f.object_id "
                + "WHERE f.kb_id = ? AND f.subject_id = ? AND f.invalidated_at IS NULL "
                + "AND NOT r.builtin ORDER BY r.key", rs -> {
            String value;
            try {
                value = rs.getObject("object_name") == null
                        ? mapper.readTree(rs.getString("object_value")).toString()
                        : "→" + rs.getString("object_name");
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            out.put(rs.getString("key"), value);
        }, kb, entity);
        return out;
    }

    protected int liveNames(UUID kb, UUID entity) {
        return jdbc.queryForObject("SELECT count(*) FROM facts f JOIN relation_types r "
                + "ON r.id = f.predicate_id WHERE f.kb_id = ? AND f.subject_id = ? "
                + "AND f.invalidated_at IS NULL AND r.builtin AND r.key = 'known_as'",
                Integer.class, kb, entity);
    }

    protected static String base(UUID kb) {
        return "/api/v1/kbs/" + kb;
    }

    // ---- 同步 ----

    @Test
    void firstSyncBuildsEntitiesFromEveryTable() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES, PERSONS, MACHINES, PLANTS, PARTS));

        run(source);

        // 11 行 → 11 个实体；「No One」是按名字连关系时找不到、替它建的那个
        assertEquals(11, counts(source, "created_entities"), lastRun(source).toString());
        assertEquals(0, counts(source, "updated_entities"));
        assertEquals(0, counts(source, "removed_entities"));
        assertEquals(11, rowCount(source));
        assertEquals(3, entities(kb, "company"));
        assertEquals(2, entities(kb, "person"));
        assertEquals(2, entities(kb, "plant"));
        assertEquals(3, entities(kb, "machine"));
        assertEquals(2, entities(kb, "part"));
        assertEquals("ok", lastRun(source).get("status"));

        // 属性：数字、年份；关系：按名字连到了人物那一行的实体
        UUID acme = entity(kb, "Acme");
        Map<String, String> acmeFacts = facts(kb, acme);
        assertTrue(acmeFacts.get("headcount").contains("1200"), acmeFacts.toString());
        assertTrue(acmeFacts.get("founded").contains("2019"), acmeFacts.toString());
        assertEquals("→Zhang", acmeFacts.get("ceo"), acmeFacts.toString());
        assertTrue(facts(kb, entity(kb, "蓝海能源")).get("ceo").startsWith("→No One"));
        assertEquals(1, tableCount(source, "company").get("objects_created").asInt());

        // 按主键连的关系：设备表排在工厂表前面，照样连得上；组合主键的表也进了
        assertEquals("→二厂", facts(kb, entity(kb, "车床一号")).get("located_in"));
        assertEquals("→一厂", facts(kb, entity(kb, "铣床")).get("located_in"));
        assertNull(facts(kb, entity(kb, "空闲设备")).get("located_in"));
        assertTrue(facts(kb, entity(kb, "螺栓")).get("price").contains("12.5"));

        // 这个来源写的东西都盖着它的锚点（11 行的实体 + 替缺失宾语建的那一个）；锚点不进导入记录列表
        UUID anchor = jdbc.queryForObject("SELECT id FROM data_imports WHERE source_id = ?", UUID.class,
                source);
        assertNotNull(anchor);
        assertEquals(12, jdbc.queryForObject("SELECT count(*) FROM entities WHERE kb_id = ? "
                + "AND import_id = ?", Integer.class, kb, anchor));
        ApiTestBase.Resp history = get(base(kb) + "/imports", ownerId);
        for (JsonNode row : history.body().get("imports")) {
            assertFalse("database".equals(row.get("kind").asText()), "锚点不进导入记录列表：" + history.raw());
        }

        // 左栏数的是实体；实体详情带着它来自哪张表
        ApiTestBase.Resp list = get(base(kb) + "/sources", ownerId);
        JsonNode view = list.body().get("sources").get(0);
        assertEquals(11, view.get("entity_count").asInt(), list.raw());
        ApiTestBase.Resp detail = get(base(kb) + "/entities/" + acme, ownerId);
        assertEquals(S + ".company", detail.body().get("table_source").get("table").asText(),
                detail.raw());

        // 右侧列表：全部、按表、按名称
        String entitiesPath = base(kb) + "/database-sources/" + source + "/entities";
        ApiTestBase.Resp all = get(entitiesPath, ownerId);
        assertEquals(11, all.body().get("total").asInt(), all.raw());
        assertEquals(11, all.body().get("entities").size());
        assertEquals(3, get(entitiesPath + "?table=" + S + ".company", ownerId).body().get("total")
                .asInt());
        assertEquals(3, get(entitiesPath + "?type=company", ownerId).body().get("total").asInt());
        assertEquals("Acme", get(entitiesPath + "?q=acm", ownerId).body().get("entities").get(0)
                .get("name").asText());
        JsonNode acmeRow = get(entitiesPath + "?q=acm", ownerId).body().get("entities").get(0);
        assertEquals("company", acmeRow.get("type_key").asText());
        assertEquals("公司", acmeRow.get("type_label").asText());
    }

    @Test
    void nothingChangedMeansNothingWritten() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES, PERSONS, MACHINES, PLANTS, PARTS));
        run(source);
        UUID acme = entity(kb, "Acme");
        Map<String, String> before = facts(kb, acme);

        run(source);

        assertEquals(0, counts(source, "created_entities"));
        assertEquals(0, counts(source, "updated_entities"));
        assertEquals(0, counts(source, "removed_entities"));
        assertEquals(before, facts(kb, acme));
        assertEquals(12, jdbc.queryForObject("SELECT count(*) FROM entities WHERE kb_id = ?",
                Integer.class, kb), "11 行 + 1 个替缺失宾语建的");
    }

    @Test
    void aChangedRowKeepsItsEntityAndRewritesItsFacts() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES, PARTS));
        run(source);
        UUID acme = entity(kb, "Acme");
        String oldHeadcount = jdbc.queryForObject("SELECT f.id::text FROM facts f "
                + "JOIN relation_types r ON r.id = f.predicate_id WHERE f.kb_id = ? AND f.subject_id = ? "
                + "AND r.key = 'headcount' AND f.invalidated_at IS NULL", String.class, kb, acme);

        // 改名、改值；组合主键的那一行也改值
        src().update("UPDATE " + S + ".company SET name = 'Acme 重工', headcount = 1300 WHERE id = 1");
        src().update("UPDATE " + S + ".part SET price = 14 WHERE region = 'EU' AND sn = 'A-1'");
        run(source);

        assertEquals(0, counts(source, "created_entities"), lastRun(source).toString());
        assertEquals(2, counts(source, "updated_entities"), lastRun(source).toString());
        assertEquals(0, counts(source, "removed_entities"));
        // 还是同一个实体：一行改了名字不是删一个、建一个
        UUID renamed = entity(kb, "Acme 重工");
        assertEquals(acme, renamed);
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM entities WHERE kb_id = ? "
                + "AND canonical_name = 'Acme' AND merged_into IS NULL", Integer.class, kb));
        // 旧名字留着当别名
        assertEquals(2, liveNames(kb, acme));
        // 旧的属性事实撤了，新的写上；别的属性原样
        assertTrue(facts(kb, acme).get("headcount").contains("1300"), facts(kb, acme).toString());
        assertNotNull(jdbc.queryForObject("SELECT invalidated_at FROM facts WHERE id = ?",
                java.time.OffsetDateTime.class, UUID.fromString(oldHeadcount)));
        assertTrue(facts(kb, acme).get("founded").contains("2019"));
        assertTrue(facts(kb, entity(kb, "螺栓")).get("price").contains("14"));
    }

    @Test
    void newRowsAppearAndVanishedRowsTakeOnlyTheirOwnFacts() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES, PERSONS, MACHINES, PLANTS, PARTS));
        run(source);
        UUID lanhai = entity(kb, "蓝海能源");
        UUID anchor = jdbc.queryForObject("SELECT id FROM data_imports WHERE source_id = ?", UUID.class,
                source);
        // 别的来源（文档抽取）也给「蓝海能源」写了一条事实
        UUID note = jdbc.queryForObject("SELECT id FROM relation_types WHERE kb_id = ? AND "
                + "key = 'note'", UUID.class, kb);
        writes.insertValueFact(kb, lanhai, note,
                JsonNodeFactory.instance.objectNode().put("value", "来自文档"), Validity.empty(), 1.0f);

        src().update("INSERT INTO " + S + ".company (id, name, founded, headcount, ceo) "
                + "VALUES (4, '辰光', '2024', 12, 'Zhang')");
        src().update("DELETE FROM " + S + ".company WHERE id IN (2, 3)");
        run(source);

        assertEquals(1, counts(source, "created_entities"), lastRun(source).toString());
        assertEquals(2, counts(source, "removed_entities"), lastRun(source).toString());
        // 新星：只有这个来源的事实 → 随行删掉
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM entities WHERE kb_id = ? "
                + "AND canonical_name = '新星'", Integer.class, kb));
        // 蓝海能源：别的来源还有它的事实 → 实体留下，这个来源写的全撤了，名字保住
        Map<String, String> kept = facts(kb, lanhai);
        assertEquals(Map.of("note", "{\"value\":\"来自文档\"}"), kept);
        assertEquals(1, liveNames(kb, lanhai));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM facts WHERE kb_id = ? "
                + "AND subject_id = ? AND import_id = ? AND invalidated_at IS NULL", Integer.class,
                kb, lanhai, anchor), "这个来源写给它的在用事实应该一条不剩");
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM source_table_rows WHERE "
                + "source_id = ? AND entity_id = ? AND missing_since IS NOT NULL", Integer.class,
                source, lanhai));
        // 已消失的行不进列表、不计数（11 − 2 + 1）
        assertEquals(10, get(base(kb) + "/database-sources/" + source + "/entities", ownerId).body()
                .get("total").asInt());
        assertEquals(10, get(base(kb) + "/sources", ownerId).body().get("sources").get(0)
                .get("entity_count").asInt());
        assertEquals("→Zhang", facts(kb, entity(kb, "辰光")).get("ceo"));
    }

    @Test
    void aMergedEntityIsFollowedAndItsOtherRowIsNotWiped() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES));
        // 表里两行重名：各建各的实体（同名交给重复实体裁决）
        src().update("INSERT INTO " + S + ".company (id, name, founded, headcount, ceo) "
                + "VALUES (5, 'Acme', '2015', 7, NULL)");
        run(source);
        List<UUID> acmes = jdbc.queryForList("SELECT id FROM entities WHERE kb_id = ? "
                + "AND canonical_name = 'Acme' ORDER BY created_at", UUID.class, kb);
        assertEquals(2, acmes.size(), "同名各建各的实体");
        UUID survivor = acmes.get(0);
        UUID loser = acmes.get(1);
        // 人把重复的那个并进了先建的那个
        resolution.mergeEntities(kb, loser, survivor, ownerId, "表里的重复数据");
        run(source);
        assertEquals(0, counts(source, "created_entities"));
        assertEquals(0, counts(source, "removed_entities"));
        // 改了活着的那一行：写到合并后的实体上，不会把被并的那个另起一个
        src().update("UPDATE " + S + ".company SET headcount = 1250 WHERE id = 1");
        run(source);
        assertEquals(1, counts(source, "updated_entities"), lastRun(source).toString());
        assertTrue(facts(kb, survivor).get("headcount").contains("1250"), facts(kb, survivor).toString());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM entities WHERE kb_id = ? "
                + "AND canonical_name = 'Acme' AND merged_into IS NULL", Integer.class, kb),
                "合并结果不被同步拆开（被并的那个留作指路的墓碑，不算活着的）");

        // 被并的那一行从表里消失：活着的那一行的事实分不清是谁的，不撤
        src().update("DELETE FROM " + S + ".company WHERE id = 5");
        run(source);
        assertEquals(1, counts(source, "removed_entities"), lastRun(source).toString());
        assertTrue(facts(kb, survivor).get("headcount").contains("1250"),
                "另一行还活着，合并实体上的事实不能撤：" + facts(kb, survivor));
        assertTrue(facts(kb, survivor).get("founded").contains("2019"));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM source_table_rows WHERE "
                + "source_id = ? AND entity_id = ? AND missing_since IS NOT NULL", Integer.class,
                source, loser));
    }

    @Test
    void relationsFollowTheCurrentRow() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES, PERSONS, MACHINES, PLANTS));
        run(source);
        UUID lathe = entity(kb, "车床一号");
        UUID mill = entity(kb, "铣床");
        UUID erChang = entity(kb, "二厂");
        UUID yiChang = entity(kb, "一厂");

        // 换了所指的工厂；首席执行官换成一个库里没有的名字
        src().update("UPDATE " + S + ".machine SET plant_id = 100 WHERE id = 1000");
        src().update("UPDATE " + S + ".company SET ceo = 'Wang' WHERE id = 1");
        run(source);
        assertEquals(2, counts(source, "updated_entities"), lastRun(source).toString());
        assertEquals("→一厂", facts(kb, lathe).get("located_in"), "旧的关系撤了，换成现在的");
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM facts WHERE kb_id = ? "
                + "AND subject_id = ? AND object_id = ? AND invalidated_at IS NULL", Integer.class,
                kb, lathe, erChang));
        assertTrue(facts(kb, entity(kb, "Acme")).get("ceo").startsWith("→Wang"));
        assertEquals(3, entities(kb, "person"), "Zhang、替 No One 建的、替 Wang 建的");

        // 两台设备现在都指向一厂。一厂那一行没了（库里没有外键约束时做得到：指向它的行还在）：
        // 指向它的关系跟着撤，它自己的实体没有别的事实、删掉
        dropMachinePlantFk();
        try {
            src().update("DELETE FROM " + S + ".plant WHERE id = 100");
            run(source);
            assertEquals(1, counts(source, "removed_entities"), lastRun(source).toString());
            assertNull(facts(kb, mill).get("located_in"), "指向已消失的那一行的事实要撤");
            assertNull(facts(kb, lathe).get("located_in"));
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM entities WHERE id = ?",
                    Integer.class, yiChang), "一厂没有别的事实：随行删掉");
            assertEquals(erChang, entity(kb, "二厂"), "没被波及的工厂原样");
        } finally {
            restoreMachinePlantFk();
        }
    }

    @Test
    void everyPageIsRead() throws Exception {
        UUID kb = freshKb();
        insertNumbered("big", 1, 450, false);
        UUID source = createSource(kb, "大表",
                config(ds, table("big", "\"id\"", "company", null, attr("headcount", "headcount"))));
        run(source);
        assertEquals(450, counts(source, "created_entities"), lastRun(source).toString());
        assertEquals(450, rowCount(source));
        assertEquals(450, entities(kb, "company"));

        // 删掉 300（「消失」的判定也要翻页）、再加 1
        src().update("DELETE FROM " + S + ".big WHERE id <= 300");
        src().update("INSERT INTO " + S + ".big (id, name, headcount) VALUES (451, '新增', 1)");
        run(source);
        assertEquals(300, counts(source, "removed_entities"), lastRun(source).toString());
        assertEquals(1, counts(source, "created_entities"));
        assertEquals(151, entities(kb, "company"));
        assertEquals(151, rowCount(source));
    }

    @Test
    void aFilterNarrowsWhatIsRead() throws Exception {
        UUID kb = freshKb();
        insertNumbered("big", 1, 10, true);
        UUID source = createSource(kb, "只要启用的",
                config(ds, table("big", "\"id\"", "company", "active", attr("headcount", "headcount"))));
        run(source);
        assertEquals(5, counts(source, "created_entities"), lastRun(source).toString());
        assertEquals(5, rowCount(source));

        // 被筛掉的那一行启用了 → 进来；进来的一行停用了 → 按消失处理
        src().update("UPDATE " + S + ".big SET active = true WHERE id = 2");
        src().update("UPDATE " + S + ".big SET active = false WHERE id = 1");
        run(source);
        assertEquals(1, counts(source, "created_entities"), lastRun(source).toString());
        assertEquals(1, counts(source, "removed_entities"));
        assertEquals(5, rowCount(source));
    }

    @Test
    void aDuplicateOrEmptyKeyFailsWithoutRetryAndWritesNothing() throws Exception {
        UUID kb = freshKb();
        src().update("INSERT INTO " + S + ".dup VALUES (1, '甲', 1), (1, '乙', 2)");
        UUID source = createSource(kb, "重复主键",
                config(ds, table("dup", "\"id\"", "company", null, attr("headcount", "headcount"))));

        TerminalFailure failure = assertThrows(TerminalFailure.class, () -> run(source));

        assertTrue(failure.getMessage().contains("primary key"), failure.getMessage());
        assertEquals("failed", lastRun(source).get("status"));
        assertTrue(String.valueOf(lastRun(source).get("error")).contains("primary key"),
                lastRun(source).toString());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM entities WHERE kb_id = ?",
                Integer.class, kb), "同一页里出事，整页不落");
        assertEquals(0, rowCount(source));

        truncate("dup");
        src().update("INSERT INTO " + S + ".dup VALUES (1, '甲', 1), (NULL, '没有主键', 2)");
        // 空主键的行按游标永远翻不到：开读之前就数出来报错，不是悄悄跳过
        TerminalFailure empty = assertThrows(TerminalFailure.class, () -> run(source));
        assertTrue(empty.getMessage().contains("empty primary key"), empty.getMessage());
        // 落进运行记录的失败文本是错误链拼出来的：说明只出现一遍，不同义反复
        String error = String.valueOf(lastRun(source).get("error"));
        assertEquals(1, error.split("empty primary key", -1).length - 1, error);
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM entities WHERE kb_id = ?",
                Integer.class, kb));
    }

    @Test
    void aFailureMidTableDoesNotTreatUnreadRowsAsGone() throws Exception {
        UUID kb = freshKb();
        insertNumbered("dup", 1, 450, false);
        UUID source = createSource(kb, "半途出错",
                config(ds, table("dup", "\"id\"", "company", null, attr("headcount", "headcount"))));
        run(source);
        assertEquals(450, entities(kb, "company"));

        // 删掉 50 行，再在末尾塞进会让同步出错的行（按主键排序排在最后一页）：翻到最后一页才出错
        src().update("DELETE FROM " + S + ".dup WHERE id <= 50");
        insertLateBadRows();
        TerminalFailure late = assertThrows(TerminalFailure.class, () -> run(source));
        assertTrue(late.getMessage().contains(lateFailureMessage()), late.getMessage());

        // 前两页照常落了；「消失」要等整张表读完才判——没读到底，一行都不许当消失
        assertEquals("failed", lastRun(source).get("status"));
        assertEquals(450, entities(kb, "company"), "删掉的那 50 行不能被当成消失");
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM source_table_rows WHERE "
                + "source_id = ? AND missing_since IS NOT NULL", Integer.class, source));
        assertEquals("failed", jdbc.queryForObject("SELECT last_sync_status FROM sources WHERE id = ?",
                String.class, source));

        // 修好数据再来：这次才判消失
        removeLateBadRows();
        run(source);
        assertEquals(50, counts(source, "removed_entities"), lastRun(source).toString());
        assertEquals(400, entities(kb, "company"));
    }

    @Test
    void aRowThatComesBackUnchangedIsRewritten() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES));
        run(source);
        UUID acme = entity(kb, "Acme");
        writes.insertValueFact(kb, acme,
                jdbc.queryForObject("SELECT id FROM relation_types WHERE kb_id = ? AND key = 'note'",
                        UUID.class, kb),
                JsonNodeFactory.instance.objectNode().put("value", "来自文档"), Validity.empty(), 1.0f);

        // 行没了（实体因为别的事实留下、这个来源的事实撤了），然后原样回来
        src().update("DELETE FROM " + S + ".company WHERE id = 1");
        run(source);
        assertEquals(1, counts(source, "removed_entities"), lastRun(source).toString());
        src().update("INSERT INTO " + S + ".company (id, name, founded, headcount, ceo) "
                + "VALUES (1, 'Acme', '2019', 1200, 'Zhang')");
        run(source);

        assertEquals(1, counts(source, "updated_entities"), "内容没变也算「变了」：得把事实写回来");
        assertEquals(acme, entity(kb, "Acme"), "还是原来那个实体");
        Map<String, String> back = facts(kb, acme);
        assertTrue(back.get("headcount").contains("1200"), back.toString());
        assertEquals("→Zhang", back.get("ceo"), back.toString());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM source_table_rows WHERE "
                + "source_id = ? AND missing_since IS NOT NULL", Integer.class, source));
    }

    // ---- 改映射、删来源、重建 ----

    @Test
    void aRenamedRowLeavesNoNameOnlyGhostBehind() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES, PERSONS));
        run(source);
        // 改名：实体不变，多一条名字事实，旧名字留着当别名
        src().update("UPDATE " + S + ".company SET name = 'Acme 集团' WHERE id = 1");
        run(source);
        UUID acme = entity(kb, "Acme 集团");
        assertEquals(2, liveNames(kb, acme));

        // 行消失：两条名字事实都是这个来源写的，随行撤掉——实体删，不留一个只有名字的空壳
        src().update("DELETE FROM " + S + ".company WHERE id = 1");
        run(source);
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM entities WHERE kb_id = ? "
                + "AND id = ?", Integer.class, kb, acme));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM facts WHERE kb_id = ? "
                + "AND subject_id = ?", Integer.class, kb, acme));
    }

    @Test
    void aChangedMappingTakesEffectOnTheNextSync() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES, PERSONS, MACHINES, PLANTS, PARTS));
        run(source);
        assertNull(facts(kb, entity(kb, "Acme")).get("note"));

        // 多映射一列（note 在表里没有，先给表加上）
        src().execute("ALTER TABLE " + S + ".company ADD COLUMN note text");
        src().update("UPDATE " + S + ".company SET note = '大客户' WHERE id = 1");
        String withNote = table("company", "\"id\"", "company", null, attr("founded", "founded"),
                attr("headcount", "headcount"), relByName("ceo", "ceo"), attr("note", "note"));
        ApiTestBase.Resp patched = patch(base(kb) + "/sources/" + source, ownerId,
                "{\"config\":" + config(ds, withNote, PERSONS, MACHINES, PLANTS, PARTS) + "}");
        assertEquals(200, patched.status(), patched.raw());
        run(source);

        // 加了一列等于每一行的摘要都变了：全部重写，事实补上新的那一列
        assertEquals(3, counts(source, "updated_entities"), lastRun(source).toString());
        assertEquals("{\"value\":\"大客户\"}", facts(kb, entity(kb, "Acme")).get("note"));
        assertEquals(11, rowCount(source));
        // 加的列不留给后面的例子（源表是整个类共用的）
        src().execute("ALTER TABLE " + S + ".company DROP COLUMN note");
    }

    @Test
    void unmappingAColumnRetractsTheFactsItWrote() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES, PERSONS));
        run(source);
        UUID acme = entity(kb, "Acme");
        assertEquals(Set.of("founded", "headcount", "ceo"), facts(kb, acme).keySet());

        // founded 与 ceo 不导了：这两样是这个来源上次写的，重写这一行时一并撤掉；其余留着
        ApiTestBase.Resp patched = patch(base(kb) + "/sources/" + source, ownerId,
                "{\"config\":" + config(ds,
                        table("company", "\"id\"", "company", null, attr("headcount", "headcount")),
                        PERSONS) + "}");
        assertEquals(200, patched.status(), patched.raw());
        // 改了映射：排上队，紧接着同步一次（与建好一样）
        assertEquals("queued", status(source));
        run(source);
        assertEquals(Set.of("headcount"), facts(kb, acme).keySet());
        assertEquals(3, tableCount(source, "company").get("updated").asInt(), "整张表重写");

        // 映射回去：事实回来
        ApiTestBase.Resp restored = patch(base(kb) + "/sources/" + source, ownerId,
                "{\"config\":" + config(ds, COMPANIES, PERSONS) + "}");
        assertEquals(200, restored.status(), restored.raw());
        run(source);
        assertEquals(Set.of("founded", "headcount", "ceo"), facts(kb, acme).keySet());
    }

    @Test
    void aDroppedTableIsForgottenRightAway() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES, PERSONS));
        run(source);
        // 人物两个：人物表里的一个，加上公司的「首席执行官」按名字找不到、替它建的一个
        assertEquals(2, entities(kb, "person"));
        assertEquals(4, rowCount(source));

        // 去掉人物表：它同步进来的实体当场删、指着它的关系（Acme 的首席执行官）当场撤，不等同步。
        // 公司表按名字替建的那个「No One」是公司表的映射带来的，留着
        ApiTestBase.Resp patched = patch(base(kb) + "/sources/" + source, ownerId,
                "{\"config\":" + config(ds, COMPANIES) + "}");
        assertEquals(200, patched.status(), patched.raw());
        assertEquals(1, entities(kb, "person"));
        assertTrue(jdbc.queryForList("SELECT id FROM entities WHERE kb_id = ? "
                + "AND canonical_name = 'Zhang'", UUID.class, kb).isEmpty(), "人物表的那个人删了");
        assertFalse(facts(kb, entity(kb, "Acme")).containsKey("ceo"));
        assertTrue(facts(kb, entity(kb, "蓝海能源")).containsKey("ceo"));
        assertEquals(3, rowCount(source), "人物表的行状态不再留");
        run(source);
        assertEquals("ok", status(source), lastRun(source).toString());
        assertEquals(1, entities(kb, "person"));
    }

    @Test
    void changingTheNameColumnRenamesTheRowsEntities() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES, PERSONS));
        run(source);
        UUID acme = entity(kb, "Acme");

        // 名称列换成 ceo：实体还是那些实体，名字跟着换；名字空了的那一行当不了实体（新星）
        String byCeo = "{\"table\":\"" + S + ".company\",\"key_columns\":[\"id\"],"
                + "\"entity_type\":\"company\",\"name_column\":\"ceo\",\"columns\":["
                + attr("founded", "founded") + "," + attr("headcount", "headcount") + "]}";
        ApiTestBase.Resp patched = patch(base(kb) + "/sources/" + source, ownerId,
                "{\"config\":" + config(ds, byCeo, PERSONS) + "}");
        assertEquals(200, patched.status(), patched.raw());
        run(source);
        assertEquals("Zhang", jdbc.queryForObject("SELECT canonical_name FROM entities WHERE id = ?",
                String.class, acme));
        assertEquals(2, entities(kb, "company"));

        // 换回去：名字回来，那一行重新成为实体
        ApiTestBase.Resp restored = patch(base(kb) + "/sources/" + source, ownerId,
                "{\"config\":" + config(ds, COMPANIES, PERSONS) + "}");
        assertEquals(200, restored.status(), restored.raw());
        run(source);
        assertEquals(acme, entity(kb, "Acme"));
        assertEquals(3, entities(kb, "company"));
    }

    @Test
    void changingTheClassRetypesTheRowsEntities() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES, PERSONS));
        run(source);
        assertEquals(3, entities(kb, "company"));
        // 本体里加一个公司下面的类：公司的属性与关系它都继承
        UUID company = jdbc.queryForObject("SELECT id FROM entity_types WHERE kb_id = ? "
                + "AND key = 'company'", UUID.class, kb);
        ontology.createEntityType(kb, "startup", "初创", "#123456", "circle", List.of(company), "");

        ApiTestBase.Resp patched = patch(base(kb) + "/sources/" + source, ownerId,
                "{\"config\":" + config(ds,
                        table("company", "\"id\"", "startup", null, attr("founded", "founded"),
                                attr("headcount", "headcount"), relByName("ceo", "ceo")),
                        PERSONS) + "}");
        assertEquals(200, patched.status(), patched.raw());
        // 保存那一刻就换类，不等同步
        assertEquals(0, entities(kb, "company"));
        assertEquals(3, entities(kb, "startup"));
        run(source);
        assertEquals(3, entities(kb, "startup"));
        assertEquals("ok", status(source), lastRun(source).toString());
    }

    @Test
    void theMappingCannotChangeOrBeDeletedWhileSyncing() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES));
        jdbc.update("UPDATE sources SET last_sync_status = 'running' WHERE id = ?", source);

        ApiTestBase.Resp patched = patch(base(kb) + "/sources/" + source, ownerId,
                "{\"config\":" + config(ds, PERSONS) + "}");
        assertEquals(422, patched.status(), patched.raw());
        assertEquals("source_syncing", patched.body().get("code").asText(), patched.raw());
        ApiTestBase.Resp deleted = delete(base(kb) + "/sources/" + source, ownerId);
        assertEquals(422, deleted.status(), deleted.raw());
        assertEquals("source_syncing", deleted.body().get("code").asText(), deleted.raw());
        // 只改名字、改同步计划不碰映射：不受同步影响
        ApiTestBase.Resp renamed = patch(base(kb) + "/sources/" + source, ownerId,
                "{\"name\":\"ERP 新名字\",\"schedule\":{\"sync_interval_minutes\":60}}");
        assertEquals(200, renamed.status(), renamed.raw());
        assertEquals("ERP 新名字", renamed.body().get("source").get("name").asText());
    }

    @Test
    void deletingTheSourceRemovesWhatItBroughtAndNothingElse() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES, PERSONS, MACHINES, PLANTS, PARTS));
        run(source);
        UUID acme = entity(kb, "Acme");
        UUID anchor = jdbc.queryForObject("SELECT id FROM data_imports WHERE source_id = ?", UUID.class,
                source);
        writes.insertValueFact(kb, acme,
                jdbc.queryForObject("SELECT id FROM relation_types WHERE kb_id = ? AND key = 'note'",
                        UUID.class, kb),
                JsonNodeFactory.instance.objectNode().put("value", "来自文档"), Validity.empty(), 1.0f);

        ApiTestBase.Resp deleted = delete(base(kb) + "/sources/" + source, ownerId);

        assertEquals(200, deleted.status(), deleted.raw());
        // 它同步进来的 11 个实体与替缺失宾语建的那个都没了；Acme 有别的事实，留下
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM entities WHERE kb_id = ? "
                + "AND canonical_name <> 'Acme'", Integer.class, kb));
        assertEquals(Map.of("note", "{\"value\":\"来自文档\"}"), facts(kb, acme),
                "只剩别的来源写的那一条");
        assertEquals(1, liveNames(kb, acme), "留下的实体保住名字");
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM facts WHERE import_id = ?",
                Integer.class, anchor), "锚点随来源删了，指着它的事实一行都不剩");
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM data_imports WHERE source_id = ?",
                Integer.class, source));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM source_table_rows WHERE "
                + "source_id = ?", Integer.class, source));
        assertEquals(0, get(base(kb) + "/sources", ownerId).body().get("sources").size());
    }

    @Test
    void rebuildingTheGraphQueuesTheSourceAgain() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES, PERSONS, MACHINES, PLANTS, PARTS));
        run(source);

        ApiTestBase.Resp rebuilt = post(base(kb) + "/graph/rebuild", ownerId, null);

        assertEquals(200, rebuilt.status(), rebuilt.raw());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM entities WHERE kb_id = ?",
                Integer.class, kb));
        assertEquals(0, rowCount(source));
        assertEquals("queued", jdbc.queryForObject("SELECT last_sync_status FROM sources WHERE id = ?",
                String.class, source));
        assertTrue(jdbc.queryForObject("SELECT count(*) FROM jobs WHERE kind = 'sync_source' "
                + "AND payload->>'source_id' = ?", Integer.class, source.toString()) >= 1);
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM data_imports WHERE source_id = ? "
                + "AND status = 'done'", Integer.class, source), "锚点不记 cleared");

        run(source);

        assertEquals(11, counts(source, "created_entities"), lastRun(source).toString());
        assertEquals(12, jdbc.queryForObject("SELECT count(*) FROM entities WHERE kb_id = ? "
                        + "AND merged_into IS NULL", Integer.class, kb), "11 行 + 1 个替缺失宾语建的");
    }

    @Test
    void deletingTheKbTakesItsDatabaseSourcesAndQueuedSyncsWithIt() throws Exception {
        // 同步过的一座：行状态、锚点、同步记录、实体都落地了
        UUID syncedKb = freshKb();
        UUID synced = createSource(syncedKb, "ERP",
                config(ds, COMPANIES, PERSONS, MACHINES, PLANTS, PARTS));
        run(synced);
        // 来源刚建、首次同步还排着队的一座（建来源时顺手把没挂载的数据源挂上了）
        UUID queuedKb = freshKb();
        UUID queued = createSource(queuedKb, "排队中", config(dsIdle, COMPANIES));
        assertEquals("queued", status(queued));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM kb_data_sources WHERE kb_id = ? "
                + "AND data_source_id = ?", Integer.class, queuedKb, dsIdle));

        ApiTestBase.Resp first = delete("/api/v1/kbs/" + syncedKb, ownerId);
        ApiTestBase.Resp second = delete("/api/v1/kbs/" + queuedKb, ownerId);

        assertEquals(200, first.status(), first.raw());
        assertEquals(200, second.status(), second.raw());
        for (UUID source : List.of(synced, queued)) {
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM sources WHERE id = ?",
                    Integer.class, source), "来源随库删了");
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM data_imports WHERE "
                    + "source_id = ?", Integer.class, source), "锚点随来源删了");
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM source_table_rows WHERE "
                    + "source_id = ?", Integer.class, source), "行状态随来源删了");
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM source_sync_runs WHERE "
                    + "source_id = ?", Integer.class, source), "同步记录随来源删了");
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM jobs WHERE kind = 'sync_source' "
                            + "AND payload->>'source_id' = ?", Integer.class, source.toString()),
                    "排着的同步任务先于库删了");
        }
        for (UUID kb : List.of(syncedKb, queuedKb)) {
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM knowledge_bases WHERE id = ?",
                    Integer.class, kb));
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM entities WHERE kb_id = ?",
                    Integer.class, kb), "实体随库删了");
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM facts WHERE kb_id = ?",
                    Integer.class, kb), "事实随库删了");
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM kb_data_sources WHERE "
                    + "kb_id = ?", Integer.class, kb), "挂载随库删了");
        }
        // 两个数据源都没有数据库来源占着了：卸载、收回授权、删除都放行
        assertTrue(sourcesService.databaseSourcesUsing(ds, null, null).isEmpty());
        assertTrue(sourcesService.databaseSourcesUsing(dsIdle, null, null).isEmpty());
    }

    @Test
    void aDueDatabaseSourceIsPickedByTheSchedulerAndSyncsAgain() throws Exception {
        UUID kb = freshKb();
        ApiTestBase.Resp hourly = post(base(kb) + "/sources", ownerId,
                "{\"kind\":\"database\",\"name\":\"每小时\",\"sync_interval_minutes\":60,\"config\":"
                        + config(ds, COMPANIES) + "}");
        ApiTestBase.Resp newYear = post(base(kb) + "/sources", ownerId,
                "{\"kind\":\"database\",\"name\":\"元旦\",\"sync_cron\":\"0 3 1 1 *\",\"config\":"
                        + config(ds, PERSONS) + "}");
        assertEquals(200, hourly.status(), hourly.raw());
        assertEquals(200, newYear.status(), newYear.raw());
        UUID byInterval = UUID.fromString(hourly.body().get("source").get("id").asText());
        UUID byCron = UUID.fromString(newYear.body().get("source").get("id").asText());
        run(byInterval);
        run(byCron);
        assertFalse(due(byInterval), "刚同步过，下一次在一小时后");
        assertFalse(due(byCron), "刚同步过，下一次在元旦");

        // 把上次同步往回拨：下一轮扫描该选中它们（cron 型以上次同步时刻为基准算下一次）
        jdbc.update("UPDATE sources SET last_sync_at = now() - interval '2 hours' WHERE id = ?",
                byInterval);
        jdbc.update("UPDATE sources SET last_sync_at = now() - interval '368 days' WHERE id = ?",
                byCron);
        assertTrue(due(byInterval));
        assertTrue(due(byCron));

        // 调度器那一步（worker 关着，这里替它做）：标记排队、入队；排着的不重复入队
        for (UUID source : List.of(byInterval, byCron)) {
            assertTrue(sourcesService.markQueued(source));
            jobsService.enqueue("sync_source", JsonNodeFactory.instance.objectNode()
                    .put("source_id", source.toString()));
            assertFalse(due(source));
        }
        src().update("INSERT INTO " + S + ".company (id, name, founded, headcount, ceo) VALUES "
                + "(9, 'Due Co', '2024', 9, NULL)");
        src().update("INSERT INTO " + S + ".person (id, name, email) VALUES (19, 'Cron', 'cron@acme.test')");
        run(byInterval);
        run(byCron);

        assertEquals("ok", status(byInterval));
        assertEquals("ok", status(byCron));
        assertEquals(1, counts(byInterval, "created_entities"));
        assertEquals(1, counts(byCron, "created_entities"));
        assertFalse(due(byInterval));
        assertFalse(due(byCron));
    }

    /** 调度器这一轮会不会选中它。 */
    private boolean due(UUID source) {
        return sourcesService.dueSources().stream().anyMatch(s -> s.id().equals(source));
    }

    @Test
    void theDataSourceStaysMountedWhileASourceUsesIt() throws Exception {
        UUID kb = freshKb();
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES));

        AppException unmount = assertThrows(AppException.class, () -> datasources.unmount(kb, ds));
        assertEquals("data_source_in_use", unmount.code().orElse(null));
        assertTrue(unmount.getMessage().contains("ERP"), unmount.getMessage());
        assertEquals("data_source_in_use", assertThrows(AppException.class,
                () -> datasources.delete(ds)).code().orElse(null));
        assertEquals("data_source_in_use", assertThrows(AppException.class,
                () -> datasources.revoke(ds, wsId)).code().orElse(null));

        // 来源删了（建好时排的那次同步先跑完，不然它还在「排队中」、删不了）才放行
        run(source);
        delete(base(kb) + "/sources/" + source, ownerId);
        datasources.unmount(kb, ds);
        assertFalse(datasources.mounted(kb).stream().anyMatch(d -> d.id().equals(ds)));
    }

    // ---- 向导 ----

    @Test
    void optionsAndSchemaFeedTheWizard() throws Exception {
        UUID kb = freshKb();
        JsonNode options = get(base(kb) + "/database-sources/options", ownerId).body();
        JsonNode mounted = null;
        JsonNode idle = null;
        for (JsonNode d : options.get("datasources")) {
            if (d.get("id").asText().equals(ds.toString())) {
                mounted = d;
            }
            if (d.get("id").asText().equals(dsIdle.toString())) {
                idle = d;
            }
        }
        assertNotNull(mounted, options.toString());
        assertTrue(mounted.get("mounted").asBoolean());
        assertNotNull(idle, "库管理员看得到授了权、没挂载的");
        assertFalse(idle.get("mounted").asBoolean());
        assertEquals(engine(), mounted.get("engine").asText());

        JsonNode schema = get(base(kb) + "/database-sources/schema?data_source_id=" + ds, ownerId)
                .body();
        JsonNode machine = null;
        for (JsonNode t : schema.get("tables")) {
            if (t.get("table").asText().equals(S + ".machine")) {
                machine = t;
            }
        }
        assertNotNull(machine, schema.toString());
        JsonNode plantId = null;
        for (JsonNode c : machine.get("columns")) {
            if (c.get("name").asText().equals("plant_id")) {
                plantId = c;
            }
        }
        assertEquals(S + ".plant", plantId.get("references_table").asText(), plantId.toString());
        assertEquals(integerType(), plantId.get("type").asText());
        // 表的注释跟着表走：写了注释的带回来，没写的（person）是 null
        assertEquals("设备表", machine.get("comment").asText(), machine.toString());
        JsonNode person = null;
        for (JsonNode t : schema.get("tables")) {
            if (t.get("table").asText().equals(S + ".person")) {
                person = t;
            }
        }
        assertTrue(person.get("comment").isNull(), person.toString());

        // 下拉选项里关系的值域（类的 key，含下级）跟着回来：向导给「按主键连接」挑默认的目标表用
        JsonNode onto = get(base(kb) + "/database-sources/ontology?entity_type=company", ownerId).body();
        JsonNode ceo = null;
        JsonNode founded = null;
        for (JsonNode t : onto.get("targets")) {
            if (t.get("key").asText().equals("ceo")) {
                ceo = t;
            }
            if (t.get("key").asText().equals("founded")) {
                founded = t;
            }
        }
        assertEquals("relation", ceo.get("kind").asText(), ceo.toString());
        assertEquals("[\"person\"]", ceo.get("ranges").toString(), ceo.toString());
        assertNull(founded.get("ranges"), "属性没有值域：" + founded);

        // 库管理员在没挂载的数据源上建来源：顺手挂上
        UUID other = freshKb();
        datasources.unmount(other, ds);
        createSource(other, "第二个库", config(dsIdle, COMPANIES));
        assertTrue(datasources.mounted(other).stream().anyMatch(d -> d.id().equals(dsIdle)));

        // 有图谱编辑权、但不是库管理员：下拉里只有已挂载的，没挂载的建不了（也不能替他挂）
        UUID idleKb = freshKb();
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'editor')", idleKb,
                editorId);
        JsonNode asEditor = getAs(base(idleKb) + "/database-sources/options", editorId,
                editAndGraphEdit()).body();
        for (JsonNode d : asEditor.get("datasources")) {
            assertFalse(d.get("id").asText().equals(dsIdle.toString()),
                    "不是库管理员，下拉里不该出现没挂载的：" + asEditor);
        }
        ApiTestBase.Resp refused = postAs(base(idleKb) + "/sources", editorId, editAndGraphEdit(),
                "{\"kind\":\"database\",\"name\":\"建不了\",\"config\":" + config(dsIdle, COMPANIES)
                        + "}");
        assertEquals(422, refused.status(), refused.raw());
        assertEquals("source_not_mounted", refused.body().get("code").asText(), refused.raw());
    }

    @Test
    void anEditorWithoutGraphEditCannotCreateOne() throws Exception {
        UUID kb = freshKb();
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'editor')", kb,
                editorId);
        ApiTestBase.Resp refused = postAs(base(kb) + "/sources", editorId, ingestEditOnly(),
                "{\"kind\":\"database\",\"name\":\"越权\",\"config\":" + config(ds, COMPANIES) + "}");
        assertEquals(403, refused.status(), refused.raw());
        assertEquals(0, get(base(kb) + "/sources", ownerId).body().get("sources").size());
        ApiTestBase.Resp options = getAs(base(kb) + "/database-sources/options", editorId,
                ingestEditOnly());
        assertEquals(403, options.status(), options.raw());
    }

    @Test
    void invalidMappingsAreRefusedBeforeAnythingIsWritten() throws Exception {
        UUID kb = freshKb();
        String[][] cases = {
            {config(ds, table("nope", "\"id\"", "company", null, attr("name", "note"))),
                "table_not_found"},
            {config(ds, table("company", "\"nope\"", "company", null, attr("founded", "founded"))),
                "column_not_in_table"},
            {config(ds, table("company", "\"id\"", "unicorn", null, attr("founded", "founded"))),
                "unknown_entity_class"},
            {config(ds, table("company", "\"id\"", "company", "name = 'Acme' AND",
                attr("founded", "founded"))), "bad_filter"},
            {"{\"data_source_id\":\"not-a-uuid\",\"tables\":[]}", "bad_mapping"},
        };
        for (String[] c : cases) {
            ApiTestBase.Resp r = post(base(kb) + "/sources", ownerId,
                    "{\"kind\":\"database\",\"name\":\"坏配置\",\"config\":" + c[0] + "}");
            assertEquals(422, r.status(), c[1] + "：" + r.raw());
            assertEquals(c[1], r.body().get("code").asText(), r.raw());
        }
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM sources WHERE kb_id = ?",
                Integer.class, kb));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM data_imports WHERE kb_id = ? "
                + "AND kind = 'database'", Integer.class, kb));
    }

    @Test
    void aByImageRelationMustPointAtAMappedTable() throws Exception {
        UUID kb = freshKb();
        // 目标表不在本来源里
        ApiTestBase.Resp unmapped = post(base(kb) + "/sources", ownerId,
                "{\"kind\":\"database\",\"name\":\"指错了\",\"config\":"
                        + config(ds, MACHINES) + "}");
        assertEquals(422, unmapped.status(), unmapped.raw());
        assertEquals("relation_target_not_mapped", unmapped.body().get("code").asText(), unmapped.raw());
        // 指的列不是那张表的主键
        String wrongColumn = "{\"column\":\"plant_id\",\"target\":{\"kind\":\"relation\","
                + "\"key\":\"located_in\",\"by\":\"key\",\"table\":\"" + S + ".part\",\"column\":\"sn\"}}";
        ApiTestBase.Resp wrong = post(base(kb) + "/sources", ownerId,
                "{\"kind\":\"database\",\"name\":\"指错了\",\"config\":"
                        + config(ds, table("machine", "\"id\"", "machine", null, wrongColumn), PARTS)
                        + "}");
        assertEquals(422, wrong.status(), wrong.raw());
        assertEquals("bad_relation_target", wrong.body().get("code").asText(), wrong.raw());
        // 目标表的类不在关系的值域里
        ApiTestBase.Resp outOfRange = post(base(kb) + "/sources", ownerId,
                "{\"kind\":\"database\",\"name\":\"指错了\",\"config\":"
                        + config(ds, table("machine", "\"id\"", "machine", null,
                                relByKey("plant_id", "located_in", "person")), PERSONS) + "}");
        assertEquals(422, outOfRange.status(), outOfRange.raw());
        assertEquals("target_out_of_range", outOfRange.body().get("code").asText(),
                outOfRange.raw());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM sources WHERE kb_id = ?",
                Integer.class, kb), "拒掉的都不落库");
    }

    @Test
    void previewChecksByKeyLinksAgainstTheOtherTablesTheRequestBrings() throws Exception {
        UUID kb = freshKb();
        String path = base(kb) + "/database-sources/preview";
        String machine = "{\"data_source_id\":\"" + ds + "\",\"table\":" + MACHINES;
        // 只带这一张表：按主键连的关系指向的表不在请求里，也没有存着的来源可退
        ApiTestBase.Resp alone = post(path, ownerId, machine + "}");
        assertEquals(422, alone.status(), alone.raw());
        assertEquals("relation_target_not_mapped", alone.body().get("code").asText(), alone.raw());
        // 新建：向导把勾了的其余几张表一并带来（带上自己那一份也不要紧）
        ApiTestBase.Resp withOthers = post(path, ownerId,
                machine + ",\"tables\":[" + PLANTS + "," + MACHINES + "]}");
        assertEquals(200, withOthers.status(), withOthers.raw());
        // 带来的目标表类选错了 → 不在关系的值域里；tables 不是数组 → 422
        ApiTestBase.Resp wrongClass = post(path, ownerId, machine + ",\"tables\":["
                + table("plant", "\"id\"", "company", null, attr("city", "city")) + "]}");
        assertEquals(422, wrongClass.status(), wrongClass.raw());
        assertEquals("target_out_of_range", wrongClass.body().get("code").asText(), wrongClass.raw());
        ApiTestBase.Resp notAnArray = post(path, ownerId, machine + ",\"tables\":\"public.plant\"}");
        assertEquals(422, notAnArray.status(), notAnArray.raw());
        assertEquals("bad_mapping", notAnArray.body().get("code").asText(), notAnArray.raw());

        // 改映射、没带 tables：退到这个来源存着的那份配置
        UUID source = createSource(kb, "设备", config(ds, MACHINES, PLANTS));
        ApiTestBase.Resp stored = post(path, ownerId, "{\"data_source_id\":\"" + ds
                + "\",\"source_id\":\"" + source + "\",\"table\":" + MACHINES + "}");
        assertEquals(200, stored.status(), stored.raw());

        // 样例读整行：还没映射的列也在，才看得出要不要映射它
        ApiTestBase.Resp whole = post(path, ownerId, "{\"data_source_id\":\"" + ds + "\",\"table\":"
                + table("company", "\"id\"", "company", null, attr("founded", "founded")) + "}");
        assertEquals(200, whole.status(), whole.raw());
        assertTrue(whole.body().get("sample").get(0).has("headcount"), whole.raw());
        assertTrue(whole.body().get("sample").get(0).has("ceo"), whole.raw());
    }

    @Test
    void previewCountsWhatWouldHappen() throws Exception {
        UUID kb = freshKb();
        String path = base(kb) + "/database-sources/preview";
        // 刚勾上这张表、映射还空着：只给样例，不算账
        ApiTestBase.Resp bare = post(path, ownerId,
                "{\"data_source_id\":\"" + ds + "\",\"table\":{\"table\":\"" + S + ".company\"}}");
        assertEquals(200, bare.status(), bare.raw());
        assertEquals(3, bare.body().get("sample").size(), bare.raw());
        assertTrue(bare.body().get("counts").isNull(), bare.raw());
        ApiTestBase.Resp fresh = post(path, ownerId,
                "{\"data_source_id\":\"" + ds + "\",\"table\":" + COMPANIES + "}");
        assertEquals(200, fresh.status(), fresh.raw());
        JsonNode counts = fresh.body().get("counts");
        assertEquals(3, counts.get("created").asInt(), fresh.raw());
        assertEquals(2, counts.get("relations").asInt(), fresh.raw());
        // 空库里按名字一个都找不到：两个人名都会替它建（人物表还没同步进来，预演只看这一张表）
        assertEquals(2, counts.get("objects_created").asInt(), fresh.raw());
        assertEquals(3, fresh.body().get("scanned").asInt());
        assertFalse(fresh.body().get("truncated").asBoolean());
        assertEquals(3, fresh.body().get("sample").size());
        assertEquals(0, fresh.body().get("problems").size(), fresh.raw());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM entities WHERE kb_id = ?",
                Integer.class, kb), "预演不写");

        // 格子对不上类型 → 问题清单；样例读不满一页 → 不算截断
        src().update("INSERT INTO " + S + ".big VALUES (1, '甲', 1200, true), (2, '乙', '很多', true), "
                + "(3, '', 5, true)");
        ApiTestBase.Resp problems = post(path, ownerId, "{\"data_source_id\":\"" + ds + "\",\"table\":"
                + table("big", "\"id\"", "company", null, attr("headcount", "headcount")) + "}");
        assertEquals(200, problems.status(), problems.raw());
        assertEquals(1, problems.body().get("counts").get("value_mismatch").asInt(), problems.raw());
        assertEquals(1, problems.body().get("counts").get("row_without_name").asInt(), problems.raw());
        assertEquals("headcount", problems.body().get("problems").get(0).get("column").asText());
        assertEquals(2, problems.body().get("problems").get(0).get("row").asInt());

        src().update("INSERT INTO " + S + ".dup VALUES (1, '甲', 1), (1, '乙', 2)");
        ApiTestBase.Resp dup = post(path, ownerId, "{\"data_source_id\":\"" + ds + "\",\"table\":"
                + table("dup", "\"id\"", "company", null, attr("headcount", "headcount")) + "}");
        assertEquals(422, dup.status(), dup.raw());
        assertEquals("duplicate_key", dup.body().get("code").asText(), dup.raw());

        // 改映射时的预演：与已存的行比对
        UUID source = createSource(kb, "ERP", config(ds, COMPANIES));
        run(source);
        ApiTestBase.Resp existing = post(path, ownerId, "{\"data_source_id\":\"" + ds
                + "\",\"source_id\":\"" + source + "\",\"table\":" + COMPANIES + "}");
        assertEquals(200, existing.status(), existing.raw());
        assertEquals(0, existing.body().get("counts").get("created").asInt(), existing.raw());
        assertEquals(0, existing.body().get("counts").get("updated").asInt(), existing.raw());
    }

    // ---- 登录态 ----

    /** 只有来源编辑权、没有图谱编辑权（数据库来源写图谱要两样都有）。 */
    private static String[] ingestEditOnly() {
        return new String[]{"knowledge:ingest:edit"};
    }

    /** 来源编辑权 + 图谱编辑权（建数据库来源要两样都有），但不是库管理员。 */
    private static String[] editAndGraphEdit() {
        return new String[]{"knowledge:ingest:edit", "knowledge:graph:edit"};
    }

    private ApiTestBase.Resp postAs(String path, UUID as, String[] perms, String json)
            throws Exception {
        var result = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post(path).contentType(MediaType.APPLICATION_JSON)
                .content(json).accept(MediaType.APPLICATION_JSON).with(withPerms(as, perms)))
                .andReturn();
        return resp(result);
    }

    private ApiTestBase.Resp getAs(String path, UUID as, String[] perms) throws Exception {
        var result = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get(path).accept(MediaType.APPLICATION_JSON).with(withPerms(as, perms))).andReturn();
        return resp(result);
    }

    private ApiTestBase.Resp resp(org.springframework.test.web.servlet.MvcResult result)
            throws Exception {
        String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return new ApiTestBase.Resp(result.getResponse().getStatus(),
                raw.isEmpty() ? null : mapper.readTree(raw), raw);
    }

    /** 与 ApiTestBase.ruoyi 同形态的若依登录态，权限集照给（不是全通）。 */
    private RequestPostProcessor withPerms(UUID utopiaUuid, String... perms) {
        Long userId = jdbc.queryForObject("SELECT user_id FROM sys_user WHERE utopia_uuid = ?",
                Long.class, utopiaUuid);
        SysUser sysUser = new SysUser();
        sysUser.setUserId(userId);
        LoginUser loginUser = new LoginUser(userId, null, sysUser, java.util.Set.of(perms));
        return SecurityMockMvcRequestPostProcessors.authentication(
                new UsernamePasswordAuthenticationToken(loginUser, null, loginUser.getAuthorities()));
    }
}
