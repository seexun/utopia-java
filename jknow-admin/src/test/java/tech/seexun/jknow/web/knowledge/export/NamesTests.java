package tech.seexun.jknow.web.knowledge.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tech.seexun.jknow.store.ExportStore.ExportRelation;

/** {@link Names#own}：本系统铸的 IRI 反解回来（导入自己的导出时认出「这就是本库的那一行」）。 */
class NamesTests {

    private static final UUID KB = UUID.fromString("0190d3e0-0000-7d5a-8000-0000000000f5");
    private static final UUID ID = UUID.fromString("018f2a3b-7c4d-7e5f-8a6b-1c2d3e4f5a6b");

    @Test
    void own_iris_of_this_system_parse_back_in_both_shapes() {
        assertEquals(new Names.Own(KB, "entity", ID), Names.own("urn:utopia:kb:" + KB + ":entity:" + ID));
        assertEquals(new Names.Own(KB, "fact", ID), Names.own("https://ex.com/kb/" + KB + "/fact/" + ID));
        // 与铸法互为逆
        assertEquals("urn:utopia:kb:" + KB + ":fact:" + ID, Names.of(KB, null).fact(ID));
        assertEquals("https://ex.com/kb/" + KB + "/fact/" + ID, Names.of(KB, "https://ex.com").fact(ID));
        assertEquals(ID, Names.own(Names.of(KB, null).entity(ID)).id());
        assertEquals(KB, Names.own(Names.of(KB, "https://ex.com/").entity(ID)).kbId());
    }

    @Test
    void nothing_else_parses() {
        // 别的种类（规则、文档、争议、违规、派生）不认；类与关系走 ownTerm
        assertNull(Names.own("urn:utopia:kb:" + KB + ":class:company"));
        assertNull(Names.own("urn:utopia:kb:" + KB + ":rule:" + ID));
        assertNull(Names.own("urn:utopia:kb:" + KB + ":derived:" + ID));
        // 导入进来的外部 IRI 长得再像也不是：尾段不是 uuid
        assertNull(Names.own("http://example.org/data#acme"));
        assertNull(Names.own("urn:utopia:kb:not-a-kb:entity:not-an-id"));
        assertNull(Names.own(null));
    }

    @Test
    void minted_vocabulary_iris_parse_back_to_their_key() {
        // 本库自己长出来的类与关系：铸的是 key（与 cls / relation 的回落支互为逆）
        assertEquals(new Names.OwnTerm(KB, "relation", "known_as"),
                Names.ownTerm("urn:utopia:kb:" + KB + ":relation:known_as"));
        assertEquals(new Names.OwnTerm(KB, "class", "company"),
                Names.ownTerm("https://ex.com/kb/" + KB + "/class/company"));
        assertEquals("urn:utopia:kb:" + KB + ":relation:known_as",
                Names.of(KB, null).relation(new ExportRelation(KB, "known_as", "known_as", null,
                        null, "attribute", "text", null, "state", false, false, false, false, false,
                        false, null, null, List.of(), List.of())));
        assertNull(Names.ownTerm("http://example.org/vocab#supplies"));
        assertNull(Names.ownTerm("urn:utopia:kb:" + KB + ":rule:" + ID));
        assertNull(Names.ownTerm(null));
    }
}
