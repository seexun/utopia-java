package tech.seexun.jknow.web.knowledge.import_;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.web.knowledge.import_.InstanceProjector.Instance;
import tech.seexun.jknow.web.knowledge.import_.InstanceProjector.InstanceFact;
import tech.seexun.jknow.web.knowledge.import_.InstanceProjector.Projection;
import tech.seexun.jknow.web.knowledge.import_.OwlProjector.RdfFormat;

/**
 * 实例投影（{@link InstanceProjector}）：文件里词表之外的三元组归成「实体 + 事实」。
 * 不查库、不对本体——这里全是纯函数断言。
 */
class InstanceProjectorTests {

    private static final String VOCAB = "http://example.org/vocab#";
    private static final String DATA = "http://example.org/data#";
    private static final String XSD = "http://www.w3.org/2001/XMLSchema#";

    private static final String TTL = """
            @prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
            @prefix owl: <http://www.w3.org/2002/07/owl#> .
            @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
            @prefix ex: <http://example.org/vocab#> .
            @prefix d: <http://example.org/data#> .

            ex:Company a owl:Class ; rdfs:label "公司" .
            ex:supplies a owl:ObjectProperty ; rdfs:domain ex:Company ; rdfs:range ex:Company .
            ex:founded a owl:DatatypeProperty ; rdfs:label "plain" , "typed"^^xsd:string .

            d:acme a ex:Company, owl:NamedIndividual, owl:Thing ;
                    rdfs:label "星辰智造"@ZH, "Acme"@en ;
                    ex:founded "2019"^^xsd:gYear ;
                    ex:supplies d:bluesea ;
                    ex:note [ rdfs:label "blank" ] .
            d:orphan ex:supplies d:acme .
            [] ex:supplies d:acme .
            [] a rdf:Statement ; rdf:subject d:acme ; rdf:predicate ex:supplies ;
               rdf:object d:bluesea .
            """;

    private static byte[] ttl() {
        return TTL.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void instances_labels_types_and_facts_are_sorted_out_from_the_vocabulary() {
        Projection p = InstanceProjector.project(ttl(), RdfFormat.TURTLE);

        // 词表那一半不算实例；实例按首次出现的顺序，只被引用的也在
        assertEquals(List.of(DATA + "acme", DATA + "bluesea", DATA + "orphan"),
                p.instances().stream().map(Instance::iri).toList());
        assertEquals(java.util.Set.of(VOCAB + "Company", VOCAB + "supplies", VOCAB + "founded"),
                p.vocabulary());

        Instance acme = p.instances().get(0);
        // 语言标记小写；声明性的类型（NamedIndividual、Thing）不当类型
        assertEquals(List.of(new InstanceProjector.Label("星辰智造", "zh"),
                new InstanceProjector.Label("Acme", "en")), acme.labels());
        assertEquals(List.of(VOCAB + "Company"), acme.types());

        Instance bluesea = p.instances().get(1);
        assertTrue(bluesea.labels().isEmpty() && bluesea.types().isEmpty(), "只被引用");

        assertEquals(List.of(
                        new InstanceFact(DATA + "acme", VOCAB + "founded", null,
                                new InstanceProjector.Literal("2019", null, XSD + "gYear")),
                        new InstanceFact(DATA + "acme", VOCAB + "supplies", DATA + "bluesea", null),
                        new InstanceFact(DATA + "orphan", VOCAB + "supplies", DATA + "acme", null)),
                p.facts());
        // 空白节点三条：宾语是空白节点、那个空白节点自己的一条、主语是空白节点。
        // 具体化语句四条（含它自己的类型）收进 statements，不再算跳过
        assertEquals(3, p.skipped().get("blank_node"));
        assertNull(p.skipped().get("reified_statement"));
        assertEquals(1, p.statements().size());
    }

    @Test
    void a_reified_statement_is_collected_with_its_ledger_fields_not_skipped() {
        String ttl = """
                @prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
                @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
                @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
                @prefix ex: <http://example.org/vocab#> .
                @prefix d: <http://example.org/data#> .
                @prefix utopia: <urn:utopia:ns:> .
                @prefix prov: <http://www.w3.org/ns/prov#> .
                @prefix schema: <https://schema.org/> .

                d:acme rdfs:label "Acme" ; ex:ceo d:zhang .
                <urn:utopia:kb:k:fact:1> a rdf:Statement ;
                    rdf:subject d:acme ; rdf:predicate ex:ceo ; rdf:object d:zhang ;
                    schema:validFrom "2019"^^xsd:gYear ; schema:validThrough "2021-06"^^xsd:gYearMonth ;
                    prov:generatedAtTime "2024-03-01T10:00:00Z"^^xsd:dateTime ;
                    prov:invalidatedAtTime "2024-05-01T10:00:00Z"^^xsd:dateTime ;
                    utopia:confidence "0.80"^^xsd:decimal ; utopia:implied true ;
                    utopia:supersedes <urn:utopia:kb:k:fact:0> ;
                    prov:wasDerivedFrom <urn:utopia:kb:k:document:d> ;
                    utopia:quote "张三任 CEO" ; ex:amount 1200 .
                <urn:utopia:kb:k:derived:2> a rdf:Statement ;
                    rdf:subject d:acme ; rdf:predicate ex:ceo ; rdf:object d:zhang ;
                    utopia:derived true ; prov:wasGeneratedBy <urn:utopia:kb:k:rule:r> .
                [] a rdf:Statement ; rdf:subject d:acme ; rdf:predicate ex:note ;
                   rdf:object "half told" .
                """;
        Projection p = InstanceProjector.project(ttl.getBytes(StandardCharsets.UTF_8),
                RdfFormat.TURTLE);

        // 三条语句按出现顺序；没有一条算跳过
        assertEquals(3, p.statements().size());
        assertNull(p.skipped().get("reified_statement"));
        assertTrue(p.skipped().isEmpty(), p.skipped().toString());

        InstanceProjector.Statement s = p.statements().get(0);
        assertEquals("urn:utopia:kb:k:fact:1", s.iri());
        assertEquals(DATA + "acme", s.subject());
        assertEquals(VOCAB + "ceo", s.predicate());
        assertEquals(DATA + "zhang", s.objectIri());
        InstanceProjector.Meta meta = s.meta();
        assertEquals("2019", meta.validFrom().lexical());
        assertEquals(XSD + "gYear", meta.validFrom().datatype());
        assertEquals("2021-06", meta.validThrough().lexical());
        assertEquals("2024-03-01T10:00:00Z", meta.recordedAt().lexical());
        assertEquals("2024-05-01T10:00:00Z", meta.invalidatedAt().lexical());
        assertEquals("0.80", meta.confidence().lexical());
        assertTrue(meta.implied());
        assertFalse(meta.derived());
        assertFalse(meta.relative());
        assertEquals("urn:utopia:kb:k:fact:0", meta.supersedes());
        assertEquals(1, meta.evidenceDocuments());
        assertEquals(1, meta.quotes());
        // 其余谓词都当作边上的属性：是不是限定关系，计划里对着本体才知道
        assertEquals(List.of(new InstanceProjector.Qualifier(VOCAB + "amount", null,
                        new InstanceProjector.Literal("1200", null, XSD + "integer"))),
                meta.qualifiers());
        assertTrue(meta.unhandled().isEmpty());

        assertTrue(p.statements().get(1).meta().derived(), "派生语句带着标记，读不读由计划定");
        assertTrue(p.statements().get(2).iri().startsWith("_:"), "匿名语句也是语句");
        assertFalse(p.statements().get(2).meta().derived());

        // 纯三元组与语句并存时两样都留着（同一条只导一次是计划的事）；
        // 语句的主宾两头登记成实例：被指到的 zhang 是新登记的那个
        assertEquals(1, p.facts().size());
        assertEquals(List.of(DATA + "acme", DATA + "zhang"),
                p.instances().stream().map(Instance::iri).toList());
    }

    @Test
    void records_of_the_system_export_are_not_instances() {
        // 系统的导出还带着四样记录：文档、推理活动 / 规则、事实争议、公理违规。
        // 它们是关于这个库的账，不是知识库里的实体——从前文档节点带着文件名成一个没类型的实体
        String ttl = """
                @prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
                @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
                @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
                @prefix ex: <http://example.org/vocab#> .
                @prefix d: <http://example.org/data#> .
                @prefix utopia: <urn:utopia:ns:> .
                @prefix prov: <http://www.w3.org/ns/prov#> .

                <urn:utopia:kb:k:document:d1> a prov:Entity ; rdfs:label "report.pdf" ;
                    utopia:externalKey "src-7" ; prov:generatedAtTime "2024-03-01T10:00:00Z"^^xsd:dateTime .
                <urn:utopia:kb:k:rule:r> a prov:Activity, utopia:AxiomRule ; rdfs:label "inverse" ;
                    utopia:axiomKind "inverse" .
                <urn:utopia:kb:k:conflict:c> a utopia:FactConflict ;
                    utopia:priorStatement <urn:utopia:kb:k:fact:1> ;
                    utopia:incomingStatement <urn:utopia:kb:k:fact:2> .
                <urn:utopia:kb:k:violation:v> a utopia:AxiomViolation ; utopia:kind "signature" ;
                    utopia:onStatement <urn:utopia:kb:k:fact:1> .
                <urn:utopia:kb:k:business:b> a utopia:BusinessRule ; rdfs:label "headcount band" .
                d:acme a ex:Company ; rdfs:label "Acme" .
                """;
        Projection p = InstanceProjector.project(ttl.getBytes(StandardCharsets.UTF_8),
                RdfFormat.TURTLE);
        assertEquals(List.of(DATA + "acme"), p.instances().stream().map(Instance::iri).toList(),
                p.instances().toString());
        assertEquals(5, p.records());
        assertTrue(p.facts().isEmpty());
        assertTrue(p.statements().isEmpty());
        assertTrue(p.skipped().isEmpty());
    }

    @Test
    void label_languages_are_primary_subtags_with_counts() {
        String ttl = """
                @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
                @prefix d: <http://example.org/data#> .

                d:a rdfs:label "甲"@zh-hant, "A"@en .
                d:b rdfs:label "乙"@zh-cn, "B", "b"@en-GB .
                """;
        Projection p = InstanceProjector.project(ttl.getBytes(StandardCharsets.UTF_8),
                RdfFormat.TURTLE);
        // zh-hant / zh-cn 都算中文；无语言标记的不计
        assertEquals(java.util.Map.of("zh", 2, "en", 2), p.labelLanguages());
    }

    @Test
    void plain_literals_have_no_datatype_even_when_written_as_xsd_string() {
        Projection p = InstanceProjector.project(ttl(), RdfFormat.TURTLE);
        // 词表的 label 归本体那一半，这里没有对应的实例事实——换个只有实例的文件看字面量
        String ttl = """
                @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
                <http://example.org/data#a> <http://example.org/vocab#p> "typed"^^xsd:string , "plain" .
                """;
        Projection q = InstanceProjector.project(ttl.getBytes(StandardCharsets.UTF_8),
                RdfFormat.TURTLE);
        assertEquals(2, q.facts().size());
        for (InstanceFact f : q.facts()) {
            assertNull(f.value().datatype());
        }
        assertTrue(p.facts().get(0).value().datatype().endsWith("gYear"));
    }

    @Test
    void n_triples_and_rdf_xml_parse_to_the_same_instances() {
        String nt = "<" + DATA + "acme> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> <"
                + VOCAB + "Company> .\n"
                + "<" + DATA + "acme> <http://www.w3.org/2000/01/rdf-schema#label> \"Acme\" .\n";
        assertEquals(RdfFormat.TURTLE, OwlProjector.detect("data.nt", nt.getBytes(StandardCharsets.UTF_8)));
        Projection n = InstanceProjector.project(nt.getBytes(StandardCharsets.UTF_8), RdfFormat.TURTLE);
        assertEquals(1, n.instances().size());
        assertEquals("Acme", n.instances().get(0).labels().get(0).text());

        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                         xmlns:rdfs="http://www.w3.org/2000/01/rdf-schema#"
                         xmlns:ex="http://example.org/vocab#">
                  <rdf:Description rdf:about="http://example.org/data#acme">
                    <rdf:type rdf:resource="http://example.org/vocab#Company"/>
                    <rdfs:label xml:lang="zh">星辰智造</rdfs:label>
                  </rdf:Description>
                </rdf:RDF>
                """;
        assertEquals(RdfFormat.RDFXML, OwlProjector.detect("data.rdf",
                xml.getBytes(StandardCharsets.UTF_8)));
        Projection x = InstanceProjector.project(xml.getBytes(StandardCharsets.UTF_8),
                RdfFormat.RDFXML);
        assertEquals(List.of(new InstanceProjector.Label("星辰智造", "zh")),
                x.instances().get(0).labels());
    }

    @Test
    void an_unparseable_file_and_an_oversized_one_are_refused_with_their_own_codes() {
        AppException bad = assertThrows(AppException.class, () -> InstanceProjector.project(
                "this is not rdf {{{".getBytes(StandardCharsets.UTF_8), RdfFormat.TURTLE));
        assertEquals("bad_rdf_file", bad.code().orElse(null));

        String four = "<" + DATA + "a> <" + VOCAB + "p> \"v\" .\n"
                + "<" + DATA + "b> <" + VOCAB + "p> \"v\" .\n"
                + "<" + DATA + "c> <" + VOCAB + "p> \"v\" .\n"
                + "<" + DATA + "d> <" + VOCAB + "p> \"v\" .\n";
        // 上限按参数给（生产是 MAX_TRIPLES）：第五条才算超，正好到线的不算
        assertEquals(4, InstanceProjector.project(four.getBytes(StandardCharsets.UTF_8),
                RdfFormat.TURTLE, 4).triples());
        AppException tooMany = assertThrows(AppException.class,
                () -> InstanceProjector.project(four.getBytes(StandardCharsets.UTF_8),
                        RdfFormat.TURTLE, 3));
        assertEquals("too_many_triples", tooMany.code().orElse(null));
    }

    @Test
    void the_ontology_header_and_annotated_axioms_are_vocabulary_not_instances() {
        String ttl = """
                @prefix owl: <http://www.w3.org/2002/07/owl#> .
                @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
                @prefix ex: <http://example.org/vocab#> .
                @prefix d: <http://example.org/data#> .

                <http://example.org/vocab> a owl:Ontology ; rdfs:label "供货词表" .
                d:acme rdfs:label "Acme" .
                [] a owl:Axiom ; owl:annotatedSource d:acme ; owl:annotatedProperty ex:supplies ;
                   owl:annotatedTarget d:bluesea ; rdfs:comment "据公告" .
                """;
        Projection p = InstanceProjector.project(ttl.getBytes(StandardCharsets.UTF_8),
                RdfFormat.TURTLE);
        // 本体声明带着标签也不是实体；注释块（owl:Axiom）系统不读，整块跳过，
        // 它点到的 bluesea 不因此成实例（rdf:Statement 是另一回事：收进 statements）
        assertEquals(List.of(DATA + "acme"), p.instances().stream().map(Instance::iri).toList());
        assertEquals(java.util.Set.of("http://example.org/vocab"), p.vocabulary());
        assertEquals(5, p.skipped().get("reified_statement"));
        assertTrue(p.facts().isEmpty());
    }

    @Test
    void a_violation_record_from_the_system_export_is_not_a_type() {
        // 系统的导出把公理违规（审核项）也写成资源：它的类型不算类型，没标签也没进会导的事实，
        // 计划器也就不把它建成实体（落库后的公理检查会重新检出这些违规）
        String ttl = """
                @prefix ex: <http://example.org/vocab#> .
                @prefix d: <http://example.org/data#> .
                @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
                @prefix utopia: <urn:utopia:ns:> .

                d:acme a ex:Company ; rdfs:label "Acme" .
                <urn:utopia:kb:k:violation:1> a utopia:AxiomViolation ;
                    utopia:kind "signature" ;
                    utopia:onStatement <urn:utopia:kb:k:fact:f> ;
                    utopia:criterion rdfs:range ;
                    utopia:onRelation ex:ceo .
                """;
        Projection p = InstanceProjector.project(ttl.getBytes(StandardCharsets.UTF_8),
                RdfFormat.TURTLE);
        assertTrue(p.instances().stream().allMatch(i -> i.types().isEmpty()
                || i.iri().equals(DATA + "acme")), p.instances().toString());
        // 普通的未知类型照旧是类型：这里只认系统自己的那一个
        assertEquals(List.of("http://example.org/vocab#Company"),
                p.instances().stream().filter(i -> i.iri().equals(DATA + "acme")).findFirst().orElseThrow().types());
    }

    @Test
    void owl_same_as_is_an_identity_claim_not_a_fact() {
        String ttl = """
                @prefix owl: <http://www.w3.org/2002/07/owl#> .
                @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
                @prefix ex: <http://example.org/vocab#> .
                @prefix d: <http://example.org/data#> .

                ex:Company a owl:Class ; owl:sameAs ex:Enterprise .
                d:acme rdfs:label "星辰智造" ; owl:sameAs d:xingchen , ex:Company , "not an IRI" .
                d:wd owl:sameAs d:acme .
                d:zhang owl:sameAs [ ] .
                """;
        Projection p = InstanceProjector.project(ttl.getBytes(StandardCharsets.UTF_8),
                RdfFormat.TURTLE);
        // 两头都是实例的收起来（文件里的顺序）；被指到的 IRI 也进实例名单
        assertEquals(List.of(new InstanceProjector.SameAs(DATA + "acme", DATA + "xingchen"),
                new InstanceProjector.SameAs(DATA + "wd", DATA + "acme")), p.sameAs());
        assertEquals(List.of(DATA + "acme", DATA + "xingchen", DATA + "wd", DATA + "zhang"),
                p.instances().stream().map(Instance::iri).toList());
        // 宾语形状不对的报数，不并组：字面量；空白节点照旧记 blank_node；词表里的概念（拿类当实例用）
        assertEquals(1, p.skipped().get("object_shape"));
        assertEquals(1, p.skipped().get("vocabulary_object"));
        assertEquals(1, p.skipped().get("blank_node"));
        // 不再是一条「谓词不在本体里」的事实；词表资源之间的 sameAs 整句不投影
        assertTrue(p.facts().isEmpty(), p.facts().toString());
    }

    @Test
    void quad_formats_merge_their_named_graphs_and_skip_the_derived_graph() {
        String derived = "urn:utopia:kb:00000000-0000-7000-8000-000000000000:graph:derived";
        String trig = """
                @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
                @prefix ex: <http://example.org/vocab#> .
                @prefix d: <http://example.org/data#> .

                ex:Company a <http://www.w3.org/2002/07/owl#Class> ; rdfs:label "公司" .
                d:acme a ex:Company ; rdfs:label "星辰智造" ; ex:supplies d:bluesea .
                <http://example.org/graphs/g1> {
                    d:acme ex:supplies d:bluesea .
                    d:bluesea rdfs:label "蓝海能源" .
                }
                <%s> {
                    d:bluesea ex:supplies d:acme .
                }
                """.formatted(derived);
        byte[] bytes = trig.getBytes(StandardCharsets.UTF_8);
        assertEquals(RdfFormat.TRIG, OwlProjector.detect("a.trig", bytes));
        assertEquals(RdfFormat.TURTLE, OwlProjector.detect("a.ttl", bytes),
                "TriG 的开头与 Turtle 一模一样：带图名的两种只认扩展名");
        // N-Quads：同样的内容（图名写在每行末尾，省略即默认图）
        String nq = "<" + VOCAB + "Company> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> "
                + "<http://www.w3.org/2002/07/owl#Class> .\n"
                + "<" + DATA + "acme> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> <" + VOCAB + "Company> .\n"
                + "<" + DATA + "acme> <http://www.w3.org/2000/01/rdf-schema#label> \"星辰智造\" .\n"
                + "<" + DATA + "acme> <" + VOCAB + "supplies> <" + DATA + "bluesea> .\n"
                + "<" + DATA + "acme> <" + VOCAB + "supplies> <" + DATA + "bluesea> <http://example.org/graphs/g1> .\n"
                + "<" + DATA + "bluesea> <http://www.w3.org/2000/01/rdf-schema#label> \"蓝海能源\" <http://example.org/graphs/g1> .\n"
                + "<" + DATA + "bluesea> <" + VOCAB + "supplies> <" + DATA + "acme> <" + derived + "> .\n";
        assertEquals(RdfFormat.NQUADS, OwlProjector.detect("a.nq", nq.getBytes(StandardCharsets.UTF_8)));

        for (RdfFormat format : List.of(RdfFormat.TRIG, RdfFormat.NQUADS)) {
            byte[] file = (format == RdfFormat.TRIG ? trig : nq).getBytes(StandardCharsets.UTF_8);
            Projection p = InstanceProjector.project(file, format);
            // 命名图里的与默认图合并、去重；本系统派生图里的那条不导，报数
            assertEquals(List.of(new InstanceFact(DATA + "acme", VOCAB + "supplies", DATA + "bluesea", null)),
                    p.facts(), format.toString());
            assertEquals(1, p.skipped().get("derived_graph"), format.toString());
            assertEquals(1, p.skipped().size(), format.toString());
            assertEquals(List.of(DATA + "acme", DATA + "bluesea"),
                    p.instances().stream().map(Instance::iri).toList(), format.toString());
            assertEquals(List.of(new InstanceProjector.Label("蓝海能源", null)),
                    p.instances().get(1).labels(), "命名图里的标签也算 " + format);
            // 词表那一半读到同一份：类在，命名图个数报出来
            assertEquals(1, OwlProjector.project(file, format).classes().size(), format.toString());
            assertEquals(1, OwlProjector.project(file, format).namedGraphs(), format.toString());
        }
    }
}
