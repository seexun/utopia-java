package tech.seexun.jknow.web.knowledge.import_;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
        // 空白节点三条：宾语是空白节点、那个空白节点自己的一条、主语是空白节点；
        // 具体化语句（四条，含它自己的类型）另算
        assertEquals(3, p.skipped().get("blank_node"));
        assertEquals(4, p.skipped().get("reified_statement"));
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
        // 本体声明带着标签也不是实体；注释块（owl:Axiom）与 rdf:Statement 一样当具体化语句
        // 整块跳过，它点到的 bluesea 不因此成实例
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
}
