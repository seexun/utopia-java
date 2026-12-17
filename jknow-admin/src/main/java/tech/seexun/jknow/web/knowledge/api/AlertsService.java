package tech.seexun.jknow.web.knowledge.api;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tech.seexun.jknow.store.entity.AlertGroup;
import tech.seexun.jknow.store.entity.UserRow;
import tech.seexun.jknow.store.mapper.AlertsMapper;
import tech.seexun.jknow.web.knowledge.rbac.VisibleKbs;
import tech.seexun.jknow.web.knowledge.rbac.VisibleKbs.Visibility;

/**
 * 告警中心读面编排（对齐旧仓库 alerts.rs:196-255 list_groups / 295-310 unread_count）。
 *
 * <p>可见性（alerts.rs:336-351 visible）：kb_role 的集合版拆成两个平行数组喂
 * {@code unnest($3::uuid[], $4::int[])}，判定住在 {@link VisibleKbs}（与首页总览共用）。
 * 角色序三处一致（VISIBLE 的 CASE / rank / Role.rank——alerts.rs:364-407 同一不变量）。
 */
@Service
public class AlertsService {

    private final AlertsMapper alerts;
    private final VisibleKbs visible;

    public AlertsService(AlertsMapper alerts, VisibleKbs visible) {
        this.alerts = alerts;
        this.visible = visible;
    }

    /** 一页分组 + 总组数（alerts.rs:205 空串当没搜：前端清空搜索框不该变成搜空字符串）。 */
    public AlertsPage list(UserRow user, String q, long limit, long offset) {
        String query = trimToNull(q);
        Visibility v = visible.of(user);
        List<AlertGroup> items = alerts.selectGroups(user.id(), user.isAdmin(),
                v.ids(), v.ranks(), query, limit, offset);
        long total = alerts.countGroups(user.id(), user.isAdmin(), v.ids(), v.ranks(), query);
        return new AlertsPage(items, total);
    }

    /** 未读角标（alerts_routes.rs:91-97 单独一条路由而不是从列表里数）。 */
    public long unread(UserRow user) {
        Visibility v = visible.of(user);
        return alerts.selectUnreadCount(user.id(), user.isAdmin(), v.ids(), v.ranks());
    }

    /**
     * alerts.rs:261-298 mark_group_read（M5 任务 6 落位）：把一整组标已读。**逐人**——
     * 读过不等于问题没了，别人的未读不受影响。按时间区间圈而不是发 id 列表。
     */
    public int markGroupRead(UserRow user, UUID kbId, String kind,
                              java.time.OffsetDateTime from, java.time.OffsetDateTime to) {
        Visibility v = visible.of(user);
        return alerts.markGroupRead(user.id(), kbId, kind, from, to, user.isAdmin(),
                v.ids(), v.ranks());
    }

    /** alerts.rs:316-332 mark_all_read（M5 任务 6 落位）：全部已读，同一可见性谓词。 */
    public int markAllRead(UserRow user) {
        Visibility v = visible.of(user);
        return alerts.markAllRead(user.id(), user.isAdmin(), v.ids(), v.ranks());
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    /** alerts.rs:178-181 GroupPage（一页分组 + 总组数）。 */
    public record AlertsPage(List<AlertGroup> items, long total) {
    }
}
