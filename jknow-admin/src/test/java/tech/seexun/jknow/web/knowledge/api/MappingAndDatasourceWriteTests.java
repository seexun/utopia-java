package tech.seexun.jknow.web.knowledge.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.secrets.SecretsBox;

/**
 * 口径写面请求体的宽容度（MP4：kind 缺省 metric、三选一之外全可省，缺键 = 没给
 * 而不是 422 missing field；PATCH 只发改动的字段——没给的键保留现值）与数据源
 * 「刷新结构」的门口（MP2/MP3：未挂载 422 source_not_mounted；连接串打不开
 * ——换过钥匙封的——与「读不出结构」同一出口 422 schema_sync_failed，不再 500）。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MappingAndDatasourceWriteTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);

    private UUID orgId;
    private UUID userId;
    private UUID wsId;
    private UUID kbId;
    private UUID mappingId;

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-mapw-" + RUN + "')", orgId);
        userId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Map Writer')", userId, orgId,
                "mapw-" + RUN + "@test.local");
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, 'ws-mapw-" + RUN + "')",
                wsId, orgId);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'owner')",
                userId, wsId);
        kbId = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, 'kb-mapw-"
                + RUN + "')", kbId, wsId);
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')",
                kbId, userId);
        // 一条已确认的口径（后续 PATCH 用）
        UUID concept = UUID.randomUUID();
        jdbc.update("INSERT INTO entities (id, kb_id, canonical_name, created_at) "
                + "VALUES (?, ?, '销量', now())", concept, kbId);
        mappingId = Uuids.nowV7();
        jdbc.update("INSERT INTO concept_mappings (id, kb_id, concept_id, source, table_name, "
                + "expr, sql, unit, summary, derived, status, decided_by, decided_at, written_by) "
                + "VALUES (?, ?, ?, 'dw', 'dw.orders', 'sum(amt)', NULL, '元', '总成交金额', "
                + "FALSE, 'confirmed', ?, now(), ?)", mappingId, kbId, concept, userId, userId);
    }

    @AfterAll
    void cleanup() {
        jdbc.update("DELETE FROM jobs WHERE payload->>'kb_id' IN "
                + "(SELECT id::text FROM knowledge_bases WHERE workspace_id = ?)", wsId);
        jdbc.update("DELETE FROM data_sources WHERE name LIKE 'mapw-ds-%'");
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?)", "mapw-" + RUN + "@test.local");
    }

    // ---- MP4：写面请求体缺键 = 没给 ----

    @Test
    void writeBodiesTolerateMissingKeys() throws Exception {
        // create 缺 source 等可选键 → 走到挂载点单才 422，不是 422 missing field
        // （只给 concept 连名字都不带定义时先撞 empty_mapping——校验顺序在先）
        Resp created = post("/api/v1/kbs/" + kbId + "/mappings", userId,
                "{\"concept\": \"销量\", \"sql\": \"SELECT 1\"}");
        assertEquals(422, created.status(), created.raw());
        assertEquals("source_not_mounted", created.body().path("code").asText());

        // preview 缺 source 但给了 sql（三选一满足）→ 同样走到挂载点单才 422
        Resp preview = post("/api/v1/kbs/" + kbId + "/mappings/preview", userId,
                "{\"sql\": \"SELECT 1\"}");
        assertEquals(422, preview.status(), preview.raw());
        assertEquals("source_not_mounted", preview.body().path("code").asText());
        // preview 三选一全缺 → empty_mapping（业务校验）
        assertEquals("empty_mapping", post("/api/v1/kbs/" + kbId + "/mappings/preview", userId,
                "{}").body().path("code").asText());

        // PATCH 只改 summary：没给的键保留现值
        Resp patched = patch("/api/v1/kbs/" + kbId + "/mappings/" + mappingId, userId,
                "{\"summary\": \"改过的口径\"}");
        assertEquals(200, patched.status(), patched.raw());
        assertEquals("dw.orders", jdbc.queryForObject(
                "SELECT table_name FROM concept_mappings WHERE id = ?", String.class, mappingId),
                "没给的 table_name 保留现值");
        assertEquals("元", jdbc.queryForObject(
                "SELECT unit FROM concept_mappings WHERE id = ?", String.class, mappingId),
                "没给的 unit 保留现值");
        assertEquals("改过的口径", jdbc.queryForObject(
                "SELECT summary FROM concept_mappings WHERE id = ?", String.class, mappingId));
        // 改版先进 revisions（整版快照）
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM concept_mapping_revisions WHERE mapping_id = ?",
                Long.class, mappingId), "改之前那一版先进 revisions");

        // 显式空串 = 清空该键，其余照样保留
        assertEquals(200, patch("/api/v1/kbs/" + kbId + "/mappings/" + mappingId, userId,
                "{\"unit\": \"\"}").status());
        assertNull(jdbc.queryForObject("SELECT unit FROM concept_mappings WHERE id = ?",
                String.class, mappingId), "空串清成 NULL");
        assertEquals("sum(amt)", jdbc.queryForObject(
                "SELECT expr FROM concept_mappings WHERE id = ?", String.class, mappingId));
    }

    // ---- MP2/MP3：sync-schema 的门口 ----

    @Test
    void syncSchemaRejectsUnmountedSource() throws Exception {
        // 不是本库挂载的源（不存在的 id 同样「未挂载」）→ 422 source_not_mounted
        Resp resp = post("/api/v1/kbs/" + kbId + "/data-sources/" + UUID.randomUUID()
                + "/sync-schema", userId, "");
        assertEquals(422, resp.status(), resp.raw());
        assertEquals("source_not_mounted", resp.body().path("code").asText());
    }

    @Test
    void syncSchemaOnUnopenableConnStringIs422Not500() throws Exception {
        // 连接串用「另一把钥匙」封——engineAndConn 打不开，收成 422 schema_sync_failed
        String sealed = SecretsBox.armed(SecretsBox.generateKey())
                .seal("postgres://dw:secret@localhost:5432/dw");
        UUID dsId = Uuids.nowV7();
        jdbc.update("INSERT INTO data_sources (id, name, engine, conn_string) "
                        + "VALUES (?, ?, 'postgres', ?)", dsId, "mapw-ds-" + RUN, sealed);
        jdbc.update("INSERT INTO kb_data_sources (kb_id, data_source_id) VALUES (?, ?)",
                kbId, dsId);
        try {
            Resp resp = post("/api/v1/kbs/" + kbId + "/data-sources/" + dsId + "/sync-schema",
                    userId, "");
            assertEquals(422, resp.status(), resp.raw());
            assertEquals("schema_sync_failed", resp.body().path("code").asText());
            assertTrue(resp.body().path("detail").asText().contains("无法开封"),
                    "detail 带可读原因：" + resp.raw());
            // 告警中心也要听到（挂载路径同一语义：源挂着、结构是旧的）
            assertEquals(1, jdbc.queryForObject(
                    "SELECT count(*) FROM alerts WHERE kb_id = ? AND kind = 'data_source.schema_sync_failed'",
                    Long.class, kbId), "同步失败该报进告警中心");
        } finally {
            jdbc.update("DELETE FROM kb_data_sources WHERE data_source_id = ?", dsId);
            jdbc.update("DELETE FROM alerts WHERE kb_id = ? AND kind = "
                    + "'data_source.schema_sync_failed'", kbId);
            jdbc.update("DELETE FROM data_sources WHERE id = ?", dsId);
        }
    }
}
