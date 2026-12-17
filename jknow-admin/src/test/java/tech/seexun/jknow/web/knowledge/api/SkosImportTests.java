package tech.seexun.jknow.web.knowledge.api;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.vocabulary.OWL;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.web.knowledge.import_.OwlProjector;
import tech.seexun.jknow.web.knowledge.import_.OwlProjector.OwlClass;
import tech.seexun.jknow.web.knowledge.import_.OwlProjector.OwlProjection;
import tech.seexun.jknow.web.knowledge.import_.OwlProjector.OwlProperty;
import tech.seexun.jknow.web.knowledge.import_.OwlProjector.RdfFormat;
import tech.seexun.jknow.web.knowledge.import_.RdfImportService;
import tech.seexun.jknow.web.knowledge.import_.SkosTerms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/**
 * SKOS 词表当数据导（SkosTerms）：文件只写实例、一条词表声明都没有——用到的 SKOS 术语补成
 * 类 / 属性，概念与方案成实体，prefLabel / altLabel / dcterms:title 各归各位，集合不做；
 * 公理照 SKOS 的声明落下去（传递、对称、互逆），层级与对称在图里闭包；导出带 prefLabel、导回幂等。
 * 先装词表再导数据的也走得通——照 SKOS 自己的写法，注释与标签是 AnnotationProperty + rdf:Property，
 * 没写 domain：装词表时建不出来，数据的导入按补建那条路建出来。
 * 真库 + MockMvc 走完整的面。每例一座自拆的库。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SkosImportTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    private static final String OWNER_EMAIL = "t-skos-" + RUN + "@test.local";
    private static final String SKOS = SkosTerms.NS;
    private static final String EX = "http://example.org/skos#";
    private static final String OTHER = "http://other.org/felis";
    private static final String SCHEME = EX + "thesaurus";
    private static final String ANIMALS = EX + "animals";
    private static final String FELINES = EX + "felines";
    private static final String CATS = EX + "cats";
    private static final String DOGS = EX + "dogs";
    private static final String GROUP = EX + "group";

    /**
     * 一份词表：一个方案（名字写 dcterms:title）、四个概念（中英两种标签、别名、隐藏标签、
     * 记号、定义、一条范围注释）、层级（broader 与 narrower 各用了几次）、相关、精确匹配、一个集合。
     * 一条词表声明都没有。
     */
    private static final String THESAURUS = """
            @prefix skos: <%s> .
            @prefix dcterms: <http://purl.org/dc/terms/> .
            @prefix ex: <%s> .

            ex:thesaurus a skos:ConceptScheme ; dcterms:title "产业词表"@zh, "Industry Thesaurus"@en .

            ex:animals a skos:Concept ; skos:prefLabel "动物"@zh, "Animals"@en ;
                skos:altLabel "Fauna"@en, "兽类"@zh ; skos:hiddenLabel "beasts" ;
                skos:notation "1" ; skos:definition "能自己动的生物"@zh ;
                skos:topConceptOf ex:thesaurus ; skos:inScheme ex:thesaurus .

            ex:felines a skos:Concept ; skos:prefLabel "猫科"@zh, "Felines"@en ; skos:notation "2" ;
                skos:scopeNote "猫科动物的统称"@zh ;
                skos:broader ex:animals ; skos:inScheme ex:thesaurus .

            ex:cats a skos:Concept ; skos:prefLabel "猫"@zh, "Cats"@en ; skos:notation "2.1" ;
                skos:broader ex:felines ; skos:inScheme ex:thesaurus ;
                skos:related ex:dogs ; skos:exactMatch <%s> .

            ex:dogs a skos:Concept ; skos:prefLabel "狗"@zh, "Dogs"@en ; skos:notation "2.2" ;
                skos:inScheme ex:thesaurus .

            <%s> a skos:Concept ; skos:prefLabel "Felis"@en .

            ex:group a skos:Collection ; skos:member ex:cats, ex:dogs .
            """.formatted(SKOS, EX, OTHER, OTHER);

    @Autowired
    RdfImportService imports;

    private UUID orgId;
    private UUID ownerId;
    private UUID wsId;
    private final List<UUID> kbs = new ArrayList<>();

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-t-skos-" + RUN + "')", orgId);
        ownerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'SKOS Owner')", ownerId, orgId, OWNER_EMAIL);
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, ?)", wsId, orgId,
                "ws-t-skos-" + RUN);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'owner')",
                ownerId, wsId);
    }

    @AfterAll
    void cleanup() {
        for (UUID kb : kbs) {
            jdbc.update("DELETE FROM jobs WHERE payload->>'kb_id' = ?", kb.toString());
            jdbc.update("DELETE FROM knowledge_bases WHERE id = ?", kb);
        }
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?)", OWNER_EMAIL);
    }

    /** 每例一座自拆的库：例子之间不靠执行顺序。 */
    private UUID freshKb() {
        UUID kb = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, ?)",
                kb, wsId, "kb-t-skos-" + RUN);
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')", kb, ownerId);
        kbs.add(kb);
        return kb;
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private ApiTestBase.Resp preview(UUID kb, String filename, String text) throws Exception {
        var result = mockMvc.perform(multipart("/api/v1/kbs/" + kb + "/imports/preview")
                .file(new MockMultipartFile("file", filename, "text/turtle", bytes(text)))
                .accept(MediaType.APPLICATION_JSON).with(ruoyi(ownerId))).andReturn();
        String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return new ApiTestBase.Resp(result.getResponse().getStatus(),
                raw.isEmpty() ? null : mapper.readTree(raw), raw);
    }

    /** 导出是流式响应：MockMvc 里要等异步分发完才有正文。 */
    private String exportTtl(UUID kbId) throws Exception {
        var pending = mockMvc.perform(MockMvcRequestBuilders
                        .get("/api/v1/kbs/" + kbId + "/export?format=turtle").with(ruoyi(ownerId)))
                .andReturn();
        pending.getAsyncResult(30_000);
        var done = mockMvc.perform(MockMvcRequestBuilders.asyncDispatch(pending)).andReturn();
        assertEquals(200, done.getResponse().getStatus(),
                done.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return done.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private static OwlProjection project(String body) {
        return OwlProjector.project(bytes("@prefix skos: <" + SKOS + "> .\n"
                + "@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                + "@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .\n"
                + "@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n"
                + "@prefix ex: <" + EX + "> .\n" + body), RdfFormat.TURTLE);
    }

    private static List<String> classIris(List<OwlClass> classes) {
        return classes.stream().map(OwlClass::iri).toList();
    }

    private static List<String> propertyIris(List<OwlProperty> properties) {
        return properties.stream().map(OwlProperty::iri).toList();
    }

    private UUID entityByIri(UUID kb, String iri) {
        return jdbc.queryForObject("SELECT id FROM entities WHERE kb_id = ? AND iri = ?", UUID.class,
                kb, iri);
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    /** 断言的边有几条：文件里写的进 facts，推出来的在另一张表（derived_facts）。 */
    private long asserted(UUID kb, String subject, String key, String object) {
        return count("SELECT count(*) FROM facts f JOIN relation_types r ON r.id = f.predicate_id "
                + "JOIN entities s ON s.id = f.subject_id JOIN entities o ON o.id = f.object_id "
                + "WHERE f.kb_id = ? AND s.iri = ? AND r.key = ? AND o.iri = ? "
                + "AND f.invalidated_at IS NULL", kb, subject, key, object);
    }

    /** 图里此刻成不成立这条边：断言的（facts）与推出来的（derived_facts）都算。 */
    private boolean holds(UUID kb, String subject, String key, String object) {
        if (asserted(kb, subject, key, object) > 0) {
            return true;
        }
        return count("SELECT count(*) FROM derived_facts d "
                + "JOIN relation_types r ON r.id = d.predicate_id "
                + "JOIN entities s ON s.id = d.subject_id JOIN entities o ON o.id = d.object_id "
                + "WHERE d.kb_id = ? AND s.iri = ? AND r.key = ? AND o.iri = ? "
                + "AND d.invalidated_at IS NULL", kb, subject, key, object) > 0;
    }

    /** 一个实体在某个属性上的值（现行、任何一层），排好序比较。 */
    private List<String> values(UUID kb, String entityIri, String key) {
        List<String> out = jdbc.queryForList("SELECT f.object_value->>'value' FROM facts f "
                + "JOIN relation_types r ON r.id = f.predicate_id JOIN entities s ON s.id = f.subject_id "
                + "WHERE f.kb_id = ? AND s.iri = ? AND r.key = ? AND f.object_id IS NULL "
                + "AND f.invalidated_at IS NULL", String.class, kb, entityIri, key);
        java.util.Collections.sort(out);
        return out;
    }

    /** 一个实体此刻的名字（known_as 上的值事实）。 */
    private List<String> names(UUID kb, String entityIri) {
        return values(kb, entityIri, "known_as");
    }

    @Test
    void onlyTheTermsAFileUsesAreSupplementedAndDeclarationsWin() {
        // 用了概念上的关系：补「概念」这个类、那条关系与它的逆（逆声明要两头都在库里才连得上）；
        // 方案没人用，不补。prefLabel 是标签，不补东西
        OwlProjection hierarchy = project("ex:a a skos:Concept ; skos:prefLabel \"A\" ; skos:broader ex:b .\n");
        assertEquals(List.of(SkosTerms.CONCEPT), classIris(hierarchy.classes()));
        assertEquals(List.of(SKOS + "broader", SKOS + "narrower"), propertyIris(hierarchy.properties()));
        OwlProperty broader = hierarchy.properties().get(0);
        assertEquals("broader", broader.key());
        assertTrue(broader.transitive(), "层级闭包：broader 标成传递（有意的偏离，见 SkosTerms）");
        assertFalse(broader.symmetric());
        assertEquals(SKOS + "narrower", broader.inverseOf());
        assertEquals(List.of(SkosTerms.CONCEPT), broader.domains());
        assertEquals(List.of(SkosTerms.CONCEPT), broader.ranges());
        assertFalse(broader.isDatatype());
        assertTrue(hierarchy.properties().get(1).transitive());
        assertEquals(SKOS + "broader", hierarchy.properties().get(1).inverseOf());

        // 有关系一头指着方案才补「概念方案」：这里方案连类型都没写
        OwlProjection inScheme = project("ex:a a skos:Concept ; skos:inScheme ex:s .\n");
        assertEquals(List.of(SkosTerms.CONCEPT, SkosTerms.SCHEME), classIris(inScheme.classes()));
        assertEquals("concept_scheme", inScheme.classes().get(1).key());
        assertEquals(List.of(SkosTerms.CONCEPT), inScheme.classes().get(1).disjointWith(),
                "SKOS：概念与方案互斥");
        OwlProperty scheme = inScheme.properties().get(0);
        assertEquals(List.of(SkosTerms.CONCEPT), scheme.domains());
        assertEquals(List.of(SkosTerms.SCHEME), scheme.ranges());

        // 对称与传递照 SKOS 的声明
        OwlProjection mapping = project("ex:a skos:related ex:b ; skos:exactMatch ex:c ; skos:closeMatch ex:d .\n");
        assertEquals(List.of(SKOS + "related", SKOS + "exactMatch", SKOS + "closeMatch"),
                propertyIris(mapping.properties()));
        assertTrue(property(mapping, "related").symmetric());
        assertFalse(property(mapping, "related").transitive());
        assertTrue(property(mapping, "exactMatch").symmetric());
        assertTrue(property(mapping, "exactMatch").transitive());
        assertTrue(property(mapping, "closeMatch").symmetric());
        assertFalse(property(mapping, "closeMatch").transitive());

        // 文本属性：值是文本，定义域是概念
        OwlProjection notes = project("ex:a skos:notation \"1\" ; skos:definition \"d\" .\n");
        OwlProperty notation = property(notes, "notation");
        assertTrue(notation.isDatatype());
        assertEquals(List.of(SkosTerms.CONCEPT), notation.domains());
        assertTrue(notation.ranges().isEmpty());
        assertEquals(List.of(SkosTerms.CONCEPT), classIris(notes.classes()), "没写类型也要「概念」这个类挂着");

        // 照 SKOS 自己的写法：注释声明成 AnnotationProperty + rdf:Property，没说是对象还是数据——
        // 按 SKOS 的语义是文本属性，不因为没写 range 就当关系
        OwlProjection annotation = project("""
                skos:definition a owl:AnnotationProperty, rdf:Property ; rdfs:label "definition" .
                ex:a a skos:Concept ; skos:definition "d" .
                """);
        OwlProperty declaredNote = property(annotation, "definition");
        assertTrue(declaredNote.isDatatype());
        assertEquals(List.of(SkosTerms.CONCEPT), declaredNote.domains(), "没写的定义域补成概念");
        assertEquals("definition", declaredNote.key());
        // 标签也是这样声明的：是文本属性，不当关系建出来（名字另走 known_as，没人当属性用它就不补定义域）
        OwlProjection labels = project("skos:prefLabel a owl:AnnotationProperty, rdf:Property .\n");
        assertEquals(List.of(SKOS + "prefLabel"), propertyIris(labels.properties()));
        assertTrue(labels.properties().get(0).isDatatype());
        assertTrue(labels.properties().get(0).domains().isEmpty());

        // 文件自己声明了的以文件为准：不另建一条、不改它写的公理
        OwlProjection declared = project("""
                skos:broader a owl:ObjectProperty ; rdfs:label "up" .
                ex:a a skos:Concept ; skos:broader ex:b .
                """);
        assertEquals(List.of(SkosTerms.CONCEPT), classIris(declared.classes()));
        assertEquals(List.of(SKOS + "broader"), propertyIris(declared.properties()));
        assertEquals("up", declared.properties().get(0).label());
        assertFalse(declared.properties().get(0).transitive());
        assertNull(declared.properties().get(0).inverseOf());

        // 词表资源身上写的 SKOS 术语不算用到（那是 SKOS 词表自己的声明）
        OwlProjection schema = project("skos:Concept a owl:Class ; skos:definition \"A concept.\" .\n");
        assertEquals(List.of(SkosTerms.CONCEPT), classIris(schema.classes()));
        assertTrue(schema.properties().isEmpty(), "不因为词表自己身上的 skos:definition 去补属性");

        // 文件自己声明的文本属性没写 domain（SKOS 自己的词表就是这样）：定义域补成概念，标签以文件为准
        OwlProjection noDomain = project("""
                skos:notation a owl:DatatypeProperty ; rdfs:label "Notation" .
                ex:a a skos:Concept ; skos:notation "1" .
                """);
        assertEquals(List.of(SKOS + "notation"), propertyIris(noDomain.properties()));
        assertEquals("Notation", noDomain.properties().get(0).label());
        assertEquals(List.of(SkosTerms.CONCEPT), noDomain.properties().get(0).domains(),
                "没写的定义域补成概念");
        // 文件写了的不动
        OwlProjection ownDomain = project("""
                ex:Thing a owl:Class .
                skos:notation a owl:DatatypeProperty ; rdfs:domain ex:Thing .
                ex:a a ex:Thing ; skos:notation "1" .
                """);
        assertEquals(List.of(EX + "Thing"), ownDomain.properties().get(0).domains());
        assertEquals(List.of(EX + "Thing"), classIris(ownDomain.classes()), "与概念无关就不补「概念」");
    }

    private static OwlProperty property(OwlProjection proj, String local) {
        return proj.properties().stream().filter(p -> p.iri().equals(SKOS + local)).findFirst()
                .orElseThrow();
    }

    @Test
    void conceptsSchemesAndTheirFactsLandAsData() throws Exception {
        UUID kb = freshKb();

        // 预览：词表那一块列的是要补的 SKOS 术语；实例那一块按原因报数
        ApiTestBase.Resp preview = preview(kb, "thesaurus.ttl", THESAURUS);
        assertEquals(200, preview.status(), preview.raw());
        JsonNode ontology = preview.body().path("ontology");
        List<String> classes = new ArrayList<>();
        List<String> relations = new ArrayList<>();
        List<String> attributes = new ArrayList<>();
        ontology.path("classes").forEach(c -> {
            classes.add(c.path("key").asText());
            assertEquals("create", c.path("disposition").asText(), c.toString());
        });
        ontology.path("relations").forEach(r -> relations.add(r.path("key").asText()));
        ontology.path("attributes").forEach(a -> attributes.add(a.path("key").asText()));
        assertEquals(List.of("concept", "concept_scheme"), classes, preview.raw());
        // 用到的关系带着它们的逆：broader / narrower、topConceptOf / hasTopConcept
        assertEquals(List.of("broader", "narrower", "related", "in_scheme", "has_top_concept",
                "top_concept_of", "exact_match"), relations, preview.raw());
        assertEquals(List.of("notation", "definition", "scope_note"), attributes, preview.raw());
        assertEquals(SKOS + "Concept", ontology.path("classes").get(0).path("iri").asText());
        JsonNode entities = preview.body().path("entities");
        assertEquals(6, entities.path("entities").asLong(), "方案 1 + 概念 5；集合不是实体: " + preview.raw());
        assertEquals(1, entities.path("skipped").path("hidden_label").asLong(), preview.raw());
        assertEquals(3, entities.path("skipped").path("skos_collection").asLong(),
                "集合的类型一条 + 成员两条: " + preview.raw());
        assertEquals(0, entities.path("skipped").path("unknown_predicate").asLong(),
                "用到的 SKOS 谓词都补上了，没有「谓词不在本体里」: " + preview.raw());
        assertEquals(0, entities.path("skipped").path("object_shape").asLong(),
                "记号与注释接在文本属性上，没有「宾语形状不对」: " + preview.raw());
        assertEquals(0, entities.path("untyped").asLong(), "概念与方案都有类型");
        assertEquals(0, entities.path("signature_breaks").asLong(), "定义域值域都对得上");

        UUID importId = imports.importNow(kb, ownerId, "thesaurus.ttl", bytes(THESAURUS));
        var row = imports.get(kb, importId);
        assertEquals("done", row.status());

        // 词表：两个类、七条关系、三个属性，IRI 是 SKOS 的
        assertEquals("concept", jdbc.queryForObject("SELECT key FROM entity_types WHERE kb_id = ? "
                + "AND iri = ?", String.class, kb, SkosTerms.CONCEPT));
        assertEquals("concept_scheme", jdbc.queryForObject("SELECT key FROM entity_types WHERE kb_id = ? "
                + "AND iri = ?", String.class, kb, SkosTerms.SCHEME));
        assertEquals(2, count("SELECT count(*) FROM entity_types WHERE kb_id = ?", kb));
        assertEquals(SKOS + "exactMatch", jdbc.queryForObject("SELECT iri FROM relation_types WHERE kb_id = ? "
                + "AND key = 'exact_match'", String.class, kb));
        assertEquals(10, count("SELECT count(*) FROM relation_types WHERE kb_id = ? AND NOT builtin", kb),
                "broader / narrower / related / in_scheme / has_top_concept / top_concept_of / exact_match"
                        + " + notation / definition / scope_note");
        assertEquals(jdbc.queryForObject("SELECT id FROM relation_types WHERE kb_id = ? AND key = 'narrower'",
                UUID.class, kb), jdbc.queryForObject("SELECT inverse_of FROM relation_types WHERE kb_id = ? "
                + "AND key = 'broader'", UUID.class, kb), "broader 的逆是 narrower（两头都在才连得上）");

        // 实体：方案与概念各归各的类
        UUID schemeType = jdbc.queryForObject("SELECT id FROM entity_types WHERE kb_id = ? AND key = "
                + "'concept_scheme'", UUID.class, kb);
        assertEquals(schemeType, jdbc.queryForObject("SELECT type_id FROM entities WHERE id = ?",
                UUID.class, entityByIri(kb, SCHEME)));
        UUID cats = entityByIri(kb, CATS);
        assertEquals("猫", jdbc.queryForObject("SELECT canonical_name FROM entities WHERE id = ?",
                String.class, cats), "主名字取第一个 prefLabel");
        assertEquals(List.of("Cats", "猫"), names(kb, CATS), "两种语言的 prefLabel 都是名字");
        assertEquals(List.of("Animals", "Fauna", "兽类", "动物"), names(kb, ANIMALS),
                "altLabel 进名字事实（别名）；hiddenLabel 不进");
        assertEquals(List.of("Industry Thesaurus", "产业词表"), names(kb, SCHEME),
                "方案的名字是 dcterms:title");
        assertEquals(6, count("SELECT count(*) FROM entities WHERE kb_id = ?", kb));
        assertEquals(0, count("SELECT count(*) FROM entities WHERE kb_id = ? AND iri = ?", kb, GROUP),
                "集合不成实体");

        // 记号、定义与注释是属性上的值事实
        assertEquals(List.of("2.1"), values(kb, CATS, "notation"));
        assertEquals(List.of("能自己动的生物"), values(kb, ANIMALS, "definition"));
        assertEquals(List.of("猫科动物的统称"), values(kb, FELINES, "scope_note"));

        // 断言的边
        assertEquals(1, asserted(kb, CATS, "broader", FELINES));
        assertEquals(1, asserted(kb, FELINES, "broader", ANIMALS));
        assertEquals(1, asserted(kb, CATS, "related", DOGS));
        assertEquals(1, asserted(kb, CATS, "exact_match", OTHER));
        assertEquals(1, asserted(kb, CATS, "in_scheme", SCHEME));
        assertEquals(1, asserted(kb, ANIMALS, "top_concept_of", SCHEME));

        // 闭包（导入收尾推导）：传递——上位的上位也是上位；对称——相关与精确匹配两头都成立
        assertTrue(holds(kb, CATS, "broader", ANIMALS), "broader 传递");
        assertTrue(holds(kb, DOGS, "related", CATS), "related 对称");
        assertTrue(holds(kb, OTHER, "exact_match", CATS), "exactMatch 对称");
        assertEquals(0, asserted(kb, DOGS, "related", CATS), "对称那条是推出来的，不在断言层");
    }

    @Test
    void exportCarriesPrefLabelAndImportsBack() throws Exception {
        UUID kb = freshKb();
        imports.importNow(kb, ownerId, "thesaurus.ttl", bytes(THESAURUS));
        String ttl = exportTtl(kb);

        // 概念与方案多一条 skos:prefLabel；词表带着 SKOS 的公理与互逆声明
        Model model = parse(ttl);
        Property prefLabel = model.createProperty(SKOS + "prefLabel");
        assertTrue(model.contains(model.createResource(CATS), prefLabel, model.createLiteral("猫")),
                "概念多写一条 prefLabel: " + ttl);
        assertTrue(model.contains(model.createResource(SCHEME), prefLabel,
                model.createLiteral("产业词表")), "方案多写一条 prefLabel: " + ttl);
        Resource broader = model.createResource(SKOS + "broader");
        assertTrue(model.contains(broader, RDF.type, OWL.ObjectProperty), ttl);
        assertTrue(model.contains(broader, RDF.type, OWL.TransitiveProperty), ttl);
        assertTrue(model.contains(broader, OWL.inverseOf, model.createResource(SKOS + "narrower")), ttl);
        Resource exactMatch = model.createResource(SKOS + "exactMatch");
        assertTrue(model.contains(exactMatch, RDF.type, OWL.SymmetricProperty), ttl);
        assertTrue(model.contains(exactMatch, RDF.type, OWL.TransitiveProperty), ttl);
        assertTrue(model.contains(model.createResource(SKOS + "related"), RDF.type,
                OWL.SymmetricProperty), ttl);
        assertTrue(model.contains(model.createResource(SkosTerms.CONCEPT), OWL.disjointWith,
                model.createResource(SkosTerms.SCHEME)), ttl);
        // 互斥在库里两个方向各存一行，导出取「与这个类有关的行」——每个方向只写一次
        assertEquals(2, ttl.split("owl:disjointWith").length - 1,
                "概念 ⊥ 方案、方案 ⊥ 概念各一条，不重复: " + ttl);

        // 导回一座新库：词表按 IRI 对上（不重复建），概念一样多、名字一样、断言的边一样多
        UUID back = freshKb();
        imports.importNow(back, ownerId, "thesaurus.ttl", bytes(ttl));
        assertEquals(2, count("SELECT count(*) FROM entity_types WHERE kb_id = ?", back));
        assertEquals(10, count("SELECT count(*) FROM relation_types WHERE kb_id = ? AND NOT builtin", back));
        assertEquals(6, count("SELECT count(*) FROM entities WHERE kb_id = ?", back),
                "方案 1 + 概念 5");
        assertEquals("猫", jdbc.queryForObject("SELECT canonical_name FROM entities WHERE id = ?",
                String.class, entityByIri(back, CATS)));
        assertEquals(names(kb, CATS), names(back, CATS));
        assertEquals(names(kb, ANIMALS), names(back, ANIMALS));
        for (Object[] edge : new Object[][]{{CATS, "broader", FELINES}, {FELINES, "broader", ANIMALS},
                {CATS, "related", DOGS}, {CATS, "exact_match", OTHER}, {CATS, "in_scheme", SCHEME}}) {
            assertEquals(1, asserted(back, (String) edge[0], (String) edge[1], (String) edge[2]),
                    "导回后断言层有这条: " + edge[0] + " " + edge[1]);
        }
        assertEquals(List.of("2.1"), values(back, CATS, "notation"));
        assertEquals(List.of("能自己动的生物"), values(back, ANIMALS, "definition"));
        assertEquals(List.of("猫科动物的统称"), values(back, FELINES, "scope_note"));
        assertTrue(holds(back, CATS, "broader", ANIMALS), "导回落完照样推导");

        // 同一座库重导：词表与实例都不翻倍
        imports.importNow(kb, ownerId, "thesaurus.ttl", bytes(THESAURUS));
        assertEquals(6, count("SELECT count(*) FROM entities WHERE kb_id = ?", kb));
        assertEquals(10, count("SELECT count(*) FROM relation_types WHERE kb_id = ? AND NOT builtin", kb));
        assertEquals(1, asserted(kb, CATS, "broader", FELINES));
    }

    private static Model parse(String ttl) {
        Model model = ModelFactory.createDefaultModel();
        RDFParser.create().fromString(ttl).lang(Lang.TURTLE).parse(model.getGraph());
        return model;
    }

    @Test
    void aVocabularyInstalledFirstStillReceivesNotationsAndNotes() throws Exception {
        UUID kb = freshKb();
        // 装词表：照 SKOS 自己的写法——类与属性都声明了；文本属性不写 domain，注释与标签是
        // AnnotationProperty + rdf:Property（没说是对象还是数据）；broader 不标传递
        String vocabulary = """
                @prefix owl: <http://www.w3.org/2002/07/owl#> .
                @prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
                @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
                @prefix skos: <%s> .

                skos:Concept a owl:Class ; rdfs:label "Concept" .
                skos:ConceptScheme a owl:Class ; rdfs:label "Concept scheme" ; owl:disjointWith skos:Concept .
                skos:broader a owl:ObjectProperty ; owl:inverseOf skos:narrower .
                skos:narrower a owl:ObjectProperty .
                skos:related a owl:ObjectProperty, owl:SymmetricProperty .
                skos:inScheme a owl:ObjectProperty ; rdfs:range skos:ConceptScheme .
                skos:topConceptOf a owl:ObjectProperty ; rdfs:range skos:ConceptScheme .
                skos:hasTopConcept a owl:ObjectProperty ; rdfs:range skos:Concept .
                skos:exactMatch a owl:ObjectProperty, owl:SymmetricProperty, owl:TransitiveProperty .
                skos:notation a owl:DatatypeProperty ; rdfs:label "Notation" .
                skos:definition a owl:AnnotationProperty, rdf:Property ; rdfs:label "definition" .
                skos:scopeNote a owl:AnnotationProperty, rdf:Property ; rdfs:label "scope note" .
                skos:prefLabel a owl:AnnotationProperty, rdf:Property .
                skos:altLabel a owl:AnnotationProperty, rdf:Property .
                """.formatted(SKOS);
        imports.importNow(kb, ownerId, "skos.ttl", bytes(vocabulary));
        assertEquals(2, count("SELECT count(*) FROM entity_types WHERE kb_id = ?", kb));
        assertEquals(0, count("SELECT count(*) FROM relation_types WHERE kb_id = ? AND key IN ('notation', "
                + "'definition', 'scope_note')", kb), "没写 domain 的文本属性装词表时建不出来（属性的硬约束）");
        assertEquals(0, count("SELECT count(*) FROM relation_types WHERE kb_id = ? AND key IN ('pref_label', "
                + "'alt_label')", kb), "标签是文本属性，不当关系建出来（名字另走 known_as）");

        // 再导数据：类与关系按 IRI 对上词表（「已在」）；文本属性当初没建出来，这时按补建那条路新建
        ApiTestBase.Resp preview = preview(kb, "thesaurus.ttl", THESAURUS);
        assertEquals(200, preview.status(), preview.raw());
        JsonNode ontology = preview.body().path("ontology");
        List<String> existing = new ArrayList<>();
        for (String section : List.of("classes", "relations")) {
            ontology.path(section).forEach(i -> existing.add(i.path("disposition").asText()));
        }
        assertEquals(9, existing.size(), preview.raw());
        assertEquals(List.of(), existing.stream().filter(d -> !d.equals("update")).toList(),
                "类与关系全按 IRI 对上词表: " + preview.raw());
        List<String> fresh = new ArrayList<>();
        ontology.path("attributes").forEach(i -> fresh.add(i.path("disposition").asText()));
        assertEquals(List.of("create", "create", "create"), fresh, preview.raw());
        assertEquals(0, preview.body().path("entities").path("skipped").path("unknown_predicate").asLong(),
                "记号与注释接得上，不报「谓词不在本体里」: " + preview.raw());
        assertEquals(0, preview.body().path("entities").path("skipped").path("object_shape").asLong(),
                "注释落在文本属性上，不报「宾语形状不对」: " + preview.raw());

        imports.importNow(kb, ownerId, "thesaurus.ttl", bytes(THESAURUS));
        // 新建的三条文本属性挂在「概念」上；其余的词表原样
        assertEquals(1, domains(kb, "notation"));
        assertEquals(1, domains(kb, "definition"));
        assertEquals(1, domains(kb, "scope_note"));
        assertEquals(jdbc.queryForObject("SELECT id FROM entity_types WHERE kb_id = ? AND key = 'concept'",
                UUID.class, kb), jdbc.queryForObject("SELECT entity_type_id FROM relation_type_domains d "
                + "JOIN relation_types r ON r.id = d.relation_type_id WHERE r.kb_id = ? AND r.key = 'notation'",
                UUID.class, kb));
        assertEquals(10, count("SELECT count(*) FROM relation_types WHERE kb_id = ? AND NOT builtin", kb),
                "没有重复建");
        assertEquals(List.of("2.1"), values(kb, CATS, "notation"));
        assertEquals(List.of("能自己动的生物"), values(kb, ANIMALS, "definition"));
        assertEquals(List.of("猫科动物的统称"), values(kb, FELINES, "scope_note"));
        assertEquals("猫", jdbc.queryForObject("SELECT canonical_name FROM entities WHERE id = ?",
                String.class, entityByIri(kb, CATS)));

        // 公理以装进去的词表为准：related / exactMatch 对称、broader / narrower 互逆都在；
        // 词表没给 broader 标传递，上位的上位就不闭包（补建的那条路才标传递）
        assertEquals(1, asserted(kb, CATS, "broader", FELINES));
        assertTrue(holds(kb, FELINES, "narrower", CATS), "broader / narrower 互逆");
        assertTrue(holds(kb, DOGS, "related", CATS), "related 对称");
        assertTrue(holds(kb, OTHER, "exact_match", CATS), "exactMatch 对称");
        assertFalse(holds(kb, CATS, "broader", ANIMALS), "broader 在这份词表里不是传递的");
    }

    private long domains(UUID kb, String key) {
        return count("SELECT count(*) FROM relation_type_domains d JOIN relation_types r "
                + "ON r.id = d.relation_type_id WHERE r.kb_id = ? AND r.key = ?", kb, key);
    }

    @Test
    void prefLabelOnOrdinaryDataIsJustALabel() throws Exception {
        UUID kb = freshKb();
        String file = """
                @prefix owl: <http://www.w3.org/2002/07/owl#> .
                @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
                @prefix skos: <%s> .
                @prefix ex: <http://example.org/plain#> .

                ex:Tool a owl:Class ; rdfs:label "工具" .
                ex:hammer a ex:Tool ; skos:prefLabel "锤子"@zh .
                """.formatted(SKOS);
        ApiTestBase.Resp preview = preview(kb, "plain.ttl", file);
        assertEquals(200, preview.status(), preview.raw());
        List<String> classes = new ArrayList<>();
        preview.body().path("ontology").path("classes").forEach(c -> classes.add(c.path("key").asText()));
        assertEquals(List.of("tool"), classes, "没有因为用了 prefLabel 去补 SKOS 的词表: " + preview.raw());
        assertEquals(0, preview.body().path("ontology").path("relations").size());
        assertEquals(0, preview.body().path("ontology").path("attributes").size());

        imports.importNow(kb, ownerId, "plain.ttl", bytes(file));
        assertEquals(1, count("SELECT count(*) FROM entity_types WHERE kb_id = ?", kb));
        assertEquals(0, count("SELECT count(*) FROM relation_types WHERE kb_id = ? AND NOT builtin", kb));
        assertEquals("锤子", jdbc.queryForObject("SELECT canonical_name FROM entities WHERE iri = ?",
                String.class, "http://example.org/plain#hammer"));
    }
}
