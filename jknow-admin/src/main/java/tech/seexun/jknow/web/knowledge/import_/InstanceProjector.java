package tech.seexun.jknow.web.knowledge.import_;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.HashSet;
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
import org.apache.jena.sparql.core.Quad;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.web.knowledge.import_.OwlProjector.RdfFormat;
import tech.seexun.jknow.web.knowledge.shacl.Shacl;

/**
 * RDF 文件里的实例数据：解析，认出哪些资源是实例，把它们的 triple 归成「实体 + 事实」。
 * <b>只解析与分类</b>——不查库、不对本体，那是 {@link EntityImportPlanner} 的事。
 *
 * <p>与 {@link OwlProjector} 分工：那个读词表（类、属性、公理），这个读词表之外的东西。
 * 一个文件两层都写在里面时两个投影各取各的。
 *
 * <p>什么不算实例：文件里声明成类 / 属性 / 数据类型 / 形状的资源（词表那一半）；系统导出里
 * 的记录（文档、推理活动、争议、违规——{@link #RECORD_TYPES}）；{@code owl:Axiom} 注释块；
 * 空白节点。{@code owl:NamedIndividual}、{@code owl:Thing} 是声明不是类，不当类型。
 *
 * <p><b>{@code owl:sameAs} 是身份声明，不是事实</b>：两头都是实例资源的收进 {@link SameAs}，由计划
 * 并成一组（一个实体）；原系统没有这件事，从前这条三元组按「谓词不在本体里」丢掉。
 *
 * <p><b>具体化语句（rdf:Statement）收起来，不再跳过。</b>系统自己的导出把有效区间、置信度、
 * 记录与撤销时间、订正链、限定词都挂在它上面（RdfEmitter.emitFact）；从前这里整体跳过，
 * 导回来的只剩此刻的边，账全丢了。这里只把各字段原样收进 {@link Statement}，读不读、
 * 怎么落账是计划的事。原系统同样是跳过（utopia-0.1.0-rc9）——这是有意的偏离。
 *
 * <p><b>SKOS 的三种标签不当属性</b>（{@link SkosTerms}）：{@code skos:prefLabel} 与
 * {@code rdfs:label} 同等，进 {@link Instance#labels}；{@code skos:altLabel} 只进
 * {@link Instance#altLabels}（计划把它记成名字事实，不当主名字）；{@code skos:hiddenLabel}
 * 只计数（{@code hidden_label}）。概念方案上的 {@code dcterms:title} 是方案的名字。
 * {@code skos:Collection} 不做：它身上与指着它的三元组计 {@code skos_collection}。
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
    private static final String OWL_SAME_AS = OWL + "sameAs";
    private static final String XSD_STRING = "http://www.w3.org/2001/XMLSchema#string";
    private static final String PROV = "http://www.w3.org/ns/prov#";
    private static final String SCHEMA = "https://schema.org/";
    private static final String UTOPIA = "urn:utopia:ns:";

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
     * 也在这里（两份名单都空）。{@code altLabels} 是 SKOS 的 {@code skos:altLabel}：别名，
     * 不是主名字的候选。
     */
    public record Instance(String iri, List<Label> labels, List<String> types,
                           List<Label> altLabels) {
    }

    /** 一句身份声明：{@code 主语 owl:sameAs 宾语}，两头都是实例资源的 IRI。 */
    public record SameAs(String subject, String object) {
    }

    /**
     * 一条具体化语句：主谓宾与节点上的账本字段。缺的部分是 null（计划里报「不完整」）。
     * {@code proposedPredicate} 是本体没接住那条关系时导出留下的原话。
     */
    public record Statement(String iri, String subject, String predicate, String proposedPredicate,
                            String objectIri, Literal object, Meta meta) {
    }

    /**
     * 语句节点上的账本字段，与 {@code RdfEmitter.emitFact} 写的一一对应。字面量原样留着
     * （时间、置信度怎么读是计划的事）；没写的都是 null / false / 空表。
     *
     * @param evidenceDocuments 出处指向的文档数
     * @param quotes 引文条数
     * @param unhandled 认不出的谓词 → 次数：只报告，不当错误
     */
    public record Meta(Literal validFrom, String validFromPrecision, Literal validThrough,
                       String validThroughPrecision, boolean endedUnknown, Literal recordedAt,
                       Literal invalidatedAt, Literal confidence, boolean implied, boolean relative,
                       boolean derived, String supersedes, List<Qualifier> qualifiers,
                       int evidenceDocuments, int quotes, Map<String, Integer> unhandled) {
    }

    /** 语句上的一条限定词（边上的属性）：谓词是限定关系的 IRI，宾语是实体或字面量。 */
    public record Qualifier(String predicate, String objectIri, Literal object) {
    }

    /**
     * 一次投影。{@code skipped} 是<b>报告</b>不是错误：解析得出来、但这里就不读的三元组
     * 按原因计数（空白节点、owl:Axiom 块）；对不上本体的那些在计划里另有计数。
     * {@code labelLanguages}：实例名字上出现过的语言（主标签）→ 标签数。
     * {@code records}：系统导出里的记录类资源数，不当实例。
     * {@code sameAs}：{@code owl:sameAs} 的对（按文件里的顺序），计划把它们并成身份。
     */
    public record Projection(List<Instance> instances, List<InstanceFact> facts,
                             List<Statement> statements, Set<String> vocabulary,
                             Map<String, Integer> labelLanguages, int records,
                             Map<String, Integer> skipped, List<SameAs> sameAs, int triples) {

        public Projection {
            instances = List.copyOf(instances);
            facts = List.copyOf(facts);
            statements = List.copyOf(statements);
            vocabulary = Set.copyOf(vocabulary);
            sameAs = List.copyOf(sameAs);
            labelLanguages = Map.copyOf(labelLanguages);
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
        Map<String, Integer> skipped = new TreeMap<>();
        try {
            read(bytes, format, raw, maxTriples, skipped);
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
        return classify(raw, skipped);
    }

    private static void read(byte[] bytes, RdfFormat format, List<Raw> out, int maxTriples,
                             Map<String, Integer> skipped) {
        // 带图名的文件（TriG / N-Quads）里同一条三元组可能在好几张图里：只读一次
        Set<String> seen = format.quads() ? new HashSet<>() : null;
        Set<String> namedGraphs = new HashSet<>();
        StreamRDF sink = new StreamRDF() {
            @Override
            public void start() {
            }

            @Override
            public void triple(Triple t) {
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
                String key = subject + "|" + t.getPredicate().getURI() + "|" + objectIri + "|"
                        + (literal == null ? "" : literal.lexical() + "@" + literal.lang() + "^^"
                        + literal.datatype()) + "|" + objectBlank;
                if (seen != null && !seen.add(key)) {
                    return;
                }
                if (out.size() >= maxTriples) {
                    throw new TooMany();
                }
                out.add(new Raw(subject, t.getPredicate().getURI(), objectIri, literal, objectBlank));
            }

            @Override
            public void quad(Quad q) {
                // 命名图里的三元组并进默认图；本系统的派生图不导（落完重新推导）
                if (!OwlProjector.inNamedGraph(q, namedGraphs)) {
                    skipped.merge("derived_graph", 1, Integer::sum);
                    return;
                }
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
                .lang(format.lang())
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

    /** 当类型写了也不算类型的：OWL 的声明性词汇。 */
    private static final Set<String> NOT_A_TYPE = Set.of(OWL + "NamedIndividual", OWL + "Thing");

    /**
     * 系统导出里的记录：文档、推理活动、规则、事实争议、公理违规、命名图（TriG 里每张来源图 /
     * 导入图的图名）。它们是<b>关于这个库的账</b>，不是知识库里的实体。导回来时争议与违规由
     * 落库后的公理检查重新检出、重新进审核；从前只把 AxiomViolation 的类型挡掉，资源本身还是
     * 成了一个没类型的实体，文档节点更是带着文件名成了一个实体（2026-12-15 导出 → 导回实测）。
     * 原系统同样如此，这里一并改掉。
     */
    static final Set<String> RECORD_TYPES = Set.of(
            PROV + "Entity", PROV + "Activity",
            UTOPIA + "AxiomRule", UTOPIA + "BusinessRule",
            UTOPIA + "FactConflict", UTOPIA + "AxiomViolation", UTOPIA + "NamedGraph");

    /** 一个实例资源的积累态。 */
    private static final class Builder {
        private final List<Label> labels = new ArrayList<>();
        private final List<Label> altLabels = new ArrayList<>();
        private final Set<String> types = new LinkedHashSet<>();
    }

    /** 一条语句的积累态：主谓宾与账本字段。 */
    private static final class StatementBuilder {
        private final String iri;
        private String subject;
        private String predicate;
        private String proposedPredicate;
        private String objectIri;
        private Literal object;
        private Literal validFrom;
        private String validFromPrecision;
        private Literal validThrough;
        private String validThroughPrecision;
        private boolean endedUnknown;
        private Literal recordedAt;
        private Literal invalidatedAt;
        private Literal confidence;
        private boolean implied;
        private boolean relative;
        private boolean derived;
        private String supersedes;
        private int evidenceDocuments;
        private int quotes;
        private final List<Qualifier> qualifiers = new ArrayList<>();
        private final Map<String, Integer> unhandled = new TreeMap<>();

        private StatementBuilder(String iri) {
            this.iri = iri;
        }

        private void take(Raw t) {
            String p = t.predicate();
            Literal lit = t.literal();
            if (p.equals(RDF_NS + "subject")) {
                if (t.objectIri() != null) {
                    subject = t.objectIri();
                }
            } else if (p.equals(RDF_NS + "predicate")) {
                if (t.objectIri() != null) {
                    predicate = t.objectIri();
                }
            } else if (p.equals(RDF_NS + "object")) {
                // 宾语是空白节点时两头都是 null：具体化的三元组指着一个没有名字的东西
                objectIri = t.objectIri();
                object = lit;
            } else if (p.equals(UTOPIA + "proposedPredicate")) {
                proposedPredicate = lit == null ? null : lit.lexical();
            } else if (p.equals(SCHEMA + "validFrom")) {
                validFrom = lit;
            } else if (p.equals(UTOPIA + "validFromPrecision")) {
                validFromPrecision = lit == null ? null : lit.lexical();
            } else if (p.equals(SCHEMA + "validThrough")) {
                validThrough = lit;
            } else if (p.equals(UTOPIA + "validThroughPrecision")) {
                validThroughPrecision = lit == null ? null : lit.lexical();
            } else if (p.equals(UTOPIA + "endedUnknown")) {
                endedUnknown = flag(lit);
            } else if (p.equals(PROV + "generatedAtTime")) {
                recordedAt = lit;
            } else if (p.equals(PROV + "invalidatedAtTime")) {
                invalidatedAt = lit;
            } else if (p.equals(UTOPIA + "confidence")) {
                confidence = lit;
            } else if (p.equals(UTOPIA + "implied")) {
                implied = flag(lit);
            } else if (p.equals(UTOPIA + "relativeValue")) {
                relative = flag(lit);
            } else if (p.equals(UTOPIA + "derived")) {
                derived = flag(lit);
            } else if (p.equals(UTOPIA + "supersedes")) {
                supersedes = t.objectIri();
            } else if (p.equals(PROV + "wasDerivedFrom")) {
                if (t.objectIri() != null) {
                    evidenceDocuments++;
                }
            } else if (p.equals(UTOPIA + "quote")) {
                if (lit != null) {
                    quotes++;
                }
            } else if (p.equals(UTOPIA + "evidenceOrigin")) {
                // 引文从哪来（一句原文 / 一段看图描述）：只是出处的注脚，数在出处那笔账里
            } else if (p.equals(UTOPIA + "evidencePath")) {
                // 违规的证据链是 rdf:List，语句节点上不会出现；真出现了也只是记一笔
                unhandled.merge(p, 1, Integer::sum);
            } else if (lit == null && t.objectIri() == null) {
                // 宾语是空白节点：限定词指着一个没有名字的东西，不读
            } else {
                // 其余的谓词都当作边上的属性：是不是限定关系，计划里对着本体才知道；
                // 认不出的由计划报数
                qualifiers.add(new Qualifier(p, t.objectIri(), lit));
            }
        }

        private Statement build() {
            Meta meta = new Meta(validFrom, validFromPrecision, validThrough, validThroughPrecision,
                    endedUnknown, recordedAt, invalidatedAt, confidence, implied, relative, derived,
                    supersedes, List.copyOf(qualifiers), evidenceDocuments, quotes,
                    Map.copyOf(unhandled));
            return new Statement(iri, subject, predicate, proposedPredicate, objectIri, object,
                    meta);
        }

        private static boolean flag(Literal lit) {
            return lit != null && "true".equals(lit.lexical());
        }
    }

    private static Projection classify(List<Raw> raw, Map<String, Integer> skipped) {
        Set<String> vocabulary = new java.util.HashSet<>();
        Set<String> records = new java.util.HashSet<>();
        Set<String> axioms = new java.util.HashSet<>();
        Set<String> statementIris = new LinkedHashSet<>();
        Set<String> collections = new java.util.HashSet<>();
        Set<String> schemes = new java.util.HashSet<>();
        for (Raw t : raw) {
            if (!RDF_TYPE.equals(t.predicate()) || t.objectIri() == null) {
                continue;
            }
            if (VOCABULARY_TYPES.contains(t.objectIri())) {
                vocabulary.add(t.subject());
            } else if (RECORD_TYPES.contains(t.objectIri())) {
                records.add(t.subject());
            } else if (SkosTerms.COLLECTIONS.contains(t.objectIri())) {
                // SKOS 的集合不做：成员列表是空白节点的 rdf:List
                collections.add(t.subject());
            } else if (SkosTerms.SCHEME.equals(t.objectIri())) {
                // 方案上的 dcterms:title 是它的名字
                schemes.add(t.subject());
            } else if (RDF_STATEMENT.equals(t.objectIri())) {
                statementIris.add(t.subject());
            } else if ((OWL + "Axiom").equals(t.objectIri())) {
                // OWL 2 的注释块（owl:Axiom）是另一种给三元组带备注的写法，系统不读
                axioms.add(t.subject());
            }
        }
        // SHACL 形状（类型写着形状的上面已进词表；不写类型的按形状谓词认）与挂在它们下面的空白节点
        // （属性形状、sh:or 的列表）：它们是这个库的约束，不是实例数据——导入收尾拿它们做校验
        // （ShaclService）。认法与预览数形状、校验取形状文档同一份规矩
        Set<String> shapeNodes = new java.util.HashSet<>();
        for (Raw t : raw) {
            if (Shacl.SHAPE_PREDICATES.contains(t.predicate())) {
                shapeNodes.add(t.subject());
            }
        }
        for (boolean grew = true; grew; ) {
            grew = false;
            for (Raw t : raw) {
                if (t.objectBlank() != null && shapeNodes.contains(t.subject())
                        && shapeNodes.add(t.objectBlank())) {
                    grew = true;
                }
            }
        }
        vocabulary.addAll(shapeNodes);

        Map<String, Builder> instances = new LinkedHashMap<>();
        Map<String, StatementBuilder> statements = new LinkedHashMap<>();
        Map<String, Integer> labelLanguages = new TreeMap<>();
        List<InstanceFact> facts = new ArrayList<>();
        List<SameAs> sameAs = new ArrayList<>();
        // 实例资源：词表、记录、注释块、语句、SKOS 集合之外的 IRI
        java.util.function.Predicate<String> instanceResource = iri -> iri != null
                && !vocabulary.contains(iri) && !records.contains(iri)
                && !axioms.contains(iri) && !statementIris.contains(iri)
                && !collections.contains(iri);
        for (Raw t : raw) {
            String s = t.subject();
            if (vocabulary.contains(s) || records.contains(s)) {
                continue;
            }
            if (collections.contains(s)) {
                skipped.merge("skos_collection", 1, Integer::sum);
                continue;
            }
            if (statementIris.contains(s)) {
                if (!RDF_TYPE.equals(t.predicate())) {
                    statements.computeIfAbsent(s, StatementBuilder::new).take(t);
                }
                continue;
            }
            if (axioms.contains(s)) {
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
            } else if (SkosTerms.ALT_LABEL.equals(t.predicate())) {
                // 别名：只进名字事实，不当主名字的候选
                if (t.literal() != null) {
                    b.altLabels.add(new Label(t.literal().lexical(), t.literal().lang()));
                } else {
                    skipped.merge("object_shape", 1, Integer::sum);
                }
            } else if (SkosTerms.HIDDEN_LABEL.equals(t.predicate())) {
                // 隐藏标签是给检索用的拼写变体，不是名字：只计数
                skipped.merge("hidden_label", 1, Integer::sum);
            } else if ((RDFS_LABEL.equals(t.predicate()) || SkosTerms.PREF_LABEL.equals(t.predicate())
                    || (SkosTerms.TITLE.equals(t.predicate()) && schemes.contains(s)))
                    && t.literal() != null) {
                Label label = new Label(t.literal().lexical(), t.literal().lang());
                b.labels.add(label);
                if (label.lang() != null) {
                    // 主标签：zh-hant / zh-cn 都算中文
                    labelLanguages.merge(label.lang().split("-", 2)[0], 1, Integer::sum);
                }
            } else if (t.objectBlank() != null) {
                skipped.merge("blank_node", 1, Integer::sum);
            } else if (OWL_SAME_AS.equals(t.predicate())) {
                // 身份声明：两头都是实例才并成一组。宾语是词表里的概念（拿类当实例用）与
                // 其余形状的都导不进，报数同普通事实
                if (t.objectIri() == null) {
                    skipped.merge("object_shape", 1, Integer::sum);
                } else if (vocabulary.contains(t.objectIri())) {
                    skipped.merge("vocabulary_object", 1, Integer::sum);
                } else if (!instanceResource.test(t.objectIri())) {
                    skipped.merge("object_shape", 1, Integer::sum);
                } else {
                    sameAs.add(new SameAs(s, t.objectIri()));
                    instances.computeIfAbsent(t.objectIri(), k -> new Builder());
                }
            } else if (collections.contains(t.objectIri())) {
                // 指着集合的（概念 → 集合）：集合不做，这条也接不上
                skipped.merge("skos_collection", 1, Integer::sum);
            } else {
                facts.add(new InstanceFact(s, t.predicate(), t.objectIri(), t.literal()));
                if (instanceResource.test(t.objectIri())) {
                    instances.computeIfAbsent(t.objectIri(), k -> new Builder());
                }
            }
        }

        List<Statement> out = new ArrayList<>(statements.size());
        for (StatementBuilder sb : statements.values()) {
            Statement st = sb.build();
            // 主宾两头都是实体（除非这条是派生出来的：落完重新推导，两头不必为它登记）
            if (!st.meta().derived()) {
                if (st.subject() != null && !records.contains(st.subject())
                        && !axioms.contains(st.subject()) && !statementIris.contains(st.subject())) {
                    instances.computeIfAbsent(st.subject(), k -> new Builder());
                }
                if (instanceResource.test(st.objectIri())) {
                    instances.computeIfAbsent(st.objectIri(), k -> new Builder());
                }
            }
            out.add(st);
        }

        List<Instance> ents = new ArrayList<>(instances.size());
        for (Map.Entry<String, Builder> e : instances.entrySet()) {
            ents.add(new Instance(e.getKey(), List.copyOf(e.getValue().labels),
                    List.copyOf(e.getValue().types), List.copyOf(e.getValue().altLabels)));
        }
        return new Projection(ents, facts, out, vocabulary, labelLanguages, records.size(),
                skipped, sameAs, raw.size());
    }
}
