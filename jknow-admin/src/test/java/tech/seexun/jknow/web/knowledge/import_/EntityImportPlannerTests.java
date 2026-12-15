package tech.seexun.jknow.web.knowledge.import_;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import tech.seexun.jknow.store.temporal.Validity;
import tech.seexun.jknow.web.knowledge.import_.InstanceProjector.Literal;

/** 字面量按属性的数据类型落成账本的值（{@link EntityImportPlanner#mapLiteral}）；
 *  没写标签的实体名字从 IRI 推（{@link EntityImportPlanner#iriName}）。 */
class EntityImportPlannerTests {

    private static final String XSD = "http://www.w3.org/2001/XMLSchema#";

    private static Literal lit(String lexical, String datatype) {
        return new Literal(lexical, null, datatype == null ? null : XSD + datatype);
    }

    private static JsonNode value(Object[] mapped) {
        return ((JsonNode) mapped[0]).get("value");
    }

    @Test
    void numbers_become_json_numbers_and_non_numbers_are_refused() {
        Object[] n = EntityImportPlanner.mapLiteral(lit("1200", "integer"), "number");
        assertTrue(value(n).isIntegralNumber());
        assertEquals(1200, value(n).longValue());

        Object[] d = EntityImportPlanner.mapLiteral(lit("12.50", "decimal"), "number");
        assertTrue(value(d).isBigDecimal(), "小数不舍入成浮点");
        assertEquals("12.50", value(d).asText());

        Object[] big = EntityImportPlanner.mapLiteral(lit("123456789012345678901234567890", "integer"),
                "number");
        assertTrue(value(big).isBigInteger());

        Object[] exp = EntityImportPlanner.mapLiteral(lit("1.5e3", "double"), "number");
        assertEquals("1500", value(exp).asText());

        assertNull(EntityImportPlanner.mapLiteral(lit("abc", null), "number"));
        assertNull(EntityImportPlanner.mapLiteral(lit("NaN", "double"), "number"));
        assertNull(EntityImportPlanner.mapLiteral(lit("true", "boolean"), "number"));
    }

    @Test
    void bools_accept_the_lexical_forms_xsd_defines() {
        assertEquals(true, value(EntityImportPlanner.mapLiteral(lit("1", null), "bool")).booleanValue());
        assertEquals(false,
                value(EntityImportPlanner.mapLiteral(lit("false", "boolean"), "bool")).booleanValue());
        assertNull(EntityImportPlanner.mapLiteral(lit("yes", null), "bool"));
    }

    @Test
    void dates_keep_their_words_and_start_a_validity_at_their_precision() {
        Object[] year = EntityImportPlanner.mapLiteral(lit("2019", "gYear"), "date");
        assertEquals("2019", value(year).asText());
        Validity v = (Validity) year[1];
        assertEquals("year", v.fromPrecision);
        assertEquals(2019, v.from.getYear());

        Object[] day = EntityImportPlanner.mapLiteral(lit("2019-05-03", "date"), "date");
        assertEquals("day", ((Validity) day[1]).fromPrecision);

        // 认不出日期的就不是日期属性该收的值（类型不符，不导）
        assertNull(EntityImportPlanner.mapLiteral(lit("去年冬天", null), "date"));
        assertNull(EntityImportPlanner.mapLiteral(lit("abc", null), "date"));
    }

    @Test
    void text_takes_any_literal_and_missing_datatype_reads_as_text() {
        Object[] t = EntityImportPlanner.mapLiteral(new Literal(" stars ", "en", null), null);
        assertEquals(" stars ", value(t).asText());
        assertFalse(value(t).isNumber());
        Object[] typed = EntityImportPlanner.mapLiteral(lit("2019", "gYear"), "text");
        assertEquals("2019", value(typed).asText(), "属性声明成文本就按文本收，不改值");
    }

    @Test
    void names_from_iris_skip_trailing_separators_and_are_never_empty() {
        // 链接数据的网址多以「/」收尾：取斜杠前面那一段，而不是最后一个斜杠之后的空串
        assertEquals("Berners-Lee",
                EntityImportPlanner.iriName("https://www.w3.org/People/Berners-Lee/"));
        assertEquals("timbl", EntityImportPlanner.iriName("http://www.reddit.com/user/timbl/"));
        assertEquals("type",
                EntityImportPlanner.iriName("http://www.w3.org/1999/02/22-rdf-syntax-ns#type#"));
        // 去掉结尾只剩主机名，就用主机名
        assertEquals("www.w3.org", EntityImportPlanner.iriName("https://www.w3.org/"));
        // 不以分隔符结尾的照旧：普通 IRI、URN
        assertEquals("Acme", EntityImportPlanner.iriName("http://dbpedia.org/resource/Acme"));
        assertEquals("type",
                EntityImportPlanner.iriName("http://www.w3.org/1999/02/22-rdf-syntax-ns#type"));
        assertEquals("kb-1", EntityImportPlanner.iriName("urn:utopia:kb:kb-1"));
        // 整串都是分隔符：用整串，不让名字为空
        assertEquals("/", EntityImportPlanner.iriName("/"));
    }
}
