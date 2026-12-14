package tech.seexun.jknow.web.knowledge.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.SettingsService;
import tech.seexun.jknow.store.secrets.SecretsBox;
import tech.seexun.jknow.web.knowledge.api.ApiTestBase;
import tech.seexun.jknow.web.knowledge.extraction.ScriptedModelServer;

/**
 * settings PUT 面重建（P1 任务 8；源 SettingsPutTests 核心语义——MockMvc+LoginUser 重建，
 * 注册流改 jknow_test_user 直插）：主卡钥匙入库即封印、COALESCE 缺席保旧、空串同义、
 * 换钥匙换密文；chat_reasoning_effort 值域校验与空串清空。
 *
 * <p>另盖 GET 面的密钥提示（只回末 4 位）与连通性测试两面：按一套、测屏幕上的值
 * （{@code POST /settings/{kind}/test}）与测已保存的四套（{@code POST /settings/test}）。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SettingsPutTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);

    @Autowired
    SettingsService settings;

    private UUID orgId;
    private UUID userId;
    private UUID wsId;

    @BeforeAll
    void bootstrap() {
        orgId = UUID.randomUUID();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 't8-set-org')", orgId);
        userId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Set Put')", userId, orgId,
                "t8-set-" + RUN + "@test.local");
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, 't8-set-ws')",
                wsId, orgId);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'admin')",
                userId, wsId);
    }

    /** 各用例自建工作区：不与别的用例共一行 llm_settings（用例之间不认先后）。 */
    private UUID newWorkspace() {
        UUID id = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, 't8-set-ws')",
                id, orgId);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'admin')",
                userId, id);
        return id;
    }

    @AfterAll
    void cleanup() {
        jdbc.update("DELETE FROM workspaces WHERE org_id = ?", orgId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?)", "t8-set-" + RUN + "@test.local");
    }

    private Resp putMain(String body) throws Exception {
        return putMain(wsId, body);
    }

    private Resp putMain(UUID ws, String body) throws Exception {
        // 主卡就是 PUT /settings（jknow 版面：无 /main 子卡——源卡片参数在此收拢为主端点）
        return put("/api/v1/workspaces/" + ws + "/settings", userId, body);
    }

    private String settingsPath(UUID ws) {
        return "/api/v1/workspaces/" + ws + "/settings";
    }

    private Resp testOne(UUID ws, String kind, String body) throws Exception {
        return post(settingsPath(ws) + "/" + kind + "/test", userId, body);
    }

    private String dbText(String column) {
        return jdbc.queryForObject(
                "SELECT " + column + " FROM llm_settings WHERE workspace_id = ?",
                String.class, wsId);
    }

    // ---- 主卡：COALESCE 保旧密钥 + 入库即封印 + 出库即开封 ----

    @Test
    void mainCardSealsKeysAndCoalesceKeepsTheOldOne() throws Exception {
        // 第一次保存：两把钥匙都传——落库即 enc:v1: 密文
        assertEquals(200, putMain("{\"chat_base_url\":\"https://chat.example\","
                + "\"chat_api_key\":\"sk-first\",\"chat_model\":\"gpt-x\","
                + "\"embed_base_url\":\"https://embed.example\",\"embed_api_key\":\"ek-first\","
                + "\"embed_model\":\"bge-m3\",\"embed_dim\":1024}").status());
        String chatSealed = dbText("chat_api_key");
        String embedSealed = dbText("embed_api_key");
        assertTrue(SecretsBox.isSealed(chatSealed), "chat_api_key 入库即封印");
        assertTrue(SecretsBox.isSealed(embedSealed), "embed_api_key 入库即封印");
        assertNotEquals("sk-first", chatSealed, "密文不等于明文（不是明文落库）");
        // Service 出库即开封：明文回来
        assertEquals("sk-first", settings.get(wsId).chatApiKey());
        assertEquals("ek-first", settings.get(wsId).embedApiKey());

        // 第二次保存：不回传密钥（前端不回传密钥的形态）——COALESCE 保旧，密文一字节不动
        assertEquals(200, putMain("{\"chat_base_url\":\"https://chat2.example\","
                + "\"chat_model\":\"gpt-y\"}").status());
        assertEquals(chatSealed, dbText("chat_api_key"), "缺席=保留旧密钥（密文原样）");
        assertEquals(embedSealed, dbText("embed_api_key"));
        assertEquals("https://chat2.example", dbText("chat_base_url"), "非密钥列照常覆盖");

        // 空串与缺席同义
        assertEquals(200, putMain("{\"chat_api_key\":\"\"}").status());
        assertEquals(chatSealed, dbText("chat_api_key"), "空串=保留旧密钥");

        // 第三次保存：换新钥匙——新 nonce 新密文，且开得出新明文
        assertEquals(200, putMain("{\"chat_api_key\":\"sk-second\"}").status());
        String rotated = dbText("chat_api_key");
        assertTrue(SecretsBox.isSealed(rotated));
        assertNotEquals(chatSealed, rotated, "换钥匙=换密文（nonce 每次全新）");
        assertEquals("sk-second", settings.get(wsId).chatApiKey());
    }

    // ---- chat_reasoning_effort：单独 UPDATE + 值域校验 + 空串清空 ----

    @Test
    void reasoningEffortValidatesAndClears() throws Exception {
        assertEquals(200, putMain("{\"chat_reasoning_effort\":\"high\"}").status());
        assertEquals("high", dbText("chat_reasoning_effort"));
        Resp bad = putMain("{\"chat_reasoning_effort\":\"ultra\"}");
        assertEquals(422, bad.status(), "非法 effort 应 422：" + bad.raw());
        assertEquals("bad_reasoning_effort", bad.body().path("code").asText());
        assertEquals("high", dbText("chat_reasoning_effort"), "非法值不落库");
        assertEquals(200, putMain("{\"chat_reasoning_effort\":\"\"}").status());
        assertNull(dbText("chat_reasoning_effort"), "空串=清空");
    }

    // ---- GET settings 密钥提示：只回末 4 位，完整钥匙不出库 ----

    @Test
    void keyHintsAreTheLastFourCharactersOnly() throws Exception {
        UUID ws = newWorkspace();
        Resp none = get(settingsPath(ws), userId);
        assertEquals(200, none.status(), none.raw());
        assertEquals(0, none.body().size(), "还没配过：没有行，整份视图是空对象");

        assertEquals(200, putMain(ws, "{\"chat_base_url\":\"https://chat.example\","
                + "\"chat_api_key\":\"sk-live-abcdefgh1234\",\"chat_model\":\"gpt-x\","
                + "\"embed_base_url\":\"https://embed.example\",\"embed_api_key\":\"ab\","
                + "\"embed_model\":\"bge-m3\"}").status());
        Resp r = get(settingsPath(ws), userId);
        assertEquals("1234", r.body().path("chat_api_key_hint").asText());
        assertEquals("", r.body().path("embed_api_key_hint").asText(),
                "钥匙本身不超过 4 位：不回整把");
        assertTrue(r.body().path("ocr_api_key_hint").isNull(), "没配钥匙的那一套：提示是 null");
        assertFalse(r.raw().contains("sk-live"), "完整钥匙不出库");
    }

    @Test
    void anUnopenableKeyOnlyBlanksItsOwnHint() throws Exception {
        UUID ws = newWorkspace();
        assertEquals(200, putMain(ws, "{\"chat_base_url\":\"https://chat.example\","
                + "\"chat_api_key\":\"sk-chat-0001\",\"chat_model\":\"gpt-x\"}").status());
        // 换过 secret.key 的形态：库里有封印串，但开不开
        jdbc.update("UPDATE llm_settings SET ocr_api_key = 'enc:v1:bm90LWFyZWFsLWNpcGhlcnRleHQ'"
                + " WHERE workspace_id = ?", ws);
        Resp r = get(settingsPath(ws), userId);
        assertEquals(200, r.status(), "一把钥匙打不开，不该让整页 409：" + r.raw());
        assertTrue(r.body().path("has_ocr_key").asBoolean(), "配过就是配过");
        assertTrue(r.body().path("ocr_api_key_hint").isNull(), "打不开的钥匙没有提示");
        assertEquals("0001", r.body().path("chat_api_key_hint").asText(), "别的钥匙照常");
    }

    // ---- 单套连通性测试：测屏幕上的值，钥匙留空才用已保存的 ----

    @Test
    void oneKindTestUsesTheValuesOnScreen() throws Exception {
        UUID ws = newWorkspace();
        ScriptedModelServer stub = ScriptedModelServer.start(List.of("OK", "OK"));
        try {
            // 已保存的是 sk-saved / saved-model
            assertEquals(200, putMain(ws, "{\"chat_base_url\":\"" + stub.endpoint() + "\","
                    + "\"chat_api_key\":\"sk-saved\",\"chat_model\":\"saved-model\"}").status());

            // 屏幕上换了钥匙和模型，还没保存：测的是屏幕上的
            Resp screen = testOne(ws, "chat", "{\"base_url\":\"" + stub.endpoint() + "\","
                    + "\"api_key\":\"sk-screen\",\"model\":\"screen-model\"}");
            assertEquals(200, screen.status(), screen.raw());
            assertTrue(screen.body().path("ok").asBoolean(), screen.raw());
            assertEquals("OK", screen.body().path("reply").asText());
            assertEquals("Bearer sk-screen", stub.authorizations().get(0));
            assertEquals("screen-model", stub.requests().get(0).path("model").asText());

            // 钥匙留空：用已保存的
            Resp blank = testOne(ws, "chat", "{\"base_url\":\"" + stub.endpoint() + "\","
                    + "\"api_key\":\"\",\"model\":\"saved-model\"}");
            assertEquals(200, blank.status(), blank.raw());
            assertTrue(blank.body().path("ok").asBoolean(), blank.raw());
            assertEquals("Bearer sk-saved", stub.authorizations().get(1));
        } finally {
            stub.stop();
        }
    }

    @Test
    void oneKindTestCoversEmbedOcrAndTranscribe() throws Exception {
        UUID ws = newWorkspace();
        ScriptedModelServer stub = ScriptedModelServer.start(List.of());
        try {
            Resp embed = testOne(ws, "embed", "{\"base_url\":\"" + stub.endpoint() + "\","
                    + "\"api_key\":\"ek-screen\",\"model\":\"bge-m3\"}");
            assertEquals(200, embed.status(), embed.raw());
            assertTrue(embed.body().path("ok").asBoolean(), embed.raw());
            assertEquals(4, embed.body().path("dim").asInt());
            assertEquals("Bearer ek-screen", stub.authorizations().get(0));

            Resp ocr = testOne(ws, "ocr", "{\"base_url\":\"" + stub.endpoint() + "\"}");
            assertTrue(ocr.body().path("ok").asBoolean(), ocr.raw());
            assertEquals("stub", ocr.body().path("version").asText());

            Resp unreachable = testOne(ws, "ocr", "{\"base_url\":\"http://127.0.0.1:1\"}");
            assertFalse(unreachable.body().path("ok").asBoolean());
            assertEquals("the OCR service is unreachable",
                    unreachable.body().path("error").asText());

            // 转写执行器 Java 版没迁移：没有可测的东西，如实报 unsupported
            Resp tr = testOne(ws, "transcribe",
                    "{\"base_url\":\"http://127.0.0.1:1\",\"model\":\"whisper\"}");
            assertEquals(200, tr.status(), tr.raw());
            assertTrue(tr.body().path("unsupported").asBoolean(), tr.raw());
            assertFalse(tr.body().path("ok").asBoolean());
        } finally {
            stub.stop();
        }
    }

    @Test
    void oneKindTestReportsNotConfiguredAndRejectsBadInput() throws Exception {
        UUID ws = newWorkspace();
        Resp none = testOne(ws, "embed", "{}");
        assertEquals(200, none.status(), none.raw());
        assertFalse(none.body().path("ok").asBoolean());
        assertEquals("Not configured", none.body().path("error").asText());
        assertEquals("not_configured", none.body().path("code").asText(),
                "没配置带稳定 code：界面按「未配置」显示，不算连接失败");

        Resp bad = testOne(ws, "nope", "{}");
        assertEquals(422, bad.status(), "不认识的一套应 422：" + bad.raw());
        assertEquals("bad_settings_kind", bad.body().path("code").asText());

        Resp badEffort = testOne(ws, "chat", "{\"base_url\":\"https://chat.example\","
                + "\"model\":\"m\",\"reasoning_effort\":\"ultra\"}");
        assertEquals(422, badEffort.status(), badEffort.raw());
        assertEquals("bad_reasoning_effort", badEffort.body().path("code").asText());
    }

    @Test
    void anUnopenableSavedKeyIsReportedOnItsOwnKindOnly() throws Exception {
        UUID ws = newWorkspace();
        ScriptedModelServer stub = ScriptedModelServer.start(List.of("OK", "OK"));
        try {
            assertEquals(200, putMain(ws, "{\"chat_base_url\":\"" + stub.endpoint() + "\","
                    + "\"chat_api_key\":\"sk-old\",\"chat_model\":\"m\"}").status());
            jdbc.update("UPDATE llm_settings SET chat_api_key = 'enc:v1:bm90LWFyZWFsLWNpcGhlcnRleHQ',"
                    + " embed_api_key = 'enc:v1:bm90LWFyZWFsLWNpcGhlcnRleHQ'"
                    + " WHERE workspace_id = ?", ws);

            // 钥匙留空要用已保存的：那一把打不开——报在结果里，带着「无法开封」的原因
            Resp blank = testOne(ws, "chat", "{\"model\":\"m\"}");
            assertEquals(200, blank.status(), blank.raw());
            assertFalse(blank.body().path("ok").asBoolean());
            assertEquals(SecretsBox.UNOPENABLE_CODE, blank.body().path("code").asText());
            assertTrue(blank.body().path("error").asText().contains("无法开封"), blank.raw());

            // 屏幕上带了新钥匙：不碰库里那一把，照常测
            Resp fresh = testOne(ws, "chat", "{\"api_key\":\"sk-fresh\",\"model\":\"m\"}");
            assertTrue(fresh.body().path("ok").asBoolean(), fresh.raw());
            assertEquals("Bearer sk-fresh", stub.authorizations().get(0));

            // 「全部测试」测的是已保存的四套：打不开的只报在自己这一套上
            Resp all = post(settingsPath(ws) + "/test", userId, "");
            assertEquals(200, all.status(), all.raw());
            assertFalse(all.body().path("chat").path("ok").asBoolean());
            assertEquals(SecretsBox.UNOPENABLE_CODE,
                    all.body().path("chat").path("code").asText());
            assertEquals("Not configured", all.body().path("embed").path("error").asText(),
                    "钥匙打不开、但地址和模型都没配：还是按没配置报");
            assertTrue(all.body().path("transcribe").path("unsupported").asBoolean());
        } finally {
            stub.stop();
        }
    }
}
