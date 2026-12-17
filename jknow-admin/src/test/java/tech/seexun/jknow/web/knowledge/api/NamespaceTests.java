package tech.seexun.jknow.web.knowledge.api;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.web.knowledge.import_.RdfImportService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 库的命名空间（knowledge_bases.base_iri / prefixes，原系统没有）：库设置里配、校验、读回；
 * 配了之后导出的 Turtle 头多写前缀、IRI 按它铸，SPARQL 快照按它铸名、查询里没声明的前缀自动补。
 * 真库 + MockMvc 走完整的面。每例一座自拆的库。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NamespaceTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    private static final String OWNER_EMAIL = "t-ns-" + RUN + "@test.local";
    private static final String EX = "http://example.org/x#";

    /** 一个类、一个日期属性、一个带事实的实体。 */
    private static final String FILE = """
            @prefix owl: <http://www.w3.org/2002/07/owl#> .
            @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
            @prefix ex: <%s> .

            ex:Company a owl:Class ; rdfs:label "Company" .
            ex:founded a owl:DatatypeProperty ; rdfs:domain ex:Company ; rdfs:range xsd:gYear .
            ex:acme a ex:Company ; rdfs:label "Acme" ; ex:founded "2001" .
            """.formatted(EX);

    private static final String BASE = "https://kb.example.org/data";

    private static final String RESULTS = "application/sparql-results+json";

    @Autowired
    RdfImportService imports;

    private UUID orgId;
    private UUID ownerId;
    private UUID wsId;
    private final List<UUID> kbs = new ArrayList<>();

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-t-ns-" + RUN + "')", orgId);
        ownerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Namespace Owner')", ownerId, orgId, OWNER_EMAIL);
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, ?)", wsId, orgId,
                "ws-t-ns-" + RUN);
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
    }

    private UUID freshKb() {
        UUID kb = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, ?)",
                kb, wsId, "kb-t-ns-" + RUN);
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')", kb, ownerId);
        kbs.add(kb);
        return kb;
    }

    private Resp patchNamespace(UUID kb, String body) throws Exception {
        return patch("/api/v1/kbs/" + kb, ownerId, body);
    }

    private JsonNode kbRow(UUID kb) throws Exception {
        return get("/api/v1/kbs/" + kb, ownerId).body();
    }

    /** 导出是流式响应：MockMvc 里要等异步分发完才有正文。 */
    private String export(UUID kb, String query) throws Exception {
        var pending = mockMvc.perform(MockMvcRequestBuilders
                        .get("/api/v1/kbs/" + kb + "/export?format=turtle" + query).with(ruoyi(ownerId)))
                .andReturn();
        pending.getAsyncResult(30_000);
        var done = mockMvc.perform(MockMvcRequestBuilders.asyncDispatch(pending)).andReturn();
        assertEquals(200, done.getResponse().getStatus(),
                done.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return done.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private JsonNode sparql(UUID kb, String query) throws Exception {
        var result = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/kbs/" + kb + "/sparql")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("query", query)
                        .header("Accept", RESULTS).with(ruoyi(ownerId))).andReturn();
        String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertEquals(200, result.getResponse().getStatus(), raw);
        return mapper.readTree(raw);
    }

    private static List<String> values(JsonNode results, String var) {
        List<String> out = new ArrayList<>();
        for (JsonNode b : results.path("results").path("bindings")) {
            out.add(b.path(var).path("value").asText());
        }
        return out;
    }

    @Test
    void theNamespaceIsValidatedNormalizedAndReadBack() throws Exception {
        UUID kb = freshKb();
        assertEquals("", kbRow(kb).path("base_iri").asText(), "没配就是空");
        assertEquals(0, kbRow(kb).path("prefixes").size());

        // 校验：base 必须 http(s)、不带查询串与片段、没有 IRI 里不可能出现的字符；前缀不占保留名
        assertEquals("bad_base_iri", patchNamespace(kb, "{\"base_iri\":\"ftp://x/\"}").body().path("code").asText());
        assertEquals("bad_base_iri", patchNamespace(kb, "{\"base_iri\":\"https://x/a?b=1\"}").body().path("code").asText());
        assertEquals("bad_base_iri", patchNamespace(kb, "{\"base_iri\":\"https://x/a#f\"}").body().path("code").asText());
        assertEquals("bad_base_iri", patchNamespace(kb, "{\"base_iri\":\"https://x/a b\"}").body().path("code").asText());
        assertEquals("bad_base_iri", patchNamespace(kb, "{\"base_iri\":\"urn:x:y\"}").body().path("code").asText());
        assertEquals("reserved_prefix", patchNamespace(kb, "{\"prefixes\":{\"rdf\":\"http://x#\"}}")
                .body().path("code").asText());
        assertEquals("reserved_prefix", patchNamespace(kb, "{\"prefixes\":{\"SKOS\":\"http://x#\"}}")
                .body().path("code").asText());
        assertEquals("bad_prefix", patchNamespace(kb, "{\"prefixes\":{\"1bad\":\"http://x#\"}}").body().path("code").asText());
        assertEquals("bad_prefix", patchNamespace(kb, "{\"prefixes\":{\"bad.\":\"http://x#\"}}").body().path("code").asText());
        assertEquals("bad_prefix_iri", patchNamespace(kb, "{\"prefixes\":{\"ex\":\"not an iri\"}}")
                .body().path("code").asText());
        assertEquals("bad_prefix_iri", patchNamespace(kb, "{\"prefixes\":{\"ex\":42}}").body().path("code").asText());
        assertEquals("bad_prefixes", patchNamespace(kb, "{\"prefixes\":[]}").body().path("code").asText());
        assertEquals("", kbRow(kb).path("base_iri").asText(), "越界的都不落库");

        // 归一：去首尾空白与结尾的斜杠；读得回来
        String prefixes = "{\"zeta\":\"urn:z:\",\"ex\":\"" + EX + "\",\"fact\":\"" + BASE + "/kb/" + kb + "/fact/\"}";
        Resp ok = patchNamespace(kb, "{\"base_iri\":\"  " + BASE + "/  \",\"prefixes\":" + prefixes + "}");
        assertEquals(200, ok.status(), ok.raw());
        assertEquals(BASE, kbRow(kb).path("base_iri").asText());
        JsonNode saved = kbRow(kb).path("prefixes");
        assertEquals(3, saved.size(), saved.toString());
        assertEquals(EX, saved.path("ex").asText());
        assertEquals("urn:z:", saved.path("zeta").asText());

        // 不送 = 不改；清空送空串 / 空对象
        patchNamespace(kb, "{\"name\":\"Renamed\"}");
        assertEquals(BASE, kbRow(kb).path("base_iri").asText());
        assertEquals(3, kbRow(kb).path("prefixes").size());
        patchNamespace(kb, "{\"base_iri\":\"\",\"prefixes\":{}}");
        assertEquals("", kbRow(kb).path("base_iri").asText());
        assertEquals(0, kbRow(kb).path("prefixes").size());
    }

    @Test
    void theNamespaceReachesTheExportAndSparql() throws Exception {
        UUID kb = freshKb();
        assertEquals("done", imports.get(kb, imports.importNow(kb, ownerId, "x.ttl",
                FILE.getBytes(StandardCharsets.UTF_8))).status());

        // 没配：IRI 是 URN
        String urnExport = export(kb, "");
        assertTrue(urnExport.contains("<urn:utopia:kb:" + kb + ":fact:"), urnExport.substring(0, 400));
        assertTrue(importGraph(kb).startsWith("urn:utopia:kb:" + kb + ":graph:import:"), importGraph(kb));

        // 配上
        String prefixes = "{\"ex\":\"" + EX + "\",\"fact\":\"" + BASE + "/kb/" + kb + "/fact/\"}";
        assertEquals(200, patchNamespace(kb, "{\"base_iri\":\"" + BASE + "\",\"prefixes\":" + prefixes + "}")
                .status());

        // 导出：Turtle 头多写前缀，IRI 按 base 铸
        String ttl = export(kb, "");
        assertTrue(ttl.contains("PREFIX ex: <" + EX + ">"), ttl.substring(0, 400));
        assertTrue(ttl.contains("PREFIX fact: <" + BASE + "/kb/" + kb + "/fact/>"), ttl.substring(0, 400));
        assertTrue(ttl.matches("(?s).*\\bfact:[0-9a-f-]{36}.*"), "自己铸的事实 IRI 用上了前缀: "
                + ttl.substring(0, 600));
        assertFalse(ttl.contains("urn:utopia:kb:" + kb + ":fact:"), "不再铸 URN");
        assertTrue(ttl.matches("(?s).*\\bex:acme\\b.*"), "导入来的外部 IRI 原样写回（配了前缀就写成前缀形式）: "
                + ttl.substring(0, 600));
        // 请求里的 ?base= 说了算（库里配的前缀照旧声明在头上，正文里的 IRI 按请求的 base 铸）
        String other = export(kb, "&base=https://other.example.org/");
        String body = other.replaceAll("(?m)^PREFIX .*$", "");
        assertTrue(body.contains("<https://other.example.org/kb/" + kb + "/fact/"), body.substring(0, 600));
        assertFalse(body.contains("<" + BASE + "/kb/" + kb + "/fact/"), body.substring(0, 600));

        // SPARQL：快照按 base 铸名；查询里没声明的前缀自动补；查询自己声明的以查询为准
        String query = "SELECT ?c WHERE { ?c a ex:Company }";
        assertEquals(List.of(EX + "acme"), values(sparql(kb, query), "c"));
        assertEquals(List.of(EX + "acme"), values(sparql(kb, "PREFIX ex: <" + EX + "> " + query), "c"),
                "查询声明过的不重复补");
        assertEquals(List.of(), values(sparql(kb, "PREFIX ex: <http://other#> " + query), "c"),
                "查询自己的声明优先");
        assertTrue(importGraph(kb).startsWith(BASE + "/kb/" + kb + "/graph/import:"), importGraph(kb));
        List<String> named = values(sparql(kb, "SELECT DISTINCT ?g WHERE { GRAPH ?g { ?s ?p ?o } }"), "g");
        assertFalse(named.isEmpty(), "至少有那次导入的图");
        for (String g : named) {
            assertTrue(g.startsWith(BASE + "/kb/" + kb + "/graph/"), g);
        }

        // 清空：回到 URN
        patchNamespace(kb, "{\"base_iri\":\"\"}");
        assertTrue(export(kb, "").contains("<urn:utopia:kb:" + kb + ":fact:"));
        assertTrue(importGraph(kb).startsWith("urn:utopia:kb:" + kb + ":graph:"));
    }

    /** 图下拉里那次导入的图的 IRI。 */
    private String importGraph(UUID kb) throws Exception {
        JsonNode graphs = get("/api/v1/kbs/" + kb + "/sparql/graphs", ownerId).body().path("graphs");
        for (JsonNode g : graphs) {
            if ("import".equals(g.path("kind").asText())) {
                return g.path("iri").asText();
            }
        }
        return "";
    }
}
