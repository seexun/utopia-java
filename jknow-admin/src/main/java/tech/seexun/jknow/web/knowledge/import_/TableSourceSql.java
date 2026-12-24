package tech.seexun.jknow.web.knowledge.import_;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.ArrayList;
import java.util.List;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.web.knowledge.query.QueryEngines;

/**
 * 数据库表来源读表的 SQL（V0127）。语句交给 {@link tech.seexun.jknow.web.knowledge.query.QueryRunner}
 * ——那边的四道闸原样生效：只认单条 SELECT、只读会话、语句超时、外包 LIMIT。
 *
 * <p>几条规矩：
 * <ul>
 *   <li><b>同步只选要用的列</b>：主键列、名称列、被映射的列。没映射的列不读——行内容摘要只算被
 *       映射的列，读回来也用不上。预演的样例例外，读整行（{@link #firstAll}）；</li>
 *   <li><b>按主键游标翻页</b>：{@code WHERE k > 上一页最后一行的值 ORDER BY k LIMIT 200}，
 *       每页正好是查询通道的单页上限。不用 OFFSET：表在两次翻页之间变了，OFFSET 会漏行、
 *       重行，游标不会；主键上有索引，翻到多深都是一次定位；</li>
 *   <li><b>标识符按引擎加引号</b>：MySQL 与 Databricks 用反引号，其余用双引号——Databricks 默认把
 *       双引号当字符串字面量，MySQL 默认也如此；</li>
 *   <li><b>主键值只认整数与文本</b>：这两种值在六种引擎里写字面量的规矩是一样的。日期时间
 *       各家写法不同，不做——主键里用时间戳的表本来就少，真遇到了建一个带自增 id 的视图。</li>
 * </ul>
 */
final class TableSourceSql {

    /** 一页的行数：与查询通道的单页上限同一个数（那边外面还包了一层 LIMIT 201）。 */
    static final int PAGE = QueryEngines.ROW_CAP;

    /** 字符串字面量里反斜杠是转义符的引擎（PostgreSQL、Trino 按标准当普通字符）。 */
    private static final List<String> BACKSLASH_ESCAPES = List.of("mysql", "databricks", "snowflake",
            "clickhouse");

    private TableSourceSql() {
    }

    static String quote(String engine, String identifier) {
        String q = "mysql".equals(engine) || "databricks".equals(engine) ? "`" : "\"";
        return q + identifier.replace(q, q + q) + q;
    }

    /** {@code schema.table} 的带引号限定名；没有 schema 的只引表名。 */
    static String qualified(String engine, String tableKey) {
        int dot = tableKey.indexOf('.');
        return dot < 0
                ? quote(engine, tableKey)
                : quote(engine, tableKey.substring(0, dot)) + "." + quote(engine, tableKey.substring(dot + 1));
    }

    /** 读得到的全部列，顺序固定：主键列、名称列、被映射的列（去重）。 */
    static List<String> selected(TableSourceConfig.Table t) {
        List<String> out = new ArrayList<>(t.keyColumns());
        if (!out.contains(t.nameColumn())) {
            out.add(t.nameColumn());
        }
        for (TableSourceConfig.Column c : t.columns()) {
            if (!out.contains(c.column())) {
                out.add(c.column());
            }
        }
        return out;
    }

    /** 读一页（最多 {@link #PAGE} 行）。{@code cursor} 是上一页最后一行的主键值，第一页传 null。 */
    static String page(String engine, TableSourceConfig.Table t, List<JsonNode> cursor) {
        return select(engine, t, where(t.filter(), cursorSql(engine, t.keyColumns(), cursor)),
                orderBy(engine, t.keyColumns()) + " LIMIT " + PAGE);
    }

    /** 读最前面的几行：同步开跑前探一下这张表读不读得出来（列被删了、筛选条件写错了，在这里就说清楚，
     *  不等到翻页翻到一半）；预演也用它取样例。 */
    static String first(String engine, TableSourceConfig.Table t, int limit) {
        return select(engine, t, where(t.filter(), ""), orderBy(engine, t.keyColumns())
                + " LIMIT " + limit);
    }

    /**
     * 读最前面的一页，<b>所有列都读</b>：预演的样例要让人看见还没映射的列长什么样，才好决定
     * 映射不映射。账只按映射了的列算，多读的列不参与。
     */
    static String firstAll(String engine, TableSourceConfig.Table t, int limit) {
        StringBuilder sb = new StringBuilder("SELECT * FROM ").append(qualified(engine, t.table()));
        String where = where(t.filter(), "");
        if (!where.isEmpty()) {
            sb.append(" WHERE ").append(where);
        }
        return sb.append(" ").append(orderBy(engine, t.keyColumns()))
                .append(" LIMIT ").append(limit).toString();
    }

    /** 一张表最前面的几行，所有列都读：向导刚勾上这张表、映射还没定时的样例。 */
    static String sample(String engine, String tableKey, int limit) {
        return "SELECT * FROM " + qualified(engine, tableKey) + " LIMIT " + limit;
    }

    /** 按主键取回若干行（关系阶段只取要连的那几百行）。{@code keyValues} 每项是一行的主键值。 */
    static String byKeys(String engine, TableSourceConfig.Table t, List<List<JsonNode>> keyValues) {
        List<String> tuples = new ArrayList<>(keyValues.size());
        for (List<JsonNode> values : keyValues) {
            tuples.add(tuple(engine, t.keyColumns(), values, false));
        }
        // 整组要用括号包住：与筛选条件用 AND 相接，不包就成了「（筛选 且 第一组）或 其余各组」
        return select(engine, t, where(t.filter(), "(" + String.join(" OR ", tuples) + ")"), "");
    }

    /**
     * 主键列上有空值的行数。这种行按游标永远翻不到（{@code k > 上一页} 对空值不成立），
     * 不先数一遍就会被悄悄跳过——每张表开读之前问一次，有就报错。
     */
    static String nullKeyCount(String engine, TableSourceConfig.Table t) {
        List<String> nulls = new ArrayList<>(t.keyColumns().size());
        for (String key : t.keyColumns()) {
            nulls.add(quote(engine, key) + " IS NULL");
        }
        return "SELECT count(*) AS n FROM " + qualified(engine, t.table())
                + " WHERE " + where(t.filter(), "(" + String.join(" OR ", nulls) + ")");
    }

    private static String select(String engine, TableSourceConfig.Table t, String where, String tail) {
        StringBuilder sb = new StringBuilder("SELECT ");
        joinQuoted(sb, engine, selected(t));
        sb.append(" FROM ").append(qualified(engine, t.table()));
        if (!where.isEmpty()) {
            sb.append(" WHERE ").append(where);
        }
        return tail.isEmpty() ? sb.toString() : sb.append(" ").append(tail).toString();
    }

    private static String orderBy(String engine, List<String> keys) {
        StringBuilder sb = new StringBuilder("ORDER BY ");
        joinQuoted(sb, engine, keys);
        return sb.toString();
    }

    private static String where(String filter, String rest) {
        if (filter == null) {
            return rest;
        }
        String f = "(" + filter + ")";
        return rest.isEmpty() ? f : f + " AND " + rest;
    }

    private static String cursorSql(String engine, List<String> keys, List<JsonNode> cursor) {
        return cursor == null ? "" : tuple(engine, keys, cursor, true);
    }

    /**
     * 一个主键值的谓词。按键取行是 {@code k1 = v1 AND k2 = v2}；游标是「按字典序在它之后」的
     * 展开写法 {@code (k1 > v1) OR (k1 = v1 AND k2 > v2) OR …}——六种引擎都认（行值比较
     * {@code (a, b) > (x, y)} 不是都认）。
     */
    private static String tuple(String engine, List<String> keys, List<JsonNode> values, boolean after) {
        if (values.size() != keys.size()) {
            throw new IllegalArgumentException("key columns and values differ in size");
        }
        if (!after) {
            return "(" + equalPrefix(engine, keys, values, keys.size()) + ")";
        }
        if (keys.size() == 1) {
            return "(" + cmp(engine, keys.get(0), values.get(0)) + ")";
        }
        List<String> terms = new ArrayList<>(keys.size());
        for (int i = 0; i < keys.size(); i++) {
            String prefix = equalPrefix(engine, keys, values, i);
            terms.add("(" + (prefix.isEmpty() ? "" : prefix + " AND ")
                    + cmp(engine, keys.get(i), values.get(i)) + ")");
        }
        return "(" + String.join(" OR ", terms) + ")";
    }

    /** 前 {@code n} 列都相等的谓词；{@code n} 为 0 是空串。 */
    private static String equalPrefix(String engine, List<String> keys, List<JsonNode> values, int n) {
        List<String> eq = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            eq.add(quote(engine, keys.get(i)) + " = " + literal(engine, values.get(i)));
        }
        return String.join(" AND ", eq);
    }

    private static String cmp(String engine, String key, JsonNode value) {
        return quote(engine, key) + " > " + literal(engine, value);
    }

    private static void joinQuoted(StringBuilder sb, String engine, List<String> columns) {
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(quote(engine, columns.get(i)));
        }
    }

    /** 主键值的字面量：整数照写，文本加单引号（引号加倍；反斜杠当转义符的引擎里反斜杠也加倍）。 */
    static String literal(String engine, JsonNode value) {
        if (value == null || value.isNull()) {
            throw AppException.invalid("null_key", "A primary key column has an empty value");
        }
        if (value.isIntegralNumber()) {
            return value.bigIntegerValue().toString();
        }
        if (value.isTextual()) {
            String s = value.textValue().replace("'", "''");
            if (BACKSLASH_ESCAPES.contains(engine)) {
                s = s.replace("\\", "\\\\");
            }
            return "'" + s + "'";
        }
        throw AppException.invalid("unsupported_key_type",
                "Primary key columns must hold integers or text");
    }

    /**
     * 一行的身份键（{@code source_table_rows.row_key}），写成 JSON：整数是 {@code 5}，文本是
     * {@code "abc"}，组合主键是数组 {@code ["abc",5]}。写成 JSON 是为了读回来还带着类型——
     * 关系阶段按键取行时要照原样写出字面量，纯文本分不清 5 是数还是串。
     */
    static String rowKey(List<JsonNode> keyValues) {
        if (keyValues.size() == 1) {
            JsonNode v = keyValues.get(0);
            requireKeyValue(v);
            return v.toString();
        }
        ArrayNode arr = JsonNodeFactory.instance.arrayNode();
        for (JsonNode v : keyValues) {
            requireKeyValue(v);
            arr.add(v.isTextual() ? TextNode.valueOf(v.textValue())
                    : JsonNodeFactory.instance.numberNode(v.bigIntegerValue()));
        }
        return arr.toString();
    }

    private static void requireKeyValue(JsonNode v) {
        if (v == null || v.isNull()) {
            throw AppException.invalid("null_key", "A primary key column has an empty value");
        }
        if (!(v.isIntegralNumber() || v.isTextual())) {
            throw AppException.invalid("unsupported_key_type",
                    "Primary key columns must hold integers or text");
        }
    }
}
