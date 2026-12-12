package tech.seexun.jknow.web.knowledge.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import tech.seexun.jknow.common.uuids.Uuids;

/**
 * 库设置更新校验（M15/M16：PATCH 名字与建库同一 1-64 码点规则、描述上限 2000、
 * 推断间隔合法域 5..10080 在应用层 422 而不是 CHECK 炸 500）与库成员守卫
 * （C5/C6：目标用户不存在 / 停用 404、最后一个管理员不许降级 / 移出
 * last_admin_demote / last_admin_remove——系统管理员的隐式 Owner 既不算「最后一个」
 * 也不会被矩阵改动降级）。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class KbSettingsAndMembersTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);

    private UUID orgId;
    private UUID ownerId;
    private UUID memberId;
    private UUID sysadminId;
    private UUID wsId;
    private final List<UUID> kbs = new ArrayList<>();

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-kbset-" + RUN + "')", orgId);
        ownerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Kb Owner')", ownerId, orgId,
                "kbset-o-" + RUN + "@test.local");
        memberId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Kb Member')", memberId, orgId,
                "kbset-m-" + RUN + "@test.local");
        sysadminId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Kb Sysadmin', TRUE)", sysadminId, orgId,
                "kbset-s-" + RUN + "@test.local");
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, 'ws-kbset-" + RUN + "')",
                wsId, orgId);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'owner')",
                ownerId, wsId);
    }

    @AfterAll
    void cleanup() {
        jdbc.update("DELETE FROM jobs WHERE payload->>'kb_id' IN "
                + "(SELECT id::text FROM knowledge_bases WHERE workspace_id = ?)", wsId);
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?, ?, ?)",
                "kbset-o-" + RUN + "@test.local", "kbset-m-" + RUN + "@test.local",
                "kbset-s-" + RUN + "@test.local");
    }

    /** 直插一个库，owner 进矩阵 admin（is_default=false：不受「默认库」语义影响）。 */
    private UUID createKb(String name) {
        UUID kb = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, ?)",
                kb, wsId, name);
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')",
                kb, ownerId);
        kbs.add(kb);
        return kb;
    }

    // ---- PATCH /api/v1/kbs/{id} 的校验（M15/M16） ----

    @Test
    void patchKbValidatesNameDescriptionAndInterval() throws Exception {
        UUID kb = createKb("kbset-patch-" + RUN);
        // 名字：空串 / 全空格 / 65 码点都拒（与建库同一文案与规则）
        assertEquals("bad_name", patch("/api/v1/kbs/" + kb, ownerId, "{\"name\": \"\"}")
                .body().path("code").asText());
        assertEquals("bad_name", patch("/api/v1/kbs/" + kb, ownerId, "{\"name\": \"   \"}")
                .body().path("code").asText(), "全空格 trim 后为空");
        assertEquals("bad_name", patch("/api/v1/kbs/" + kb, ownerId,
                "{\"name\": \"" + "a".repeat(65) + "\"}").body().path("code").asText());
        // 边界另一侧：64 码点 CJK 合法，落库的是 trim 结果
        Resp renamed = patch("/api/v1/kbs/" + kb, ownerId,
                "{\"name\": \"  " + "端".repeat(64) + "  \"}");
        assertEquals(200, renamed.status(), renamed.raw());
        assertEquals("端".repeat(64), jdbc.queryForObject(
                "SELECT name FROM knowledge_bases WHERE id = ?", String.class, kb));

        // 描述：2000 码点收，2001 拒
        assertEquals(422, patch("/api/v1/kbs/" + kb, ownerId,
                "{\"description\": \"" + "字".repeat(2001) + "\"}").status());
        assertEquals("bad_description", patch("/api/v1/kbs/" + kb, ownerId,
                "{\"description\": \"" + "字".repeat(2001) + "\"}").body().path("code").asText());
        assertEquals(200, patch("/api/v1/kbs/" + kb, ownerId,
                "{\"description\": \"" + "字".repeat(2000) + "\"}").status(), renamed.raw());

        // 推断间隔：数据库 CHECK 的合法域 5..10080 在应用层 422，不再炸 500
        for (int bad : new int[] {4, 0, -5, 10081}) {
            Resp resp = patch("/api/v1/kbs/" + kb, ownerId,
                    "{\"inference_interval_minutes\": " + bad + "}");
            assertEquals(422, resp.status(), "间隔 " + bad + " 应 422：" + resp.raw());
            assertEquals("bad_inference_interval", resp.body().path("code").asText());
        }
        assertEquals(200, patch("/api/v1/kbs/" + kb, ownerId,
                "{\"inference_interval_minutes\": 5}").status());
        assertEquals(200, patch("/api/v1/kbs/" + kb, ownerId,
                "{\"inference_interval_minutes\": 10080}").status());
    }

    // ---- PUT/DELETE /api/v1/kbs/{id}/members/{userId} 的守卫（C5/C6） ----

    @Test
    void kbMemberTargetMustBeAnActiveUser() throws Exception {
        UUID kb = createKb("kbset-member-" + RUN);
        // 不存在的用户 404（此前外键炸 500）
        assertEquals(404, put("/api/v1/kbs/" + kb + "/members/" + UUID.randomUUID(), ownerId,
                "{\"role\":\"viewer\"}").status());
        // 停用的用户同样 404
        UUID ghost = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Kb Ghost')", ghost, orgId,
                "kbset-g-" + RUN + "@test.local");
        jdbc.update("UPDATE sys_user SET status = '1' WHERE utopia_uuid = ?", ghost);
        try {
            assertEquals(404, put("/api/v1/kbs/" + kb + "/members/" + ghost, ownerId,
                    "{\"role\":\"viewer\"}").status(), "停用用户不该授成成员");
        } finally {
            jdbc.update("CALL jknow_test_user_cleanup_uuid(?)", ghost);
        }
    }

    @Test
    void lastMatrixAdminCannotBeDemotedOrRemoved() throws Exception {
        UUID kb = createKb("kbset-guard-" + RUN);
        // 系统管理员隐式 Owner（KbAccess.kbRole 先判 is_admin）也算有效 admin——要把
        // 「谁也管不了」的部署真造出来：部署里仅有的两条系统管理员（内建 user 1 与
        // fixture 的）临时停用，走完还原
        jdbc.update("UPDATE sys_user SET status = '1' WHERE user_id = 1 OR utopia_uuid = ?",
                sysadminId);
        try {
            // owner 是矩阵里唯一的 admin：降级 / 移出都拒
            Resp demote = put("/api/v1/kbs/" + kb + "/members/" + ownerId, ownerId,
                    "{\"role\":\"viewer\"}");
            assertEquals(422, demote.status(), demote.raw());
            assertEquals("last_admin_demote", demote.body().path("code").asText());
            Resp remove = delete("/api/v1/kbs/" + kb + "/members/" + ownerId, ownerId);
            assertEquals(422, remove.status(), remove.raw());
            assertEquals("last_admin_remove", remove.body().path("code").asText());

            // 第二个 admin 到位后守卫松手：owner 可降、可出（库里仍有 admin）——
            // owner 降级 / 移出后自己就没了管理权，这两步换 memberId 来做
            assertEquals(200, put("/api/v1/kbs/" + kb + "/members/" + memberId, ownerId,
                    "{\"role\":\"admin\"}").status());
            assertEquals(200, put("/api/v1/kbs/" + kb + "/members/" + ownerId, memberId,
                    "{\"role\":\"viewer\"}").status(), "还有另一个 admin，降级放行");
            // 降成 viewer 的行可以移出（不再是 admin）
            assertEquals(200, delete("/api/v1/kbs/" + kb + "/members/" + ownerId, memberId)
                    .status());
        } finally {
            jdbc.update("UPDATE sys_user SET status = '0' WHERE user_id = 1 OR utopia_uuid = ?",
                    sysadminId);
        }
        // 不是成员的用户 404（此时 owner 已不在矩阵，动作换 memberId）
        assertEquals(404, delete("/api/v1/kbs/" + kb + "/members/" + ownerId, memberId).status());
    }

    @Test
    void sysAdminCountsSoTheLastMatrixAdminMayLeave() throws Exception {
        UUID kb = createKb("kbset-sys-" + RUN);
        // 系统管理员在（隐式 Owner）：矩阵只剩 owner 一个 admin 时移出 owner 放行
        // ——库里仍有系统管理员管得了，守卫不该误拦
        assertEquals(200, put("/api/v1/kbs/" + kb + "/members/" + sysadminId, ownerId,
                "{\"role\":\"admin\"}").status());
        assertEquals(200, delete("/api/v1/kbs/" + kb + "/members/" + ownerId, ownerId).status(),
                "还有系统管理员能管，不拦");
        // owner 出了矩阵后自己也管不了这个库了（open 库只给 Viewer）——后续动作换
        // 系统管理员来做（隐式 Owner 全通）
        // 反向：把系统管理员写进矩阵再降级 / 移出，都不减他的有效角色——不需要守卫
        assertEquals(200, put("/api/v1/kbs/" + kb + "/members/" + sysadminId, sysadminId,
                "{\"role\":\"viewer\"}").status(), "系统管理员降不下去，守卫不拦");
        assertEquals(200, delete("/api/v1/kbs/" + kb + "/members/" + sysadminId, sysadminId)
                .status());
    }

    // ---- 活动台账的日期范围（C3）：止日含整天 ----

    @Test
    void auditUntilDateIncludesTheWholeDay() throws Exception {
        UUID kb = createKb("kbset-audit-" + RUN);
        // 今天（部署本地时区）正午的一条台账：止日=今天时必须数得进来——
        // 修复前 until 被解析成今天 00:00（UTC）且 SQL 是 created_at < until，整天丢失
        jdbc.update("INSERT INTO audit_events (id, kb_id, actor_id, action, target_kind, detail, "
                + "created_at) VALUES (?, ?, ?, 'kb.updated', 'kb', '{}', "
                + "date_trunc('day', now()) + interval '12 hours')",
                UUID.randomUUID(), kb, ownerId);
        String today = java.time.LocalDate.now().toString();
        Resp sameDay = get("/api/v1/kbs/" + kb + "/audit?since=" + today + "&until=" + today,
                ownerId);
        assertEquals(200, sameDay.status(), sameDay.raw());
        assertTrue(sameDay.body().path("total").asLong() >= 1,
                "止日当天的台账要包含整天：" + sameDay.raw());
        // 止日是次日当然也包住它
        Resp nextDay = get("/api/v1/kbs/" + kb + "/audit?since=" + today + "&until="
                + java.time.LocalDate.now().plusDays(1), ownerId);
        assertEquals(200, nextDay.status());
        assertTrue(nextDay.body().path("total").asLong() >= 1);
        // 完整时间戳仍然直收（止日不带 +1 天——那就是时刻比较）
        Resp instants = get("/api/v1/kbs/" + kb + "/audit?since="
                + java.time.LocalDate.now() + "T00:00:00Z&until="
                + java.time.LocalDate.now() + "T23:59:59Z", ownerId);
        assertEquals(200, instants.status(), instants.raw());
        // 坏日期 422
        assertEquals("bad_date", get("/api/v1/kbs/" + kb + "/audit?since=xx", ownerId)
                .body().path("code").asText());
    }
}
