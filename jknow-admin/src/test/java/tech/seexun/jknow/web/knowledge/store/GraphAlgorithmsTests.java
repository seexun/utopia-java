package tech.seexun.jknow.web.knowledge.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.GraphAlgorithms;
import tech.seexun.jknow.store.GraphAlgorithms.Centrality;
import tech.seexun.jknow.store.GraphAlgorithms.PathResult;
import tech.seexun.jknow.store.GraphAlgorithms.RankRow;
import tech.seexun.jknow.store.GraphAlgorithms.Refused;
import tech.seexun.jknow.store.GraphService;
import tech.seexun.jknow.store.GraphWriteService;
import tech.seexun.jknow.store.ResolutionService;
import tech.seexun.jknow.store.temporal.Validity;

/**
 * 图算法：最短路径、三种中心度、多跳邻域。夹具是一张手算得出答案的小图——
 * A→B（两条事实）、B→D、A→E、E→D、A→C、C→D 围成 A 与 D 之间的三条两跳路径，另有一条
 * 只在 2016–2019 成立的 A→D 直连；G→H 是另一个连通块；F 不与任何实体相连。
 * 度、介数的答案按定义手算；PageRank 按定义在测试里另写一遍当对照。
 */
class GraphAlgorithmsTests extends HeartStoreTestBase {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    GraphWriteService writes;
    @Autowired
    ResolutionService resolution;
    @Autowired
    GraphAlgorithms algorithms;
    @Autowired
    GraphService graphs;

    record Fixture(UUID org, UUID kb, UUID link, List<UUID> nodes, List<UUID> edges, UUID direct) {
        UUID a() {
            return nodes.get(0);
        }

        UUID b() {
            return nodes.get(1);
        }

        UUID c() {
            return nodes.get(2);
        }

        UUID d() {
            return nodes.get(3);
        }

        UUID e() {
            return nodes.get(4);
        }

        UUID f() {
            return nodes.get(5);
        }

        UUID g() {
            return nodes.get(6);
        }

        UUID h() {
            return nodes.get(7);
        }
    }

    /** 节点 A..H（下标 0..7）；边 e1..e8 = A→B, A→B, B→D, A→E, E→D, A→C, C→D, G→H。 */
    private Fixture seed() {
        UUID org = Uuids.nowV7();
        UUID ws = Uuids.nowV7();
        UUID kb = Uuids.nowV7();
        UUID link = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'graph-algorithms-test')", org);
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, 'graph-algorithms-test')", ws, org);
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, 'graph-algorithms-test')",
                kb, ws);
        jdbc.update("INSERT INTO relation_types (id, kb_id, key, label) VALUES (?, ?, 'link', 'Link')",
                link, kb);
        List<UUID> nodes = new ArrayList<>();
        for (String name : new String[]{"A", "B", "C", "D", "E", "F", "G", "H"}) {
            UUID id = Uuids.nowV7();
            nodes.add(id);
            // 早一小时建的：回放用例要问「几分钟前」的图
            jdbc.update("INSERT INTO entities (id, kb_id, canonical_name, created_at) "
                            + "VALUES (?, ?, ?, now() - interval '1 hour')",
                    id, kb, name);
        }
        // 这几条边从 2000 年起成立（不带 at、带过去的 at 都在）
        List<UUID> edges = new ArrayList<>();
        for (int[] pair : new int[][]{{0, 1}, {0, 1}, {1, 3}, {0, 4}, {4, 3}, {0, 2}, {2, 3}, {6, 7}}) {
            UUID id = Uuids.nowV7();
            edges.add(id);
            jdbc.update("INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_id, valid_from, "
                            + "valid_from_precision, recorded_at) "
                            + "VALUES (?, ?, ?, ?, ?, '2000-01-01T00:00:00Z', 'day', now() - interval '1 hour')",
                    id, kb, nodes.get(pair[0]), link, nodes.get(pair[1]));
        }
        // 直连 A→D：只在 2016-01 到 2019-01 成立（入库最晚，事实 id 最大）
        var direct = writes.insertFact(kb, nodes.get(0), link, nodes.get(3),
                new Validity(t("2016-01-01T00:00:00Z"), "month", t("2019-01-01T00:00:00Z"), "month",
                        null, null),
                0.9f);
        return new Fixture(org, kb, link, nodes, edges, direct.id());
    }

    private static OffsetDateTime t(String s) {
        return OffsetDateTime.parse(s);
    }

    private static List<UUID> via(GraphAlgorithms.Path p) {
        return p.nodes().subList(1, p.nodes().size() - 1);
    }

    @Test
    void shortestPathTakesTheFewestHopsAndListsEveryFact() {
        Fixture f = seed();
        try {
            // 2018 年直连成立：一跳，就它一条
            PathResult then = algorithms.shortestPath(f.kb(), f.a(), f.d(), 3, t("2018-06-15T00:00:00Z"), null);
            assertTrue(then.reachable());
            assertEquals(1, then.hops());
            assertEquals(1, then.paths().size());
            assertEquals(List.of(f.a(), f.d()), then.paths().get(0).nodes());
            assertEquals(List.of(f.direct()), then.paths().get(0).steps().get(0).facts());

            // 直连过期了：两跳，B、E、C 三条路一样短；A→B 的两条事实并在一跳里
            PathResult now = algorithms.shortestPath(f.kb(), f.a(), f.d(), 10, t("2021-06-15T00:00:00Z"), null);
            assertEquals(2, now.hops());
            assertEquals(3, now.paths().size());
            List<List<UUID>> middles = now.paths().stream().map(GraphAlgorithmsTests::via).toList();
            assertTrue(middles.contains(List.of(f.b())) && middles.contains(List.of(f.e()))
                    && middles.contains(List.of(f.c())), "三条两跳路径: " + middles);
            GraphAlgorithms.Path viaB = now.paths().stream()
                    .filter(p -> via(p).equals(List.of(f.b()))).findFirst().orElseThrow();
            assertEquals(List.of(f.edges().get(0), f.edges().get(1)), viaB.steps().get(0).facts(),
                    "两个实体之间的几条事实都列出");
            assertEquals(f.a(), viaB.steps().get(0).from());
            assertEquals(f.b(), viaB.steps().get(0).to());
            assertEquals(List.of(f.edges().get(2)), viaB.steps().get(1).facts());
            assertFalse(now.truncated());
        } finally {
            jdbc.update("DELETE FROM organizations WHERE id = ?", f.org());
        }
    }

    @Test
    void pathsAreCappedAndTheCutIsReported() {
        Fixture f = seed();
        try {
            PathResult two = algorithms.shortestPath(f.kb(), f.a(), f.d(), 2, t("2021-06-15T00:00:00Z"), null);
            assertEquals(2, two.paths().size());
            assertTrue(two.truncated(), "还有第三条没回");
            PathResult one = algorithms.shortestPath(f.kb(), f.d(), f.a(), 1, t("2021-06-15T00:00:00Z"), null);
            assertEquals(1, one.paths().size());
            assertTrue(one.truncated(), "反着问同样是不止一条");
        } finally {
            jdbc.update("DELETE FROM organizations WHERE id = ?", f.org());
        }
    }

    @Test
    void unreachableEndsComeBackEmpty() {
        Fixture f = seed();
        try {
            PathResult other = algorithms.shortestPath(f.kb(), f.a(), f.g(), 3, null, null);
            assertFalse(other.reachable());
            assertTrue(other.paths().isEmpty());
            assertEquals(0, other.hops());
            PathResult alone = algorithms.shortestPath(f.kb(), f.a(), f.f(), 3, null, null);
            assertFalse(alone.reachable(), "F 不与任何实体相连");
        } finally {
            jdbc.update("DELETE FROM organizations WHERE id = ?", f.org());
        }
    }

    /** 合并进来的实体不在图里；回放到合并之前的时刻，它还在。 */
    @Test
    void mergedEntitiesLeaveTheGraph() {
        Fixture f = seed();
        try {
            UUID x = Uuids.nowV7();
            jdbc.update("INSERT INTO entities (id, kb_id, canonical_name, created_at) "
                    + "VALUES (?, ?, 'X', now() - interval '1 hour')", x, f.kb());
            jdbc.update("INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_id, valid_from, "
                            + "valid_from_precision, recorded_at) "
                            + "VALUES (?, ?, ?, ?, ?, '2000-01-01T00:00:00Z', 'day', now() - interval '1 hour')",
                    Uuids.nowV7(), f.kb(), x, f.link(), f.h());
            assertEquals(8, algorithms.centrality(f.kb(), "degree", 100, null, 3, null, null).nodes());
            resolution.mergeEntities(f.kb(), f.h(), f.g(), null, "test");
            Centrality after = algorithms.centrality(f.kb(), "degree", 100, null, 3, null, null);
            assertEquals(7, after.nodes(), "H 并进了 G");
            assertTrue(after.rows().stream().noneMatch(r -> r.entityId().equals(f.h())));
            // 回放：合并之前的图里它还是自己
            var before = OffsetDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(5);
            assertEquals(8, algorithms.centrality(f.kb(), "degree", 100, null, 3, null, before).nodes());
        } finally {
            jdbc.update("DELETE FROM organizations WHERE id = ?", f.org());
        }
    }

    @Test
    void degreeRanksByTotalAndKeepsDirections() {
        Fixture f = seed();
        try {
            // 直连不给了：度数按 e1..e8 手算
            jdbc.update("UPDATE facts SET invalidated_at = now() WHERE id = ?", f.direct());
            Centrality c = algorithms.centrality(f.kb(), "degree", 100, null, 3, null, null);
            assertEquals("graph", c.scope());
            assertEquals(8, c.edges());
            assertEquals(7, c.rows().size(), "七个有边的节点");
            RankRow a = c.rows().get(0);
            assertEquals(f.a(), a.entityId());
            assertEquals(4d, a.score());
            assertEquals(0, a.inDegree());
            assertEquals(4, a.outDegree());
            // B 与 D 同为 3：按入库先后
            assertEquals(List.of(f.a(), f.b(), f.d(), f.e(), f.c(), f.g(), f.h()),
                    c.rows().stream().map(RankRow::entityId).toList());
            assertEquals(2, c.rows().get(1).inDegree());
            assertEquals(3, c.rows().get(2).inDegree());
            assertEquals("A", a.node().name(), "排行行带上节点");
            assertEquals(3, algorithms.centrality(f.kb(), "degree", 3, null, 3, null, null).rows().size());
        } finally {
            jdbc.update("DELETE FROM organizations WHERE id = ?", f.org());
        }
    }

    @Test
    void pageRankFollowsTheRelationDirection() {
        Fixture f = seed();
        try {
            jdbc.update("UPDATE facts SET invalidated_at = now() WHERE id = ?", f.direct());
            Centrality c = algorithms.centrality(f.kb(), "pagerank", 100, null, 3, null, null);
            // 对照：按定义另写一遍（A→B 两条事实算两条出边；孤立的 F 不在图里）
            double[] expected = oracle(7, new int[][]{{0, 1}, {0, 1}, {1, 3}, {0, 4}, {4, 3}, {0, 2}, {2, 3}, {5, 6}},
                    0.85);
            List<UUID> order = List.of(f.a(), f.b(), f.c(), f.d(), f.e(), f.g(), f.h());
            for (RankRow row : c.rows()) {
                assertEquals(expected[order.indexOf(row.entityId())], row.score(), 1e-9, "节点 " + order.indexOf(row.entityId()));
            }
            assertEquals(f.d(), c.rows().get(0).entityId(), "D 收三条、不外流：最高");
            assertEquals(7, c.rows().size(), "孤立的 F 不在图里");
            assertEquals(1, c.rows().stream().mapToDouble(RankRow::score).sum(), 1e-9, "归一到和为 1");
        } finally {
            jdbc.update("DELETE FROM organizations WHERE id = ?", f.org());
        }
    }

    @Test
    void betweennessIsExactOnTheUndirectedGraph() {
        Fixture f = seed();
        try {
            jdbc.update("UPDATE facts SET invalidated_at = now() WHERE id = ?", f.direct());
            Centrality c = algorithms.centrality(f.kb(), "betweenness", 100, null, 3, null, null);
            // 七个节点，归一化除以 (6 × 5)。A 与 D 之间三条两跳路径各从 B、E、C 过：三者各得 2/3
            // （A–D 这一对算两次）。B–C、B–E、C–E 每一对都有经 A 与经 D 两条等长的路，各分一半：
            // A、D 各得 3（三对 × 1/2 × 两次）
            double scale = 1d / (6 * 5);
            java.util.Map<UUID, Double> want = new java.util.HashMap<>();
            want.put(f.a(), 3 * scale);
            want.put(f.d(), 3 * scale);
            want.put(f.b(), 2 * scale / 3);
            want.put(f.e(), 2 * scale / 3);
            want.put(f.c(), 2 * scale / 3);
            want.put(f.g(), 0d);
            want.put(f.h(), 0d);
            assertEquals(7, c.rows().size());
            for (RankRow row : c.rows()) {
                assertEquals(want.get(row.entityId()), row.score(), 1e-12, "节点 " + row.node().name());
            }
            // A 与 D 同分，排在最前（浮点累加的次序会让同分差出末位，不规定谁先）
            List<UUID> top = List.of(c.rows().get(0).entityId(), c.rows().get(1).entityId());
            assertTrue(top.contains(f.a()) && top.contains(f.d()), "最前两个是 A 与 D: " + top);
        } finally {
            jdbc.update("DELETE FROM organizations WHERE id = ?", f.org());
        }
    }

    /** 全图算不动就要范围：给了中心实体，在它几跳之内的子图上算，答案只关于子图。 */
    @Test
    void betweennessNeedsAScopeWhenTheWholeGraphIsTooMuchWork() {
        Fixture f = seed();
        long wasWork = algorithms.maxBetweennessWork;
        try {
            // 撤掉直连：A 的一跳就只有 B、E、C
            jdbc.update("UPDATE facts SET invalidated_at = now() WHERE id = ?", f.direct());
            // 全图 7 × 8 = 56，超；A 的一跳子图（诱导子图）4 × 4 = 16，不超
            algorithms.maxBetweennessWork = 50;
            GraphAlgorithms.Refused noScope = assertThrows(GraphAlgorithms.Refused.class,
                    () -> algorithms.centrality(f.kb(), "betweenness", 10, null, 3, null, null));
            assertEquals(GraphAlgorithms.Refusal.SCOPE_REQUIRED, noScope.refusal());

            // A 的一跳：B、E、C——它们两两之间都只有经 A 的路
            Centrality c = algorithms.centrality(f.kb(), "betweenness", 10, f.a(), 1, null, null);
            assertEquals("subgraph", c.scope());
            assertEquals(4, c.nodes());
            assertEquals(4, c.edges());
            assertEquals(f.a(), c.rows().get(0).entityId());
            assertEquals(1, c.rows().get(0).score(), 1e-12);
            assertEquals(0, c.rows().get(1).score(), 1e-12);

            algorithms.maxBetweennessWork = 0;
            GraphAlgorithms.Refused tooLarge = assertThrows(GraphAlgorithms.Refused.class,
                    () -> algorithms.centrality(f.kb(), "betweenness", 10, f.a(), 1, null, null));
            assertEquals(GraphAlgorithms.Refusal.TOO_LARGE, tooLarge.refusal());
            // 别的算法不受这道上限管
            assertEquals(7, algorithms.centrality(f.kb(), "degree", 10, null, 3, null, null).nodes());
        } finally {
            algorithms.maxBetweennessWork = wasWork;
            jdbc.update("DELETE FROM organizations WHERE id = ?", f.org());
        }
    }

    @Test
    void aTimedOutComputationIsRefused() {
        Fixture f = seed();
        long wasTimeout = algorithms.timeoutMs;
        try {
            algorithms.timeoutMs = 0;
            GraphAlgorithms.Refused refused = assertThrows(GraphAlgorithms.Refused.class,
                    () -> algorithms.shortestPath(f.kb(), f.a(), f.d(), 3, null, null));
            assertEquals(GraphAlgorithms.Refusal.TIMEOUT, refused.refusal());
        } finally {
            algorithms.timeoutMs = wasTimeout;
            jdbc.update("DELETE FROM organizations WHERE id = ?", f.org());
        }
    }

    @Test
    void busyWhenEverySlotIsTaken() {
        Fixture f = seed();
        try {
            GraphAlgorithms.SLOTS.acquireUninterruptibly(GraphAlgorithms.CONCURRENCY);
            try {
                GraphAlgorithms.Refused refused = assertThrows(GraphAlgorithms.Refused.class,
                        () -> algorithms.centrality(f.kb(), "degree", 10, null, 3, null, null));
                assertEquals(GraphAlgorithms.Refusal.BUSY, refused.refusal());
            } finally {
                GraphAlgorithms.SLOTS.release(GraphAlgorithms.CONCURRENCY);
            }
        } finally {
            jdbc.update("DELETE FROM organizations WHERE id = ?", f.org());
        }
    }

    /** 记录轴：直连今天才录入，问「昨天的记录」时它还不在账本上。 */
    @Test
    void asOfReadsTheLedgerAsItWas() {
        Fixture f = seed();
        try {
            jdbc.update("UPDATE facts SET recorded_at = now() - interval '2 days' WHERE kb_id = ? AND id <> ?",
                    f.kb(), f.direct());
            var yesterday = OffsetDateTime.now(java.time.ZoneOffset.UTC).minusDays(1);
            PathResult then = algorithms.shortestPath(f.kb(), f.a(), f.d(), 10, null, yesterday);
            assertEquals(2, then.hops());
            assertEquals(3, then.paths().size());
            PathResult today = algorithms.shortestPath(f.kb(), f.a(), f.d(), 10, null, null);
            assertEquals(1, today.hops(), "不带 as_of 是此刻的记录");
        } finally {
            jdbc.update("DELETE FROM organizations WHERE id = ?", f.org());
        }
    }

    @Test
    void selfLoopsAndAttributeFactsAreNotEdges() {
        Fixture f = seed();
        try {
            jdbc.update("UPDATE facts SET invalidated_at = now() WHERE id = ?", f.direct());
            jdbc.update("INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_id, recorded_at) "
                            + "VALUES (?, ?, ?, ?, ?, now())",
                    Uuids.nowV7(), f.kb(), f.a(), f.link(), f.a());
            jdbc.update("INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_value, recorded_at) "
                            + "VALUES (?, ?, ?, ?, '{\"value\":\"x\"}', now())",
                    Uuids.nowV7(), f.kb(), f.f(), f.link());
            jdbc.update("UPDATE facts SET invalidated_at = now() WHERE id = ?", f.edges().get(7));
            Centrality c = algorithms.centrality(f.kb(), "degree", 100, null, 3, null, null);
            assertEquals(7, c.edges(), "八条实体对实体的事实减去 G→H，自环不算");
            assertEquals(5, c.nodes(), "只有属性事实的 F 不在图里");
        } finally {
            jdbc.update("DELETE FROM organizations WHERE id = ?", f.org());
        }
    }

    /** 多跳邻域：原来钳在 2 跳、300 个节点，现在最多 5 跳，节点上限随请求。 */
    @Test
    void neighbourhoodWalksUpToFiveHops() {
        Fixture f = seed();
        try {
            UUID kb = f.kb();
            // 一条七个节点的链
            List<UUID> chain = new ArrayList<>();
            for (int i = 0; i < 7; i++) {
                UUID id = Uuids.nowV7();
                chain.add(id);
                jdbc.update("INSERT INTO entities (id, kb_id, canonical_name) VALUES (?, ?, ?)", id, kb, "N" + i);
            }
            for (int i = 1; i < chain.size(); i++) {
                jdbc.update("INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_id, recorded_at) "
                                + "VALUES (?, ?, ?, ?, ?, now())",
                        Uuids.nowV7(), kb, chain.get(i - 1), f.link(), chain.get(i));
            }
            GraphService.Neighborhood two = graphs.neighborhood(kb, chain.get(0), 2, null, null);
            assertEquals(3, two.nodes().size());
            assertEquals(2, two.hops());
            assertFalse(two.truncated());

            GraphService.Neighborhood five = graphs.neighborhood(kb, chain.get(0), 9, 1000L, null, null);
            assertEquals(6, five.nodes().size(), "钳到 5 跳：起点加五个");
            assertEquals(5, five.hops());
            assertFalse(five.truncated(), "跳数到了不是截断");

            GraphService.Neighborhood capped = graphs.neighborhood(kb, chain.get(0), 5, 3L, null, null);
            assertEquals(3, capped.nodes().size());
            assertTrue(capped.truncated(), "到节点上限时后面还有邻居");

            GraphService.Neighborhood one = graphs.neighborhood(kb, chain.get(0), 1, null, null);
            assertEquals(2, one.nodes().size());
            assertEquals(1, one.edges().size());
            assertEquals(1, one.hops());
            assertFalse(one.truncated());
            GraphService.Neighborhood wide = graphs.neighborhood(kb, chain.get(2), 5, 10_000L, null, null);
            assertEquals(7, wide.nodes().size(), "上限钳到 1000，整条链都进来");
            assertFalse(wide.truncated());
        } finally {
            jdbc.update("DELETE FROM organizations WHERE id = ?", f.org());
        }
    }

    /** 按定义写一遍 PageRank：幂迭代、阻尼、无出边的均摊——与实现无关的第二份。 */
    private static double[] oracle(int n, int[][] edges, double damping) {
        double[] rank = new double[n];
        int[] out = new int[n];
        for (int[] e : edges) {
            out[e[0]]++;
        }
        java.util.Arrays.fill(rank, 1d / n);
        for (int iteration = 0; iteration < 1000; iteration++) {
            double dangling = 0;
            for (int v = 0; v < n; v++) {
                if (out[v] == 0) {
                    dangling += rank[v];
                }
            }
            double[] next = new double[n];
            for (int[] e : edges) {
                next[e[1]] += rank[e[0]] / out[e[0]];
            }
            double delta = 0;
            for (int v = 0; v < n; v++) {
                double value = (1 - damping) / n + damping * (next[v] + dangling / n);
                delta += Math.abs(value - rank[v]);
                rank[v] = value;
            }
            if (delta < 1e-14) {
                break;
            }
        }
        double sum = 0;
        for (double r : rank) {
            sum += r;
        }
        for (int v = 0; v < n; v++) {
            rank[v] /= sum;
        }
        return rank;
    }
}
