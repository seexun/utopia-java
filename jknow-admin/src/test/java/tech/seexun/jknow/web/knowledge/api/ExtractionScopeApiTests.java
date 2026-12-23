package tech.seexun.jknow.web.knowledge.api;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import tech.seexun.jknow.common.uuids.Uuids;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 库的抽取范围（knowledge_bases.extraction_kinds / extraction_scope，原系统没有）的写面：库设置里
 * 配、校验、读回；审计只记「有没有送」，不记正文；只有库管理员改得了。真库 + MockMvc 走完整的面。
 * 每例一座自拆的库。落库的那一半在 ExtractionScopeFlowTests。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ExtractionScopeApiTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    private static final String OWNER_EMAIL = "t-scope-" + RUN + "@test.local";
    private static final String EDITOR_EMAIL = "t-scope-ed-" + RUN + "@test.local";
    private static final String MAX_SCOPE = "关".repeat(1000);
    private static final String TOO_LONG_SCOPE = "关".repeat(1001);

    private UUID orgId;
    private UUID ownerId;
    private UUID editorId;
    private UUID wsId;
    private final List<UUID> kbs = new ArrayList<>();

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-t-scope-" + RUN + "')", orgId);
        ownerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Scope Owner')", ownerId, orgId, OWNER_EMAIL);
        editorId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Scope Editor')", editorId, orgId, EDITOR_EMAIL);
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, ?)", wsId, orgId,
                "ws-t-scope-" + RUN);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'owner')",
                ownerId, wsId);
    }

    @AfterAll
    void cleanup() {
        for (UUID kb : kbs) {
            jdbc.update("DELETE FROM knowledge_bases WHERE id = ?", kb);
        }
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?)", OWNER_EMAIL);
        jdbc.update("CALL jknow_test_user_cleanup(?)", EDITOR_EMAIL);
    }

    private UUID freshKb(boolean withEditor) {
        UUID kb = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, ?)",
                kb, wsId, "kb-t-scope-" + RUN);
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')", kb, ownerId);
        if (withEditor) {
            jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'editor')", kb,
                    editorId);
        }
        kbs.add(kb);
        return kb;
    }

    private String code(UUID kb, String body) throws Exception {
        Resp resp = patch("/api/v1/kbs/" + kb, ownerId, body);
        return resp.body().path("code").asText() + " (" + resp.status() + ")";
    }

    private JsonNode kbRow(UUID kb) throws Exception {
        return get("/api/v1/kbs/" + kb, ownerId).body();
    }

    private static List<String> kinds(JsonNode row) {
        List<String> out = new ArrayList<>();
        row.path("extraction_kinds").forEach(k -> out.add(k.asText()));
        return out;
    }

    @Test
    void theScopeIsValidatedNormalizedAndReadBack() throws Exception {
        UUID kb = freshKb(false);
        assertEquals(List.of(), kinds(kbRow(kb)), "没配就是空清单");
        assertTrue(kbRow(kb).path("extraction_scope").isNull(), "没配就没有说明");

        // 说明：超过 1000 码点
        assertEquals("bad_extraction_scope (422)", code(kb, "{\"extraction_scope\":\"" + TOO_LONG_SCOPE + "\"}"));
        // 清单：不是数组、有非字符串项、去空白后为空、超过 30 项、单项超过 30 码点、去空白后重复
        assertEquals("bad_extraction_kinds (422)", code(kb, "{\"extraction_kinds\":\"企业\"}"));
        assertEquals("bad_extraction_kinds (422)", code(kb, "{\"extraction_kinds\":{\"0\":\"企业\"}}"));
        assertEquals("bad_extraction_kinds (422)", code(kb, "{\"extraction_kinds\":[\"企业\",42]}"));
        assertEquals("bad_extraction_kinds (422)", code(kb, "{\"extraction_kinds\":[null]}"));
        assertEquals("bad_extraction_kinds (422)", code(kb, "{\"extraction_kinds\":[\"企业\",\"   \"]}"));
        assertEquals("bad_extraction_kinds (422)", code(kb, "{\"extraction_kinds\":[\"" + "类".repeat(31) + "\"]}"));
        String thirtyOne = String.join(",", java.util.Collections.nCopies(31, "\"类\""));
        assertEquals("bad_extraction_kinds (422)", code(kb, "{\"extraction_kinds\":[" + thirtyOne + "]}"));
        assertEquals("bad_extraction_kinds (422)", code(kb, "{\"extraction_kinds\":[\"企业\",\" 产品 \",\"企业\"]}"));
        // 越界的都不落库
        assertEquals(List.of(), kinds(kbRow(kb)));
        assertTrue(kbRow(kb).path("extraction_scope").isNull());

        // 归一：说明与每一项去首尾空白，保持顺序；读得回来
        Resp ok = patch("/api/v1/kbs/" + kb, ownerId,
                "{\"extraction_kinds\":[\" 企业 \",\"产品\",\"" + "类".repeat(30) + "\"],"
                        + "\"extraction_scope\":\"  只关心产业链  \"}");
        assertEquals(200, ok.status(), ok.raw());
        assertEquals(List.of("企业", "产品", "类".repeat(30)), kinds(ok.body()));
        assertEquals("只关心产业链", ok.body().path("extraction_scope").asText());
        assertEquals(List.of("企业", "产品", "类".repeat(30)), kinds(kbRow(kb)), "GET 读回的一样");
        // 30 项、每项 30 码点、互不相同——刚好合法
        StringBuilder thirty = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            if (i > 0) {
                thirty.append(',');
            }
            thirty.append('"').append("类".repeat(28)).append(String.format("%02d", i)).append('"');
        }
        Resp edges = patch("/api/v1/kbs/" + kb, ownerId,
                "{\"extraction_kinds\":[" + thirty + "],\"extraction_scope\":\"" + MAX_SCOPE + "\"}");
        assertEquals(200, edges.status(), edges.raw());
        assertEquals(30, kinds(kbRow(kb)).size(), "30 项、每项 30 码点刚好合法");
        assertEquals("类".repeat(28) + "07", kinds(kbRow(kb)).get(7));
        assertEquals(1000, kbRow(kb).path("extraction_scope").asText().length(), "1000 码点刚好合法");

        // 不送、送 null = 不改；清空送空数组 / 空串
        patch("/api/v1/kbs/" + kb, ownerId, "{\"name\":\"Renamed\"}");
        patch("/api/v1/kbs/" + kb, ownerId, "{\"extraction_kinds\":null,\"extraction_scope\":null}");
        assertEquals(30, kinds(kbRow(kb)).size());
        assertEquals(MAX_SCOPE, kbRow(kb).path("extraction_scope").asText());
        Resp cleared = patch("/api/v1/kbs/" + kb, ownerId, "{\"extraction_kinds\":[],\"extraction_scope\":\"\"}");
        assertEquals(200, cleared.status(), cleared.raw());
        assertEquals(List.of(), kinds(cleared.body()));
        assertEquals("", cleared.body().path("extraction_scope").asText(), "清空后是空串，不再是 null");
        assertEquals(List.of(), kinds(kbRow(kb)));
    }

    @Test
    void theAuditRecordsWhetherTheScopeWasSentNeverItsText() throws Exception {
        UUID kb = freshKb(false);
        assertEquals(200, patch("/api/v1/kbs/" + kb, ownerId,
                "{\"extraction_scope\":\"只关心动力电池产业链\"}").status());
        assertEquals(200, patch("/api/v1/kbs/" + kb, ownerId, "{\"name\":\"Renamed\"}").status());

        JsonNode events = get("/api/v1/kbs/" + kb + "/audit", ownerId).body().path("events");
        JsonNode withScope = null;
        JsonNode withoutScope = null;
        for (JsonNode ev : events) {
            // detail 是 JSON：对象或转义过的字符串都按字面读
            String detail = ev.path("detail").toString().replace("\\\"", "\"");
            assertFalse(detail.contains("动力电池"), "正文不进审计: " + detail);
            assertEquals("kb.updated", ev.path("action").asText());
            if (detail.contains("\"extraction_scope\":true")) {
                withScope = ev;
            } else if ("Renamed".equals(ev.path("detail").path("name").asText())
                    || detail.contains("Renamed")) {
                withoutScope = ev;
            }
        }
        assertTrue(withScope != null, "送了说明的那一次记了 extraction_scope: " + events);
        assertTrue(withScope.path("detail").toString().replace("\\\"", "\"")
                .contains("\"extraction_kinds\":false"), "没送清单的那一次记 false");
        assertTrue(withoutScope != null, "只改名字的那一次也在: " + events);
        assertFalse(withoutScope.path("detail").toString().replace("\\\"", "\"")
                .contains("\"extraction_scope\":true"), "没送说明就是 false");
    }

    @Test
    void onlyAKbAdminCanSetTheScope() throws Exception {
        UUID kb = freshKb(true);
        // 编辑读得回，改不了
        assertEquals(List.of(), kinds(get("/api/v1/kbs/" + kb, editorId).body()));
        Resp denied = patch("/api/v1/kbs/" + kb, editorId,
                "{\"extraction_kinds\":[\"企业\"],\"extraction_scope\":\"只关心产业链\"}");
        assertEquals(403, denied.status(), denied.raw());
        assertEquals(List.of(), kinds(kbRow(kb)));
        assertEquals(200, patch("/api/v1/kbs/" + kb, ownerId,
                "{\"extraction_kinds\":[\"企业\"]}").status());
        assertEquals(List.of("企业"), kinds(kbRow(kb)));
    }
}
