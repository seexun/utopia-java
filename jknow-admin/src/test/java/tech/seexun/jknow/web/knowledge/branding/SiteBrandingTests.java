package tech.seexun.jknow.web.knowledge.branding;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.web.knowledge.api.ApiTestBase;

/**
 * 系统信息（迁移 V0128）的接口面与 logo 内容检查：免登录可读、只有系统管理员能改、改完下次读
 * 就是新的并记审计；带行为的 SVG、认不出的类型、过大的图、不合规的名称都 422。
 *
 * <p>改的是全库唯一的一行，所以每个会改它的用例自己把原值写回去（{@link #cleanup} 再兜一次）。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SiteBrandingTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    private static final String ADMIN_EMAIL = "t-brand-a-" + RUN + "@test.local";
    private static final String USER_EMAIL = "t-brand-u-" + RUN + "@test.local";
    private static final String PATH = "/api/v1/branding";
    private static final String UPDATE = "/api/v1/admin/branding";

    /** 一张 1×1 的 PNG。 */
    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==");

    private UUID orgId;
    private UUID adminId;
    private UUID userId;
    private String originalName;
    private byte[] originalLogo;
    private String originalMedia;

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-t-brand-" + RUN + "')", orgId);
        adminId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Branding Admin', TRUE)", adminId, orgId, ADMIN_EMAIL);
        userId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Branding User')", userId, orgId, USER_EMAIL);
        Map<String, Object> row = jdbc.queryForMap("SELECT name, logo, media_type FROM site_branding");
        originalName = (String) row.get("name");
        originalLogo = (byte[]) row.get("logo");
        originalMedia = (String) row.get("media_type");
    }

    @AfterAll
    void cleanup() {
        restore();
        // audit_events 是只增的台账：行留着（与其它测试类的口径一致）
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?, ?)", ADMIN_EMAIL, USER_EMAIL);
    }

    private void restore() {
        jdbc.update("UPDATE site_branding SET name = ?, logo = ?, media_type = ? WHERE singleton",
                originalName, originalLogo, originalMedia);
    }

    // ---- 读 ----

    @Test
    void brandingIsReadableWithoutLogin() throws Exception {
        Resp r = get(PATH, null);
        assertEquals(200, r.status());
        assertEquals(originalName, r.body().get("name").asText());
        assertTrue(r.body().get("logo").asText().startsWith(PATH + "/logo?v="),
                "logo 地址带版本号：" + r.body().get("logo").asText());
        assertEquals("no-store", mockMvc.perform(MockMvcRequestBuilders.get(PATH)).andReturn()
                .getResponse().getHeader("Cache-Control"), "名称变了下次打开就得是新的，所以不缓存");
    }

    @Test
    void logoIsServedAsTheStoredImageWithItsType() throws Exception {
        var response = mockMvc.perform(MockMvcRequestBuilders.get(PATH + "/logo")).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        assertEquals(originalMedia, response.getContentType());
        assertArrayEquals(originalLogo, response.getContentAsByteArray());
        assertTrue(response.getHeader("Cache-Control").contains("immutable"),
                "地址带版本号，图片本身可以长缓存");
        assertEquals("sandbox", response.getHeader("Content-Security-Policy"),
                "直接打开地址时，图里就算混进行为也执行不了");
        assertEquals("nosniff", response.getHeader("X-Content-Type-Options"));
    }

    // ---- 改：谁能改 ----

    @Test
    void updatingNeedsLogin() throws Exception {
        assertEquals(401, update("x", null, null).code());
    }

    @Test
    void updatingIsForSystemAdminsOnly() throws Exception {
        Resp refused = update("x", null, userId);
        assertEquals(403, refused.status());
        assertEquals("You don't have permission to do that", refused.body().get("error").asText());
        assertEquals(originalName, get(PATH, null).body().get("name").asText(), "没被改动");
    }

    // ---- 改：改了什么 ----

    @Test
    void anAdminCanRenameAndTheNextReadSeesItWithAnAuditRow() throws Exception {
        try {
            Resp r = update("智造知识库", null, adminId);
            assertEquals(200, r.status());
            assertEquals("智造知识库", r.body().get("name").asText());
            assertEquals("智造知识库", get(PATH, null).body().get("name").asText(),
                    "免登录的一侧读到的也是新名称");
            assertEquals(1, jdbc.queryForObject(
                    "SELECT count(*) FROM audit_events WHERE action = 'branding.updated'"
                            + " AND actor_id = ? AND target_kind = 'branding'"
                            + " AND detail->>'name' = '智造知识库' AND (detail->>'logo_changed')::boolean = false",
                    Integer.class, adminId), "记一条审计：谁、改成什么、有没有换图");
        } finally {
            restore();
        }
    }

    @Test
    void anAdminCanReplaceTheLogoAndItsAddressChanges() throws Exception {
        JsonNode before = get(PATH, null).body();
        try {
            Resp r = update(originalName, PNG, adminId);
            assertEquals(200, r.status());
            assertNotEquals(before.get("logo").asText(), r.body().get("logo").asText(),
                    "换了图，地址的版本号跟着变——缓存的旧图失效");
            var response = mockMvc.perform(MockMvcRequestBuilders.get(PATH + "/logo"))
                    .andReturn().getResponse();
            assertEquals("image/png", response.getContentType());
            assertArrayEquals(PNG, response.getContentAsByteArray());
            assertEquals("image/png", jdbc.queryForObject(
                    "SELECT media_type FROM site_branding", String.class));
        } finally {
            restore();
        }
    }

    // ---- 改：拒什么 ----

    @Test
    void aLogoThatCarriesBehaviourIsRefused() throws Exception {
        String[] unsafe = {
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>",
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><rect width=\"1\" height=\"1\" onclick=\"alert(1)\"/></svg>",
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><a xlink:href=\"https://evil.example/\"><text>x</text></a></svg>",
                "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\">"
                        + "<image xlink:href=\"https://evil.example/a.png\" width=\"1\" height=\"1\"/></svg>",
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><foreignObject width=\"10\" height=\"10\"/></svg>",
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><rect width=\"1\" height=\"1\">"
                        + "<animate attributeName=\"href\" to=\"javascript:alert(1)\"/></rect></svg>",
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><style>rect { fill: url(https://evil.example/a.svg#g) }</style><rect width=\"1\" height=\"1\"/></svg>",
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><style>rect { fill: url(#g) }</style><rect width=\"1\" height=\"1\"/></svg><?xml-stylesheet href=\"x.xsl\"?>",
                "<?xml version=\"1.0\"?><!DOCTYPE svg [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>"
                        + "<svg xmlns=\"http://www.w3.org/2000/svg\"><text>&x;</text></svg>",
                "<html xmlns=\"http://www.w3.org/2000/svg\"><body><svg/></body></html>",
        };
        for (String svg : unsafe) {
            Resp refused = update(originalName, svg.getBytes(StandardCharsets.UTF_8), adminId);
            assertEquals(422, refused.status(), svg);
            assertEquals("branding_logo_unsafe", refused.body().get("code").asText(), svg);
        }
        assertEquals(originalMedia, jdbc.queryForObject("SELECT media_type FROM site_branding",
                String.class), "一张都没换上去");
    }

    @Test
    void anUnknownOrOversizedImageIsRefused() throws Exception {
        byte[] gif = "GIF89a\u0001\u0000\u0001\u0000".getBytes(StandardCharsets.ISO_8859_1);
        Resp wrongType = update(originalName, gif, adminId);
        assertEquals(422, wrongType.status());
        assertEquals("branding_logo_type", wrongType.body().get("code").asText());

        byte[] big = new byte[ImageLogos.MAX_BYTES + 1];
        System.arraycopy(PNG, 0, big, 0, PNG.length);
        Resp tooBig = update(originalName, big, adminId);
        assertEquals(422, tooBig.status());
        assertEquals("branding_logo_too_large", tooBig.body().get("code").asText());
    }

    @Test
    void aPlainDrawingWithGradientsAndStylesIsAccepted() {
        String svg = """
                <?xml version="1.0" encoding="UTF-8"?>
                <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10">
                  <defs><linearGradient id="g"><stop offset="0" stop-color="#fff"/></linearGradient>
                    <clipPath id="c"><circle cx="5" cy="5" r="4"/></clipPath></defs>
                  <style>.a { fill: url(#g); stroke: #2563EB }</style>
                  <g class="a" clip-path="url(#c)"><rect width="10" height="10"/></g>
                  <use href="#c"/><text x="1" y="2" font-size="1">ACME</text>
                  <filter id="f"><feGaussianBlur stdDeviation="0.2"/></filter>
                </svg>
                """;
        assertEquals(ImageLogos.SVG, ImageLogos.mediaTypeOf(svg.getBytes(StandardCharsets.UTF_8)));
        assertEquals(ImageLogos.PNG, ImageLogos.mediaTypeOf(PNG));
    }

    @Test
    void theNameMustBeOneToFortyCharactersOnOneLine() throws Exception {
        String forty = "名".repeat(40);
        try {
            assertEquals(200, update(forty, null, adminId).status());
            assertEquals(forty, get(PATH, null).body().get("name").asText());
        } finally {
            restore();
        }
        for (String bad : new String[] {"", "   ", "名".repeat(41), "两\n行", "两\t行"}) {
            Resp refused = update(bad, null, adminId);
            assertEquals(422, refused.status(), "[" + bad + "]");
            assertEquals("branding_name_invalid", refused.body().get("code").asText(), "[" + bad + "]");
        }
    }

    // ---- 工具 ----

    /** PUT multipart：name 必带；logo 为 null 就不带这一项。as 为 null 是无登录态。 */
    private Resp update(String name, byte[] logo, UUID as) throws Exception {
        // Spring 7 起 multipart 的 builder 与普通的 builder 是平级的两个类型；param / with /
        // accept 都往同一个 builder 上累加并返回自身，不必接住返回值
        var req = MockMvcRequestBuilders.multipart(UPDATE);
        if (logo != null) {
            req.file(new MockMultipartFile("logo", "logo.bin", "application/octet-stream", logo));
        }
        req.param("name", name)
                .with(r -> {
                    r.setMethod("PUT");
                    return r;
                })
                .accept(MediaType.APPLICATION_JSON);
        if (as != null) {
            req.with(ruoyi(as));
        } else {
            org.springframework.security.test.context.TestSecurityContextHolder.clearContext();
        }
        var result = mockMvc.perform(req).andReturn();
        String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode body = raw.isEmpty() ? null : mapper.readTree(raw);
        return new Resp(result.getResponse().getStatus(), body, raw);
    }
}
