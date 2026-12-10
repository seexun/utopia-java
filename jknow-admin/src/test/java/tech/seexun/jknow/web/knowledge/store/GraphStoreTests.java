package tech.seexun.jknow.web.knowledge.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tech.seexun.jknow.store.GraphService;
import tech.seexun.jknow.store.entity.GraphNodeRow;

/**
 * graph 读路径对一座自建小图的只读断言（任务 3 步骤 3/4；StoreTestBase 容器库口径）：
 * 以「镜像 SQL 直接算期望值」比对 mapper 搬迁的结果——总数与口径一致、排序一致
 * （degree DESC）、边端点落在节点集内、精确同名优先。图由本类自己造（含没判出类型的
 * 实体、带文档证据的事实）；空库面只断言形状零。
 */
class GraphStoreTests extends StoreTestBase {

    private static UUID org;
    private static UUID kb;
    private static long mirrorTotalNodes;
    private static long mirrorTotalEdges;

    @Autowired
    GraphService graph;

    /**
     * AGV Holdings ──employs──> Lin Zhao / Unsorted Node，AGV Alpha ──employs──> Lin Zhao；
     * AGV Holdings 另有一条 known_as 值事实（别名召回那一支），Lin Zhao 那条带文档证据。
     */
    @BeforeAll
    void seedGraph() {
        org = UUID.randomUUID();
        UUID ws = UUID.randomUUID();
        kb = UUID.randomUUID();
        UUID company = UUID.randomUUID();
        UUID person = UUID.randomUUID();
        UUID employs = UUID.randomUUID();
        UUID knownAs = UUID.randomUUID();
        UUID holdings = UUID.randomUUID();
        UUID alpha = UUID.randomUUID();
        UUID lin = UUID.randomUUID();
        UUID unsorted = UUID.randomUUID();
        UUID doc = UUID.randomUUID();
        UUID chunk = UUID.randomUUID();
        UUID employsFact = UUID.randomUUID();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'graph-store-test')", org);
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, 'graph-store-test')", ws, org);
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, 'graph-store-test')", kb, ws);
        jdbc.update("INSERT INTO entity_types (id, kb_id, key, label) VALUES (?, ?, 'company', 'Company')", company, kb);
        jdbc.update("INSERT INTO entity_types (id, kb_id, key, label) VALUES (?, ?, 'person', 'Person')", person, kb);
        jdbc.update("INSERT INTO relation_types (id, kb_id, key, label) VALUES (?, ?, 'employs', 'Employs')", employs, kb);
        jdbc.update("INSERT INTO relation_types (id, kb_id, key, label, kind, datatype, builtin) "
                + "VALUES (?, ?, 'known_as', 'known as', 'attribute', 'text', TRUE)", knownAs, kb);
        // 记录轴时间显式拨到过去（各不相同，ORDER BY created_at 的取法才有定数）：回放形态拿 JVM 的
        // now() 去比库里记的时间，两台机器的钟有偏差时，刚插入的行就是「未来」的
        jdbc.update("INSERT INTO entities (id, kb_id, type_id, canonical_name, created_at) "
                + "VALUES (?, ?, ?, 'AGV Holdings', now() - interval '4 hours')", holdings, kb, company);
        jdbc.update("INSERT INTO entities (id, kb_id, type_id, canonical_name, created_at) "
                + "VALUES (?, ?, ?, 'AGV Alpha', now() - interval '3 hours')", alpha, kb, company);
        jdbc.update("INSERT INTO entities (id, kb_id, type_id, canonical_name, created_at) "
                + "VALUES (?, ?, ?, 'Lin Zhao', now() - interval '2 hours')", lin, kb, person);
        // 没判出类型的实体：节点视图的 color/shape 走 SQL 缺省值
        jdbc.update("INSERT INTO entities (id, kb_id, canonical_name, created_at) "
                + "VALUES (?, ?, 'Unsorted Node', now() - interval '1 hour')", unsorted, kb);
        jdbc.update("INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_id, recorded_at) "
                + "VALUES (?, ?, ?, ?, ?, now() - interval '1 hour')", employsFact, kb, holdings, employs, lin);
        jdbc.update("INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_id, recorded_at) "
                + "VALUES (?, ?, ?, ?, ?, now() - interval '1 hour')", UUID.randomUUID(), kb, alpha, employs, lin);
        jdbc.update("INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_id, recorded_at) "
                + "VALUES (?, ?, ?, ?, ?, now() - interval '1 hour')", UUID.randomUUID(), kb, holdings, employs, unsorted);
        jdbc.update("INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_value, recorded_at) "
                + "VALUES (?, ?, ?, ?, '{\"value\": \"AGV Holdings Ltd\"}'::jsonb, now() - interval '1 hour')",
                UUID.randomUUID(), kb, holdings, knownAs);
        jdbc.update("INSERT INTO documents (id, kb_id, filename, sha256, status) "
                + "VALUES (?, ?, 'handbook.md', ?, 'ready')", doc, kb, "sha-" + doc + "-handbook.md");
        jdbc.update("INSERT INTO chunks (id, kb_id, document_id, seq, text) "
                + "VALUES (?, ?, ?, 0, 'AGV Holdings employs Lin Zhao.')", chunk, kb, doc);
        jdbc.update("INSERT INTO fact_evidence (fact_id, chunk_id, quote, document_id) "
                + "VALUES (?, ?, 'AGV Holdings employs Lin Zhao.', ?)", employsFact, chunk, doc);
        // 镜像口径（graph.rs:1316-1334 同 SQL，防手写期望值漂移）
        mirrorTotalNodes = jdbc.queryForObject(
                "SELECT count(*) FROM entities e WHERE e.kb_id = ? AND NOT EXISTS "
                        + "(SELECT 1 FROM entity_merges m WHERE m.source_id = e.id AND m.reverted_at IS NULL)",
                Long.class, kb);
        mirrorTotalEdges = jdbc.queryForObject(
                "SELECT (SELECT count(*) FROM facts f WHERE f.kb_id = ? AND f.invalidated_at IS NULL "
                        + "AND f.object_id IS NOT NULL) + (SELECT count(*) FROM derived_facts d "
                        + "WHERE d.kb_id = ? AND d.invalidated_at IS NULL AND d.object_id IS NOT NULL)",
                Long.class, kb, kb);
    }

    @AfterAll
    void cleanup() {
        jdbc.update("DELETE FROM organizations WHERE id = ?", org);
    }

    @Test
    void overviewTotalsMatchMirrorSqlAndNodesAreTopDegree() {
        GraphService.Overview o = graph.overview(kb, 50, null, null);
        assertEquals(mirrorTotalNodes, o.totalNodes(), "total_nodes 与镜像口径一致");
        assertEquals(mirrorTotalEdges, o.totalEdges(), "total_edges=facts+derived 两子查询和");
        assertEquals(Math.min(50, mirrorTotalNodes), o.nodes().size(), "top-N 截断");
        for (int i = 1; i < o.nodes().size(); i++) {
            assertTrue(o.nodes().get(i - 1).degree() >= o.nodes().get(i).degree(),
                    "节点按度数降序");
        }
        // 边端点必须都落在取回的节点集内（edges_among 的 = ANY(ids) 语义）
        Set<UUID> ids = o.nodes().stream().map(GraphNodeRow::id).collect(Collectors.toSet());
        o.edges().forEach(e -> assertTrue(ids.contains(e.source()) && ids.contains(e.target()),
                "边两端都在节点集内: " + e.id()));
        assertTrue(o.totalEdges() > 0, "自建的图有活的事实边");
    }

    @Test
    void overviewNodeShapeIsLeftJoinWithDefaults() {
        GraphService.Overview o = graph.overview(kb, 1000, null, null);
        GraphNodeRow any = o.nodes().get(0);
        assertNotNull(any.id());
        assertNotNull(any.name());
        assertNotNull(any.color());
        assertNotNull(any.shape());
        // LEFT JOIN 语义：没判出类型的实体 color/shape 走 SQL 缺省值，type_key 可空
        o.nodes().forEach(n -> assertTrue(n.degree() >= 0));
    }

    @Test
    void searchRecallsByCanonicalNameAndAlias() {
        // 规范名召回：AGV 前缀实体成族
        GraphService.Search agv = graph.searchEntities(kb, "AGV", 10, 0, null);
        Long mirror = jdbc.queryForObject(
                "SELECT count(*) FROM entities e WHERE e.kb_id = ? AND NOT EXISTS "
                        + "(SELECT 1 FROM entity_merges m WHERE m.source_id = e.id AND m.reverted_at IS NULL) "
                        + "AND (e.canonical_name ILIKE '%AGV%' OR EXISTS (SELECT 1 FROM facts nf "
                        + "JOIN relation_types nr ON nr.id = nf.predicate_id WHERE nf.subject_id = e.id "
                        + "AND nf.kb_id = e.kb_id AND nr.builtin AND nr.key = 'known_as' "
                        + "AND nf.invalidated_at IS NULL AND nf.object_value->>'value' ILIKE '%AGV%'))",
                Long.class, kb);
        assertEquals(mirror, agv.total(), "total 与召回谓词镜像一致");
        agv.entities().forEach(n ->
                assertTrue(n.name().toLowerCase().contains("agv"), "命中名含 AGV: " + n.name()));
        // 精确同名优先（graph.rs:1572-1574）：查全名，完全同名者必须排第一
        String full = jdbc.queryForObject(
                "SELECT canonical_name FROM entities WHERE kb_id = ? ORDER BY created_at LIMIT 1",
                String.class, kb);
        GraphService.Search exact = graph.searchEntities(kb, full, 5, 0, null);
        assertEquals(full, exact.entities().get(0).name(), "精确同名排最前");
    }

    @Test
    void neighborhoodExpandsFromSeedWithinTwoHops() {
        GraphService.Overview o = graph.overview(kb, 1, null, null);
        UUID seed = o.nodes().get(0).id();
        GraphService.Neighborhood n = graph.neighborhood(kb, seed, 2, null, null);
        assertTrue(n.nodes().size() >= 1, "种子自身在结果内");
        Set<UUID> ids = n.nodes().stream().map(GraphNodeRow::id).collect(Collectors.toSet());
        assertTrue(ids.contains(seed));
        n.edges().forEach(e -> assertTrue(ids.contains(e.source()) && ids.contains(e.target())));
        assertTrue(n.nodes().size() <= 300, "节点数封顶 300");
    }

    @Test
    void unknownEntityNeighborhoodIsEmptyShape() {
        GraphService.Neighborhood n = graph.neighborhood(kb,
                UUID.fromString("00000000-0000-0000-0000-000000000000"), 2, null, null);
        assertEquals(List.of(), n.nodes());
        assertEquals(List.of(), n.edges());
    }

    @Test
    void asOfNowMatchesNowFormOnDataWithoutFutureTimestamps() {
        // 回放形态与「现在」形态在无未来时间戳的库上必须同值（record_axis 退化等价性）
        GraphService.Overview now = graph.overview(kb, 50, null, null);
        GraphService.Overview rewind = graph.overview(kb, 50, null, OffsetDateTime.now());
        assertEquals(now.totalNodes(), rewind.totalNodes());
        assertEquals(now.totalEdges(), rewind.totalEdges());
        assertEquals(now.nodes().stream().map(GraphNodeRow::id).toList(),
                rewind.nodes().stream().map(GraphNodeRow::id).toList());
    }

    @Test
    void emptyKbOverviewAndSearchAreZero() {
        // 空库面：General（首用户库空起步，#580）
        // emptyKbOverview 前提自足：General 库三行链（org→workspace→kb），清卷空库直跑
        jdbc.update("INSERT INTO organizations (id, name, created_at) VALUES ('0190d3e0-0000-7d5a-8000-0000000000f0', '默认组织', '2026-10-01T00:00:00Z') ON CONFLICT (id) DO NOTHING");
        jdbc.update("INSERT INTO workspaces (id, org_id, name, created_at) VALUES ('0190d3e0-0000-7d5a-8000-0000000000f1', '0190d3e0-0000-7d5a-8000-0000000000f0', '默认工作区', '2026-10-02T00:00:00Z') ON CONFLICT (id) DO NOTHING");
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name, visibility, created_at) VALUES ('0190d3e0-0000-7d5a-8000-0000000000f2', '0190d3e0-0000-7d5a-8000-0000000000f1', 'General', 'restricted', '2026-10-02T00:00:01Z') ON CONFLICT (id) DO NOTHING");
        UUID emptyKb = jdbc.queryForObject(
                "SELECT id FROM knowledge_bases WHERE name = 'General'", UUID.class);
        GraphService.Overview o = graph.overview(emptyKb, 150, null, null);
        assertEquals(0, o.totalNodes());
        assertEquals(0, o.totalEdges());
        assertEquals(List.of(), o.nodes());
        assertEquals(List.of(), o.edges());
        GraphService.Search s = graph.searchEntities(emptyKb, "x", 10, 0, null);
        assertEquals(0, s.total());
        assertEquals(List.of(), s.entities());
    }

    @Test
    void factEvidenceCarriesTheDocumentFilename() {
        // 取一条带文档证据的 fact 断言行形状
        List<java.util.Map<String, Object>> rows = jdbc.queryForList(
                "SELECT fe.fact_id FROM fact_evidence fe JOIN facts f ON f.id = fe.fact_id "
                        + "WHERE f.kb_id = ? AND fe.document_id IS NOT NULL LIMIT 1", kb);
        UUID factId = (UUID) rows.get(0).get("fact_id");
        var evidence = graph.factEvidence(factId);
        assertTrue(evidence.size() >= 1);
        assertTrue(evidence.get(0).filename() != null && !evidence.get(0).filename().isEmpty());
    }
}
