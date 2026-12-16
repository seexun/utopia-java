package tech.seexun.jknow.web.knowledge.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import tech.seexun.jknow.common.uuids.Uuids;

/**
 * graph 域 HTTP 面重建（P1 任务 8；源 GraphApiTests 核心语义——MockMvc+LoginUser 重建）：
 * overview 四键与缺省 limit、上下钳位、坏 at 422 逐字文案、date/RFC3339 双形 as_of、
 * 极早 as_of 滤空、entities 搜索与空 q 先于 SQL、restricted 对 viewer 的 404 不泄露、
 * 无凭据 401。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GraphApiTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);

    private UUID orgId;
    private UUID adminId;
    private UUID viewerId;
    private UUID wsId;
    private UUID kbId;
    /** 自播种的一条 12 个实体的链：chain[i-1] → chain[i]。 */
    private java.util.List<UUID> chain = new java.util.ArrayList<>();

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-t8-gr-" + RUN + "')", orgId);
        adminId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Gr Api Admin', TRUE)",
                adminId, orgId, "t8-gr-" + RUN + "@test.local");
        viewerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Gr Api Viewer')",
                viewerId, orgId, "t8-grv-" + RUN + "@test.local");
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, ?)", wsId, orgId,
                "ws-t8-gr-" + RUN);
        kbId = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name, visibility) VALUES (?, ?, ?, 'restricted')",
                kbId, wsId, "kb-t8-gr-" + RUN);
        // admin 矩阵（restricted 对成员可见）+ 自播种实体图（库里只有本测试自建的数据）
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')", kbId, adminId);
        UUID rel = UUID.randomUUID();
        jdbc.update("INSERT INTO relation_types (id, kb_id, key, label) VALUES (?, ?, 'employs', 'Employs')",
                rel, kbId);
        for (int i = 0; i < 12; i++) {
            UUID e = Uuids.nowV7();
            chain.add(e);
            jdbc.update("INSERT INTO entities (id, kb_id, canonical_name, created_at) "
                    + "VALUES (?, ?, ?, now())", e, kbId, (i == 0 ? "AGV Holdings" : "Node-" + i));
        }
        for (int i = 1; i < chain.size(); i++) {
            jdbc.update("INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_id, recorded_at) "
                            + "VALUES (?, ?, ?, ?, ?, now())",
                    UUID.randomUUID(), kbId, chain.get(i - 1), rel, chain.get(i));
        }
    }

    @AfterAll
    void cleanup() {
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?, ?)",
                "t8-gr-" + RUN + "@test.local", "t8-grv-" + RUN + "@test.local");
    }

    @Test
    void overviewShapeAndTotalsOnRealData() throws Exception {
        Resp resp = get("/api/v1/kbs/" + kbId + "/graph/overview", adminId);
        assertEquals(200, resp.status(), resp.raw());
        assertTrue(resp.body().has("nodes") && resp.body().has("edges")
                && resp.body().has("total_nodes") && resp.body().has("total_edges"), "四键齐");
        assertEquals(12, resp.body().get("total_nodes").asLong(), "自播种的 12 实体");
        assertTrue(resp.body().get("nodes").size() <= 150, "缺省 limit=150");
        if (resp.body().get("nodes").size() > 0) {
            var node = resp.body().get("nodes").get(0);
            assertTrue(node.has("id") && node.has("name") && node.has("degree")
                    && node.has("color") && node.has("shape"), "节点字段集");
        }
    }

    @Test
    void limitClampedToFloorAndCeiling() throws Exception {
        assertEquals(10, get("/api/v1/kbs/" + kbId + "/graph/overview?limit=5", adminId)
                .body().get("nodes").size(), "limit=5 钳到 10（[10,1000]）");
        assertTrue(get("/api/v1/kbs/" + kbId + "/graph/overview?limit=999999", adminId)
                .body().get("nodes").size() <= 1000, "上限 1000");
    }

    @Test
    void badAtIs422WithCanonicalMessage() throws Exception {
        Resp resp = get("/api/v1/kbs/" + kbId + "/graph/overview?at=bogus", adminId);
        assertEquals(422, resp.status());
        assertEquals("Invalid `at` (expected YYYY-MM-DD or RFC3339)",
                resp.body().get("error").asText(), "Validation 文案逐字");
    }

    @Test
    void dateAtAndRfc3339AsOfAcceptedAndFarPastFilters() throws Exception {
        assertEquals(200, get("/api/v1/kbs/" + kbId + "/graph/overview?at=2026-11-01", adminId).status(),
                "YYYY-MM-DD");
        assertEquals(200, get("/api/v1/kbs/" + kbId + "/graph/overview?as_of=2026-11-01T10:30:00Z",
                adminId).status(), "RFC3339");
        long nowNodes = get("/api/v1/kbs/" + kbId + "/graph/overview", adminId)
                .body().get("total_nodes").asLong();
        Resp early = get("/api/v1/kbs/" + kbId + "/graph/overview?as_of=2000-01-01T00:00:00Z", adminId);
        assertEquals(200, early.status());
        long earlyNodes = early.body().get("total_nodes").asLong();
        assertTrue(earlyNodes == 0 || earlyNodes * 4 < nowNodes,
                "极早 as_of 节点空或显著小于 now（early=" + earlyNodes + " now=" + nowNodes + "）");
    }

    @Test
    void entitiesSearchAndEmptyQueryShape() throws Exception {
        Resp resp = get("/api/v1/kbs/" + kbId + "/entities?q=AGV&limit=5", adminId);
        assertEquals(200, resp.status());
        assertTrue(resp.body().get("total").asLong() > 0, "自播种实体搜得到");
        assertTrue(resp.body().get("entities").size() <= 5, "limit=5");
        Resp empty = get("/api/v1/kbs/" + kbId + "/entities?q=&limit=5", adminId);
        assertEquals(200, empty.status());
        assertEquals(0, empty.body().get("total").asLong(), "空 q 先于 SQL，回空形不炸");
    }

    @Test
    void restrictedKbHiddenFromViewerAs404() throws Exception {
        // viewer 不是 ws 成员：restricted 库的图面 404 不泄露存在性
        assertEquals(404, get("/api/v1/kbs/" + kbId + "/graph/overview", viewerId).status());
        assertEquals(200, get("/api/v1/kbs/" + kbId + "/graph/overview", adminId).status(),
                "owner 可见（自家 restricted）");
    }

    @Test
    void overviewWithoutCredentialsIs401() throws Exception {
        assertEquals(401, get("/api/v1/kbs/" + kbId + "/graph/overview", null).code(),
                "无凭据：若依 entry point（体 code 401）");
    }

    // ---- 图算法：最短路径 / 中心度 / 多跳邻域 ----

    private String base() {
        return "/api/v1/kbs/" + kbId + "/graph";
    }

    @Test
    void shortestPathComesWithItsNodesAndEdges() throws Exception {
        Resp resp = get(base() + "/path?from=" + chain.get(0) + "&to=" + chain.get(11), adminId);
        assertEquals(200, resp.status(), resp.raw());
        assertTrue(resp.body().get("reachable").asBoolean());
        assertEquals(11, resp.body().get("hops").asInt(), "12 个节点的链是 11 跳");
        assertEquals(1, resp.body().get("paths").size());
        var path = resp.body().get("paths").get(0);
        assertEquals(12, path.get("nodes").size());
        assertEquals(11, path.get("steps").size());
        assertEquals(chain.get(0).toString(), path.get("steps").get(0).get("from").asText());
        assertEquals(1, path.get("steps").get(0).get("facts").size());
        assertEquals(12, resp.body().get("nodes").size(), "途经的节点一次给全");
        assertEquals(11, resp.body().get("edges").size(), "它们之间的边也一次给全");
        assertFalse(resp.body().get("truncated").asBoolean());
        assertTrue(resp.body().get("took_ms").asLong() >= 0);
        // 反着问是同一条路
        Resp back = get(base() + "/path?from=" + chain.get(11) + "&to=" + chain.get(0), adminId);
        assertEquals(11, back.body().get("hops").asInt());
    }

    @Test
    void pathRefusals() throws Exception {
        Resp same = get(base() + "/path?from=" + chain.get(3) + "&to=" + chain.get(3), adminId);
        assertEquals(422, same.status());
        assertEquals("graph_same_endpoints", same.body().get("code").asText());
        assertEquals(404, get(base() + "/path?from=" + chain.get(0) + "&to=" + UUID.randomUUID(), adminId)
                .status(), "不在本库的实体");
        assertEquals(404, get(base() + "/path?from=" + chain.get(0) + "&to=" + chain.get(1), viewerId)
                .status(), "restricted 对非成员的 404 不泄露");
        assertEquals(422, get(base() + "/path?from=" + chain.get(0) + "&to=" + chain.get(1) + "&at=bogus",
                adminId).status(), "坏 at");
    }

    @Test
    void centralityRanksTheChainInAllThreeKinds() throws Exception {
        Resp degree = get(base() + "/centrality?kind=degree", adminId);
        assertEquals(200, degree.status(), degree.raw());
        assertEquals("degree", degree.body().get("kind").asText());
        assertEquals("graph", degree.body().get("scope").asText());
        assertEquals(12, degree.body().get("nodes").asInt());
        assertEquals(11, degree.body().get("edges").asInt());
        assertEquals(12, degree.body().get("rows").size());
        var top = degree.body().get("rows").get(0);
        assertTrue(top.get("in_degree").asLong() + top.get("out_degree").asLong() == 2, "链的内部节点度为 2");
        assertTrue(top.has("node") && top.get("node").has("name"), "排行行带节点");
        var last = degree.body().get("rows").get(11);
        assertEquals(1, last.get("score").asInt(), "两个端点度为 1");

        for (String kind : new String[]{"pagerank", "betweenness"}) {
            Resp resp = get(base() + "/centrality?kind=" + kind + "&limit=5", adminId);
            assertEquals(200, resp.status(), resp.raw());
            assertEquals(kind, resp.body().get("kind").asText());
            assertEquals(5, resp.body().get("rows").size(), "limit=5");
        }
        // 12 个节点的链：介数在正中间最高，5 与 6 对称——夹具的事实 id 是随机的，谁在前不保证
        Resp between = get(base() + "/centrality?kind=betweenness&limit=2", adminId);
        java.util.List<String> middle = java.util.List.of(between.body().get("rows").get(0).get("entity_id").asText(),
                between.body().get("rows").get(1).get("entity_id").asText());
        assertTrue(middle.contains(chain.get(5).toString()) && middle.contains(chain.get(6).toString()),
                "正中间的两个: " + middle);
        assertEquals(between.body().get("rows").get(0).get("score").asDouble(),
                between.body().get("rows").get(1).get("score").asDouble(), 1e-12);

        assertEquals(422, get(base() + "/centrality?kind=closeness", adminId).status(), "不认识的算法");
        assertEquals("graph_unknown_kind",
                get(base() + "/centrality?kind=closeness", adminId).body().get("code").asText());
        assertEquals(404, get(base() + "/centrality?kind=degree&focus=" + UUID.randomUUID(), adminId)
                .status(), "中心实体不在本库");
        assertEquals(404, get(base() + "/centrality?kind=degree", viewerId).status());
    }

    @Test
    void neighbourhoodReportsHopsAndTruncation() throws Exception {
        Resp two = get(base() + "/neighborhood?entity=" + chain.get(0), adminId);
        assertEquals(200, two.status(), two.raw());
        assertEquals(3, two.body().get("nodes").size(), "缺省 2 跳：起点加两个");
        assertEquals(2, two.body().get("hops").asInt());
        assertFalse(two.body().get("truncated").asBoolean());

        Resp five = get(base() + "/neighborhood?entity=" + chain.get(0) + "&hops=9&limit=100000", adminId);
        assertEquals(6, five.body().get("nodes").size(), "钳到 5 跳、上限 1000");
        assertEquals(5, five.body().get("hops").asInt());
        assertFalse(five.body().get("truncated").asBoolean());

        Resp capped = get(base() + "/neighborhood?entity=" + chain.get(5) + "&hops=5&limit=10", adminId);
        assertEquals(10, capped.body().get("nodes").size());
        assertTrue(capped.body().get("truncated").asBoolean(), "到节点上限时后面还有邻居");
    }
}
