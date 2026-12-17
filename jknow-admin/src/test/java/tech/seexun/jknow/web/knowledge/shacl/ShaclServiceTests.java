package tech.seexun.jknow.web.knowledge.shacl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.ResIterator;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.XSD;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.mapper.DataImportsMapper;
import tech.seexun.jknow.web.knowledge.api.ApiTestBase;
import tech.seexun.jknow.web.knowledge.import_.RdfImportService;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/**
 * SHACL 约束校验走完整的面（真库 + MockMvc）：RDF 导入的文件里带形状 → 这次导入就是库的形状文档 →
 * 导入收尾校验 → 违规落库、对账（修了结案、人接受的不翻出来）→ 形状文档与标准报告导出。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ShaclServiceTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    private static final String OWNER_EMAIL = "t-shacl-" + RUN + "@test.local";
    private static final String VIEWER_EMAIL = "t-shacl-v-" + RUN + "@test.local";
    private static final String OUTSIDER_EMAIL = "t-shacl-o-" + RUN + "@test.local";
    private static final String VOCAB = "http://example.org/vocab#";
    private static final String DATA = "http://example.org/data#";

    private static final String PREFIXES = "@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
            + "@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n"
            + "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n"
            + "@prefix ex: <" + VOCAB + "> .\n@prefix d: <" + DATA + "> .\n";

    /** 本体 + 实例：星辰智造没写成立年份、代码不合式；它的首席执行官写成了另一家公司（签名违规）。 */
    private static final String ONTOLOGY_AND_DATA = PREFIXES + """
            ex:Company a owl:Class ; rdfs:label "公司" .
            ex:Person a owl:Class ; rdfs:label "人物" .
            ex:founded a owl:DatatypeProperty ; rdfs:domain ex:Company ; rdfs:range xsd:gYear .
            ex:code a owl:DatatypeProperty ; rdfs:domain ex:Company ; rdfs:range xsd:string .
            ex:ceo a owl:ObjectProperty ; rdfs:domain ex:Company ; rdfs:range ex:Person .

            d:acme a ex:Company ; rdfs:label "星辰智造" ; ex:code "abc" ; ex:ceo d:bluesea .
            d:bluesea a ex:Company ; rdfs:label "蓝海能源" ; ex:founded "2020"^^xsd:gYear ; ex:code "BLU" .
            d:zhang a ex:Person ; rdfs:label "张三" .
            """;

    /** 形状文档：五个形状（两张节点形状、三个属性形状）；代码那条的严重度是 Warning。 */
    private static final String SHAPES = "@prefix sh: <http://www.w3.org/ns/shacl#> .\n"
            + "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n"
            + "@prefix ex: <" + VOCAB + "> .\n"
            + """
            ex:CompanyShape sh:targetClass ex:Company ;
                sh:property [
                    sh:path ex:founded ; sh:minCount 1 ; sh:message "公司必须有成立年份" ;
                ] ,
                [ sh:path ex:code ; sh:pattern "^[A-Z]{3}$" ; sh:severity sh:Warning ] .

            ex:PersonShape a sh:NodeShape ; sh:targetClass ex:Person ;
                sh:property [ sh:path ex:age ; sh:datatype xsd:integer ] .
            """;

    @Autowired
    RdfImportService rdf;

    @Autowired
    ShaclService shacl;

    @Autowired
    DataImportsMapper importRows;

    private UUID orgId;
    private UUID ownerId;
    private UUID viewerId;
    private UUID outsiderId;
    private UUID wsId;
    private final List<UUID> kbs = new ArrayList<>();

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-t-shacl-" + RUN + "')", orgId);
        ownerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Shacl Owner')", ownerId, orgId, OWNER_EMAIL);
        viewerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Shacl Viewer')", viewerId, orgId, VIEWER_EMAIL);
        outsiderId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Shacl Outsider')", outsiderId, orgId, OUTSIDER_EMAIL);
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, ?)", wsId, orgId,
                "ws-t-shacl-" + RUN);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'owner')",
                ownerId, wsId);
    }

    @AfterAll
    void cleanup() {
        for (UUID kb : kbs) {
            jdbc.update("DELETE FROM jobs WHERE payload->>'kb_id' = ?", kb.toString());
            jdbc.update("DELETE FROM knowledge_bases WHERE id = ?", kb);
        }
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?, ?, ?)", OWNER_EMAIL, VIEWER_EMAIL, OUTSIDER_EMAIL);
    }

    private UUID freshKb() {
        UUID kb = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, ?)",
                kb, wsId, "kb-t-shacl-" + RUN);
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')", kb, ownerId);
        kbs.add(kb);
        return kb;
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private ApiTestBase.Resp upload(String path, UUID as, String filename, byte[] content)
            throws Exception {
        var result = mockMvc.perform(multipart(path)
                        .file(new MockMultipartFile("file", filename, "text/turtle", content))
                        .accept(MediaType.APPLICATION_JSON).with(ruoyi(as))).andReturn();
        String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return new ApiTestBase.Resp(result.getResponse().getStatus(), mapper.readTree(raw), raw);
    }

    /** 经产品入口导一个文件：预览 → 排任务 → 任务体直接跑完（测试里 worker 是关的）。 */
    private JsonNode importFile(UUID kb, String filename, String text) throws Exception {
        ApiTestBase.Resp apply = upload("/api/v1/kbs/" + kb + "/imports", ownerId, filename, bytes(text));
        assertEquals(200, apply.status(), apply.raw());
        rdf.run(UUID.fromString(apply.body().get("id").asText()));
        return uploadJson(kb, UUID.fromString(apply.body().get("id").asText()));
    }

    private JsonNode uploadJson(UUID kb, UUID importId) throws Exception {
        ApiTestBase.Resp row = get("/api/v1/kbs/" + kb + "/imports/" + importId, ownerId);
        assertEquals(200, row.status(), row.raw());
        return row.body();
    }

    private String base(UUID kb) {
        return "/api/v1/kbs/" + kb + "/shacl";
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    @Test
    void importedShapesAreValidatedOnImportAndKeptAcrossRuns() throws Exception {
        UUID kb = freshKb();
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'viewer')", kb, viewerId);

        // 预览：认出五个形状；没有本体也没有实例数据，但不是「没有可导入的内容」
        ApiTestBase.Resp preview = upload(base(kb).replace("/shacl", "/imports/preview"), ownerId,
                "shapes.ttl", bytes(SHAPES));
        assertEquals(200, preview.status(), preview.raw());
        assertEquals(5, preview.body().path("shapes").asLong(), preview.raw());
        assertFalse(preview.body().has("ontology") || preview.body().has("entities"), preview.raw());

        // 数据先导进来：这时库里没有形状，收尾不跑校验
        JsonNode data = importFile(kb, "data.ttl", ONTOLOGY_AND_DATA);
        assertEquals("done", data.path("status").asText(), data.toString());
        assertFalse(data.path("summary").has("shacl"), "没有形状的库校验不跑，摘要里不放这一份: " + data);
        ApiTestBase.Resp none = post(base(kb) + "/validate", ownerId, null);
        assertEquals(200, none.status(), none.raw());
        assertFalse(none.body().path("ran").asBoolean(), none.raw());

        // 再导形状文档：记录上记着形状数，收尾校验对着已有的数据跑
        JsonNode shapes = importFile(kb, "shapes.ttl", SHAPES);
        assertEquals("done", shapes.path("status").asText(), shapes.toString());
        assertEquals(5, shapes.path("shapes").asLong(), shapes.toString());
        assertEquals(5, count("SELECT shape_count FROM data_imports WHERE id = ?", UUID.fromString(shapes.path("id").asText())));
        JsonNode outcome = shapes.path("summary").path("shacl");
        assertEquals(true, outcome.path("ran").asBoolean(), outcome.toString());
        assertEquals(2, outcome.path("new").asLong(), outcome.toString());
        assertEquals(1, outcome.path("open").path("violation").asLong(), outcome.toString());
        assertEquals(1, outcome.path("open").path("warning").asLong(), outcome.toString());

        // 面板：最近一次校验、形状文档、开着的各几条
        ApiTestBase.Resp summary = get(base(kb), viewerId);
        assertEquals(200, summary.status(), summary.raw());
        JsonNode s = summary.body();
        assertEquals(false, s.path("state").path("conforms").asBoolean(), s.toString());
        assertEquals("shapes.ttl", s.path("shapes").get(0).path("filename").asText(), s.toString());
        assertEquals(5, s.path("shapes").get(0).path("count").asInt(), s.toString());
        assertEquals(1, s.path("open").path("violation").asLong(), s.toString());
        assertEquals(1, s.path("open").path("warning").asLong(), s.toString());
        assertEquals(0, s.path("open").path("info").asLong(), s.toString());

        // 违规：违规在前；焦点是本库的实体，带着名字；值、路径、消息、约束种类都在
        ApiTestBase.Resp results = get(base(kb) + "/results", viewerId);
        assertEquals(200, results.status(), results.raw());
        JsonNode items = results.body().path("items");
        assertEquals(2, results.body().path("total").asLong(), results.raw());
        JsonNode violation = items.get(0);
        assertEquals("violation", violation.path("severity").asText(), violation.toString());
        assertEquals(DATA + "acme", violation.path("focus").asText(), violation.toString());
        assertEquals("星辰智造", violation.path("entity_name").asText(), violation.toString());
        assertEquals(VOCAB + "founded", violation.path("path").asText(), violation.toString());
        assertEquals("公司必须有成立年份", violation.path("message").asText(), violation.toString());
        assertEquals("http://www.w3.org/ns/shacl#MinCountConstraintComponent",
                violation.path("component").asText(), violation.toString());
        assertEquals(UUID.fromString(shapes.path("id").asText()).toString(),
                violation.path("shape_import_id").asText(), violation.toString());
        assertEquals("warning", items.get(1).path("severity").asText(), items.toString());
        assertEquals("abc", items.get(1).path("value").asText(), items.toString());
        assertEquals("literal", items.get(1).path("value_kind").asText(), items.toString());
        ApiTestBase.Resp warnings = get(base(kb) + "/results?severity=warning", viewerId);
        assertEquals(1, warnings.body().path("total").asLong(), warnings.raw());
        assertEquals(422, get(base(kb) + "/results?status=whatever", viewerId).status());
        assertEquals(422, get(base(kb) + "/results?limit=0", viewerId).status());

        // 报告：SHACL 的两条 + 原生的一条（星辰智造的首席执行官写成了公司：签名违规），说的是 SHACL 的词汇
        Model report = turtle(base(kb) + "/report", ownerId);
        ResIterator reports = report.listResourcesWithProperty(RDF.type,
                report.createResource(Shacl.NS + "ValidationReport"));
        assertTrue(reports.hasNext(), "报告是 sh:ValidationReport");
        reports.next();
        assertFalse(reports.hasNext());
        assertEquals(3, report.listResourcesWithProperty(RDF.type,
                report.createResource(Shacl.NS + "ValidationResult")).toSet().size(), report.toString());
        assertFalse(report.listObjectsOfProperty(null, report.createProperty(Shacl.NS + "conforms"))
                .next().asLiteral().getBoolean(), "开着 Violation 的不合规");
        UUID ceo = jdbc.queryForObject("SELECT id FROM relation_types WHERE kb_id = ? AND key = 'ceo'",
                UUID.class, kb);
        assertTrue(report.contains(null, report.createProperty(Shacl.NS + "sourceShape"),
                report.createResource("urn:utopia:kb:" + kb + ":shape:property:" + ceo)),
                "原生违规的来源形状是那条关系的属性形状: " + report);
        assertTrue(report.contains(null, report.createProperty(Shacl.NS + "sourceConstraintComponent"),
                report.createResource(Shacl.NS + "ClassConstraintComponent")), report.toString());
        // 显式字面量：containsLiteral(…, String) 让 Jena 按值猜类型，别的测试类先注册过类型映射就猜错
        assertTrue(report.contains(null, report.createProperty(Shacl.NS + "resultMessage"),
                report.createLiteral("Statement falls outside the declared domain or range.")),
                "原生违规在报告里说的是一句人话，不是 kind: " + report);

        // 形状文档：导入的形状原样 + 本体的约束写成的 SHACL
        Model shapesDoc = turtle(base(kb) + "/shapes", ownerId);
        assertTrue(shapesDoc.containsResource(shapesDoc.createResource(VOCAB + "CompanyShape")));
        ResIterator classShapes = shapesDoc.listResourcesWithProperty(
                shapesDoc.createProperty(Shacl.NS + "targetClass"), shapesDoc.createResource(VOCAB + "Company"));
        assertTrue(classShapes.hasNext(), "定义域 → sh:targetClass");
        // 值域 → sh:class：属性形状上直接写那个类，不包一层空白节点（真机走查抓到过
        // `sh:class [ sh:class <Person> ]` 的多包——单测只认「图里有没有 sh:class → Person」
        // 那一条三元组，多包的也过）。按属性形状逐条钉
        Property path = shapesDoc.createProperty(Shacl.NS + "path");
        Property cls = shapesDoc.createProperty(Shacl.NS + "class");
        Property or = shapesDoc.createProperty(Shacl.NS + "or");
        Property datatype = shapesDoc.createProperty(Shacl.NS + "datatype");
        Resource ceoShape = shapesDoc.listResourcesWithProperty(path,
                shapesDoc.createResource(VOCAB + "ceo")).next();
        assertTrue(shapesDoc.contains(ceoShape, cls, shapesDoc.createResource(VOCAB + "Person")),
                "值域 → sh:class 直接写那个类: " + ceoShape.listProperties().toSet());
        assertFalse(ceoShape.hasProperty(or), "单值域不用 sh:or: " + ceoShape.listProperties().toSet());
        // 类形状带着它的属性形状（图里有两张对着 Company 的类形状：导入的那张与本体的那张）
        Property propertyTerm = shapesDoc.createProperty(Shacl.NS + "property");
        boolean linked = false;
        while (classShapes.hasNext()) {
            linked |= shapesDoc.contains(classShapes.next(), propertyTerm, ceoShape);
        }
        assertTrue(linked, "类形状带着它的属性形状: " + shapesDoc.listResourcesWithProperty(propertyTerm, ceoShape).toSet());
        // 属性的数据类型 → sh:datatype：字符串直接写；日期值的四种写法用 sh:or 的四个成员。
        // 同一路径在图里有两条属性形状（导入的那条是空白节点、本体的那条按 IRI 铸），按 IRI 认本体的
        Resource codeShape = derivedPropertyShape(shapesDoc, path, VOCAB + "code");
        assertTrue(shapesDoc.contains(codeShape, datatype, XSD.xstring),
                "字符串 → sh:datatype xsd:string: " + codeShape.listProperties().toSet());
        Resource foundedShape = derivedPropertyShape(shapesDoc, path, VOCAB + "founded");
        assertFalse(foundedShape.hasProperty(datatype),
                "几种写法不直接写 sh:datatype: " + foundedShape.listProperties().toSet());
        RDFNode options = foundedShape.getPropertyResourceValue(or);
        List<RDFNode> members = shapesDoc.getList(options.asResource()).asJavaList();
        assertEquals(4, members.size(), members.toString());
        assertEquals(Set.of(XSD.gYear.getURI(), XSD.gYearMonth.getURI(), XSD.date.getURI(),
                XSD.dateTime.getURI()), members.stream().map(n -> n.asResource()
                .getPropertyResourceValue(datatype).getURI()).collect(Collectors.toSet()), members.toString());
        assertFalse(shapesDoc.containsResource(shapesDoc.createResource(DATA + "acme")),
                "实例数据不进形状文档");
        assertTrue(contentType(base(kb) + "/shapes?format=jsonld", ownerId)
                .startsWith("application/ld+json"));
        assertEquals(422, mockMvc.perform(MockMvcRequestBuilders.get(base(kb) + "/shapes?format=docx")
                .with(ruoyi(ownerId))).andReturn().getResponse().getStatus());

        // 补上成立年份：那条违规结案；警告还开着；合规了（合规只看 Violation 那一档）。
        // 校验的账记在带实例数据的这次导入的摘要顶层（真机走查抓到过记到 entities 下面的）
        JsonNode fixed = importFile(kb, "founded.ttl", PREFIXES + "d:acme ex:founded \"2019\"^^xsd:gYear .\n");
        assertEquals(true, fixed.path("summary").path("shacl").path("ran").asBoolean(), fixed.toString());
        assertEquals(1, fixed.path("summary").path("shacl").path("resolved").asLong(), fixed.toString());
        assertFalse(fixed.path("summary").path("entities").has("shacl"), "不记在实例那一半下面: " + fixed);
        summary = get(base(kb), ownerId);
        assertEquals(true, summary.body().path("state").path("conforms").asBoolean(), summary.raw());
        assertEquals(0, summary.body().path("open").path("violation").asLong(), summary.raw());
        assertEquals(1, summary.body().path("open").path("warning").asLong(), summary.raw());
        ApiTestBase.Resp resolved = get(base(kb) + "/results?status=resolved", ownerId);
        assertEquals(1, resolved.body().path("total").asLong(), resolved.raw());
        assertNotNull(resolved.body().path("items").get(0).path("resolved_at").asText());

        // 人接受那条警告：再校验也不翻出来，但检出的时刻照常刷新
        UUID warningId = UUID.fromString(items.get(1).path("id").asText());
        assertEquals(200, post(base(kb) + "/results/" + warningId + "/accept", ownerId, null).status());
        assertEquals(0, get(base(kb) + "/results", ownerId).body().path("total").asLong());
        assertEquals(404, post(base(kb) + "/results/" + warningId + "/accept", ownerId, null).status(),
                "只能处置开着的");
        ApiTestBase.Resp again = post(base(kb) + "/validate", ownerId, null);
        assertEquals(true, again.body().path("ran").asBoolean(), again.raw());
        assertEquals(true, again.body().path("conforms").asBoolean(), again.raw());
        ApiTestBase.Resp accepted = get(base(kb) + "/results?status=accepted", ownerId);
        assertEquals(1, accepted.body().path("total").asLong(), accepted.raw());
        assertEquals("accepted", accepted.body().path("items").get(0).path("status").asText());
        assertEquals(2, count("SELECT count(*) FROM shacl_violations WHERE kb_id = ?", kb),
                "重跑不重复入库");

        // 结了案的再检出：翻回待处理（只撤星辰智造的成立年份；蓝海能源的是合规的对照）
        jdbc.update("UPDATE facts SET invalidated_at = now() WHERE kb_id = ? AND subject_id = "
                + "(SELECT id FROM entities WHERE kb_id = ? AND iri = ?) AND predicate_id = "
                + "(SELECT id FROM relation_types WHERE kb_id = ? AND key = 'founded')",
                kb, kb, DATA + "acme", kb);
        post(base(kb) + "/validate", ownerId, null);
        assertEquals(1, get(base(kb) + "/results", ownerId).body().path("total").asLong());
        assertEquals(2, count("SELECT count(*) FROM shacl_violations WHERE kb_id = ?", kb),
                "翻回来的是原来那一行，没有多建");

        // 权限：只读成员看得着、跑不了；不是这个库的成员看不见
        assertEquals(403, post(base(kb) + "/validate", viewerId, null).status());
        assertEquals(404, get(base(kb), outsiderId).status());
    }

    @Test
    void clearingTheShapeDocumentEndsItsViolations() throws Exception {
        UUID kb = freshKb();
        importFile(kb, "data.ttl", ONTOLOGY_AND_DATA);
        importFile(kb, "shapes.ttl", SHAPES);
        assertEquals(2, count("SELECT count(*) FROM shacl_violations WHERE kb_id = ? AND status = 'open'", kb));
        assertEquals(1, count("SELECT count(*) FROM kb_shacl_state WHERE kb_id = ?", kb));

        // 图谱重建：导进来的数据清掉，记录标 cleared，文件里的形状随数据一起清
        importRows.markCleared(kb);
        ApiTestBase.Resp outcome = post(base(kb) + "/validate", ownerId, null);
        assertEquals(false, outcome.body().path("ran").asBoolean(), outcome.raw());
        assertEquals(0, count("SELECT count(*) FROM shacl_violations WHERE kb_id = ? AND status <> 'resolved'", kb));
        assertEquals(0, count("SELECT count(*) FROM kb_shacl_state WHERE kb_id = ?", kb));
        JsonNode summary = get(base(kb), ownerId).body();
        assertTrue(summary.path("state").isNull(), summary.toString());
        assertEquals(0, summary.path("shapes").size(), summary.toString());
    }

    @Test
    void aBrokenShapesFileIsRecordedNotFatal() throws Exception {
        UUID kb = freshKb();
        importFile(kb, "data.ttl", ONTOLOGY_AND_DATA);
        // 形状里的 SPARQL 约束用了没声明的前缀：形状文档读得进 RDF，校验一跑才炸——校验自己失败，
        // 记在状态行里，导入本身不受影响
        String broken = "@prefix sh: <http://www.w3.org/ns/shacl#> .\n"
                + "@prefix ex: <" + VOCAB + "> .\nex:Bad sh:targetClass ex:Company ; sh:sparql [ a"
                + " sh:SPARQLConstraint ; sh:select \"SELECT $this ?value WHERE { $this nope:p ?value }\" ] .\n";
        JsonNode row = importFile(kb, "broken.ttl", broken);
        assertEquals("done", row.path("status").asText(), "导入本身不受影响: " + row);
        JsonNode state = get(base(kb), ownerId).body().path("state");
        assertFalse(state.path("error").asText().isBlank(), state.toString());
        assertTrue(state.path("conforms").isNull(), state.toString());
    }

    /** 本体写出来的那条属性形状：按 IRI 认（导入的形状里同一路径的属性形状是空白节点）。 */
    private static Resource derivedPropertyShape(Model m, Property path, String propertyIri) {
        return m.listResourcesWithProperty(path, m.createResource(propertyIri)).toList().stream()
                .filter(Resource::isURIResource).findFirst().orElseThrow();
    }

    private Model turtle(String url, UUID as) throws Exception {
        String body = body(url, as);
        return RDFParser.create().fromString(body).lang(Lang.TURTLE).toModel();
    }

    private String body(String url, UUID as) throws Exception {
        MvcResult r = mockMvc.perform(MockMvcRequestBuilders.get(url).with(ruoyi(as))).andReturn();
        assertEquals(200, r.getResponse().getStatus(), r.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private String contentType(String url, UUID as) throws Exception {
        MvcResult r = mockMvc.perform(MockMvcRequestBuilders.get(url).with(ruoyi(as))).andReturn();
        assertEquals(200, r.getResponse().getStatus());
        return r.getResponse().getContentType();
    }
}
