package tech.seexun.jknow.web.knowledge.export;

import java.util.Map;
import java.util.UUID;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.store.ExportStore.ExportClass;
import tech.seexun.jknow.store.ExportStore.ExportRelation;

/**
 * 这份导出里的 IRI 怎么造（rdf.rs:56-132 Names 逐字）。
 *
 * <p>缺省是 URN：{@code urn:utopia:kb:{kb}:entity:{uuid}}。<b>稳定优先于可解引用</b>——
 * 同一个库隔一年再导一次，两份文件必须对得上；而一个自部署的实例并不知道自己对外的
 * 地址是什么。按请求的 Host 头去造，等于让身份取决于走了哪个反代。部署方知道自己发布
 * 在哪时，{@code ?base=https://…/} 换成 http IRI。
 */
public final class Names {

    private final String prefix;
    private final char sep;

    private Names(String prefix, char sep) {
        this.prefix = prefix;
        this.sep = sep;
    }

    /**
     * base 给了必须是 http(s) 且不含 IRI 里不可能出现的字符（非法字符集逐字：
     * {@code < > " { } | \ ^ ` } 与空格）——拼出来的会是一份谁也解析不了的文件。
     * 校验失败抛 422（对齐 Rust 侧 {@code AppError::Validation} 文案）。
     */
    public static Names of(UUID kbId, String base) {
        String trimmedBase = base == null ? null : base.trim();
        if (trimmedBase != null && !trimmedBase.isEmpty()) {
            if (!(trimmedBase.startsWith("http://") || trimmedBase.startsWith("https://"))) {
                throw AppException.validation("`base` must be an http(s) IRI");
            }
            for (char bad : new char[]{'<', '>', '"', '{', '}', '|', '\\', '^', '`', ' '}) {
                if (trimmedBase.indexOf(bad) >= 0) {
                    throw AppException.validation(
                            "`base` contains characters that cannot appear in an IRI");
                }
            }
            String trimmed = trimEndMatches(trimmedBase, '/');
            return new Names(trimmed + "/kb/" + kbId + "/", '/');
        }
        return new Names("urn:utopia:kb:" + kbId + ":", ':');
    }

    private static String trimEndMatches(String s, char c) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == c) {
            end--;
        }
        return s.substring(0, end);
    }

    private String mint(String kind, String id) {
        return prefix + kind + sep + id;
    }

    /**
     * 导入进来的实体带着的外部 IRI：id → IRI。<b>导出原样写回</b>——文件里的
     * {@code http://example.org/data#Acme} 进来再出去还是它，另铸一个 URN 等于把它的
     * 对外身份丢了（类与属性同理，见 {@link #cls}）。IRI 非法的回落铸 URN。
     */
    private Map<UUID, String> entityIris = Map.of();

    public Names entityIris(Map<UUID, String> iris) {
        this.entityIris = Map.copyOf(iris);
        return this;
    }

    public String entity(UUID id) {
        String stored = entityIris.get(id);
        return stored != null && iriValid(stored) ? stored : mint("entity", id.toString());
    }

    public String fact(UUID id) {
        return mint("fact", id.toString());
    }

    public String derived(UUID id) {
        return mint("derived", id.toString());
    }

    public String document(UUID id) {
        return mint("document", id.toString());
    }

    public String rule(UUID id) {
        return mint("rule", id.toString());
    }

    /** 事实争议（0062）：{@code …:conflict:{uuid}}。 */
    public String factConflict(UUID id) {
        return mint("conflict", id.toString());
    }

    /** 公理违规发现（0062）：{@code …:violation:{uuid}}。 */
    public String axiomViolation(UUID id) {
        return mint("violation", id.toString());
    }

    /** SPARQL 快照里现行派生事实住的命名图：{@code …:graph:derived}（默认图里没有派生——推出来的不是谁断言的）。 */
    public String derivedGraph() {
        return mint("graph", "derived");
    }

    /**
     * 来源图：证据出自某个来源的现行断言事实住的命名图，{@code …:graph:source:{来源 id}}。
     * TriG 导出里是同名的 GRAPH 块。
     */
    public String sourceGraph(UUID sourceId) {
        return mint("graph", "source:" + sourceId);
    }

    /** 导入图：某次导入写进来的现行断言事实住的命名图，{@code …:graph:import:{导入 id}}。 */
    public String importGraph(UUID importId) {
        return mint("graph", "import:" + importId);
    }

    /**
     * 本体的约束写成 SHACL 时的形状 IRI（{@code OntologyShapes}）：{@code …:shape:class:{类 id}}、
     * {@code …:shape:property:{关系 id}}。按库铸、不用类与关系的 key——key 可以改，形状 IRI 不该跟着变。
     */
    public String shape(String kind, UUID id) {
        return mint("shape", kind + ":" + id);
    }

    /**
     * 本体自己长出来的类/关系用 <b>key</b> 而不是 uuid：key 是这个库内部就在用的标识
     * （UNIQUE (kb_id, key)，抽取提示词和 API 用的都是它），文件因此读得懂。
     * 导入来的一律用原 IRI；原 IRI 非法时回落 mint。
     */
    public String cls(ExportClass c) {
        return c.iri() != null && iriValid(c.iri()) ? c.iri() : mint("class", c.key());
    }

    public String relation(ExportRelation r) {
        return r.iri() != null && iriValid(r.iri()) ? r.iri() : mint("relation", r.key());
    }

    /** Rust NamedNode::new 的合法性判定对等：Jena 的 createURI 对非法 IRI 抛异常——回落 mint。 */
    private static boolean iriValid(String iri) {
        try {
            org.apache.jena.rdf.model.ResourceFactory.createResource(iri);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 本系统铸的 IRI 反解出来的三段：哪个库、哪一类、哪一个 id。 */
    public record Own(UUID kbId, String kind, UUID id) {
    }

    /**
     * 本系统铸的 IRI 的反解（{@link #mint} 的逆）：{@code {前缀}{kind}{分隔}{uuid}}，前缀是
     * URN 或 {@code {base}/kb/{kbId}/}。只认 entity 与 fact 两类——导入自己的导出时靠它认出
     * 「这就是本库的那一行」；类与关系铸的是 key 不是 uuid，另有按 key 的查法。
     *
     * <p>库的 id 段照样带出来，由调用方比对是不是目标库：别的库导出的文件里也有这种形状的
     * IRI，它的 id 在本库不存在，不能当本库的行沿用。
     */
    private static final java.util.regex.Pattern OWN = java.util.regex.Pattern.compile(
            "(?:urn:utopia:kb:|/kb/)([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})"
                    + "[:/](entity|fact)[:/]([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})$");

    /** 不是本系统铸的两种形状回 null。 */
    public static Own own(String iri) {
        if (iri == null) {
            return null;
        }
        java.util.regex.Matcher m = OWN.matcher(iri);
        if (!m.find()) {
            return null;
        }
        try {
            return new Own(UUID.fromString(m.group(1)), m.group(2), UUID.fromString(m.group(3)));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** 本系统铸的词表 IRI 反解出来的三段：哪个库、类还是关系、key。 */
    public record OwnTerm(UUID kbId, String kind, String key) {
    }

    private static final java.util.regex.Pattern DERIVED_GRAPH = java.util.regex.Pattern.compile(
            "(?:urn:utopia:kb:[0-9a-fA-F-]{36}|/kb/[0-9a-fA-F-]{36})[:/]graph[:/]derived$");

    /** 是不是某个库的派生图（{@link #derivedGraph} 的两种铸法）：导入时里面的三元组不导，落完重新推导。 */
    public static boolean isDerivedGraph(String iri) {
        return iri != null && DERIVED_GRAPH.matcher(iri).find();
    }

    /**
     * 本系统给「自己长出来的」类与关系铸的 IRI 的反解（{@link #cls} / {@link #relation} 的
     * 回落支）：{@code {前缀}class|relation{分隔}{key}}。库的 id 段照样带出来，由调用方比对。
     */
    private static final java.util.regex.Pattern OWN_TERM = java.util.regex.Pattern.compile(
            "(?:urn:utopia:kb:|/kb/)([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})"
                    + "[:/](class|relation)[:/]([^:/#]+)$");

    /** 不是本系统铸的词表 IRI 回 null。 */
    public static OwnTerm ownTerm(String iri) {
        if (iri == null) {
            return null;
        }
        java.util.regex.Matcher m = OWN_TERM.matcher(iri);
        if (!m.find()) {
            return null;
        }
        try {
            return new OwnTerm(UUID.fromString(m.group(1)), m.group(2), m.group(3));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
