package tech.seexun.jknow.web.knowledge.api;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.web.knowledge.import_.RdfImportService;
import tech.seexun.jknow.web.knowledge.import_.TableImportPlanner;
import tech.seexun.jknow.web.knowledge.import_.TableImportService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/**
 * 一次表格导入：预览分两步（表的形状与能选的类 → 映射定了算计划）、行按「类 + 名字」落实体、
 * 属性列按类型解析、关系列找宾语（找到连上 / 找不到新建 / 同名不猜 / 多值域不建）、重导幂等、
 * 重新导入照原映射重跑、xlsx 按工作表名取、上限与坏输入在排任务前就拒、只读成员看得导不了。
 * 真库 + MockMvc 走完整的面。每例一座自拆的库。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TableImportTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    private static final String OWNER_EMAIL = "t-tableimport-" + RUN + "@test.local";
    private static final String VIEWER_EMAIL = "t-tableimport-v-" + RUN + "@test.local";

    /** 本体：公司 / 人物 / 合作伙伴（公司的子类）；供货、首席执行官、认识（两个值域类）、导师（人物上）；成立日期、员工数。 */
    private static final String ONTOLOGY = """
            @prefix owl: <http://www.w3.org/2002/07/owl#> .
            @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
            @prefix ex: <http://example.org/vocab#> .

            ex:Company a owl:Class ; rdfs:label "公司" .
            ex:Person a owl:Class ; rdfs:label "人物" .
            ex:Partner a owl:Class ; rdfs:subClassOf ex:Company .
            ex:supplies a owl:ObjectProperty ; rdfs:label "供货" ;
                rdfs:domain ex:Company ; rdfs:range ex:Company .
            ex:ceo a owl:ObjectProperty ; rdfs:label "首席执行官" ;
                rdfs:domain ex:Company ; rdfs:range ex:Person .
            ex:knows a owl:ObjectProperty ; rdfs:domain ex:Company ;
                rdfs:range ex:Person, ex:Company .
            ex:mentor a owl:ObjectProperty ; rdfs:domain ex:Person ; rdfs:range ex:Person .
            ex:founded a owl:DatatypeProperty ; rdfs:label "成立日期" ;
                rdfs:domain ex:Company ; rdfs:range xsd:gYear .
            ex:headcount a owl:DatatypeProperty ; rdfs:domain ex:Company ;
                rdfs:range xsd:integer .
            """;

    /** 四行数据：两个解析不了的格子、一个空名字、一条只在文件里找得到宾语的「供货」。 */
    private static final String COMPANIES_CSV = """
            name,founded,headcount,supplies,ceo,knows
            Acme,2019,1200,BlueSea,Zhang,
            蓝海能源,2020,300,Acme,Zhang,
            新星,not-a-year,abc,,No One,
            ,2011,5,,,
            """;

    @Autowired
    TableImportService table;
    @Autowired
    RdfImportService rdf;

    private UUID orgId;
    private UUID ownerId;
    private UUID viewerId;
    private UUID wsId;
    private final List<UUID> kbs = new ArrayList<>();

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-t-tableimport-" + RUN + "')",
                orgId);
        ownerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Table Owner')", ownerId, orgId, OWNER_EMAIL);
        viewerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Table Viewer')", viewerId, orgId, VIEWER_EMAIL);
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, ?)", wsId, orgId,
                "ws-t-tableimport-" + RUN);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'owner')",
                ownerId, wsId);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'viewer')",
                viewerId, wsId);
    }

    @AfterAll
    void cleanup() {
        for (UUID kb : kbs) {
            jdbc.update("DELETE FROM jobs WHERE payload->>'kb_id' = ?", kb.toString());
            jdbc.update("DELETE FROM knowledge_bases WHERE id = ?", kb);
        }
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?, ?)", OWNER_EMAIL, VIEWER_EMAIL);
    }

    /** 每例一座自拆的库，带着那套本体。 */
    private UUID freshKb() {
        UUID kb = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, ?)",
                kb, wsId, "kb-t-tableimport-" + RUN);
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')",
                kb, ownerId);
        kbs.add(kb);
        rdf.importNow(kb, ownerId, "onto.ttl", bytes(ONTOLOGY));
        return kb;
    }

    /** 直接放一个现成的实体（名字归一后的写法照给）。 */
    private UUID existing(UUID kb, String typeKey, String name) {
        UUID id = Uuids.nowV7();
        jdbc.update("INSERT INTO entities (id, kb_id, type_id, canonical_name) "
                + "SELECT ?, ?, id, ? FROM entity_types WHERE kb_id = ? AND key = ?",
                id, kb, name, kb, typeKey);
        return id;
    }

    private static final String FULL_MAPPING = mapping("company", "name", null,
            "founded:attribute:founded", "headcount:attribute:headcount",
            "supplies:relation:supplies", "ceo:relation:ceo", "knows:relation:knows");

    /** 映射 JSON。{@code columns} 每项「列名:属性|关系:key」；{@code sheet} 可空。 */
    private static String mapping(String entityType, String nameColumn, String sheet,
                                  String... columns) {
        StringBuilder sb = new StringBuilder("{\"entity_type\":\"").append(entityType)
                .append("\",\"name_column\":\"").append(nameColumn).append('"');
        if (sheet != null) {
            sb.append(",\"sheet\":\"").append(sheet).append('"');
        }
        sb.append(",\"columns\":[");
        for (int i = 0; i < columns.length; i++) {
            String[] p = columns[i].split(":");
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"column\":\"").append(p[0]).append("\",\"target\":");
            sb.append(p[1].equals("-") ? "null"
                    : "{\"kind\":\"" + p[1] + "\",\"key\":\"" + p[2] + "\"}");
            sb.append('}');
        }
        return sb.append("]}").toString();
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** 上传（键值成对的表单项跟在后面）。 */
    private ApiTestBase.Resp upload(String path, UUID as, String filename, byte[] content,
                                    String... form) throws Exception {
        var req = multipart(path)
                .file(new MockMultipartFile("file", filename, "application/octet-stream", content))
                .accept(MediaType.APPLICATION_JSON);
        for (int i = 0; i < form.length; i += 2) {
            req = req.param(form[i], form[i + 1]);
        }
        if (as != null) {
            req = req.with(ruoyi(as));
        }
        var result = mockMvc.perform(req).andReturn();
        String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode body = raw.isEmpty() ? null : mapper.readTree(raw);
        return new ApiTestBase.Resp(result.getResponse().getStatus(), body, raw);
    }

    private ApiTestBase.Resp preview(UUID kb, String filename, byte[] content, String... form)
            throws Exception {
        return upload(base(kb) + "/table/preview", ownerId, filename, content, form);
    }

    /** 导入并同步跑完，回那条记录。 */
    private JsonNode importNow(UUID kb, String filename, byte[] content, String mapping)
            throws Exception {
        ApiTestBase.Resp queued = upload(base(kb) + "/table", ownerId, filename, content,
                "mapping", mapping);
        assertEquals(200, queued.status(), queued.raw());
        table.run(UUID.fromString(queued.body().get("id").asText()));
        JsonNode row = fetch(kb, queued.body().get("id").asText());
        assertEquals("done", row.get("status").asText(), row.toString());
        return row;
    }

    private JsonNode fetch(UUID kb, String id) throws Exception {
        ApiTestBase.Resp r = get(base(kb) + "/" + id, ownerId);
        assertEquals(200, r.status(), r.raw());
        return r.body();
    }

    private static String base(UUID kb) {
        return "/api/v1/kbs/" + kb + "/imports";
    }

    private static Set<String> keys(JsonNode array, String field) {
        Set<String> out = new HashSet<>();
        for (JsonNode item : array) {
            out.add(item.get(field).asText());
        }
        return out;
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private long facts(UUID kb, String subjectName, String predicateKey, String objectName) {
        return count("SELECT count(*) FROM facts f JOIN entities s ON s.id = f.subject_id "
                + "JOIN relation_types r ON r.id = f.predicate_id LEFT JOIN entities o "
                + "ON o.id = f.object_id WHERE f.kb_id = ? AND s.canonical_name = ? "
                + "AND r.key = ? AND f.invalidated_at IS NULL "
                + "AND coalesce(o.canonical_name, '') = ?", kb, subjectName, predicateKey,
                objectName == null ? "" : objectName);
    }

    // ---- 预览：表的形状、能选的类、能映射的列 ----

    @Test
    void previewWithoutMappingShowsTheTableAndTheClassesToChooseFrom() throws Exception {
        UUID kb = freshKb();
        ApiTestBase.Resp r = preview(kb, "companies.csv", bytes(COMPANIES_CSV));
        assertEquals(200, r.status(), r.raw());
        assertEquals("companies.csv", r.body().get("filename").asText());
        assertEquals("csv", r.body().get("format").asText());
        assertTrue(r.body().get("sheets").isEmpty(), "csv 没有工作表");
        assertTrue(r.body().get("sheet").isNull());
        assertEquals("name", r.body().get("header").get(0).asText());
        assertEquals(6, r.body().get("header").size());
        assertEquals(4, r.body().get("sample_rows").size(), "四行数据都给看（上限是前 20 行）");
        assertEquals("Acme", r.body().get("sample_rows").get(0).get(0).asText());
        Set<String> types = keys(r.body().get("entity_types"), "key");
        assertTrue(types.containsAll(Set.of("company", "person", "partner")));
        JsonNode companyType = null;
        for (JsonNode t : r.body().get("entity_types")) {
            if (t.get("key").asText().equals("company")) {
                companyType = t;
            }
        }
        assertEquals("公司", companyType.get("label").asText());
        assertFalse(r.body().has("targets"), "没选实体类：不说能映射什么");
        assertFalse(r.body().has("plan"));
        assertEquals(0, count("SELECT count(*) FROM data_imports WHERE kb_id = ? AND kind = 'table'", kb),
                "预览不落记录（建库装本体那条是 RDF 记录）");
    }

    @Test
    void theColumnsOnOfferAreTheOnesWhoseDomainCoversTheChosenClass() throws Exception {
        UUID kb = freshKb();
        ApiTestBase.Resp r = preview(kb, "companies.csv", bytes(COMPANIES_CSV),
                "mapping", "{\"entity_type\":\"company\"}");
        assertEquals(200, r.status(), r.raw());
        assertEquals(Set.of("supplies", "ceo", "knows", "founded", "headcount"),
                keys(r.body().get("targets"), "key"), "定义域含公司的；人物上的导师不在内，"
                + "内建的名字关系没有定义域也不在内");
        assertFalse(r.body().has("plan"), "名称列还没定：给能映射的列，不算计划");

        // 子类看得到父类上声明的
        r = preview(kb, "companies.csv", bytes(COMPANIES_CSV),
                "mapping", "{\"entity_type\":\"partner\"}");
        assertTrue(keys(r.body().get("targets"), "key").containsAll(Set.of("supplies", "founded")));

        // 实体类不在这个库里
        ApiTestBase.Resp bad = preview(kb, "companies.csv", bytes(COMPANIES_CSV),
                "mapping", "{\"entity_type\":\"nope\"}");
        assertEquals(422, bad.status(), bad.raw());
        assertEquals("unknown_entity_class", bad.body().get("code").asText());
    }

    // ---- 导入 ----

    @Test
    void rowsBecomeEntitiesAndFactsAndTheSameTableAgainAddsNothing() throws Exception {
        UUID kb = freshKb();
        ApiTestBase.Resp planned = preview(kb, "companies.csv", bytes(COMPANIES_CSV),
                "mapping", FULL_MAPPING);
        JsonNode plan = planned.body().get("plan");
        assertEquals(4, plan.get("rows").asLong());
        assertEquals(1, plan.get("skipped").get("row_without_name").asLong(), "空名字的行不导");
        assertEquals(3, plan.get("entities").asLong());
        assertEquals(3, plan.get("entities_created").asLong());
        assertEquals(0, plan.get("entities_matched").asLong());
        // 供货「BlueSea」表里没有、库里没有 → 建一个公司；「Zhang」「No One」→ 建人物（同名只建一个）
        assertEquals(3, plan.get("objects_created").asLong());
        // 属性：新星那行的两格解析不了
        assertEquals(4, plan.get("attributes").asLong());
        assertEquals(2, plan.get("skipped").get("value_mismatch").asLong());
        assertEquals("not-a-year", plan.get("value_mismatches").get(0).get(1).asText());
        assertEquals(4, plan.get("value_mismatches").get(0).get(2).asLong(), "第 4 行");
        // 关系：Acme → BlueSea（新建）、蓝海能源 → Acme（表里的行）、两位首席执行官 → Zhang、新星 → No One
        assertEquals(5, plan.get("relations").asLong());
        assertEquals(9, plan.get("facts").asLong());

        JsonNode row = importNow(kb, "companies.csv", bytes(COMPANIES_CSV), FULL_MAPPING);
        assertEquals("table", row.get("kind").asText());
        assertEquals("csv", row.get("format").asText());
        JsonNode e = row.get("summary").get("entities");
        assertEquals(6, e.get("entities_created").asLong(), "3 行实体 + 3 个宾语：" + e);
        assertEquals(0, e.get("entities_updated").asLong());
        assertEquals(9, e.get("facts_new").asLong());
        assertEquals(0, e.get("facts_existing").asLong());
        assertEquals(2, row.get("summary").get("table").get("skipped").get("value_mismatch").asLong(),
                "落库后的记录里留着计划的账");

        // 库里：实体没有外部 IRI、类型记成人工来源、行都归这次导入
        assertEquals(6, count("SELECT count(*) FROM entities WHERE kb_id = ?", kb));
        assertEquals(0, count("SELECT count(*) FROM entities WHERE kb_id = ? AND iri IS NOT NULL", kb));
        assertEquals(0, count("SELECT count(*) FROM entities WHERE kb_id = ? "
                + "AND type_source <> 'human'", kb));
        assertEquals(6, count("SELECT count(*) FROM entities WHERE kb_id = ? AND import_id = ?", kb,
                UUID.fromString(row.get("id").asText())));
        assertEquals("company", jdbc.queryForObject("SELECT t.key FROM entities e "
                + "JOIN entity_types t ON t.id = e.type_id WHERE e.kb_id = ? AND e.canonical_name = 'BlueSea'",
                String.class, kb));
        assertEquals("person", jdbc.queryForObject("SELECT t.key FROM entities e "
                + "JOIN entity_types t ON t.id = e.type_id WHERE e.kb_id = ? AND e.canonical_name = 'Zhang'",
                String.class, kb));
        // 名字是事实：6 个实体 6 条名字 + 9 条事实
        assertEquals(15, count("SELECT count(*) FROM facts WHERE kb_id = ?", kb));

        // 属性按类型落：成立日期是带起点与精度的日期，员工数是数字
        jdbc.query("SELECT f.object_value->>'value' AS v, f.valid_from, f.valid_from_precision AS p "
                + "FROM facts f JOIN entities s ON s.id = f.subject_id "
                + "JOIN relation_types r ON r.id = f.predicate_id "
                + "WHERE f.kb_id = ? AND s.canonical_name = 'Acme' AND r.key = 'founded'",
                rs -> {
                    assertEquals("2019", rs.getString("v"));
                    assertEquals(OffsetDateTime.parse("2019-01-01T00:00:00Z").toInstant(),
                            rs.getObject("valid_from", OffsetDateTime.class).toInstant());
                    assertEquals("year", rs.getString("p"));
                }, kb);
        assertEquals("1200", jdbc.queryForObject("SELECT f.object_value->>'value' FROM facts f "
                + "JOIN entities s ON s.id = f.subject_id JOIN relation_types r ON r.id = f.predicate_id "
                + "WHERE f.kb_id = ? AND s.canonical_name = 'Acme' AND r.key = 'headcount'",
                String.class, kb));
        assertEquals(1, facts(kb, "Acme", "supplies", "BlueSea"));
        assertEquals(1, facts(kb, "蓝海能源", "supplies", "Acme"), "宾语是表里另一行：连到那一个");
        assertEquals(1, facts(kb, "Acme", "ceo", "Zhang"));
        assertEquals(1, facts(kb, "蓝海能源", "ceo", "Zhang"), "同名宾语只建一个");
        assertEquals(1, facts(kb, "新星", "ceo", "No One"));
        assertEquals(0, facts(kb, "新星", "founded", null), "解析不了的格子不入库");

        // 同一张表再导一次：一行不多
        long entities = count("SELECT count(*) FROM entities WHERE kb_id = ?", kb);
        JsonNode again = importNow(kb, "companies.csv", bytes(COMPANIES_CSV), FULL_MAPPING);
        JsonNode e2 = again.get("summary").get("entities");
        assertEquals(0, e2.get("entities_created").asLong(), e2.toString());
        assertEquals(3, e2.get("entities_updated").asLong(), "三行实体都认出来了（沿用的不算新建）");
        assertEquals(0, e2.get("facts_new").asLong(), e2.toString());
        assertEquals(9, e2.get("facts_existing").asLong());
        assertEquals(entities, count("SELECT count(*) FROM entities WHERE kb_id = ?", kb));
        assertEquals(15, count("SELECT count(*) FROM facts WHERE kb_id = ?", kb));
    }

    @Test
    void retryReplaysTheOriginalFileWithTheOriginalMapping() throws Exception {
        UUID kb = freshKb();
        JsonNode first = importNow(kb, "companies.csv", bytes(COMPANIES_CSV), FULL_MAPPING);
        long facts = count("SELECT count(*) FROM facts WHERE kb_id = ?", kb);
        // 弄丢一条事实，再用「重新导入」找回来
        jdbc.update("DELETE FROM facts WHERE kb_id = ? AND object_id IN (SELECT id FROM entities "
                + "WHERE kb_id = ? AND canonical_name = 'No One')", kb, kb);
        ApiTestBase.Resp retried = post(base(kb) + "/" + first.get("id").asText() + "/retry",
                ownerId, null);
        assertEquals(200, retried.status(), retried.raw());
        String id = retried.body().get("id").asText();
        assertEquals("table", fetch(kb, id).get("kind").asText(), "还是一条表格导入");
        table.run(UUID.fromString(id));
        JsonNode summary = fetch(kb, id).get("summary").get("entities");
        assertEquals(1, summary.get("facts_new").asLong(), summary.toString());
        assertEquals(facts, count("SELECT count(*) FROM facts WHERE kb_id = ?", kb));
    }

    @Test
    void existingEntitiesAreMatchedByNameAndAmbiguityIsNeverGuessed() throws Exception {
        UUID kb = freshKb();
        UUID acme = existing(kb, "company", "Acme");
        existing(kb, "company", "重复公司");
        existing(kb, "company", "重复公司");
        existing(kb, "person", "Zhang");
        existing(kb, "person", "张伟");
        existing(kb, "person", "张伟");
        String csv = """
                name,founded,knows,ceo
                Acme,,No Body,Zhang
                重复公司,2000,,
                ACME,,,张伟
                """;
        String mapping = mapping("company", "name", null, "founded:attribute:founded",
                "knows:relation:knows", "ceo:relation:ceo");
        ApiTestBase.Resp planned = preview(kb, "again.csv", bytes(csv), "mapping", mapping);
        assertEquals(200, planned.status(), planned.raw());
        JsonNode plan = planned.body().get("plan");
        assertEquals(2, plan.get("entities").asLong(), "Acme 与 ACME 是同一个（名字不分大小写）");
        assertEquals(1, plan.get("entities_matched").asLong());
        assertEquals(0, plan.get("entities_created").asLong());
        assertEquals(1, plan.get("entity_ambiguous").asLong(), "库里有两个「重复公司」：不猜");
        assertEquals(1, plan.get("skipped").get("object_not_found").asLong(),
                "「认识」有两个值域类，找不到定不了类型：不建");
        assertEquals(1, plan.get("skipped").get("object_ambiguous").asLong(),
                "库里有两个「张伟」：不连");
        assertEquals(0, plan.get("attributes").asLong(), "有歧义那一行的格子不导");
        assertEquals(1, plan.get("relations").asLong(), "Acme → Zhang");

        JsonNode row = importNow(kb, "again.csv", bytes(csv), mapping);
        JsonNode e = row.get("summary").get("entities");
        assertEquals(0, e.get("entities_created").asLong(), e.toString());
        assertEquals(1, e.get("entities_updated").asLong(), e.toString());
        assertEquals(1, e.get("facts_new").asLong(), e.toString());
        assertEquals(6, count("SELECT count(*) FROM entities WHERE kb_id = ?", kb),
                "一个没建：沿用的、有歧义跳过的、连上的都是库里原有的");
        assertEquals("Acme", jdbc.queryForObject("SELECT canonical_name FROM entities WHERE id = ?",
                String.class, acme), "沿用的实体不改名");
        assertEquals(0, facts(kb, "Acme", "ceo", "张伟"));
        assertEquals(0, count("SELECT count(*) FROM entities WHERE kb_id = ? "
                + "AND canonical_name = 'No Body'", kb));
    }

    @Test
    void anExcelWorkbookIsReadBySheetNameAndDatesComeOutAsIso() throws Exception {
        UUID kb = freshKb();
        byte[] book = workbook();
        ApiTestBase.Resp shape = preview(kb, "companies.xlsx", book);
        assertEquals("xlsx", shape.body().get("format").asText());
        assertEquals(2, shape.body().get("sheets").size());
        assertEquals("说明", shape.body().get("sheet").asText(), "没说哪一张：第一张");
        assertEquals("这是一份说明", shape.body().get("header").get(0).asText());

        ApiTestBase.Resp picked = preview(kb, "companies.xlsx", book, "sheet", "公司");
        assertEquals("公司", picked.body().get("sheet").asText());
        assertEquals("名称", picked.body().get("header").get(0).asText());
        assertEquals(2, picked.body().get("sample_rows").size());
        assertEquals("2015-03-01", picked.body().get("sample_rows").get(0).get(1).asText(),
                "日期格给 ISO 写法");

        String mapping = mapping("company", "名称", "公司", "成立日期:attribute:founded",
                "员工数:attribute:headcount");
        JsonNode row = importNow(kb, "companies.xlsx", book, mapping);
        assertEquals("xlsx", row.get("format").asText());
        assertEquals("公司", row.get("mapping").get("sheet").asText(), "记录带着用过的映射");
        assertEquals(2, row.get("summary").get("entities").get("entities_created").asLong());
        assertEquals(4, row.get("summary").get("entities").get("facts_new").asLong());
        jdbc.query("SELECT f.object_value->>'value' AS v, f.valid_from_precision AS p "
                + "FROM facts f JOIN entities s ON s.id = f.subject_id "
                + "JOIN relation_types r ON r.id = f.predicate_id "
                + "WHERE f.kb_id = ? AND s.canonical_name = 'Acme' AND r.key = 'founded'",
                rs -> {
                    assertEquals("2015-03-01", rs.getString("v"));
                    assertEquals("day", rs.getString("p"));
                }, kb);

        ApiTestBase.Resp missing = preview(kb, "companies.xlsx", book, "sheet", "没有这张");
        assertEquals(422, missing.status(), missing.raw());
        assertEquals("sheet_not_found", missing.body().get("code").asText());
    }

    // ---- 拒绝 ----

    @Test
    void badInputsAreRefusedBeforeAnythingIsQueued() throws Exception {
        UUID kb = freshKb();
        String[][] cases = {
                {"notes.txt", COMPANIES_CSV, "mapping", FULL_MAPPING, "unsupported_table_format"},
                {"broken.xlsx", "not a zip at all", "mapping", FULL_MAPPING, "bad_table_file"},
                {"companies.csv", COMPANIES_CSV, "mapping", "not json", "bad_mapping"},
                {"companies.csv", COMPANIES_CSV, "mapping",
                        mapping("nope", "name", null), "unknown_entity_class"},
                {"companies.csv", COMPANIES_CSV, "mapping",
                        mapping("company", "没有这列", null), "column_not_in_table"},
                {"companies.csv", COMPANIES_CSV, "mapping",
                        mapping("company", "name", null, "ceo:relation:mentor"), "target_out_of_domain"},
                {"companies.csv", COMPANIES_CSV, "mapping",
                        mapping("company", "name", null, "name:attribute:founded"), "name_column_mapped"},
                {"companies.csv", COMPANIES_CSV, "mapping",
                        mapping("company", "name", null, "founded:attribute:mentor"), "unknown_target"},
                {"companies.csv", COMPANIES_CSV, "mapping",
                        mapping("company", "name", "没有这张"), "sheet_not_found"},
                {"twice.csv", "name,name,headcount\nAcme,X,1\n", "mapping",
                        mapping("company", "name", null), "duplicate_column"},
                {"only-header.csv", "name\n", "mapping", mapping("company", "name", null),
                        "empty_table"},
                {"blank.csv", "\n\n", "mapping", mapping("company", "name", null), "empty_table"},
        };
        for (String[] c : cases) {
            // 文件名、内容，中间是成对的表单项，最后一个是该报的码
            String[] form = java.util.Arrays.copyOfRange(c, 2, c.length - 1);
            String expected = c[c.length - 1];
            ApiTestBase.Resp r = preview(kb, c[0], bytes(c[1]), form);
            assertEquals(422, r.status(), c[0] + ": " + r.raw());
            assertEquals(expected, r.body().get("code").asText(), c[0]);
            // 导入端点同一个口径
            ApiTestBase.Resp applied = upload(base(kb) + "/table", ownerId, c[0], bytes(c[1]), form);
            assertEquals(422, applied.status(), c[0] + ": " + applied.raw());
            assertEquals(expected, applied.body().get("code").asText(), c[0]);
        }
        // 换工作表看表头是预览独有的表单项：点了一张没有的同样 422
        ApiTestBase.Resp noSheet = preview(kb, "companies.csv", bytes(COMPANIES_CSV),
                "sheet", "没有这张");
        assertEquals(422, noSheet.status(), noSheet.raw());
        assertEquals("sheet_not_found", noSheet.body().get("code").asText());
        // 上限：数据行超了直接拒，不悄悄截断
        StringBuilder big = new StringBuilder("name\n");
        for (int i = 0; i <= TableImportPlanner.MAX_ROWS; i++) {
            big.append("c").append(i).append('\n');
        }
        ApiTestBase.Resp tooMany = preview(kb, "big.csv", bytes(big.toString()), "mapping",
                mapping("company", "name", null));
        assertEquals(422, tooMany.status(), tooMany.raw());
        assertEquals("too_many_rows", tooMany.body().get("code").asText());
        assertEquals(0, count("SELECT count(*) FROM data_imports WHERE kb_id = ? AND kind = 'table'", kb));
    }

    @Test
    void viewersSeeTheHistoryButCannotImportTables() throws Exception {
        UUID kb = freshKb();
        JsonNode row = importNow(kb, "companies.csv", bytes(COMPANIES_CSV), FULL_MAPPING);
        assertEquals(403, upload(base(kb) + "/table/preview", viewerId, "companies.csv",
                bytes(COMPANIES_CSV), "mapping", FULL_MAPPING).status());
        assertEquals(403, upload(base(kb) + "/table", viewerId, "companies.csv",
                bytes(COMPANIES_CSV), "mapping", FULL_MAPPING).status());
        assertEquals(403, post(base(kb) + "/" + row.get("id").asText() + "/retry", viewerId, null)
                .status());
        ApiTestBase.Resp history = get(base(kb), viewerId);
        assertEquals(200, history.status(), history.raw());
        JsonNode first = history.body().get("imports").get(0);
        assertEquals("table", first.get("kind").asText());
        assertEquals("company", first.get("mapping").get("entity_type").asText());
        assertEquals(404, get(base(kb) + "/" + Uuids.nowV7(), viewerId).status());
    }

    // ---- 造工作簿 ----

    /** 两张工作表：「说明」在前（只有一句字），「公司」是数据（一个真日期格、一个数字格、一个文字格）。 */
    private static byte[] workbook() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet notes = book.createSheet("说明");
            notes.createRow(0).createCell(0).setCellValue("这是一份说明");
            XSSFSheet companies = book.createSheet("公司");
            XSSFRow head = companies.createRow(0);
            head.createCell(0).setCellValue("名称");
            head.createCell(1).setCellValue("成立日期");
            head.createCell(2).setCellValue("员工数");
            XSSFCellStyle date = book.createCellStyle();
            date.setDataFormat(book.createDataFormat().getFormat("yyyy\"年\"m\"月\"d\"日\""));
            XSSFRow acme = companies.createRow(1);
            acme.createCell(0).setCellValue("Acme");
            XSSFCell founded = acme.createCell(1);
            founded.setCellValue(LocalDate.of(2015, 3, 1));
            founded.setCellStyle(date);
            acme.createCell(2).setCellValue(1200);
            XSSFRow blue = companies.createRow(2);
            blue.createCell(0).setCellValue("蓝海能源");
            blue.createCell(1).setCellValue("2020");
            blue.createCell(2).setCellValue("300");
            book.write(out);
            return out.toByteArray();
        }
    }
}
