package tech.seexun.jknow.web.knowledge.import_;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tech.seexun.jknow.common.AppException;

/**
 * 一份映射对不对得上这张表和这个库的本体（V0127 从 {@link TableImportPlanner#reader} 抽出）：
 * 实体类在不在、名称列在不在、每一列是不是只落一处、落到的属性 / 关系在不在、挂不挂在这个
 * 类上。表格导入（一次性的文件）与数据库表来源（持续同步）走同一套判法、同一套错误码——
 * 两处各写一遍，迟早一边认了一边不认。
 *
 * <p>「表头」在这两处含义相同：这一张表全部列的名字，按表里的顺序。
 */
final class TableMappingRules {

    private TableMappingRules() {
    }

    /** 对上了表头与本体的映射：实体类、名称列的下标、每一列落到的属性 / 关系。 */
    record Bound(ImportOntology.Clazz entityType, int nameIndex, List<BoundColumn> columns) {
    }

    /** {@code column} 是列的下标，{@code title} 是表头（报问题时给人看的名字）。 */
    record BoundColumn(int column, String title, ImportOntology.Prop prop) {
    }

    /** 表头里每个名字出现了几次：同名的两列按名字说不出是哪一列。 */
    static Map<String, Integer> times(List<String> header) {
        Map<String, Integer> times = new HashMap<>();
        for (String h : header) {
            times.merge(h, 1, Integer::sum);
        }
        return times;
    }

    /** 映射对不对得上这张表和这个库的本体。对不上是 422。 */
    static Bound bind(List<String> header, TableImportPlanner.Mapping mapping, ImportOntology.Snapshot onto) {
        Map<String, Integer> times = times(header);
        ImportOntology.Clazz type = onto.classesByKey().get(mapping.entityType());
        if (type == null) {
            throw AppException.invalid("unknown_entity_class",
                    "No such class in this knowledge base: " + mapping.entityType());
        }
        if (mapping.nameColumn() == null) {
            throw AppException.invalid("bad_mapping", "name_column is required");
        }
        BoundColumn name = column(header, times, mapping.nameColumn());
        List<BoundColumn> columns = new java.util.ArrayList<>();
        Set<Integer> taken = new LinkedHashSet<>();
        taken.add(name.column());
        for (TableImportPlanner.Column c : mapping.columns()) {
            if (c.target() == null) {
                continue;
            }
            BoundColumn col = column(header, times, c.column());
            if (!taken.add(col.column())) {
                throw AppException.invalid(
                        col.column() == name.column() ? "name_column_mapped" : "column_mapped_twice",
                        "Column mapped more than once: " + c.column());
            }
            ImportOntology.Prop prop = onto.propsByKey().get(c.target().key());
            if (prop == null || prop.attribute() == c.target().relation()) {
                throw AppException.invalid("unknown_target", "No such " + c.target().kind()
                        + " in this ontology: " + c.target().key());
            }
            if (!onto.under(type.id(), prop.domains())) {
                throw AppException.invalid("target_out_of_domain",
                        c.target().key() + " does not apply to " + type.key());
            }
            columns.add(new BoundColumn(col.column(), col.title(), prop));
        }
        return new Bound(type, name.column(), List.copyOf(columns));
    }

    /** 表头里叫这个名字的那一列；没有这一列、或同名的就不止一列，都是 422。 */
    static BoundColumn column(List<String> header, Map<String, Integer> times, String name) {
        int at = name == null || name.isBlank() ? -1 : header.indexOf(name);
        if (at < 0) {
            throw AppException.invalid("column_not_in_table", "No such column: " + name);
        }
        if (times.get(name) > 1) {
            throw AppException.invalid("duplicate_column",
                    "Two columns are named " + name + ": rename one of them");
        }
        return new BoundColumn(at, name, null);
    }
}
