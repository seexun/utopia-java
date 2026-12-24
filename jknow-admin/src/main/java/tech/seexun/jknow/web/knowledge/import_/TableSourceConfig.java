package tech.seexun.jknow.web.knowledge.import_;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import tech.seexun.jknow.common.AppException;

/**
 * 数据库来源的配置（{@code sources.config}，kind = database；V0127）。一个来源接一个数据源，
 * 里面若干张表，每张表一份映射：
 *
 * <pre>
 * { "data_source_id": "…",
 *   "tables": [{
 *     "table": "public.supplier",            // schema.table，与读出来的表结构同一写法
 *     "key_columns": ["id"],                 // 主键列：一行的身份按「来源 + 表 + 主键值」走
 *     "entity_type": "supplier",             // 每一行是哪个类的实体
 *     "name_column": "name",                 // 哪一列当名字
 *     "filter": null,                        // 只同步满足条件的行（WHERE 之后的一段），可空
 *     "columns": [
 *       {"column": "phone",   "target": {"kind": "attribute", "key": "phone"}},
 *       {"column": "group_id","target": {"kind": "relation", "key": "part_of",
 *                                        "by": "key", "table": "public.supplier_group", "column": "id"}},
 *       {"column": "bank",    "target": {"kind": "relation", "key": "account_at"}} ] }] }
 * </pre>
 *
 * <p>实体类、名称列、逐列去向与表格导入同一个形状（{@link TableMappingRules} 两边共用）。
 * 多出来的是主键列、筛选条件，和关系列的连法：
 * <ul>
 *   <li>{@code by} 缺省 / {@code "name"}：按名字——格子里写的是对方的名字，在关系的值域类里找
 *       （与表格导入同口径）；</li>
 *   <li>{@code by: "key"}：按主键——格子里写的是<b>本来源里另一张表</b>某一行的主键值，连到那一行
 *       对应的实体上（参照 gvknow 的做法；表里拿外键连，比按名字稳）。{@code table} 是那张表的
 *       {@code schema.table}，{@code column} 是它的主键列。</li>
 * </ul>
 *
 * <p>这里只管结构对不对（对不上是 422 {@code bad_mapping}）；表、列是否真实存在、类与属性是否
 * 挂得上、按主键连的目标是否在本来源里，由 {@link TableSourceService} 对着数据源的表结构
 * 和本库的本体校验。
 */
public final class TableSourceConfig {

    /** 与 {@code SourcesService.DATABASE_SOURCE_KIND} 同一个值。 */
    public static final String KIND = "database";

    /** 一列落到哪：属性，或关系（带连法）。 */
    public record Column(String column, String kind, String key, String by, String table,
                         String targetColumn) {

        boolean relation() {
            return "relation".equals(kind);
        }

        boolean byKey() {
            return relation() && "key".equals(by);
        }
    }

    /** 一张表的映射。{@code entityType} / {@code nameColumn} 落库的配置里必有；预演只带一部分时可以是 null。 */
    public record Table(String table, List<String> keyColumns, String entityType, String nameColumn,
                        String filter, List<Column> columns) {

        List<Column> attributes() {
            return columns.stream().filter(c -> !c.relation()).toList();
        }

        List<Column> relations() {
            return columns.stream().filter(Column::relation).toList();
        }

        boolean hasRelations() {
            return columns.stream().anyMatch(Column::relation);
        }

        /** 与表格导入同一形状的映射——共用的那套校验认这个形状。 */
        TableImportPlanner.Mapping mapping() {
            List<TableImportPlanner.Column> out = new ArrayList<>(columns.size());
            for (Column c : columns) {
                out.add(new TableImportPlanner.Column(c.column(),
                        new TableImportPlanner.Target(c.kind(), c.key())));
            }
            return new TableImportPlanner.Mapping(entityType, nameColumn, null, List.copyOf(out));
        }
    }

    public final UUID dataSourceId;
    public final List<Table> tables;

    private TableSourceConfig(UUID dataSourceId, List<Table> tables) {
        this.dataSourceId = dataSourceId;
        this.tables = tables;
    }

    /** 结构解析：对不上是 422 {@code bad_mapping}。 */
    public static TableSourceConfig parse(JsonNode node) {
        if (node == null || !node.isObject() || node.isNull()) {
            throw bad("config must be a JSON object");
        }
        JsonNode ds = node.get("data_source_id");
        UUID dataSourceId;
        try {
            dataSourceId = UUID.fromString(text(ds, "data_source_id"));
        } catch (IllegalArgumentException e) {
            throw bad("data_source_id must be a UUID");
        }
        JsonNode tables = node.get("tables");
        if (tables == null || !tables.isArray() || tables.isEmpty()) {
            throw bad("tables must be a non-empty array");
        }
        List<Table> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode t : tables) {
            Table table = parseTable(t);
            // 落库的配置四样都得齐（预演可以只带其中几样，见 parseTable）
            if (table.keyColumns().isEmpty()) {
                throw bad(table.table() + ": key_columns must be a non-empty array");
            }
            if (table.entityType() == null) {
                throw bad(table.table() + ": entity_type is required");
            }
            if (table.nameColumn() == null) {
                throw bad(table.table() + ": name_column is required");
            }
            if (table.columns().isEmpty()) {
                throw bad(table.table() + ": columns must be a non-empty array");
            }
            if (!seen.add(table.table())) {
                throw bad("table mapped twice: " + table.table());
            }
            out.add(table);
        }
        return new TableSourceConfig(dataSourceId, List.copyOf(out));
    }

    /**
     * 结构解析一张表的映射。只有表名必填：向导刚勾上一张表时主键列、实体类、名称列、各列去向
     * 都还没定，预演也要读得出样例——这几样缺着就先空着（{@code keyColumns} / {@code columns}
     * 是空表，{@code entityType} / {@code nameColumn} 是 null），齐不齐由 {@link #parse} 判。
     */
    public static Table parseTable(JsonNode t) {
        if (t == null || !t.isObject()) {
            throw bad("every table must be an object");
        }
        String table = text(t.get("table"), "table");
        List<String> keys = new ArrayList<>();
        JsonNode keyColumns = t.get("key_columns");
        if (keyColumns != null && !keyColumns.isNull()) {
            if (!keyColumns.isArray()) {
                throw bad(table + ": key_columns must be a list of column names");
            }
            for (JsonNode k : keyColumns) {
                if (!k.isTextual() || k.asText().isBlank()) {
                    throw bad(table + ": key_columns must list column names");
                }
                keys.add(k.asText());
            }
        }
        List<Column> columns = new ArrayList<>();
        JsonNode cols = t.get("columns");
        if (cols != null && !cols.isNull()) {
            if (!cols.isArray()) {
                throw bad(table + ": columns must be an array");
            }
            for (JsonNode c : cols) {
                columns.add(column(c, table));
            }
        }
        return new Table(table, List.copyOf(keys), optText(t.get("entity_type")),
                optText(t.get("name_column")), filter(t.get("filter")), List.copyOf(columns));
    }

    /**
     * 预演用的配置：预演的这一张表在前，本来源里其余的表在后。后面的不逐张校验（向导里可能
     * 还没配齐），只拿来判第一张表里按主键连的关系指得对不对。
     */
    static TableSourceConfig of(UUID dataSourceId, Table table, List<Table> others) {
        List<Table> all = new ArrayList<>(List.of(table));
        for (Table t : others) {
            if (!t.table().equals(table.table())) {
                all.add(t);
            }
        }
        return new TableSourceConfig(dataSourceId, List.copyOf(all));
    }

    private static Column column(JsonNode c, String table) {
        if (c == null || !c.isObject()) {
            throw bad(table + ": every column entry must be an object");
        }
        String column = text(c.get("column"), "column");
        JsonNode target = c.get("target");
        if (target == null || !target.isObject()) {
            throw bad(table + "." + column + ": target is required");
        }
        String kind = text(target.get("kind"), "target.kind");
        String key = text(target.get("key"), "target.key");
        if (!("attribute".equals(kind) || "relation".equals(kind))) {
            throw bad(table + "." + column + ": target kind must be attribute or relation");
        }
        JsonNode byNode = target.get("by");
        String by = byNode == null || byNode.isNull() ? "name" : byNode.asText();
        String targetTable = optText(target.get("table"));
        String targetColumn = optText(target.get("column"));
        if ("relation".equals(kind)) {
            if (!("name".equals(by) || "key".equals(by))) {
                throw bad(table + "." + column + ": relation is linked by name or by key");
            }
            if ("key".equals(by) && (targetTable == null || targetColumn == null)) {
                throw bad(table + "." + column
                        + ": a relation linked by key names the target table and its key column");
            }
        } else if (!"name".equals(by)) {
            throw bad(table + "." + column + ": an attribute is not linked");
        }
        return new Column(column, kind, key, "relation".equals(kind) ? by : null, targetTable,
                targetColumn);
    }

    /** 归一后的配置（建 / 改来源时落库的就是它）。 */
    public ObjectNode toJson() {
        ObjectNode n = JsonNodeFactory.instance.objectNode();
        n.put("data_source_id", dataSourceId.toString());
        ArrayNode arr = n.putArray("tables");
        for (Table t : tables) {
            ObjectNode tn = arr.addObject();
            tn.put("table", t.table());
            ArrayNode keys = tn.putArray("key_columns");
            t.keyColumns().forEach(keys::add);
            tn.put("entity_type", t.entityType());
            tn.put("name_column", t.nameColumn());
            if (t.filter() != null) {
                tn.put("filter", t.filter());
            }
            ArrayNode cols = tn.putArray("columns");
            for (Column c : t.columns()) {
                ObjectNode cn = cols.addObject();
                cn.put("column", c.column());
                ObjectNode target = cn.putObject("target");
                target.put("kind", c.kind());
                target.put("key", c.key());
                if (c.relation()) {
                    target.put("by", c.by());
                    if (c.byKey()) {
                        target.put("table", c.table());
                        target.put("column", c.targetColumn());
                    }
                }
            }
        }
        return n;
    }

    public Table table(String key) {
        for (Table t : tables) {
            if (t.table().equals(key)) {
                return t;
            }
        }
        return null;
    }

    private static String filter(JsonNode node) {
        String s = optText(node);
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static String optText(JsonNode node) {
        return node == null || node.isNull() ? null : node.asText();
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.isTextual() || node.asText().isBlank()) {
            throw bad(field + " is required");
        }
        return node.asText();
    }

    private static AppException bad(String message) {
        return AppException.invalid("bad_mapping", message);
    }
}
