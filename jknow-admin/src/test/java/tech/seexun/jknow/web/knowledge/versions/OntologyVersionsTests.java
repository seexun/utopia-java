package tech.seexun.jknow.web.knowledge.versions;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.NodeIterator;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFParser;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.NamesService;
import tech.seexun.jknow.store.OntologyService;
import tech.seexun.jknow.web.knowledge.api.ApiTestBase;
import tech.seexun.jknow.web.knowledge.import_.RdfImportService;
import tech.seexun.jknow.web.knowledge.ingest.BlobStore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 本体版本（原系统没有）：发布存快照、两版对比、恢复走导入。真库 + MockMvc 走完整的面。
 * 每例一座自拆的库。顺带钉住导入为此补的三样：导出写回的时间语义 / 单位 / 数据类型导得回去，
 * 重导入刷新已认下的关系的公理位与属性，同名的本地关系认得本系统铸的 IRI。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OntologyVersionsTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    private static final String OWNER_EMAIL = "t-onto-ver-" + RUN + "@test.local";
    private static final String VIEWER_EMAIL = "t-onto-ver-v-" + RUN + "@test.local";
    private static final String EX = "http://example.org/ver#";
    private static final String UTOPIA = "urn:utopia:ns:";

    /** 三个类、两条关系（ceo 函数性、ships 状态型）、两个属性（founded 日期、weight 没写类型）。 */
    private static final String V1 = """
            @prefix owl: <http://www.w3.org/2002/07/owl#> .
            @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
            @prefix ex: <%s> .

            ex:Company a owl:Class ; rdfs:label "Company" ; rdfs:comment "A company." .
            ex:Person a owl:Class ; rdfs:label "Person" .
            ex:Product a owl:Class ; rdfs:label "Product" .

            ex:ceo a owl:ObjectProperty, owl:FunctionalProperty ; rdfs:label "CEO" ;
                rdfs:domain ex:Person ; rdfs:range ex:Company .
            ex:ships a owl:ObjectProperty ; rdfs:label "Ships" ;
                rdfs:domain ex:Company ; rdfs:range ex:Product .

            ex:founded a owl:DatatypeProperty ; rdfs:label "Founded" ; rdfs:domain ex:Company ;
                rdfs:range xsd:gYear .
            ex:weight a owl:DatatypeProperty ; rdfs:label "Weight" ; rdfs:domain ex:Product .
            """.formatted(EX);

    private static final OntologyService.RelationAxioms NO_AXIOMS = new OntologyService.RelationAxioms(
            false, false, false, false, false, false, null, null);

    @Autowired
    RdfImportService imports;
    @Autowired
    OntologyService ontology;
    @Autowired
    NamesService names;
    @Autowired
    BlobStore blob;

    private UUID orgId;
    private UUID ownerId;
    private UUID viewerId;
    private UUID wsId;
    private final List<UUID> kbs = new ArrayList<>();

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-t-onto-ver-" + RUN + "')", orgId);
        ownerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Versions Owner')", ownerId, orgId, OWNER_EMAIL);
        viewerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Versions Viewer')", viewerId, orgId, VIEWER_EMAIL);
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, ?)", wsId, orgId,
                "ws-t-onto-ver-" + RUN);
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
        jdbc.update("CALL jknow_test_user_cleanup(?)", OWNER_EMAIL);
        jdbc.update("CALL jknow_test_user_cleanup(?)", VIEWER_EMAIL);
    }

    private UUID freshKb() {
        UUID kb = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, ?)",
                kb, wsId, "kb-t-onto-ver-" + RUN);
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')", kb, ownerId);
        kbs.add(kb);
        return kb;
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private String base(UUID kb) {
        return "/api/v1/kbs/" + kb + "/ontology/versions";
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private String one(String sql, Object... args) {
        return jdbc.queryForObject(sql, String.class, args);
    }

    private String nullable(String sql, Object... args) {
        List<String> out = jdbc.queryForList(sql, String.class, args);
        return out.isEmpty() ? null : out.get(0);
    }

    private static Model parse(byte[] ttl) {
        Model model = ModelFactory.createDefaultModel();
        RDFParser.create().fromString(new String(ttl, StandardCharsets.UTF_8)).lang(Lang.TURTLE)
                .parse(model.getGraph());
        return model;
    }

    /** 一个主语某个谓词上的字面值（词法形式）。 */
    private static List<String> literals(Model m, String subject, String predicate) {
        List<String> out = new ArrayList<>();
        Property p = m.createProperty(predicate);
        NodeIterator it = m.listObjectsOfProperty(m.createResource(subject), p);
        try {
            while (it.hasNext()) {
                RDFNode n = it.nextNode();
                if (n.isLiteral()) {
                    out.add(n.asLiteral().getLexicalForm());
                }
            }
        } finally {
            it.close();
        }
        return out;
    }

    private static List<String> field(JsonNode array, String field) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.path(field).asText()));
        return out;
    }

    /** 导入预览里某一节某个 key 的去向。 */
    private static String disposition(JsonNode plan, String section, String key) {
        for (JsonNode n : plan.path("ontology").path(section)) {
            if (key.equals(n.path("key").asText())) {
                return n.path("disposition").asText();
            }
        }
        return "missing: " + key;
    }

    /** 恢复预览里某一节某个 key 的去向：词表计划在顶层，不套在 ontology 下。 */
    private static String previewDisposition(JsonNode preview, String section, String key) {
        for (JsonNode n : preview.path(section)) {
            if (key.equals(n.path("key").asText())) {
                return n.path("disposition").asText();
            }
        }
        return "missing: " + key;
    }

    private static List<String> changes(JsonNode diff, String key) {
        for (JsonNode c : diff.path("changed")) {
            if (key.equals(c.path("key").asText())) {
                List<String> out = new ArrayList<>();
                for (JsonNode d : c.path("changes")) {
                    out.add(d.path("field").asText() + "=" + d.path("from").asText()
                            + "→" + d.path("to").asText());
                }
                return out;
            }
        }
        return List.of("missing: " + key);
    }

    /** 导入 v1（下称「原样」）。 */
    private void importV1(UUID kb) {
        assertEquals("done", imports.get(kb, imports.importNow(kb, ownerId, "v1.ttl", bytes(V1))).status());
    }

    /**
     * 照界面上会做的改动改一遍（下称「改过」）：改名、取消函数性、改时间语义、加单位、改属性的数据类型、
     * 新建一条关系与一个属性（没有 IRI）。
     */
    private void editOntology(UUID kb) {
        jdbc.update("UPDATE entity_types SET label = 'Product (renamed)' WHERE kb_id = ? AND key = 'product'",
                kb);
        jdbc.update("UPDATE relation_types SET functional = false WHERE kb_id = ? AND key = 'ceo'", kb);
        jdbc.update("UPDATE relation_types SET temporal = 'event' WHERE kb_id = ? AND key = 'ships'", kb);
        jdbc.update("UPDATE relation_types SET unit = 'kg' WHERE kb_id = ? AND key = 'weight'", kb);
        jdbc.update("UPDATE relation_types SET label = 'foundedYear', datatype = 'text' "
                + "WHERE kb_id = ? AND key = 'founded'", kb);
        UUID company = jdbc.queryForObject("SELECT id FROM entity_types WHERE kb_id = ? AND key = 'company'",
                UUID.class, kb);
        UUID person = jdbc.queryForObject("SELECT id FROM entity_types WHERE kb_id = ? AND key = 'person'",
                UUID.class, kb);
        ontology.createRelationType(kb, "made_by", "Made by", "state", NO_AXIOMS, "", "relation",
                List.of(company), List.of(person), null, null);
        ontology.createRelationType(kb, "code", "Code", "state", NO_AXIOMS, "", "attribute",
                List.of(company), List.of(), "text", null);
    }

    private JsonNode publish(UUID kb, String note) throws Exception {
        ApiTestBase.Resp r = post(base(kb), ownerId, note == null ? null : "{\"note\":\"" + note + "\"}");
        assertEquals(200, r.status(), r.raw());
        return r.body();
    }

    private byte[] download(UUID kb, UUID version, String format) throws Exception {
        var result = mockMvc.perform(MockMvcRequestBuilders
                        .get(base(kb) + "/" + version + (format == null ? "" : "?format=" + format))
                        .with(ruoyi(ownerId))).andReturn();
        assertEquals(200, result.getResponse().getStatus(),
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return result.getResponse().getContentAsByteArray();
    }

    @Test
    void publishingCapturesTheOntologyAndComparingListsWhatChanged() throws Exception {
        UUID kb = freshKb();
        importV1(kb);
        JsonNode first = publish(kb, "原样");
        editOntology(kb);
        JsonNode second = publish(kb, "改过");

        // 元数据：序号、说明、规模；那一版的 Turtle 在文件库里
        JsonNode list = get(base(kb), ownerId).body();
        assertEquals(List.of("v2", "v1"), field(list, "ref"), "列表新的在前");
        assertEquals("原样", list.get(1).path("note").asText());
        assertEquals(3, first.path("counts").path("classes").asInt());
        assertEquals(2, first.path("counts").path("relations").asInt());
        assertEquals(2, first.path("counts").path("attributes").asInt());
        assertEquals(3, second.path("counts").path("relations").asInt(), "界面上新建的 made_by 也在");
        assertEquals(3, second.path("counts").path("attributes").asInt());
        assertTrue(blob.exists(first.path("sha256").asText()), "快照在内容寻址的文件库里");
        assertEquals("Versions Owner", first.path("created_by_name").asText());

        // 快照的内容：与导出同一个写法，另把状态型的时间语义也写出来；属性带数据类型
        Model m1 = parse(download(kb, UUID.fromString(first.path("id").asText()), null));
        Resource ceo = m1.createResource(EX + "ceo");
        assertTrue(m1.contains(ceo, m1.createProperty("http://www.w3.org/1999/02/22-rdf-syntax-ns#type"),
                m1.createResource("http://www.w3.org/2002/07/owl#FunctionalProperty")));
        assertEquals(List.of("state"), literals(m1, EX + "ships", UTOPIA + "temporal"),
                "状态型也写：恢复靠「写了才改」");
        assertEquals(List.of(), literals(m1, EX + "weight", UTOPIA + "unit"));
        assertEquals(List.of("date"), literals(m1, EX + "founded", UTOPIA + "datatype"));
        assertFalse(m1.containsResource(m1.createResource("urn:utopia:kb:" + kb + ":relation:made_by")),
                "原样那一版里没有后来建的关系");
        // 要别的格式现转
        String nt = new String(download(kb, UUID.fromString(second.path("id").asText()), "nt"),
                StandardCharsets.UTF_8);
        assertTrue(nt.contains("<" + UTOPIA + "temporal> \"event\""), nt);
        assertTrue(nt.contains("<" + UTOPIA + "unit> \"kg\""), nt);
        assertTrue(nt.contains("<urn:utopia:kb:" + kb + ":relation:made_by>"),
                "界面上建的关系按本系统铸的 IRI 写: " + nt);
        assertEquals(422, get(base(kb) + "/" + second.path("id").asText() + "?format=pdf", ownerId).status());

        // 对比 原样 → 改过：动过的五项各列出改了什么；界面上新建的两项是新增；没有删除
        String a = first.path("id").asText();
        String b = second.path("id").asText();
        JsonNode diff = get(base(kb) + "/compare?a=" + a + "&b=" + b, ownerId).body();
        assertEquals(2, diff.path("counts").path("added").asInt(), diff.toString());
        assertEquals(0, diff.path("counts").path("removed").asInt(), diff.toString());
        assertEquals(5, diff.path("counts").path("changed").asInt(), diff.toString());
        assertEquals(List.of("code", "made_by"), field(diff.path("added"), "key"));
        assertEquals(List.of("product", "ceo", "founded", "ships", "weight"),
                field(diff.path("changed"), "key"));
        assertEquals(List.of("functional=true→false"), changes(diff, "ceo"));
        assertEquals(List.of("temporal=state→event"), changes(diff, "ships"));
        assertEquals(List.of("unit=→kg"), changes(diff, "weight"));
        // 关系与属性的名字落库前统一成小驼峰（既有的规则），所以是 founded 不是 Founded
        assertEquals(List.of("datatype=date→text", "label=founded→foundedYear"), changes(diff, "founded"));
        assertEquals(List.of("label=Product→Product (renamed)"), changes(diff, "product"));
        // 反过来比：改过的相对原样是「删了两项、改了五项」
        JsonNode reverse = get(base(kb) + "/compare?a=" + b + "&b=" + a, ownerId).body();
        assertEquals(2, reverse.path("counts").path("removed").asInt(), reverse.toString());
        assertEquals(0, reverse.path("counts").path("added").asInt(), reverse.toString());
        // 与当前比：改过就是当前，什么都不差；原样与当前差得跟原样与改过一样
        JsonNode now = get(base(kb) + "/compare?a=" + b + "&b=current", ownerId).body();
        assertEquals(0, now.path("counts").path("changed").asInt(), now.toString());
        assertEquals(0, now.path("counts").path("added").asInt(), now.toString());
        JsonNode back = get(base(kb) + "/compare?a=current&b=" + a, ownerId).body();
        assertEquals(5, back.path("counts").path("changed").asInt());
        assertEquals(2, back.path("counts").path("removed").asInt());
        assertEquals(422, get(base(kb) + "/compare?a=nope&b=current", ownerId).status());
        assertEquals(404, get(base(kb) + "/compare?a=" + UUID.randomUUID() + "&b=current", ownerId).status());
    }

    @Test
    void restoringRunsTheVersionThroughTheImportAndBringsBackWhatItSays() throws Exception {
        UUID kb = freshKb();
        importV1(kb);
        JsonNode first = publish(kb, "原样");
        editOntology(kb);
        String v1 = first.path("id").asText();

        // 预览：不落库；形状就是词表计划（类 / 关系 / 属性在顶层）另带这一版，对话框照这个读。
        // 那一版里的项全是「更新」，后来新建的不在那一版里
        JsonNode preview = get(base(kb) + "/" + v1 + "/restore", ownerId).body();
        assertFalse(preview.has("ontology"), "不是整份 RDF 导入计划: " + preview);
        assertEquals(List.of("company", "person", "product"), field(preview.path("classes"), "key"),
                preview.toString());
        assertEquals(List.of("ceo", "ships"), field(preview.path("relations"), "key"), preview.toString());
        assertEquals(List.of("founded", "weight"), field(preview.path("attributes"), "key"),
                preview.toString());
        assertEquals("update", preview.path("attributes").get(0).path("disposition").asText());
        assertEquals("update", previewDisposition(preview, "classes", "product"));
        assertEquals(1, preview.path("version").path("seq").asInt());
        assertEquals(0, count("SELECT count(*) FROM data_imports WHERE kb_id = ? AND filename = 'ontology-v1.ttl'",
                kb), "预览不写导入记录");

        ApiTestBase.Resp restored = post(base(kb) + "/" + v1 + "/restore", ownerId, null);
        assertEquals(200, restored.status(), restored.raw());
        assertEquals("done", restored.body().path("status").asText(), restored.raw());
        assertEquals(2, restored.body().path("summary").path("relations_updated").asInt(), restored.raw());
        assertEquals(2, restored.body().path("summary").path("attributes_updated").asInt(), restored.raw());
        assertEquals(1, count("SELECT count(*) FROM data_imports WHERE kb_id = ? AND filename = 'ontology-v1.ttl'",
                kb), "恢复记成一条导入记录");
        assertEquals(1, count("SELECT count(*) FROM audit_events WHERE kb_id = ? AND action = "
                + "'ontology.version_restored'", kb));

        // 那一版里写的都回去了：名字、公理位、时间语义、数据类型
        assertEquals("Product", one("SELECT label FROM entity_types WHERE kb_id = ? AND key = 'product'", kb));
        assertTrue(jdbc.queryForObject("SELECT functional FROM relation_types WHERE kb_id = ? AND key = 'ceo'",
                Boolean.class, kb), "重导入刷新已认下的关系的公理位");
        assertEquals("state", one("SELECT temporal FROM relation_types WHERE kb_id = ? AND key = 'ships'", kb),
                "快照里写了 state，恢复得回去");
        assertEquals("founded", one("SELECT label FROM relation_types WHERE kb_id = ? AND key = 'founded'", kb),
                "已认下的属性重导入也更新：名字（落库前统一成小驼峰）");
        assertEquals("date", one("SELECT datatype FROM relation_types WHERE kb_id = ? AND key = 'founded'", kb),
                "已认下的属性重导入也更新：数据类型");
        // 导入只增不减：版本之后新建的留着（也不去动它）；版本里没写的（原样没有单位）不改
        assertEquals(3, count("SELECT count(*) FROM relation_types WHERE kb_id = ? AND kind = 'relation'"
                + " AND NOT builtin", kb));
        assertEquals(3, count("SELECT count(*) FROM relation_types WHERE kb_id = ? AND kind = 'attribute'", kb));
        assertNull(nullable("SELECT iri FROM relation_types WHERE kb_id = ? AND key = 'made_by'", kb),
                "不在那一版里的关系不动");
        assertEquals("kg", one("SELECT unit FROM relation_types WHERE kb_id = ? AND key = 'weight'", kb),
                "版本没写单位：导入的规矩是没写的不改");

        // 再发布一版（此刻是「原样 + 后来新建的两项」）：后来新建的关系也在那一版里，
        // 按本系统铸的 IRI 认领。内建属性 known_as 实体落过名字才建，这里照那个时机建出来
        names.ensureKnownAs(kb);
        publish(kb, null);
        JsonNode second = get(base(kb), ownerId).body().get(0);
        assertEquals("", second.path("note").asText(), "说明可省");
        jdbc.update("UPDATE relation_types SET label = 'Touched' WHERE kb_id = ? AND key = 'made_by'", kb);
        JsonNode preview2 = get(base(kb) + "/" + second.path("id").asText() + "/restore", ownerId).body();
        assertEquals("update", previewDisposition(preview2, "relations", "made_by"),
                "界面上建的关系按本系统铸的 IRI 认领，不是「key 被占」: " + preview2);
        // 快照里带着内建属性 known_as（实体落过名字就建出来了）：说的是库里那一条，不认领不报冲突
        assertEquals("aligned", previewDisposition(preview2, "attributes", "known_as"), preview2.toString());
        post(base(kb) + "/" + second.path("id").asText() + "/restore", ownerId, null);
        assertNull(nullable("SELECT iri FROM relation_types WHERE kb_id = ? AND key = 'known_as'", kb),
                "内建属性不认领 IRI");
        assertEquals("madeBy", one("SELECT label FROM relation_types WHERE kb_id = ? AND key = 'made_by'", kb));
        assertEquals("urn:utopia:kb:" + kb + ":relation:made_by",
                one("SELECT iri FROM relation_types WHERE kb_id = ? AND key = 'made_by'", kb),
                "认领时把文件里的 IRI 记上");
        assertEquals(3, count("SELECT count(*) FROM relation_types WHERE kb_id = ? AND kind = 'relation'"
                + " AND NOT builtin", kb), "重导不重复建");
    }

    @Test
    void aVersionDownloadsIntoAnotherKbAndReimportRefreshesExistingTerms() throws Exception {
        UUID kb = freshKb();
        importV1(kb);
        editOntology(kb);
        byte[] ttl = download(kb, UUID.fromString(publish(kb, "改过").path("id").asText()), null);

        // 另一座库：原样导过 v1（有 IRI），再照界面的做法建一条同名的关系（没有 IRI），
        // 然后导那一版——认得出「这就是它」，不是「key 被占」
        UUID other = freshKb();
        importV1(other);
        UUID madeBy = ontology.createRelationType(other, "made_by", "Made locally", "state", NO_AXIOMS, "",
                "relation", List.of(), List.of(), null, null);
        assertEquals("update", disposition(imports.plan(other, "v2.ttl", ttl).toJson(), "relations", "made_by"),
                "同名的本地关系按本系统铸的 IRI 认领");
        var row = imports.get(other, imports.importNow(other, ownerId, "v2.ttl", ttl));
        assertEquals("done", row.status(), row.error());
        assertEquals(3, row.summary().path("relations_updated").asInt(), row.summary().toString());
        assertEquals(2, row.summary().path("attributes_updated").asInt(), row.summary().toString());
        assertEquals("madeBy", one("SELECT label FROM relation_types WHERE id = ?", madeBy),
                "认领到了就按文件更新");
        assertEquals("urn:utopia:kb:" + kb + ":relation:made_by",
                one("SELECT iri FROM relation_types WHERE id = ?", madeBy));
        UUID company = jdbc.queryForObject("SELECT id FROM entity_types WHERE kb_id = ? AND key = 'company'",
                UUID.class, other);
        assertEquals(List.of(company), jdbc.queryForList(
                "SELECT entity_type_id FROM relation_type_domains WHERE relation_type_id = ?", UUID.class, madeBy),
                "定义域照文件整体重写");

        // 快照里的时间语义、单位、数据类型、公理位导得进去
        assertEquals("event", one("SELECT temporal FROM relation_types WHERE kb_id = ? AND key = 'ships'", other));
        assertEquals("kg", one("SELECT unit FROM relation_types WHERE kb_id = ? AND key = 'weight'", other));
        assertEquals("text", one("SELECT datatype FROM relation_types WHERE kb_id = ? AND key = 'founded'", other),
                "快照写着 text，不看 range（gYear）");
        assertEquals("foundedYear", one("SELECT label FROM relation_types WHERE kb_id = ? AND key = 'founded'",
                other));
        assertFalse(jdbc.queryForObject("SELECT functional FROM relation_types WHERE kb_id = ? AND key = 'ceo'",
                Boolean.class, other), "那一版时已经取消了函数性，重导照文件刷新");
        assertEquals("Product (renamed)",
                one("SELECT label FROM entity_types WHERE kb_id = ? AND key = 'product'", other));
        assertEquals(3, count("SELECT count(*) FROM entity_types WHERE kb_id = ?", other));
        assertEquals(3, count("SELECT count(*) FROM relation_types WHERE kb_id = ? AND kind = 'attribute'",
                other), "founded、weight、code（快照里新建的）");

        // 再导一次同一份：已认下的关系与属性按文件刷新，不重复建
        jdbc.update("UPDATE relation_types SET temporal = 'state', label = 'Changed' "
                + "WHERE kb_id = ? AND key = 'ships'", other);
        jdbc.update("UPDATE relation_types SET label = 'Changed too' WHERE kb_id = ? AND key = 'founded'",
                other);
        var again = imports.get(other, imports.importNow(other, ownerId, "v2.ttl", ttl));
        assertEquals("done", again.status(), again.error());
        assertEquals(3, again.summary().path("relations_updated").asInt(), again.summary().toString());
        assertEquals("event", one("SELECT temporal FROM relation_types WHERE kb_id = ? AND key = 'ships'", other));
        assertEquals("ships", one("SELECT label FROM relation_types WHERE kb_id = ? AND key = 'ships'", other));
        assertEquals("foundedYear",
                one("SELECT label FROM relation_types WHERE kb_id = ? AND key = 'founded'", other));
        assertEquals(1, count("SELECT count(*) FROM relation_types WHERE kb_id = ? AND key = 'made_by'", other));
    }

    @Test
    void aViewerCanReadVersionsButNotPublishOrRestore() throws Exception {
        UUID kb = freshKb();
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'viewer')", kb, viewerId);
        ApiTestBase.Resp published = post(base(kb), ownerId, "{}");
        assertEquals(200, published.status(), published.raw());
        String id = published.body().path("id").asText();
        assertEquals(200, get(base(kb), viewerId).status());
        assertEquals(200, get(base(kb) + "/compare?a=" + id + "&b=current", viewerId).status());
        assertEquals(200, get(base(kb) + "/" + id + "/restore", viewerId).status(), "预览只要能看");
        assertEquals(403, post(base(kb), viewerId, "{}").status(), "只读成员不能发布");
        assertEquals(403, post(base(kb) + "/" + id + "/restore", viewerId, null).status(), "只读成员不能恢复");
        assertEquals(404, get(base(kb) + "/" + UUID.randomUUID(), ownerId).status(), "库外的版本 id 查不到");
        assertEquals(422, post(base(kb), ownerId, "{\"note\":\"" + "n".repeat(501) + "\"}").status(),
                "说明最长 500");
        assertNull(nullable("SELECT note FROM ontology_versions WHERE kb_id = ? AND seq = 2", kb),
                "说明超长的那次没有落库");
    }
}
