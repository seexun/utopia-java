package tech.seexun.jknow.web.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import tech.seexun.jknow.common.core.domain.entity.SysUser;
import tech.seexun.jknow.common.core.domain.model.LoginUser;
import tech.seexun.jknow.web.knowledge.api.ApiTestBase;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/**
 * 若依控制器的校验与错误形状守卫（B/C/D 组，M3/M4/M6/M8/sys 4/6/8/9）：
 * MockMvc 直打若依端点（超管登录态直挂，权限 *:*:*），断言可读业务提示或正确状态码，
 * 不再出现 500 {"error":"Internal server error"} / NPE / 孤儿行。夹具自建自清，
 * 不碰种子数据（口令类测试走「拒绝路径」，不落库）。
 */
public class RuoyiControllerGuardTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    private static final String DEPT_A = "守卫部门A-" + RUN;
    private static final String DEPT_B = "守卫部门B-" + RUN;
    private static final String CONFIG_KEY = "sys.guard.test." + RUN;

    private static UUID orgId;
    private static UUID userId; // /api/** 桥接测试用的 fixture 用户（utopia_uuid 桥接列）

    @BeforeAll
    void fixture() {
        orgId = UUID.randomUUID();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, ?)", orgId, "org-guard-" + RUN);
        userId = UUID.randomUUID();
        jdbc.update("CALL jknow_test_user(?, ?, ?, ?, ?)",
                userId, orgId, "guard-" + RUN + "@test.local", "守卫用户 " + RUN, false);
    }

    @AfterAll
    void cleanup() {
        jdbc.update("DELETE FROM sys_dept WHERE dept_name IN (?, ?)", DEPT_A, DEPT_B);
        jdbc.update("DELETE FROM sys_config WHERE config_key = ?", CONFIG_KEY);
        jdbc.update("CALL jknow_test_user_cleanup_uuid(?)", userId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
    }

    /** 超管登录态（userId=1，SysUser.isAdmin 走 id 判定；权限全通），不查库。 */
    private static RequestPostProcessor admin() {
        SysUser sysUser = new SysUser();
        sysUser.setUserId(1L);
        LoginUser loginUser = new LoginUser(1L, null, sysUser, java.util.Set.of("*:*:*"));
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(loginUser, null, loginUser.getAuthorities());
        return SecurityMockMvcRequestPostProcessors.authentication(authentication);
    }

    /** 权限受限的登录态（@PreAuthorize 负路径用）。 */
    private static RequestPostProcessor limited(String permission) {
        SysUser sysUser = new SysUser();
        sysUser.setUserId(1L);
        LoginUser loginUser = new LoginUser(1L, null, sysUser, java.util.Set.of(permission));
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(loginUser, null, loginUser.getAuthorities());
        return SecurityMockMvcRequestPostProcessors.authentication(authentication);
    }

    // 注意：基类 ApiTestBase 的 get/post/put 实例方法会把同名静态导入整个遮蔽，
    // 这里的构建器一律用全限定名。

    private String putJson(String uri, String json) throws Exception {
        return performRaw(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put(uri).contentType(MediaType.APPLICATION_JSON).content(json).with(admin()));
    }

    private String postJson(String uri, String json) throws Exception {
        return performRaw(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post(uri).contentType(MediaType.APPLICATION_JSON).content(json).with(admin()));
    }

    /** 直取响应体字符串（断言只关心 msg 文案，不走 Resp 树）。 */
    private String performRaw(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req)
            throws Exception {
        TestSecurityContextHolder.clearContext();
        return mockMvc.perform(req)
                .andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    // ---- B.3：getInfo 对不存在的用户不再 NPE 500 ----

    @Test
    void getInfoMissingUserIsReadableMsgNotNpe() throws Exception {
        TestSecurityContextHolder.clearContext();
        String body = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/system/user/999999999").with(admin()))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(body.contains("\"msg\":\"用户不存在\"") && body.contains("\"code\":500"),
                "got: " + body);
    }

    // ---- B.1：表单校验失败落若依形状 ----

    @Test
    void emptyDeptFormIsRuoYiValidationShape() throws Exception {
        String body = postJson("/system/dept", "{}");
        // 校验器返回第一个错（@NotNull 的 orderNum 先于 @NotBlank 的部门名），钉形状不钉具体词条
        assertTrue(body.contains("\"code\":500") && body.contains("不能为空"), "got: " + body);
    }

    // ---- B.4：updateSort 空请求体不再 NPE ----

    @Test
    void updateSortEmptyParamsIsReadableMsg() throws Exception {
        String body = putJson("/system/dept/updateSort", "{}");
        assertTrue(body.contains("不能为空"), "got: " + body);
        String empty = putJson("/system/dept/updateSort", "");
        assertTrue(empty.contains("请求体不能为空或不是合法的 JSON"), "got: " + empty);
    }

    // ---- B.5：importData 缺文件 / 空文件 / 坏文件 ----

    @Test
    void importDataWithoutFilePartIsReadableMsg() throws Exception {
        TestSecurityContextHolder.clearContext();
        // MockMvc 的 multipart 无文件 part 时 file 绑定为空文件——与真实容器缺 part 同样
        // 落在「可读提示」上，不 500
        String body = mockMvc.perform(multipart("/system/user/importData").with(admin()))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(body.contains("导入数据不能为空"), "got: " + body);
    }

    @Test
    void importDataWithEmptyFileIsReadableMsg() throws Exception {
        TestSecurityContextHolder.clearContext();
        String body = mockMvc.perform(multipart("/system/user/importData")
                        .file(new MockMultipartFile("file", "users.xlsx", MediaType.APPLICATION_OCTET_STREAM_VALUE,
                                new byte[0]))
                        .with(admin()))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(body.contains("导入数据不能为空"), "got: " + body);
    }

    @Test
    void importDataWithGarbageFileIsReadableMsg() throws Exception {
        TestSecurityContextHolder.clearContext();
        String body = mockMvc.perform(multipart("/system/user/importData")
                        .file(new MockMultipartFile("file", "users.xlsx", MediaType.APPLICATION_OCTET_STREAM_VALUE,
                                "这 不是 excel".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                        .with(admin()))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(body.contains("不是有效的 Excel 文件"), "got: " + body);
    }

    // ---- B.6：授权写入口拒绝不存在的 userId / roleId，不留孤儿行 ----

    @Test
    void authRoleWithMissingUserIsRejectedWithoutOrphanRow() throws Exception {
        String body = putJson("/system/user/authRole?userId=999999999&roleIds=2", "");
        assertTrue(body.contains("授权失败，用户不存在"), "got: " + body);
        Integer orphans = jdbc.queryForObject(
                "select count(*) from sys_user_role where user_id = 999999999", Integer.class);
        assertEquals(0, orphans, "不应写入孤儿关联行");
    }

    @Test
    void selectAuthUserAllWithMissingRoleOrUserIsRejected() throws Exception {
        String noRole = putJson("/system/role/authUser/selectAll?roleId=999999999&userIds=1", "");
        assertTrue(noRole.contains("授权失败，角色不存在"), "got: " + noRole);
        String noUser = putJson("/system/role/authUser/selectAll?roleId=2&userIds=999999999", "");
        assertTrue(noUser.contains("授权失败，用户不存在"), "got: " + noUser);
        Integer orphans = jdbc.queryForObject(
                "select count(*) from sys_user_role where user_id = 999999999", Integer.class);
        assertEquals(0, orphans, "不应写入孤儿关联行");
    }

    // ---- C：口令 5–20 位写路径统一（拒绝路径，不落库）----

    @Test
    void resetPwdOutsideLengthIsRejected() throws Exception {
        String body = putJson("/system/user/resetPwd",
                "{\"userId\":2,\"password\":\"a-24-char-password-xxxxxxxx\"}");
        assertTrue(body.contains("密码长度必须在5到20位之间"), "got: " + body);
    }

    @Test
    void profileUpdatePwdOutsideLengthIsRejected() throws Exception {
        // admin 种子口令 admin123（V0000 的 bcrypt 常量）能过旧密码校验，卡在新密码长度上
        String body = putJson("/system/user/profile/updatePwd",
                "{\"oldPassword\":\"admin123\",\"newPassword\":\"a-24-char-password-xxxxxxxx\"}");
        assertTrue(body.contains("新密码长度必须在5到20位之间"), "got: " + body);
    }

    // ---- D.1：部门上级成环后端拒绝 ----

    @Test
    void deptParentCycleIsRejectedAndTreeUntouched() throws Exception {
        postJson("/system/dept", "{\"parentId\":100,\"deptName\":\"" + DEPT_A + "\",\"orderNum\":9}");
        Long deptA = jdbc.queryForObject("select dept_id from sys_dept where dept_name = ?", Long.class, DEPT_A);
        postJson("/system/dept", "{\"parentId\":" + deptA + ",\"deptName\":\"" + DEPT_B + "\",\"orderNum\":9}");
        Long deptB = jdbc.queryForObject("select dept_id from sys_dept where dept_name = ?", Long.class, DEPT_B);
        String aAncestors = jdbc.queryForObject("select ancestors from sys_dept where dept_id = ?", String.class, deptA);

        // 把 A 挂到自己的下级 B 上——服务层拒绝，树不动
        String body = putJson("/system/dept",
                "{\"deptId\":" + deptA + ",\"parentId\":" + deptB + ",\"deptName\":\"" + DEPT_A + "\",\"orderNum\":9}");
        assertTrue(body.contains("上级部门不能是自己的下级部门"), "got: " + body);
        String ancestorsAfter = jdbc.queryForObject(
                "select ancestors from sys_dept where dept_id = ?", String.class, deptA);
        assertEquals(aAncestors, ancestorsAfter, "被拒绝的更新不应改动 ancestors");
        Long parentIdAfter = jdbc.queryForObject(
                "select parent_id from sys_dept where dept_id = ?", Long.class, deptA);
        assertEquals(100L, parentIdAfter, "被拒绝的更新不应改动 parent_id");
    }

    // ---- D.2：公告类型只允许 1/2 ----

    @Test
    void noticeWithUnknownTypeIsRejected() throws Exception {
        String body = postJson("/system/notice", "{\"noticeTitle\":\"守卫公告\",\"noticeType\":\"9\"}");
        assertTrue(body.contains("公告类型只允许为通知（1）或公告（2）"), "got: " + body);
    }

    // ---- D.3：字典数据挂不存在的类型被拒 ----

    @Test
    void dictDataWithMissingDictTypeIsRejected() throws Exception {
        String body = postJson("/system/dict/data",
                "{\"dictType\":\"no_such_guard_type\",\"dictLabel\":\"守卫\",\"dictValue\":\"g\",\"dictSort\":0}");
        assertTrue(body.contains("不存在"), "got: " + body);
    }

    // ---- D.4：内置参数改 configType 被拒 ----

    @Test
    void builtinConfigTypeFlipIsRejected() throws Exception {
        postJson("/system/config",
                "{\"configName\":\"守卫参数\",\"configKey\":\"" + CONFIG_KEY + "\",\"configValue\":\"1\",\"configType\":\"Y\"}");
        Long configId = jdbc.queryForObject(
                "select config_id from sys_config where config_key = ?", Long.class, CONFIG_KEY);
        String body = putJson("/system/config",
                "{\"configId\":" + configId + ",\"configName\":\"守卫参数\",\"configKey\":\"" + CONFIG_KEY
                        + "\",\"configValue\":\"2\",\"configType\":\"N\"}");
        assertTrue(body.contains("不允许修改参数类型"), "got: " + body);
    }

    // ---- D.5：/common/upload 有权限门槛 ----

    @Test
    void commonUploadWithoutPermissionIs403() throws Exception {
        TestSecurityContextHolder.clearContext();
        var result = mockMvc.perform(multipart("/common/upload")
                        .file(new MockMultipartFile("file", "a.txt", MediaType.TEXT_PLAIN_VALUE, "x".getBytes()))
                        .with(limited("system:user:list")))
                .andReturn().getResponse();
        assertEquals(403, result.getStatus());
    }

    // ---- B.2：知识接口路径参数类型不匹配 → 400 bad_request ----

    @Test
    void knowledgePathTypeMismatchIs400BadRequest() throws Exception {
        var resp = get("/api/v1/kbs/abc/documents", userId);
        assertEquals(400, resp.status());
        assertEquals("bad_request", resp.body().get("code").asText(), "got: " + resp.raw());
    }
}
