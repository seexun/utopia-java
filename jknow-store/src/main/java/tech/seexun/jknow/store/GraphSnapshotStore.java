package tech.seexun.jknow.store;

import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import tech.seexun.jknow.common.AppException;

/**
 * SPARQL 用的读取面：把一座库装进内存数据集要的三样——规模、现行断言事实、现行派生事实。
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

    /** 快照里的一条事实：铸一条边要用的全部。派生事实没有读出来的区间，后两样为 null。 */
    public record Edge(UUID id, UUID subjectId, UUID predicateId, UUID objectId, JsonNode objectValue,
                       OffsetDateTime holdsFrom, OffsetDateTime holdsTo) {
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

    /** 断言事实：未撤销的一页，按 id 分页（id 是 uuid v7，按它排序即按写入顺序）。 */
    public static List<Edge> factsPage(Connection conn, UUID kbId, UUID after) {
        String sql = """
                SELECT f.id, f.subject_id, f.predicate_id, f.object_id, f.object_value,
                       %s AS holds_from, %s AS holds_to
                  FROM facts f
                 WHERE f.kb_id = ? AND f.invalidated_at IS NULL
                   AND (?::uuid IS NULL OR f.id > ?::uuid)
                   AND %s AND %s
                 ORDER BY f.id LIMIT ?
                """.formatted(ExportStore.factsHoldsFrom(), ExportStore.factsHoldsTo(),
                SUBJECT_ALIVE.formatted("f"), OBJECT_ALIVE.formatted("f", "f"));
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
                            ExportStore.jsonOrNull(rs, "object_value"),
                            ExportStore.at(rs, "holds_from"), ExportStore.at(rs, "holds_to")));
                }
            }
        } catch (SQLException e) {
            throw AppException.db("snapshot facts page: " + e.getMessage(), e);
        }
        return page;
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
