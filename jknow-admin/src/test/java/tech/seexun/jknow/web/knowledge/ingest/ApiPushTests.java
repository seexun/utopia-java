package tech.seexun.jknow.web.knowledge.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.web.knowledge.api.ApiTestBase;

/**
 * api 推送路由与 KB 直灌的门口守卫（审计 D-7/D-8/D-9 收口；sources_routes.rs:364-504 +
 * api/mod.rs:491-500）：体上限 413（push 与 KB 直灌 2 MiB、statements 256 KiB 路由帽，
 * 64 KiB 判定保持 422）、非法 UTF-8 与 IngestBody 强类型 422（filename 必填为串、deleted
 * 严格布尔、external_id 非串即拒、doc_time 解析先于墓碑分支）、合法推送照旧
 * （created / updated / unchanged / marked_missing）。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ApiPushTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);

    private UUID orgId;
    private UUID userId;
    private UUID wsId;
    private UUID kbId;
    private UUID apiSource;
    private String apiToken;
    private UUID statementsSource;
    private String statementsToken;

    @BeforeAll
    void bootstrap() throws Exception {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'push-guard-org')", orgId);
        userId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Push Guard')", userId, orgId,
                "push-guard-" + RUN + "@test.local");
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, 'push-guard-ws')",
                wsId, orgId);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'admin')",
                userId, wsId);
        kbId = UUID.randomUUID();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, 'push-guard-kb')",
                kbId, wsId);
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')",
                kbId, userId);
        Resp api = post("/api/v1/kbs/" + kbId + "/sources", userId,
                "{\"kind\":\"api\",\"name\":\"push-guard-api\"}");
        assertEquals(200, api.status(), api.raw());
        apiSource = UUID.fromString(api.body().path("source").path("id").asText());
        apiToken = api.body().path("ingest_token").asText();
        Resp statements = post("/api/v1/kbs/" + kbId + "/sources", userId,
                "{\"kind\":\"statements\",\"name\":\"push-guard-st\"}");
        assertEquals(200, statements.status(), statements.raw());
        statementsSource = UUID.fromString(statements.body().path("source").path("id").asText());
        statementsToken = statements.body().path("ingest_token").asText();
    }

    @AfterAll
    void cleanup() {
        // 2 MiB 用例的文档/来源随库级联清（documents/sources → knowledge_bases → workspaces）
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?)", "push-guard-" + RUN + "@test.local");
    }

    /** 带 Bearer 的原始体推送（两条推送路由都收 byte[]，不挑 Content-Type）。 */
    private Resp push(UUID source, String token, String route, byte[] body) throws Exception {
        var result = mockMvc.perform(MockMvcRequestBuilders
                        .post("/api/v1/sources/" + source + "/" + route)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();
        String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return new Resp(result.getResponse().getStatus(),
                raw.isEmpty() ? null : mapper.readTree(raw), raw);
    }

    private Resp pushApi(byte[] body) throws Exception {
        return push(apiSource, apiToken, "ingest", body);
    }

    private Resp pushStatements(byte[] body) throws Exception {
        return push(statementsSource, statementsToken, "statements", body);
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    // ==== A1 体上限（PushBodyLimitFilter；mod.rs:491-500 DefaultBodyLimit） ====

    @Test
    void oversizePushBodyIs413() throws Exception {
        // 2 MiB + 1 字节：Content-Length 超帽，一个字节都不读即拒（axum 0.8 缺省 2 MiB）
        byte[] body = new byte[2 * 1024 * 1024 + 1];
        Resp resp = pushApi(body);
        assertEquals(413, resp.status(), resp.raw());
        assertEquals("payload too large", resp.body().path("error").asText());
    }

    @Test
    void exactlyTwoMiBStillIngestsByTheOldRules() throws Exception {
        // 恰好 2 MiB 的合法体不上帽，按原规则 created
        String head = "{\"filename\":\"big.txt\",\"external_id\":\"big-1\",\"doc_time\":"
                + "\"2026-01-02T03:04:05Z\",\"content\":\"";
        String tail = "\"}";
        String content = "a".repeat(2 * 1024 * 1024 - head.length() - tail.length());
        Resp resp = pushApi(utf8(head + content + tail));
        assertEquals(200, resp.status(), resp.raw());
        assertEquals("created", resp.body().path("action").asText());
    }

    @Test
    void oversizeStatementsRouteIs413UnderTheRouteCap() throws Exception {
        // 256 KiB + 1 字节：statements 路由层硬帽 4×65536（mod.rs:493-500）
        byte[] body = new byte[4 * 65536 + 1];
        Resp resp = pushStatements(body);
        assertEquals(413, resp.status(), resp.raw());
        assertEquals("payload too large", resp.body().path("error").asText());
    }

    @Test
    void statementsOver64KiBButUnderRouteCapKeepsThe422() throws Exception {
        // 门口的 64 KiB 判定仍是 422（路由帽只挡明显不是一份载荷的东西）
        byte[] body = new byte[65536 + 1];
        java.util.Arrays.fill(body, (byte) 'x');
        Resp resp = pushStatements(body);
        assertEquals(422, resp.status(), resp.raw());
        assertTrue(resp.body().path("error").asText()
                        .startsWith("payload is 65537 bytes; the limit is 65536"),
                resp.raw());
    }

    // ==== A2 非法 UTF-8（StrictUtf8；serde_json 强制合法 UTF-8） ====

    @Test
    void invalidUtf8InsideAStringValueIs422() throws Exception {
        // 字符串字面量夹 0xFF：serde_json 拒——此前被 U+FFFD 洗白后照常接受
        byte[] head = utf8("{\"filename\":\"a\",\"external_id\":\"utf8-1\",\"content\":\"x");
        byte[] tail = utf8("y\"}");
        byte[] body = new byte[head.length + 1 + tail.length];
        System.arraycopy(head, 0, body, 0, head.length);
        body[head.length] = (byte) 0xFF;
        System.arraycopy(tail, 0, body, head.length + 1, tail.length);
        Resp resp = pushApi(body);
        assertEquals(422, resp.status(), resp.raw());
        assertEquals("Invalid JSON payload: invalid utf-8 sequence",
                resp.body().path("error").asText());
    }

    @Test
    void validNonAsciiUtf8StillAccepted() throws Exception {
        Resp resp = pushApi(utf8(
                "{\"filename\":\"中文笔记.txt\",\"external_id\":\"utf8-ok\",\"content\":\"正文：知识库\"}"));
        assertEquals(200, resp.status(), resp.raw());
        assertEquals("created", resp.body().path("action").asText());
    }

    // ==== A3 IngestBody 强类型（sources_routes.rs:364-382 一步 422） ====

    @Test
    void numericFilenameIs422() throws Exception {
        Resp resp = pushApi(utf8("{\"filename\":123,\"content\":\"x\"}"));
        assertEquals(422, resp.status(), resp.raw());
        assertTrue(resp.body().path("error").asText()
                        .startsWith("Invalid JSON payload: filename: invalid type: integer"),
                resp.raw());
    }

    @Test
    void nullFilenameIs422() throws Exception {
        // 必填字段的显式 null 是类型错（serde：invalid type: null, expected a string）
        Resp resp = pushApi(utf8("{\"filename\":null,\"content\":\"x\"}"));
        assertEquals(422, resp.status(), resp.raw());
        assertTrue(resp.body().path("error").asText()
                        .startsWith("Invalid JSON payload: filename: invalid type: null"),
                resp.raw());
    }

    @Test
    void deletedAsStringIs422() throws Exception {
        Resp resp = pushApi(utf8("{\"filename\":\"a\",\"content\":\"x\",\"deleted\":\"true\"}"));
        assertEquals(422, resp.status(), resp.raw());
        assertTrue(resp.body().path("error").asText()
                        .startsWith("Invalid JSON payload: deleted: invalid type: string"),
                resp.raw());
    }

    @Test
    void statementsEnvelopeDeletedIsStrictBoolean() throws Exception {
        // 推陈述信封的 deleted 收成推送入口同一严格口径（serde `#[serde(default)]
        // deleted: bool`：缺键 false，非布尔类型错即拒——不再 asBoolean 宽容洗白）
        Resp bad = pushStatements(utf8(
                "{\"external_id\":\"st-del-1\",\"deleted\":\"true\",\"e\":[],\"s\":[],\"n\":[]}"));
        assertEquals(422, bad.status(), bad.raw());
        assertTrue(bad.body().path("error").asText()
                        .startsWith("Invalid JSON payload: deleted: invalid type: string"),
                bad.raw());
        // 显式 null 也拒（default 只补缺键，serde 对显式 null 照样报 invalid type）
        Resp nulled = pushStatements(utf8("{\"external_id\":\"st-del-2\",\"deleted\":null}"));
        assertEquals(422, nulled.status(), nulled.raw());
        assertTrue(nulled.body().path("error").asText()
                        .endsWith("invalid type: null, expected a boolean"), nulled.raw());
        // 布尔墓碑照常受理（content 可省）
        Resp tomb = pushStatements(utf8("{\"external_id\":\"st-del-3\",\"deleted\":true}"));
        assertEquals(200, tomb.status(), tomb.raw());
        assertEquals("marked_missing", tomb.body().path("action").asText(), tomb.raw());
        // 缺键 = false：契约正文照常收
        Resp absent = pushStatements(utf8("{\"external_id\":\"st-del-4\","
                + "\"e\":[[\"st-del-4\",\"thing\",true]],"
                + "\"s\":[[null,\"st-del-4\",\"is\",\"thing\",null,null,null,null]],\"n\":[]}"));
        assertEquals(200, absent.status(), absent.raw());
        assertEquals("created", absent.body().path("action").asText(), absent.raw());
    }

    @Test
    void externalIdAsNumberIs422() throws Exception {
        // 非串 external_id 不再静默回落 filename
        Resp resp = pushApi(utf8("{\"filename\":\"a\",\"content\":\"x\",\"external_id\":5}"));
        assertEquals(422, resp.status(), resp.raw());
        assertTrue(resp.body().path("error").asText()
                        .startsWith("Invalid JSON payload: external_id: invalid type: integer"),
                resp.raw());
    }

    @Test
    void tombstoneWithoutFilenameIs422() throws Exception {
        // 墓碑也不能缺 filename（serde：missing field）
        Resp resp = pushApi(utf8("{\"external_id\":\"tomb-no-name\",\"deleted\":true}"));
        assertEquals(422, resp.status(), resp.raw());
        assertEquals("Invalid JSON payload: missing field `filename`",
                resp.body().path("error").asText());
    }

    @Test
    void tombstoneWithBadDocTimeIs422() throws Exception {
        // doc_time 的解析先于墓碑分支（serde 在反序列化阶段就解析）——墓碑推坏 doc_time 被拒
        Resp resp = pushApi(utf8("{\"filename\":\"a\",\"external_id\":\"tomb-bad-dt\","
                + "\"deleted\":true,\"doc_time\":\"not-a-date\"}"));
        assertEquals(422, resp.status(), resp.raw());
        assertTrue(resp.body().path("error").asText()
                        .startsWith("Invalid JSON payload: doc_time"),
                resp.raw());
    }

    @Test
    void explicitNullDocTimeMeansUndated() throws Exception {
        // Option 字段：显式 null = 缺省（无日期），照常受理
        Resp resp = pushApi(utf8("{\"filename\":\"a\",\"external_id\":\"null-dt\","
                + "\"content\":\"x\",\"doc_time\":null}"));
        assertEquals(200, resp.status(), resp.raw());
        assertEquals("created", resp.body().path("action").asText());
    }

    // ==== 合法推送照旧（三路判定 + 墓碑复活；ingest_sources.rs:244-369 语义） ====

    @Test
    void legalPushesKeepTheThreeWaySemantics() throws Exception {
        String first = "{\"filename\":\"note.txt\",\"external_id\":\"life-1\","
                + "\"doc_time\":\"2026-01-02T03:04:05Z\",\"content\":\"v1 body\"}";
        assertEquals("created", pushApi(utf8(first)).body().path("action").asText());
        // 同 ID 新内容 → 原地更新
        String second = "{\"filename\":\"note.txt\",\"external_id\":\"life-1\",\"content\":\"v2 body\"}";
        assertEquals("updated", pushApi(utf8(second)).body().path("action").asText());
        // 同 ID 同内容 → 无操作
        assertEquals("unchanged", pushApi(utf8(second)).body().path("action").asText());
        // 墓碑（content 可省）→ marked_missing
        Resp tomb = pushApi(utf8(
                "{\"external_id\":\"life-1\",\"filename\":\"note.txt\",\"deleted\":true}"));
        assertEquals("marked_missing", tomb.body().path("action").asText(), tomb.raw());
        // 复推同身份：摘掉 missing 标记，内容没变仍是 unchanged
        assertEquals("unchanged", pushApi(utf8(second)).body().path("action").asText());
        // 无 external_id 以 filename 为身份
        assertEquals("created", pushApi(utf8(
                "{\"filename\":\"by-name.txt\",\"content\":\"named body\"}"))
                .body().path("action").asText());
    }
}
