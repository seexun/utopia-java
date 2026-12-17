package tech.seexun.jknow.web.knowledge.rbac;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tech.seexun.jknow.store.entity.UserRow;
import tech.seexun.jknow.store.mapper.KbFamilyMapper;
import tech.seexun.jknow.store.mapper.KbFamilyMapper.VisibleKbRole;
import tech.seexun.jknow.store.mapper.KbMapper;

/**
 * 一个用户能看到哪些库——{@code kb_role} 的集合版（access.rs:50-80 visible_kb_roles）。
 * 三条分支与 {@link KbAccess} 的单库判定一一对应：
 * is_admin → 全部库，Owner；矩阵（kb_members）有记录 → 矩阵角色（优先于 open）；
 * open 库 + 工作区成员 → Viewer。
 *
 * <p>返回 (kb_id, rank) 两个平行数组，喂给 SQL 的 {@code unnest($1::uuid[], $2::int[])}。
 * 告警中心与首页总览共用这一份——跨库的读面都要先过这道可见性。
 */
@Component
public class VisibleKbs {

    private final KbFamilyMapper kbFamily;
    private final KbMapper kbs;

    public VisibleKbs(KbFamilyMapper kbFamily, KbMapper kbs) {
        this.kbFamily = kbFamily;
        this.kbs = kbs;
    }

    /** 可见性平行数组（kb_id, rank）。角色序与 {@link Role#rank()} 一致。 */
    public record Visibility(List<UUID> ids, List<Integer> ranks) {
    }

    public Visibility of(UserRow user) {
        List<UUID> ids = new ArrayList<>();
        List<Integer> ranks = new ArrayList<>();
        if (user.isAdmin()) {
            // access.rs:51-56：is_admin → 全部 KB，Owner（rank 3）
            for (UUID kbId : kbs.selectAllIds()) {
                ids.add(kbId);
                ranks.add(Role.OWNER.rank());
            }
            return new Visibility(ids, ranks);
        }
        for (VisibleKbRole row : kbFamily.selectVisibleKbRoles(user.id())) {
            // 矩阵优先于 open——跟 kb_role 一样，矩阵有记录就不再看 visibility
            if (row.matrixRole() != null) {
                Role r = Role.parse(row.matrixRole());
                if (r != null) {
                    ids.add(row.id());
                    ranks.add(r.rank());
                }
            } else if (row.openMember()) {
                ids.add(row.id());
                ranks.add(Role.VIEWER.rank());
            }
        }
        return new Visibility(ids, ranks);
    }
}
