package tech.seexun.jknow.web.knowledge.shacl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import javax.sql.DataSource;
import org.apache.jena.graph.Graph;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.graph.Triple;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.system.StreamRDF;
import org.apache.jena.shacl.ShaclValidator;
import org.apache.jena.shacl.Shapes;
import org.apache.jena.shacl.ValidationReport;
import org.apache.jena.shacl.validation.ReportEntry;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.util.iterator.ExtendedIterator;
import org.apache.jena.vocabulary.RDF;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.ExportStore;
import tech.seexun.jknow.store.ExportStore.ExportClass;
import tech.seexun.jknow.store.GraphSnapshotStore;
import tech.seexun.jknow.web.knowledge.events.AppEventBus;
import tech.seexun.jknow.web.knowledge.export.KbNames;
import tech.seexun.jknow.web.knowledge.export.Names;
import tech.seexun.jknow.web.knowledge.export.RdfEmitter;
import tech.seexun.jknow.web.knowledge.import_.ImportPlanner;
import tech.seexun.jknow.web.knowledge.import_.OwlProjector;
import tech.seexun.jknow.web.knowledge.ingest.BlobStore;
import tech.seexun.jknow.web.knowledge.sparql.GraphSnapshotLoader;
import tech.seexun.jknow.web.knowledge.sparql.SparqlService;

/**
 * SHACL 约束校验（原系统没有）：导入的形状文档 × 默认图快照 → 检出的违规落库、对账、给人处置。
 *
 * <p><b>形状从文件来</b>：RDF 导入的文件里带形状（{@link Shacl#SHAPE_PREDICATES}），那次导入记录就是
 * 这个库的形状文档；记录标了 cleared 或删了，形状跟着失效。校验时按记录取原文，只取形状那一小块
 * （{@link ShaclShapes}）。
 *
 * <p><b>校验对象</b>是默认图那张快照，与 SPARQL 端点同一份装载（{@link GraphSnapshotLoader}）：
 * 词表、实体、身份声明、现行断言事实。推出来的事实在派生图里，不校验。
 *
 * <p><b>对账</b>（规矩同公理违规）：一处违规按指纹认（来源形状 + 焦点节点 + 路径 + 值）——新检出置 open，
 * 再检出刷新、已结案的翻回 open；这轮没再检出的置 resolved；人接受过的（accepted）再检出也不翻出来。
 *
 * <p><b>不重复报</b>：本体里声明的公理（自环、不对称、环、函数性、签名）由原生公理检查守着，引擎只跑
 * 导入的形状；报告（{@link #reportModel}）把两边用 SHACL 的词汇说成一份。
 *
 * <p><b>何时跑</b>：导入收尾（{@code ImportRunner.afterData}）、定时重推、页面上的「校验」。
 * 校验自己失败不把导入标失败：记在状态行里（{@code kb_shacl_state.error}）。
 */
@Service
public class ShaclService {

    private static final Logger log = LoggerFactory.getLogger(ShaclService.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 结果列表一页最多回这么多行。 */
    public static final int MAX_RESULTS = 500;

    /** 一次校验读到的形状：并好的形状图，与每个形状节点来自哪次导入。 */
    private record Loaded(Shapes shapes, Map<Node, UUID> owners) {
    }

    /** 一个库的一条形状文档（一次导入）。 */
    private record ShapeFile(UUID importId, String filename, String sha256, String format, int count) {
    }

    /** 一条检出的违规，落库前的样子。 */
    private record Detected(String focus, String path, String sourceShape, String value, String valueKind,
                            String message, String constraint, String severity, UUID entityId,
                            UUID shapeImport, String fingerprint) {
    }

    /**
     * 一轮校验的账。{@code ran} 为假是库里没有形状、没跑（导入记录的摘要里不放这一份）；
     * {@code error} 非空是这一轮没跑成（{@code conforms} 这时为空）。
     */
    public record Outcome(boolean ran, Boolean conforms, long newDetected, long resolved,
                          Map<String, Long> open, long tookMs, String error) {

        public ObjectNode toJson() {
            ObjectNode n = JSON.createObjectNode();
            n.put("ran", ran);
            if (conforms != null) {
                n.put("conforms", conforms);
            }
            n.put("new", newDetected);
            n.put("resolved", resolved);
            n.set("open", JSON.valueToTree(open));
            n.put("took_ms", tookMs);
            if (error != null) {
                n.put("error", error);
            }
            return n;
        }
    }

    private final JdbcTemplate jdbc;
    private final DataSource dataSource;
    private final BlobStore blob;
    private final TransactionTemplate tx;
    private final AppEventBus events;
    private final KbNames kbNames;
    /** 一个库同时只跑一轮：两轮交错的「这轮没再检出」会把另一轮刚检出的结案。 */
    private final ConcurrentMap<UUID, Object> running = new ConcurrentHashMap<>();

    public ShaclService(JdbcTemplate jdbc, DataSource dataSource, BlobStore blob,
                        PlatformTransactionManager txManager, AppEventBus events, KbNames kbNames) {
        this.jdbc = jdbc;
        this.dataSource = dataSource;
        this.blob = blob;
        this.tx = new TransactionTemplate(txManager);
        this.events = events;
        this.kbNames = kbNames;
    }

    // =====================================================================
    // 跑
    // =====================================================================

    /** 校验一遍并落库。库里没有形状不跑；形状没了（记录清了）把开着的违规全部结案。 */
    public Outcome validate(UUID kbId) {
        List<ShapeFile> files = shapeFiles(kbId);
        if (files.isEmpty()) {
            tx.executeWithoutResult(status -> {
                jdbc.update("UPDATE shacl_violations SET status = 'resolved', resolved_at = now(), "
                        + "decided_by = NULL, decided_at = NULL WHERE kb_id = ? AND status <> 'resolved'",
                        kbId);
                jdbc.update("DELETE FROM kb_shacl_state WHERE kb_id = ?", kbId);
            });
            return new Outcome(false, null, 0, 0, Map.of(), 0, null);
        }
        synchronized (running.computeIfAbsent(kbId, k -> new Object())) {
            long started = System.nanoTime();
            try {
                Map<Node, UUID> owners = new HashMap<>();
                Graph shapes = union(files, owners);
                Model data = snapshot(kbId);
                ValidationReport report = ShaclValidator.get().validate(Shapes.parse(shapes),
                        data.getGraph());
                Outcome out = persist(kbId, report, owners, started);
                events.emitReview(kbId);
                return out;
            } catch (RuntimeException e) {
                String error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                jdbc.update("INSERT INTO kb_shacl_state (kb_id, attempted_at, error) VALUES (?, now(), ?) "
                        + "ON CONFLICT (kb_id) DO UPDATE SET attempted_at = now(), error = EXCLUDED.error",
                        kbId, abbreviate(error));
                log.warn("kb={} SHACL 校验没跑成: {}", kbId, e.toString());
                return new Outcome(true, null, 0, 0, Map.of(),
                        (System.nanoTime() - started) / 1_000_000, abbreviate(error));
            }
        }
    }

    /** 各次导入的形状并成一张图；空白节点按导入改名（两份文件里的 _:b0 不是同一个节点）。 */
    private Graph union(List<ShapeFile> files, Map<Node, UUID> owners) {
        Graph union = ModelFactory.createDefaultModel().getGraph();
        for (ShapeFile file : files) {
            Graph part = ShaclShapes.of(bytesOf(file), langOf(file));
            ExtendedIterator<Triple> it = part.find();
            try {
                while (it.hasNext()) {
                    Triple t = it.next();
                    Node subject = renamed(t.getSubject(), file.importId());
                    union.add(Triple.create(subject, t.getPredicate(),
                            renamed(t.getObject(), file.importId())));
                    owners.put(subject, file.importId());
                }
            } finally {
                it.close();
            }
        }
        return union;
    }

    private static Node renamed(Node node, UUID prefix) {
        return node.isBlank() ? NodeFactory.createBlankNode(prefix + "-" + node.getBlankNodeLabel()) : node;
    }

    private byte[] bytesOf(ShapeFile file) {
        try {
            return blob.get(file.sha256());
        } catch (IOException e) {
            throw AppException.other("shapes file missing from the file store: " + file.filename(), e);
        }
    }

    private static Lang langOf(ShapeFile file) {
        return OwlProjector.RdfFormat.valueOf(file.format().toUpperCase(Locale.ROOT)).lang();
    }

    /** 默认图快照：只读 REPEATABLE READ 事务里装完，装完就还连接。规模上限同 SPARQL。 */
    private Model snapshot(UUID kbId) {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try (java.sql.Statement st = conn.createStatement()) {
                st.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY");
            }
            if (GraphSnapshotStore.estimate(conn, kbId) > SparqlService.MAX_SNAPSHOT) {
                throw AppException.invalid("graph_too_large",
                        "The knowledge base is too large to validate (max "
                                + SparqlService.MAX_SNAPSHOT + " estimated facts)");
            }
            Model data = ModelFactory.createDefaultModel();
            Graph graph = data.getGraph();
            RdfEmitter sink = RdfEmitter.into(new StreamRDF() {
                @Override
                public void triple(Triple t) {
                    graph.add(t);
                }

                @Override
                public void quad(Quad q) {
                    graph.add(q.asTriple());
                }

                @Override
                public void start() {
                }

                @Override
                public void base(String base) {
                }

                @Override
                public void prefix(String prefix, String iri) {
                }

                @Override
                public void finish() {
                }
            });
            Names names = kbNames.of(kbId).names().entityIris(ExportStore.entityIris(conn, kbId));
            GraphSnapshotLoader.Head head = GraphSnapshotLoader.emitHead(conn, kbId, names, sink);
            GraphSnapshotLoader.emitFacts(conn, kbId, sink, head, null);
            conn.rollback();
            return data;
        } catch (SQLException e) {
            throw AppException.db("shacl snapshot: " + e.getMessage(), e);
        }
    }

    /** 落库与对账，一个事务。 */
    private Outcome persist(UUID kbId, ValidationReport report, Map<Node, UUID> owners, long started) {
        return tx.execute(status -> {
            for (Detected d : detected(kbId, report, owners)) {
                jdbc.update("""
                        INSERT INTO shacl_violations (id, kb_id, severity, fingerprint, focus, path,
                               source_shape, value, value_kind, message, component, entity_id,
                               shape_import_id, last_detected_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now())
                        ON CONFLICT (kb_id, fingerprint) DO UPDATE SET
                            severity = EXCLUDED.severity, message = EXCLUDED.message,
                            component = EXCLUDED.component, entity_id = EXCLUDED.entity_id,
                            last_detected_at = now(),
                            status = CASE WHEN shacl_violations.status = 'resolved' THEN 'open'
                                          ELSE shacl_violations.status END,
                            decided_by = CASE WHEN shacl_violations.status = 'resolved' THEN NULL
                                              ELSE shacl_violations.decided_by END,
                            decided_at = CASE WHEN shacl_violations.status = 'resolved' THEN NULL
                                              ELSE shacl_violations.decided_at END,
                            resolved_at = CASE WHEN shacl_violations.status = 'resolved' THEN NULL
                                               ELSE shacl_violations.resolved_at END
                        """, Uuids.nowV7(), kbId, d.severity(), d.fingerprint(), d.focus(), d.path(),
                        d.sourceShape(), d.value(), d.valueKind(), d.message(), d.constraint(),
                        d.entityId(), d.shapeImport());
            }
            // 这轮没再检出的结案（上面写过的行 last_detected_at 就是此刻）
            long resolved = jdbc.update("UPDATE shacl_violations SET status = 'resolved', "
                    + "resolved_at = now(), decided_by = NULL, decided_at = NULL "
                    + "WHERE kb_id = ? AND status <> 'resolved' AND last_detected_at < now()", kbId);
            // 这一轮新建的行：first_detected_at 的缺省值就是此刻
            long fresh = jdbc.queryForObject("SELECT count(*) FROM shacl_violations WHERE kb_id = ? "
                    + "AND first_detected_at = now()", Long.class, kbId);
            Map<String, Long> open = openCounts(kbId);
            long tookMs = (System.nanoTime() - started) / 1_000_000;
            boolean conforms = open.get(Shacl.VIOLATION) == 0;
            jdbc.update("""
                    INSERT INTO kb_shacl_state (kb_id, attempted_at, validated_at, conforms, took_ms,
                           new_detected, resolved)
                    VALUES (?, now(), now(), ?, ?, ?, ?)
                    ON CONFLICT (kb_id) DO UPDATE SET attempted_at = now(), validated_at = now(),
                        conforms = EXCLUDED.conforms, took_ms = EXCLUDED.took_ms,
                        new_detected = EXCLUDED.new_detected, resolved = EXCLUDED.resolved, error = NULL
                    """, kbId, conforms, tookMs, fresh, resolved);
            return new Outcome(true, conforms, fresh, resolved, open, tookMs, null);
        });
    }

    /** 引擎的报告 → 要落的行。同一个指纹只留一条（几个形状各报一次同一处的引擎自己不去重）。 */
    private List<Detected> detected(UUID kbId, ValidationReport report, Map<Node, UUID> owners) {
        List<Detected> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ReportEntry entry : report.getEntries()) {
            Node focus = entry.focusNode();
            Node source = entry.source();
            if (focus == null || source == null) {
                continue;
            }
            Node value = entry.value();
            // 单个谓词的路径记 IRI（P_Link 的 toString 带尖括号）；序列、反向那些照它的写法记
            String path = entry.resultPath() == null ? null
                    : entry.resultPath() instanceof org.apache.jena.sparql.path.P_Link link
                            ? link.getNode().getURI() : entry.resultPath().toString();
            String valueText = value == null ? null : value.isLiteral()
                    ? value.getLiteralLexicalForm() : value.toString();
            String valueKind = value == null ? null
                    : value.isURI() ? "iri" : value.isLiteral() ? "literal" : "bnode";
            String sourceText = source.isBlank() ? "_:" + source.getBlankNodeLabel() : source.getURI();
            String fingerprint = ImportPlanner.sha256Hex((sourceText + "\n" + focus + "\n" + path + "\n"
                    + valueKind + "\n" + valueText).getBytes(StandardCharsets.UTF_8));
            if (!seen.add(fingerprint)) {
                continue;
            }
            UUID shapeImport = owners.get(source);
            if (shapeImport == null) {
                throw new IllegalStateException("shape without an import: " + sourceText);
            }
            String component = entry.sourceConstraintComponent() == null ? null
                    : entry.sourceConstraintComponent().getURI();
            out.add(new Detected(focus.toString(), path, sourceText, valueText, valueKind,
                    entry.message() != null ? entry.message() : String.valueOf(component), component,
                    entry.severity().level().getLocalName().toLowerCase(Locale.ROOT),
                    entityIdOf(kbId, focus), shapeImport, fingerprint));
        }
        return out;
    }

    /** 焦点节点是本库的实体才是：本系统铸的 IRI 反解，外部 IRI 查主 IRI 与别名。 */
    private UUID entityIdOf(UUID kbId, Node focus) {
        if (!focus.isURI()) {
            return null;
        }
        Names.Own own = Names.own(focus.getURI());
        if (own != null) {
            return "entity".equals(own.kind()) && kbId.equals(own.kbId()) ? own.id() : null;
        }
        List<UUID> ids = jdbc.queryForList("SELECT id FROM entities WHERE kb_id = ? AND iri = ? "
                + "UNION SELECT entity_id FROM entity_iri_aliases WHERE kb_id = ? AND iri = ?",
                UUID.class, kbId, focus.getURI(), kbId, focus.getURI());
        return ids.isEmpty() ? null : ids.get(0);
    }

    // =====================================================================
    // 读
    // =====================================================================

    /** 一个库的形状文档：带形状的那些导入，按时间先后。正在跑的那一条也算——导入收尾校验时记录还没标 done；
     *  标 cleared 时 shape_count 清零，形状随数据一起失效。 */
    private List<ShapeFile> shapeFiles(UUID kbId) {
        return jdbc.query("SELECT id, filename, sha256, format, shape_count FROM data_imports "
                        + "WHERE kb_id = ? AND shape_count > 0 ORDER BY imported_at",
                (rs, i) -> new ShapeFile(rs.getObject("id", UUID.class), rs.getString("filename"),
                        rs.getString("sha256"), rs.getString("format"), rs.getInt("shape_count")),
                kbId);
    }

    private Map<String, Long> openCounts(UUID kbId) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (String severity : List.of(Shacl.VIOLATION, Shacl.WARNING, Shacl.INFO)) {
            out.put(severity, 0L);
        }
        jdbc.query("SELECT severity, count(*) AS n FROM shacl_violations WHERE kb_id = ? "
                + "AND status = 'open' GROUP BY severity", rs -> {
            out.put(rs.getString("severity"), rs.getLong("n"));
        }, kbId);
        return out;
    }

    /** 面板开头的那一块：最近一次校验的情况、形状文档、现在开着的各几条。 */
    public ObjectNode summary(UUID kbId) {
        ObjectNode n = JSON.createObjectNode();
        List<ObjectNode> states = jdbc.query("SELECT attempted_at, validated_at, conforms, took_ms, "
                        + "new_detected, resolved, error FROM kb_shacl_state WHERE kb_id = ?",
                (rs, i) -> {
                    ObjectNode s = JSON.createObjectNode();
                    s.put("attempted_at", rs.getObject("attempted_at", OffsetDateTime.class)
                            .toString());
                    if (rs.getObject("validated_at") == null) {
                        s.putNull("validated_at");
                        s.putNull("conforms");
                        s.putNull("took_ms");
                        s.putNull("new_detected");
                        s.putNull("resolved");
                    } else {
                        s.put("validated_at", rs.getObject("validated_at",
                                OffsetDateTime.class).toString());
                        s.put("conforms", rs.getBoolean("conforms"));
                        s.put("took_ms", rs.getLong("took_ms"));
                        s.put("new_detected", rs.getLong("new_detected"));
                        s.put("resolved", rs.getLong("resolved"));
                    }
                    s.put("error", rs.getString("error"));
                    return s;
                }, kbId);
        if (states.isEmpty()) {
            n.putNull("state");
        } else {
            n.set("state", states.get(0));
        }
        ArrayNode shapes = n.putArray("shapes");
        for (ShapeFile f : shapeFiles(kbId)) {
            ObjectNode s = shapes.addObject();
            s.put("import_id", f.importId().toString());
            s.put("filename", f.filename());
            s.put("count", f.count());
        }
        n.set("open", JSON.valueToTree(openCounts(kbId)));
        return n;
    }

    /**
     * 违规列表。{@code status} 缺省是 open；{@code severity} 缺省三种都要。排序：违规在前，
     * 同一种里最近检出的在前。
     */
    public ObjectNode results(UUID kbId, String status, String severity, int limit, int offset) {
        StringBuilder where = new StringBuilder("WHERE v.kb_id = ? AND v.status = ?");
        List<Object> args = new ArrayList<>(List.of(kbId, status));
        if (severity != null) {
            where.append(" AND v.severity = ?");
            args.add(severity);
        }
        long total = jdbc.queryForObject("SELECT count(*) FROM shacl_violations v " + where,
                Long.class, args.toArray());
        args.add(limit);
        args.add(offset);
        ArrayNode items = JSON.createArrayNode();
        jdbc.query("SELECT v.id, v.severity, v.focus, v.path, v.source_shape, v.value, v.value_kind, "
                + "v.message, v.component, v.entity_id, e.canonical_name AS entity_name, "
                + "v.shape_import_id, v.status, v.first_detected_at, v.last_detected_at, v.resolved_at "
                + "FROM shacl_violations v LEFT JOIN entities e ON e.id = v.entity_id " + where
                + " ORDER BY CASE v.severity WHEN 'violation' THEN 0 WHEN 'warning' THEN 1 ELSE 2 END,"
                + " v.last_detected_at DESC, v.id LIMIT ? OFFSET ?", rs -> {
            ObjectNode r = items.addObject();
            r.put("id", rs.getObject("id", UUID.class).toString());
            r.put("severity", rs.getString("severity"));
            r.put("focus", rs.getString("focus"));
            r.put("path", rs.getString("path"));
            r.put("source_shape", rs.getString("source_shape"));
            r.put("value", rs.getString("value"));
            r.put("value_kind", rs.getString("value_kind"));
            r.put("message", rs.getString("message"));
            r.put("component", rs.getString("component"));
            r.put("entity_id", rs.getObject("entity_id") == null ? null
                    : rs.getObject("entity_id", UUID.class).toString());
            r.put("entity_name", rs.getString("entity_name"));
            r.put("shape_import_id", rs.getObject("shape_import_id", UUID.class).toString());
            r.put("status", rs.getString("status"));
            r.put("first_detected_at", rs.getObject("first_detected_at",
                    OffsetDateTime.class).toString());
            r.put("last_detected_at", rs.getObject("last_detected_at",
                    OffsetDateTime.class).toString());
            if (rs.getObject("resolved_at") == null) {
                r.putNull("resolved_at");
            } else {
                r.put("resolved_at", rs.getObject("resolved_at", OffsetDateTime.class).toString());
            }
        }, args.toArray());
        ObjectNode n = JSON.createObjectNode();
        n.put("total", total);
        n.set("items", items);
        return n;
    }

    /** 人认可这一处（下一轮检出也不翻出来）。只能处置开着的；没有这一行、或它不是开着的，404。 */
    public void accept(UUID kbId, UUID violationId, UUID actor) {
        int changed = jdbc.update("UPDATE shacl_violations SET status = 'accepted', decided_by = ?, "
                + "decided_at = now() WHERE kb_id = ? AND id = ? AND status = 'open'", actor, kbId,
                violationId);
        if (changed == 0) {
            throw AppException.NOT_FOUND;
        }
        events.emitReview(kbId);
    }

    // =====================================================================
    // 导出
    // =====================================================================

    /** 形状文档：导入的形状原样，加上本体自己的约束写成的 SHACL（{@link OntologyShapes}）。 */
    public Model shapesDocument(UUID kbId) throws SQLException {
        Model m = ModelFactory.createDefaultModel();
        ExtendedIterator<Triple> imported = union(shapeFiles(kbId), new HashMap<>()).find();
        try {
            imported.forEachRemaining(t -> m.getGraph().add(t));
        } finally {
            imported.close();
        }
        try (Connection conn = dataSource.getConnection()) {
            Names names = kbNames.of(kbId).names().entityIris(ExportStore.entityIris(conn, kbId));
            m.add(OntologyShapes.build(names, ExportStore.classes(conn, kbId),
                    ExportStore.relations(conn, kbId)));
        }
        return m;
    }

    /**
     * 标准的 sh:ValidationReport：开着的 SHACL 违规 + 开着的原生公理违规（映射过来，
     * sh:sourceShape 指向本体那条关系的属性形状）。conforms 只看 Violation 那一档。
     */
    public Model reportModel(UUID kbId) throws SQLException {
        Model m = ModelFactory.createDefaultModel();
        m.setNsPrefix("sh", Shacl.NS);
        m.setNsPrefix("utopia", "urn:utopia:ns:");
        Property focusNode = m.createProperty(Shacl.NS + "focusNode");
        Property resultPath = m.createProperty(Shacl.NS + "resultPath");
        Property sourceShape = m.createProperty(Shacl.NS + "sourceShape");
        Property valueP = m.createProperty(Shacl.NS + "value");
        Property message = m.createProperty(Shacl.NS + "resultMessage");
        Property severity = m.createProperty(Shacl.NS + "resultSeverity");
        Property component = m.createProperty(Shacl.NS + "sourceConstraintComponent");
        Resource report = m.createResource("urn:utopia:kb:" + kbId + ":shacl:report")
                .addProperty(RDF.type, m.createResource(Shacl.NS + "ValidationReport"));
        boolean[] conforms = {true};
        jdbc.query("SELECT severity, focus, path, source_shape, value, value_kind, message, component "
                + "FROM shacl_violations WHERE kb_id = ? AND status = 'open' "
                + "ORDER BY severity, last_detected_at DESC", rs -> {
            Resource r = m.createResource().addProperty(RDF.type,
                    m.createResource(Shacl.NS + "ValidationResult"));
            r.addProperty(focusNode, resource(m, rs.getString("focus")));
            if (rs.getString("path") != null) {
                r.addProperty(resultPath, m.createResource(rs.getString("path")));
            }
            r.addProperty(sourceShape, resource(m, rs.getString("source_shape")));
            if (rs.getString("value") != null) {
                r.addProperty(valueP, valueOf(m, rs.getString("value"), rs.getString("value_kind")));
            }
            r.addLiteral(message, m.createLiteral(rs.getString("message")));
            r.addProperty(severity, m.createResource(Shacl.NS
                    + Character.toUpperCase(rs.getString("severity").charAt(0))
                    + rs.getString("severity").substring(1)));
            if (rs.getString("component") != null) {
                r.addProperty(component, m.createResource(rs.getString("component")));
            }
            if ("violation".equals(rs.getString("severity"))) {
                conforms[0] = false;
            }
            report.addProperty(m.createProperty(Shacl.NS + "result"), r);
        }, kbId);
        // 原生公理违规：焦点是左边那条事实的主语，路径是它的谓词，来源形状是那条关系的属性形状
        try (Connection conn = dataSource.getConnection()) {
            Names names = kbNames.of(kbId).names().entityIris(ExportStore.entityIris(conn, kbId));
            List<ExportClass> classes = ExportStore.classes(conn, kbId);
            RdfEmitter.Vocabulary vocab = RdfEmitter.vocabulary(names, classes,
                    ExportStore.relations(conn, kbId));
            jdbc.query("SELECT v.kind, f.subject_id, f.predicate_id, f.object_id FROM axiom_violations v "
                    + "JOIN facts f ON f.id = v.left_fact WHERE v.kb_id = ? AND v.status = 'open'", rs -> {
                UUID predicate = rs.getObject("predicate_id", UUID.class);
                Resource r = m.createResource().addProperty(RDF.type,
                        m.createResource(Shacl.NS + "ValidationResult"));
                r.addProperty(focusNode, m.createResource(names.entity(rs.getObject("subject_id", UUID.class))));
                String relation = vocab.relation(predicate);
                if (relation != null) {
                    r.addProperty(resultPath, m.createResource(relation));
                }
                r.addProperty(sourceShape, m.createResource(names.shape("property", predicate)));
                if (rs.getObject("object_id") != null) {
                    r.addProperty(valueP, m.createResource(
                            names.entity(rs.getObject("object_id", UUID.class))));
                }
                r.addLiteral(message, m.createLiteral(OntologyShapes.messageOf(rs.getString("kind"))));
                r.addProperty(severity, m.createResource(Shacl.NS + "Violation"));
                r.addProperty(component, m.createResource(OntologyShapes.componentOf(rs.getString("kind"))));
                conforms[0] = false;
                report.addProperty(m.createProperty(Shacl.NS + "result"), r);
            }, kbId);
        }
        report.addProperty(m.createProperty(Shacl.NS + "conforms"), m.createTypedLiteral(conforms[0]));
        return m;
    }

    /** 焦点、来源形状回到图里：IRI 是资源；空白节点在库里记成 _:标号，回图时新起一个。 */
    private static RDFNode resource(Model m, String text) {
        return text.startsWith("_:") ? m.createResource() : m.createResource(text);
    }

    /** 库里存着的值回到图里：IRI 是资源，字面量按词法写成字符串，空白节点新起一个。 */
    private static RDFNode valueOf(Model m, String text, String kind) {
        if ("bnode".equals(kind)) {
            return m.createResource();
        }
        return "iri".equals(kind) ? m.createResource(text) : m.createLiteral(text);
    }

    static String abbreviate(String text) {
        String one = text == null ? "" : text.replaceAll("\\s+", " ").trim();
        return one.length() > 500 ? one.substring(0, 500) : one;
    }
}
