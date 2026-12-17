package tech.seexun.jknow.web.knowledge.versions;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import javax.sql.DataSource;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.NodeIterator;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.ResIterator;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.vocabulary.OWL;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.RDFS;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.ExportStore;
import tech.seexun.jknow.store.ExportStore.ExportClass;
import tech.seexun.jknow.store.ExportStore.ExportRelation;
import tech.seexun.jknow.store.mapper.DataImportsMapper.ImportRow;
import tech.seexun.jknow.store.mapper.OntologyVersionsMapper;
import tech.seexun.jknow.store.mapper.OntologyVersionsMapper.VersionRow;
import tech.seexun.jknow.web.knowledge.export.ExportFormat;
import tech.seexun.jknow.web.knowledge.export.KbNames;
import tech.seexun.jknow.web.knowledge.export.Names;
import tech.seexun.jknow.web.knowledge.export.RdfEmitter;
import tech.seexun.jknow.web.knowledge.import_.ImportPlanner;
import tech.seexun.jknow.web.knowledge.import_.OwlProjector;
import tech.seexun.jknow.web.knowledge.import_.RdfImportService;
import tech.seexun.jknow.web.knowledge.ingest.BlobStore;

/**
 * 本体版本（原系统没有）：发布、对比、恢复。
 *
 * <p><b>内容</b>：发布那一刻本体的 Turtle——与导出文件的词表那一段同一个写法（{@link RdfEmitter}
 * 的类与关系）：类、关系、属性连同公理、定义域值域、时间语义、单位、数据类型；按库的命名空间铸
 * IRI、带库的前缀。存进内容寻址的文件库（{@link BlobStore}），{@code ontology_versions} 只记元数据。
 * 快照读在一条只读 REPEATABLE READ 事务里：类与关系两个查询看同一眼，不会读到改了一半的本体。
 *
 * <p><b>对比</b>：两版（或某版与当前）各解析成词表，按身份对齐——导入来的按 IRI，本系统自己铸的
 * 按 key（{@link Names#ownTerm}），所以换了命名空间也对得上——逐项比名字、描述、父类、互斥、
 * 定义域、值域、数据类型、公理标志、逆关系、时间语义、单位。
 *
 * <p><b>恢复是导入式的</b>：拿那一版的 Turtle 走本体导入（{@link RdfImportService}）——先出预览
 * （新建 / 更新各几条），确认后落库，记成一条导入记录。导入只新建和更新：版本之后新增的项不删。
 * 恢复得回去的正是导入认得的那几样：结构、公理、定义域值域、时间语义、单位、数据类型。
 */
@Service
public class OntologyVersionsService {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** 发布说明的上限（码点）。 */
    private static final int MAX_NOTE = 500;

    /** 对比时「此刻的本体」的写法。 */
    private static final String CURRENT = "current";

    private static final String UTOPIA = "urn:utopia:ns:";

    private final JdbcTemplate jdbc;
    private final DataSource dataSource;
    private final OntologyVersionsMapper versions;
    private final BlobStore blob;
    private final KbNames kbNames;
    private final RdfImportService imports;
    private final TransactionTemplate tx;

    public OntologyVersionsService(JdbcTemplate jdbc, DataSource dataSource,
                                   OntologyVersionsMapper versions, BlobStore blob, KbNames kbNames,
                                   RdfImportService imports, PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.dataSource = dataSource;
        this.versions = versions;
        this.blob = blob;
        this.kbNames = kbNames;
        this.imports = imports;
        this.tx = new TransactionTemplate(txManager);
    }

    /** 发布：把此刻的本体存成一版，序号每库递增。返回这一版的元数据。 */
    public ObjectNode publish(UUID kbId, UUID actor, String note) {
        String text = note == null ? "" : note.strip();
        if (text.codePoints().count() > MAX_NOTE) {
            throw AppException.invalid("bad_note", "Note must be at most " + MAX_NOTE + " characters");
        }
        Snapshot snap = snapshot(kbId);
        String sha256 = ImportPlanner.sha256Hex(snap.ttl());
        try {
            blob.put(sha256, snap.ttl());
        } catch (IOException e) {
            throw AppException.db("ontology version blob: " + e.getMessage(), e);
        }
        VersionRow row = tx.execute(status -> {
            // 发布串行（事务级咨询锁）：序号每库递增，两处同时发布不能拿到同一个序号
            jdbc.query("SELECT pg_advisory_xact_lock(hashtext(?))", (RowCallbackHandler) rs -> {
            }, "ontology-versions:" + kbId);
            Integer max = versions.selectMaxSeq(kbId);
            UUID id = Uuids.nowV7();
            versions.insert(id, kbId, max == null ? 1 : max + 1, text, sha256, actor, snap.counts());
            return versions.selectById(kbId, id);
        });
        return toJson(row);
    }

    /** 一个库的全部版本，新的在前。 */
    public ArrayNode list(UUID kbId) {
        ArrayNode out = JSON.createArrayNode();
        for (VersionRow v : versions.selectByKb(kbId)) {
            out.add(toJson(v));
        }
        return out;
    }

    /** 那一版的 Turtle 原文（{@code format} 缺省 ttl；要别的格式现转）。 */
    public byte[] download(UUID kbId, UUID versionId, String format) {
        byte[] ttl = read(require(kbId, versionId));
        Lang lang = lang(format);
        if (lang == Lang.TURTLE) {
            return ttl;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        RDFDataMgr.write(out, parse(ttl), lang);
        return out.toByteArray();
    }

    /**
     * 两版对比；{@code a} / {@code b} 是版本的 id，或 {@value #CURRENT}（此刻的本体）。
     * added = b 有 a 没有，removed = a 有 b 没有，changed = 两边都有而不一样的项。
     */
    public ObjectNode compare(UUID kbId, String a, String b) {
        Side left = side(kbId, a);
        Side right = side(kbId, b);
        ObjectNode out = JSON.createObjectNode();
        out.set("a", left.meta());
        out.set("b", right.meta());
        Map<String, Term> before = terms(left.ttl());
        Map<String, Term> after = terms(right.ttl());
        ArrayNode added = out.putArray("added");
        ArrayNode removed = out.putArray("removed");
        ArrayNode changed = out.putArray("changed");
        for (Map.Entry<String, Term> e : after.entrySet()) {
            Term was = before.get(e.getKey());
            if (was == null) {
                added.add(e.getValue().toJson());
            } else if (!was.fields().equals(e.getValue().fields())) {
                changed.add(diff(was, e.getValue()));
            }
        }
        for (Map.Entry<String, Term> e : before.entrySet()) {
            if (!after.containsKey(e.getKey())) {
                removed.add(e.getValue().toJson());
            }
        }
        ObjectNode tally = out.putObject("counts");
        tally.put("added", added.size());
        tally.put("removed", removed.size());
        tally.put("changed", changed.size());
        return out;
    }

    private static ObjectNode diff(Term was, Term now) {
        ObjectNode c = now.toJson();
        ArrayNode diffs = c.putArray("changes");
        TreeSet<String> fields = new TreeSet<>(was.fields().keySet());
        fields.addAll(now.fields().keySet());
        for (String field : fields) {
            String from = was.fields().get(field);
            String to = now.fields().get(field);
            if (!Objects.equals(from, to)) {
                ObjectNode d = diffs.addObject();
                d.put("field", field);
                d.put("from", from);
                d.put("to", to);
            }
        }
        return c;
    }

    /**
     * 恢复预览：拿那一版的 Turtle 走本体导入的计划（新建 / 更新各几条），不落库。
     * 版本快照里只有本体，所以返回的就是词表计划（{@link ImportPlanner.ImportPlan#toJson}），
     * 另带这一版——不是整份 RDF 导入计划。
     */
    public ObjectNode restorePreview(UUID kbId, UUID versionId) {
        VersionRow v = require(kbId, versionId);
        ObjectNode out = imports.plan(kbId, filename(v), read(v)).vocabularyPart().plan().toJson(JSON);
        out.set("version", toJson(v));
        return out;
    }

    /** 恢复：那一版的 Turtle 当一次本体导入落库，记成一条导入记录。返回那条记录的账。 */
    public ObjectNode restore(UUID kbId, UUID actor, UUID versionId) {
        VersionRow v = require(kbId, versionId);
        UUID importId = imports.importNow(kbId, actor, filename(v), read(v));
        ImportRow record = imports.get(kbId, importId);
        ObjectNode out = JSON.createObjectNode();
        out.put("import_id", importId.toString());
        out.set("version", toJson(v));
        out.put("status", record.status());
        out.set("summary", record.summary());
        return out;
    }

    // =====================================================================
    // 快照
    // =====================================================================

    /** 一份本体快照：Turtle 与那一刻的规模。 */
    private record Snapshot(byte[] ttl, ObjectNode counts) {
    }

    /**
     * 此刻的本体，与导出文件的词表那一段同一个写法。读在一条只读 REPEATABLE READ 事务里：
     * 类与关系两个查询看同一眼。
     */
    private Snapshot snapshot(UUID kbId) {
        KbNames.Ns ns = kbNames.of(kbId);
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                st.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY");
            }
            List<ExportClass> classes = ExportStore.classes(conn, kbId);
            List<ExportRelation> relations = ExportStore.relations(conn, kbId);
            ObjectNode counts = JSON.createObjectNode();
            counts.put("classes", classes.size());
            counts.put("relations", relations.stream().filter(r -> "relation".equals(r.kind())).count());
            counts.put("attributes", relations.stream().filter(r -> "attribute".equals(r.kind())).count());
            Snapshot snap = new Snapshot(emit(ns, classes, relations), counts);
            conn.rollback();
            return snap;
        } catch (SQLException | IOException e) {
            throw AppException.db("ontology version snapshot: " + e.getMessage(), e);
        }
    }

    private static byte[] emit(KbNames.Ns ns, List<ExportClass> classes, List<ExportRelation> relations)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        RdfEmitter sink = RdfEmitter.start(ExportFormat.TURTLE, out, ns.prefixes());
        RdfEmitter.Vocabulary vocab = RdfEmitter.vocabulary(ns.names(), classes, relations);
        for (ExportClass c : classes) {
            sink.emitClass(vocab, c);
        }
        for (ExportRelation r : relations) {
            sink.emitRelation(vocab, r);
            // 状态型也写：恢复靠「写了才改」，不写回去 event 就恢复不成 state
            sink.emitStateTemporal(vocab, r);
        }
        sink.finish();
        return out.toByteArray();
    }

    // =====================================================================
    // 版本行
    // =====================================================================

    private static String filename(VersionRow v) {
        return "ontology-v" + v.seq() + ".ttl";
    }

    private VersionRow require(UUID kbId, UUID versionId) {
        VersionRow v = versions.selectById(kbId, versionId);
        if (v == null) {
            throw AppException.NOT_FOUND;
        }
        return v;
    }

    private byte[] read(VersionRow v) {
        try {
            return blob.get(v.sha256());
        } catch (IOException e) {
            throw AppException.db("ontology version blob " + v.sha256() + ": " + e.getMessage(), e);
        }
    }

    /** 对比的一头：词表的 Turtle 与它的元数据（版本行，或「此刻」）。 */
    private record Side(byte[] ttl, ObjectNode meta) {
    }

    private Side side(UUID kbId, String ref) {
        if (CURRENT.equals(ref)) {
            return new Side(snapshot(kbId).ttl(), JSON.createObjectNode().put("ref", CURRENT));
        }
        UUID id;
        try {
            id = UUID.fromString(ref);
        } catch (IllegalArgumentException e) {
            throw AppException.validation("`a` / `b` must be a version id or `current`");
        }
        VersionRow v = require(kbId, id);
        return new Side(read(v), toJson(v));
    }

    private static ObjectNode toJson(VersionRow v) {
        ObjectNode n = JSON.createObjectNode();
        n.put("id", v.id().toString());
        n.put("seq", v.seq());
        n.put("ref", "v" + v.seq());
        n.put("note", v.note());
        n.put("sha256", v.sha256());
        if (v.createdBy() != null) {
            n.put("created_by", v.createdBy().toString());
        }
        if (v.createdByName() != null) {
            n.put("created_by_name", v.createdByName());
        }
        n.put("created_at", v.createdAt().toString());
        n.set("counts", v.counts());
        return n;
    }

    /** 下载格式 → Jena 的语言（ttl、nt、rdfxml、jsonld；别的回 422）。 */
    private static Lang lang(String format) {
        return switch (format == null ? "ttl" : format.trim().toLowerCase()) {
            case "ttl", "turtle" -> Lang.TURTLE;
            case "nt" -> Lang.NTRIPLES;
            case "rdfxml", "rdf", "xml" -> Lang.RDFXML;
            case "jsonld", "json" -> Lang.JSONLD;
            default -> throw AppException.validation(
                    "Unknown `format` (expected ttl, nt, rdfxml or jsonld)");
        };
    }

    // =====================================================================
    // 词表 → 项（对比用）
    // =====================================================================

    /**
     * 词表里的一项：身份 {@code id}（导入来的按 IRI，本系统铸的按「类还是关系 + key」）、给人看的
     * key 与种类、逐项比较的字段（列表排序后用逗号连接；布尔写成 true / false；没写的不设这一项）。
     */
    private record Term(String id, String iri, String key, String kind, Map<String, String> fields) {

        ObjectNode toJson() {
            ObjectNode n = JSON.createObjectNode();
            n.put("id", id);
            n.put("iri", iri);
            n.put("key", key);
            n.put("kind", kind);
            n.put("label", fields.get("label"));
            return n;
        }
    }

    private static Map<String, Term> terms(byte[] turtle) {
        Model m = parse(turtle);
        Map<String, Term> out = new TreeMap<>();
        collect(m, OWL.Class, "class", out);
        collect(m, OWL.ObjectProperty, "relation", out);
        collect(m, OWL.DatatypeProperty, "attribute", out);
        return out;
    }

    private static void collect(Model m, Resource type, String kind, Map<String, Term> out) {
        ResIterator it = m.listResourcesWithProperty(RDF.type, type);
        try {
            while (it.hasNext()) {
                Resource r = it.nextResource();
                if (r.isURIResource()) {
                    Term t = term(m, r, kind);
                    out.put(t.id(), t);
                }
            }
        } finally {
            it.close();
        }
    }

    private static Term term(Model m, Resource r, String kind) {
        String iri = r.getURI();
        Names.OwnTerm own = Names.ownTerm(iri);
        // 给人看的 key 与库里的一致：导入来的按 IRI 派生（小写下划线），本系统铸的直接是 key
        String key = own != null ? own.key() : OwlProjector.keyFromIri(iri);
        Map<String, String> f = new TreeMap<>();
        f.put("label", text(m, r, RDFS.label));
        String comment = text(m, r, RDFS.comment);
        if (!comment.isEmpty()) {
            f.put("description", comment);
        }
        if ("class".equals(kind)) {
            list(m, r, RDFS.subClassOf, f, "parents");
            list(m, r, OWL.disjointWith, f, "disjoint_with");
        } else {
            list(m, r, RDFS.domain, f, "domains");
            list(m, r, RDFS.range, f, "ranges");
            flag(m, r, OWL.FunctionalProperty, f, "functional");
            flag(m, r, OWL.InverseFunctionalProperty, f, "inverse_functional");
            flag(m, r, OWL.TransitiveProperty, f, "transitive");
            flag(m, r, OWL.SymmetricProperty, f, "symmetric");
            flag(m, r, OWL.AsymmetricProperty, f, "asymmetric");
            flag(m, r, OWL.IrreflexiveProperty, f, "irreflexive");
            put(f, "inverse_of", ref(m, r, OWL.inverseOf));
            put(f, "sub_property_of", ref(m, r, RDFS.subPropertyOf));
            // 导出不写 state（状态是默认）：没写就是 state
            String temporal = text(m, r, m.createProperty(UTOPIA + "temporal"));
            if ("relation".equals(kind)) {
                f.put("temporal", temporal.isEmpty() ? "state" : temporal);
            }
            f.put("unit", text(m, r, m.createProperty(UTOPIA + "unit")));
            if ("attribute".equals(kind)) {
                // 导出对属性总写数据类型；没有这一条的是别的来源的文件，按导入的规矩是文本
                String datatype = text(m, r, m.createProperty(UTOPIA + "datatype"));
                f.put("datatype", datatype.isEmpty() ? "text" : datatype);
            }
        }
        return new Term(own != null ? own.kind() + ":" + own.key() : iri, iri, key, kind, f);
    }

    private static void put(Map<String, String> f, String field, String value) {
        if (value != null) {
            f.put(field, value);
        }
    }

    /** 一个属性上的文本值（多条取字典序最小的，结果稳定）。 */
    private static String text(Model m, Resource s, Property p) {
        String out = "";
        NodeIterator it = m.listObjectsOfProperty(s, p);
        try {
            while (it.hasNext()) {
                RDFNode n = it.nextNode();
                if (n.isLiteral()) {
                    String v = n.asLiteral().getLexicalForm();
                    if (out.isEmpty() || v.compareTo(out) < 0) {
                        out = v;
                    }
                }
            }
        } finally {
            it.close();
        }
        return out;
    }

    /** 一条指着别的项的声明（逆关系、父属性）指向谁：本系统铸的写 key，别的写 IRI 的局部名。 */
    private static String ref(Model m, Resource s, Property p) {
        NodeIterator it = m.listObjectsOfProperty(s, p);
        try {
            while (it.hasNext()) {
                RDFNode n = it.nextNode();
                if (n.isURIResource()) {
                    return nameOf(n.asResource().getURI());
                }
            }
        } finally {
            it.close();
        }
        return null;
    }

    private static void list(Model m, Resource s, Property p, Map<String, String> f, String field) {
        TreeSet<String> values = new TreeSet<>();
        NodeIterator it = m.listObjectsOfProperty(s, p);
        try {
            while (it.hasNext()) {
                RDFNode n = it.nextNode();
                if (n.isURIResource()) {
                    values.add(nameOf(n.asResource().getURI()));
                }
            }
        } finally {
            it.close();
        }
        f.put(field, String.join(",", values));
    }

    private static void flag(Model m, Resource s, Resource type, Map<String, String> f, String field) {
        f.put(field, String.valueOf(m.contains(s, RDF.type, type)));
    }

    private static String nameOf(String iri) {
        Names.OwnTerm own = Names.ownTerm(iri);
        return own != null ? own.key() : OwlProjector.keyFromIri(iri);
    }

    private static Model parse(byte[] turtle) {
        Model model = ModelFactory.createDefaultModel();
        RDFParser.create().fromString(new String(turtle, StandardCharsets.UTF_8)).lang(Lang.TURTLE)
                .parse(model.getGraph());
        return model;
    }
}
