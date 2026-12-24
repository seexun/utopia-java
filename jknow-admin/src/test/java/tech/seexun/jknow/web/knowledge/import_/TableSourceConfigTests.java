package tech.seexun.jknow.web.knowledge.import_;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.junit.jupiter.api.Test;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.web.knowledge.import_.TableSourceConfig.Column;
import tech.seexun.jknow.web.knowledge.import_.TableSourceConfig.Table;

/**
 * 数据库表来源不碰库的两样：配置的结构（对不上是 422 bad_mapping）与读表的 SQL（按引擎加引号、
 * 按主键游标翻页、主键值的字面量与身份键）。对着表结构、本体、数据的那一层在
 * {@code TableSourceSyncTests} 里拿真库验。
 */
class TableSourceConfigTests {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DS = "0196a000-0000-7000-8000-000000000001";

    private static JsonNode json(String text) throws Exception {
        return JSON.readTree(text);
    }

    private interface Action {
        void run() throws Exception;
    }

    /** 跑一下，回它抛的 422 的话；没抛回 null。 */
    private static String message(Action action) {
        try {
            action.run();
        } catch (AppException e) {
            assertEquals("bad_mapping", e.code().orElse(null), "配置的结构不对一律是 bad_mapping");
            return e.getMessage();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return null;
    }

    private static String config(String tables) {
        return "{\"data_source_id\":\"" + DS + "\",\"tables\":[" + tables + "]}";
    }

    private static final String COMPANY = "{\"table\":\"public.company\",\"key_columns\":[\"id\"],"
            + "\"entity_type\":\"company\",\"name_column\":\"name\",\"columns\":["
            + "{\"column\":\"headcount\",\"target\":{\"kind\":\"attribute\",\"key\":\"headcount\"}},"
            + "{\"column\":\"ceo\",\"target\":{\"kind\":\"relation\",\"key\":\"ceo\"}},"
            + "{\"column\":\"plant_id\",\"target\":{\"kind\":\"relation\",\"key\":\"located_in\","
            + "\"by\":\"key\",\"table\":\"public.plant\",\"column\":\"id\"}}]}";

    // ---- 配置 ----

    @Test
    void parsesAndNormalizes() throws Exception {
        TableSourceConfig cfg = TableSourceConfig.parse(json(config(COMPANY)));

        assertEquals(java.util.UUID.fromString(DS), cfg.dataSourceId);
        assertEquals(1, cfg.tables.size());
        Table t = cfg.tables.get(0);
        assertEquals(List.of("headcount"), t.attributes().stream().map(Column::column).toList());
        assertEquals(2, t.relations().size());
        assertFalse(t.relations().get(0).byKey(), "没写 by 就是按名字连");
        assertTrue(t.relations().get(1).byKey());
        assertEquals("public.plant", t.relations().get(1).table());
        assertEquals("id", t.relations().get(1).targetColumn());
        assertNull(t.filter(), "筛选条件空着就是不过滤");
        assertTrue(t.hasRelations());
        assertEquals("company", cfg.table("public.company").entityType());
        assertNull(cfg.table("public.nothing"));

        // 落库的是归一后的样子；再解析一遍不变
        ObjectNode out = cfg.toJson();
        assertEquals("name", out.get("tables").get(0).get("columns").get(1).get("target").get("by")
                .asText(), "按名字连的关系把 by 写明");
        assertFalse(out.get("tables").get(0).has("filter"), "没有筛选条件就不写这个键");
        assertEquals(out, TableSourceConfig.parse(out).toJson());

        // 预演只带一张表：同一套解析
        TableSourceConfig.Table one = TableSourceConfig.parseTable(json(COMPANY));
        assertEquals(t, one);
    }

    @Test
    void aBlankFilterIsNoFilter() throws Exception {
        Table t = TableSourceConfig.parseTable(json(COMPANY.replace("\"name_column\":\"name\",",
                "\"name_column\":\"name\",\"filter\":\"  \",")));
        assertNull(t.filter());
        Table filtered = TableSourceConfig.parseTable(json(COMPANY.replace("\"name_column\":\"name\",",
                "\"name_column\":\"name\",\"filter\":\" active \",")));
        assertEquals("active", filtered.filter(), "两头的空白去掉，里面原样");
    }

    /** 这份配置该被拒，拒的话要一字不差。 */
    private static void refused(String configJson, String expected) {
        assertEquals(expected, message(() -> TableSourceConfig.parse(json(configJson))));
    }

    /** 在夹具里换掉一段：夹具改了名字而这段找不到时在这里就报出来，不会变成一条莫名的断言失败。 */
    private static String changed(String from, String target, String replacement) {
        assertTrue(from.contains(target), "夹具里没有这段：" + target);
        return from.replace(target, replacement);
    }

    @Test
    void malformedConfigIsRefused() {
        assertEquals("config must be a JSON object", message(() -> TableSourceConfig.parse(null)));
        refused("{\"tables\":[]}", "data_source_id is required");
        refused(config("{}").replace(DS, "nope"), "data_source_id must be a UUID");
        refused("{\"data_source_id\":\"" + DS + "\"}", "tables must be a non-empty array");
        refused(config("{\"key_columns\":[\"id\"],\"name_column\":\"name\",\"columns\":[]}"),
                "table is required");
        refused(config(COMPANY + "," + COMPANY), "table mapped twice: public.company");
        refused(config(changed(COMPANY, "\"key_columns\":[\"id\"],", "")),
                "public.company: key_columns must be a non-empty array");
        refused(config("{\"table\":\"public.company\",\"key_columns\":[\"id\"],"
                + "\"entity_type\":\"company\",\"name_column\":\"name\",\"columns\":[]}"),
                "public.company: columns must be a non-empty array");
        refused(config(changed(COMPANY, "{\"kind\":\"attribute\",\"key\":\"headcount\"}", "null")),
                "public.company.headcount: target is required");
        refused(config(changed(COMPANY, "\"kind\":\"attribute\"", "\"kind\":\"edge\"")),
                "public.company.headcount: target kind must be attribute or relation");
        refused(config(changed(COMPANY, "\"key\":\"ceo\"}", "\"key\":\"ceo\",\"by\":\"guess\"}")),
                "public.company.ceo: relation is linked by name or by key");
        refused(config(changed(COMPANY, "\"key\":\"ceo\"}", "\"key\":\"ceo\",\"by\":\"key\"}")),
                "public.company.ceo: a relation linked by key names the target table and its key column");
        refused(config(changed(COMPANY, "\"kind\":\"attribute\",", "\"kind\":\"attribute\",\"by\":\"key\",")),
                "public.company.headcount: an attribute is not linked");
        refused(config("{\"table\":\"public.company\",\"key_columns\":[\"id\"],\"name_column\":\"name\","
                + "\"columns\":[{\"column\":\"headcount\",\"target\":{\"kind\":\"attribute\","
                + "\"key\":\"headcount\"}}]}"), "public.company: entity_type is required");
        refused(config("{\"table\":\"public.company\",\"key_columns\":[\"id\"],\"entity_type\":\"company\","
                + "\"columns\":[{\"column\":\"headcount\",\"target\":{\"kind\":\"attribute\","
                + "\"key\":\"headcount\"}}]}"), "public.company: name_column is required");
    }

    @Test
    void aTableCanBeReadBeforeItIsMapped() throws Exception {
        // 向导刚勾上一张表：只有表名，其余都还空着——预演照样读得出样例
        Table bare = TableSourceConfig.parseTable(json("{\"table\":\"public.company\"}"));
        assertEquals("public.company", bare.table());
        assertTrue(bare.keyColumns().isEmpty());
        assertTrue(bare.columns().isEmpty());
        assertNull(bare.entityType());
        assertNull(bare.nameColumn());
        assertEquals("SELECT * FROM \"public\".\"company\" LIMIT 20",
                TableSourceSql.sample("postgres", "public.company", 20));
        assertEquals("SELECT * FROM `public`.`company` LIMIT 20",
                TableSourceSql.sample("mysql", "public.company", 20));
    }

    // ---- 读表的 SQL ----

    @Test
    void identifiersAreQuotedForEachEngine() {
        assertEquals("\"public\".\"company\"", TableSourceSql.qualified("postgres", "public.company"));
        assertEquals("\"company\"", TableSourceSql.qualified("trino", "company"));
        assertEquals("`public`.`company`", TableSourceSql.qualified("mysql", "public.company"));
        assertEquals("`public`.`company`", TableSourceSql.qualified("databricks", "public.company"));
        assertEquals("\"a\"\"b\"", TableSourceSql.quote("postgres", "a\"b"), "引号自己加倍");
        assertEquals("`a``b`", TableSourceSql.quote("mysql", "a`b"));
    }

    @Test
    void readsOnlyTheColumnsThatAreMapped() throws Exception {
        Table t = TableSourceConfig.parseTable(json(COMPANY));
        // 主键列、名称列、被映射的列，去重
        assertEquals(List.of("id", "name", "headcount", "ceo", "plant_id"), TableSourceSql.selected(t));
    }

    @Test
    void thePreviewSampleReadsTheWholeRow() throws Exception {
        // 预演的样例读整行（还没映射的列也要让人看见长什么样）；筛选条件与排序照旧
        Table t = TableSourceConfig.parseTable(json(COMPANY));
        assertEquals("SELECT * FROM \"public\".\"company\" ORDER BY \"id\" LIMIT 200",
                TableSourceSql.firstAll("postgres", t, 200));
        Table part = TableSourceConfig.parseTable(json("{\"table\":\"public.part\","
                + "\"key_columns\":[\"region\",\"sn\"],\"entity_type\":\"part\",\"name_column\":\"name\","
                + "\"filter\":\"price > 0\",\"columns\":[{\"column\":\"price\","
                + "\"target\":{\"kind\":\"attribute\",\"key\":\"price\"}}]}"));
        assertEquals("SELECT * FROM `public`.`part` WHERE (price > 0) "
                + "ORDER BY `region`, `sn` LIMIT 200", TableSourceSql.firstAll("mysql", part, 200));
    }

    @Test
    void pagesByKeyCursor() throws Exception {
        Table t = TableSourceConfig.parseTable(json(COMPANY));
        String first = TableSourceSql.page("postgres", t, null);
        assertEquals("SELECT \"id\", \"name\", \"headcount\", \"ceo\", \"plant_id\" "
                + "FROM \"public\".\"company\" ORDER BY \"id\" LIMIT 200", first);
        String next = TableSourceSql.page("postgres", t, List.of(JSON.readTree("7")));
        assertEquals("SELECT \"id\", \"name\", \"headcount\", \"ceo\", \"plant_id\" "
                + "FROM \"public\".\"company\" WHERE (\"id\" > 7) "
                + "ORDER BY \"id\" LIMIT 200", next);

        // 组合主键：游标是「按字典序在它之后」的展开写法；筛选条件包在括号里接在前面
        Table part = TableSourceConfig.parseTable(json("{\"table\":\"public.part\","
                + "\"key_columns\":[\"region\",\"sn\"],\"entity_type\":\"part\",\"name_column\":\"name\","
                + "\"filter\":\"price > 0\",\"columns\":[{\"column\":\"price\","
                + "\"target\":{\"kind\":\"attribute\",\"key\":\"price\"}}]}"));
        String composite = TableSourceSql.page("mysql", part, List.of(JSON.readTree("\"EU\""),
                JSON.readTree("\"A-1\"")));
        assertEquals("SELECT `region`, `sn`, `name`, `price` FROM `public`.`part` "
                + "WHERE (price > 0) AND ((`region` > 'EU') OR (`region` = 'EU' AND `sn` > 'A-1')) "
                + "ORDER BY `region`, `sn` LIMIT 200", composite);
        String byKeys = TableSourceSql.byKeys("postgres", part, List.of(
                List.of(JSON.readTree("\"EU\""), JSON.readTree("\"A-1\"")),
                List.of(JSON.readTree("\"US\""), JSON.readTree("5"))));
        assertEquals("SELECT \"region\", \"sn\", \"name\", \"price\" FROM \"public\".\"part\" "
                + "WHERE (price > 0) AND ((\"region\" = 'EU' AND \"sn\" = 'A-1') "
                + "OR (\"region\" = 'US' AND \"sn\" = 5))", byKeys);
        // 空主键的行按游标翻不到：开读前单独数一遍（筛选条件同样生效）
        assertEquals("SELECT count(*) AS n FROM \"public\".\"part\" "
                + "WHERE (price > 0) AND (\"region\" IS NULL OR \"sn\" IS NULL)",
                TableSourceSql.nullKeyCount("postgres", part));
        assertEquals("SELECT count(*) AS n FROM `public`.`part` "
                + "WHERE (`region` IS NULL OR `sn` IS NULL)",
                TableSourceSql.nullKeyCount("mysql",
                        TableSourceConfig.parseTable(json("{\"table\":\"public.part\","
                                + "\"key_columns\":[\"region\",\"sn\"],\"entity_type\":\"part\","
                                + "\"name_column\":\"name\",\"columns\":[{\"column\":\"price\","
                                + "\"target\":{\"kind\":\"attribute\",\"key\":\"price\"}}]}"))));
    }

    @Test
    void keyValuesAreWrittenAsTheEngineReadsThem() throws Exception {
        assertEquals("5", TableSourceSql.literal("postgres", JSON.readTree("5")));
        assertEquals("5", TableSourceSql.literal("mysql", JSON.readTree("5")));
        assertEquals("'O''Brien'", TableSourceSql.literal("postgres", JSON.readTree("\"O'Brien\"")));
        // 反斜杠当转义符的引擎里加倍；PostgreSQL、Trino 当普通字符
        JsonNode backslash = JSON.readTree("\"a\\\\b\"");
        assertEquals("'a\\\\b'", TableSourceSql.literal("mysql", backslash));
        assertEquals("'a\\b'", TableSourceSql.literal("postgres", backslash));
        assertEquals("null_key", assertThrows(AppException.class, () -> TableSourceSql.literal(
                "postgres", JSON.readTree("null"))).code().orElse(null));
        assertEquals("unsupported_key_type", assertThrows(AppException.class,
                () -> TableSourceSql.literal("postgres", JSON.readTree("1.5"))).code().orElse(null));
        // 日期时间主键各家字面量写法不同，不做
        assertEquals("unsupported_key_type", assertThrows(AppException.class,
                () -> TableSourceSql.literal("postgres", JSON.readTree("true"))).code().orElse(null));
    }

    @Test
    void rowKeysKeepTheTypeOfTheKey() throws Exception {
        assertEquals("5", TableSourceSql.rowKey(List.of(JSON.readTree("5"))));
        assertEquals("\"abc\"", TableSourceSql.rowKey(List.of(JSON.readTree("\"abc\""))));
        assertEquals("[\"abc\",5]", TableSourceSql.rowKey(
                List.of(JSON.readTree("\"abc\""), JSON.readTree("5"))));
        // 同一个值，数和串是两个身份
        assertFalse(TableSourceSql.rowKey(List.of(JSON.readTree("5")))
                .equals(TableSourceSql.rowKey(List.of(JSON.readTree("\"5\"")))));
    }
}
