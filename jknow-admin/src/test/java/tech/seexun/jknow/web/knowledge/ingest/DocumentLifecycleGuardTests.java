package tech.seexun.jknow.web.knowledge.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.mock.web.MockPart;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.web.knowledge.api.ApiTestBase;

/**
 * 文档与建库的一轮门口守卫（L4/L7/上传观察项）与来源必填配置（10）：
 * 墓碑文档 reprocess/extract 404（不再把任务排回去）；上传分片没有文件名 422
 * （不再建出 filename="undefined" 的文档）；建库带未知本体包在建库<b>之前</b>
 * 422 unknown_pack（不再留下没人要的空库）；url/rss 等来源缺必填配置在建 / 改时
 * 422 source_config_required（不再等 sync_source 运行期失败）。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DocumentLifecycleGuardTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);

    private UUID orgId;
    private UUID userId;
    private UUID wsId;
    private UUID kbId;

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-dlg-" + RUN + "')", orgId);
        userId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Dl Guard', TRUE)", userId, orgId,
                "dlg-" + RUN + "@test.local");
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, 'ws-dlg-" + RUN + "')",
                wsId, orgId);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'owner')",
                userId, wsId);
        kbId = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, 'kb-dlg-"
                + RUN + "')", kbId, wsId);
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')",
                kbId, userId);
    }

    @AfterAll
    void cleanup() {
        jdbc.update("DELETE FROM jobs WHERE payload->>'kb_id' IN "
                + "(SELECT id::text FROM knowledge_bases WHERE workspace_id = ?)", wsId);
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?)", "dlg-" + RUN + "@test.local");
    }

    private UUID insertDocument(boolean tombstone) {
        UUID id = Uuids.nowV7();
        jdbc.update("INSERT INTO documents (id, kb_id, filename, sha256, size_bytes, status, "
                + "deleted_at) VALUES (?, ?, ?, ?, 3, 'ready', "
                + (tombstone ? "now()" : "NULL") + ")",
                id, kbId, "tomb-" + RUN + ".txt", "dlg-" + UUID.randomUUID());
        return id;
    }

    // ---- L4：墓碑文档不接任务 ----

    @Test
    void tombstoneDocumentRefusesReprocessAndExtract() throws Exception {
        UUID ghost = insertDocument(true);
        assertEquals(404, post("/api/v1/documents/" + ghost + "/reprocess", userId, "{}").status(),
                "已删除（墓碑）文档不再重排 process_document");
        assertEquals(404, post("/api/v1/documents/" + ghost + "/extract", userId, "{}").status(),
                "已删除（墓碑）文档不再重排抽取");
        // 活文档照常（排一条任务，收尾清掉）
        UUID alive = insertDocument(false);
        assertEquals(200, post("/api/v1/documents/" + alive + "/reprocess", userId, "{}").status());
        jdbc.update("DELETE FROM jobs WHERE payload->>'document_id' = ?::text", alive.toString());
    }

    // ---- 上传：分片必须带文件名 ----

    @Test
    void uploadPartWithoutFilenameIs422() throws Exception {
        // servlet 层把没有 filename 的分片当表单字段——文件图是空的 → no_files 422，
        // 建不出文档；带空串文件名的分片仍是文件图（从前会建出空名文档）→ file_name_required
        var fieldOnly = mockMvc.perform(multipart("/api/v1/kbs/" + kbId + "/documents")
                .part(new MockPart("file", null, "content".getBytes()))
                .with(ruoyi(userId))).andReturn();
        assertEquals(422, fieldOnly.getResponse().getStatus(), "没有文件分片 422");
        assertTrue(fieldOnly.getResponse().getContentAsString().contains("no_files"),
                "无文件分片按 no_files 拒：" + fieldOnly.getResponse().getContentAsString());

        var blank = mockMvc.perform(multipart("/api/v1/kbs/" + kbId + "/documents")
                .part(new MockPart("file", "", "content".getBytes()))
                .with(ruoyi(userId))).andReturn();
        assertEquals(422, blank.getResponse().getStatus(), "空文件名分片直接 422");
        assertTrue(blank.getResponse().getContentAsString().contains("file_name_required"),
                "稳定 code：" + blank.getResponse().getContentAsString());
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM documents WHERE filename IN ('undefined', '')", Long.class),
                "不再建出无名文档");
    }

    // ---- L7：未知本体包在建库之前 422 ----

    @Test
    void unknownOntologyPackFailsBeforeKbIsCreated() throws Exception {
        Resp resp = post("/api/v1/workspaces/" + wsId + "/kbs", userId,
                "{\"name\": \"kb-dlg-pack-" + RUN + "\", \"ontology_packs\": [\"nope\"]}");
        assertEquals(422, resp.status(), resp.raw());
        assertEquals("unknown_pack", resp.body().path("code").asText());
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM knowledge_bases WHERE name = 'kb-dlg-pack-" + RUN + "'",
                Long.class), "库不该建成");
    }

    // ---- 10：来源必填配置在建 / 改时校验 ----

    @Test
    void sourceRequiredConfigValidatedOnCreateAndUpdate() throws Exception {
        // url 缺 config.urls
        Resp url = post("/api/v1/kbs/" + kbId + "/sources", userId,
                "{\"kind\": \"url\", \"name\": \"u1\"}");
        assertEquals(422, url.status(), url.raw());
        assertEquals("source_config_required", url.body().path("code").asText());
        // rss 缺 config.feed_url（content_mode 合法也一样拦）
        Resp rss = post("/api/v1/kbs/" + kbId + "/sources", userId,
                "{\"kind\": \"rss\", \"name\": \"r1\", \"config\": {\"content_mode\": \"feed\"}}");
        assertEquals(422, rss.status(), rss.raw());
        assertEquals("source_config_required", rss.body().path("code").asText());
        // 配齐就能建
        Resp ok = post("/api/v1/kbs/" + kbId + "/sources", userId,
                "{\"kind\": \"url\", \"name\": \"u2\", \"config\": {\"urls\": [\"https://a\"]}}");
        assertEquals(200, ok.status(), ok.raw());
        UUID sourceId = UUID.fromString(ok.body().path("source").path("id").asText());
        // 改来源把 urls 换没了同样拦（显式传 config 是整体替换）
        Resp emptied = patch("/api/v1/kbs/" + kbId + "/sources/" + sourceId, userId,
                "{\"config\": {\"urls\": []}}");
        assertEquals(422, emptied.status(), emptied.raw());
        assertEquals("source_config_required", emptied.body().path("code").asText());
        // 没传 config（只改名字）不动配置，照常
        assertEquals(200, patch("/api/v1/kbs/" + kbId + "/sources/" + sourceId, userId,
                "{\"name\": \"u2-renamed\"}").status());
        jdbc.update("DELETE FROM sources WHERE id = ?", sourceId);
    }
}
