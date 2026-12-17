package tech.seexun.jknow.web.knowledge.import_;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import tech.seexun.jknow.web.knowledge.import_.OwlProjector.OwlClass;
import tech.seexun.jknow.web.knowledge.import_.OwlProjector.OwlProperty;

/**
 * SKOS（《SKOS Simple Knowledge Organization System Reference》，W3C）的词表：<b>文件里用到哪些
 * 术语、库里缺哪些就补建哪些</b>——内建属性 {@code known_as} 的做法，按需建、不预先铺。
 *
 * <p><b>SKOS 当数据看，不加专用列。</b>概念（{@code skos:Concept}）与概念方案
 * （{@code skos:ConceptScheme}）是两个类；语义关系与映射关系是带公理的关系，定义域值域都是
 * 概念（方案上的那两条一头是方案）；记号与注释是文本属性。一个词表文件多半只写实例
 * （{@code x a skos:Concept; skos:prefLabel …; skos:broader y}），一条词表声明都没有——所以
 * {@link #supplement} 把文件用到的术语当成词表声明补进投影（{@link OwlProjector.OwlProjection}）：
 * 预览、落库、按 IRI 对齐、重导幂等都走 OWL 导入原来那一条路，不另开一条。文件自己声明了的
 * 以文件为准。
 *
 * <p>标签三种不当属性（{@link InstanceProjector}）：{@code skos:prefLabel} 与 {@code rdfs:label}
 * 同等（主名字按选定语言取）；{@code skos:altLabel} 只进别名——名字事实，不当主名字；
 * {@code skos:hiddenLabel} 只计数不导。{@code skos:Collection} / {@code memberList}（空白节点列表）
 * 不做，计 {@code skos_collection}。
 *
 * <p><b>文本属性在 OWL 里没说清</b>：SKOS 自己的词表把注释与三种标签声明成
 * {@code owl:AnnotationProperty} 与 {@code rdf:Property}——没说是对象属性还是数据属性（只有
 * {@code notation} 是 DatatypeProperty）。{@link OwlProjector} 对没说清的属性看值域定通道，值域也
 * 没有就当关系；那样装完词表，数据里的定义文本全成了「宾语形状不对」。所以 SKOS 的文本属性，文件
 * 没明确声明成对象属性的，一律按文本属性投影（{@link #isTextProperty}）。

 * <p><b>文本属性的定义域是补出来的</b>：SKOS 自己的词表里 {@code notation} 与各种注释都不写
 * {@code rdfs:domain}，而库里的属性必须挂在类上——不补就建不出来，记号与注释全落空。文件声明了
 * 而没写的，这里按 SKOS 的语义约束补成「概念」（只填空白，文件写了的不动）。先装词表再导数据的
 * 也走得通：词表里没写 domain 的属性当初就建不出来，数据文件的导入按补建那条路把它建出来。
 *
 * <p>关系上的公理照 SKOS 词表自己的声明：{@code related}、{@code closeMatch}、
 * {@code relatedMatch} 对称；{@code exactMatch} 对称且传递；{@code broader} / {@code narrower}、
 * {@code broadMatch} / {@code narrowMatch}、{@code hasTopConcept} / {@code topConceptOf} 互逆。
 * 用到的关系连同它的逆一起补（逆声明要两头都在才连得上）。
 * <b>一处有意的偏离</b>：SKOS 只说 {@code broaderTransitive} 传递，这里把 {@code broader} 与
 * {@code narrower} 也标成传递——知识图谱里上位 / 下位要的是层级闭包（上位的上位也是上位），
 * 与 SPARQL 里走 {@code broaderTransitive} 得到的结果集一样；不标的话上位关系在图里只有一跳。
 */
public final class SkosTerms {

    public static final String NS = "http://www.w3.org/2004/02/skos/core#";

    public static final String CONCEPT = NS + "Concept";
    public static final String SCHEME = NS + "ConceptScheme";
    /** 两种集合。不做：成员列表是空白节点的 rdf:List，系统不存空白节点 */
    public static final Set<String> COLLECTIONS = Set.of(NS + "Collection", NS + "OrderedCollection");

    public static final String PREF_LABEL = NS + "prefLabel";
    public static final String ALT_LABEL = NS + "altLabel";
    public static final String HIDDEN_LABEL = NS + "hiddenLabel";
    /** 概念方案的名字：SKOS 没给方案专门的名字属性，惯例写 {@code dcterms:title} */
    public static final String TITLE = "http://purl.org/dc/terms/title";

    /** 三种标签。不当属性：prefLabel 与 rdfs:label 同等（主名字），altLabel 只进别名，hiddenLabel 只计数。 */
    private static final Set<String> LABELS = Set.of(PREF_LABEL, ALT_LABEL, HIDDEN_LABEL);

    private static final String CONCEPT_DESCRIPTION = "A SKOS concept: one unit of thought "
            + "(an idea, a meaning, a category) in a thesaurus or classification scheme.";
    private static final String SCHEME_DESCRIPTION = "A SKOS concept scheme: a set of concepts "
            + "grouped for a purpose, such as a thesaurus or a classification scheme. "
            + "A concept may belong to more than one scheme.";

    /** 一条文本属性（记号、注释一类）。定义域是概念，值是文本。 */
    record Text(String iri, String label, String description) {
    }

    static final List<Text> TEXTS = List.of(
            new Text(NS + "notation", "Notation",
                    "A notation of the concept: a code such as a classification number."),
            new Text(NS + "definition", "Definition", "A definition of the concept."),
            new Text(NS + "note", "Note", "A general note on the concept."),
            new Text(NS + "scopeNote", "Scope note", "A note on the intended scope of the concept."),
            new Text(NS + "example", "Example", "An example of the use of the concept."),
            new Text(NS + "changeNote", "Change note",
                    "A note about a change to the concept."),
            new Text(NS + "editorialNote", "Editorial note",
                    "A note for an editor, a maintainer or a curator of the vocabulary."),
            new Text(NS + "historyNote", "History note",
                    "A note about the past state or use of the concept."));

    /**
     * 一条关系。{@code inverseOf} 两头都写（逆是相互的，写明一头靠的是读取时归一，不如两头都说）；
     * {@code domain} / {@code range} 是 SKOS 自己的语义约束。
     */
    record Relation(String iri, String label, String description, boolean transitive,
                    boolean symmetric, String inverseOf, String domain, String range) {
    }

    static final List<Relation> RELATIONS = List.of(
            new Relation(NS + "broader", "Broader concept",
                    "Links a concept to a broader (more general) one. Transitive here: the hierarchy "
                            + "closes over the ancestors.", true, false, NS + "narrower",
                    CONCEPT, CONCEPT),
            new Relation(NS + "narrower", "Narrower concept",
                    "Links a concept to a narrower (more specific) one. The inverse of broader; "
                            + "transitive here.", true, false, NS + "broader", CONCEPT, CONCEPT),
            new Relation(NS + "related", "Related concept",
                    "Links a concept to an associatively related one (not hierarchical). Symmetric.",
                    false, true, null, CONCEPT, CONCEPT),
            new Relation(NS + "inScheme", "In scheme",
                    "The concept scheme a concept belongs to. A concept may be in several schemes.",
                    false, false, null, CONCEPT, SCHEME),
            new Relation(NS + "hasTopConcept", "Has top concept",
                    "A top-level concept of this scheme. The inverse of topConceptOf.",
                    false, false, NS + "topConceptOf", SCHEME, CONCEPT),
            new Relation(NS + "topConceptOf", "Top concept of",
                    "The scheme in which this concept is top-level. The inverse of hasTopConcept.",
                    false, false, NS + "hasTopConcept", CONCEPT, SCHEME),
            new Relation(NS + "exactMatch", "Exact match",
                    "A concept in another scheme that means exactly the same. Symmetric and transitive.",
                    true, true, null, CONCEPT, CONCEPT),
            new Relation(NS + "closeMatch", "Close match",
                    "A concept in another scheme that is closely related in meaning. Symmetric.",
                    false, true, null, CONCEPT, CONCEPT),
            new Relation(NS + "broadMatch", "Broad match",
                    "A concept in another scheme that is broader in meaning. The inverse of narrowMatch.",
                    false, false, NS + "narrowMatch", CONCEPT, CONCEPT),
            new Relation(NS + "narrowMatch", "Narrow match",
                    "A concept in another scheme that is narrower in meaning. The inverse of broadMatch.",
                    false, false, NS + "broadMatch", CONCEPT, CONCEPT),
            new Relation(NS + "relatedMatch", "Related match",
                    "A concept in another scheme that is associatively related. Symmetric.",
                    false, true, null, CONCEPT, CONCEPT));

    private SkosTerms() {
    }

    /**
     * 把文件用到、而投影里还没有的 SKOS 术语补进投影。类只补用得到的：有概念上的属性或关系就要
     * 「概念」这个类（它们挂在那上面）；用了方案、或有关系一头指着方案，才补「概念方案」。
     * 用到的关系<b>连同它的逆一起补</b>：逆声明要两头都在库里才连得上，只建一头它就落空。
     * 已经在投影里的（文件自己声明了）不动，它的逆也不替它补——文件没说有逆，就是没有。
     *
     * @param usedTypes       实例身上写过的 SKOS 类型
     * @param usedPredicates  实例身上用过的 SKOS 谓词
     * @return 补进去的术语的 IRI（类与属性）——它们带的公理是补出来的默认值，不是文件的声明
     */
    static Set<String> supplement(List<OwlClass> classes, List<OwlProperty> properties,
                                  Set<String> usedTypes, Set<String> usedPredicates) {
        Set<String> haveClasses = new HashSet<>();
        for (OwlClass c : classes) {
            haveClasses.add(c.iri());
        }
        Set<String> haveProps = new HashSet<>();
        for (OwlProperty p : properties) {
            haveProps.add(p.iri());
        }
        List<Relation> used = RELATIONS.stream()
                .filter(r -> usedPredicates.contains(r.iri()) && !haveProps.contains(r.iri())).toList();
        List<Relation> relations = RELATIONS.stream()
                .filter(r -> !haveProps.contains(r.iri()))
                .filter(r -> used.contains(r) || used.stream().anyMatch(
                        u -> r.iri().equals(u.inverseOf())))
                .toList();
        List<Text> texts = TEXTS.stream()
                .filter(t -> usedPredicates.contains(t.iri()) && !haveProps.contains(t.iri())).toList();

        boolean concept = usedTypes.contains(CONCEPT) || !relations.isEmpty() || !texts.isEmpty();
        // SKOS 自己的词表里文本属性不写 rdfs:domain（SKOS 不是 OWL 那种约束），库里的属性却必须挂在
        // 类上——不补就建不出来，记号与注释全落空。文件声明了而没写 domain 的，按 SKOS 的语义约束
        // 补成概念：只填空白，文件写了的不动（与 SHACL 形状给属性补 domain 同一个做法）
        for (int i = 0; i < properties.size(); i++) {
            OwlProperty p = properties.get(i);
            if (p.isDatatype() && p.domains().isEmpty() && usedPredicates.contains(p.iri())
                    && TEXTS.stream().anyMatch(t -> t.iri().equals(p.iri()))) {
                properties.set(i, new OwlProperty(p.iri(), p.key(), p.label(), p.description(), true,
                        p.functional(), p.inverseFunctional(), false, false, false, false,
                        null, null, null, List.of(CONCEPT), p.ranges(), p.rangesUnion(),
                        p.temporal(), p.unit(), p.datatype()));
                concept = true;
            }
        }
        boolean scheme = usedTypes.contains(SCHEME) || relations.stream().anyMatch(
                r -> r.domain().equals(SCHEME) || r.range().equals(SCHEME));
        // 类先于属性：属性的定义域要解析到类
        Set<String> added = new TreeSet<>();
        if (concept && !haveClasses.contains(CONCEPT)) {
            classes.add(new OwlClass(CONCEPT, OwlProjector.keyFromIriOrLabel(CONCEPT, null),
                    "Concept", CONCEPT_DESCRIPTION, List.of(), List.of(SCHEME)));
            added.add(CONCEPT);
        }
        if (scheme && !haveClasses.contains(SCHEME)) {
            classes.add(new OwlClass(SCHEME, OwlProjector.keyFromIriOrLabel(SCHEME, null),
                    "Concept scheme", SCHEME_DESCRIPTION, List.of(), List.of(CONCEPT)));
            added.add(SCHEME);
        }
        for (Relation r : relations) {
            properties.add(new OwlProperty(r.iri(), OwlProjector.keyFromIriOrLabel(r.iri(), null),
                    r.label(), r.description(), false, false, false, r.transitive(),
                    r.symmetric(), false, false, r.inverseOf(), null, null,
                    List.of(r.domain()), List.of(r.range()), false, null, null, null));
            added.add(r.iri());
        }
        for (Text t : texts) {
            properties.add(new OwlProperty(t.iri(), OwlProjector.keyFromIriOrLabel(t.iri(), null),
                    t.label(), t.description(), true, false, false, false, false, false, false,
                    null, null, null, List.of(CONCEPT), List.of(), false, null, null, null));
            added.add(t.iri());
        }
        return added;
    }

    /** 一个类是不是 SKOS 的概念或概念方案（导出时给这两类的实体多写一条 prefLabel）。 */
    public static boolean isSkosClass(String iri) {
        return CONCEPT.equals(iri) || SCHEME.equals(iri);
    }

    /**
     * 是不是 SKOS 的文本属性（记号、注释、标签）。SKOS 自己的词表把它们声明成 AnnotationProperty 与
     * rdf:Property——没说是对象还是数据；它们按 SKOS 的语义值都是文本，没写 range 也按属性走。
     */
    static boolean isTextProperty(String iri) {
        return LABELS.contains(iri) || TEXTS.stream().anyMatch(t -> t.iri().equals(iri));
    }
}
