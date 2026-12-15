package tech.seexun.jknow.web.knowledge.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import tech.seexun.jknow.common.uuids.Uuids;

/**
 * pt- 个人令牌 HTTP 面重建（P1 任务 8 核心验收位）：源 token_routes.rs 的 issue/list/revoke
 * 三步 + <b>pt- 双通</b>（T7 交接）——若依 token（LoginUser+SecurityContext 形态）与
 * pt- Bearer（不挂 postprocessor，真走 PersonalTokenAuthFilter 的摘要查表验签）打同一个
 * 业务端点同形 200；坏令牌/前缀不对 401；撤销后立刻 401（判断在 SQL 里）。
 * P2 任务 4 追加：业务面挂 @PreAuthorize 后的 pt- 双通复核——PT_PERMISSIONS 是 V0100
 * 全集 16 项 + V0121 的 SPARQL 一项（通配 knowledge:* 在 hasPermi 精确匹配下必 403），读写两面都要真过权限注解。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TokensPatApiTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);

    private UUID orgId;
    private UUID userId;
    private UUID wsId;
    private UUID kbId;

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-t8-pat-" + RUN + "')", orgId);
        userId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Pat Api Test')",
                userId, orgId, "t8-pat-" + RUN + "@test.local");
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, 't8-pat-ws-" + RUN + "')",
                wsId, orgId);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'owner')",
                userId, wsId);
        kbId = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, 't8-pat-kb-" + RUN + "')",
                kbId, wsId);
    }

    @AfterAll
    void cleanup() {
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?)", "t8-pat-" + RUN + "@test.local");
    }

    @Test
    void issueListRevokeAndDoublePass() throws Exception {
        // ---- 若依 token 面：LoginUser 形态打业务端点（双通之一）
        Resp ws = get("/api/v1/workspaces", userId);
        assertEquals(200, ws.status(), "若依 token（LoginUser+SecurityContext）打业务面：双通之一\n" + ws.raw());
        assertTrue(ws.body().isArray());

        // ---- issue：明文只在这一次的响应里出现（pt- + JWT 载体）
        Resp issued = post("/api/v1/me/tokens", userId,
                "{\"name\":\"t8-pat-我的钥匙\",\"scope\":\"read\"}");
        assertEquals(200, issued.status(), issued.raw());
        assertTrue(issued.body().get("token").asText().startsWith("pt-"), "前缀要认得出");
        assertTrue(issued.body().get("token").asText().substring(3).indexOf('.') > 0, "载体是 JWT");
        assertEquals("read", issued.body().get("info").get("scope").asText());
        assertTrue(issued.body().get("info").has("token_prefix"),
                "源契约：token_prefix 键（snake_case），实际响应：" + issued.raw());
        String plain = issued.body().get("token").asText();
        String id = issued.body().get("info").get("id").asText();
        // 库里只有哈希：明文任何一段不出现在 token_hash/token_prefix 之外
        String stored = jdbc.queryForObject(
                "SELECT token_hash FROM personal_tokens WHERE id = ?", String.class, UUID.fromString(id));
        assertNotEquals(plain, stored);

        // ---- pt- 双通之二：不挂若依登录态，凭 Bearer pt- 真走 PersonalTokenAuthFilter
        Resp viaPt = rawGet("/api/v1/workspaces", plain);
        assertEquals(200, viaPt.status(), "pt- Bearer 打业务面：双通之二\n" + viaPt.raw());
        assertTrue(viaPt.body().isArray(), "与若依 token 同形响应");

        // pt- 也能打 me 面（USER_ATTR 由桥接从 pt- 建立的 LoginUser 折算）
        Resp list = rawGet("/api/v1/me/tokens", plain);
        assertEquals(200, list.status(), list.raw());
        assertEquals(1, list.body().get("tokens").size());
        assertNotNull(list.body().get("tokens").get(0).get("last_used_at"),
                "authenticate 顺手写 last_used_at（撤之前要答得出这把还在用吗）");
        assertEquals("pt-" + plain.substring(3, 19),
                list.body().get("tokens").get(0).get("token_prefix").asText());

        // ---- 坏令牌/前缀不对：401（pt- 面走源 SessionFilter 401 体形状；非 pt- 凭据落到
        // 若依 entry point——RuoYi 原生 renderString 是 HTTP 200 + 体 code 401，按实况断言）
        assertEquals(401, rawGet("/api/v1/workspaces", "pt-not-a-jwt").status());
        assertEquals("Not signed in or invalid credentials",
                rawGet("/api/v1/workspaces", "pt-not-a-jwt").body().get("error").asText());
        assertEquals(401, rawGet("/api/v1/workspaces",
                plain.replace("pt-", "utp_pat_")).code(), "旧前缀不该走这条路");

        // ---- revoke：打戳不删行，pt- 立刻不认
        Resp revoked = delete("/api/v1/me/tokens/" + id, userId);
        assertEquals(200, revoked.status(), revoked.raw());
        assertEquals(true, revoked.body().get("ok").asBoolean());
        assertEquals(401, rawGet("/api/v1/workspaces", plain).status(),
                "撤了就立刻不认——判断在 SQL 里，不在取回来之后");
        assertNotNull(jdbc.queryForObject(
                "SELECT revoked_at FROM personal_tokens WHERE id = ?",
                java.time.OffsetDateTime.class, UUID.fromString(id)), "打戳不删行");
        // 撤两次的第二次 404
        assertEquals(404, delete("/api/v1/me/tokens/" + id, userId).status());

        // ---- 签发校验：name 空 422 / scope 不认 422 / expires_in_days 负 422（源 token_routes.rs）
        assertEquals(422, post("/api/v1/me/tokens", userId, "{\"name\":\"\",\"scope\":\"read\"}").status());
        assertEquals(422, post("/api/v1/me/tokens", userId,
                "{\"name\":\"x\",\"scope\":\"admin\"}").status());
        assertEquals(422, post("/api/v1/me/tokens", userId,
                "{\"name\":\"x\",\"scope\":\"read\",\"expires_in_days\":-1}").status());
    }

    /** 不挂若依登录态、凭 Authorization: Bearer 打（pt- 真链路）——先清 TestSecurityContextHolder，
     *  免得同线程前一个 postprocessor 请求的登录态泄漏进来。 */
    protected Resp rawGet(String path, String bearer) throws Exception {
        org.springframework.security.test.context.TestSecurityContextHolder.clearContext();
        var result = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get(path).accept(org.springframework.http.MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + bearer)).andReturn();
        String raw = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return new Resp(result.getResponse().getStatus(),
                raw.isEmpty() ? null : mapper.readTree(raw), raw);
    }

    /** rawGet 的 POST 形（MCP 面回归用）。 */
    protected Resp rawPost(String path, String bearer, String json) throws Exception {
        return raw("POST", path, bearer, org.springframework.http.MediaType.APPLICATION_JSON,
                json, org.springframework.http.MediaType.APPLICATION_JSON);
    }

    /** SPARQL 面的两种提交：POST 表单（query=…）与 GET ?query=；结果要 JSON。参数交给 MockMvc 编码。 */
    protected Resp rawSparql(String method, String path, String bearer, String query) throws Exception {
        org.springframework.security.test.context.TestSecurityContextHolder.clearContext();
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .request(org.springframework.http.HttpMethod.valueOf(method), path)
                .accept(org.springframework.http.MediaType.parseMediaType("application/sparql-results+json"))
                .header("Authorization", "Bearer " + bearer);
        if (method.equals("POST")) {
            request = request.contentType(org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED)
                    .param("query", query);
        } else {
            request = request.queryParam("query", query);
        }
        var result = mockMvc.perform(request).andReturn();
        String raw = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return new Resp(result.getResponse().getStatus(),
                raw.isEmpty() ? null : mapper.readTree(raw), raw);
    }

    private Resp raw(String method, String path, String bearer,
                     org.springframework.http.MediaType contentType, String body,
                     org.springframework.http.MediaType accept) throws Exception {
        org.springframework.security.test.context.TestSecurityContextHolder.clearContext();
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .request(org.springframework.http.HttpMethod.valueOf(method), path)
                .accept(accept)
                .header("Authorization", "Bearer " + bearer);
        if (contentType != null) {
            request = request.contentType(contentType).content(body);
        }
        var result = mockMvc.perform(request).andReturn();
        String raw = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return new Resp(result.getResponse().getStatus(),
                raw.isEmpty() ? null : mapper.readTree(raw), raw);
    }

    @Test
    void readPatTokenCanRunSparqlQueriesByGetAndPost() throws Exception {
        // V0121：SPARQL 端点对外部工具开放，个人令牌是它认的凭据——权限集里要有
        // knowledge:sparql:list；POST 提交查询对读取令牌放行（端点自己不写任何东西）
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'viewer')", kbId, userId);
        Resp issued = post("/api/v1/me/tokens", userId, "{\"name\":\"t8-sparql-read\",\"scope\":\"read\"}");
        assertEquals(200, issued.status(), issued.raw());
        String plain = issued.body().get("token").asText();
        String id = issued.body().get("info").get("id").asText();
        try {
            String query = "ASK { ?s ?p ?o }";
            Resp byPost = rawSparql("POST", "/api/v1/kbs/" + kbId + "/sparql", plain, query);
            assertEquals(200, byPost.status(), "读取令牌 POST 提交查询（过权限注解、不被 scope 闸拦）\n" + byPost.raw());
            org.junit.jupiter.api.Assertions.assertFalse(byPost.body().path("boolean").asBoolean(true), byPost.raw());
            Resp byGet = rawSparql("GET", "/api/v1/kbs/" + kbId + "/sparql", plain, query);
            assertEquals(200, byGet.status(), byGet.raw());
            org.junit.jupiter.api.Assertions.assertFalse(byGet.body().path("boolean").asBoolean(true), byGet.raw());
            // 对照：同一枚读取令牌打别的 POST 面仍被闸
            assertEquals(401, rawPost("/api/v1/workspaces", plain, "{\"name\":\"should-fail\"}").status());
        } finally {
            // 收尾：这枚直接删行（撤销过的也留在列表里，会搅了同用户另一个用例的计数）
            assertEquals(200, delete("/api/v1/me/tokens/" + id, userId).status(), "收尾撤令牌");
            jdbc.update("DELETE FROM personal_tokens WHERE id = ?", UUID.fromString(id));
        }
    }

    @Test
    void readPatTokenReachesMcpReadOnlyFace() throws Exception {
        // 复审第 2 轮回归位：读取 pt- 令牌打 MCP 面（POST）不被 scope 闸门拦截——
        // 源 mcp.rs 有意向读取令牌开放只读工具（require_kb Viewer 即可，can_write 只
        // 决定写工具是否暴露），范围语义由 McpController 按源自持
        Resp issued = post("/api/v1/me/tokens", userId, "{\"name\":\"t8-mcp-read\",\"scope\":\"read\"}");
        assertEquals(200, issued.status(), issued.raw());
        String plain = issued.body().get("token").asText();
        Resp mcp = rawPost("/api/v1/kbs/" + kbId + "/mcp", plain,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
                        + "\"params\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
                        + "\"clientInfo\":{\"name\":\"t8\",\"version\":\"0\"}}}");
        // 关键断言：没被过滤器 401 挡（过滤器 401 带「Not signed in」源体形状）；
        // initialize 应走通 McpController 全链路：JSON-RPC 200 应答
        assertTrue(mcp.status() != 401 || !mcp.raw().contains("Not signed in"),
                "MCP 面不被 scope 闸门拦截：" + mcp.raw());
        assertEquals(200, mcp.status(), mcp.raw());
        assertEquals("2.0", mcp.body().path("jsonrpc").asText(), mcp.raw());
        // 对照：同一枚 read 令牌打 REST 写面仍被闸（401 过滤器体形状）
        Resp blocked = rawPost("/api/v1/workspaces", plain, "{\"name\":\"should-fail\"}");
        assertEquals(401, blocked.status());
        assertEquals("Not signed in or invalid credentials", blocked.body().get("error").asText());
    }

    /**
     * P2 任务 4：业务面挂 @PreAuthorize 后的 pt- 双通复核。
     * <ul>
     * <li>读面（类级 knowledge:workspace:list）：pt- 打 /workspaces 要 200——上面的
     *     issueListRevokeAndDoublePass 已覆盖，这里再用 write 令牌补一遍同断言；</li>
     * <li>写面（方法级 knowledge:settings:edit）：write scope 的 pt- 打 me/tokens 签发
     *     要 200——若权限集还是 knowledge:* 通配（P1 落字预告的坑），这里会是若依
     *     200+体 code:403 的权限拒绝形状（Resp.code() 取体 code）；</li>
     * <li>对照组（注解真挂上了，不是漏挂后的裸奔通过）：空权限集的若依登录态打同一
     *     读面 → 200+体 code:403「没有权限」。</li>
     * </ul>
     */
    @Test
    void ptPassesPreAuthorizeOnMountedBusinessFace() throws Exception {
        Resp writeIssued = post("/api/v1/me/tokens", userId,
                "{\"name\":\"t8-pat-write\",\"scope\":\"write\"}");
        assertEquals(200, writeIssued.status(), writeIssued.raw());
        String writePlain = writeIssued.body().get("token").asText();
        String writeId = writeIssued.body().get("info").get("id").asText();
        String nestedId = null;
        try {
            // 读面：类级 knowledge:workspace:list
            Resp read = rawGet("/api/v1/workspaces", writePlain);
            assertEquals(200, read.status(), "pt-（权限全集）过类级 workspace:list 注解\n" + read.raw());
            // 写面：方法级 knowledge:settings:edit（真达业务层——嵌套签发一枚 read 令牌成功）
            Resp nested = rawPost("/api/v1/me/tokens", writePlain,
                    "{\"name\":\"t8-pat-nested\",\"scope\":\"read\"}");
            assertEquals(200, nested.status(), nested.raw());
            assertEquals(200, nested.code(),
                    "pt- 过方法级 settings:edit 注解（若为 code:403 则权限集未展开）\n" + nested.raw());
            nestedId = nested.body().get("info").get("id").asText();
            // 对照组：空权限集登录态 → 403 源 Forbidden 契约形状（@PreAuthorize 拒绝
            // 由 AppExceptionHandler.accessDenied 接住，不落 500 兜底）
            Resp denied = getWithEmptyPermissions("/api/v1/workspaces");
            assertEquals(403, denied.status(), "空权限集应被 @ss.hasPermi 拒\n" + denied.raw());
            assertEquals("You don't have permission to do that",
                    denied.body().get("error").asText(), denied.raw());
        } finally {
            // 收尾：嵌套签发的那枚与 write 令牌都撤掉（打戳不删行，同源语义）
            if (nestedId != null) {
                jdbc.update("UPDATE personal_tokens SET revoked_at = now() WHERE id = ?",
                        java.util.UUID.fromString(nestedId));
            }
            assertEquals(200, delete("/api/v1/me/tokens/" + writeId, userId).status(), "收尾撤 write 令牌");
        }
    }

    /** 空权限集的若依登录态（拒绝形状对照组）：与 ApiTestBase.ruoyi 同形态，permissions 换空集。 */
    private Resp getWithEmptyPermissions(String path) throws Exception {
        Long sessionUserId = jdbc.queryForObject(
                "SELECT user_id FROM sys_user WHERE utopia_uuid = ?", Long.class, userId);
        tech.seexun.jknow.common.core.domain.entity.SysUser sysUser =
                new tech.seexun.jknow.common.core.domain.entity.SysUser();
        sysUser.setUserId(sessionUserId);
        tech.seexun.jknow.common.core.domain.model.LoginUser loginUser =
                new tech.seexun.jknow.common.core.domain.model.LoginUser(
                        sessionUserId, null, sysUser, java.util.Set.of());
        org.springframework.security.authentication.UsernamePasswordAuthenticationToken authentication =
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                        loginUser, null, loginUser.getAuthorities());
        var result = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get(path).accept(org.springframework.http.MediaType.APPLICATION_JSON)
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                        .authentication(authentication))).andReturn();
        String raw = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return new Resp(result.getResponse().getStatus(),
                raw.isEmpty() ? null : mapper.readTree(raw), raw);
    }
}
