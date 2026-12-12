package tech.seexun.jknow.web.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tech.seexun.jknow.store.entity.UserRow;
import tech.seexun.jknow.web.knowledge.api.ApiTestBase;
import tech.seexun.jknow.web.knowledge.auth.PersonalTokenService;

/**
 * pt- 令牌「限定知识库」对 REST 生效（H 组，CH3）+ 未登录的 /api/** 回真 401（I 组，M17）。
 * 限定 kb1 的令牌：走 REST 读 kb2 的库路径 / 文档路径 / 来源路径一律 403（此前只有 MCP
 * covers() 一道，REST 敞着）；不限定库的令牌照常全通；/api/v1/me/** 不按库限定。
 */
public class TokenKbScopeTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);

    private static UUID orgId;
    private static UUID wsId;
    private static UUID userUuid;
    private static UUID kbInScope;
    private static UUID kbOutOfScope;
    private static UUID docOutOfScope;
    private static UUID sourceOutOfScope;
    private static String limitedPlain;  // 限定 kb1 的令牌明文
    private static String unlimitedPlain; // 不限定库的令牌明文

    @Autowired
    private PersonalTokenService personalTokenService;

    @BeforeAll
    void fixture() {
        orgId = UUID.randomUUID();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, ?)", orgId, "org-scope-" + RUN);
        userUuid = UUID.randomUUID();
        jdbc.update("CALL jknow_test_user(?, ?, ?, ?, ?)",
                userUuid, orgId, "scope-" + RUN + "@test.local", "限定令牌用户 " + RUN, false);
        wsId = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, ?)", wsId, orgId, "ws-scope-" + RUN);
        // open 库的可见性按工作区成员资格折算（open+membership → viewer）——没有 membership
        // 连限定内的库都是 404，scope 判定无从验证
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'viewer')",
                userUuid, wsId);
        kbInScope = insertKb("in-scope", "open");
        kbOutOfScope = insertKb("out-of-scope", "open");
        docOutOfScope = insertDocument(kbOutOfScope, "out.doc");
        sourceOutOfScope = insertSource(kbOutOfScope, "out-source");

        UserRow userRow = new UserRow(userUuid, orgId, "scope-" + RUN + "@test.local",
                null, "限定令牌用户", false, null, null);
        limitedPlain = personalTokenService.issue(userRow, "limited-" + RUN, "read",
                List.of(kbInScope), null).plain();
        unlimitedPlain = personalTokenService.issue(userRow, "unlimited-" + RUN, "read",
                null, null).plain();
    }

    @AfterAll
    void cleanup() {
        jdbc.update("CALL jknow_test_user_cleanup_uuid(?)", userUuid);
        jdbc.update("DELETE FROM knowledge_bases WHERE workspace_id = ?", wsId);
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
    }

    private UUID insertKb(String name, String visibility) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name, visibility) VALUES (?, ?, ?, ?)",
                id, wsId, name + "-" + RUN, visibility);
        return id;
    }

    private UUID insertDocument(UUID kbId, String filename) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO documents (id, kb_id, filename, sha256) VALUES (?, ?, ?, ?)",
                id, kbId, filename, "deadbeef");
        return id;
    }

    private UUID insertSource(UUID kbId, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO sources (id, kb_id, name) VALUES (?, ?, ?)", id, kbId, name);
        return id;
    }

    private Resp getWithToken(String uri, String credential) throws Exception {
        TestSecurityContextHolder.clearContext();
        var result = mockMvc.perform(
                        (MockHttpServletRequestBuilder) org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .get(uri).accept(MediaType.APPLICATION_JSON)
                                .header("Authorization", credential))
                .andReturn();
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

    // ---- H.2：限定库令牌的 REST 面 ----

    @Test
    void limitedTokenIs403OnOutOfScopeKbPaths() throws Exception {
        assertEquals(200, getWithToken("/api/v1/kbs/" + kbInScope + "/readiness",
                "Bearer " + limitedPlain).status(), "限定内的库应放行");
        Resp denied = getWithToken("/api/v1/kbs/" + kbOutOfScope + "/readiness", "Bearer " + limitedPlain);
        assertEquals(403, denied.status(), "got: " + denied.raw());
        assertEquals("You don't have permission to do that", denied.body().path("error").asText());
    }

    @Test
    void limitedTokenIs403OnOutOfScopeDocumentAndSourcePaths() throws Exception {
        Resp doc = getWithToken("/api/v1/documents/" + docOutOfScope, "Bearer " + limitedPlain);
        assertEquals(403, doc.status(), "got: " + doc.raw());
        Resp source = getWithToken("/api/v1/sources/" + sourceOutOfScope + "/statements",
                "Bearer " + limitedPlain);
        assertEquals(403, source.status(), "got: " + source.raw());
        // 限定内/不存在的 id 不被 scope 误杀：照常进业务层（查无此文档 → 404）
        assertEquals(404, getWithToken("/api/v1/documents/" + UUID.randomUUID(),
                "Bearer " + limitedPlain).status());
    }

    @Test
    void meFaceIsNotKbScoped() throws Exception {
        assertEquals(200, getWithToken("/api/v1/me/tokens", "Bearer " + limitedPlain).status());
    }

    @Test
    void unlimitedTokenGoesEverywhere() throws Exception {
        assertEquals(200, getWithToken("/api/v1/kbs/" + kbOutOfScope + "/readiness",
                "Bearer " + unlimitedPlain).status(), "不限定库的令牌全通");
    }

    // ---- I：未登录的 /api/** 回真 401；若依接口保持原形状 ----

    @Test
    void knowledgeFaceUnauthenticatedIsReal401() throws Exception {
        TestSecurityContextHolder.clearContext();
        var result = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/me/tokens")).andReturn();
        assertEquals(401, result.getResponse().getStatus(), "got: "
                + result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)
                .contains("Not signed in or invalid credentials"));
    }

    @Test
    void ruoyiFaceUnauthenticatedKeepsRuoYiShape() throws Exception {
        TestSecurityContextHolder.clearContext();
        var result = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/system/user/list")).andReturn();
        assertEquals(200, result.getResponse().getStatus(), "若依接口保持 200+code:401 形状");
        String body = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(body.contains("\"code\":401"), "got: " + body);
    }

    // ---- CH6：发令牌的入参校验——kb_ids 里的乱串、越界 / 非整数的有效期 → 422（此前都是 500） ----

    @Test
    void issuingTokenRejectsBadKbIdsAndExpiry() throws Exception {
        Resp badKb = post("/api/v1/me/tokens", userUuid,
                "{\"name\":\"bad-kb-" + RUN + "\",\"scope\":\"read\",\"kb_ids\":[\"not-a-uuid\"]}");
        assertEquals(422, badKb.status(), "kb_ids 非 UUID 应 422，got: " + badKb.raw());
        assertEquals("bad_kb_ids", badKb.body().path("code").asText());
        Resp nonTextKb = post("/api/v1/me/tokens", userUuid,
                "{\"name\":\"bad-kb2-" + RUN + "\",\"scope\":\"read\",\"kb_ids\":[42]}");
        assertEquals(422, nonTextKb.status(), "kb_ids 不是字符串应 422，got: " + nonTextKb.raw());

        // 1e11 天：此前一路算到 INSERT 才被 PostgreSQL 的 timestamp 范围拒掉（500）
        Resp tooLong = post("/api/v1/me/tokens", userUuid,
                "{\"name\":\"too-long-" + RUN + "\",\"scope\":\"read\",\"expires_in_days\":100000000000}");
        assertEquals(422, tooLong.status(), "有效期超上限应 422，got: " + tooLong.raw());
        assertEquals("bad_token_expiry", tooLong.body().path("code").asText());
        assertEquals(422, post("/api/v1/me/tokens", userUuid,
                "{\"name\":\"frac-" + RUN + "\",\"scope\":\"read\",\"expires_in_days\":1.5}").status(),
                "有效期不是整数天应 422");
        assertEquals(422, post("/api/v1/me/tokens", userUuid,
                "{\"name\":\"neg-" + RUN + "\",\"scope\":\"read\",\"expires_in_days\":-1}").status(),
                "负数有效期应 422");

        // 没发出一枚：令牌列表里没有上面这些名字
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM personal_tokens WHERE user_id = ? "
                + "AND name IN (?, ?, ?, ?)", Integer.class, userUuid,
                "bad-kb-" + RUN, "bad-kb2-" + RUN, "too-long-" + RUN, "frac-" + RUN).intValue());
        // 合法的照常发得出：限定库 + 上限内的有效期
        java.time.OffsetDateTime requestAt = java.time.OffsetDateTime.now();
        Resp ok = post("/api/v1/me/tokens", userUuid, "{\"name\":\"fine-" + RUN + "\",\"scope\":\"read\","
                + "\"kb_ids\":[\"" + kbInScope + "\"],\"expires_in_days\":36500}");
        assertEquals(200, ok.status(), "合法请求应 200，got: " + ok.raw());
        assertEquals(36500L, java.time.Duration.between(requestAt,
                java.time.OffsetDateTime.parse(ok.body().path("info").path("expires_at").asText())).toDays(),
                "有效期 = 现在 + 36500 天");
    }
}
