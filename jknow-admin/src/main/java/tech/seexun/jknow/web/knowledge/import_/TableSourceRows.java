package tech.seexun.jknow.web.knowledge.import_;

import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 数据库来源同步的落库细目（V0127；JDBC 直写，与表格导入同一个写法）：行状态的读写、顺着
 * 合并找活着的实体、找「这个来源写给这个实体的在用事实」、按名字找实体。
 *
 * <p>「这个来源写的」只有一个判据：{@code facts.import_id} 等于这个来源的锚点。别的来源
 * （文档抽取、文件导入、人手录入）写的同一件事不归这里动。
 */
@Component
final class TableSourceRows {

    /**
     * 一行数据的现状（{@code source_table_rows} 的一行）。{@code missing}：这一行上次同步时
     * 已经从表里消失、实体留着——它原样回来时不能当「没变」（事实上次已经撤了）。
     * {@code merged}：这一行的实体被人并进了别的实体，读写都得顺着找过去。
     */
    record State(String rowKey, String rowHash, UUID entityId, boolean missing, boolean merged) {
    }

    private static final String STATE_COLUMNS = "r.row_key, r.row_hash, r.entity_id, "
            + "r.missing_since IS NOT NULL AS missing, e.merged_into IS NOT NULL AS merged";

    /** 按名字找到的活着的实体。 */
    record Named(UUID id, String name) {
    }

    private final JdbcTemplate jdbc;

    TableSourceRows(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---- 行状态 ----

    /** 这几行的现状，按身份键归拢；没见过的行不在结果里。 */
    Map<String, State> states(UUID sourceId, String tableKey, Collection<String> keys) {
        Map<String, State> out = new HashMap<>();
        if (keys.isEmpty()) {
            return out;
        }
        jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement("SELECT " + STATE_COLUMNS
                    + " FROM source_table_rows r JOIN entities e ON e.id = r.entity_id "
                    + "WHERE r.source_id = ? AND r.table_key = ? AND r.row_key = ANY(?::text[])");
            ps.setObject(1, sourceId);
            ps.setString(2, tableKey);
            ps.setArray(3, con.createArrayOf("text", keys.toArray(new String[0])));
            return ps;
        }, rs -> {
            out.put(rs.getString("row_key"), new State(rs.getString("row_key"),
                    rs.getString("row_hash"), rs.getObject("entity_id", UUID.class),
                    rs.getBoolean("missing"), rs.getBoolean("merged")));
        });
        return out;
    }

    /** 新的一行：[来源, 表, 身份键, 摘要, 实体, 本次运行, 关系待连]。 */
    void insert(List<Object[]> rows) {
        if (!rows.isEmpty()) {
            jdbc.batchUpdate("INSERT INTO source_table_rows (source_id, table_key, row_key, "
                    + "row_hash, entity_id, last_seen_run, needs_link) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    rows);
        }
    }

    /**
     * 变了的一行：摘要、本次运行、关系待连；{@code entity} 不为 null 时是换了绑定的实体。
     * 「关系待连」只升不降：改映射时整表标上的，不因为这张表现在没有关系列而被抹掉——
     * 那些行还欠着把上次写的关系撤掉。
     */
    void changed(UUID sourceId, String tableKey, String rowKey, String hash, UUID entity, UUID runId,
                 boolean needsLink) {
        jdbc.update("UPDATE source_table_rows SET row_hash = ?, last_changed_at = now(), "
                        + "missing_since = NULL, last_seen_run = ?, needs_link = (needs_link OR ?)"
                        + (entity == null ? "" : ", entity_id = ?")
                        + " WHERE source_id = ? AND table_key = ? AND row_key = ?",
                entity == null
                        ? new Object[]{hash, runId, needsLink, sourceId, tableKey, rowKey}
                        : new Object[]{hash, runId, needsLink, entity, sourceId, tableKey, rowKey});
    }

    /** 没变的几行：只记「本次见到」。 */
    void seen(UUID sourceId, String tableKey, Collection<String> keys, UUID runId) {
        if (!keys.isEmpty()) {
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement("UPDATE source_table_rows "
                        + "SET last_seen_run = ? WHERE source_id = ? AND table_key = ? "
                        + "AND row_key = ANY(?::text[])");
                ps.setObject(1, runId);
                ps.setObject(2, sourceId);
                ps.setString(3, tableKey);
                ps.setArray(4, con.createArrayOf("text", keys.toArray(new String[0])));
                return ps;
            });
        }
    }

    /** 上次有、本次没见到的行（整张表读完之后问）。 */
    List<State> vanished(UUID sourceId, String tableKey, UUID runId) {
        return jdbc.query("SELECT " + STATE_COLUMNS + " FROM source_table_rows r "
                        + "JOIN entities e ON e.id = r.entity_id "
                        + "WHERE r.source_id = ? AND r.table_key = ? AND r.missing_since IS NULL "
                        + "AND r.last_seen_run IS DISTINCT FROM ? ORDER BY r.row_key",
                (rs, i) -> new State(rs.getString("row_key"), rs.getString("row_hash"),
                        rs.getObject("entity_id", UUID.class), rs.getBoolean("missing"),
                        rs.getBoolean("merged")),
                sourceId, tableKey, runId);
    }

    /**
     * 改了映射的那张表：行摘要清空、标上关系待连——下一轮同步把每一行都当成变过的重写。
     * 摘要只算映射了的列，改实体类、改名称列、改关系的连法都不会动摘要，得在这里推一把。
     */
    int invalidateHashes(UUID sourceId, String tableKey) {
        return jdbc.update("UPDATE source_table_rows SET row_hash = '', needs_link = true "
                + "WHERE source_id = ? AND table_key = ?", sourceId, tableKey);
    }

    /** 关系还没连的行的身份键，按身份键升序翻页；{@code after} 为 null 是第一页。 */
    List<String> needsLink(UUID sourceId, String tableKey, String after, int limit) {
        return jdbc.query(con -> {
            boolean paged = after != null;
            PreparedStatement ps = con.prepareStatement("SELECT row_key FROM source_table_rows "
                    + "WHERE source_id = ? AND table_key = ? AND needs_link"
                    + (paged ? " AND row_key > ?" : "") + " ORDER BY row_key LIMIT " + limit);
            ps.setObject(1, sourceId);
            ps.setString(2, tableKey);
            if (paged) {
                ps.setString(3, after);
            }
            return ps;
        }, (rs, i) -> rs.getString(1));
    }

    /** 这几行的关系连完了。 */
    void linked(UUID sourceId, String tableKey, Collection<String> keys) {
        if (!keys.isEmpty()) {
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement("UPDATE source_table_rows "
                        + "SET needs_link = false WHERE source_id = ? AND table_key = ? "
                        + "AND row_key = ANY(?::text[])");
                ps.setObject(1, sourceId);
                ps.setString(2, tableKey);
                ps.setArray(3, con.createArrayOf("text", keys.toArray(new String[0])));
                return ps;
            });
        }
    }

    /** 这一行从表里消失了，实体留着（别的来源还有它的事实，或被合并过）。 */
    void markMissing(UUID sourceId, String tableKey, String rowKey) {
        jdbc.update("UPDATE source_table_rows SET missing_since = now(), needs_link = false "
                + "WHERE source_id = ? AND table_key = ? AND row_key = ?", sourceId, tableKey, rowKey);
    }

    /**
     * 另一张表里主键值是这个的那一行对应的实体（顺着合并找）；没有是 null。已经从表里消失的行
     * 不算——它的实体随时可能被别的路删掉，不往上连。
     */
    UUID rowEntity(UUID sourceId, String tableKey, String rowKey) {
        List<UUID> ids = jdbc.query("SELECT entity_id FROM source_table_rows "
                        + "WHERE source_id = ? AND table_key = ? AND row_key = ? "
                        + "AND missing_since IS NULL",
                (rs, i) -> rs.getObject(1, UUID.class), sourceId, tableKey, rowKey);
        return ids.isEmpty() ? null : survivor(ids.get(0));
    }

    // ---- 实体与事实 ----

    /** 这个实体合并之后还活着的那个；没合并就是它自己。行已经不在了是 null。 */
    UUID survivor(UUID entityId) {
        UUID id = entityId;
        for (int hop = 0; hop < 16 && id != null; hop++) {
            List<UUID> next = jdbc.query("SELECT merged_into FROM entities WHERE id = ?",
                    (rs, i) -> rs.getObject(1, UUID.class), id);
            if (next.isEmpty()) {
                return null;
            }
            if (next.get(0) == null) {
                return id;
            }
            id = next.get(0);
        }
        return id;
    }

    String entityName(UUID entityId) {
        return jdbc.queryForObject("SELECT canonical_name FROM entities WHERE id = ?", String.class,
                entityId);
    }

    /**
     * 这个来源里，除了 {@code except} 那一行，还有没有活着的行最终指着实体 {@code live}
     * ——它自己那一行，或被人并进它的那些行（顺着 {@code merged_into} 找过去）。
     * {@code except} 为 null 是一行都不除外。
     */
    boolean hasLiveRowReaching(UUID sourceId, UUID live, UUID except) {
        List<UUID> candidates = jdbc.query("SELECT r.entity_id FROM source_table_rows r "
                        + "JOIN entities e ON e.id = r.entity_id WHERE r.source_id = ? "
                        + "AND r.missing_since IS NULL AND r.entity_id IS DISTINCT FROM ? "
                        + "AND (r.entity_id = ? OR e.merged_into IS NOT NULL)",
                (rs, i) -> rs.getObject(1, UUID.class), sourceId, except, live);
        for (UUID candidate : candidates) {
            if (live.equals(survivor(candidate))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 这个来源写给这个实体（作主语）、这一种类的在用事实，<b>不限谓语</b>：重写一行时先撤再写，
     * 改映射后不再映射的那一列也是它上次写的，一并撤掉。名字事实不算（{@code knownAs}）。
     */
    List<UUID> ownedLiveFactsOfKind(UUID kbId, UUID anchor, UUID subjectId, String kind,
                                    UUID knownAs) {
        return jdbc.query("SELECT f.id FROM facts f JOIN relation_types p ON p.id = f.predicate_id "
                        + "WHERE f.kb_id = ? AND f.import_id = ? AND f.invalidated_at IS NULL "
                        + "AND f.subject_id = ? AND p.kind = ? AND p.id <> ? ORDER BY f.id",
                (rs, i) -> rs.getObject(1, UUID.class), kbId, anchor, subjectId, kind, knownAs);
    }

    /** 这个来源写的、以这个实体为主语或宾语的在用事实（行消失时全撤）。 */
    List<UUID> ownedLiveFactsTouching(UUID kbId, UUID anchor, UUID entityId) {
        return jdbc.query("SELECT id FROM facts WHERE kb_id = ? AND import_id = ? "
                        + "AND invalidated_at IS NULL AND (subject_id = ? OR object_id = ?) ORDER BY id",
                (rs, i) -> rs.getObject(1, UUID.class), kbId, anchor, entityId, entityId);
    }

    /** 还有没有任何来源写的在用事实沾着这个实体。 */
    boolean hasLiveFacts(UUID kbId, UUID entityId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM facts WHERE kb_id = ? "
                + "AND invalidated_at IS NULL AND (subject_id = ? OR object_id = ?)", Integer.class,
                kbId, entityId, entityId);
        return n != null && n > 0;
    }

    /**
     * 这个实体能不能随行一起删：是本来源建的、没被合并进别的实体、也没有别的实体合并进它
     * （合并掉的行靠 merged_into 指着它，删了会让那些行悬空）。
     */
    boolean deletable(UUID entityId, UUID anchor) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM entities e WHERE e.id = ? "
                + "AND e.import_id = ? AND e.merged_into IS NULL "
                + "AND NOT EXISTS (SELECT 1 FROM entities m WHERE m.merged_into = e.id)",
                Integer.class, entityId, anchor);
        return n != null && n > 0;
    }

    /** 删实体：挂在它上面的事实、行状态、名字向量都随之外键级联删除。 */
    int deleteEntity(UUID entityId) {
        return jdbc.update("DELETE FROM entities WHERE id = ?", entityId);
    }

    /** 建一个不在任何一行上的实体（按名字连关系、值域只有一个类时替它建的那个）。 */
    UUID createLooseEntity(UUID kbId, UUID typeId, String name, UUID knownAs, UUID anchor) {
        UUID id = tech.seexun.jknow.common.uuids.Uuids.nowV7();
        jdbc.update("INSERT INTO entities (id, kb_id, type_id, canonical_name, type_source, "
                + "import_id) VALUES (?, ?, ?, ?, 'human', ?)", id, kbId, typeId, name, anchor);
        jdbc.update("INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_value, "
                        + "confidence, import_id) VALUES (?, ?, ?, ?, jsonb_build_object('value', ?::text), "
                        + "1.0, ?)", tech.seexun.jknow.common.uuids.Uuids.nowV7(), kbId, id, knownAs,
                name, anchor);
        return id;
    }

    /** 这几个类下叫这些名字的活着的实体（合并掉的查不出来），按名字的身份键归拢。 */
    Map<String, List<Named>> findByName(UUID kbId, Set<String> keys, Set<UUID> types) {
        Map<String, List<Named>> out = new HashMap<>();
        if (keys.isEmpty() || types.isEmpty()) {
            return out;
        }
        List<String> names = new ArrayList<>(keys);
        for (int from = 0; from < names.size(); from += 5000) {
            List<String> batch = names.subList(from, Math.min(from + 5000, names.size()));
            jdbc.query(con -> {
                PreparedStatement ps = con.prepareStatement("SELECT e.id, e.canonical_name "
                        + "FROM entities e WHERE e.kb_id = ? AND e.merged_into IS NULL "
                        + "AND e.type_id = ANY(?::uuid[]) AND lower(e.canonical_name) = ANY(?::text[])");
                ps.setObject(1, kbId);
                ps.setArray(2, con.createArrayOf("uuid", types.toArray(new UUID[0])));
                ps.setArray(3, con.createArrayOf("text", batch.toArray(new String[0])));
                return ps;
            }, rs -> {
                String name = rs.getString("canonical_name");
                out.computeIfAbsent(TableImportPlanner.keyOf(name), k -> new ArrayList<>())
                        .add(new Named(rs.getObject("id", UUID.class), name));
            });
        }
        return out;
    }

    // ---- 改映射、删来源时的清理 ----

    /**
     * 这条名字事实记到本来源名下——只认还没有主的那条：别的来源（文档抽取、人改的名）也这么
     * 叫它的那条不动。
     */
    void claimName(UUID factId, UUID anchor) {
        if (factId != null) {
            jdbc.update("UPDATE facts SET import_id = ? WHERE id = ? AND import_id IS NULL", anchor,
                    factId);
        }
    }

    /** 这几张表同步进来的实体（去重，含已经消失的行留下的）。 */
    List<UUID> rowEntities(UUID sourceId, Collection<String> tableKeys) {
        return jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement("SELECT DISTINCT entity_id "
                    + "FROM source_table_rows WHERE source_id = ? AND table_key = ANY(?::text[])");
            ps.setObject(1, sourceId);
            ps.setArray(2, con.createArrayOf("text", tableKeys.toArray(new String[0])));
            return ps;
        }, (rs, i) -> rs.getObject(1, UUID.class));
    }

    /** 这几张表的行状态（改映射时去掉的表，行状态不再留）。 */
    int deleteRows(UUID sourceId, Collection<String> tableKeys) {
        return jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("DELETE FROM source_table_rows "
                    + "WHERE source_id = ? AND table_key = ANY(?::text[])");
            ps.setObject(1, sourceId);
            ps.setArray(2, con.createArrayOf("text", tableKeys.toArray(new String[0])));
            return ps;
        });
    }

    /** 一张表的实体换成映射里新选的类（没被合并掉的）。 */
    int retype(UUID sourceId, String tableKey, UUID typeId) {
        return jdbc.update("UPDATE entities SET type_id = ?, type_source = 'human', "
                        + "updated_at = now() WHERE merged_into IS NULL AND id IN "
                        + "(SELECT entity_id FROM source_table_rows "
                        + "WHERE source_id = ? AND table_key = ?)", typeId, sourceId, tableKey);
    }

    /** 这个来源写的、还在用的全部事实（删除来源时全撤）。 */
    List<UUID> ownedLiveFactIds(UUID kbId, UUID anchor) {
        return jdbc.query("SELECT id FROM facts WHERE kb_id = ? AND import_id = ? "
                        + "AND invalidated_at IS NULL ORDER BY id",
                (rs, i) -> rs.getObject(1, UUID.class), kbId, anchor);
    }

    /** 这个来源建的、还活着的实体（没被合并掉的）。 */
    List<Named> ownedEntities(UUID kbId, UUID anchor) {
        return jdbc.query("SELECT id, canonical_name FROM entities WHERE kb_id = ? "
                        + "AND import_id = ? AND merged_into IS NULL ORDER BY id",
                (rs, i) -> new Named(rs.getObject("id", UUID.class), rs.getString("canonical_name")),
                kbId, anchor);
    }

    /** 这个实体有没有现行的名字事实——召回靠它，留下的实体不能没有名字。 */
    boolean hasLiveName(UUID kbId, UUID entityId, UUID knownAs) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM facts WHERE kb_id = ? "
                + "AND subject_id = ? AND predicate_id = ? AND invalidated_at IS NULL", Integer.class,
                kbId, entityId, knownAs);
        return n != null && n > 0;
    }

    /**
     * 删掉这个来源建的、已经没有任何在用事实的实体。被人并进别的实体的不删（那是给人指路的
     * 墓碑）；有别的实体并进来的也不删——{@code merged_into} 指着它，删了那些行悬空。返回删掉的数。
     * 行状态、事实、名字向量随实体级联删除。
     */
    int deleteOrphans(UUID kbId, UUID anchor) {
        return jdbc.update("DELETE FROM entities e WHERE e.kb_id = ? AND e.import_id = ? "
                        + "AND e.merged_into IS NULL "
                        + "AND NOT EXISTS (SELECT 1 FROM facts f WHERE f.invalidated_at IS NULL "
                        + "AND (f.subject_id = e.id OR f.object_id = e.id)) "
                        + "AND NOT EXISTS (SELECT 1 FROM entities m WHERE m.merged_into = e.id)",
                kbId, anchor);
    }

    // ---- 实体列表 ----

    /** 右侧列表里的一行。 */
    record EntityRow(UUID id, String name, String typeKey, String typeLabel, String table,
                     java.time.OffsetDateTime updatedAt) {
    }

    /**
     * 这个来源同步进来的一页实体（已消失的行与被合并掉的实体不列）。{@code q} 按名称模糊，
     * {@code typeKey} 按类的 key，{@code tableKey} 按表。按名称排序，名称相同再按表与主键值：
     * 一个实体可以由几张表里的行指着（并过的），只按名称排的话这几行每页的先后会变，翻页会重会漏。
     */
    List<EntityRow> entities(UUID sourceId, String q, String typeKey, String tableKey, int offset,
                             int limit) {
        List<Object> args = new ArrayList<>();
        args.add(sourceId);
        String where = entityWhere(q, typeKey, tableKey, args);
        args.add(limit);
        args.add(offset);
        return jdbc.query("SELECT e.id, e.canonical_name, t.key AS type_key, t.label AS type_label, "
                        + "r.table_key, r.last_changed_at FROM source_table_rows r "
                        + "JOIN entities e ON e.id = r.entity_id "
                        + "LEFT JOIN entity_types t ON t.id = e.type_id "
                        + "WHERE r.source_id = ? AND r.missing_since IS NULL AND e.merged_into IS NULL"
                        + where + " ORDER BY e.canonical_name, r.table_key, r.row_key "
                        + "LIMIT ? OFFSET ?",
                (rs, i) -> new EntityRow(rs.getObject("id", UUID.class),
                        rs.getString("canonical_name"), rs.getString("type_key"),
                        rs.getString("type_label"), rs.getString("table_key"),
                        rs.getObject("last_changed_at", java.time.OffsetDateTime.class)),
                args.toArray());
    }

    /** 同上条件的总数。 */
    long countEntities(UUID sourceId, String q, String typeKey, String tableKey) {
        List<Object> args = new ArrayList<>();
        args.add(sourceId);
        String where = entityWhere(q, typeKey, tableKey, args);
        Long n = jdbc.queryForObject("SELECT count(*) FROM source_table_rows r "
                + "JOIN entities e ON e.id = r.entity_id "
                + "LEFT JOIN entity_types t ON t.id = e.type_id "
                + "WHERE r.source_id = ? AND r.missing_since IS NULL AND e.merged_into IS NULL"
                + where, Long.class, args.toArray());
        return n == null ? 0 : n;
    }

    private static String entityWhere(String q, String typeKey, String tableKey, List<Object> args) {
        StringBuilder sb = new StringBuilder();
        if (q != null && !q.isBlank()) {
            args.add("%" + q.trim() + "%");
            sb.append(" AND e.canonical_name ILIKE ?");
        }
        if (typeKey != null && !typeKey.isBlank()) {
            args.add(typeKey);
            sb.append(" AND t.key = ?");
        }
        if (tableKey != null && !tableKey.isBlank()) {
            args.add(tableKey);
            sb.append(" AND r.table_key = ?");
        }
        return sb.toString();
    }
}
