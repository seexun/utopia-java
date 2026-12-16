package tech.seexun.jknow.web.knowledge.import_;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.ingest.TableRows;
import tech.seexun.jknow.store.Names;
import tech.seexun.jknow.store.temporal.Validity;
import tech.seexun.jknow.web.knowledge.import_.EntityImportPlanner.EntityOp;
import tech.seexun.jknow.web.knowledge.import_.EntityImportPlanner.Existing;
import tech.seexun.jknow.web.knowledge.import_.EntityImportPlanner.FactOp;
import tech.seexun.jknow.web.knowledge.import_.EntityImportPlanner.Plan;
import tech.seexun.jknow.web.knowledge.import_.ImportOntology.Clazz;
import tech.seexun.jknow.web.knowledge.import_.ImportOntology.Prop;
import tech.seexun.jknow.web.knowledge.import_.ImportOntology.Snapshot;

/**
 * 表格导入的规则：一张表按映射落成实体与事实。预览与落库用同一份计划（同 RDF 导入：
 * 两条独立的代码路径迟早分叉，分叉的后果是人点完确认之后发生的事与他刚看过的不一样）。
 *
 * <p><b>身份按「类 + 名字」</b>（与 RDF 导入按 IRI 不同——表格里没有 IRI）：一行的实体是
 * 「实体类（含下级类）+ 规范化名字（忽略大小写）」。库里正好一个 → 沿用；一个没有 → 新建；
 * 文件里多行同名是同一个实体，事实累加。库里有好几个同名的（还没裁的同名撞车）→ 不猜，
 * 这几行不导，报 {@code entity_ambiguous}。
 *
 * <p><b>映射</b>：实体类、名称列必选；其余每列不导、或落一个属性 / 关系。能选的属性与关系
 * 只列定义域含这个实体类的（含上级类上声明的），所以行上的事实不会违反定义域。
 *
 * <p><b>值</b>：属性列按属性的数据类型解析（与 RDF 字面量同一个函数：text / number / bool /
 * date），空格子跳过，解析不了的计 {@code value_mismatch}。关系列的格子是宾语的名字，在关系
 * 的值域类（含下级）里找：一个 → 连上；没有 → 新建一个值域类的实体（关系声明了多个值域类
 * 时定不了类型，不建，计 {@code object_not_found}）；好几个同名 → 计 {@code object_ambiguous}，
 * 不连。文件里别的行里同名同类的实体也算候选——不然「母公司」列会把表里已有的公司再建一遍。
 *
 * <p><b>上限</b>：行数、要写的格子数超了直接拒绝，不悄悄截断。落库走 RDF 导入同一条路
 * （{@link EntityImportPlanner#apply}）：实体批量插入、名字是事实、事实过写入闸门。
 */
@Component
public class TableImportPlanner {

    /** 数据行上限（表头不算）。 */
    public static final int MAX_ROWS = 200_000;

    /** 要写的格子上限（映射了的列里非空的格子）。 */
    public static final int MAX_CELLS = 1_000_000;

    /** 预览给前几行看。 */
    public static final int SAMPLE_ROWS = 20;

    /** 问题名单在界面里最多列这么多条（计数是全的）。 */
    private static final int LIST_LIMIT = 50;

    /** 按名字查已有实体，一批查这么多名字。 */
    private static final int LOOKUP_BATCH = 5_000;

    private final JdbcTemplate jdbc;

    public TableImportPlanner(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---- 映射 ----

    /** 一列落到哪：属性或关系，按 key 指本体里的那一条。 */
    public record Target(String kind, String key) {

        boolean relation() {
            return "relation".equals(kind);
        }
    }

    /** {@code target} 为空 = 这一列不导。 */
    public record Column(String column, Target target) {
    }

    /** 一张表的映射：行是哪个类的实体、哪一列是名字、其余列各落到哪。{@code sheet} 可空（取第一张）。 */
    public record Mapping(String entityType, String nameColumn, String sheet, List<Column> columns) {
    }

    /**
     * 请求体里的映射；结构不对是 422（对不对得上表和本体另算，见 {@link #reader}）。
     * {@code name_column} 这里可以先没有——预览的前半程（选实体类、看能映射哪些列）用不到它，
     * 真要算计划时 {@link #reader} 才要。
     */
    public static Mapping mapping(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw AppException.invalid("bad_mapping", "mapping must be a JSON object");
        }
        String entityType = text(node, "entity_type");
        if (entityType == null) {
            throw AppException.invalid("bad_mapping", "entity_type is required");
        }
        List<Column> columns = new ArrayList<>();
        JsonNode cols = node.get("columns");
        if (cols != null && !cols.isNull()) {
            if (!cols.isArray()) {
                throw AppException.invalid("bad_mapping", "columns must be an array");
            }
            for (JsonNode c : cols) {
                String column = text(c, "column");
                if (column == null) {
                    throw AppException.invalid("bad_mapping", "every column entry needs column");
                }
                JsonNode t = c.get("target");
                Target target = null;
                if (t != null && !t.isNull()) {
                    String kind = text(t, "kind");
                    String key = text(t, "key");
                    if (kind == null || key == null
                            || !("attribute".equals(kind) || "relation".equals(kind))) {
                        throw AppException.invalid("bad_mapping",
                                "target needs kind (attribute | relation) and key");
                    }
                    target = new Target(kind, key);
                }
                columns.add(new Column(column, target));
            }
        }
        return new Mapping(entityType, text(node, "name_column"), text(node, "sheet"),
                List.copyOf(columns));
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    // ---- 对上表头与本体 ----

    /** 对上了表头与本体的映射：实体类、名称列的下标、每一列落到的属性 / 关系。 */
    private record Bound(Clazz entityType, int nameIndex, List<BoundColumn> columns) {
    }

    /** {@code column} 是列的下标，{@code title} 是表头（报问题时给人看的名字）。 */
    private record BoundColumn(int column, String title, Prop prop) {
    }

    /**
     * 映射对不对得上这张表和这个库的本体。对上了给逐行读的 {@link Reader}，对不上是 422。
     */
    public Reader reader(List<String> header, Mapping mapping, Snapshot onto) {
        // 同名的两列按名字说不出是哪一列：被映射指到的列名在表头里只能出现一次
        Map<String, Integer> times = new HashMap<>();
        for (String h : header) {
            times.merge(h, 1, Integer::sum);
        }
        Clazz type = onto.classesByKey().get(mapping.entityType());
        if (type == null) {
            throw AppException.invalid("unknown_entity_class",
                    "No such class in this knowledge base: " + mapping.entityType());
        }
        if (mapping.nameColumn() == null) {
            throw AppException.invalid("bad_mapping", "name_column is required");
        }
        BoundColumn name = column(header, times, mapping.nameColumn());
        List<BoundColumn> columns = new ArrayList<>();
        Set<Integer> taken = new LinkedHashSet<>();
        taken.add(name.column());
        for (Column c : mapping.columns()) {
            if (c.target() == null) {
                continue;
            }
            BoundColumn col = column(header, times, c.column());
            if (!taken.add(col.column())) {
                throw AppException.invalid(
                        col.column() == name.column() ? "name_column_mapped" : "column_mapped_twice",
                        "Column mapped more than once: " + c.column());
            }
            Prop prop = onto.propsByKey().get(c.target().key());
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
        return new Reader(new Bound(type, name.column(), List.copyOf(columns)));
    }

    /** 表头里叫这个名字的那一列；没有这一列、或同名的就不止一列，都是 422。 */
    private static BoundColumn column(List<String> header, Map<String, Integer> times, String name) {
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

    // ---- 逐行读 ----

    /** 文件里的一行属于的那个实体（同名多行是同一个）。 */
    private static final class RowEntity {
        final String key;
        /** 第一次见到的写法（规范化）。 */
        final String name;
        Existing existing;
        /** 库里有好几个同名的：不猜，这几行不导。 */
        boolean ambiguous;
        final List<AttrCell> attrs = new ArrayList<>();
        final List<RelCell> rels = new ArrayList<>();

        RowEntity(String key, String name) {
            this.key = key;
            this.name = name;
        }
    }

    private record AttrCell(Prop prop, JsonNode value, Validity validity) {
    }

    private record RelCell(Prop prop, String name, String title, int row) {
    }

    /** 一行一行读进来时攒的东西。 */
    private static final class Collected {
        final Map<String, RowEntity> byKey = new LinkedHashMap<>();
        long rows;
        long cells;
        long rowWithoutName;
        /** 格子对不上属性的类型：[列, 格子, 行] */
        final List<Object[]> mismatches = new ArrayList<>();
    }

    /** {@link TableRows.Sink}：按映射把每一行归到实体上，攒下要写的格子。上限在这里判。 */
    public final class Reader implements TableRows.Sink {

        private final Bound bound;
        private final Collected collected = new Collected();

        private Reader(Bound bound) {
            this.bound = bound;
        }

        @Override
        public void header(List<String> header) {
            // 表头在 reader() 里已经对上了
        }

        @Override
        public boolean row(int number, List<String> cells) {
            within(collected.rows + 1, collected.cells);
            collected.rows++;
            String raw = cells.get(bound.nameIndex()).strip();
            if (raw.isEmpty()) {
                collected.rowWithoutName++;
                return true;
            }
            String key = keyOf(raw);
            RowEntity entity = collected.byKey.computeIfAbsent(key,
                    k -> new RowEntity(k, Names.normalizeName(raw)));
            for (BoundColumn c : bound.columns()) {
                String cell = cells.get(c.column());
                if (cell.isBlank()) {
                    continue;
                }
                within(collected.rows, collected.cells + 1);
                collected.cells++;
                String text = cell.strip();
                if (c.prop().attribute()) {
                    Object[] mapped = EntityImportPlanner.mapLiteral(text, c.prop().datatype());
                    if (mapped == null) {
                        collected.mismatches.add(new Object[]{c.title(), text, number});
                    } else {
                        entity.attrs.add(new AttrCell(c.prop(), (JsonNode) mapped[0],
                                (Validity) mapped[1]));
                    }
                } else {
                    entity.rels.add(new RelCell(c.prop(), text, c.title(), number));
                }
            }
            return true;
        }
    }

    // ---- 计划 ----

    /** 计划。计数的键就是界面读的键（见 {@link #toJson}）。 */
    public static final class Plan {
        String sheet;
        String entityType;
        String nameColumn;
        long rows;
        long cells;
        long created;
        long matched;
        long entityAmbiguous;
        long objectsCreated;
        long attributes;
        long relations;
        long rowWithoutName;
        long valueMismatch;
        long objectAmbiguous;
        long objectNotFound;
        /** 格子对不上属性的类型：[列, 格子, 行] */
        final List<Object[]> mismatches = new ArrayList<>();
        /** 一个名字对上好几个候选：[列, 格子, 行] */
        final List<Object[]> ambiguous = new ArrayList<>();
        /** 找不到、又定不了类型不建的：[列, 格子, 行] */
        final List<Object[]> notFound = new ArrayList<>();
        /** 落库那一步要的东西（实体、事实、只被指到的已有宾语）：交给 RDF 导入的同一个 apply。 */
        final EntityImportPlanner.Plan write = new EntityImportPlanner.Plan();

        /** 落库那一步的计划。 */
        public EntityImportPlanner.Plan write() {
            return write;
        }

        public ObjectNode toJson() {
            ObjectNode n = JsonNodeFactory.instance.objectNode();
            n.put("rows", rows);
            n.put("cells", cells);
            n.put("entities", created + matched + entityAmbiguous);
            n.put("entities_created", created);
            n.put("entities_matched", matched);
            n.put("entity_ambiguous", entityAmbiguous);
            n.put("objects_created", objectsCreated);
            n.put("facts", attributes + relations);
            n.put("attributes", attributes);
            n.put("relations", relations);
            ObjectNode sk = n.putObject("skipped");
            if (rowWithoutName > 0) {
                sk.put("row_without_name", rowWithoutName);
            }
            if (valueMismatch > 0) {
                sk.put("value_mismatch", valueMismatch);
            }
            if (objectAmbiguous > 0) {
                sk.put("object_ambiguous", objectAmbiguous);
            }
            if (objectNotFound > 0) {
                sk.put("object_not_found", objectNotFound);
            }
            putList(n, "value_mismatches", mismatches);
            putList(n, "object_ambiguous_cells", ambiguous);
            putList(n, "object_not_found_cells", notFound);
            return n;
        }

        private static void putList(ObjectNode n, String field, List<Object[]> source) {
            var arr = n.putArray(field);
            source.stream().limit(LIST_LIMIT).forEach(
                    e -> arr.addArray().add((String) e[0]).add((String) e[1]).add((Integer) e[2]));
        }
    }

    /** 一个关系列里，一个宾语名字的候选。{@code range}：值域只有一个类时，找不到就建这个类的。 */
    private record Candidates(String name, List<Existing> known, boolean inFile, UUID range) {

        int size() {
            return known.size() + (inFile ? 1 : 0);
        }
    }

    /**
     * 读完了：对着库里的现状算出去向，给出计划。{@code reader} 是刚才逐行读的那个。
     */
    public Plan plan(UUID kbId, Snapshot onto, Reader reader, Mapping mapping, String sheet) {
        Collected c = reader.collected;
        Clazz type = reader.bound.entityType();
        if (c.rows == 0) {
            throw AppException.invalid("empty_table", "The table has no data rows");
        }
        Plan plan = new Plan();
        plan.sheet = sheet;
        plan.entityType = type.key();
        plan.nameColumn = mapping.nameColumn();
        plan.rows = c.rows;
        plan.cells = c.cells;
        plan.rowWithoutName = c.rowWithoutName;
        plan.valueMismatch = c.mismatches.size();
        plan.mismatches.addAll(c.mismatches);

        // ① 行实体：类（含下级）+ 名字
        Map<String, List<Existing>> found = find(kbId, c.byKey.keySet(), onto.family(type.id()));
        for (RowEntity e : c.byKey.values()) {
            List<Existing> candidates = found.getOrDefault(e.key, List.of());
            if (candidates.size() == 1) {
                e.existing = candidates.get(0);
                plan.matched++;
            } else if (candidates.size() > 1) {
                e.ambiguous = true;
                plan.entityAmbiguous++;
            } else {
                plan.created++;
            }
        }

        // ② 关系列的宾语：值域类（含下级）里按名字找；文件里的行实体也是候选（表里「母公司」
        //    那一格写的多半就是下面某一行），沿用库里那一个的行与库里那一个不数两遍
        Map<Prop, Map<String, Candidates>> objects = new HashMap<>();
        for (BoundColumn col : reader.bound.columns()) {
            Prop prop = col.prop();
            if (prop.attribute()) {
                continue;
            }
            Map<String, String> names = new LinkedHashMap<>();
            for (RowEntity e : c.byKey.values()) {
                if (e.ambiguous) {
                    continue;
                }
                for (RelCell r : e.rels) {
                    if (r.prop() == prop) {
                        names.putIfAbsent(keyOf(r.name()), Names.normalizeName(r.name()));
                    }
                }
            }
            if (names.isEmpty()) {
                continue;
            }
            Set<UUID> family = familyOf(prop, onto);
            boolean rowsInRange = family.contains(type.id());
            Map<String, List<Existing>> known = find(kbId, names.keySet(), family);
            Map<String, Candidates> resolved = new HashMap<>();
            for (Map.Entry<String, String> cell : names.entrySet()) {
                RowEntity inFile = c.byKey.get(cell.getKey());
                boolean fromFile = rowsInRange && inFile != null && !inFile.ambiguous;
                List<Existing> inKb = new ArrayList<>(known.getOrDefault(cell.getKey(), List.of()));
                if (fromFile && inFile.existing != null) {
                    inKb.removeIf(x -> x.id().equals(inFile.existing.id()));
                }
                resolved.put(cell.getKey(), new Candidates(cell.getValue(), inKb, fromFile,
                        prop.ranges().size() == 1 ? prop.ranges().get(0) : null));
            }
            objects.put(prop, resolved);
        }

        // ③ 找不到的宾语：值域只有一个类才建得了
        for (Map<String, Candidates> cells : objects.values()) {
            for (Map.Entry<String, Candidates> cell : cells.entrySet()) {
                Candidates k = cell.getValue();
                if (k.size() == 0 && k.range() != null) {
                    plan.write.entityOps.add(new EntityOp(newKey(k.range(), cell.getKey()), null, null,
                            k.name(), List.of(), k.range(), null, null, false));
                    plan.objectsCreated++;
                }
            }
        }

        // ④ 行实体与事实
        for (RowEntity e : c.byKey.values()) {
            if (e.ambiguous) {
                continue;
            }
            if (e.existing == null) {
                plan.write.entityOps.add(new EntityOp(rowKey(e.key), null, null, e.name, List.of(),
                        type.id(), null, null, false));
            } else {
                // 沿用已有的：不改它的名字、不改它的类，只给它加事实
                plan.write.entityOps.add(new EntityOp(rowKey(e.key), null, e.existing,
                        Names.normalizeName(e.existing.name()), List.of(), null, null, null, false));
            }
            for (AttrCell a : e.attrs) {
                plan.attributes++;
                plan.write.factOps.add(new FactOp(rowKey(e.key), a.prop(), null, a.value(), a.validity(),
                        null));
            }
            for (RelCell r : e.rels) {
                String key = keyOf(r.name());
                Candidates k = objects.get(r.prop()).get(key);
                String object;
                if (k.size() == 1) {
                    if (k.inFile()) {
                        object = rowKey(key);
                    } else {
                        Existing one = k.known().get(0);
                        object = "ext:" + one.id();
                        plan.write.knownIds.put(object, one.id());
                    }
                } else if (k.size() > 1) {
                    // 好几个同名：不猜
                    plan.objectAmbiguous++;
                    plan.ambiguous.add(new Object[]{r.title(), r.name(), r.row()});
                    continue;
                } else if (k.range() != null) {
                    // 找不到、值域只有一个类：③ 里新建的那一个
                    object = newKey(k.range(), key);
                } else {
                    // 找不到、值域有好几个类（或没声明）：定不了类型，不建
                    plan.objectNotFound++;
                    plan.notFound.add(new Object[]{r.title(), r.name(), r.row()});
                    continue;
                }
                plan.relations++;
                plan.write.factOps.add(new FactOp(rowKey(e.key), r.prop(), object, null, Validity.empty(),
                        null));
            }
        }
        return plan;
    }

    /** 行实体在计划里的键。 */
    private static String rowKey(String key) {
        return "row:" + key;
    }

    /** 这次新建的宾语在计划里的键。 */
    private static String newKey(UUID range, String key) {
        return "new:" + range + ":" + key;
    }

    /** 名字的身份键：规范化、忽略大小写。 */
    static String keyOf(String name) {
        return Names.normalizeName(name).toLowerCase(Locale.ROOT);
    }

    /** 上限：行数、要写的格子数。超了 422，不悄悄截断——截掉的那部分没人知道。 */
    static void within(long rows, long cells) {
        if (rows > MAX_ROWS) {
            throw AppException.invalid("too_many_rows",
                    "More than " + MAX_ROWS + " data rows: split the table");
        }
        if (cells > MAX_CELLS) {
            throw AppException.invalid("too_many_cells",
                    "More than " + MAX_CELLS + " cells to write: import fewer columns");
        }
    }

    /** 关系的值域类（含下级）合在一起。 */
    private static Set<UUID> familyOf(Prop prop, Snapshot onto) {
        Set<UUID> out = new LinkedHashSet<>();
        for (UUID range : prop.ranges()) {
            out.addAll(onto.family(range));
        }
        return out;
    }

    /** 库里这几个类下叫这些名字的活着的实体（合并掉的查不出来），按名字的身份键归拢。 */
    private Map<String, List<Existing>> find(UUID kbId, Set<String> keys, Set<UUID> types) {
        Map<String, List<Existing>> out = new HashMap<>();
        if (keys.isEmpty() || types.isEmpty()) {
            return out;
        }
        List<String> names = new ArrayList<>(keys);
        for (int from = 0; from < names.size(); from += LOOKUP_BATCH) {
            List<String> batch = names.subList(from, Math.min(from + LOOKUP_BATCH, names.size()));
            jdbc.query(con -> {
                java.sql.PreparedStatement ps = con.prepareStatement(
                        "SELECT e.id, e.type_id, e.canonical_name, e.created_at, e.iri AS e_iri "
                                + "FROM entities e "
                                + "WHERE e.kb_id = ? AND e.merged_into IS NULL "
                                + "AND e.type_id = ANY(?::uuid[]) "
                                + "AND lower(e.canonical_name) = ANY(?::text[])");
                ps.setObject(1, kbId);
                ps.setArray(2, con.createArrayOf("uuid", types.toArray(new UUID[0])));
                ps.setArray(3, con.createArrayOf("text", batch.toArray(new String[0])));
                return ps;
            }, (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                String name = rs.getString("canonical_name");
                out.computeIfAbsent(keyOf(name), k -> new ArrayList<>())
                        .add(new Existing(rs.getObject("id", UUID.class),
                                rs.getObject("type_id", UUID.class), name,
                                rs.getObject("created_at", java.time.OffsetDateTime.class),
                                rs.getString("e_iri")));
            });
        }
        return out;
    }
}
