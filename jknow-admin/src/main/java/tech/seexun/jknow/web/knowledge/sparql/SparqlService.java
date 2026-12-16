package tech.seexun.jknow.web.knowledge.sparql;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.apache.jena.graph.Graph;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.graph.Triple;
import org.apache.jena.graph.impl.WrappedGraph;
import org.apache.jena.query.Dataset;
import org.apache.jena.query.Query;
import org.apache.jena.query.QueryCancelledException;
import org.apache.jena.query.QueryExecution;
import org.apache.jena.query.QueryException;
import org.apache.jena.query.QuerySolution;
import org.apache.jena.query.QueryFactory;
import org.apache.jena.query.ResultSet;
import org.apache.jena.query.ResultSetFormatter;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.riot.system.StreamRDF;
import org.apache.jena.sparql.core.DatasetGraphMap;
import org.apache.jena.sparql.core.DatasetImpl;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sparql.core.Var;
import org.apache.jena.sparql.engine.binding.Binding;
import org.apache.jena.sparql.engine.binding.BindingBuilder;
import org.apache.jena.sparql.resultset.ResultsFormat;
import org.apache.jena.sparql.syntax.Element;
import org.apache.jena.sparql.syntax.ElementService;
import org.apache.jena.sparql.syntax.ElementSubQuery;
import org.apache.jena.sparql.syntax.ElementVisitorBase;
import org.apache.jena.sparql.syntax.ElementWalker;
import org.apache.jena.util.iterator.ExtendedIterator;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.store.ExportStore;
import tech.seexun.jknow.store.ExportStore.ExportClass;
import tech.seexun.jknow.store.ExportStore.ExportEntity;
import tech.seexun.jknow.store.ExportStore.ExportRelation;
import tech.seexun.jknow.store.GraphSnapshotStore;
import tech.seexun.jknow.store.GraphSnapshotStore.Edge;
import tech.seexun.jknow.store.GraphSnapshotStore.GraphRef;
import tech.seexun.jknow.web.knowledge.export.Names;
import tech.seexun.jknow.web.knowledge.export.RdfEmitter;

/**
 * SPARQL 端点的执行面（协议在 SparqlController）：每次查询把一座库装进内存数据集，用项目
 * 已带的 Jena 执行。原系统把 SPARQL 端点列为计划项、没做。
 *
 * <p><b>内存快照，不缓存</b>：写路径没有统一的变更信号，缓存会让查询读到旧数据。代价是每次
 * 查询重装一遍，所以设规模上限（{@link #MAX_SNAPSHOT}），超出明确拒绝，而不是慢慢拖死。
 *
 * <p><b>图里有什么</b>——与导出同一套 {@link Names} / RdfLiterals，照着导出文件写的查询在这里
 * 直接能跑：
 * <ul>
 *   <li>默认图 = 本体 + 实体（rdf:type、rdfs:label）+ 身份声明 + 现行断言事实。「现行」与导出文件里
 *       那条边同一个判据（未撤销，且按读出来的区间现在成立），都写在 {@link RdfEmitter}；</li>
 *   <li>命名图 {@code …:graph:derived} = 未撤销的派生事实；</li>
 *   <li>来源图 {@code …:graph:source:{来源 id}} / 导入图 {@code …:graph:import:{导入 id}} = 现行断言事实
 *       按出处分（证据出自哪个来源、哪次导入写的；一条事实进几张图就存几份），每张图里给自己一条
 *       rdfs:label。与 TriG 导出里的 GRAPH 块同一份内容。</li>
 * </ul>
 *
 * <p><b>护栏</b>：只收 SELECT / ASK / CONSTRUCT / DESCRIBE；禁 SERVICE（连子查询里的也算，防外联）
 * 与 FROM / FROM NAMED；超时 {@value #TIMEOUT_MS} 毫秒；读取预算 {@value #MAX_SCANS} 条匹配（防
 * 要攒齐的查询把堆吃光，见 {@link #MAX_SCANS}）；SELECT 最多 {@value #MAX_ROWS} 行、
 * CONSTRUCT / DESCRIBE 最多 {@value #MAX_TRIPLES} 条，超出截断并标记；全局同时
 * {@value #CONCURRENCY} 个。
 */
@Service
public class SparqlService {

    /** 全局同时跑几个：每个查询都把一座库装进内存，这个数护的是堆。 */
    public static final int CONCURRENCY = 4;
    /** 超时（毫秒）：到点掐掉。 */
    public static final long TIMEOUT_MS = 30_000;
    /** SELECT 最多回这么多行。 */
    public static final int MAX_ROWS = 10_000;
    /** CONSTRUCT / DESCRIBE 最多回这么多条。 */
    public static final int MAX_TRIPLES = 50_000;
    /** 规模估计超过这个数不装：装得下也是每次查询数秒。 */
    public static final long MAX_SNAPSHOT = 2_000_000;
    /** 一次查询最多从图里读出多少条匹配（查询里所有环节合计）。
     *
     *  <p>ORDER BY、聚合、DISTINCT、CONSTRUCT 这类查询要先把结果攒齐才出得了第一行，攒多少取决于
     *  查询自己：一条笛卡尔积就能把堆吃光，而 {@link #TIMEOUT_MS} 的超时拦不住——超时是在两条
     *  解之间查的，攒的过程中它一直有机会查，可那时堆已经没了（探针实测：600 条三元组的库上，
     *  带ORDER BY 的三表叉积 1.6 秒 OOM，时限 30 秒根本没到）。
     *
     *  <p>预算定得比最大的图整表扫一遍（上限 {@value #MAX_SNAPSHOT} 条现行三元组）还多，所以
     *  合法的单表扫描碰不到；实测每条解约 50 字节，攒到这个数也就一两百 MB，与对最大图做一次
     *  合法的排序同量级。多表连接在大库上撞上它是预期行为：拒绝里明说，加条件缩小范围。 */
    static final long MAX_SCANS = 3_000_000;

    /** 同时在跑的查询。包内可见：测试把四个位置占满复现「忙」。 */
    static final Semaphore SLOTS = new Semaphore(CONCURRENCY, true);

    /** 规模上限。包内可见：测试调小复现拒绝，生产就是 {@link #MAX_SNAPSHOT}。 */
    long maxSnapshot = MAX_SNAPSHOT;

    /** 读取预算。包内可见：测试调小复现拒绝，生产就是 {@link #MAX_SCANS}。 */
    long maxScans = MAX_SCANS;

    public enum Kind {
        SELECT, ASK, CONSTRUCT, DESCRIBE
    }

    /** 结果格式与它登记的媒体类型（SPARQL 1.1 协议）。 */
    public enum Format {
        RESULTS_JSON("application/sparql-results+json; charset=utf-8"),
        RESULTS_CSV("application/sparql-results+csv; charset=utf-8"),
        RESULTS_TSV("text/tab-separated-values; charset=utf-8"),
        RESULTS_XML("application/sparql-results+xml; charset=utf-8"),
        TURTLE("text/turtle; charset=utf-8"),
        JSONLD("application/ld+json; charset=utf-8"),
        NTRIPLES("application/n-triples; charset=utf-8"),
        RDFXML("application/rdf+xml; charset=utf-8");

        public final String contentType;

        Format(String contentType) {
            this.contentType = contentType;
        }
    }

    /** 一次查询的答复：序列化好的正文，加上响应头与审计要的几样。 */
    public record Answer(Kind kind, Format format, byte[] body, boolean truncated, long count,
                         long tookMs) {
    }

    /** 端点自己回的拒绝：协议要的 400 / 406 / 413 / 429 / 504 不在 AppException 的固定几类里。 */
    public record Refusal(int status, String code, String message) {
        public static final Refusal BUSY = new Refusal(429, "sparql_busy",
                "Too many concurrent queries, retry later");
        public static final Refusal MISSING_QUERY = new Refusal(400, "sparql_missing_query",
                "Missing `query`");
        public static final Refusal GRAPH_PARAM = new Refusal(400, "sparql_graph_param",
                "default-graph-uri / named-graph-uri are not supported; use GRAPH in the query");
        public static final Refusal BAD_ACCEPT = new Refusal(400, "sparql_bad_accept",
                "Unparseable Accept header");
        public static final Refusal MEDIA_TYPE = new Refusal(415, "sparql_media_type",
                "POST application/sparql-query, or a form with query=");
        public static final Refusal SYNTAX = new Refusal(400, "sparql_syntax",
                "Malformed SPARQL query");
        public static final Refusal QUERY_TYPE = new Refusal(400, "sparql_query_type",
                "Only SELECT, ASK, CONSTRUCT and DESCRIBE queries are supported");
        public static final Refusal DATASET_CLAUSE = new Refusal(400, "sparql_dataset_clause",
                "FROM / FROM NAMED are not supported; use GRAPH in the WHERE clause");
        public static final Refusal QUAD_TEMPLATE = new Refusal(400, "sparql_quad_template",
                "CONSTRUCT templates with GRAPH are not supported; ask for the named graph"
                        + " with GRAPH in the WHERE clause");
        public static final Refusal SERVICE = new Refusal(400, "sparql_service_disabled",
                "SERVICE is disabled");
        public static final Refusal NOT_ACCEPTABLE = new Refusal(406, "sparql_not_acceptable",
                "None of the requested media types is supported for this query kind");
        public static final Refusal TOO_LARGE = new Refusal(413, "graph_too_large",
                "The knowledge base has more than " + MAX_SNAPSHOT + " current triples");
        public static final Refusal SCAN_LIMIT = new Refusal(413, "sparql_scan_limit",
                "The query reads more than " + MAX_SCANS + " triples; narrow it down");
        public static final Refusal TIMEOUT = new Refusal(504, "sparql_timeout",
                "Query timed out");
    }

    /** 带着拒绝理由与补充细节的异常。 */
    public static final class Refused extends RuntimeException {
        private final Refusal refusal;
        private final String detail;

        public Refused(Refusal refusal, String detail) {
            super(refusal.message() + (detail == null ? "" : ": " + detail));
            this.refusal = refusal;
            this.detail = detail;
        }

        public Refusal refusal() {
            return refusal;
        }

        public String detail() {
            return detail;
        }
    }

    private final DataSource dataSource;
    private final ObjectMapper mapper;

    public SparqlService(DataSource dataSource, ObjectMapper mapper) {
        this.dataSource = dataSource;
        this.mapper = mapper;
    }

    public Answer query(UUID kbId, String text, List<MediaType> accept) {
        return query(kbId, text, accept, TIMEOUT_MS);
    }

    /** 时限可覆盖的同一个入口（测试把时限压到毫秒级复现超时）。 */
    Answer query(UUID kbId, String text, List<MediaType> accept, long timeoutMs) {
        if (!SLOTS.tryAcquire()) {
            throw new Refused(Refusal.BUSY, null);
        }
        long started = System.nanoTime();
        try {
            Query query = parse(text);
            Kind kind = kindOf(query);
            Format format = negotiate(kind, accept);
            Dataset snapshot = snapshot(kbId);
            Answer answer = execute(query, kind, format, snapshot, timeoutMs);
            return new Answer(kind, format, answer.body(), answer.truncated(), answer.count(),
                    (System.nanoTime() - started) / 1_000_000);
        } finally {
            SLOTS.release();
        }
    }

    /** 快照里的一张命名图：{@code kind} 是 derived（派生）、source（来源图）或 import（导入图）。 */
    public record GraphInfo(String iri, String label, String kind) {
    }

    /**
     * 这座库的快照里有哪些命名图（查询页的「图」下拉用）：有派生事实时的派生图，加上有未撤销
     * 断言事实的来源图 / 导入图。「现在成立」要等装进快照才知道，这里只保证图里有东西可放。
     */
    public List<GraphInfo> graphs(UUID kbId) {
        Names names = Names.of(kbId, null);
        List<GraphInfo> out = new ArrayList<>();
        try (Connection conn = dataSource.getConnection()) {
            try (java.sql.PreparedStatement ps = conn.prepareStatement(
                    "SELECT EXISTS (SELECT 1 FROM derived_facts WHERE kb_id = ? "
                            + "AND invalidated_at IS NULL)")) {
                ps.setObject(1, kbId);
                try (java.sql.ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    if (rs.getBoolean(1)) {
                        out.add(new GraphInfo(names.derivedGraph(), null, "derived"));
                    }
                }
            }
            for (GraphSnapshotStore.NamedGraph g : GraphSnapshotStore.graphs(conn, kbId)) {
                out.add(new GraphInfo("source".equals(g.kind())
                        ? names.sourceGraph(g.ref().id()) : names.importGraph(g.ref().id()),
                        g.ref().name(), g.kind()));
            }
            return out;
        } catch (SQLException e) {
            throw AppException.db("sparql graphs: " + e.getMessage(), e);
        }
    }

    // =====================================================================
    // 解析与语法层的闸
    // =====================================================================

    /** 解析 + 三道语法层的闸：FROM 子句与 GRAPH 模板、SERVICE（连子查询里的也算）。查询种类不用另设闸：
     *  Jena 的查询解析器只认 SELECT / ASK / CONSTRUCT / DESCRIBE，更新语句在语法层就被拒。 */
    static Query parse(String text) {
        Query query;
        try {
            query = QueryFactory.create(text);
        } catch (QueryException e) {
            throw new Refused(Refusal.SYNTAX, whereItStopped(e.getMessage()));
        }
        if (!query.getGraphURIs().isEmpty() || !query.getNamedGraphURIs().isEmpty()) {
            // 数据集由端点定（默认图 + 派生图 + 来源图 / 导入图），不按查询改：要哪张图在 WHERE 里写 GRAPH
            throw new Refused(Refusal.DATASET_CLAUSE, null);
        }
        if (query.isConstructQuad()) {
            // 三元组的结果格式装不下四元组，与其悄悄丢掉图名不如说清楚
            throw new Refused(Refusal.QUAD_TEMPLATE, null);
        }
        // DESCRIBE 可以不带 WHERE：没有模式就没有子句可查
        if (query.getQueryPattern() != null) {
            checkNoService(query.getQueryPattern());
        }
        return query;
    }

    /** 解析器的原话只留「在哪一行哪一列遇到了什么」。它后面跟着的「Was expecting one of:」是一长串候选记号
     *  （动辄几十行），对写查询的人没有用，到了页面上更是一片红字。 */
    static String whereItStopped(String parserMessage) {
        int cut = parserMessage.indexOf("Was expecting");
        return (cut < 0 ? parserMessage : parserMessage.substring(0, cut)).strip();
    }

    static Kind kindOf(Query query) {
        if (query.isSelectType()) {
            return Kind.SELECT;
        }
        if (query.isAskType()) {
            return Kind.ASK;
        }
        if (query.isConstructType()) {
            return Kind.CONSTRUCT;
        }
        if (query.isDescribeType()) {
            return Kind.DESCRIBE;
        }
        // 现在走不到：Jena 的解析器只产出上面四种。留着是防它以后加新种类——新种类得先过这里再放行
        throw new Refused(Refusal.QUERY_TYPE, null);
    }

    private static void checkNoService(Element pattern) {
        ElementWalker.walk(pattern, new ElementVisitorBase() {
            @Override
            public void visit(ElementService e) {
                throw new Refused(Refusal.SERVICE, null);
            }

            @Override
            public void visit(ElementSubQuery e) {
                checkNoService(e.getQuery().getQueryPattern());
            }
        });
    }

    // =====================================================================
    // 内容协商
    // =====================================================================

    /** 按 Accept 里写的先后挑第一个支持的（不看 q 值：协议允许服务端按自己的偏好挑）；一个都
     *  不支持回 406。没带 Accept 用这类查询的默认格式。通配只落到默认格式，别的要写全名。 */
    static Format negotiate(Kind kind, List<MediaType> accept) {
        if (accept.isEmpty()) {
            return kind == Kind.CONSTRUCT || kind == Kind.DESCRIBE
                    ? Format.TURTLE : Format.RESULTS_JSON;
        }
        for (MediaType type : accept) {
            Format hit = supports(kind, type);
            if (hit != null) {
                return hit;
            }
        }
        throw new Refused(Refusal.NOT_ACCEPTABLE, accept.toString());
    }

    private static Format supports(Kind kind, MediaType type) {
        boolean results = kind == Kind.SELECT || kind == Kind.ASK;
        String main = type.getType();
        String sub = type.getSubtype();
        if ("*".equals(main)) {
            return results ? Format.RESULTS_JSON : Format.TURTLE;
        }
        if ("*".equals(sub)) {
            // 只说大类：application/* 在结果里是 JSON、在 RDF 里是 JSON-LD；text/* 对得上 TSV 与 Turtle
            if (results) {
                return kind == Kind.SELECT && "text".equals(main) ? Format.RESULTS_TSV
                        : "application".equals(main) ? Format.RESULTS_JSON : null;
            }
            return "text".equals(main) ? Format.TURTLE
                    : "application".equals(main) ? Format.JSONLD : null;
        }
        if (results) {
            // ASK 只有 JSON / XML 两种登记的结果格式（CSV / TSV 只为 SELECT 定义）
            if ("application".equals(main)) {
                if ("sparql-results+json".equals(sub)) {
                    return Format.RESULTS_JSON;
                }
                if ("sparql-results+xml".equals(sub)) {
                    return Format.RESULTS_XML;
                }
                if (kind == Kind.SELECT && "sparql-results+csv".equals(sub)) {
                    return Format.RESULTS_CSV;
                }
            }
            if (kind == Kind.SELECT && "text".equals(main) && "tab-separated-values".equals(sub)) {
                return Format.RESULTS_TSV;
            }
            return null;
        }
        if ("text".equals(main) && "turtle".equals(sub)) {
            return Format.TURTLE;
        }
        if ("application".equals(main)) {
            return switch (sub) {
                case "ld+json" -> Format.JSONLD;
                case "n-triples" -> Format.NTRIPLES;
                case "rdf+xml" -> Format.RDFXML;
                default -> null;
            };
        }
        return null;
    }

    // =====================================================================
    // 装快照
    // =====================================================================

    /** 一条只读 REPEATABLE READ 连接上装完整个图；装完就还连接，查询在内存里跑。 */
    private Dataset snapshot(UUID kbId) {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                st.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY");
            }
            if (GraphSnapshotStore.estimate(conn, kbId) > maxSnapshot) {
                throw new Refused(Refusal.TOO_LARGE, null);
            }
            Dataset snapshot = load(conn, kbId);
            conn.rollback();
            return snapshot;
        } catch (SQLException e) {
            throw AppException.db("sparql snapshot: " + e.getMessage(), e);
        }
    }

    /** 顺序同导出：词汇表 → 实体 → 身份声明 → 现行断言事实 → 现行派生（命名图）。整个图用同一个 now。 */
    private Dataset load(Connection conn, UUID kbId) throws SQLException {
        Names names = Names.of(kbId, null).entityIris(ExportStore.entityIris(conn, kbId));
        List<ExportClass> classes = ExportStore.classes(conn, kbId);
        List<ExportRelation> relations = ExportStore.relations(conn, kbId);
        RdfEmitter.Vocabulary vocab = RdfEmitter.vocabulary(names, classes, relations);
        // 数读量的内存数据集：装的时候不记，装完 seal() 之后每读出一条都过预算
        CountingDataset counted = new CountingDataset(new ScanBudget(maxScans));
        Dataset snapshot = DatasetImpl.wrap(counted);
        RdfEmitter plain = RdfEmitter.into(new IntoGraph(snapshot.getDefaultModel().getGraph()));
        for (ExportClass c : classes) {
            plain.emitClass(vocab, c);
        }
        for (ExportRelation r : relations) {
            plain.emitRelation(vocab, r);
        }

        UUID after = null;
        List<ExportEntity> entities;
        while (!(entities = ExportStore.entitiesPage(conn, kbId, after)).isEmpty()) {
            after = entities.get(entities.size() - 1).id();
            for (ExportEntity e : entities) {
                plain.emitEntity(names, vocab, e);
            }
        }
        // 身份声明（别名、未撤销的合并）与导出同一份 owl:sameAs；别名上不复制事实，查别名的东西自己走
        RdfEmitter.emitIdentities(plain, conn, kbId, names);

        // 「现在」取数据库时钟，不取应用时钟：attested_from 是数据库的 now() 写的，两个钟差几百毫秒
        // 是常事，拿应用时钟去比，刚落库的事实会有一瞬间「还没开始成立」。只读事务里 now() 是事务
        // 开始那一刻，看得见的事务都提交在它之前
        OffsetDateTime now = GraphSnapshotStore.now(conn);
        // 来源图 / 导入图：现行断言事实按出处分（一条事实进几张图就存几份），与 TriG 导出同一份。
        // 手工写入的、上传文档抽出来的事实没有这两样出处，只在默认图里。
        // 游标每段是自己的：实体那一段读到头了，事实要从头来（接着实体的游标读，比最新实体先写入的
        // 事实——先导数据、后导实体的库都这样——在快照里整个不见，导出却是全的）
        after = null;
        Map<String, NamedPart> parts = new LinkedHashMap<>();
        List<Edge> page;
        while (!(page = GraphSnapshotStore.factsPage(conn, kbId, after)).isEmpty()) {
            after = page.get(page.size() - 1).id();
            for (Edge e : page) {
                plain.emitCurrentTriple(names, vocab, e, now);
                for (GraphRef s : e.sources()) {
                    parts.computeIfAbsent(names.sourceGraph(s.id()), n -> new NamedPart(n, s.name()))
                            .emitter.emitCurrentTriple(names, vocab, e, now);
                }
                if (e.imported() != null) {
                    parts.computeIfAbsent(names.importGraph(e.imported().id()),
                            n -> new NamedPart(n, e.imported().name()))
                            .emitter.emitCurrentTriple(names, vocab, e, now);
                }
            }
        }
        for (NamedPart part : parts.values()) {
            // 图里给自己一条标签：读的人不查库也知道这张图是什么
            part.emitter.emitGraphLabel(part.name, part.label);
            counted.addGraph(NodeFactory.createURI(part.name), part.graph);
        }

        // 派生住命名图。数据集登记的是加进去那一刻的内容——之后再往原图对象里写它看不见——
        // 所以先攒完再登记；没有派生的库图里不多一个空图
        after = null;
        Model derived = ModelFactory.createDefaultModel();
        RdfEmitter sink = RdfEmitter.into(new IntoGraph(derived.getGraph()));
        while (!(page = GraphSnapshotStore.derivedPage(conn, kbId, after)).isEmpty()) {
            after = page.get(page.size() - 1).id();
            for (Edge e : page) {
                sink.emitDerivedTriple(names, vocab, e);
            }
        }
        if (!derived.isEmpty()) {
            counted.addGraph(NodeFactory.createURI(names.derivedGraph()), derived.getGraph());
        }
        counted.seal();
        return snapshot;
    }

    /** 一次查询的读取预算：读出一条匹配记一次，用完就抛 {@link OutOfScans}。查询在一条线程上跑，不用并发计数。 */
    private static final class ScanBudget {
        private long left;

        ScanBudget(long max) {
            this.left = max;
        }

        void spend() {
            if (--left < 0) {
                throw new OutOfScans();
            }
        }
    }

    /** 预算用完。从迭代器里抛出来，穿过 Jena 的查询链原样出来（SELECT / 聚合 / DISTINCT / CONSTRUCT 探针实测）。 */
    private static final class OutOfScans extends RuntimeException {
    }

    /** 数读量的内存数据集：查询取三元组只有两条路——数据集层的几个 find，或者拿到图对象自己去 find——
     *  两条都包一层。必须从 {@link DatasetGraphMap} 自己长出来：Jena 看穿 {@code DatasetGraphWrapper}
     *  （包了也一次都不调用，探针实测），而 {@code Dataset#setDefaultModel} / {@code #addNamedModel}
     *  登记的是内容的拷贝，图包了也留不下。 */
    private static final class CountingDataset extends DatasetGraphMap {
        private final ScanBudget budget;
        private CountingGraph defaultView;
        private final Map<Node, Graph> namedViews = new HashMap<>();

        CountingDataset(ScanBudget budget) {
            this.budget = budget;
        }

        /** 装完之后调：从这一刻起，读出的每一条都记账。 */
        void seal() {
            defaultView = new CountingGraph(super.getDefaultGraph(), budget);
        }

        @Override
        public Graph getDefaultGraph() {
            return defaultView == null ? super.getDefaultGraph() : defaultView;
        }

        @Override
        public Graph getGraph(Node name) {
            Graph graph = super.getGraph(name);
            if (graph == null || defaultView == null) {
                return graph;
            }
            return namedViews.computeIfAbsent(name, n -> new CountingGraph(graph, budget));
        }

        private <T> Iterator<T> counted(Iterator<T> it) {
            return new Iterator<>() {
                @Override
                public boolean hasNext() {
                    return it.hasNext();
                }

                @Override
                public T next() {
                    budget.spend();
                    return it.next();
                }
            };
        }

        @Override
        protected Iterator<Quad> findInDftGraph(Node s, Node p, Node o) {
            return counted(super.findInDftGraph(s, p, o));
        }

        @Override
        protected Iterator<Quad> findInSpecificNamedGraph(Node g, Node s, Node p, Node o) {
            return counted(super.findInSpecificNamedGraph(g, s, p, o));
        }

        @Override
        protected Iterator<Quad> findInAnyNamedGraphs(Node s, Node p, Node o) {
            return counted(super.findInAnyNamedGraphs(s, p, o));
        }

        @Override
        protected Iterator<Quad> findAny(Node s, Node p, Node o) {
            return counted(super.findAny(s, p, o));
        }

        @Override
        public Iterator<Quad> findQuadsInUnionGraph(Node s, Node p, Node o) {
            return counted(super.findQuadsInUnionGraph(s, p, o));
        }

        @Override
        public Iterator<Triple> findInUnionGraph(Node s, Node p, Node o) {
            return counted(super.findInUnionGraph(s, p, o));
        }
    }

    /** 图这一层的读也记账：查询链里直接拿图对象去 find 的地方（DESCRIBE 的有界描述之类）走这里。 */
    private static final class CountingGraph extends WrappedGraph {
        private final ScanBudget budget;

        CountingGraph(Graph graph, ScanBudget budget) {
            super(graph);
            this.budget = budget;
        }

        @Override
        public ExtendedIterator<Triple> find(Node s, Node p, Node o) {
            return getWrapped().find(s, p, o).mapWith(t -> {
                budget.spend();
                return t;
            });
        }

        @Override
        public ExtendedIterator<Triple> find(Triple m) {
            return find(m.getSubject(), m.getPredicate(), m.getObject());
        }

        @Override
        public boolean contains(Node s, Node p, Node o) {
            budget.spend();
            return getWrapped().contains(s, p, o);
        }
    }

    /** 装着的一张来源图 / 导入图：图、往里写的流、它的名字与标签。 */
    private static final class NamedPart {
        private final String name;
        private final String label;
        private final Graph graph = ModelFactory.createDefaultModel().getGraph();
        private final RdfEmitter emitter = RdfEmitter.into(new IntoGraph(graph));

        NamedPart(String name, String label) {
            this.name = name;
            this.label = label;
        }
    }

    /** 三元组直接进内存图，不序列化。 */
    private static final class IntoGraph implements StreamRDF {
        private final Graph graph;

        IntoGraph(Graph graph) {
            this.graph = graph;
        }

        @Override
        public void triple(Triple triple) {
            graph.add(triple);
        }

        @Override
        public void quad(Quad quad) {
            graph.add(quad.asTriple());
        }

        @Override
        public void start() {
            // 无事可做
        }

        @Override
        public void base(String base) {
            // 无事可做
        }

        @Override
        public void prefix(String prefix, String iri) {
            // 无事可做
        }

        @Override
        public void finish() {
            // 无事可做
        }
    }

    // =====================================================================
    // 执行与序列化
    // =====================================================================

    private record Written(byte[] body, boolean truncated, long count) {
    }

    private Answer execute(Query query, Kind kind, Format format, Dataset snapshot,
                           long timeoutMs) {
        if (kind == Kind.SELECT
                && (query.getLimit() == Query.NOLIMIT || query.getLimit() > MAX_ROWS)) {
            // 多要一行用来发现「还有」。用户自己写的 LIMIT 不动
            query.setLimit(MAX_ROWS + 1);
        }
        long started = System.nanoTime();
        Written written;
        try (QueryExecution qx = QueryExecution.dataset(snapshot).query(query)
                .timeout(timeoutMs).build()) {
            written = switch (kind) {
                case SELECT -> select(qx, format);
                case ASK -> ask(qx.execAsk(), format);
                case CONSTRUCT -> graph(qx.execConstructDataset().getDefaultModel(), format);
                case DESCRIBE -> graph(qx.execDescribe(), format);
            };
        } catch (QueryCancelledException e) {
            // Jena 的超时与取消是同一个异常；这里没人调 abort，所以只会是超时
            throw new Refused(Refusal.TIMEOUT, null);
        } catch (OutOfScans e) {
            throw new Refused(Refusal.SCAN_LIMIT, null);
        }
        if (written.truncated() && format == Format.RESULTS_JSON) {
            written = new Written(markTruncated(written.body()), true, written.count());
        }
        return new Answer(kind, format, written.body(), written.truncated(), written.count(),
                (System.nanoTime() - started) / 1_000_000);
    }

    private static Written select(QueryExecution qx, Format format) {
        ResultSet rs = qx.execSelect();
        List<String> vars = List.copyOf(rs.getResultVars());
        List<QuerySolution> rows = new ArrayList<>();
        while (rs.hasNext()) {
            rows.add(rs.nextSolution());
        }
        boolean truncated = rows.size() > MAX_ROWS;
        if (truncated) {
            rows.subList(MAX_ROWS, rows.size()).clear();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 16);
        ResultsFormat jena = switch (format) {
            case RESULTS_JSON -> ResultsFormat.FMT_RS_JSON;
            case RESULTS_CSV -> ResultsFormat.FMT_RS_CSV;
            case RESULTS_TSV -> ResultsFormat.FMT_RS_TSV;
            case RESULTS_XML -> ResultsFormat.FMT_RS_XML;
            default -> throw new IllegalArgumentException("not a results format: " + format);
        };
        ResultSetFormatter.output(out, new Rows(vars, rows), jena);
        return new Written(out.toByteArray(), truncated, rows.size());
    }

    /** ASK 的两种登记格式就几行固定写法，直接写。 */
    private static Written ask(boolean yes, Format format) {
        String body = format == Format.RESULTS_XML
                ? "<?xml version=\"1.0\"?>\n<sparql xmlns=\"http://www.w3.org/2005/sparql-results#\">\n"
                        + "  <head/>\n  <boolean>" + yes + "</boolean>\n</sparql>\n"
                : "{\"head\":{},\"boolean\":" + yes + "}";
        return new Written(body.getBytes(StandardCharsets.UTF_8), false, 0);
    }

    private static Written graph(Model model, Format format) {
        long count = model.size();
        boolean truncated = count > MAX_TRIPLES;
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 16);
        RDFDataMgr.write(out, truncated ? head(model) : model, switch (format) {
            case TURTLE -> Lang.TURTLE;
            case JSONLD -> Lang.JSONLD;
            case NTRIPLES -> Lang.NTRIPLES;
            case RDFXML -> Lang.RDFXML;
            default -> throw new IllegalArgumentException("not an RDF format: " + format);
        });
        return new Written(out.toByteArray(), truncated, Math.min(count, MAX_TRIPLES));
    }

    /** 图的前 {@value #MAX_TRIPLES} 条。 */
    private static Model head(Model model) {
        Model head = ModelFactory.createDefaultModel();
        Iterator<Triple> it = model.getGraph().find(null, null, null);
        for (int n = 0; n < MAX_TRIPLES && it.hasNext(); n++) {
            head.getGraph().add(it.next());
        }
        return head;
    }

    /** Jena 写好的结果 JSON 上加一个顶层字段：truncated。 */
    private byte[] markTruncated(byte[] json) {
        try {
            ObjectNode root = (ObjectNode) mapper.readTree(json);
            root.put("truncated", true);
            return mapper.writeValueAsBytes(root);
        } catch (IOException e) {
            throw AppException.other("sparql results json: " + e.getMessage(), e);
        }
    }

    /** 取好的前 N 行包成结果集，交给 Jena 的格式化器。 */
    private static final class Rows implements ResultSet {
        private final List<String> vars;
        private final List<QuerySolution> rows;
        private int at = -1;

        Rows(List<String> vars, List<QuerySolution> rows) {
            this.vars = vars;
            this.rows = rows;
        }

        @Override
        public boolean hasNext() {
            return at + 1 < rows.size();
        }

        @Override
        public QuerySolution next() {
            return nextSolution();
        }

        @Override
        public QuerySolution nextSolution() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            return rows.get(++at);
        }

        @Override
        public Binding nextBinding() {
            QuerySolution solution = nextSolution();
            BindingBuilder binding = Binding.builder();
            for (Iterator<String> names = solution.varNames(); names.hasNext();) {
                String name = names.next();
                // OPTIONAL 没命中的变量不在这一行里，跳过
                if (solution.contains(name)) {
                    binding.add(Var.alloc(name), solution.get(name).asNode());
                }
            }
            return binding.build();
        }

        @Override
        public int getRowNumber() {
            return at;
        }

        @Override
        public List<String> getResultVars() {
            return vars;
        }

        @Override
        public Model getResourceModel() {
            return null;
        }

        @Override
        public void forEachRemaining(Consumer<? super QuerySolution> action) {
            while (hasNext()) {
                action.accept(nextSolution());
            }
        }

        @Override
        public void close() {
            // 都在内存里，没有要放的
        }
    }
}
