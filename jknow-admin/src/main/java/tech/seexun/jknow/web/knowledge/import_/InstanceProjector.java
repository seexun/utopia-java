package tech.seexun.jknow.web.knowledge.import_;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.Triple;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.riot.system.StreamRDF;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.web.knowledge.import_.OwlProjector.RdfFormat;

/**
 * RDF 文件里的实例数据：解析，认出哪些资源是实例，把它们的 triple 归成「实体 + 事实」。
 * <b>只解析与分类</b>——不查库、不对本体，那是 {@link EntityImportPlanner} 的事。
 *
 * <p>与 {@link OwlProjector} 分工：那个读词表（类、属性、公理），这个读词表之外的东西。
 * 一个文件两层都写在里面时两个投影各取各的。
 *
 * <p>什么不算实例：文件里声明成类 / 属性 / 数据类型 / 形状的资源（词表那一半）；
 * 具体化语句（rdf:Statement——导出把区间与出处挂在它上面，这里不读）；空白节点。
 * {@code owl:NamedIndividual}、{@code owl:Thing} 是声明不是类，不当类型。
 */
public final class InstanceProjector {

    private InstanceProjector() {
    }

    /**
     * 一期认的上限。本体那边 8 MB 是因为「再大多半是传错了东西」；实例数据大是正当的，
     * 但一期整个计划算在内存里，超过这个数明确拒绝，不悄悄截断。
     */
    public static final int MAX_TRIPLES = 500_000;

    private static final String RDF_NS = "http://www.w3.org/1999/02/22-rdf-syntax-ns#";
    private static final String RDF_TYPE = RDF_NS + "type";
    private static final String RDF_STATEMENT = RDF_NS + "Statement";
    private static final String RDFS_LABEL = "http://www.w3.org/2000/01/rdf-schema#label";
    private static final String OWL = "http://www.w3.org/2002/07/owl#";
    private static final String XSD_STRING = "http://www.w3.org/2001/XMLSchema#string";

    /** 字面量：原文、语言标记（小写，可空）、数据类型 IRI（可空 = 普通字符串）。 */
    public record Literal(String lexical, String lang, String datatype) {
    }

    /** 一个名字（rdfs:label）：文本与语言标记。 */
    public record Label(String text, String lang) {
    }

    /** 一条实例事实：主语 IRI、谓词 IRI、宾语（实体 IRI 或字面量，二选一）。 */
    public record InstanceFact(String subject, String predicate, String objectIri,
                               Literal value) {
    }

    /**
     * 文件里的一个实例资源：名字与类型都按出现顺序。只被引用、自己没有任何 triple 的资源
     * 也在这里（两份名单都空）。
     */
    public record Instance(String iri, List<Label> labels, List<String> types) {
    }

    /**
     * 一次投影。{@code skipped} 是<b>报告</b>不是错误：解析得出来、但这里就不读的三元组
     * 按原因计数（空白节点、具体化语句）；对不上本体的那些在计划里另有计数。
     */
    public record Projection(List<Instance> instances, List<InstanceFact> facts,
                             Set<String> vocabulary, Map<String, Integer> skipped,
                             int triples) {

        public Projection {
            instances = List.copyOf(instances);
            facts = List.copyOf(facts);
            vocabulary = Set.copyOf(vocabulary);
            skipped = Map.copyOf(skipped);
        }
    }

    /** 解析出来的三元组，原文保真：宾语三种形态都留着。 */
    private record Raw(String subject, String predicate, String objectIri, Literal literal,
                       String objectBlank) {
    }

    /** 超过上限时从解析回调里抛出来，外面换成 422。 */
    private static final class TooMany extends RuntimeException {
        private static final long serialVersionUID = 1L;

        TooMany() {
            super(null, null, false, false);
        }
    }

    public static Projection project(byte[] bytes, RdfFormat format) {
        return project(bytes, format, MAX_TRIPLES);
    }

    /** {@code maxTriples} 只是测试用的口子：上限的语义（正好到线不算超）在这里断言。 */
    static Projection project(byte[] bytes, RdfFormat format, int maxTriples) {
        List<Raw> raw = new ArrayList<>();
        try {
            read(bytes, format, raw, maxTriples);
        } catch (RuntimeException e) {
            for (Throwable t = e; t != null; t = t.getCause()) {
                if (t instanceof TooMany) {
                    throw AppException.invalid("too_many_triples",
                            "The file has more than " + maxTriples + " triples");
                }
            }
            throw AppException.invalidDetail("bad_rdf_file", "Could not parse this RDF file",
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        return classify(raw);
    }

    private static void read(byte[] bytes, RdfFormat format, List<Raw> out, int maxTriples) {
        StreamRDF sink = new StreamRDF() {
            @Override
            public void start() {
            }

            @Override
            public void triple(Triple t) {
                if (out.size() >= maxTriples) {
                    throw new TooMany();
                }
                Node subj = t.getSubject();
                String subject = subj.isURI() ? subj.getURI()
                        : "_:" + subj.getBlankNodeLabel();
                Node obj = t.getObject();
                String objectIri = null;
                Literal literal = null;
                String objectBlank = null;
                if (obj.isURI()) {
                    objectIri = obj.getURI();
                } else if (obj.isLiteral()) {
                    String lang = obj.getLiteralLanguage();
                    String datatype = obj.getLiteralDatatypeURI();
                    literal = new Literal(obj.getLiteralLexicalForm(),
                            lang == null || lang.isEmpty() ? null : lang.toLowerCase(),
                            // RDF 1.1 里 xsd:string 就是普通字符串
                            XSD_STRING.equals(datatype) ? null : datatype);
                } else {
                    objectBlank = "_:" + obj.getBlankNodeLabel();
                }
                out.add(new Raw(subject, t.getPredicate().getURI(), objectIri, literal,
                        objectBlank));
            }

            @Override
            public void quad(org.apache.jena.sparql.core.Quad q) {
                triple(q.asTriple());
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
        };
        RDFParser.create()
                .source(new ByteArrayInputStream(bytes))
                .lang(format == RdfFormat.TURTLE ? Lang.TURTLE : Lang.RDFXML)
                .base("urn:utopia:import")
                .parse(sink);
    }

    /** 文件里声明词表用的那几个类型：带其中任何一个的资源是词表，不是实例。 */
    private static final Set<String> VOCABULARY_TYPES = Set.of(
            OWL + "Class", "http://www.w3.org/2000/01/rdf-schema#Class",
            OWL + "ObjectProperty", OWL + "DatatypeProperty", OWL + "AnnotationProperty",
            RDF_NS + "Property", OWL + "FunctionalProperty",
            OWL + "InverseFunctionalProperty", OWL + "TransitiveProperty",
            OWL + "SymmetricProperty", OWL + "AsymmetricProperty", OWL + "IrreflexiveProperty",
            "http://www.w3.org/2000/01/rdf-schema#Datatype", OWL + "Datatype",
            OWL + "Restriction",
            "http://www.w3.org/ns/shacl#NodeShape", "http://www.w3.org/ns/shacl#PropertyShape",
            // 本体文件开头的那条声明（<词表> a owl:Ontology）：不是知识库里的一个东西
            OWL + "Ontology");

    /** 当类型写了也不算类型的：OWL 的声明性词汇；系统自己的导出里给公理违规记的账。 */
    private static final Set<String> NOT_A_TYPE = Set.of(
            OWL + "NamedIndividual", OWL + "Thing",
            // 系统的导出把「公理违规」（定义域 / 值域不符的审核项）也写成资源。它不是知识库里的
            // 一个东西：导回来时这些违规由落库后的公理检查重新检出、重新进审核。这里要是把它
            // 当了类型，每条违规就多出一个没类型的实体（2026-12-15 导出 → 导回实测）
            "urn:utopia:ns:AxiomViolation");

    /** 一个实例资源的积累态。 */
    private static final class Builder {
        private final List<Label> labels = new ArrayList<>();
        private final Set<String> types = new LinkedHashSet<>();
    }

    private static Projection classify(List<Raw> raw) {
        Set<String> vocabulary = new java.util.HashSet<>();
        Set<String> reified = new java.util.HashSet<>();
        for (Raw t : raw) {
            if (!RDF_TYPE.equals(t.predicate()) || t.objectIri() == null) {
                continue;
            }
            if (VOCABULARY_TYPES.contains(t.objectIri())) {
                vocabulary.add(t.subject());
            } else if (RDF_STATEMENT.equals(t.objectIri()) || (OWL + "Axiom").equals(t.objectIri())) {
                // 具体化语句的两种写法：rdf:Statement（W3C 具体化）与 owl:Axiom（OWL 2 的注释块）
                reified.add(t.subject());
            }
        }

        Map<String, Builder> instances = new LinkedHashMap<>();
        List<InstanceFact> facts = new ArrayList<>();
        Map<String, Integer> skipped = new TreeMap<>();
        for (Raw t : raw) {
            String s = t.subject();
            if (vocabulary.contains(s)) {
                continue;
            }
            if (reified.contains(s)) {
                skipped.merge("reified_statement", 1, Integer::sum);
                continue;
            }
            if (s.startsWith("_:")) {
                skipped.merge("blank_node", 1, Integer::sum);
                continue;
            }
            Builder b = instances.computeIfAbsent(s, k -> new Builder());
            if (RDF_TYPE.equals(t.predicate())) {
                if (t.objectIri() != null) {
                    if (!NOT_A_TYPE.contains(t.objectIri())) {
                        b.types.add(t.objectIri());
                    }
                } else if (t.objectBlank() != null) {
                    skipped.merge("blank_node", 1, Integer::sum);
                }
            } else if (RDFS_LABEL.equals(t.predicate())) {
                if (t.literal() != null) {
                    b.labels.add(new Label(t.literal().lexical(), t.literal().lang()));
                }
            } else if (t.objectBlank() != null) {
                skipped.merge("blank_node", 1, Integer::sum);
            } else {
                facts.add(new InstanceFact(s, t.predicate(), t.objectIri(), t.literal()));
                if (t.objectIri() != null && !vocabulary.contains(t.objectIri())
                        && !reified.contains(t.objectIri())) {
                    instances.computeIfAbsent(t.objectIri(), k -> new Builder());
                }
            }
        }
        List<Instance> out = new ArrayList<>(instances.size());
        for (Map.Entry<String, Builder> e : instances.entrySet()) {
            out.add(new Instance(e.getKey(), List.copyOf(e.getValue().labels),
                    List.copyOf(e.getValue().types)));
        }
        return new Projection(out, facts, vocabulary, skipped, raw.size());
    }
}
