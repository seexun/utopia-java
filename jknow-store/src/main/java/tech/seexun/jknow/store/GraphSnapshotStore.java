package tech.seexun.jknow.store;

import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tech.seexun.jknow.common.AppException;

/**
 * SPARQL 用的读取面：把一座库装进内存数据集要的三样——规模、现行断言事实、现行派生事实。
 * 断言事实带着出处的两个载体（证据出自哪些来源、哪次导入写的）：来源图 / 导入图按它分。
 *
 * <p>与 {@link ExportStore} 分开写，因为问的东西不一样。导出要全部：闭合的区间、撤回的行、
 * 修正链、出处、边上的属性，一条都不能少；查询只要「现在成立的那条边」。所以这里不带证据
 * 与边上属性的子查询，每行只取铸一条三元组要用的几样。本体与实体两族不重，直接用
 * {@link ExportStore#classes} / {@link ExportStore#relations} / {@link ExportStore#entitiesPage}。
 *
 * <p><b>「现在成立」不在 SQL 里判</b>：这里只投影出读出来的区间两端
 * （{@link ExportStore#factsHoldsFrom()} / {@link ExportStore#factsHoldsTo()}，与导出同一份），
 * 由调用方按同一个 now 过——判据只写在 RdfEmitter 一处，查询看到的图和导出文件里的边不会走样。
 *
 * <p>指向已合并实体的边不进图：图里本来就没有已合并的实体（entitiesPage 也不取它们），
 * 留下指向它们的边等于留一条悬空的引用。
 */
public final class GraphSnapshotStore {

    /** 一次取多少行。装进内存不序列化，一页可以比导出的大。 */
    public static final int PAGE = 5_000;

    private GraphSnapshotStore() {
    }

    /** 一张图的来历：一个来源或一次导入——现行断言事实按它分图。 */
    public record GraphRef(UUID id, String name) {
    }

    /**
     * 快照里的一条事实：铸一条边要用的全部。派生事实没有读出来的区间，后两样为 null。
     * {@code sources}：它的证据出自哪些来源（证据 → 分块 → 文档 → 来源）；{@code imported}：哪次导入
     * 写的。两者是断言事实进哪几张命名图的依据；派生事实两样都空。
     */
    public record Edge(UUID id, UUID subjectId, UUID predicateId, UUID objectId, JsonNode objectValue,
                       OffsetDateTime holdsFrom, OffsetDateTime holdsTo,
                       List<GraphRef> sources, GraphRef imported) {

        /** 导出与 SPARQL 快照不读来源时的形状（派生事实）。 */
        public Edge(UUID id, UUID subjectId, UUID predicateId, UUID objectId, JsonNode objectValue,
                    OffsetDateTime holdsFrom, OffsetDateTime holdsTo) {
            this(id, subjectId, predicateId, objectId, objectValue, holdsFrom, holdsTo, List.of(), null);
        }
    }

    /** 一座库里的命名图：{@code kind} 是 source（来源图）或 import（导入图）。 */
    public record NamedGraph(String kind, GraphRef ref) {
    }

    private static final String SUBJECT_ALIVE =
            "NOT EXISTS (SELECT 1 FROM entities m WHERE m.id = %s.subject_id AND m.merged_into IS NOT NULL)";
    private static final String OBJECT_ALIVE =
            "(%s.object_id IS NULL OR NOT EXISTS (SELECT 1 FROM entities m WHERE m.id = %s.object_id"
                    + " AND m.merged_into IS NOT NULL))";

    /**
     * 规模估计：类 + 关系 + 实体（类型与名字两条起，按三条算）+ 未撤销的断言事实 + 未撤销的派生事实。
     * 只用来判断装不装得下，不必精确到三元组。
     */
    public static long estimate(Connection conn, UUID kbId) {
        String sql = """
                SELECT (SELECT count(*) FROM entity_types WHERE kb_id = ?)
                     + (SELECT count(*) FROM relation_types WHERE kb_id = ?)
                     + (SELECT 3 * count(*) FROM entities WHERE kb_id = ? AND merged_into IS NULL)
                     + (SELECT count(*) FROM facts WHERE kb_id = ? AND invalidated_at IS NULL)
                     + (SELECT count(*) FROM derived_facts WHERE kb_id = ? AND invalidated_at IS NULL)
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 1; i <= 5; i++) {
                ps.setObject(i, kbId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw AppException.db("snapshot estimate: " + e.getMessage(), e);
        }
    }

    /**
     * 「现在」取数据库时钟。事实的 attested_from 是数据库的 now() 写的，「现在成立」要拿它去比——
     * 用应用时钟去比的话，两个钟差几百毫秒是常事（数据库跑在容器里尤其如此），刚落库的事实会有一
     * 瞬间「还没开始成立」。导出与查询共用这一处，两边的「现行」才是真的同一个判据。
     */
    public static OffsetDateTime now(Connection conn) {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT now()")) {
            rs.next();
            return rs.getObject(1, OffsetDateTime.class);
        } catch (SQLException e) {
            throw AppException.db("database clock: " + e.getMessage(), e);
        }
    }

    /** 断言事实：未撤销的一页，按 id 分页（id 是 uuid v7，按它排序即按写入顺序）。带着进哪几张图的依据。 */
    public static List<Edge> factsPage(Connection conn, UUID kbId, UUID after) {
        return facts(conn, kbId, after, null);
    }

    /** 一张来源图 / 导入图里的断言事实（TriG 导出逐张图边查边发，不把整份文件攒在内存里）。 */
    public static List<Edge> factsOfGraph(Connection conn, UUID kbId, UUID after, NamedGraph graph) {
        return facts(conn, kbId, after, java.util.Objects.requireNonNull(graph));
    }

    private static List<Edge> facts(Connection conn, UUID kbId, UUID after, NamedGraph graph) {
        // 限定在一张图里：来源图按证据的出处，导入图按写它进来的那次导入
        String scope = graph == null ? ""
                : "source".equals(graph.kind())
                ? " AND EXISTS (SELECT 1 FROM fact_evidence e JOIN chunks c ON c.id = e.chunk_id "
                        + "JOIN documents d ON d.id = c.document_id "
                        + "WHERE e.fact_id = f.id AND d.source_id = ?::uuid)"
                : " AND f.import_id = ?::uuid";
        String sql = """
                SELECT f.id, f.subject_id, f.predicate_id, f.object_id, f.object_value,
                       %s AS holds_from, %s AS holds_to,
                       f.import_id, i.filename AS import_name
                  FROM facts f
                  LEFT JOIN data_imports i ON i.id = f.import_id
                 WHERE f.kb_id = ? AND f.invalidated_at IS NULL%s
                   AND (?::uuid IS NULL OR f.id > ?::uuid)
                   AND %s AND %s
                 ORDER BY f.id LIMIT ?
                """.formatted(ExportStore.factsHoldsFrom(), ExportStore.factsHoldsTo(), scope,
                SUBJECT_ALIVE.formatted("f"), OBJECT_ALIVE.formatted("f", "f"));
        List<Edge> page = new ArrayList<>();
        List<UUID> ids = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int p = 1;
            ps.setObject(p++, kbId);
            if (graph != null) {
                ps.setObject(p++, graph.ref().id());
            }
            ps.setObject(p++, after);
            ps.setObject(p++, after);
            ps.setInt(p, PAGE);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID importId = ExportStore.getUuid(rs, "import_id");
                    ids.add(ExportStore.getUuid(rs, "id"));
                    page.add(new Edge(ExportStore.getUuid(rs, "id"),
                            ExportStore.getUuid(rs, "subject_id"),
                            ExportStore.getUuid(rs, "predicate_id"),
                            ExportStore.getUuid(rs, "object_id"),
                            ExportStore.jsonOrNull(rs, "object_value"),
                            ExportStore.at(rs, "holds_from"), ExportStore.at(rs, "holds_to"),
                            List.of(), importId == null ? null
                                    : new GraphRef(importId, rs.getString("import_name"))));
                }
            }
        } catch (SQLException e) {
            throw AppException.db("snapshot facts page: " + e.getMessage(), e);
        }
        // 证据出自哪些来源：这一页的事实一次取齐，不逐行去查（限定在一张图里时用不着）
        if (graph == null && !page.isEmpty()) {
            Map<UUID, List<GraphRef>> sources = sourcesOf(conn, ids);
            for (int i = 0; i < page.size(); i++) {
                Edge e = page.get(i);
                List<GraphRef> of = sources.getOrDefault(e.id(), List.of());
                if (!of.isEmpty()) {
                    page.set(i, new Edge(e.id(), e.subjectId(), e.predicateId(), e.objectId(),
                            e.objectValue(), e.holdsFrom(), e.holdsTo(), of, e.imported()));
                }
            }
        }
        return page;
    }

    private static final String SOURCES_OF = """
             SELECT e.fact_id, d.source_id, s.name
               FROM fact_evidence e
               JOIN chunks c ON c.id = e.chunk_id
               JOIN documents d ON d.id = c.document_id
               JOIN sources s ON s.id = d.source_id
              WHERE e.fact_id = ANY(?::uuid[])
              GROUP BY e.fact_id, d.source_id, s.name
              ORDER BY e.fact_id, s.name
            """;

    /** 这几条事实的证据出自哪些来源（上传的文档通常没有来源行，那些事实就不在任何来源图里）。 */
    private static Map<UUID, List<GraphRef>> sourcesOf(Connection conn, List<UUID> factIds) {
        Map<UUID, List<GraphRef>> out = new HashMap<>();
        if (factIds.isEmpty()) {
            return out;
        }
        try (PreparedStatement ps = conn.prepareStatement(SOURCES_OF)) {
            ps.setArray(1, conn.createArrayOf("uuid", factIds.toArray(new UUID[0])));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(ExportStore.getUuid(rs, "fact_id"), k -> new ArrayList<>())
                            .add(new GraphRef(ExportStore.getUuid(rs, "source_id"),
                                    rs.getString("name")));
                }
            }
        } catch (SQLException e) {
            throw AppException.db("snapshot fact sources: " + e.getMessage(), e);
        }
        return out;
    }

    /**
     * 有未撤销断言事实的来源图与导入图（查询页的「图」下拉用）。「现在成立」要等装进快照才知道，
     * 这里只保证图里有东西可放；两端的实体已合并的事实不算。
     */
    public static List<NamedGraph> graphs(Connection conn, UUID kbId) {
        String alive = SUBJECT_ALIVE.formatted("f") + " AND " + OBJECT_ALIVE.formatted("f", "f");
        String sql = """
                SELECT 'source' AS kind, d.source_id AS id, s.name AS name
                  FROM fact_evidence e
                  JOIN facts f ON f.id = e.fact_id
                  JOIN chunks c ON c.id = e.chunk_id
                  JOIN documents d ON d.id = c.document_id
                  JOIN sources s ON s.id = d.source_id
                 WHERE f.kb_id = ? AND f.invalidated_at IS NULL AND %s
                 GROUP BY d.source_id, s.name
                UNION ALL
                SELECT 'import', i.id, i.filename
                  FROM facts f
                  JOIN data_imports i ON i.id = f.import_id
                 WHERE f.kb_id = ? AND f.invalidated_at IS NULL AND %s
                 GROUP BY i.id, i.filename
                 ORDER BY 1, 3
                """.formatted(alive, alive);
        List<NamedGraph> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setObject(1, kbId);
            ps.setObject(2, kbId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new NamedGraph(rs.getString("kind"),
                            new GraphRef(ExportStore.getUuid(rs, "id"), rs.getString("name"))));
                }
            }
        } catch (SQLException e) {
            throw AppException.db("snapshot graphs: " + e.getMessage(), e);
        }
        return out;
    }

    /** 派生事实：未撤销的一页。导出不写它们的现行三元组（推出来的不是谁断言的），查询放进命名图。 */
    public static List<Edge> derivedPage(Connection conn, UUID kbId, UUID after) {
        String sql = """
                SELECT d.id, d.subject_id, d.predicate_id, d.object_id, d.object_value,
                       NULL::timestamptz AS holds_from, NULL::timestamptz AS holds_to
                  FROM derived_facts d
                 WHERE d.kb_id = ? AND d.invalidated_at IS NULL
                   AND (?::uuid IS NULL OR d.id > ?::uuid)
                   AND %s AND %s
                 ORDER BY d.id LIMIT ?
                """.formatted(SUBJECT_ALIVE.formatted("d"), OBJECT_ALIVE.formatted("d", "d"));
        List<Edge> page = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setObject(1, kbId);
            ps.setObject(2, after);
            ps.setObject(3, after);
            ps.setInt(4, PAGE);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    page.add(new Edge(ExportStore.getUuid(rs, "id"),
                            ExportStore.getUuid(rs, "subject_id"),
                            ExportStore.getUuid(rs, "predicate_id"),
                            ExportStore.getUuid(rs, "object_id"),
                            ExportStore.jsonOrNull(rs, "object_value"), null, null));
                }
            }
        } catch (SQLException e) {
            throw AppException.db("snapshot derived page: " + e.getMessage(), e);
        }
        return page;
    }
}
