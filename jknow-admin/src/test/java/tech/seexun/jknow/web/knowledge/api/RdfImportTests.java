package tech.seexun.jknow.web.knowledge.api;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.GraphWriteService;
import tech.seexun.jknow.store.ResolutionService;
import tech.seexun.jknow.store.mapper.DataImportsMapper;
import tech.seexun.jknow.store.temporal.Validity;
import tech.seexun.jknow.web.knowledge.import_.RdfImportService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/**
 * 一次 RDF 导入（本体 + 实例数据同一个文件）：预览两块、先落本体再落实例、按 IRI 认实体、
 * 导不进的报数不猜、定义域不符照导进审核、同名并存不合并、导出保留原 IRI、重建清掉数据
 * 并在记录上如实标 cleared、重新导入。真库 + MockMvc 走完整的面。每例一座自拆的库。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RdfImportTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    private static final String OWNER_EMAIL = "t-rdfimport-" + RUN + "@test.local";
    private static final String VIEWER_EMAIL = "t-rdfimport-v-" + RUN + "@test.local";
    private static final String VOCAB = "http://example.org/vocab#";
    private static final String DATA = "http://example.org/data#";

    @Autowired
    RdfImportService imports;
    @Autowired
    GraphWriteService writes;
    @Autowired
    DataImportsMapper importRows;
    @Autowired
    ResolutionService resolution;

    private UUID orgId;
    private UUID ownerId;
    private UUID viewerId;
    private UUID wsId;
    private final List<UUID> kbs = new ArrayList<>();

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-t-rdfimport-" + RUN + "')",
                orgId);
        ownerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Import Owner')", ownerId, orgId, OWNER_EMAIL);
        viewerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Import Viewer')", viewerId, orgId, VIEWER_EMAIL);
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, ?)", wsId, orgId,
                "ws-t-rdfimport-" + RUN);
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

    /** 每例一座自拆的库：例子之间不靠执行顺序。 */
    private UUID freshKb() {
        UUID kb = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, ?)",
                kb, wsId, "kb-t-rdfimport-" + RUN);
        // 写权限只来自本库矩阵（工作区成员身份对开放库只等于只读）
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')",
                kb, ownerId);
        kbs.add(kb);
        return kb;
    }

    /** 先把「本体 + 实例」那个文件导进去，后面的例子要在它的本体上说话。 */
    private void withOntology(UUID kb) {
        imports.importNow(kb, ownerId, "all.ttl", bytes(combinedTtl("星辰智造")));
    }

    /** 本体（子类、定义域/值域、两种数据类型）+ 实例（多类型、导不进的四样）。 */
    private static String combinedTtl(String acmeLabel) {
        return """
                @prefix owl: <http://www.w3.org/2002/07/owl#> .
                @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
                @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
                @prefix ex: <http://example.org/vocab#> .
                @prefix d: <http://example.org/data#> .

                ex:Company a owl:Class ; rdfs:label "公司" .
                ex:Person a owl:Class ; rdfs:label "人物" .
                ex:Partner a owl:Class ; rdfs:subClassOf ex:Company .
                ex:supplies a owl:ObjectProperty ; rdfs:label "供货" ;
                    rdfs:domain ex:Company ; rdfs:range ex:Company .
                ex:ceo a owl:ObjectProperty ; rdfs:domain ex:Company ; rdfs:range ex:Person .
                ex:founded a owl:DatatypeProperty ; rdfs:domain ex:Company ; rdfs:range xsd:gYear .
                ex:headcount a owl:DatatypeProperty ; rdfs:domain ex:Company ;
                    rdfs:range xsd:integer .

                d:acme a ex:Partner, ex:Company ; rdfs:label "%s" ;
                    ex:founded "2019"^^xsd:gYear ; ex:headcount 1200 ; ex:supplies d:bluesea .
                d:bluesea a ex:Company ; rdfs:label "蓝海能源" ;
                    ex:founded "2020"^^xsd:gYear ; ex:ceo d:zhang .
                d:zhang a ex:Person ; rdfs:label "张三" .
                d:orphan a ex:Startup ; ex:unknownProp "x" ; ex:supplies "not an entity" ;
                    ex:founded "abc" ; ex:ceo ex:Company .
                """.formatted(acmeLabel);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private ApiTestBase.Resp upload(String path, UUID as, String filename, byte[] content)
            throws Exception {
        return upload(path, as, filename, content, null);
    }

    /** {@code nameLang} 非空时作为表单项 {@code name_lang} 一起交（实体的主名字用哪种语言）。 */
    private ApiTestBase.Resp upload(String path, UUID as, String filename, byte[] content,
                                    String nameLang) throws Exception {
        var req = multipart(path)
                .file(new MockMultipartFile("file", filename, "text/turtle", content))
                .accept(MediaType.APPLICATION_JSON);
        if (nameLang != null) {
            req = req.param("name_lang", nameLang);
        }
        if (as != null) {
            req = req.with(ruoyi(as));
        }
        var result = mockMvc.perform(req).andReturn();
        String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode body = raw.isEmpty() ? null : mapper.readTree(raw);
        return new ApiTestBase.Resp(result.getResponse().getStatus(), body, raw);
    }

    /** 导出是流式响应：MockMvc 里要等异步分发完才有正文。 */
    private String exportTtl(UUID kbId) throws Exception {
        var pending = mockMvc.perform(MockMvcRequestBuilders
                        .get("/api/v1/kbs/" + kbId + "/export?format=turtle").with(ruoyi(ownerId)))
                .andReturn();
        pending.getAsyncResult(30_000);
        var done = mockMvc.perform(MockMvcRequestBuilders.asyncDispatch(pending)).andReturn();
        assertEquals(200, done.getResponse().getStatus(),
                done.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return done.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private UUID relation(UUID kbId, String key) {
        return jdbc.queryForObject("SELECT id FROM relation_types WHERE kb_id = ? AND key = ?",
                UUID.class, kbId, key);
    }

    private static String base(UUID kb) {
        return "/api/v1/kbs/" + kb + "/imports";
    }

    private UUID entityByIri(UUID kb, String iri) {
        return jdbc.queryForObject("SELECT id FROM entities WHERE kb_id = ? AND iri = ?",
                UUID.class, kb, iri);
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    @Test
    void oneFileLandsItsVocabularyThenItsInstances() throws Exception {
        UUID kbId = freshKb();
        byte[] file = bytes(combinedTtl("星辰智造"));

        // 预览：两块都在，导不进的按原因报数，文件里声明的类和属性算「已在」
        ApiTestBase.Resp preview = upload(base(kbId) + "/preview", ownerId, "all.ttl", file);
        assertEquals(200, preview.status(), preview.raw());
        JsonNode ontology = preview.body().get("ontology");
        assertEquals(3, ontology.get("classes").size());
        assertEquals(2, ontology.get("relations").size());
        assertEquals(2, ontology.get("attributes").size());
        JsonNode entities = preview.body().get("entities");
        assertEquals(4, entities.get("entities").asLong(), entities.toPrettyString());
        assertEquals(4, entities.get("entities_created").asLong());
        // 5 条落 + 4 条导不进 = 文件里的 9 条实例事实
        assertEquals(9, entities.get("facts").asLong());
        assertEquals(1, entities.get("skipped").get("unknown_predicate").asLong());
        assertEquals(1, entities.get("skipped").get("object_shape").asLong());
        assertEquals(1, entities.get("skipped").get("datatype_mismatch").asLong());
        assertEquals(1, entities.get("skipped").get("vocabulary_object").asLong());
        assertEquals(1, entities.get("untyped").asLong());
        assertEquals(VOCAB + "Startup", entities.get("unknown_classes").get(0).get(0).asText());
        assertEquals(0, entities.get("extra_types").asLong(), "Partner 是 Company 的子类，只留最具体的");
        assertEquals(0, entities.get("signature_breaks").asLong());

        // 导入：排任务，记录是 queued；任务体在这里直接跑（测试里 worker 是关的）
        ApiTestBase.Resp apply = upload(base(kbId), ownerId, "all.ttl", file);
        assertEquals(200, apply.status(), apply.raw());
        UUID importId = UUID.fromString(apply.body().get("id").asText());
        ApiTestBase.Resp queued = get(base(kbId) + "/" + importId, viewerId);
        assertEquals("queued", queued.body().get("status").asText());
        imports.run(importId);

        var row = imports.get(kbId, importId);
        assertEquals("done", row.status());
        assertEquals(row.progressTotal(), row.progressDone());
        assertEquals(5, row.summary().get("entities").get("facts_new").asLong(),
                row.summary().toPrettyString());
        assertEquals(3, row.summary().get("classes_created").asLong());

        // 本体先落：类与属性都带着原 IRI
        assertEquals(3, count(
                "SELECT count(*) FROM entity_types WHERE kb_id = ? AND iri IS NOT NULL", kbId));
        assertEquals(4, count(
                "SELECT count(*) FROM relation_types WHERE kb_id = ? AND iri IS NOT NULL", kbId));

        // 实体：按 IRI 认、类型取最具体的、人工来源、名字是一条事实、来源是这次导入
        UUID acme = entityByIri(kbId, DATA + "acme");
        var acmeRow = jdbc.queryForMap("SELECT type_id, type_source, canonical_name, import_id, "
                + "specific_type FROM entities WHERE id = ?", acme);
        UUID partner = jdbc.queryForObject(
                "SELECT id FROM entity_types WHERE kb_id = ? AND key = 'partner'", UUID.class, kbId);
        assertEquals(partner, acmeRow.get("type_id"));
        assertEquals("human", acmeRow.get("type_source"));
        assertEquals("星辰智造", acmeRow.get("canonical_name"));
        assertEquals(importId, acmeRow.get("import_id"));
        assertNull(acmeRow.get("specific_type"));
        assertEquals(1, count("SELECT count(*) FROM facts f JOIN relation_types r ON r.id = f.predicate_id "
                + "WHERE r.kb_id = ? AND r.key = 'known_as' AND f.subject_id = ? "
                + "AND f.object_value->>'value' = '星辰智造'", kbId, acme));

        // 类不在本体里的：实体照建、不带类型，文件说的类记成类别词
        var orphan = jdbc.queryForMap("SELECT type_id, specific_type, canonical_name FROM entities "
                + "WHERE id = ?", entityByIri(kbId, DATA + "orphan"));
        assertNull(orphan.get("type_id"));
        assertEquals("Startup", orphan.get("specific_type"));
        assertEquals("orphan", orphan.get("canonical_name"), "没写标签的名字取 IRI 局部名");

        // 事实：值的形状、日期的有效期、置信度、来源
        var founded = jdbc.queryForMap("SELECT f.object_value::text AS v, f.valid_from_precision, "
                + "f.confidence, f.import_id FROM facts f JOIN relation_types r ON r.id = f.predicate_id "
                + "WHERE r.kb_id = ? AND r.key = 'founded' AND f.subject_id = ?", kbId, acme);
        assertEquals("2019", mapper.readTree((String) founded.get("v")).get("value").asText());
        assertEquals("year", founded.get("valid_from_precision"));
        assertEquals(1.0f, founded.get("confidence"));
        assertEquals(importId, founded.get("import_id"));
        var headcount = jdbc.queryForMap("SELECT f.object_value::text AS v FROM facts f "
                + "JOIN relation_types r ON r.id = f.predicate_id WHERE r.kb_id = ? "
                + "AND r.key = 'headcount' AND f.subject_id = ?", kbId, acme);
        JsonNode twelveHundred = mapper.readTree((String) headcount.get("v")).get("value");
        assertTrue(twelveHundred.isIntegralNumber(), "数字落成 JSON 数字");
        assertEquals(1200, twelveHundred.asLong());
        assertEquals(1, count("SELECT count(*) FROM facts f JOIN relation_types r ON r.id = f.predicate_id "
                + "WHERE r.kb_id = ? AND r.key = 'supplies' AND f.subject_id = ? AND f.object_id = ?",
                kbId, acme, entityByIri(kbId, DATA + "bluesea")));

        assertEquals(1, count("SELECT count(*) FROM audit_events WHERE kb_id = ? "
                + "AND action = 'rdf.imported'", kbId));
    }

    @Test
    void aResourceWhoseIriEndsInASlashIsNamedFromTheSegmentBeforeIt() throws Exception {
        UUID kbId = freshKb();
        // 链接数据的网址多以「/」收尾：最后一个斜杠之后是空串，没写标签也没写类型的资源
        // 曾因此建成空名字的实体（2026-12-15 拿真实的 FOAF 名片试导发现）
        byte[] file = bytes(combinedTtl("星辰智造") + """

                d:acme ex:supplies <https://example.org/partners/portal/> .
                d:bluesea ex:supplies <https://example.org/> .
                """);

        ApiTestBase.Resp apply = upload(base(kbId), ownerId, "all.ttl", file);
        assertEquals(200, apply.status(), apply.raw());
        UUID importId = UUID.fromString(apply.body().get("id").asText());
        imports.run(importId);
        assertEquals("done", imports.get(kbId, importId).status());

        assertEquals("portal", jdbc.queryForObject("SELECT canonical_name FROM entities WHERE id = ?",
                String.class, entityByIri(kbId, "https://example.org/partners/portal/")));
        // 去掉结尾的斜杠只剩主机名：就用主机名
        assertEquals("example.org", jdbc.queryForObject("SELECT canonical_name FROM entities WHERE id = ?",
                String.class, entityByIri(kbId, "https://example.org/")));
        assertEquals(0, count("SELECT count(*) FROM entities WHERE kb_id = ? "
                + "AND (canonical_name IS NULL OR btrim(canonical_name) = '')", kbId), "没有空名字的实体");
    }

    @Test
    void aViolationRecordFromTheSystemExportIsNotImportedBackAsAnEntity() throws Exception {
        UUID kbId = freshKb();
        // 系统的导出把公理违规（审核项）也写成资源。导回时它不是实体：这些违规由落库后的
        // 公理检查重新检出、重新进审核（2026-12-15 导出 → 导回实测，4 条违规曾多出 4 个没类型的实体）
        byte[] file = bytes(combinedTtl("星辰智造") + """

                <urn:utopia:kb:k:violation:1> a <urn:utopia:ns:AxiomViolation> ;
                    <urn:utopia:ns:kind> "signature" ;
                    <urn:utopia:ns:onStatement> <urn:utopia:kb:k:fact:f> ;
                    <urn:utopia:ns:status> "open" ;
                    <urn:utopia:ns:criterion> rdfs:range ;
                    <urn:utopia:ns:onRelation> ex:ceo .
                """);

        ApiTestBase.Resp preview = upload(base(kbId) + "/preview", ownerId, "all.ttl", file);
        assertEquals(200, preview.status(), preview.raw());
        JsonNode entities = preview.body().get("entities");
        assertEquals(4, entities.get("entities").asLong(), "违规记录不算实体");
        // 类不在本体的还是只有那一个（Startup）：系统的记账类型不进这个名单
        assertEquals(1, entities.get("unknown_classes").size(), entities.toPrettyString());
        assertEquals(VOCAB + "Startup", entities.get("unknown_classes").get(0).get(0).asText());

        ApiTestBase.Resp apply = upload(base(kbId), ownerId, "all.ttl", file);
        assertEquals(200, apply.status(), apply.raw());
        UUID importId = UUID.fromString(apply.body().get("id").asText());
        imports.run(importId);
        assertEquals("done", imports.get(kbId, importId).status());
        assertEquals(4, count("SELECT count(*) FROM entities WHERE kb_id = ?", kbId));
    }

    @Test
    void reimportingTheSameFileAddsNothingAndARenamedLabelBecomesAnotherName() {
        UUID kbId = freshKb();
        byte[] file = bytes(combinedTtl("星辰智造"));
        imports.importNow(kbId, ownerId, "all.ttl", file);
        long entities = count("SELECT count(*) FROM entities WHERE kb_id = ?", kbId);
        long facts = count("SELECT count(*) FROM facts WHERE kb_id = ? AND invalidated_at IS NULL",
                kbId);
        UUID acme = entityByIri(kbId, DATA + "acme");

        UUID second = imports.importNow(kbId, ownerId, "all.ttl", file);
        var summary = imports.get(kbId, second).summary().get("entities");
        assertEquals(0, summary.get("entities_created").asLong(), summary.toPrettyString());
        assertEquals(4, summary.get("entities_updated").asLong());
        assertEquals(0, summary.get("facts_new").asLong());
        assertEquals(5, summary.get("facts_existing").asLong());
        assertEquals(entities, count("SELECT count(*) FROM entities WHERE kb_id = ?", kbId));
        assertEquals(facts, count(
                "SELECT count(*) FROM facts WHERE kb_id = ? AND invalidated_at IS NULL", kbId));
        assertEquals(acme, entityByIri(kbId, DATA + "acme"), "还是同一个实体");

        // 文件改了名：显示名跟着改，旧名字的名事实留着（名字是事实）
        imports.importNow(kbId, ownerId, "all.ttl", bytes(combinedTtl("星辰智造集团")));
        assertEquals("星辰智造集团", jdbc.queryForObject(
                "SELECT canonical_name FROM entities WHERE id = ?", String.class, acme));
        assertEquals(2, count("SELECT count(*) FROM facts f JOIN relation_types r ON r.id = f.predicate_id "
                + "WHERE r.kb_id = ? AND r.key = 'known_as' AND f.subject_id = ?", kbId, acme));
    }

    @Test
    void aDomainBreakIsImportedAndLandsInReview() {
        UUID kbId = freshKb();
        withOntology(kbId);
        String ttl = "@prefix ex: <" + VOCAB + "> .\n@prefix d: <" + DATA + "> .\n"
                + "d:zhang ex:supplies d:acme .\n";
        var planned = imports.plan(kbId, "zhang-supplies.ttl", bytes(ttl));
        assertEquals(1, planned.entityPart().toJson().get("signature_breaks").asLong(),
                "人物不在「供货」的定义域里");
        imports.importNow(kbId, ownerId, "zhang-supplies.ttl", bytes(ttl));
        assertTrue(count("SELECT count(*) FROM axiom_violations v JOIN facts f ON f.id = v.left_fact "
                + "JOIN entities s ON s.id = f.subject_id WHERE v.kb_id = ? AND v.kind = 'signature' "
                + "AND s.iri = ?", kbId, DATA + "zhang") >= 1, "进了审核的公理违规");
    }

    @Test
    void sameNamesCoexistAndThePreviewSaysSo() {
        UUID kbId = freshKb();
        // 库里已经有一个同名的（抽取建的，没有 IRI）
        jdbc.update("INSERT INTO entities (id, kb_id, canonical_name) VALUES (?, ?, '星辰智造')",
                Uuids.nowV7(), kbId);
        var planned = imports.plan(kbId, "all.ttl", bytes(combinedTtl("星辰智造")));
        assertEquals(1, planned.entityPart().toJson().get("same_name").asLong());
        imports.importNow(kbId, ownerId, "all.ttl", bytes(combinedTtl("星辰智造")));
        assertEquals(2, count("SELECT count(*) FROM entities WHERE kb_id = ? "
                + "AND canonical_name = '星辰智造' AND merged_into IS NULL", kbId));
    }

    @Test
    void aRebuildClearsImportedDataTheRecordSaysSoAndRetryBringsItBack() throws Exception {
        UUID kbId = freshKb();
        UUID importId = imports.importNow(kbId, ownerId, "all.ttl", bytes(combinedTtl("星辰智造")));
        var before = get("/api/v1/kbs/" + kbId + "/imports/summary", ownerId);
        assertEquals(4, before.body().get("entities").asLong(), before.raw());

        // 重建知识图谱做的事：清整个图层，落完的导入记录改记 cleared
        writes.purgeGraph(kbId);
        importRows.markCleared(kbId);
        assertEquals("cleared", imports.get(kbId, importId).status());
        var after = get("/api/v1/kbs/" + kbId + "/imports/summary", ownerId);
        assertEquals(0, after.body().get("entities").asLong());
        assertEquals(0, after.body().get("facts").asLong());

        // 重新导入：用记录里的原文再排一次
        ApiTestBase.Resp retry = post(base(kbId) + "/" + importId + "/retry", ownerId, null);
        assertEquals(200, retry.status(), retry.raw());
        UUID again = UUID.fromString(retry.body().get("id").asText());
        assertFalse(again.equals(importId), "重新导入是一条新记录");
        imports.run(again);
        assertEquals("done", imports.get(kbId, again).status());
        assertEquals(4, count("SELECT count(*) FROM entities WHERE kb_id = ?", kbId));
    }

    @Test
    void theExportWritesImportedIrisBackVerbatim() throws Exception {
        UUID kbId = freshKb();
        withOntology(kbId);
        // 导出是流式响应：MockMvc 里要等异步分发完才有正文
        var pending = mockMvc.perform(MockMvcRequestBuilders
                        .get("/api/v1/kbs/" + kbId + "/export?format=turtle").with(ruoyi(ownerId)))
                .andReturn();
        assertTrue(pending.getRequest().isAsyncStarted(), "导出走流式响应");
        pending.getAsyncResult(30_000);
        var done = mockMvc.perform(MockMvcRequestBuilders.asyncDispatch(pending)).andReturn();
        assertEquals(200, done.getResponse().getStatus());
        String ttl = done.getResponse().getContentAsString(StandardCharsets.UTF_8);
        // Turtle 写出来的是全称还是前缀缩写由序列化器定，这里只认命名空间在、实体的 URN 不在
        assertTrue(ttl.contains("http://example.org/data#"),
                ttl.substring(0, Math.min(400, ttl.length())));
        assertTrue(ttl.contains("acme"), "实体按原 IRI 写出");
        assertTrue(ttl.contains("http://example.org/vocab#"), "类与属性留着原 IRI");
        assertFalse(ttl.contains(":entity:"), "没有一个实体被另铸 URN");
    }

    @Test
    void nTriplesFilesImportToo() {
        UUID kbId = freshKb();
        withOntology(kbId);
        String nt = "<" + DATA + "newco> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> <"
                + VOCAB + "Company> .\n"
                + "<" + DATA + "newco> <http://www.w3.org/2000/01/rdf-schema#label> \"新公司\" .\n"
                + "<" + DATA + "newco> <" + VOCAB + "supplies> <" + DATA + "acme> .\n";
        imports.importNow(kbId, ownerId, "new.nt", bytes(nt));
        UUID newco = entityByIri(kbId, DATA + "newco");
        assertNotNull(newco);
        assertEquals("新公司", jdbc.queryForObject(
                "SELECT canonical_name FROM entities WHERE id = ?", String.class, newco));
    }

    @Test
    void viewersWatchButCannotImportAndViewerSeesHistory() throws Exception {
        UUID kbId = freshKb();
        withOntology(kbId);
        assertEquals(403, upload(base(kbId) + "/preview", viewerId, "all.ttl",
                bytes(combinedTtl("星辰智造"))).status());
        assertEquals(403, post(base(kbId) + "/" + Uuids.nowV7() + "/retry", viewerId, null).status());
        ApiTestBase.Resp history = get(base(kbId), viewerId);
        assertEquals(200, history.status(), history.raw());
        assertTrue(history.body().get("imports").size() >= 1);
        JsonNode first = history.body().get("imports").get(0);
        for (String field : new String[]{"id", "filename", "format", "byte_size", "status",
                "progress_done", "progress_total", "summary", "imported_at"}) {
            assertTrue(first.has(field), field);
        }
        assertEquals(404, get(base(kbId) + "/" + Uuids.nowV7(), viewerId).status());
    }

    @Test
    void anUnreadableFileIsRefusedBeforeAnythingIsQueued() throws Exception {
        UUID kbId = freshKb();
        ApiTestBase.Resp bad = upload(base(kbId) + "/preview", ownerId, "broken.ttl",
                bytes("this is not rdf {{{"));
        assertEquals(422, bad.status(), bad.raw());
        assertEquals("bad_rdf_file", bad.body().get("code").asText());
        assertEquals(422,
                upload(base(kbId), ownerId, "broken.ttl", bytes("this is not rdf {{{")).status());
        assertEquals(0, count("SELECT count(*) FROM data_imports WHERE kb_id = ?", kbId));
    }

    @Test
    void resourcesOnlyTouchedByUnimportableTriplesDoNotBecomeEntities() throws Exception {
        UUID kbId = freshKb();
        String ttl = """
                @prefix owl: <http://www.w3.org/2002/07/owl#> .
                @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
                @prefix ex: <http://example.org/vocab#> .
                @prefix d: <http://example.org/data#> .

                <http://example.org/vocab> a owl:Ontology ; rdfs:label "供货词表" ; owl:versionInfo "1.0" .
                ex:Company a owl:Class ; rdfs:label "公司" ; owl:equivalentClass ex:Corporation .
                ex:supplies a owl:ObjectProperty ; rdfs:domain ex:Company ; rdfs:range ex:Company .

                d:acme a ex:Company ; rdfs:label "Acme" ; ex:supplies d:bluesea ;
                    <http://xmlns.com/foaf/0.1/page> <http://acme.example/> .
                d:note1 <http://example.org/vocab#relatedTo> d:note2 .
                d:bluesea rdfs:label "蓝海能源" .
                """;
        ApiTestBase.Resp preview = upload(base(kbId) + "/preview", ownerId, "mixed.ttl", bytes(ttl));
        assertEquals(200, preview.status(), preview.raw());

        JsonNode entities = preview.body().get("entities");
        // 导不进的三元组只是点到了那些资源：foaf:page 挂的网址、relatedTo 的两头都不是实体；
        // 本体声明（a owl:Ontology）带着标签也不是
        assertEquals(2, entities.get("entities").asLong(), entities.toPrettyString());
        assertEquals(2, entities.get("skipped").get("unknown_predicate").asLong(),
                entities.toPrettyString());

        // 「暂未投影」只数词表资源身上的：类上的 equivalentClass、本体声明上的 versionInfo；
        // 实例三元组的谓词（声明过的 supplies、没声明的）不混进来
        JsonNode unprojected = preview.body().get("ontology").get("unprojected");
        List<String> reported = new ArrayList<>();
        unprojected.forEach(u -> reported.add(u.get(0).asText()));
        assertEquals(List.of("http://www.w3.org/2002/07/owl#equivalentClass",
                "http://www.w3.org/2002/07/owl#versionInfo"), reported, unprojected.toPrettyString());

        imports.importNow(kbId, ownerId, "mixed.ttl", bytes(ttl));
        assertEquals(2, count("SELECT count(*) FROM entities WHERE kb_id = ?", kbId));
        assertEquals(0, count("SELECT count(*) FROM entities WHERE kb_id = ? AND iri IN (?, ?, ?, ?)",
                kbId, "http://acme.example/", DATA + "note1", DATA + "note2",
                "http://example.org/vocab"));
    }

    // ---- 导入自己的导出：具体化语句按账本回放 ----

    @Test
    void anExportBroughtIntoAnotherKbKeepsTheLedgerAndBringingItAgainAddsNothing() throws Exception {
        UUID source = freshKb();
        imports.importNow(source, ownerId, "all.ttl", bytes(combinedTtl("星辰智造")));
        UUID acme = entityByIri(source, DATA + "acme");
        UUID bluesea = entityByIri(source, DATA + "bluesea");
        UUID zhang = entityByIri(source, DATA + "zhang");
        // 源库里改两笔账：一条事实的置信度降下来；一条撤掉，再记一条新的
        jdbc.update("UPDATE facts SET confidence = 0.6 WHERE kb_id = ? AND subject_id = ? "
                + "AND predicate_id = ?", source, acme, relation(source, "supplies"));
        jdbc.update("UPDATE facts SET invalidated_at = now() - interval '10 days' WHERE kb_id = ? "
                + "AND subject_id = ? AND predicate_id = ?", source, bluesea,
                relation(source, "ceo"));
        writes.insertFact(source, bluesea, relation(source, "ceo"), zhang, Validity.empty(), 1.0f);

        UUID target = freshKb();
        String ttl = exportTtl(source);
        UUID back = imports.importNow(target, ownerId, "export.ttl", bytes(ttl));
        var summary = imports.get(target, back).summary().get("entities");
        // 4 条名字事实与批量插入的名字并在同一行上（已存在）；其余 6 条回放：5 现行 + 1 已撤销
        assertEquals(4, summary.get("entities_created").asLong(), summary.toPrettyString());
        assertEquals(6, summary.get("facts_new").asLong(), summary.toPrettyString());
        assertEquals(4, summary.get("facts_existing").asLong(), summary.toPrettyString());
        assertEquals(5, summary.get("statements").get("replayed_live").asLong(),
                summary.toPrettyString());
        assertEquals(1, summary.get("statements").get("replayed_retracted").asLong(),
                summary.toPrettyString());
        assertEquals(0, summary.get("supersedes_unresolved").asLong());

        // 账本原样：实体数、事实总数、已撤销数、置信度、记录时间都对得上
        String all = "SELECT count(*) FROM facts WHERE kb_id = ?";
        String retracted = "SELECT count(*) FROM facts WHERE kb_id = ? AND invalidated_at IS NOT NULL";
        assertEquals(1, count(retracted, source));
        assertEquals(count(all, source), count(all, target));
        assertEquals(1, count(retracted, target), "撤掉的那条回来时仍是撤掉的");
        assertEquals(count("SELECT count(*) FROM entities WHERE kb_id = ?", source),
                count("SELECT count(*) FROM entities WHERE kb_id = ?", target));
        assertEquals(0.6f, jdbc.queryForObject("SELECT confidence FROM facts WHERE kb_id = ? "
                + "AND subject_id = ? AND predicate_id = ?", Float.class, target,
                entityByIri(target, DATA + "acme"), relation(target, "supplies")));
        String liveCeo = "SELECT recorded_at FROM facts WHERE kb_id = ? AND subject_id = ? "
                + "AND predicate_id = ? AND invalidated_at IS NULL";
        assertEquals(jdbc.queryForObject(liveCeo, OffsetDateTime.class, source, bluesea,
                        relation(source, "ceo")),
                jdbc.queryForObject(liveCeo, OffsetDateTime.class, target,
                        entityByIri(target, DATA + "bluesea"), relation(target, "ceo")),
                "记录时间原样带回");
        // 现行事实只有一份：纯三元组与语句说的是同一条，只导一次
        assertEquals(1, count(liveCeo.replace("SELECT recorded_at", "SELECT count(*)"), target,
                entityByIri(target, DATA + "bluesea"), relation(target, "ceo")));

        // 同一份文件再导一次：一行不多
        long facts = count(all, target);
        var twice = imports.get(target, imports.importNow(target, ownerId, "export.ttl", bytes(ttl)))
                .summary().get("entities");
        assertEquals(0, twice.get("entities_created").asLong(), twice.toPrettyString());
        assertEquals(0, twice.get("facts_new").asLong(), twice.toPrettyString());
        assertEquals(facts, count(all, target));

        // 词表也原样：导出里带着内建名字关系 known_as 的声明（没 IRI 的行按 key 铸 IRI），
        // 导回来认得出它就是本库那一行，不能多出一行；第二代的导出再导回来同样不多
        String vocab = "SELECT key || ':' || kind FROM relation_types WHERE kb_id = ? ORDER BY key";
        assertEquals(jdbc.queryForList(vocab, String.class, source), jdbc.queryForList(vocab, String.class, target));
        String own = exportTtl(target);
        imports.importNow(target, ownerId, "own.ttl", bytes(own));
        assertEquals(jdbc.queryForList(vocab, String.class, source), jdbc.queryForList(vocab, String.class, target),
                "第二代导出再导回来，词表不多一行");
    }

    @Test
    void anExportBroughtBackIntoItsOwnKbRecognisesItsOwnRowsAndRestoresALostFact() throws Exception {
        UUID kbId = freshKb();
        withOntology(kbId);
        // 抽取建的实体没有 IRI：导出时给它铸一个本库的 URN
        UUID person = Uuids.nowV7();
        UUID partner = jdbc.queryForObject(
                "SELECT id FROM entity_types WHERE kb_id = ? AND key = 'partner'", UUID.class, kbId);
        jdbc.update("INSERT INTO entities (id, kb_id, type_id, canonical_name) VALUES (?, ?, ?, '新伙伴')",
                person, kbId, partner);
        UUID acme = entityByIri(kbId, DATA + "acme");
        GraphWriteService.FactWrite fact = writes.insertFact(kbId, acme, relation(kbId, "supplies"),
                person, Validity.empty(), 0.75f);
        String ttl = exportTtl(kbId);
        // 丢了一条事实（账本不删行，这里模拟丢失）
        jdbc.update("DELETE FROM facts WHERE id = ?", fact.id());

        UUID back = imports.importNow(kbId, ownerId, "export.ttl", bytes(ttl));
        var summary = imports.get(kbId, back).summary().get("entities");
        assertEquals(0, summary.get("entities_created").asLong(), "同库恢复不再把实体复制一遍");
        assertEquals(5, summary.get("entities_updated").asLong(), summary.toPrettyString());
        assertEquals(1, summary.get("facts_new").asLong(), "丢的那一条回来了");
        // 其余每一行都是已存在：回放的 + 已存在的 = 库里现行的事实行
        long live = count("SELECT count(*) FROM facts WHERE kb_id = ? AND invalidated_at IS NULL", kbId);
        assertEquals(live, summary.get("statements").get("replayed_live").asLong()
                + summary.get("statements").get("replayed_retracted").asLong()
                + summary.get("facts_existing").asLong(), summary.toPrettyString());

        // 回来的还是原来那一行（同一个 id），置信度、记录时间都在
        assertEquals(0.75f, jdbc.queryForObject("SELECT confidence FROM facts WHERE id = ?",
                Float.class, fact.id()));
        assertEquals(jdbc.queryForObject("SELECT recorded_at FROM facts WHERE id = ?",
                        OffsetDateTime.class, fact.id()).getYear(),
                OffsetDateTime.now().getYear());
        // 实体上记下了那个 IRI：下次按 IRI 就认得
        assertNotNull(jdbc.queryForObject("SELECT iri FROM entities WHERE id = ?", String.class, person));

        long entities = count("SELECT count(*) FROM entities WHERE kb_id = ?", kbId);
        UUID again = imports.importNow(kbId, ownerId, "export.ttl", bytes(ttl));
        assertEquals(0, imports.get(kbId, again).summary().get("entities").get("facts_new").asLong());
        assertEquals(entities, count("SELECT count(*) FROM entities WHERE kb_id = ?", kbId));
    }

    @Test
    void theChosenNameLanguageDecidesTheMainNameAndTheRestBecomeAliases() throws Exception {
        String ttl = """
                @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
                @prefix ex: <http://example.org/vocab#> .
                @prefix d: <http://example.org/data#> .

                d:tencent a ex:Company ; rdfs:label "Tencent"@en, "腾讯"@zh, "騰訊"@zh-hant .
                """;
        // 预览报出文件里有哪些语言（主标签，按标签数从多到少）
        UUID previewKb = freshKb();
        withOntology(previewKb);
        JsonNode langs = imports.plan(previewKb, "multi.ttl", bytes(ttl)).entityPart().toJson()
                .get("label_languages");
        assertEquals(List.of("zh", 2), List.of(langs.get(0).get(0).asText(), langs.get(0).get(1).asInt()));
        assertEquals("en", langs.get(1).get(0).asText());

        UUID zhKb = freshKb();
        withOntology(zhKb);
        ApiTestBase.Resp apply = upload(base(zhKb), ownerId, "multi.ttl", bytes(ttl), "zh");
        UUID zhImport = UUID.fromString(apply.body().get("id").asText());
        assertEquals("zh", imports.get(zhKb, zhImport).nameLang(), "选定的事记在导入记录上");
        imports.run(zhImport);
        assertEquals("腾讯", jdbc.queryForObject("SELECT canonical_name FROM entities WHERE id = ?",
                String.class, entityByIri(zhKb, DATA + "tencent")));
        // 另外的语言都是名字事实
        assertEquals(3, count("SELECT count(*) FROM facts f JOIN relation_types r ON r.id = f.predicate_id "
                + "WHERE r.kb_id = ? AND r.key = 'known_as' AND f.subject_id = ?", zhKb,
                entityByIri(zhKb, DATA + "tencent")));

        UUID enKb = freshKb();
        withOntology(enKb);
        UUID enImport = UUID.fromString(upload(base(enKb), ownerId, "multi.ttl", bytes(ttl), "en")
                .body().get("id").asText());
        imports.run(enImport);
        assertEquals("Tencent", jdbc.queryForObject("SELECT canonical_name FROM entities WHERE id = ?",
                String.class, entityByIri(enKb, DATA + "tencent")));

        // 不选：文件里第一个（原系统的做法）
        UUID firstKb = freshKb();
        withOntology(firstKb);
        imports.importNow(firstKb, ownerId, "multi.ttl", bytes(ttl));
        assertEquals("Tencent", jdbc.queryForObject("SELECT canonical_name FROM entities WHERE id = ?",
                String.class, entityByIri(firstKb, DATA + "tencent")));
    }

    @Test
    void thePreviewCountsStatementsAndSaysWhatItDoesNotRead() throws Exception {
        UUID kbId = freshKb();
        withOntology(kbId);
        // 导出的形状：现行事实既有纯三元组又有语句；派生的语句带标记；另有文档记录
        String ttl = """
                @prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
                @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
                @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
                @prefix ex: <http://example.org/vocab#> .
                @prefix d: <http://example.org/data#> .
                @prefix utopia: <urn:utopia:ns:> .
                @prefix prov: <http://www.w3.org/ns/prov#> .
                @prefix schema: <https://schema.org/> .

                d:acme ex:ceo d:zhang .
                <urn:utopia:kb:x:fact:1> a rdf:Statement ;
                    rdf:subject d:acme ; rdf:predicate ex:ceo ; rdf:object d:zhang ;
                    schema:validFrom "2019"^^xsd:gYear ;
                    prov:generatedAtTime "2024-03-01T10:00:00Z"^^xsd:dateTime ;
                    utopia:confidence "0.80"^^xsd:decimal ;
                    prov:wasDerivedFrom <urn:utopia:kb:x:document:9> ; utopia:quote "张三任 CEO" .
                <urn:utopia:kb:x:derived:2> a rdf:Statement ;
                    rdf:subject d:acme ; rdf:predicate ex:ceo ; rdf:object d:zhang ; utopia:derived true .
                <urn:utopia:kb:x:fact:3> a rdf:Statement ; rdf:subject d:acme .
                <urn:utopia:kb:x:document:9> a prov:Entity ; rdfs:label "report.pdf" .
                """;
        JsonNode entities = upload(base(kbId) + "/preview", ownerId, "export.ttl", bytes(ttl))
                .body().get("entities");
        // 文档是记录不是实体；acme、zhang 是库里已有的
        assertEquals(2, entities.get("entities").asLong(), entities.toPrettyString());
        assertEquals(0, entities.get("entities_created").asLong());
        JsonNode statements = entities.get("statements");
        assertEquals(1, statements.get("live").asLong(), statements.toPrettyString());
        // 两条读不出：派生的（落完重新推导）、缺谓宾的
        assertEquals(1, entities.get("skipped").get("derived_statement").asLong(),
                entities.toPrettyString());
        assertEquals(1, entities.get("skipped").get("incomplete_statement").asLong());
        assertEquals(1, entities.get("evidence_not_restored").asLong(), "出处导不回，如实报数");

        UUID importId = imports.importNow(kbId, ownerId, "export.ttl", bytes(ttl));
        assertEquals("done", imports.get(kbId, importId).status());
        UUID acme = entityByIri(kbId, DATA + "acme");
        UUID zhang = entityByIri(kbId, DATA + "zhang");
        // 纯三元组与语句是同一条事实：只落一行，带的是语句上的账
        var fact = jdbc.queryForMap("SELECT confidence, valid_from_precision FROM facts WHERE kb_id = ? "
                        + "AND subject_id = ? AND predicate_id = ? AND object_id = ?",
                kbId, acme, relation(kbId, "ceo"), zhang);
        assertEquals(0.8f, fact.get("confidence"));
        assertEquals("year", fact.get("valid_from_precision"));
        assertEquals(4, count("SELECT count(*) FROM entities WHERE kb_id = ?", kbId),
                "文档记录没有成为实体");
    }

    // ---- owl:sameAs：身份别名 ----

    private static final String PREFIXES = "@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
            + "@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n"
            + "@prefix ex: <" + VOCAB + "> .\n@prefix d: <" + DATA + "> .\n";

    private long aliases(UUID kbId) {
        return count("SELECT count(*) FROM entity_iri_aliases WHERE kb_id = ?", kbId);
    }

    /** 导出里有没有这句身份声明（Turtle 在哪儿换行由序列化器定，只认三个项的先后）。 */
    private static boolean saysSameAs(String ttl, String subject, String object) {
        return java.util.regex.Pattern.compile("<" + java.util.regex.Pattern.quote(subject)
                + ">\\s+(?:owl:sameAs|<http://www.w3.org/2002/07/owl#sameAs>)\\s+<"
                + java.util.regex.Pattern.quote(object) + ">").matcher(ttl).find();
    }

    private JsonNode entityPlan(UUID kbId, String ttl) {
        return imports.plan(kbId, "same.ttl", bytes(ttl)).entityPart().toJson();
    }

    @Test
    void owlSameAsJoinsTheIrisIntoOneEntityAndTheAliasesComeBackOut() throws Exception {
        UUID kbId = freshKb();
        withOntology(kbId);
        UUID acme = entityByIri(kbId, DATA + "acme");
        // 另外两个 IRI 说自己就是星辰智造；一条事实指到别名上
        String ttl = PREFIXES + """
                d:xingchen a ex:Company ; rdfs:label "星辰智造" ; owl:sameAs d:acme , d:wd .
                d:wd rdfs:label "Acme" .
                d:bluesea ex:supplies d:wd .
                """;
        JsonNode preview = entityPlan(kbId, ttl);
        assertEquals(1, preview.get("identity_groups").asLong(), preview.toPrettyString());
        assertEquals(0, preview.get("merges").size(), preview.toPrettyString());
        // 那组身份是一个实体；bluesea 自己另算一个（它被一条事实点到）
        assertEquals(2, preview.get("entities").asLong(), preview.toPrettyString());
        assertEquals(2, preview.get("entities_updated").asLong(), preview.toPrettyString());
        assertEquals(0, preview.get("unknown_predicates").size(), "owl:sameAs 不再是未知谓词");

        UUID importId = imports.importNow(kbId, ownerId, "same.ttl", bytes(ttl));
        var summary = imports.get(kbId, importId).summary().get("entities");
        assertEquals(0, summary.get("merged_pairs").asLong(), summary.toPrettyString());
        assertEquals(4, count("SELECT count(*) FROM entities WHERE kb_id = ?", kbId), "没有多建实体");
        assertEquals(2, aliases(kbId));
        assertEquals(acme, jdbc.queryForObject("SELECT entity_id FROM entity_iri_aliases "
                + "WHERE kb_id = ? AND iri = ?", UUID.class, kbId, DATA + "wd"));
        // 指到别名上的事实落在那一个实体身上；主 IRI 不动；别名上的名字成了它的另一个名字
        assertEquals(acme, jdbc.queryForObject("SELECT object_id FROM facts f JOIN relation_types r "
                + "ON r.id = f.predicate_id WHERE f.kb_id = ? AND r.key = 'supplies' "
                + "AND f.subject_id = (SELECT id FROM entities WHERE kb_id = ? AND iri = ?) "
                + "AND f.invalidated_at IS NULL", UUID.class, kbId, kbId, DATA + "bluesea"));
        assertEquals(acme, entityByIri(kbId, DATA + "acme"));
        assertEquals("星辰智造", jdbc.queryForObject("SELECT canonical_name FROM entities WHERE id = ?",
                String.class, acme), "别名上的标签不改显示名");
        assertEquals(2, count("SELECT count(*) FROM facts f JOIN relation_types r ON r.id = f.predicate_id "
                + "WHERE r.kb_id = ? AND r.key = 'known_as' AND f.subject_id = ?", kbId, acme),
                "星辰智造、Acme");

        String export = exportTtl(kbId);
        assertTrue(saysSameAs(export, DATA + "xingchen", DATA + "acme"), export);
        assertTrue(saysSameAs(export, DATA + "wd", DATA + "acme"), export);

        // 同库重导（别名已在，认出来就是它）：不多实体、不多别名
        imports.importNow(kbId, ownerId, "same.ttl", bytes(ttl));
        assertEquals(4, count("SELECT count(*) FROM entities WHERE kb_id = ?", kbId));
        assertEquals(2, aliases(kbId));

        // 导出的文件导回本库：别名说的与主 IRI 说的认到同一个——不合并、不多建、不多别名
        UUID back = imports.importNow(kbId, ownerId, "export.ttl", bytes(export));
        var again = imports.get(kbId, back).summary().get("entities");
        assertEquals(0, again.get("merged_pairs").asLong(), again.toPrettyString());
        assertEquals(0, again.get("entities_created").asLong(), again.toPrettyString());
        assertEquals(2, aliases(kbId));
        assertEquals(4, count("SELECT count(*) FROM entities WHERE kb_id = ?", kbId));
    }

    @Test
    void anIdentityThatHitsTwoEntitiesMergesThemAndTheMergeCanBeReverted() throws Exception {
        UUID kbId = freshKb();
        withOntology(kbId);
        UUID acme = entityByIri(kbId, DATA + "acme");
        UUID bluesea = entityByIri(kbId, DATA + "bluesea");
        // 蓝海建得更早：撞上之后它留下
        jdbc.update("UPDATE entities SET created_at = created_at - interval '1 day' WHERE id = ?",
                bluesea);
        String ttl = PREFIXES + "d:acme owl:sameAs d:bluesea .\n";
        JsonNode preview = entityPlan(kbId, ttl);
        assertEquals(1, preview.get("identity_groups").asLong(), preview.toPrettyString());
        // 预览先列出将合并的对（被并方, 存活方）
        assertEquals("[[\"星辰智造\",\"蓝海能源\"]]", preview.get("merges").toString(),
                preview.toPrettyString());

        UUID importId = imports.importNow(kbId, ownerId, "same.ttl", bytes(ttl));
        assertEquals(1, imports.get(kbId, importId).summary().get("entities")
                .get("merged_pairs").asLong());
        var merge = jdbc.queryForMap("SELECT id, reason, reverted_at FROM entity_merges "
                + "WHERE kb_id = ? AND source_id = ? AND target_id = ?", kbId, acme, bluesea);
        assertEquals("owl:sameAs：same.ttl", merge.get("reason"));
        assertEquals("蓝海能源", jdbc.queryForObject("SELECT canonical_name FROM entities WHERE id = ?",
                String.class, bluesea), "文件没写标签：存活方的名字不动");
        assertEquals(bluesea, jdbc.queryForMap("SELECT merged_into FROM entities WHERE id = ?", acme)
                .get("merged_into"));
        // 被并方的事实搬到了存活方；两边互指的那条（acme supplies bluesea，合并后成自环）作废
        assertEquals(1, count("SELECT count(*) FROM facts f JOIN relation_types r ON r.id = f.predicate_id "
                + "WHERE f.kb_id = ? AND r.key = 'founded' AND f.subject_id = ? "
                + "AND f.object_value->>'value' = '2019' AND f.invalidated_at IS NULL", kbId, bluesea));
        assertEquals(0, count("SELECT count(*) FROM facts f JOIN relation_types r ON r.id = f.predicate_id "
                + "WHERE f.kb_id = ? AND r.key = 'supplies' AND f.subject_id = ? AND f.object_id = ? "
                + "AND f.invalidated_at IS NULL", kbId, bluesea, bluesea));
        assertEquals(0, aliases(kbId), "两个 IRI 都是主 IRI：靠合并链认，不记别名");
        String export = exportTtl(kbId);
        assertTrue(saysSameAs(export, DATA + "acme", DATA + "bluesea"), export);

        // 同库重导原文件：acme 沿合并链认到蓝海——不再合并、不再建
        UUID again = imports.importNow(kbId, ownerId, "all.ttl", bytes(combinedTtl("星辰智造")));
        assertEquals(0, imports.get(kbId, again).summary().get("entities").get("merged_pairs").asLong());
        assertEquals(1, count("SELECT count(*) FROM entity_merges WHERE kb_id = ?", kbId));
        assertEquals(4, count("SELECT count(*) FROM entities WHERE kb_id = ?", kbId));

        // 撤销合并：两个实体各归各位，导出里不再有这句
        resolution.revertMerge(kbId, (UUID) merge.get("id"));
        assertNull(jdbc.queryForMap("SELECT merged_into FROM entities WHERE id = ?", acme)
                .get("merged_into"));
        assertFalse(saysSameAs(exportTtl(kbId), DATA + "acme", DATA + "bluesea"));
        // 撤销之后再导同一个文件：又是两个实体撞上，预览照样报出来
        assertEquals(1, entityPlan(kbId, ttl).get("merges").size());
    }

    @Test
    void anAliasFollowsTheMergeChain() {
        UUID kbId = freshKb();
        withOntology(kbId);
        UUID acme = entityByIri(kbId, DATA + "acme");
        UUID bluesea = entityByIri(kbId, DATA + "bluesea");
        imports.importNow(kbId, ownerId, "same.ttl", bytes(PREFIXES + "d:wd owl:sameAs d:acme .\n"));
        assertEquals(1, aliases(kbId));
        // 人工把 acme 并进蓝海：别名行还指着已被合并的那个
        jdbc.update("UPDATE entities SET created_at = created_at - interval '1 day' WHERE id = ?",
                bluesea);
        resolution.mergeEntities(kbId, acme, bluesea, ownerId, "test");
        assertEquals(acme, jdbc.queryForObject("SELECT entity_id FROM entity_iri_aliases "
                + "WHERE kb_id = ? AND iri = ?", UUID.class, kbId, DATA + "wd"), "别名不随合并搬动");

        // 按 wd 认出的是活着的蓝海：不建新实体，也不把蓝海再并一次
        String ttl = PREFIXES + "d:wd rdfs:label \"Alias\" .\n";
        JsonNode preview = entityPlan(kbId, ttl);
        assertEquals(0, preview.get("entities_created").asLong(), preview.toPrettyString());
        assertEquals(0, preview.get("merges").size(), preview.toPrettyString());
        imports.importNow(kbId, ownerId, "wd.ttl", bytes(ttl));
        assertEquals(4, count("SELECT count(*) FROM entities WHERE kb_id = ?", kbId));
        assertEquals(1, count("SELECT count(*) FROM entity_merges WHERE kb_id = ?", kbId));
        assertEquals(1, count("SELECT count(*) FROM facts f JOIN relation_types r ON r.id = f.predicate_id "
                + "WHERE r.kb_id = ? AND r.key = 'known_as' AND f.subject_id = ? "
                + "AND f.object_value->>'value' = 'Alias'", kbId, bluesea), "名字落到了存活方身上");
    }

    @Test
    void aFileThatMentionsAnEntityWithoutALabelLeavesItsNameAlone() {
        UUID kbId = freshKb();
        withOntology(kbId);
        // 只加一条事实的文件：两头都是库里已有的实体，文件没重写它们的标签
        byte[] file = bytes(PREFIXES + "d:zhang ex:supplies d:acme .\n");
        JsonNode preview = imports.plan(kbId, "fact.ttl", file).entityPart().toJson();
        assertEquals(2, preview.get("entities").asLong(), preview.toPrettyString());
        assertEquals(0, preview.get("untyped").asLong(),
                "只被事实指到的已有实体带着库里的类型：不算无类型 " + preview.toPrettyString());
        imports.importNow(kbId, ownerId, "fact.ttl", file);
        assertEquals("星辰智造", jdbc.queryForObject("SELECT canonical_name FROM entities "
                + "WHERE kb_id = ? AND iri = ?", String.class, kbId, DATA + "acme"),
                "从前这里会被改成 IRI 推出来的「acme」");
        assertEquals("张三", jdbc.queryForObject("SELECT canonical_name FROM entities "
                + "WHERE kb_id = ? AND iri = ?", String.class, kbId, DATA + "zhang"));
        assertEquals(1, count("SELECT count(*) FROM facts f JOIN relation_types r ON r.id = f.predicate_id "
                + "WHERE f.kb_id = ? AND r.key = 'supplies' AND f.invalidated_at IS NULL "
                + "AND f.subject_id = (SELECT id FROM entities WHERE kb_id = ? AND iri = ?)",
                kbId, kbId, DATA + "zhang"), "事实照落");
    }

    @Test
    void an_alias_is_one_iri_of_one_entity_and_never_a_main_iri() {
        UUID kbId = freshKb();
        withOntology(kbId);
        UUID acme = entityByIri(kbId, DATA + "acme");
        UUID zhang = entityByIri(kbId, DATA + "zhang");
        // 别名不许是某个实体的主 IRI
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "INSERT INTO entity_iri_aliases (iri, kb_id, entity_id) VALUES (?, ?, ?)",
                DATA + "acme", kbId, zhang));
        // 库内唯一：一个 IRI 只指一个实体
        jdbc.update("INSERT INTO entity_iri_aliases (iri, kb_id, entity_id) VALUES (?, ?, ?)",
                DATA + "alias", kbId, zhang);
        assertThrows(DuplicateKeyException.class, () -> jdbc.update(
                "INSERT INTO entity_iri_aliases (iri, kb_id, entity_id) VALUES (?, ?, ?)",
                DATA + "alias", kbId, acme));
        // 别名与所指的实体同库
        UUID foreign = Uuids.nowV7();
        jdbc.update("INSERT INTO entities (id, kb_id, canonical_name) VALUES (?, ?, '别的库的实体')",
                foreign, freshKb());
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "INSERT INTO entity_iri_aliases (iri, kb_id, entity_id) VALUES (?, ?, ?)",
                DATA + "cross", kbId, foreign));
        // 实体删了别名跟着删
        jdbc.update("DELETE FROM entities WHERE id = ?", zhang);
        assertEquals(0, aliases(kbId));
    }

    // ---- 带图名的文件：TriG / N-Quads ----

    /**
     * 词表 + 实例，四处用到图名：「北方精密 供货 阀门」在默认图与命名图里各写一次；阀门只在命名图里
     * 有类型与一条反向的供货；本系统的派生图里有一条（不导）。{@code nquads} 为真是同一份内容的
     * N-Quads 写法。
     */
    private static String quadFile(UUID kbId, boolean nquads) {
        String derived = "urn:utopia:kb:" + kbId + ":graph:derived";
        if (!nquads) {
            return """
                    @prefix owl: <http://www.w3.org/2002/07/owl#> .
                    @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
                    @prefix ex: <http://example.org/vocab#> .
                    @prefix d: <http://example.org/data#> .

                    ex:Company a owl:Class ; rdfs:label "公司" .
                    ex:Person a owl:Class ; rdfs:label "人物" .
                    ex:supplies a owl:ObjectProperty ; rdfs:label "供货" ;
                        rdfs:domain ex:Company ; rdfs:range ex:Company .
                    ex:ceo a owl:ObjectProperty ; rdfs:domain ex:Company ; rdfs:range ex:Person .

                    d:north a ex:Company ; rdfs:label "北方精密" ; ex:ceo d:li ; ex:supplies d:valve .
                    d:li a ex:Person ; rdfs:label "李四" .
                    d:valve rdfs:label "阀门" .

                    <http://example.org/graphs/g1> {
                        d:valve a ex:Company .
                        d:north ex:supplies d:valve .
                        d:valve ex:supplies d:north .
                    }
                    <%s> {
                        d:li ex:supplies d:north .
                    }
                    """.formatted(derived);
        }
        return nQuads(derived, """
                ex:Company rdf:type owl:Class
                ex:Company rdfs:label "公司"
                ex:Person rdf:type owl:Class
                ex:Person rdfs:label "人物"
                ex:supplies rdf:type owl:ObjectProperty
                ex:supplies rdfs:label "供货"
                ex:supplies rdfs:domain ex:Company
                ex:supplies rdfs:range ex:Company
                ex:ceo rdf:type owl:ObjectProperty
                ex:ceo rdfs:domain ex:Company
                ex:ceo rdfs:range ex:Person
                d:north rdf:type ex:Company
                d:north rdfs:label "北方精密"
                d:north ex:ceo d:li
                d:li rdf:type ex:Person
                d:li rdfs:label "李四"
                d:north ex:supplies d:valve
                d:valve rdfs:label "阀门"
                d:valve rdf:type ex:Company g:
                d:north ex:supplies d:valve g:
                d:valve ex:supplies d:north g:
                d:li ex:supplies d:north derived:
                """);
    }

    /** 把「主 谓 宾 [图名]」一行行写成 N-Quads：项写成前缀名（ex、d、owl、rdfs、rdf；图名 g:、derived:）或字面量。 */
    private static String nQuads(String derived, String lines) {
        java.util.Map<String, String> ns = new java.util.HashMap<>();
        ns.put("rdf", "http://www.w3.org/1999/02/22-rdf-syntax-ns#");
        ns.put("owl", "http://www.w3.org/2002/07/owl#");
        ns.put("rdfs", "http://www.w3.org/2000/01/rdf-schema#");
        ns.put("ex", VOCAB);
        ns.put("d", DATA);
        ns.put("g", "http://example.org/graphs/g1");
        ns.put("derived", derived);
        StringBuilder out = new StringBuilder();
        for (String line : lines.strip().split("\n")) {
            for (String item : line.strip().split(" ")) {
                int colon = item.indexOf(':');
                out.append(colon < 0 || item.startsWith("\"") ? item
                        : "<" + ns.get(item.substring(0, colon)) + item.substring(colon + 1) + ">").append(' ');
            }
            out.append(".\n");
        }
        return out.toString();
    }

    @Test
    void trigAndNQuadsImportTheirNamedGraphsMergedIntoTheDefaultGraph() throws Exception {
        for (boolean nquads : new boolean[] {false, true}) {
            String format = nquads ? "nquads" : "trig";
            UUID kbId = freshKb();
            String filename = nquads ? "quads.nq" : "quads.trig";
            byte[] file = bytes(quadFile(kbId, nquads));

            // 预览：认出格式、报出命名图个数；命名图里的与默认图合并、去重；派生图不导
            ApiTestBase.Resp preview = upload(base(kbId) + "/preview", ownerId, filename, file);
            assertEquals(200, preview.status(), preview.raw());
            assertEquals(format, preview.body().get("format").asText(), preview.raw());
            assertEquals(1, preview.body().get("named_graphs").asLong(), preview.raw());
            assertEquals(2, preview.body().get("ontology").get("classes").size(), preview.raw());
            JsonNode entities = preview.body().get("entities");
            assertEquals(3, entities.get("entities").asLong(), preview.raw());
            // 与首例同一口径：facts 是文件里的实例事实总数（落 + 导不进），派生图里那条也在导不进里
            assertEquals(4, entities.get("facts").asLong(), "同一条写两处只算一条 " + entities.toPrettyString());
            assertEquals(1, entities.get("skipped").get("derived_graph").asLong(), entities.toPrettyString());
            assertEquals(1, entities.get("skipped").size(), "除派生图外没有别的导不进 " + entities.toPrettyString());
            assertEquals(0, entities.get("untyped").asLong(), "类型在命名图里的也算");

            // 只认扩展名：同一个字节叫 .ttl 按 Turtle 解析，GRAPH 块就是语法错
            if (!nquads) {
                ApiTestBase.Resp wrong = upload(base(kbId) + "/preview", ownerId, "quads.ttl", file);
                assertNotEquals(200, wrong.status(), wrong.raw());
            }

            ApiTestBase.Resp apply = upload(base(kbId), ownerId, filename, file);
            assertEquals(200, apply.status(), apply.raw());
            UUID importId = UUID.fromString(apply.body().get("id").asText());
            imports.run(importId);
            var row = imports.get(kbId, importId);
            assertEquals("done", row.status(), row.error());
            assertEquals(format, row.format());
            assertEquals(3, count("SELECT count(*) FROM entities WHERE kb_id = ?", kbId));
            assertEquals("company", jdbc.queryForMap("SELECT t.key FROM entities e JOIN entity_types t "
                    + "ON t.id = e.type_id WHERE e.kb_id = ? AND e.iri = ?", kbId, DATA + "valve").get("key"),
                    "阀门只在命名图里写了类型：照样带上");
            assertEquals(3, count("SELECT count(*) FROM facts f JOIN relation_types r ON r.id = f.predicate_id "
                    + "WHERE r.kb_id = ? AND r.key IN ('supplies', 'ceo') AND f.invalidated_at IS NULL "
                    + "AND f.subject_id IN (SELECT id FROM entities WHERE kb_id = ?)", kbId, kbId),
                    "三条事实各一条，没有重复");

            // 导出的 TriG 导进一座新库：默认图与命名图里的同一批三元组合并去重，两边一样多
            UUID other = freshKb();
            var pending = mockMvc.perform(MockMvcRequestBuilders
                    .get("/api/v1/kbs/" + kbId + "/export?format=trig").with(ruoyi(ownerId))).andReturn();
            pending.getAsyncResult(30_000);
            var done = mockMvc.perform(MockMvcRequestBuilders.asyncDispatch(pending)).andReturn();
            assertEquals(200, done.getResponse().getStatus(),
                    done.getResponse().getContentAsString(StandardCharsets.UTF_8));
            String trig = done.getResponse().getContentAsString(StandardCharsets.UTF_8);
            UUID back = imports.importNow(other, ownerId, "export.trig", bytes(trig));
            var summary = imports.get(other, back).summary();
            assertEquals("done", imports.get(other, back).status(), summary.toPrettyString());
            assertEquals(0, summary.get("entities").get("merged_pairs").asLong(), summary.toPrettyString());
            assertEquals("trig", imports.get(other, back).format());
            for (String table : List.of("entities", "facts", "entity_types", "relation_types")) {
                assertEquals(count("SELECT count(*) FROM " + table + " WHERE kb_id = ?", kbId),
                        count("SELECT count(*) FROM " + table + " WHERE kb_id = ?", other), table);
            }
        }
    }
}
