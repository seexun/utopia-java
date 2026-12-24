package tech.seexun.jknow.web.knowledge.import_;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.web.knowledge.query.SchemaColumn;

/**
 * 把一份配置对到数据源的表结构和本库的本体上（V0127）：表在不在、主键列与名称列在不在、
 * 每一列落到的属性 / 关系挂不挂得上（这一段与表格导入共用 {@link TableMappingRules}）、
 * 按主键连的关系指得对不对。创建与修改来源时校验一次，同步开跑前对着最新表结构再校验一次
 * ——表结构在两次同步之间变了（列被删了），在下一次同步一开始就说清楚，不写到一半才失败。
 */
@Component
public class TableSourceBinder {

    /** 一列与它落到的属性 / 关系。 */
    public record BoundColumn(TableSourceConfig.Column column, ImportOntology.Prop prop) {
    }

    /** 一张表对上之后的样子。 */
    public record BoundTable(TableSourceConfig.Table table, List<String> header,
                             TableMappingRules.Bound mapping, List<BoundColumn> attributes,
                             List<BoundColumn> relations) {
    }

    /** 整份配置对上之后的样子，表的顺序同配置。 */
    public record Bound(List<BoundTable> tables) {

        BoundTable byTable(String key) {
            for (BoundTable t : tables) {
                if (t.table().table().equals(key)) {
                    return t;
                }
            }
            return null;
        }
    }

    /** 表结构归成「表 → 列名」，保持读出来的顺序。表的键是 {@code schema.table}。 */
    public static Map<String, List<String>> columnsByTable(List<SchemaColumn> schema) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (SchemaColumn c : schema) {
            out.computeIfAbsent(tableKey(c), k -> new ArrayList<>()).add(c.column());
        }
        return out;
    }

    /** {@code schema.table}；没有 schema 的只有表名。 */
    public static String tableKey(SchemaColumn c) {
        return c.schema() == null || c.schema().isEmpty() ? c.table() : c.schema() + "." + c.table();
    }

    /** 对上表结构与本体；对不上是 422，消息里带着是哪张表。 */
    public Bound bind(TableSourceConfig cfg, List<SchemaColumn> schema, ImportOntology.Snapshot onto) {
        Map<String, List<String>> columns = columnsByTable(schema);
        List<BoundTable> out = new ArrayList<>(cfg.tables.size());
        for (TableSourceConfig.Table t : cfg.tables) {
            out.add(bindTable(cfg, t, columns.get(t.table()), onto));
        }
        return new Bound(List.copyOf(out));
    }

    /**
     * 只对第一张表（预演）：{@code cfg} 里排在后面的表不逐张对——向导里它们可能还没配齐——
     * 只拿来校验第一张表里按主键连的关系指得对不对。
     */
    public BoundTable bindFirst(TableSourceConfig cfg, List<SchemaColumn> schema,
                                ImportOntology.Snapshot onto) {
        TableSourceConfig.Table t = cfg.tables.get(0);
        return bindTable(cfg, t, columnsByTable(schema).get(t.table()), onto);
    }

    private BoundTable bindTable(TableSourceConfig cfg, TableSourceConfig.Table t,
                                 List<String> header, ImportOntology.Snapshot onto) {
        if (header == null) {
            throw AppException.invalid("table_not_found",
                    "No such table in this data source: " + t.table());
        }
        TableMappingRules.Bound bound;
        try {
            bound = TableMappingRules.bind(header, t.mapping(), onto);
        } catch (AppException e) {
            throw AppException.invalid(e.code().orElse("bad_mapping"), t.table() + ": " + e.getMessage());
        }
        for (String key : t.keyColumns()) {
            TableMappingRules.column(header, TableMappingRules.times(header), key);
        }
        List<BoundColumn> attributes = new ArrayList<>();
        List<BoundColumn> relations = new ArrayList<>();
        for (int i = 0; i < t.columns().size(); i++) {
            TableSourceConfig.Column c = t.columns().get(i);
            ImportOntology.Prop prop = onto.propsByKey().get(c.key());
            (c.relation() ? relations : attributes).add(new BoundColumn(c, prop));
        }
        for (BoundColumn r : relations) {
            if (r.column().byKey()) {
                requireKeyTarget(cfg, r, t, onto);
            }
        }
        return new BoundTable(t, List.copyOf(header), bound, List.copyOf(attributes),
                List.copyOf(relations));
    }

    /**
     * 按主键连的关系：目标表必须也映射在本来源里（那一行的实体才在本库），指的列必须是那张表
     * 的单列主键（组合主键对不上一个格子），那张表的类要在关系的值域里。
     */
    private void requireKeyTarget(TableSourceConfig cfg, BoundColumn r, TableSourceConfig.Table from,
                                  ImportOntology.Snapshot onto) {
        TableSourceConfig.Column c = r.column();
        TableSourceConfig.Table target = cfg.table(c.table());
        if (target == null) {
            throw AppException.invalid("relation_target_not_mapped", from.table() + "." + c.column()
                    + ": a relation linked by key points at a table of this source: " + c.table()
                    + " is not mapped");
        }
        if (target.keyColumns().size() != 1 || !target.keyColumns().get(0).equals(c.targetColumn())) {
            throw AppException.invalid("bad_relation_target", from.table() + "." + c.column()
                    + ": the target column must be the single primary key column of " + c.table()
                    + " (" + String.join(", ", target.keyColumns()) + ")");
        }
        // 预演时目标表可能刚勾上、类还没选
        ImportOntology.Clazz targetClass = onto.classesByKey().get(target.entityType());
        if (targetClass == null || !onto.under(targetClass.id(), r.prop().ranges())) {
            throw AppException.invalid("target_out_of_range", from.table() + "." + c.column()
                    + ": " + target.entityType() + " is not in the range of " + c.key());
        }
    }
}
