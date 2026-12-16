package tech.seexun.jknow.store;

import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.springframework.stereotype.Service;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.store.entity.GraphNodeRow;
import tech.seexun.jknow.store.mapper.GraphMapper;
import tech.seexun.jknow.store.mapper.GraphMapper.EdgeRow;

/**
 * 图谱页的图算法：两点间的最短路径与三种中心度。只读、不动数据模型——每次请求把整库的边
 * 装进内存算，算完就扔。
 *
 * <p><b>边的口径</b>与画布上现有的路径查询（{@link GraphMapper#selectPathTouching}）相同：
 * 未撤销、在世界时间 {@code at} 成立（不给就是不过滤）、自环不要、只算断言事实。回放
 * （{@code asOf}）时两端按当时的归属折算。「现在」形态下已合并的实体不在图里，指着它的边
 * 也不进图。图里只有边的端点：没有任何实体对实体事实的实体不在其列。
 *
 * <p><b>方向</b>：路径与介数把边当无向（「A 与 B 怎么连上」不在乎是谁指向谁）；度数分入、出、
 * 合计；PageRank 沿关系的方向走——无向图上的 PageRank 收敛到与度数成正比，等于白算。
 *
 * <p><b>不缓存</b>：写路径没有统一的变更信号，缓存会读到旧图（与 SPARQL 端点同一条理由）。
 * 所以每样都设上限、超出明确拒绝：边数上限 {@link #MAX_EDGES}，单次 {@value #TIMEOUT_MS} 毫秒，
 * 全局同时 {@link #CONCURRENCY} 个。介数是 O(节点数 × 边数)，另有一道工作量上限
 * {@link #MAX_BETWEENNESS_WORK}：全图算得动就算全图，算不动必须指定中心实体、在它几跳之内的
 * 子图上算（精确，但只算得出子图内部的路径）。
 */
@Service
public class GraphAlgorithms {

    /** 全局同时跑几个整库计算。 */
    public static final int CONCURRENCY = 4;
    public static final long TIMEOUT_MS = 30_000;
    public static final long MAX_EDGES = 2_000_000;
    /** 介数全图计算的工作量上限（节点数 × 边数）。 */
    static final long MAX_BETWEENNESS_WORK = 500_000_000L;
    /** PageRank 的阻尼系数。 */
    static final double DAMPING = 0.85;
    static final double PAGE_RANK_TOLERANCE = 1e-9;
    static final int PAGE_RANK_MAX_ITERATIONS = 200;
    /** 边表一页取多少行。 */
    static final int PAGE = 10_000;

    public static final Semaphore SLOTS = new Semaphore(CONCURRENCY, true);

    /** 单次计算的超时（毫秒）。测试调小复现拒绝，生产就是 {@link #TIMEOUT_MS}。 */
    public volatile long timeoutMs = TIMEOUT_MS;
    /** 介数的工作量上限（节点数 × 边数）。测试调小复现拒绝，生产就是 {@link #MAX_BETWEENNESS_WORK}。 */
    public volatile long maxBetweennessWork = MAX_BETWEENNESS_WORK;

    /** 端点自己回的拒绝：413 / 429 / 504 不在 AppException 的固定几类里。 */
    public record Refusal(int status, String code, String message) {
        public static final Refusal BUSY = new Refusal(429, "graph_busy",
                "Too many concurrent graph computations, retry later");
        public static final Refusal TOO_LARGE = new Refusal(413, "graph_too_large",
                "The knowledge base has more than " + MAX_EDGES
                        + " current entity-to-entity facts");
        public static final Refusal SCOPE_REQUIRED = new Refusal(422, "graph_scope_required",
                "Betweenness needs `focus` on a graph this large; give the entity to centre on");
        public static final Refusal TIMEOUT = new Refusal(504, "graph_timeout",
                "Graph computation timed out");
    }

    /** 带着拒绝理由的异常。 */
    public static final class Refused extends RuntimeException {
        private final Refusal refusal;

        public Refused(Refusal refusal) {
            super(refusal.message());
            this.refusal = refusal;
        }

        public Refusal refusal() {
            return refusal;
        }
    }

    /** 路径上的一跳：顺着路径方向的两端，加上连接这两个实体的全部事实。 */
    public record Step(UUID from, UUID to, List<UUID> facts) {
    }

    /** 一条最短路径：节点序列含两端；每一跳里的事实全列出（两个实体之间可以有好几条事实）。 */
    public record Path(List<UUID> nodes, List<Step> steps) {
        public int hops() {
            return steps.size();
        }
    }

    /** 不通时 {@code reachable} 为 false、{@code paths} 为空；最短路径不止 {@code maxPaths} 条时
     *  {@code truncated} 为 true。 */
    public record PathResult(boolean reachable, int hops, List<Path> paths, boolean truncated,
                             long tookMs) {
    }

    /** 排行里的一行：分数与入度、出度（三种算法都带上，页面不用再问一次）。 */
    public record RankRow(UUID entityId, double score, long inDegree, long outDegree,
                          GraphNodeRow node) {
    }

    /** {@code scope}：{@code graph} 是全图，{@code subgraph} 是中心实体 {@code hops} 跳之内的子图。 */
    public record Centrality(String kind, String scope, int nodes, int edges, List<RankRow> rows,
                             long tookMs) {
    }

    private final GraphMapper graph;

    public GraphAlgorithms(GraphMapper graph) {
        this.graph = graph;
    }

    /** {@code from} 到 {@code to} 的最少跳数路径，最多回 {@code maxPaths} 条。 */
    public PathResult shortestPath(UUID kbId, UUID from, UUID to, int maxPaths, OffsetDateTime at,
                                   OffsetDateTime asOf) {
        long started = System.nanoTime();
        acquire();
        try {
            long deadline = started + timeoutMs * 1_000_000L;
            Loaded g = load(kbId, at, asOf, deadline);
            Integer source = g.index.get(from);
            Integer target = g.index.get(to);
            if (source == null || target == null) {
                // 至少有一端不与任何实体相连
                return new PathResult(false, 0, List.of(), false, tookMs(started));
            }
            int[] dist = distances(g, source, target, deadline);
            if (dist[target] < 0) {
                return new PathResult(false, 0, List.of(), false, tookMs(started));
            }
            // 多找一条出来才知道是不是真的被截断了
            List<Path> found = new ArrayList<>();
            walkBack(g, target, source, dist, maxPaths + 1, found, deadline);
            boolean truncated = found.size() > maxPaths;
            List<Path> paths = truncated ? List.copyOf(found.subList(0, maxPaths)) : List.copyOf(found);
            return new PathResult(true, dist[target], paths, truncated, tookMs(started));
        } finally {
            SLOTS.release();
        }
    }

    /**
     * 三种中心度：{@code degree}（入 / 出 / 合计，按合计排）、{@code pagerank}（沿关系方向）、
     * {@code betweenness}（无向，精确）。只回前 {@code limit} 名。
     */
    public Centrality centrality(UUID kbId, String kind, int limit, UUID focus, int hops,
                                 OffsetDateTime at, OffsetDateTime asOf) {
        long started = System.nanoTime();
        acquire();
        try {
            long deadline = started + timeoutMs * 1_000_000L;
            Loaded g = load(kbId, at, asOf, deadline);
            String scope = "graph";
            if ("betweenness".equals(kind) && tooMuchWork(g)) {
                Integer centre = focus == null ? null : g.index.get(focus);
                if (centre == null) {
                    throw new Refused(Refusal.SCOPE_REQUIRED);
                }
                g = around(g, centre, hops, deadline);
                scope = "subgraph";
                if (tooMuchWork(g)) {
                    throw new Refused(Refusal.TOO_LARGE);
                }
            }
            double[] score = switch (kind) {
                case "degree" -> null;
                case "pagerank" -> pageRank(g, deadline);
                case "betweenness" -> betweenness(g, deadline);
                default -> throw AppException.invalid("graph_unknown_kind",
                        "`kind` must be degree, pagerank or betweenness");
            };
            return new Centrality(kind, scope, g.size(), g.edgeCount(), top(g, score, limit, kbId, asOf),
                    tookMs(started));
        } finally {
            SLOTS.release();
        }
    }

    private static void acquire() {
        if (!SLOTS.tryAcquire()) {
            throw new Refused(Refusal.BUSY);
        }
    }

    /** 按分数取前 {@code limit} 名，同分按下标（= 入库先后），带上节点行。 */
    private List<RankRow> top(Loaded g, double[] score, int limit, UUID kbId, OffsetDateTime asOf) {
        int n = g.size();
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> {
            int byScore = Double.compare(value(score, g, b), value(score, g, a));
            return byScore != 0 ? byScore : Integer.compare(a, b);
        });
        int rows = Math.min(limit, n);
        List<UUID> ids = new ArrayList<>(rows);
        for (int i = 0; i < rows; i++) {
            ids.add(g.nodes.get(order[i]));
        }
        Map<UUID, GraphNodeRow> nodes = new HashMap<>();
        if (!ids.isEmpty()) {
            for (GraphNodeRow row : asOf == null
                    ? graph.selectNodesByIds(kbId, ids) : graph.selectNodesByIdsAsOf(kbId, ids, asOf)) {
                nodes.put(row.id(), row);
            }
        }
        List<RankRow> out = new ArrayList<>(rows);
        for (int i = 0; i < rows; i++) {
            int v = order[i];
            out.add(new RankRow(g.nodes.get(v), value(score, g, v), g.inDegree[v], g.outDegree[v],
                    nodes.get(g.nodes.get(v))));
        }
        return List.copyOf(out);
    }

    /** 度数按合计排；其余按各自的分数。 */
    private static double value(double[] score, Loaded g, int v) {
        return score == null ? g.inDegree[v] + g.outDegree[v] : score[v];
    }

    // =====================================================================
    // 装载
    // =====================================================================

    /** 装好的图：节点下标、无向邻接（路径与介数用）、两端与每条边的度数（PageRank 与排行用）。 */
    static final class Loaded {
        final List<UUID> nodes = new ArrayList<>();
        final Map<UUID, Integer> index = new HashMap<>();
        int[] subject = new int[64];
        int[] object = new int[64];
        /** 事实 id 的两半，每条边占两位。 */
        long[] fact = new long[128];
        int edgeCount;
        int[] inDegree = new int[64];
        int[] outDegree = new int[64];
        int[] adjStart;
        int[] adjNode;
        int[] adjEdge;

        int size() {
            return nodes.size();
        }

        int edgeCount() {
            return edgeCount;
        }

        UUID factId(int edge) {
            return new UUID(fact[2 * edge], fact[2 * edge + 1]);
        }

        void grow() {
            subject = Arrays.copyOf(subject, subject.length * 2);
            object = Arrays.copyOf(object, object.length * 2);
            fact = Arrays.copyOf(fact, fact.length * 2);
        }

        void addEdge(int s, int o, UUID factId) {
            if (2 * edgeCount + 1 >= fact.length) {
                grow();
            }
            subject[edgeCount] = s;
            object[edgeCount] = o;
            fact[2 * edgeCount] = factId.getMostSignificantBits();
            fact[2 * edgeCount + 1] = factId.getLeastSignificantBits();
            edgeCount++;
            outDegree[s]++;
            inDegree[o]++;
        }

        int intern(UUID id) {
            Integer at = index.get(id);
            if (at != null) {
                return at;
            }
            int next = nodes.size();
            nodes.add(id);
            index.put(id, next);
            if (next >= inDegree.length) {
                inDegree = Arrays.copyOf(inDegree, inDegree.length * 2);
                outDegree = Arrays.copyOf(outDegree, outDegree.length * 2);
            }
            return next;
        }

        /** 无向邻接：每个端点一条，按事实 id 的先后填。 */
        void adjacency() {
            int n = size();
            int m = edgeCount;
            int[] start = new int[n + 1];
            for (int e = 0; e < m; e++) {
                start[subject[e] + 1]++;
                start[object[e] + 1]++;
            }
            for (int v = 0; v < n; v++) {
                start[v + 1] += start[v];
            }
            int[] node = new int[2 * m];
            int[] edge = new int[2 * m];
            int[] cursor = Arrays.copyOf(start, n + 1);
            for (int e = 0; e < m; e++) {
                node[cursor[subject[e]]] = object[e];
                edge[cursor[subject[e]]++] = e;
                node[cursor[object[e]]] = subject[e];
                edge[cursor[object[e]]++] = e;
            }
            adjStart = start;
            adjNode = node;
            adjEdge = edge;
            inDegree = Arrays.copyOf(inDegree, n);
            outDegree = Arrays.copyOf(outDegree, n);
        }
    }

    private Loaded load(UUID kbId, OffsetDateTime at, OffsetDateTime asOf, long deadline) {
        Loaded g = new Loaded();
        UUID after = null;
        List<EdgeRow> page;
        while (!(page = asOf == null
                ? graph.selectEdgePage(kbId, after, at, PAGE)
                : graph.selectEdgePageAsOf(kbId, after, at, asOf, PAGE)).isEmpty()) {
            for (EdgeRow row : page) {
                if (g.edgeCount >= MAX_EDGES) {
                    throw new Refused(Refusal.TOO_LARGE);
                }
                int s = g.intern(row.subjectId());
                int o = g.intern(row.objectId());
                if (s != o) {
                    g.addEdge(s, o, row.factId());
                }
            }
            after = page.get(page.size() - 1).factId();
            check(deadline);
        }
        g.adjacency();
        return g;
    }

    private boolean tooMuchWork(Loaded g) {
        return (long) g.size() * g.edgeCount() > maxBetweennessWork;
    }

    /** {@code centre} 在 {@code hops} 跳之内的节点集，与两端都落在里面的边——压成一张新的小图。 */
    private static Loaded around(Loaded g, int centre, int hops, long deadline) {
        boolean[] inside = new boolean[g.size()];
        Deque<int[]> queue = new ArrayDeque<>();
        inside[centre] = true;
        queue.add(new int[]{centre, 0});
        while (!queue.isEmpty()) {
            int[] head = queue.poll();
            if (head[1] < hops) {
                for (int i = g.adjStart[head[0]]; i < g.adjStart[head[0] + 1]; i++) {
                    int u = g.adjNode[i];
                    if (!inside[u]) {
                        inside[u] = true;
                        queue.add(new int[]{u, head[1] + 1});
                    }
                }
            }
            check(deadline);
        }
        Loaded sub = new Loaded();
        for (int v = 0; v < g.size(); v++) {
            if (inside[v]) {
                sub.intern(g.nodes.get(v));
            }
        }
        for (int e = 0; e < g.edgeCount(); e++) {
            if (inside[g.subject[e]] && inside[g.object[e]]) {
                sub.addEdge(sub.index.get(g.nodes.get(g.subject[e])),
                        sub.index.get(g.nodes.get(g.object[e])), g.factId(e));
            }
        }
        sub.adjacency();
        return sub;
    }

    // =====================================================================
    // 最短路径
    // =====================================================================

    /** 从 {@code source} 出发的跳数表（广度优先）；走到 {@code target} 就停——比它近的节点都已经定型。 */
    private static int[] distances(Loaded g, int source, int target, long deadline) {
        int[] dist = new int[g.size()];
        Arrays.fill(dist, -1);
        int[] queue = new int[g.size()];
        int head = 0;
        int tail = 0;
        dist[source] = 0;
        queue[tail++] = source;
        while (head < tail) {
            int v = queue[head++];
            if (v == target) {
                break;
            }
            for (int i = g.adjStart[v]; i < g.adjStart[v + 1]; i++) {
                int u = g.adjNode[i];
                if (dist[u] < 0) {
                    dist[u] = dist[v] + 1;
                    queue[tail++] = u;
                }
            }
            if ((head & 1023) == 0) {
                check(deadline);
            }
        }
        return dist;
    }

    /** 从终点往回走：每一步只走「比当前近一跳」的邻居。同一个前驱只列一次，它到当前节点的几条事实并成一跳。 */
    private static void walkBack(Loaded g, int v, int source, int[] dist, int cap, List<Path> found,
                                 long deadline) {
        if (found.size() >= cap) {
            return;
        }
        if (v == source) {
            found.add(new Path(List.of(g.nodes.get(source)), List.of()));
            return;
        }
        int want = dist[v] - 1;
        // 前驱按事实 id 的先后列（邻接就是按它填的），同一个节点只出现一次
        Map<Integer, List<Integer>> factsBy = new LinkedHashMap<>();
        for (int i = g.adjStart[v]; i < g.adjStart[v + 1]; i++) {
            int u = g.adjNode[i];
            if (dist[u] == want) {
                factsBy.computeIfAbsent(u, k -> new ArrayList<>()).add(g.adjEdge[i]);
            }
        }
        for (Map.Entry<Integer, List<Integer>> pred : factsBy.entrySet()) {
            check(deadline);
            int u = pred.getKey();
            List<UUID> facts = new ArrayList<>(pred.getValue().size());
            for (int edge : pred.getValue()) {
                facts.add(g.factId(edge));
            }
            int before = found.size();
            walkBack(g, u, source, dist, cap, found, deadline);
            // 这一步接在刚找出来的每一条路径后面
            for (int p = before; p < found.size(); p++) {
                Path path = found.get(p);
                List<UUID> nodes = new ArrayList<>(path.nodes());
                nodes.add(g.nodes.get(v));
                List<Step> steps = new ArrayList<>(path.steps());
                steps.add(new Step(g.nodes.get(u), g.nodes.get(v), List.copyOf(facts)));
                found.set(p, new Path(List.copyOf(nodes), List.copyOf(steps)));
            }
        }
    }

    // =====================================================================
    // 中心度
    // =====================================================================

    /** 幂迭代，沿关系的方向走；没有出边的节点把它那一份均摊给所有节点。结果归一到和为 1。 */
    private static double[] pageRank(Loaded g, long deadline) {
        int n = g.size();
        int m = g.edgeCount();
        int[] start = new int[n + 1];
        for (int e = 0; e < m; e++) {
            start[g.subject[e] + 1]++;
        }
        for (int v = 0; v < n; v++) {
            start[v + 1] += start[v];
        }
        int[] target = new int[m];
        int[] cursor = Arrays.copyOf(start, n + 1);
        for (int e = 0; e < m; e++) {
            target[cursor[g.subject[e]]++] = g.object[e];
        }
        double[] rank = new double[n];
        Arrays.fill(rank, 1d / n);
        double[] next = new double[n];
        for (int iteration = 0; iteration < PAGE_RANK_MAX_ITERATIONS; iteration++) {
            double dangling = 0;
            for (int v = 0; v < n; v++) {
                if (start[v] == start[v + 1]) {
                    dangling += rank[v];
                }
            }
            Arrays.fill(next, 0d);
            for (int v = 0; v < n; v++) {
                int out = start[v + 1] - start[v];
                if (out > 0) {
                    double share = rank[v] / out;
                    for (int i = start[v]; i < start[v + 1]; i++) {
                        next[target[i]] += share;
                    }
                }
            }
            double delta = 0;
            for (int v = 0; v < n; v++) {
                double value = (1 - DAMPING) / n + DAMPING * (next[v] + dangling / n);
                delta += Math.abs(value - rank[v]);
                rank[v] = value;
            }
            check(deadline);
            if (delta < PAGE_RANK_TOLERANCE) {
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

    /**
     * 精确的介数（Brandes，无权、无向）：每个节点当一次源做广度优先，回程里累加依赖。
     * 归一到 {@code 1 / ((n-1)(n-2))}：回程是对所有源累加的，无向图里每一对点算了两次
     * （三节点链的中间点因此恰好是 1）。两个实体之间的几条事实算一条边（{@code seen} 去重）。
     * 前驱表用三个整数组而不是对象列表——每跑一个源只重置走过的节点。
     */
    private static double[] betweenness(Loaded g, long deadline) {
        int n = g.size();
        double[] score = new double[n];
        int[] dist = new int[n];
        int[] queue = new int[n];
        int[] seen = new int[n];
        long[] sigma = new long[n];
        double[] delta = new double[n];
        int[] predHead = new int[n];
        // 每个源跑一遍，前驱项至多是邻接项那么多
        int[] predNode = new int[2 * g.edgeCount()];
        int[] predNext = new int[2 * g.edgeCount()];
        long steps = 0;
        // seen 的印章：每扫一个节点的邻接换一个值，只用来认出同一对节点的并行的几条事实
        int stamp = 0;
        for (int s = 0; s < n; s++) {
            int tail = 0;
            int entries = 0;
            dist[s] = 0;
            sigma[s] = 1;
            predHead[s] = -1;
            queue[tail++] = s;
            for (int head = 0; head < tail; head++) {
                int v = queue[head];
                stamp++;
                for (int i = g.adjStart[v]; i < g.adjStart[v + 1]; i++) {
                    int u = g.adjNode[i];
                    if (seen[u] == stamp) {
                        continue;
                    }
                    seen[u] = stamp;
                    if (sigma[u] == 0) {
                        dist[u] = dist[v] + 1;
                        predHead[u] = -1;
                        queue[tail++] = u;
                    }
                    // 只有恰好近一跳的才是前驱：更早就走到过的节点（更近）不算
                    if (dist[u] == dist[v] + 1) {
                        sigma[u] += sigma[v];
                        predNode[entries] = v;
                        predNext[entries] = predHead[u];
                        predHead[u] = entries;
                        entries++;
                    }
                }
                if ((++steps & 4095) == 0) {
                    check(deadline);
                }
            }
            // 回程：按出队的反序累加依赖；走过的节点在这里顺手复位
            for (int head = tail - 1; head >= 0; head--) {
                int w = queue[head];
                for (int p = predHead[w]; p >= 0; p = predNext[p]) {
                    int v = predNode[p];
                    delta[v] += (double) sigma[v] / sigma[w] * (1 + delta[w]);
                }
                if (w != s) {
                    score[w] += delta[w];
                }
                delta[w] = 0;
                sigma[w] = 0;
            }
        }
        double scale = n > 2 ? 1d / ((long) (n - 1) * (n - 2)) : 1d;
        for (int v = 0; v < n; v++) {
            score[v] *= scale;
        }
        return score;
    }

    // =====================================================================

    private static void check(long deadline) {
        if (System.nanoTime() > deadline) {
            throw new Refused(Refusal.TIMEOUT);
        }
    }

    private static long tookMs(long started) {
        return (System.nanoTime() - started) / 1_000_000L;
    }
}
