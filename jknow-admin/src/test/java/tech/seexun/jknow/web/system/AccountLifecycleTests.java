package tech.seexun.jknow.web.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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
import tech.seexun.jknow.store.entity.UserRow;
import tech.seexun.jknow.web.knowledge.api.ApiTestBase;
import tech.seexun.jknow.web.knowledge.auth.PersonalTokenService;

/**
 * 账号生命周期 → 在线会话与知识接口身份缓存立即生效（E 组，C2）：
 * 停用（changeStatus）/ 删除 / 重置密码之后，该用户的若依会话（redis login_tokens:*）
 * 被踢掉，旧 JWT 打 /getInfo 与知识接口立即不再通过；pt- 个人令牌的反查缓存被清，
 * 下一次请求按 401 走（此前是「生效窗口到进程重启」）。真 Redis + 真库。
 *
 * <p>本类请求一律带真实 Authorization 头穿过 JwtAuthenticationTokenFilter /
 * PersonalTokenAuthFilter（不走 ApiTestBase 的 SecurityContext 直挂——那会绕过 redis
 * 会话面，测不到踢会话）。
 */
public class AccountLifecycleTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);

    private static UUID orgId;
    private static UUID userUuid;
    private static UUID extraUuid; // 删除路径专用，避免与其他用例相互依赖

    @Autowired
    private TokenService tokenService;
    @Autowired
    private RedisCache redisCache;
    @Autowired
    private PersonalTokenService personalTokenService;

    @BeforeAll
    void fixture() {
        orgId = UUID.randomUUID();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, ?)", orgId, "org-lifecycle-" + RUN);
        userUuid = UUID.randomUUID();
        jdbc.update("CALL jknow_test_user(?, ?, ?, ?, ?)",
                userUuid, orgId, "lifecycle-" + RUN + "@test.local", "生命周期用户 " + RUN, false);
        extraUuid = UUID.randomUUID();
        jdbc.update("CALL jknow_test_user(?, ?, ?, ?, ?)",
                extraUuid, orgId, "lifecycle2-" + RUN + "@test.local", "删除路径用户 " + RUN, false);
    }

    @AfterAll
    void cleanup() {
        jdbc.update("CALL jknow_test_user_cleanup_uuid(?)", userUuid);
        jdbc.update("CALL jknow_test_user_cleanup_uuid(?)", extraUuid);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
    }

    /** fixture 的若依 userId。 */
    private Long sysUserId(UUID uuid) {
        return jdbc.queryForObject("SELECT user_id FROM sys_user WHERE utopia_uuid = ?", Long.class, uuid);
    }

    /** 给指定用户铸一枚真实在线会话（走 TokenService.createToken，redis 落键 + 返回 JWT）。 */
    private String mintSession(UUID uuid) {
        Long userId = sysUserId(uuid);
        SysUser sysUser = new SysUser();
        sysUser.setUserId(userId);
        // 权限集用 HashSet：Set.of 的不可变集合类名不在 FastJson2 autotype 白名单里，
        // redis 往返后 permissions 会被丢掉（生产登录链的权限集本来就是 HashSet）
        LoginUser loginUser = new LoginUser(userId, null, sysUser,
                new java.util.HashSet<>(java.util.Set.of("*:*:*")));
        // setUserAgent 读 RequestContextHolder——直调挂一个 mock 请求（同 StoreTestBase 直调约定）
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(new MockHttpServletRequest()));
        try {
            return tokenService.createToken(loginUser);
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    /** 该用户当前在线会话的 redis 键（mintSession 铸的钥匙）。 */
    private String sessionKey(UUID uuid) {
        Long userId = sysUserId(uuid);
        return redisCache.keys(CacheConstants.LOGIN_TOKEN_KEY + "*").stream()
                .filter(key -> {
                    LoginUser user = redisCache.getCacheObject(key);
                    return user != null && userId.equals(user.getUserId());
                })
                .findFirst().orElse(null);
    }

    /** 直发请求（自带 Authorization 头），不走基类的 SecurityContext 直挂。 */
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

    private Resp getWith(String uri, String credential) throws Exception {
        return performReq(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get(uri).header("Authorization", credential));
    }

    private Resp putAsAdmin(String uri, String json) throws Exception {
        TestSecurityContextHolder.clearContext();
        return performReq(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put(uri).contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content(json).with(admin()));
    }

    private Resp deleteAsAdmin(String uri) throws Exception {
        TestSecurityContextHolder.clearContext();
        return performReq(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete(uri).with(admin()));
    }

    /** 超管登录态（userId=1），各写路径用。 */
    private static RequestPostProcessor admin() {
        SysUser sysUser = new SysUser();
        sysUser.setUserId(1L);
        LoginUser loginUser = new LoginUser(1L, null, sysUser, java.util.Set.of("*:*:*"));
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(loginUser, null, loginUser.getAuthorities());
        return SecurityMockMvcRequestPostProcessors.authentication(authentication);
    }

    /** 会话失效的断言口径：RuoYi 面（200+code:401）与知识面（真 401）都读 code()==401。 */
    private static void assertUnauthorized(Resp resp, String what) {
        assertEquals(401, resp.code(), what + " 应失效，got status=" + resp.status() + " body=" + resp.raw());
    }

    // ---- E.2 + E.1：停用踢会话，知识接口 JWT 与 pt- 令牌立即失效 ----

    @Test
    void deactivateKillsSessionAndKnowledgeAccessImmediately() throws Exception {
        UUID uuid = userUuid;
        String jwt = mintSession(uuid);
        assertNotNull(sessionKey(uuid), "铸出来的会话应落 redis");

        // 会话健在：知识接口先通一发（若依面的 /getInfo 会把会话权限重写成 DB 口径，
        // 测试铸的 "*:*:*" 会被清掉，不能当健在探针；若依面的鉴权由后面的 401 断言反向覆盖）
        Resp tokens = getWith("/api/v1/me/tokens", "Bearer " + jwt);
        assertEquals(200, tokens.status(), "停用前知识接口应通，got: " + tokens.raw());

        // pt- 个人令牌（反查缓存 bindingOf）也通
        UserRow userRow = new UserRow(userUuid, orgId, "lifecycle-" + RUN + "@test.local",
                null, "生命周期用户", false, null, null);
        String plain = personalTokenService.issue(userRow, "lifecycle-" + RUN, "read", null, null).plain();
        assertEquals(200, getWith("/api/v1/me/tokens", "Bearer " + plain).status(), "停用前 pt- 令牌应通");

        // 停用（管理面 changeStatus）
        Resp change = putAsAdmin("/system/user/changeStatus",
                "{\"userId\":" + sysUserId(uuid) + ",\"status\":\"1\"}");
        assertEquals(200, change.code(), "停用应成功，got: " + change.raw());

        // 会话被踢：redis 键没了；旧 JWT 与 pt- 令牌下一发立即 401
        assertNull(sessionKey(uuid), "停用后在线会话应被踢掉");
        assertUnauthorized(getWith("/getInfo", "Bearer " + jwt), "停用后旧 JWT 打 /getInfo");
        assertUnauthorized(getWith("/api/v1/me/tokens", "Bearer " + jwt), "停用后旧 JWT 打知识接口");
        assertUnauthorized(getWith("/api/v1/me/tokens", "Bearer " + plain), "停用后 pt- 令牌打知识接口");
    }

    // ---- E.2：重置密码踢会话 ----

    @Test
    void resetPwdKillsSessions() throws Exception {
        String jwt = mintSession(userUuid);
        assertNotNull(sessionKey(userUuid), "铸出来的会话应落 redis");

        Resp resp = putAsAdmin("/system/user/resetPwd",
                "{\"userId\":" + sysUserId(userUuid) + ",\"password\":\"12345\"}");
        assertEquals(200, resp.code(), "重置密码应成功，got: " + resp.raw());
        assertNull(sessionKey(userUuid), "重置密码后在线会话应被踢掉");
    }

    // ---- E.2：删除踢会话 ----

    @Test
    void deleteUserKillsSessions() throws Exception {
        String jwt = mintSession(extraUuid);
        assertNotNull(sessionKey(extraUuid), "铸出来的会话应落 redis");

        Resp resp = deleteAsAdmin("/system/user/" + sysUserId(extraUuid));
        assertEquals(200, resp.code(), "删除应成功，got: " + resp.raw());
        assertNull(sessionKey(extraUuid), "删除后在线会话应被踢掉");
    }

    // ---- 个人中心改密：其它会话下线、当前会话存活（与管理员重置密码同口径）----

    /** 该用户当前全部在线会话键。 */
    private java.util.List<String> sessionKeys(UUID uuid) {
        Long userId = sysUserId(uuid);
        return redisCache.keys(CacheConstants.LOGIN_TOKEN_KEY + "*").stream()
                .filter(key -> {
                    LoginUser user = redisCache.getCacheObject(key);
                    return user != null && userId.equals(user.getUserId());
                })
                .toList();
    }

    private Resp putWith(String uri, String json, String credential) throws Exception {
        TestSecurityContextHolder.clearContext();
        return performReq(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put(uri).contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content(json).header("Authorization", credential));
    }

    @Test
    void profileUpdatePwdKillsOtherSessionsButKeepsCurrent() throws Exception {
        Long userId = sysUserId(userUuid);
        // fixture 口令原为明文 test-fixture，铸成可校验的 bcrypt
        jdbc.update("UPDATE sys_user SET password = ? WHERE user_id = ?",
                tech.seexun.jknow.common.utils.SecurityUtils.encryptPassword("12345"), userId);
        String jwtA = mintSession(userUuid);
        String jwtB = mintSession(userUuid);
        assertEquals(2, sessionKeys(userUuid).size(), "两端会话都应落 redis");

        Resp change = putWith("/system/user/profile/updatePwd",
                "{\"oldPassword\":\"12345\",\"newPassword\":\"abcde\"}", "Bearer " + jwtA);
        assertEquals(200, change.code(), "改密应成功，got: " + change.raw());

        // 其它端（B）下线：键没了、请求立即失效；当前端（A）存活：请求照常 200
        assertEquals(1, sessionKeys(userUuid).size(), "只剩当前端的会话");
        assertUnauthorized(getWith("/api/v1/me/tokens", "Bearer " + jwtB), "改密后其它端");
        assertEquals(200, getWith("/api/v1/me/tokens", "Bearer " + jwtA).status(),
                "改密的当前端应存活");
    }

    // ---- E：用户管理「修改」弹窗里的停用、以及换角色，旧会话同样要踢 ----
    // （列表上的停用开关不是唯一入口：弹窗里的状态下拉、分配角色都能改变一个人还能不能用旧会话）

    @Test
    void disablingThroughEditFormKillsSessions() throws Exception {
        Long userId = sysUserId(userUuid);
        String userName = jdbc.queryForObject("SELECT user_name FROM sys_user WHERE user_id = ?",
                String.class, userId);
        // 进来时是什么状态，出去时还原成什么状态：同类里有的用例要求开局是启用、
        // 有的会把人留在停用，用例之间不靠执行顺序
        String statusBefore = jdbc.queryForObject("SELECT status FROM sys_user WHERE user_id = ?",
                String.class, userId);
        String jwt = mintSession(userUuid);
        assertNotNull(sessionKey(userUuid), "铸出来的会话应落 redis");

        try {
            Resp edit = putAsAdmin("/system/user", "{\"userId\":" + userId + ",\"userName\":\"" + userName
                    + "\",\"nickName\":\"弹窗停用\",\"status\":\"1\"}");
            assertEquals(200, edit.code(), "经修改弹窗停用应成功，got: " + edit.raw());
            assertNull(sessionKey(userUuid), "经修改弹窗停用后在线会话应被踢掉");
            assertUnauthorized(getWith("/api/v1/me/tokens", "Bearer " + jwt), "弹窗停用后旧 JWT");
        } finally {
            putAsAdmin("/system/user/changeStatus",
                    "{\"userId\":" + userId + ",\"status\":\"" + statusBefore + "\"}");
        }
    }

    @Test
    void roleChangesKillSessionsButHarmlessEditsDoNot() throws Exception {
        Long userId = sysUserId(userUuid);
        String userName = jdbc.queryForObject("SELECT user_name FROM sys_user WHERE user_id = ?",
                String.class, userId);

        try {
            // 分配角色：会话里缓存的权限集不会自己变，旧会话必须重登
            String jwtA = mintSession(userUuid);
            assertNotNull(sessionKey(userUuid));
            Resp grant = putAsAdmin("/system/user/authRole?userId=" + userId + "&roleIds=2", "");
            assertEquals(200, grant.code(), "分配角色应成功，got: " + grant.raw());
            assertNull(sessionKey(userUuid), "分配角色后在线会话应被踢掉");

            // 修改弹窗里换角色：同样踢
            String jwtB = mintSession(userUuid);
            Resp swap = putAsAdmin("/system/user", "{\"userId\":" + userId + ",\"userName\":\"" + userName
                    + "\",\"nickName\":\"换角色\",\"status\":\"0\",\"roleIds\":[3]}");
            assertEquals(200, swap.code(), "换角色应成功，got: " + swap.raw());
            assertNull(sessionKey(userUuid), "修改弹窗里换角色后在线会话应被踢掉");

            // 只改昵称、角色没变：不该把人踢下线
            String jwtC = mintSession(userUuid);
            Resp rename = putAsAdmin("/system/user", "{\"userId\":" + userId + ",\"userName\":\"" + userName
                    + "\",\"nickName\":\"只改昵称\",\"status\":\"0\",\"roleIds\":[3]}");
            assertEquals(200, rename.code(), rename.raw());
            assertNotNull(sessionKey(userUuid), "只改昵称不应踢会话");
            assertEquals(200, getWith("/api/v1/me/tokens", "Bearer " + jwtC).status(),
                    "只改昵称后旧会话照常可用，got: " + getWith("/api/v1/me/tokens", "Bearer " + jwtC).raw());
            assertEquals(1, jdbc.queryForObject(
                    "SELECT count(*) FROM sys_user_role WHERE user_id = ? AND role_id = 3", Integer.class, userId).intValue(),
                    "换角色落库为角色 3");
        } finally {
            // 「没被踢」的那个会话是本用例故意留下的，收尾清掉
            tokenService.deleteLoginUserByUserId(userId);
        }
    }
}
