package tech.seexun.jknow.web.knowledge.sparql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.rdf.model.StmtIterator;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tech.seexun.jknow.common.core.domain.entity.SysUser;
import tech.seexun.jknow.common.core.domain.model.LoginUser;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.ReasoningService;
import tech.seexun.jknow.web.knowledge.api.ApiTestBase;
import tech.seexun.jknow.web.knowledge.import_.RdfImportService;
import tech.seexun.jknow.web.knowledge.sparql.SparqlService.Refusal;
import tech.seexun.jknow.web.knowledge.sparql.SparqlService.Refused;

/**
 * SPARQL 端点：默认图与导出文件里的现行三元组是同一张图（撤回一条，两边一起少）；派生只在命名图里；
 * 四类查询各自的登记格式与内容协商；护栏（查询种类、SERVICE、FROM、GRAPH 模板）；截断与标记；
 * 超时、忙、规模拒绝；协议的三种提交；只读成员查得了、没菜单权限的查不了；每次查询一条审计。
 * 真库 + MockMvc 走完整的面。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SparqlTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    private static final String OWNER_EMAIL = "t-sparql-" + RUN + "@test.local";
    private static final String VIEWER_EMAIL = "t-sparql-v-" + RUN + "@test.local";
    private static final String OUTSIDER_EMAIL = "t-sparql-o-" + RUN + "@test.local";

    private static final String EX = "http://example.org/vocab#";
    private static final String D = "http://example.org/data#";
    private static final String RESULTS_JSON = "application/sparql-results+json";
    private static final String RESULTS_XML = "application/sparql-results+xml";
    private static final String RESULTS_CSV = "application/sparql-results+csv";
    private static final String TSV = "text/tab-separated-values";
    private static final String N_TRIPLES = "application/n-triples";

    /** 词表带实例：公司 / 人物 / 机构，首席执行官、成立年份、上级（传递）。 */
    private static final String RDF_TEXT = """
            @prefix owl: <http://www.w3.org/2002/07/owl#> .
            @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
            @prefix ex: <http://example.org/vocab#> .
            @prefix d: <http://example.org/data#> .

            ex:Company a owl:Class ; rdfs:label "公司" .
            ex:Person a owl:Class ; rdfs:label "人物" .
            ex:Org a owl:Class ; rdfs:label "机构" .
            ex:ceo a owl:ObjectProperty ; rdfs:label "首席执行官" ;
                rdfs:domain ex:Company ; rdfs:range ex:Person .
            ex:founded a owl:DatatypeProperty ; rdfs:domain ex:Company ; rdfs:range xsd:gYear .
            ex:parentOf a owl:ObjectProperty, owl:TransitiveProperty ; rdfs:label "上级" ;
                rdfs:domain ex:Org ; rdfs:range ex:Org .

            d:Acme a ex:Company ; rdfs:label "Acme"@en ; ex:ceo d:Zhang ; ex:founded "2019"^^xsd:gYear .
            d:Zhang a ex:Person ; rdfs:label "张伟"@zh .
            d:Alpha a ex:Org ; rdfs:label "Alpha"@en ; ex:parentOf d:Beta .
            d:Beta a ex:Org ; rdfs:label "Beta"@en ; ex:parentOf d:Gamma .
            d:Gamma a ex:Org ; rdfs:label "Gamma"@en .
            """;

    /** 另加 250 个机构（各一条类型、一条名字）：把图撑到几百条边，CONSTRUCT 才真的会撞上 5 万条的上限。 */
    private static final int FILLER_ORGS = 250;

    @Autowired
    RdfImportService rdf;

    @Autowired
    ReasoningService reasoning;

    @Autowired
    SparqlService sparql;

    private UUID orgId;
    private UUID ownerId;
    private UUID viewerId;
    private UUID outsiderId;
    private UUID wsId;
    private UUID kb;
    private final List<UUID> kbs = new ArrayList<>();

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-t-sparql-" + RUN + "')", orgId);
        ownerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Sparql Owner')", ownerId, orgId, OWNER_EMAIL);
        viewerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Sparql Viewer')", viewerId, orgId, VIEWER_EMAIL);
        outsiderId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Sparql Outsider')", outsiderId, orgId, OUTSIDER_EMAIL);
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, ?)", wsId, orgId,
                "ws-t-sparql-" + RUN);
        for (UUID user : List.of(ownerId, viewerId, outsiderId)) {
            jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'owner')",
                    user, wsId);
        }
        kb = freshKb();
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'viewer')", kb, viewerId);
    }

    @AfterAll
    void cleanup() {
        for (UUID id : kbs) {
            jdbc.update("DELETE FROM jobs WHERE payload->>'kb_id' = ?", id.toString());
            jdbc.update("DELETE FROM knowledge_bases WHERE id = ?", id);
        }
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?, ?, ?)", OWNER_EMAIL, VIEWER_EMAIL, OUTSIDER_EMAIL);
    }

    /** 一座带着词表、实例与传递闭包的库（库主是 admin 成员）。 */
    private UUID freshKb() {
        UUID id = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, ?)",
                id, wsId, "kb-t-sparql-" + RUN);
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')", id, ownerId);
        kbs.add(id);
        StringBuilder filler = new StringBuilder();
        for (int i = 0; i < FILLER_ORGS; i++) {
            filler.append("d:Org").append(i).append(" a ex:Org ; rdfs:label \"Org ").append(i).append("\" .\n");
        }
        jdbc.update("UPDATE knowledge_bases SET visibility = 'restricted' WHERE id = ?", id);
        rdf.importNow(id, ownerId, "kb.ttl", (RDF_TEXT + filler).getBytes(StandardCharsets.UTF_8));
        reasoning.materialize(id);
        return id;
    }

    // ---- 调端点的几种方式 ----

    private static String path(UUID on) {
        return "/api/v1/kbs/" + on + "/sparql";
    }

    /** POST 表单（query=…）。as 为 null 是没登录。 */
    private MvcResult run(UUID on, String query, String accept, UUID as) throws Exception {
        MockHttpServletRequestBuilder req = MockMvcRequestBuilders.post(path(on))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("query", query)
                .header(HttpHeaders.ACCEPT, accept);
        if (as != null) {
            req = req.with(ruoyi(as));
        } else {
            TestSecurityContextHolder.clearContext();
        }
        return mockMvc.perform(req).andReturn();
    }

    private MvcResult run(String query, String accept) throws Exception {
        return run(kb, query, accept, ownerId);
    }

    private JsonNode json(UUID on, String query) throws Exception {
        MvcResult r = run(on, query, RESULTS_JSON, ownerId);
        assertEquals(200, status(r), body(r));
        return mapper.readTree(body(r));
    }

    private JsonNode json(String query) throws Exception {
        return json(kb, query);
    }

    private static int status(MvcResult r) {
        return r.getResponse().getStatus();
    }

    private static String body(MvcResult r) {
        try {
            return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
        } catch (java.io.UnsupportedEncodingException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static String type(MvcResult r) {
        return r.getResponse().getContentType();
    }

    private static String header(MvcResult r, String name) {
        return r.getResponse().getHeader(name);
    }

    private static void isType(String expected, MvcResult r) {
        assertTrue(type(r).startsWith(expected), "Content-Type 应是 " + expected + "，实际 " + type(r));
    }

    /** 断言消息里用的正文开头（出错时正文很短，不能越界）。 */
    private static String clip(String text) {
        return text.length() > 200 ? text.substring(0, 200) : text;
    }

    private static long lines(String text) {
        return text.lines().filter(l -> !l.isBlank()).count();
    }

    private void refused(int status, String code, String query, String accept) throws Exception {
        MvcResult r = run(query, accept);
        assertEquals(status, status(r), query + " → " + body(r));
        assertEquals(code, mapper.readTree(body(r)).path("code").asText(), query + " → " + body(r));
        assertNull(header(r, "X-Result-Truncated"));
    }

    private void refused(int status, String code, String query) throws Exception {
        refused(status, code, query, RESULTS_JSON);
    }

    private boolean ask(UUID on, String pattern) throws Exception {
        return json(on, "ASK { " + pattern + " }").path("boolean").asBoolean();
    }

    // ---- 图的内容 ----

    @Test
    void theDefaultGraphIsTheExportSCurrentTriples() throws Exception {
        assertSameGraph(kb);
        assertTrue(ask(kb, "<" + D + "Acme> <" + EX + "ceo> ?x"), "断言过的在默认图里");

        // 撤回一条断言、作废派生：两边一起少。在一座自己用的库上做，不动别的用例的
        UUID mine = freshKb();
        jdbc.update("UPDATE facts SET invalidated_at = now() WHERE kb_id = ? AND predicate_id = "
                + "(SELECT id FROM relation_types WHERE kb_id = ? AND key = 'ceo')", mine, mine);
        jdbc.update("UPDATE derived_facts SET invalidated_at = now() WHERE kb_id = ?", mine);
        assertSameGraph(mine);
        assertFalse(ask(mine, "<" + D + "Acme> <" + EX + "ceo> ?x"), "撤回的那条不在默认图里");
    }

    /** 导出一份，取里面不是挂在语句节点上的那些边；再让端点 CONSTRUCT 整张默认图。两张图应同构。 */
    private void assertSameGraph(UUID on) throws Exception {
        Model current = currentTriples(exportTurtle(on));
        MvcResult r = run(on, "CONSTRUCT { ?s ?p ?o } WHERE { ?s ?p ?o }", "text/turtle", ownerId);
        assertEquals(200, status(r), clip(body(r)));
        Model queried = RDFParser.fromString(body(r), Lang.TURTLE).toModel();
        assertTrue(queried.isIsomorphicWith(current),
                "端点的默认图应与导出的现行三元组同构：导出 " + current.size() + " 条，端点 " + queried.size()
                        + " 条；只在导出里 " + current.difference(queried).size() + " 条，只在端点里 "
                        + queried.difference(current).size() + " 条");
        assertEquals("no-store", header(r, HttpHeaders.CACHE_CONTROL), "不缓存");
    }

    /** 导出走流式响应：先等它写完再读。 */
    private String exportTurtle(UUID on) throws Exception {
        return body(exportResult(on, "turtle"));
    }

    private MvcResult exportResult(UUID on, String format) throws Exception {
        var pending = mockMvc.perform(MockMvcRequestBuilders
                .get("/api/v1/kbs/" + on + "/export?format=" + format).with(ruoyi(ownerId))).andReturn();
        pending.getAsyncResult(30_000);
        var done = mockMvc.perform(MockMvcRequestBuilders.asyncDispatch(pending)).andReturn();
        assertEquals(200, status(done), clip(body(done)));
        return done;
    }

    /** 导出里「现行」的那部分：语句节点与规则节点上的边不算——它们挂在 rdf:Statement 上，不是图上的边。 */
    private static Model currentTriples(String turtle) {
        Model exported = RDFParser.fromString(turtle, Lang.TURTLE).toModel();
        Model current = ModelFactory.createDefaultModel();
        StmtIterator it = exported.listStatements();
        while (it.hasNext()) {
            Statement s = it.nextStatement();
            if (!isRecordNode(exported, s.getSubject())) {
                current.add(s);
            }
        }
        return current;
    }

    private static boolean isRecordNode(Model model, Resource subject) {
        if (!subject.isURIResource()) {
            return true;
        }
        StmtIterator types = model.listStatements(subject, RDF.type, (Resource) null);
        while (types.hasNext()) {
            String type = types.nextStatement().getObject().asResource().getURI();
            if (type.equals(RDF.Statement.getURI()) || type.startsWith("http://www.w3.org/ns/prov#")
                    || type.startsWith("urn:utopia:ns:")) {
                return true;
            }
        }
        return false;
    }

    @Test
    void derivedFactsLiveInTheNamedGraphOnly() throws Exception {
        // 自己建一座库：这条用例断言的是「现在有几条派生」，不跟会撤回事实的用例共用
        UUID on = freshKb();
        long live = jdbc.queryForObject(
                "SELECT count(*) FROM derived_facts WHERE kb_id = ? AND invalidated_at IS NULL",
                Long.class, on);
        assertEquals(1, live, "传递闭包只多出 Alpha → Gamma 一条");
        String graph = "urn:utopia:kb:" + on + ":graph:derived";
        JsonNode bindings = json(on, "SELECT ?s ?p ?o WHERE { GRAPH <" + graph + "> { ?s ?p ?o } }")
                .path("results").path("bindings");
        assertEquals(live, bindings.size());
        assertTrue(ask(on, "GRAPH <" + graph + "> { <" + D + "Alpha> <" + EX + "parentOf> <" + D + "Gamma> }"),
                "推出来的那条在命名图里");
        assertFalse(ask(on, "<" + D + "Alpha> <" + EX + "parentOf> <" + D + "Gamma>"),
                "默认图里没有派生：它是推出来的，不是谁断言的");
        assertTrue(ask(on, "<" + D + "Alpha> <" + EX + "parentOf> <" + D + "Beta>"), "断言过的照旧在");
        // 推出来的那条只在派生图里：来源图 / 导入图里都没有它
        assertEquals(List.of(graph), graphsHolding(on,
                "<" + D + "Alpha> <" + EX + "parentOf> <" + D + "Gamma> "));
    }

    /** 快照里装着这句三元组的图名，按字典序。 */
    private List<String> graphsHolding(UUID on, String triple) throws Exception {
        List<String> out = new ArrayList<>();
        for (JsonNode b : json(on, "SELECT ?g WHERE { GRAPH ?g { " + triple + "} }")
                .path("results").path("bindings")) {
            out.add(b.path("g").path("value").asText());
        }
        return out.stream().sorted().toList();
    }

    @Test
    void identitiesAreOwlSameAsInTheDefaultGraph() throws Exception {
        UUID on = freshKb();
        String sameAs = "<http://www.w3.org/2002/07/owl#sameAs>";
        String ttl = "@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                + "@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n"
                + "@prefix d: <" + D + "> .\n"
                // 一个别名；Gamma 说自己就是 Beta——两个已有的实体撞上，导入自动合并
                + "d:alias rdfs:label \"Alias\"@en ; owl:sameAs d:Acme .\n"
                + "d:Gamma owl:sameAs d:Beta .\n";
        rdf.importNow(on, ownerId, "same.ttl", ttl.getBytes(StandardCharsets.UTF_8));
        assertTrue(ask(on, "<" + D + "alias> " + sameAs + " <" + D + "Acme>"), "别名 → 主 IRI");
        assertTrue(ask(on, "{ <" + D + "Gamma> " + sameAs + " <" + D + "Beta> } "
                + "UNION { <" + D + "Beta> " + sameAs + " <" + D + "Gamma> }"), "未撤销的合并：被并方 → 存活方");
        // 别名上不复制事实：查别名的东西自己沿着 owl:sameAs 走
        assertFalse(ask(on, "<" + D + "alias> <" + EX + "ceo> ?x"));
        assertEquals(1, json(on, "SELECT ?x WHERE { <" + D + "alias> " + sameAs + " ?x }")
                .path("results").path("bindings").size());
        // 身份声明导出里也有：两边还是同一张图
        assertSameGraph(on);
    }

    // ---- 来源图 / 导入图 ----

    /**
     * 给库添一个来源、它名下的一份文档与一个分块，Acme 那条「首席执行官」的证据出自这个分块。
     * 回两张图的图名：来源图、导入图（freshKb 用 kb.ttl 导出来，只有那一次导入）。
     */
    private String[] sourceEvidence(UUID on) {
        UUID source = Uuids.nowV7();
        UUID document = Uuids.nowV7();
        UUID chunk = Uuids.nowV7();
        jdbc.update("INSERT INTO sources (id, kb_id, kind, name) VALUES (?, ?, 'upload', '2019 年报')",
                source, on);
        jdbc.update("INSERT INTO documents (id, kb_id, source_id, filename, sha256) "
                + "VALUES (?, ?, ?, 'report.md', repeat('0', 64))", document, on, source);
        jdbc.update("INSERT INTO chunks (id, kb_id, document_id, seq, text) "
                + "VALUES (?, ?, ?, 0, '张伟任 Acme 的首席执行官')", chunk, on, document);
        UUID ceo = jdbc.queryForObject("SELECT f.id FROM facts f JOIN relation_types r "
                + "ON r.id = f.predicate_id WHERE f.kb_id = ? AND r.key = 'ceo' "
                + "AND f.subject_id = (SELECT id FROM entities WHERE kb_id = ? AND iri = ?) "
                + "AND f.object_id = (SELECT id FROM entities WHERE kb_id = ? AND iri = ?) "
                + "AND f.invalidated_at IS NULL", UUID.class, on, on, D + "Acme", on, D + "Zhang");
        jdbc.update("INSERT INTO fact_evidence (fact_id, chunk_id, document_id, doc_version, quote) "
                + "VALUES (?, ?, ?, 1, '张伟任 Acme 的首席执行官')", ceo, chunk, document);
        UUID importId = jdbc.queryForObject("SELECT id FROM data_imports WHERE kb_id = ?",
                UUID.class, on);
        return new String[] {"urn:utopia:kb:" + on + ":graph:source:" + source,
                "urn:utopia:kb:" + on + ":graph:import:" + importId};
    }

    @Test
    void aFactLivesInItsImportGraphAndInEverySourceGraphThatEvidencesIt() throws Exception {
        UUID on = freshKb();
        String[] g = sourceEvidence(on);
        String sourceGraph = "<" + g[0] + ">";
        String importGraph = "<" + g[1] + ">";
        String acme = "<" + D + "Acme> ";
        String ceo = "<" + EX + "ceo> ";
        String founded = "<" + EX + "founded> ";
        String label = "<http://www.w3.org/2000/01/rdf-schema#label> ";

        // 有证据的那条：来源图与导入图里都有（默认图里照旧）
        assertEquals(List.of(g[1], g[0]), graphsHolding(on, acme + ceo + "<" + D + "Zhang> "));
        assertTrue(ask(on, acme + ceo + "<" + D + "Zhang> "));
        // 没有证据的那条（成立年份）：只在导入图里
        assertEquals(List.of(g[1]), graphsHolding(on, acme + founded + "?x "));
        // 图里给自己一条标签：来源名、导入的文件名
        assertTrue(ask(on, "GRAPH " + sourceGraph + " { " + sourceGraph + " " + label + "\"2019 年报\" }"),
                "来源图的标签是来源名");
        assertTrue(ask(on, "GRAPH " + importGraph + " { " + importGraph + " " + label + "\"kb.ttl\" }"),
                "导入图的标签是文件名");
        // 图名带类型：导回来时是本系统的记录，不成实体
        assertTrue(ask(on, "GRAPH " + sourceGraph + " { " + sourceGraph
                + " a <urn:utopia:ns:NamedGraph> }"), "图名是本系统的记录");
        // 导入图里的内容与库对得上：那次导入写进来的现行事实每条一行，外加图自己的两条
        long live = jdbc.queryForObject("SELECT count(*) FROM facts f WHERE f.kb_id = ? "
                + "AND f.invalidated_at IS NULL", Long.class, on);
        assertEquals(live + 2, json(on, "SELECT (count(*) AS ?n) WHERE { GRAPH " + importGraph
                + " { ?s ?p ?o } }").path("results").path("bindings").get(0).path("n").path("value").asLong());

        // 撤回有证据的那条：它从各处一起消失，没有事实可放的来源图不再列出
        jdbc.update("UPDATE facts SET invalidated_at = now() WHERE kb_id = ? AND predicate_id = "
                + "(SELECT id FROM relation_types WHERE kb_id = ? AND key = 'ceo')", on, on);
        assertEquals(List.of(), graphsHolding(on, acme + ceo + "?x "));
        assertTrue(sparql.graphs(on).stream().noneMatch(x -> x.iri().equals(g[0])), "来源图跟着走");
    }

    private JsonNode graphList(String url, UUID as) throws Exception {
        MvcResult r = mockMvc.perform(MockMvcRequestBuilders.get(url).with(ruoyi(as))).andReturn();
        assertEquals(200, status(r), body(r));
        return mapper.readTree(body(r)).path("graphs");
    }

    @Test
    void theGraphsEndpointListsTheDerivedSourceAndImportGraphs() throws Exception {
        UUID on = freshKb();
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'viewer')", on, viewerId);
        String url = "/api/v1/kbs/" + on + "/sparql/graphs";
        // 还没有带来源的证据：派生图与那一次导入的图
        JsonNode before = graphList(url, ownerId);
        assertEquals(2, before.size(), before.toString());
        assertEquals("derived", before.get(0).path("kind").asText());
        assertEquals("urn:utopia:kb:" + on + ":graph:derived", before.get(0).path("iri").asText());
        assertTrue(before.get(0).path("label").isNull(), "派生图没有标签");
        assertEquals("import", before.get(1).path("kind").asText());
        assertEquals("kb.ttl", before.get(1).path("label").asText());

        String[] g = sourceEvidence(on);
        MvcResult after = mockMvc.perform(MockMvcRequestBuilders.get(url).with(ruoyi(viewerId))).andReturn();
        assertEquals(200, status(after), body(after));
        assertEquals("no-store", header(after, HttpHeaders.CACHE_CONTROL), "不缓存");
        JsonNode graphs = mapper.readTree(body(after)).path("graphs");
        assertEquals(List.of("derived", "import", "source"),
                StreamSupport.stream(graphs.spliterator(), false).map(x -> x.path("kind").asText()).toList(),
                graphs.toString());
        assertEquals(g[1], graphs.get(1).path("iri").asText());
        assertEquals(g[0], graphs.get(2).path("iri").asText());
        assertEquals("2019 年报", graphs.get(2).path("label").asText());

        // 鉴权与查询是同一个口子
        assertEquals(404, status(mockMvc.perform(MockMvcRequestBuilders.get(url)
                .with(ruoyi(outsiderId))).andReturn()), "不是这个库的成员：库都看不见");
        assertEquals(403, status(mockMvc.perform(MockMvcRequestBuilders.get(url)
                .with(noPerms(viewerId))).andReturn()), "有库角色、没菜单权限：拒");
        assertEquals(401, status(mockMvc.perform(MockMvcRequestBuilders.get(url)).andReturn()), "没登录");
    }

    @Test
    void trigExportPutsEachGraphInItsOwnBlock() throws Exception {
        UUID on = freshKb();
        String[] g = sourceEvidence(on);
        MvcResult done = exportResult(on, "trig");
        isType("application/trig", done);
        org.apache.jena.query.Dataset trig = RDFParser.fromString(body(done), Lang.TRIG).toDataset();

        // 默认图与 Turtle 导出逐条相同
        String turtleText = exportTurtle(on);
        Model turtle = RDFParser.fromString(turtleText, Lang.TURTLE).toModel();
        assertTrue(trig.getDefaultModel().isIsomorphicWith(turtle),
                "TriG 的默认图应与 Turtle 导出同构：TriG " + trig.getDefaultModel().size() + " 条，Turtle "
                        + turtle.size() + " 条");
        assertFalse(turtleText.contains(":graph:"), "Turtle 导出里没有图名，照旧");
        // 两张命名图各与端点里那张同构；派生图不写进文件（推出来的不是谁断言的）
        List<String> names = new ArrayList<>();
        trig.listNames().forEachRemaining(names::add);
        assertEquals(List.of(g[1], g[0]), names.stream().sorted().toList(), "来源图与导入图各一张，没有别的");
        for (String name : g) {
            MvcResult part = run(on, "CONSTRUCT { ?s ?p ?o } WHERE { GRAPH <" + name + "> { ?s ?p ?o } }",
                    "text/turtle", ownerId);
            assertEquals(200, status(part), clip(body(part)));
            assertTrue(trig.getNamedModel(name).isIsomorphicWith(RDFParser.fromString(body(part), Lang.TURTLE).toModel()),
                    name + " 在文件里与在端点里应是同一张图");
        }
        assertFalse(trig.containsNamedModel("urn:utopia:kb:" + on + ":graph:derived"), "派生图不写进文件");
    }

    @Test
    void factsWrittenBeforeTheNewestEntityStayInTheDefaultGraph() throws Exception {
        // 每一段的分页游标是自己的：实体读到头以后事实要从头来。曾经事实那一段接着实体的游标往下读，
        // 比最新实体先写入的事实（先导数据、后导实体的库都这样）在快照里整个不见，导出却是全的
        UUID on = freshKb();
        rdf.importNow(on, ownerId, "late.ttl", ("@prefix ex: <" + EX + "> .\n"
                + "@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n@prefix d: <" + D + "> .\n\n"
                + "d:Late a ex:Company ; rdfs:label \"Late\"@en .\n").getBytes(StandardCharsets.UTF_8));
        assertTrue(jdbc.queryForObject("SELECT count(*) FROM facts f JOIN entities e ON e.kb_id = f.kb_id "
                + "WHERE f.kb_id = ? AND e.iri = ? AND f.id < e.id", Long.class, on, D + "Late") > 0,
                "夹具要真有比新实体先写入的事实");
        assertTrue(ask(on, "<" + D + "Acme> <" + EX + "ceo> <" + D + "Zhang> "), "先导入的事实还在");
        assertSameGraph(on);
    }

    // ---- 结果格式 ----

    @Test
    void selectAnswersInFourRegisteredFormats() throws Exception {
        String query = "SELECT ?s ?p ?o WHERE { ?s ?p ?o } ORDER BY ?s ?p ?o LIMIT 3";

        MvcResult j = run(query, RESULTS_JSON);
        assertEquals(200, status(j), body(j));
        isType(RESULTS_JSON, j);
        JsonNode root = mapper.readTree(body(j));
        assertEquals(List.of("s", "p", "o"),
                mapper.convertValue(root.path("head").path("vars"), List.class));
        assertEquals(3, root.path("results").path("bindings").size());
        assertFalse(root.has("truncated"), "没截断就没有这个字段");

        MvcResult csv = run(query, RESULTS_CSV);
        isType(RESULTS_CSV, csv);
        assertEquals("s,p,o", body(csv).lines().toList().get(0), body(csv));
        assertEquals(4, lines(body(csv)), body(csv));

        MvcResult tsv = run(query, TSV);
        isType(TSV, tsv);
        assertEquals("?s\t?p\t?o", body(tsv).lines().toList().get(0), body(tsv));
        assertEquals(4, lines(body(tsv)), body(tsv));

        MvcResult xml = run(query, RESULTS_XML);
        isType(RESULTS_XML, xml);
        assertTrue(body(xml).contains("<sparql xmlns=\"http://www.w3.org/2005/sparql-results#\">"),
                body(xml));
        assertEquals(3, body(xml).split("<result>", -1).length - 1, body(xml));

        // 没带 Accept 是这类查询的默认格式；通配也落到默认
        isType(RESULTS_JSON, runNoAccept(query));
        isType(RESULTS_JSON, run(query, "*/*"));
        isType(RESULTS_JSON, run(query, "application/*"));
        isType(TSV, run(query, "text/*"));
    }

    private MvcResult runNoAccept(String query) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.post(path(kb))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("query", query)
                .with(ruoyi(ownerId))).andReturn();
    }

    @Test
    void unboundVariablesComeBackEmptyInEveryFormat() throws Exception {
        // OPTIONAL 没命中的变量：JSON 里这一项缺省、CSV / TSV 是空格子、XML 是没有这个 binding
        String query = "SELECT ?s ?missing WHERE { ?s <" + EX + "ceo> ?x "
                + "OPTIONAL { ?s <urn:utopia:nope> ?missing } } ORDER BY ?s LIMIT 2";

        JsonNode first = json(query).path("results").path("bindings").get(0);
        assertTrue(first.has("s"), first.toString());
        assertFalse(first.has("missing"), "没绑定的变量不出现在这一行里：" + first);

        MvcResult csv = run(query, RESULTS_CSV);
        assertEquals(200, status(csv), body(csv));
        assertEquals("s,missing", body(csv).lines().toList().get(0), body(csv));
        assertTrue(body(csv).lines().toList().get(1).endsWith(","), body(csv));

        MvcResult tsv = run(query, TSV);
        assertEquals(200, status(tsv), body(tsv));
        assertTrue(body(tsv).lines().toList().get(1).endsWith("\t"), body(tsv));

        MvcResult xml = run(query, RESULTS_XML);
        assertEquals(200, status(xml), body(xml));
        assertTrue(body(xml).contains("<binding name=\"s\">"), body(xml));
        assertFalse(body(xml).contains("<binding name=\"missing\">"), body(xml));
    }

    @Test
    void theAcceptLineThePageSendsServesEveryQueryType() throws Exception {
        // 页面发的 Accept：结果 JSON 与 N-Triples 一起要，服务端按查询类型挑第一个可用的
        String page = "application/sparql-results+json, application/n-triples";
        isType(RESULTS_JSON, run("SELECT * WHERE { ?s ?p ?o } LIMIT 1", page));
        isType(RESULTS_JSON, run("ASK { ?s ?p ?o }", page));
        isType("application/n-triples", run("CONSTRUCT { ?s ?p ?o } WHERE { ?s ?p ?o } LIMIT 1", page));
        isType("application/n-triples", run("DESCRIBE <" + D + "Acme>", page));
    }

    @Test
    void askAnswersInJsonAndXmlOnly() throws Exception {
        assertTrue(json("ASK { ?s ?p ?o }").path("boolean").asBoolean());
        assertFalse(json("ASK { ?s <urn:utopia:nope> ?o }").path("boolean").asBoolean());
        MvcResult xml = run("ASK { ?s ?p ?o }", RESULTS_XML);
        assertEquals(200, status(xml), body(xml));
        isType(RESULTS_XML, xml);
        assertTrue(body(xml).contains("<boolean>true</boolean>"), body(xml));
        refused(406, "sparql_not_acceptable", "ASK { ?s ?p ?o }", RESULTS_CSV);
    }

    @Test
    void constructAndDescribeAnswerInRdfFormats() throws Exception {
        String construct = "CONSTRUCT { ?s ?p ?o } WHERE { ?s ?p ?o }";
        long n = lines(body(run(construct, N_TRIPLES)));
        isType(N_TRIPLES, run(construct, N_TRIPLES));
        MvcResult ttl = run(construct, "text/turtle");
        isType("text/turtle", ttl);
        assertEquals(n, RDFParser.fromString(body(ttl), Lang.TURTLE).toModel().size());
        MvcResult rdfxml = run(construct, "application/rdf+xml");
        isType("application/rdf+xml", rdfxml);
        assertEquals(n, RDFParser.fromString(body(rdfxml), Lang.RDFXML).toModel().size());
        MvcResult ld = run(construct, "application/ld+json");
        isType("application/ld+json", ld);
        assertEquals(n, RDFParser.fromString(body(ld), Lang.JSONLD).toModel().size());
        // 没带 Accept 是 Turtle；通配落到 Turtle / JSON-LD
        isType("text/turtle", runNoAccept(construct));
        isType("text/turtle", run(construct, "*/*"));
        isType("application/ld+json", run(construct, "application/*"));

        MvcResult described = run("DESCRIBE <" + D + "Acme>", N_TRIPLES);
        assertEquals(200, status(described), body(described));
        Model model = RDFParser.fromString(body(described), Lang.NTRIPLES).toModel();
        Resource acme = model.createResource(D + "Acme");
        assertTrue(model.contains(acme, model.createProperty(EX + "ceo"), model.createResource(D + "Zhang")),
                body(described));
        assertFalse(model.contains(model.createResource(D + "Zhang"), RDF.type, (Resource) null),
                "DESCRIBE 只回这个节点上的边");
    }

    // ---- 护栏 ----

    @Test
    void refusesWhatTheGuardsForbid() throws Exception {
        refused(400, "sparql_syntax", "SELECT WHERE {");
        // 更新语句不是查询：在语法层就被拒（解析器只认 SELECT / ASK / CONSTRUCT / DESCRIBE）
        refused(400, "sparql_syntax", "INSERT DATA { <urn:a> <urn:b> <urn:c> }");
        refused(400, "sparql_service_disabled",
                "SELECT * WHERE { SERVICE <http://example.org/sparql> { ?s ?p ?o } }");
        refused(400, "sparql_service_disabled", "SELECT * WHERE { { SELECT * WHERE {"
                + " SERVICE <http://example.org/sparql> { ?s ?p ?o } } } }");
        refused(400, "sparql_dataset_clause", "SELECT * FROM <urn:x:g> WHERE { ?s ?p ?o }");
        refused(400, "sparql_dataset_clause", "SELECT * FROM NAMED <urn:x:g> WHERE { ?s ?p ?o }");
        refused(400, "sparql_quad_template",
                "CONSTRUCT { GRAPH ?g { ?s ?p ?o } } WHERE { GRAPH ?g { ?s ?p ?o } }");
        // 解析期就查出来的错（分组键外的变量）同按语法错回
        refused(400, "sparql_syntax", "SELECT ?s (count(*) AS ?c) WHERE { ?s ?p ?o } GROUP BY ?o");
        // 解析器的原话只留「哪一行哪一列遇到了什么」，不带后面那一长串候选记号
        String detail = mapper.readTree(body(run("SELECT WHERE {", RESULTS_JSON))).path("detail").asText();
        assertTrue(detail.contains("line 1, column 8"), detail);
        assertFalse(detail.contains("Was expecting"), detail);
        refused(406, "sparql_not_acceptable", "SELECT * WHERE { ?s ?p ?o }", "application/json");
        refused(406, "sparql_not_acceptable", "CONSTRUCT { ?s ?p ?o } WHERE { ?s ?p ?o }",
                RESULTS_JSON);
    }

    @Test
    void capsResultsAndSaysSo() throws Exception {
        MvcResult r = run("SELECT * WHERE { ?a ?b ?c . ?d ?e ?f . ?g ?h ?i }", RESULTS_JSON);
        assertEquals(200, status(r), clip(body(r)));
        JsonNode root = mapper.readTree(body(r));
        assertEquals(SparqlService.MAX_ROWS, root.path("results").path("bindings").size(), "只回前一万行");
        assertTrue(root.path("truncated").asBoolean(), "JSON 结果多一个 truncated: true");
        assertEquals("1", header(r, "X-Result-Truncated"));

        // 用户自己写的 LIMIT 照给：不多不少，也不标截断
        MvcResult limited = run("SELECT * WHERE { ?a ?b ?c . ?d ?e ?f . ?g ?h ?i } LIMIT 5", RESULTS_JSON);
        JsonNode five = mapper.readTree(body(limited));
        assertEquals(5, five.path("results").path("bindings").size());
        assertFalse(five.has("truncated"));
        assertNull(header(limited, "X-Result-Truncated"));

        // CONSTRUCT 超过 5 万条：只回前 5 万条，头上说一声
        MvcResult big = run("CONSTRUCT { ?a ?b ?o } WHERE { ?a ?b ?c . ?x ?y ?o }", N_TRIPLES);
        assertEquals(200, status(big), clip(body(big)));
        assertEquals(SparqlService.MAX_TRIPLES, lines(body(big)), "只回前 5 万条");
        assertEquals("1", header(big, "X-Result-Truncated"));
    }

    @Test
    void stopsQueriesThatReadTooMuchBeforeTheyEatTheHeap() throws Exception {
        // 要先攒齐才出第一行的查询（ORDER BY、聚合、CONSTRUCT）：攒多少取决于查询自己，一条叉积就能
        // 把堆吃光，30 秒的超时拦不住。读取预算兜住它——预算之内照常回，之外 413。
        // 设图里有 n 条边：流式的叉积带着上限只读一万多条（每一层都按需取）；两表叉积的计数与 CONSTRUCT
        // 要读 n + n² 条；带 ORDER BY 的三表叉积要先把 n³ 行攒齐
        String streamed = "SELECT * WHERE { ?a ?b ?c . ?d ?e ?f . ?g ?h ?i }";
        String sorted = "SELECT * WHERE { ?a ?b ?c . ?d ?e ?f . ?g ?h ?i } ORDER BY ?a";
        String counted = "SELECT (count(*) AS ?n) WHERE { ?a ?b ?c . ?d ?e ?f }";
        String built = "CONSTRUCT { ?a ?b ?o } WHERE { ?a ?b ?c . ?x ?y ?o }";
        long n = json("SELECT (count(*) AS ?n) WHERE { ?a ?b ?c }")
                .path("results").path("bindings").get(0).path("n").path("value").asLong();
        sparql.maxScans = n + n * n + 10_000;
        try {
            assertEquals(200, status(run(counted, RESULTS_JSON)));
            refused(413, "sparql_scan_limit", sorted);
            sparql.maxScans = n * n / 2;
            assertEquals(200, status(run(streamed, RESULTS_JSON)));
            refused(413, "sparql_scan_limit", counted);
            refused(413, "sparql_scan_limit", built, N_TRIPLES);
            // 被掐的也留审计，写明是哪一种
            assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE kb_id = ?"
                    + " AND action = 'kb.sparql' AND detail->>'outcome' = 'sparql_scan_limit'",
                    Integer.class, kb));
        } finally {
            sparql.maxScans = SparqlService.MAX_SCANS;
        }
        // 预算回去了：整图扫描——最大的合法查询——照常
        JsonNode all = json("SELECT (count(*) AS ?n) WHERE { ?a ?b ?c }");
        assertTrue(all.path("results").path("bindings").get(0).path("n").path("value").asLong() > 400,
                all.toString());
    }

    @Test
    void timesOutRefusesWhenBusyAndRefusesHugeGraphs() {
        // 先数完才出行：第一行出来之前就超时。读取预算先放开——这条四表叉积半秒就撞预算，
        // 这里要测的是时限
        sparql.maxScans = Long.MAX_VALUE;
        try {
            Refused timeout = assertThrows(Refused.class, () -> sparql.query(kb,
                    "SELECT (count(*) AS ?n) WHERE { ?a ?b ?c . ?d ?e ?f . ?g ?h ?i . ?j ?k ?l }",
                    List.of(MediaType.valueOf(RESULTS_JSON)), 300));
            assertEquals(Refusal.TIMEOUT, timeout.refusal());
            assertEquals(504, timeout.refusal().status());
        } finally {
            sparql.maxScans = SparqlService.MAX_SCANS;
        }

        SparqlService.SLOTS.acquireUninterruptibly(SparqlService.CONCURRENCY);
        try {
            Refused busy = assertThrows(Refused.class, () -> sparql.query(kb, "ASK { ?s ?p ?o }", List.of()));
            assertEquals(Refusal.BUSY, busy.refusal());
            assertEquals(429, busy.refusal().status());
        } finally {
            SparqlService.SLOTS.release(SparqlService.CONCURRENCY);
        }

        sparql.maxSnapshot = 1;
        try {
            Refused large = assertThrows(Refused.class, () -> sparql.query(kb, "ASK { ?s ?p ?o }", List.of()));
            assertEquals(Refusal.TOO_LARGE, large.refusal());
            assertEquals(413, large.refusal().status());
        } finally {
            sparql.maxSnapshot = SparqlService.MAX_SNAPSHOT;
        }
        // 位置还回来了、上限也回去了：下一条照常
        assertEquals(SparqlService.Kind.ASK, sparql.query(kb, "ASK { ?s ?p ?o }", List.of()).kind());
    }

    // ---- 协议 ----

    @Test
    void speaksTheSparqlProtocol() throws Exception {
        // GET ?query=
        MvcResult g = mockMvc.perform(MockMvcRequestBuilders.get(path(kb)).queryParam("query", "ASK { ?s ?p ?o }")
                .header(HttpHeaders.ACCEPT, RESULTS_JSON).with(ruoyi(viewerId))).andReturn();
        assertEquals(200, status(g), body(g));
        assertTrue(mapper.readTree(body(g)).path("boolean").asBoolean());

        // POST application/sparql-query：正文就是查询
        MvcResult direct = mockMvc.perform(MockMvcRequestBuilders.post(path(kb)).contentType("application/sparql-query")
                .content("ASK { ?s ?p ?o }").header(HttpHeaders.ACCEPT, RESULTS_XML)
                .with(ruoyi(viewerId))).andReturn();
        assertEquals(200, status(direct), body(direct));
        assertTrue(body(direct).contains("<boolean>true</boolean>"), body(direct));

        // 没带查询
        MvcResult empty = mockMvc.perform(MockMvcRequestBuilders.post(path(kb))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).with(ruoyi(ownerId))).andReturn();
        assertEquals(400, status(empty), body(empty));
        assertEquals("sparql_missing_query", mapper.readTree(body(empty)).path("code").asText());

        // 协议里指定数据集的参数：本端点的数据集是定的
        MvcResult named = mockMvc.perform(MockMvcRequestBuilders.get(path(kb)).queryParam("query", "ASK { ?s ?p ?o }")
                .queryParam("default-graph-uri", "urn:x:g").with(ruoyi(ownerId))).andReturn();
        assertEquals(400, status(named), body(named));
        assertEquals("sparql_graph_param", mapper.readTree(body(named)).path("code").asText());

        // Accept 解析不了
        MvcResult bad = mockMvc.perform(MockMvcRequestBuilders.post(path(kb))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("query", "ASK { ?s ?p ?o }")
                .header(HttpHeaders.ACCEPT, "text/this is not a media type").with(ruoyi(ownerId))).andReturn();
        assertEquals(400, status(bad), body(bad));
        assertEquals("sparql_bad_accept", mapper.readTree(body(bad)).path("code").asText());

        // 别的内容类型（含 multipart）与解析不了的内容类型：端点自己回 415，不落成 500
        for (String badType : List.of(MediaType.APPLICATION_JSON_VALUE, MediaType.MULTIPART_FORM_DATA_VALUE,
                "this is not a type")) {
            MvcResult other = mockMvc.perform(MockMvcRequestBuilders.post(path(kb)).contentType(badType)
                    .content("ASK { ?s ?p ?o }").with(ruoyi(ownerId))).andReturn();
            assertEquals(415, status(other), badType + " → " + body(other));
            assertEquals("sparql_media_type", mapper.readTree(body(other)).path("code").asText(), badType);
        }
        // 没带内容类型：按表单算（参数在地址栏也认）
        MvcResult bare = mockMvc.perform(MockMvcRequestBuilders.post(path(kb))
                .queryParam("query", "ASK { ?s ?p ?o }").with(ruoyi(ownerId))).andReturn();
        assertEquals(200, status(bare), body(bare));
    }

    @Test
    void viewersCanQueryAndOthersCannot() throws Exception {
        assertEquals(200, status(run(kb, "ASK { ?s ?p ?o }", RESULTS_JSON, viewerId)), "只读成员查得了");
        assertEquals(404, status(run(kb, "ASK { ?s ?p ?o }", RESULTS_JSON, outsiderId)),
                "不是这个库的成员：库都看不见");
        MvcResult noPerm = mockMvc.perform(MockMvcRequestBuilders.post(path(kb))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("query", "ASK { ?s ?p ?o }")
                .header(HttpHeaders.ACCEPT, RESULTS_JSON).with(noPerms(viewerId))).andReturn();
        assertEquals(403, status(noPerm), "有库角色、没菜单权限：拒");
        assertEquals(401, status(run(kb, "ASK { ?s ?p ?o }", RESULTS_JSON, null)), "没登录");
    }

    /** 与 ApiTestBase.ruoyi 同形态的若依登录态，权限集是空的（@PreAuthorize 的对照组）。 */
    private RequestPostProcessor noPerms(UUID utopiaUuid) {
        Long userId = jdbc.queryForObject("SELECT user_id FROM sys_user WHERE utopia_uuid = ?",
                Long.class, utopiaUuid);
        SysUser sysUser = new SysUser();
        sysUser.setUserId(userId);
        LoginUser loginUser = new LoginUser(userId, null, sysUser, java.util.Set.of());
        return SecurityMockMvcRequestPostProcessors.authentication(
                new UsernamePasswordAuthenticationToken(loginUser, null, loginUser.getAuthorities()));
    }

    @Test
    void everyQueryLeavesOneAuditRow() throws Exception {
        // 审计表只追加（库上有触发器拦 DELETE）：前后各数一次
        String countSql = "SELECT count(*) FROM audit_events WHERE kb_id = ? AND action = 'kb.sparql'";
        long before = jdbc.queryForObject(countSql, Long.class, kb);
        String query = "SELECT (count(*) AS ?n) WHERE { ?s ?p ?o }";
        assertEquals(200, status(run(query, RESULTS_JSON)));
        assertEquals(before + 1, jdbc.queryForObject(countSql, Long.class, kb));
        JsonNode detail = mapper.readTree(jdbc.queryForObject(
                "SELECT detail::text FROM audit_events WHERE kb_id = ? AND action = 'kb.sparql'"
                        + " ORDER BY created_at DESC LIMIT 1", String.class, kb));
        assertEquals("SELECT", detail.path("kind").asText());
        assertEquals(1, detail.path("count").asInt());
        assertFalse(detail.path("truncated").asBoolean());
        assertTrue(detail.path("took_ms").asLong() >= 0);
        assertTrue(detail.path("query").asText().startsWith(query));

        // 协议层的拒绝还没开始跑，不记
        refused(400, "sparql_syntax", "SELECT WHERE {");
        refused(406, "sparql_not_acceptable", "ASK { ?s ?p ?o }", "application/json");
        assertEquals(before + 1, jdbc.queryForObject(countSql, Long.class, kb));
    }
}
