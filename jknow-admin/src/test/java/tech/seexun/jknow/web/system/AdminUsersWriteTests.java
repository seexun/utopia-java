package tech.seexun.jknow.web.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tech.seexun.jknow.common.constant.CacheConstants;
import tech.seexun.jknow.common.core.domain.entity.SysUser;
import tech.seexun.jknow.common.core.domain.model.LoginUser;
import tech.seexun.jknow.common.core.redis.RedisCache;
import tech.seexun.jknow.framework.web.service.TokenService;
import tech.seexun.jknow.web.knowledge.api.ApiTestBase;

/**
 * 「基础配置 → 用户 / 部署」写面接真（F 组，M13）+ 数据源测试连接 / 授权（G 组，MP1/C6）：
 * 建账号走若依同一条路（user_name=email + BCrypt + memberships 角色）、停/复活是状态位
 * 软口径并踢会话、部署三件套与模型限额落库、越界 422、密文打不开的源测试连接回
 * {ok:false, error} 且「最近测试」刷新、授权对不存在的源/工作区 404。
 */
public class AdminUsersWriteTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);

    private static UUID orgId;
    private static UUID wsId;
    private static UUID adminUuid;   // 挂了超管角色的 fixture（requireAdmin 通道）
    private static UUID builtinUuid; // 给内置 admin（user_id=1）补的 utopia_uuid，测完还原
    private static UUID builtinOriginal; // admin 原本的 utopia_uuid（列 NOT NULL，还原用原值）

    @Autowired
    private TokenService tokenService;
    @Autowired
    private RedisCache redisCache;
    @Autowired
    private tech.seexun.jknow.system.service.ISysUserService userService;
    @Autowired
    private tech.seexun.jknow.framework.web.service.SysPermissionService permissionService;

    @BeforeAll
    void fixture() {
        orgId = UUID.randomUUID();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, ?)", orgId, "org-adminwrite-" + RUN);
        wsId = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, ?)",
                wsId, orgId, "ws-adminwrite-" + RUN);
        adminUuid = UUID.randomUUID();
        jdbc.update("CALL jknow_test_user(?, ?, ?, ?, ?)",
                adminUuid, orgId, "adminwrite-" + RUN + "@test.local", "写面管理员 " + RUN, true);
        builtinOriginal = jdbc.queryForObject(
                "SELECT utopia_uuid FROM sys_user WHERE user_id = 1", UUID.class);
    }

    @AfterAll
    void cleanup() {
        jdbc.update("DELETE FROM sys_user_role WHERE user_id IN"
                + " (SELECT user_id FROM sys_user WHERE user_name LIKE 'wtest-" + RUN + "-%')");
        jdbc.update("DELETE FROM sys_user WHERE user_name LIKE 'wtest-" + RUN + "-%'");
        jdbc.update("CALL jknow_test_user_cleanup_uuid(?)", adminUuid);
        if (builtinUuid != null) {
            jdbc.update("UPDATE sys_user SET utopia_uuid = ? WHERE user_id = 1", builtinOriginal);
        }
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        // 部署设置还原成迁移缺省（V0001/V0011/V0126），不把测试值留给同类
        jdbc.update("UPDATE deployment_settings SET worker_concurrency = 64,"
                + " default_model_concurrency = 10, default_ontology_lang = 'zh'");
        jdbc.update("DELETE FROM model_concurrency WHERE base_url = ?", "wtest://models/" + RUN);
    }

    private Resp adminPut(String uri, String json) throws Exception {
        return performReq(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put(uri).contentType(MediaType.APPLICATION_JSON).content(json).with(admin()));
    }

    private Resp adminPost(String uri, String json) throws Exception {
        return performReq(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post(uri).contentType(MediaType.APPLICATION_JSON).content(json).with(admin()));
    }

    private Resp adminDelete(String uri) throws Exception {
        return performReq(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete(uri).with(admin()));
    }

    private Resp performReq(MockHttpServletRequestBuilder builder) throws Exception {
        TestSecurityContextHolder.clearContext();
        var result = mockMvc.perform(builder).andReturn();
        String raw = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        com.fasterxml.jackson.databind.JsonNode body = null;
        if (!raw.isEmpty()) {
            try {
                body = mapper.readTree(raw);
            } catch (Exception e) {
                body = null;
            }
        }
        return new Resp(result.getResponse().getStatus(), body, raw);
    }

    /** 超管登录态（requireAdmin 看 UserRow.is_admin，桥接按 sys_user_role 折算）。 */
    private RequestPostProcessor admin() {
        Long userId = jdbc.queryForObject(
                "SELECT user_id FROM sys_user WHERE utopia_uuid = ?", Long.class, adminUuid);
        SysUser sysUser = new SysUser();
        sysUser.setUserId(userId);
        LoginUser loginUser = new LoginUser(userId, null, sysUser, java.util.Set.of("*:*:*"));
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(loginUser, null, loginUser.getAuthorities());
        return SecurityMockMvcRequestPostProcessors.authentication(authentication);
    }

    // —— F.1：建账号 ——

    /** 建号请求体：带请求指定的工作区（成员表显示的是当前工作区，落点由请求体给）。 */
    private String createBody(String email, String displayName, String password, String role) {
        return "{\"email\":\"" + email + "\",\"display_name\":\"" + displayName
                + "\",\"password\":\"" + password + "\",\"role\":\"" + role
                + "\",\"workspace_id\":\"" + wsId + "\"}";
    }

    @Test
    void createUserLandsAccountMembershipAndRole() throws Exception {
        String email = "wtest-" + RUN + "-a@test.local";
        Resp resp = adminPost("/api/v1/admin/users",
                createBody(email, "写面用户A", "12345", "editor"));
        assertEquals(200, resp.status(), "got: " + resp.raw());
        assertEquals(email, resp.body().path("user").path("email").asText());
        assertFalse(resp.body().path("user").path("is_admin").asBoolean(), "建出来的人不是系统管理员");

        Long newUserId = jdbc.queryForObject(
                "SELECT user_id FROM sys_user WHERE user_name = ?", Long.class, email);
        assertNotNull(newUserId, "sys_user 应建出行（若依同一条路）");
        String nickName = jdbc.queryForObject(
                "SELECT nick_name FROM sys_user WHERE user_name = ?", String.class, email);
        assertEquals("写面用户A", nickName);
        String password = jdbc.queryForObject(
                "SELECT password FROM sys_user WHERE user_name = ?", String.class, email);
        assertTrue(password.startsWith("$2"), "口令应是 BCrypt 哈希");
        assertNotEquals("12345", password);
        String memberRole = jdbc.queryForObject(
                "SELECT role FROM memberships WHERE user_id = ? AND workspace_id = ?",
                String.class, UUID.fromString(resp.body().path("user").path("id").asText()), wsId);
        assertEquals("editor", memberRole, "memberships 应落请求指定的工作区并带所选角色");
        Integer commonRows = jdbc.queryForObject(
                "SELECT count(*) FROM sys_user_role WHERE user_id = ? AND role_id = 2",
                Integer.class, newUserId);
        assertEquals(1, commonRows, "应授若依「普通角色」（角色 2）——知识接口权限位挂它身上");
        Integer superRows = jdbc.queryForObject(
                "SELECT count(*) FROM sys_user_role WHERE user_id = ? AND role_id = 1",
                Integer.class, newUserId);
        assertEquals(0, superRows, "不应授超级管理员（工作区角色 ≠ 部署级 is_admin）");
    }

    @Test
    void createUserWithAdminRoleIsWorkspaceAdminOnly() throws Exception {
        String email = "wtest-" + RUN + "-adm@test.local";
        Resp resp = adminPost("/api/v1/admin/users",
                createBody(email, "写面管理员", "12345", "admin"));
        assertEquals(200, resp.status(), "got: " + resp.raw());
        assertFalse(resp.body().path("user").path("is_admin").asBoolean(),
                "工作区管理员不是部署级 is_admin");
        Long newUserId = jdbc.queryForObject(
                "SELECT user_id FROM sys_user WHERE user_name = ?", Long.class, email);
        Integer superRows = jdbc.queryForObject(
                "SELECT count(*) FROM sys_user_role WHERE user_id = ? AND role_id = 1",
                Integer.class, newUserId);
        assertEquals(0, superRows, "任何 role 都不授角色 1（超级管理员）");
        Integer commonRows = jdbc.queryForObject(
                "SELECT count(*) FROM sys_user_role WHERE user_id = ? AND role_id = 2",
                Integer.class, newUserId);
        assertEquals(1, commonRows, "admin 工作区角色同样授若依「普通角色」（角色 2）");
    }

    /** 三种工作区角色建出来的账号都能正常用知识接口：权限集合里有知识位（角色 2 承载）、
     *  列工作区 200、谁都不是超级管理员（deactivated 面 403）。 */
    @Test
    void createUserAllRolesGetCommonRoleAndKnowledgePerms() throws Exception {
        String[] roles = {"admin", "editor", "viewer"};
        for (String role : roles) {
            String email = "wtest-" + RUN + "-perm-" + role + "@test.local";
            Resp resp = adminPost("/api/v1/admin/users",
                    createBody(email, "权限面" + role, "12345", role));
            assertEquals(200, resp.status(), "got: " + resp.raw());
            Long newUserId = jdbc.queryForObject(
                    "SELECT user_id FROM sys_user WHERE user_name = ?", Long.class, email);
            SysUser created = userService.selectUserById(newUserId);
            java.util.Set<String> perms = permissionService.getMenuPermission(created);
            assertTrue(perms.contains("knowledge:workspace:list"),
                    role + " 建出来的账号应有知识区权限位（角色 2 承载），got: " + perms);
            // 以登录链同源的权限集铸会话，走真实 @ss.hasPermi 面
            String jwt = mintSessionWithDbPerms(newUserId);
            Resp workspaces = performReq(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .get("/api/v1/workspaces").header("Authorization", "Bearer " + jwt));
            assertEquals(200, workspaces.status(), role + " 列工作区应通，got: " + workspaces.raw());
            Resp deactivated = performReq(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .get("/api/v1/users/deactivated").header("Authorization", "Bearer " + jwt));
            assertEquals(403, deactivated.status(), role + " 不应是超级管理员，got: " + deactivated.raw());
        }
    }

    @Test
    void createUserValidationRejects() throws Exception {
        String dup = "wtest-" + RUN + "-dup@test.local";
        assertEquals(200, adminPost("/api/v1/admin/users",
                createBody(dup, "占位", "12345", "viewer")).status());
        // 重复邮箱（在职唯一）→ 422 且原因清楚
        Resp taken = adminPost("/api/v1/admin/users",
                createBody(dup, "重名", "12345", "viewer"));
        assertEquals(422, taken.status(), "got: " + taken.raw());
        assertEquals("email_taken", taken.body().path("code").asText());
        // role 不在三个之内
        Resp badRole = adminPost("/api/v1/admin/users",
                createBody("wtest-" + RUN + "-x@test.local", "x", "12345", "owner"));
        assertEquals(422, badRole.status());
        assertEquals("bad_role", badRole.body().path("code").asText());
        // 口令出 5–20
        Resp badPwd = adminPost("/api/v1/admin/users",
                createBody("wtest-" + RUN + "-x@test.local", "x", "1234", "viewer"));
        assertEquals(422, badPwd.status());
        assertEquals("bad_password", badPwd.body().path("code").asText());
        // 邮箱格式
        Resp badEmail = adminPost("/api/v1/admin/users",
                createBody("not-an-email", "x", "12345", "viewer"));
        assertEquals(422, badEmail.status());
        assertEquals("bad_email", badEmail.body().path("code").asText());
        // 空邮箱（邮箱是登录名，必填——AccountRules 的「填了才校验」口径在登录名上不适用）
        Resp emptyEmail = adminPost("/api/v1/admin/users",
                createBody("", "x", "12345", "viewer"));
        assertEquals(422, emptyEmail.status(), "got: " + emptyEmail.raw());
        assertEquals("bad_email", emptyEmail.body().path("code").asText());
        // 显示名 31 字符（nick_name varchar(30)）
        Resp badName = adminPost("/api/v1/admin/users",
                createBody("wtest-" + RUN + "-x@test.local",
                        "一二三四五六七八九十一二三四五六七八九十一二三四五六七八九十1", "12345", "viewer"));
        assertEquals(422, badName.status());
        assertEquals("bad_display_name", badName.body().path("code").asText());
        // 工作区：缺键 → 422
        Resp noWorkspace = adminPost("/api/v1/admin/users",
                "{\"email\":\"wtest-" + RUN + "-y@test.local\",\"display_name\":\"y\",\"password\":\"12345\",\"role\":\"viewer\"}");
        assertEquals(422, noWorkspace.status(), "got: " + noWorkspace.raw());
        assertEquals("bad_workspace", noWorkspace.body().path("code").asText());
        // 工作区：不是 UUID → 422
        Resp badWorkspace = adminPost("/api/v1/admin/users",
                "{\"email\":\"wtest-" + RUN + "-y@test.local\",\"display_name\":\"y\",\"password\":\"12345\",\"role\":\"viewer\",\"workspace_id\":\"not-a-uuid\"}");
        assertEquals(422, badWorkspace.status());
        assertEquals("bad_workspace", badWorkspace.body().path("code").asText());
        // 工作区：不存在 → 404
        Resp missingWorkspace = adminPost("/api/v1/admin/users",
                createBody("wtest-" + RUN + "-y@test.local", "y", "12345", "viewer")
                        .replace(wsId.toString(), UUID.randomUUID().toString()));
        assertEquals(404, missingWorkspace.status(), "got: " + missingWorkspace.raw());
    }

    // —— F.2：停用 / 恢复 + 会话踢除 ——

    @Test
    void deactivateAndReactivateLifecycle() throws Exception {
        String email = "wtest-" + RUN + "-life@test.local";
        Resp created = adminPost("/api/v1/admin/users",
                createBody(email, "生命周期", "12345", "viewer"));
        UUID targetUuid = UUID.fromString(created.body().path("user").path("id").asText());
        Long targetUserId = jdbc.queryForObject(
                "SELECT user_id FROM sys_user WHERE user_name = ?", Long.class, email);

        // 铸一枚在线会话，停用后必须消失
        mintSession(targetUserId);
        assertNotNull(sessionKey(targetUserId), "会话应落 redis");

        Resp deact = adminDelete("/api/v1/admin/users/" + targetUuid);
        assertEquals(200, deact.status(), "got: " + deact.raw());
        String status = jdbc.queryForObject(
                "SELECT status FROM sys_user WHERE user_name = ?", String.class, email);
        assertEquals("1", status, "停用是状态位软口径");
        assertNull(sessionKey(targetUserId), "停用后在线会话应被踢掉");

        // 停用列表看得到、在职列表看不到
        boolean inDeactivated = get("/api/v1/users/deactivated", adminUuid).body().toString()
                .contains(targetUuid.toString());
        assertTrue(inDeactivated, "停用后应出现在 deactivated 列表");

        Resp react = adminPost("/api/v1/admin/users/" + targetUuid, "");
        assertEquals(200, react.status(), "got: " + react.raw());
        status = jdbc.queryForObject(
                "SELECT status FROM sys_user WHERE user_name = ?", String.class, email);
        assertEquals("0", status, "恢复后状态位回正常");

        // 守卫：自己不许停、内置超管不许停、不存在 404
        Resp self = adminDelete("/api/v1/admin/users/" + adminUuid);
        assertEquals(409, self.status(), "got: " + self.raw());
        jdbc.update("UPDATE sys_user SET utopia_uuid = ? WHERE user_id = 1", builtinUuid = UUID.randomUUID());
        Resp builtin = adminDelete("/api/v1/admin/users/" + builtinUuid);
        assertEquals(409, builtin.status(), "got: " + builtin.raw());
        assertEquals(404, adminDelete("/api/v1/admin/users/" + UUID.randomUUID()).status());
    }

    // —— F.3 + F.4：部署配置 ——

    @Test
    void putDeploymentValidatesAndPersists() throws Exception {
        assertEquals(200, adminPut("/api/v1/admin/deployment", "{\"worker_concurrency\":100}").status());
        assertEquals(100, jdbc.queryForObject(
                "SELECT worker_concurrency FROM deployment_settings", Integer.class));
        Resp badWorker = adminPut("/api/v1/admin/deployment", "{\"worker_concurrency\":0}");
        assertEquals(422, badWorker.status());
        assertEquals("concurrency_range", badWorker.body().path("code").asText());

        assertEquals(200, adminPut("/api/v1/admin/deployment", "{\"default_model_concurrency\":5}").status());
        assertEquals(5, jdbc.queryForObject(
                "SELECT default_model_concurrency FROM deployment_settings", Integer.class));
        Resp badDefault = adminPut("/api/v1/admin/deployment", "{\"default_model_concurrency\":0}");
        assertEquals(422, badDefault.status());
        assertEquals("concurrency_range", badDefault.body().path("code").asText());

        assertEquals(200, adminPut("/api/v1/admin/deployment",
                "{\"default_ontology_lang\":\"zh\"}").status());
        assertEquals("zh", jdbc.queryForObject(
                "SELECT default_ontology_lang FROM deployment_settings", String.class));
        Resp badLang = adminPut("/api/v1/admin/deployment", "{\"default_ontology_lang\":\"fr\"}");
        assertEquals(422, badLang.status());
        assertEquals("bad_ontology_lang", badLang.body().path("code").asText());

        // 模型限额：UPSERT / 删除 / 越界
        String base = "wtest://models/" + RUN;
        assertEquals(200, adminPut("/api/v1/admin/deployment",
                "{\"model_limit\":{\"base_url\":\"" + base + "\",\"model\":\"m1\",\"max_concurrent\":7}}").status());
        Integer limit = jdbc.queryForObject(
                "SELECT max_concurrent FROM model_concurrency WHERE base_url = ? AND model = 'm1'",
                Integer.class, base);
        assertEquals(7, limit);
        assertEquals(200, adminPut("/api/v1/admin/deployment",
                "{\"model_limit\":{\"base_url\":\"" + base + "\",\"model\":\"m1\",\"max_concurrent\":null}}").status());
        Integer gone = jdbc.queryForObject(
                "SELECT count(*) FROM model_concurrency WHERE base_url = ? AND model = 'm1'",
                Integer.class, base);
        assertEquals(0, gone, "max_concurrent=null 是删限额行");
        Resp badLimit = adminPut("/api/v1/admin/deployment",
                "{\"model_limit\":{\"base_url\":\"" + base + "\",\"model\":\"m1\",\"max_concurrent\":300}}");
        assertEquals(422, badLimit.status());
        assertEquals("concurrency_range", badLimit.body().path("code").asText());
    }

    @Test
    void putDeploymentValidatesAllKeysBeforeWriting() throws Exception {
        // 合法键 + 非法键同请求：整体 422，合法键不得半截落库
        Integer workerBefore = jdbc.queryForObject(
                "SELECT worker_concurrency FROM deployment_settings", Integer.class);
        Resp resp = adminPut("/api/v1/admin/deployment",
                "{\"worker_concurrency\":88,\"default_ontology_lang\":\"fr\"}");
        assertEquals(422, resp.status(), "got: " + resp.raw());
        Integer workerAfter = jdbc.queryForObject(
                "SELECT worker_concurrency FROM deployment_settings", Integer.class);
        assertEquals(workerBefore, workerAfter, "校验失败不得部分落库");
    }

    // —— G.1：密文打不开的源测试连接 ——

    @Test
    void testDataSourceWithUnopenableSecretRecordsFailure() throws Exception {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO data_sources (id, name, engine, conn_string) VALUES (?, ?, 'postgres', ?)",
                id, "wtest-sealed-" + RUN, "enc:v1:AAAA");
        try {
            Resp resp = adminPost("/api/v1/admin/data-sources/" + id + "/test", "{}");
            assertEquals(200, resp.status(), "got: " + resp.raw());
            assertEquals(false, resp.body().path("ok").asBoolean());
            // 打不开的四种原因（密钥未加载 / 不是合法 Base64 / 数据不完整 / 别的密钥封的）
            // 都带「无法开封」；用例锁的是「失败记下来 + 给人看的原因」，不是某一种原因
            assertTrue(resp.body().path("error").asText().contains("无法开封"),
                    "got: " + resp.raw());
            Boolean lastOk = jdbc.queryForObject(
                    "SELECT last_test_ok FROM data_sources WHERE id = ?", Boolean.class, id);
            assertEquals(false, lastOk, "「最近测试」应记为失败");
            java.sql.Timestamp lastAt = jdbc.queryForObject(
                    "SELECT last_test_at FROM data_sources WHERE id = ?", java.sql.Timestamp.class, id);
            assertNotNull(lastAt, "last_test_at 应刷新");
        } finally {
            jdbc.update("DELETE FROM data_sources WHERE id = ?", id);
        }
    }

    // —— G.2：授权对不存在的源 / 工作区 404 ——

    @Test
    void grantsWithMissingSourceOrWorkspaceAre404() throws Exception {
        UUID sourceId = UUID.randomUUID();
        jdbc.update("INSERT INTO data_sources (id, name, engine, conn_string) VALUES (?, ?, 'postgres', ?)",
                sourceId, "wtest-grant-" + RUN, "postgresql://u:p@127.0.0.1:1/db");
        try {
            assertEquals(404, adminPut(
                    "/api/v1/admin/data-sources/" + sourceId + "/grants/" + UUID.randomUUID(), "").status(),
                    "工作区不存在应 404");
            assertEquals(404, adminPut(
                    "/api/v1/admin/data-sources/" + UUID.randomUUID() + "/grants/" + wsId, "").status(),
                    "源不存在应 404");
            assertEquals(404, adminDelete(
                    "/api/v1/admin/data-sources/" + sourceId + "/grants/" + UUID.randomUUID()).status());
        } finally {
            jdbc.update("DELETE FROM data_sources WHERE id = ?", sourceId);
        }
    }

    // —— 会话铸key助手（同 AccountLifecycleTests 的口径）——

    private void mintSession(Long userId) {
        SysUser sysUser = new SysUser();
        sysUser.setUserId(userId);
        // 权限集用 HashSet：Set.of 的不可变集合类名不在 FastJson2 autotype 白名单里，
        // redis 往返后 permissions 会被丢掉（生产登录链的权限集本来就是 HashSet）
        LoginUser loginUser = new LoginUser(userId, null, sysUser,
                new java.util.HashSet<>(java.util.Set.of("*:*:*")));
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(new MockHttpServletRequest()));
        try {
            tokenService.createToken(loginUser);
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    /** 按登录链同源的权限集（SysPermissionService.getMenuPermission）铸会话——
     *  仿真登录后 redis 里的会话形状，走真实 @ss.hasPermi 面。 */
    private String mintSessionWithDbPerms(Long userId) {
        SysUser sysUser = userService.selectUserById(userId);
        java.util.Set<String> perms = permissionService.getMenuPermission(sysUser);
        LoginUser loginUser = new LoginUser(userId, sysUser.getDeptId(), sysUser,
                new java.util.HashSet<>(perms));
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(new MockHttpServletRequest()));
        try {
            return tokenService.createToken(loginUser);
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    private String sessionKey(Long userId) {
        return redisCache.keys(CacheConstants.LOGIN_TOKEN_KEY + "*").stream()
                .filter(key -> {
                    LoginUser user = redisCache.getCacheObject(key);
                    return user != null && userId.equals(user.getUserId());
                })
                .findFirst().orElse(null);
    }
}
