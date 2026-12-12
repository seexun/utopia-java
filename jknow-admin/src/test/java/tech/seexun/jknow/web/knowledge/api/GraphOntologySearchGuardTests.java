package tech.seexun.jknow.web.knowledge.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import tech.seexun.jknow.common.uuids.Uuids;

/**
 * 图谱 / 本体 / 检索 / 规则 / 对话的一轮门口守卫（O1/O3/O6/O7/O5/O4/CH5）：
 * 已合并实体的旧 id 读也 404（与 PATCH 同口径）；总览边数不把「类型化陈述」数进来
 * （typed_statement 不是边）；approve 配对缺参 / 坏 UUID / 不存在的类 4xx、重复批准幂等；
 * 删除不存在的类 / 关系 404（不是 409「内置不可删」）；超长检索词 422；
 * PATCH 不存在的问题 / 规则 404；对话带坏 conversation_id 422（不静默开新对话）。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GraphOntologySearchGuardTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    private static final UUID DEAD = UUID.fromString("0190d3e0-0000-7d5a-8000-00000000dead");

    private UUID orgId;
    private UUID userId;
    private UUID wsId;
    private UUID kbId;

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-guo-" + RUN + "')", orgId);
        userId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Guard User', TRUE)", userId, orgId,
                "guo-" + RUN + "@test.local");
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, 'ws-guo-" + RUN + "')",
                wsId, orgId);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'owner')",
                userId, wsId);
        kbId = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, 'kb-guo-"
                + RUN + "')", kbId, wsId);
    }

    @AfterAll
    void cleanup() {
        jdbc.update("DELETE FROM jobs WHERE payload->>'kb_id' IN "
                + "(SELECT id::text FROM knowledge_bases WHERE workspace_id = ?)", wsId);
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?)", "guo-" + RUN + "@test.local");
    }

    private UUID insertEntityType(String key) {
        UUID id = Uuids.nowV7();
        jdbc.update("INSERT INTO entity_types (id, kb_id, key, label) VALUES (?, ?, ?, ?)",
                id, kbId, key, key);
        return id;
    }

    // ---- O1：已合并实体的旧 id，读与改同一口径（404） ----

    @Test
    void mergedEntityOldIdReadsAs404() throws Exception {
        UUID alive = Uuids.nowV7();
        UUID ghost = Uuids.nowV7();
        jdbc.update("INSERT INTO entities (id, kb_id, canonical_name, created_at) "
                + "VALUES (?, ?, ?, now())", alive, kbId, "存活实体");
        jdbc.update("INSERT INTO entities (id, kb_id, canonical_name, created_at) "
                + "VALUES (?, ?, ?, now())", ghost, kbId, "被并实体");
        jdbc.update("INSERT INTO entity_merges (id, kb_id, source_id, target_id, merged_by, "
                + "created_at) VALUES (?, ?, ?, ?, ?, now())",
                Uuids.nowV7(), kbId, ghost, alive, userId);
        try {
            assertEquals(404, get("/api/v1/kbs/" + kbId + "/entities/" + ghost, userId).status(),
                    "合并进别的实体的旧 id：读也当不存在（与 PATCH 同口径，不再 200 空壳）");
            assertEquals(404, patch("/api/v1/kbs/" + kbId + "/entities/" + ghost, userId,
                    "{\"canonical_name\": \"x\"}").status());
            assertEquals(200, get("/api/v1/kbs/" + kbId + "/entities/" + alive, userId).status(),
                    "活实体照常可读");
        } finally {
            jdbc.update("DELETE FROM entity_merges WHERE kb_id = ?", kbId);
        }
    }

    // ---- O6：总览边数不数 typed statement ----

    @Test
    void overviewEdgeCountExcludesTypedStatements() throws Exception {
        UUID type = insertEntityType("company");
        UUID a = Uuids.nowV7();
        UUID b = Uuids.nowV7();
        jdbc.update("INSERT INTO entities (id, kb_id, type_id, canonical_name, created_at) "
                + "VALUES (?, ?, ?, ?, now())", a, kbId, type, "甲");
        jdbc.update("INSERT INTO entities (id, kb_id, type_id, canonical_name, created_at) "
                + "VALUES (?, ?, ?, ?, now())", b, kbId, type, "乙");
        UUID rel = Uuids.nowV7();
        jdbc.update("INSERT INTO relation_types (id, kb_id, key, label) VALUES (?, ?, 'employs', 'Employs')",
                rel, kbId);
        UUID fact = Uuids.nowV7();
        jdbc.update("INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_id, confidence, "
                + "recorded_at) VALUES (?, ?, ?, ?, ?, 1.0, now())", fact, kbId, a, rel, b);
        UUID statement = Uuids.nowV7();
        jdbc.update("INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_id, confidence, "
                + "recorded_at) VALUES (?, ?, ?, ?, ?, 1.0, now())", statement, kbId, a, rel, b);
        // 推陈述落成的「类型化陈述」：不是图上的边
        jdbc.update("INSERT INTO documents (id, kb_id, source_id, filename, mime, sha256, size_bytes, "
                + "status, created_at) VALUES (?, ?, NULL, 's.json', 'application/json', "
                + "'hash-typed', 1, 'ready', now())", Uuids.nowV7(), kbId);
        jdbc.update("INSERT INTO typed_fact_sources (statement_id, fact_id) VALUES (?, ?)",
                statement, fact);
        try {
            // 口径 = 可画出来的边：非 typed statement 的活事实 + 活派生。typed statement
            // 不该被数进来（修复前 total_edges 比画出的边多）
            long expected = jdbc.queryForObject(
                    "SELECT (SELECT count(*) FROM facts f WHERE f.kb_id = ? AND f.invalidated_at IS NULL "
                            + "AND f.object_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM typed_fact_sources s "
                            + "JOIN facts t2 ON t2.id = s.fact_id WHERE s.statement_id = f.id "
                            + "AND t2.invalidated_at IS NULL)) + (SELECT count(*) FROM derived_facts d "
                            + "WHERE d.kb_id = ? AND d.invalidated_at IS NULL AND d.object_id IS NOT NULL)",
                    Long.class, kbId, kbId);
            Resp overview = get("/api/v1/kbs/" + kbId + "/graph/overview", userId);
            assertEquals(200, overview.status(), overview.raw());
            assertEquals(expected, overview.body().path("total_edges").asLong(),
                    "typed statement 不进 total_edges（画出来的边数与总数一致）");
            assertTrue(expected >= 1, "测试造的边还在（1 条普通事实，typed 那条被排除）");
        } finally {
            jdbc.update("DELETE FROM typed_fact_sources WHERE statement_id = ?", statement);
            jdbc.update("DELETE FROM facts WHERE id IN (?, ?)", fact, statement);
            jdbc.update("DELETE FROM entities WHERE id IN (?, ?)", a, b);
            jdbc.update("DELETE FROM relation_types WHERE id = ?", rel);
            jdbc.update("DELETE FROM entity_types WHERE id = ?", type);
        }
    }

    // ---- O6（续）：open 的「派生矛盾」在图上画成一条幽灵边，总数也要数它 ----

    @Test
    void overviewEdgeCountIncludesOpenDerivedContradictions() throws Exception {
        UUID type = insertEntityType("party");
        UUID a = Uuids.nowV7();
        UUID b = Uuids.nowV7();
        jdbc.update("INSERT INTO entities (id, kb_id, type_id, canonical_name, created_at) "
                + "VALUES (?, ?, ?, ?, now())", a, kbId, type, "丙");
        jdbc.update("INSERT INTO entities (id, kb_id, type_id, canonical_name, created_at) "
                + "VALUES (?, ?, ?, ?, now())", b, kbId, type, "丁");
        UUID rel = Uuids.nowV7();
        jdbc.update("INSERT INTO relation_types (id, kb_id, key, label) VALUES (?, ?, 'holds', 'Holds')",
                rel, kbId);
        UUID left = Uuids.nowV7();
        UUID right = Uuids.nowV7();
        jdbc.update("INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_id, confidence, "
                + "recorded_at) VALUES (?, ?, ?, ?, ?, 1.0, now())", left, kbId, a, rel, b);
        jdbc.update("INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_id, confidence, "
                + "recorded_at) VALUES (?, ?, ?, ?, ?, 1.0, now())", right, kbId, b, rel, a);
        UUID violation = Uuids.nowV7();
        jdbc.update("INSERT INTO axiom_violations (id, kb_id, kind, left_fact, right_fact, detail) "
                        + "VALUES (?, ?, 'derived_contradiction', ?, ?, "
                        + "CAST(? AS jsonb))",
                violation, kbId, left, right,
                "{\"subject_id\":\"" + a + "\",\"object_id\":\"" + b + "\",\"predicate\":\"holds\","
                        + "\"rule\":\"asymmetric\",\"valid_from\":null,\"valid_to\":null}");
        try {
            Resp overview = get("/api/v1/kbs/" + kbId + "/graph/overview", userId);
            assertEquals(200, overview.status(), overview.raw());
            boolean drawn = false;
            for (com.fasterxml.jackson.databind.JsonNode edge : overview.body().path("edges")) {
                drawn |= violation.toString().equals(edge.path("id").asText());
            }
            assertTrue(drawn, "open 的派生矛盾应画成一条边");
            assertEquals(overview.body().path("edges").size(),
                    overview.body().path("total_edges").asLong(),
                    "总数与画出来的边数一致（修复前总数比画出的少 1：漏数了派生矛盾）");
        } finally {
            jdbc.update("DELETE FROM axiom_violations WHERE id = ?", violation);
            jdbc.update("DELETE FROM facts WHERE id IN (?, ?)", left, right);
            jdbc.update("DELETE FROM entities WHERE id IN (?, ?)", a, b);
            jdbc.update("DELETE FROM relation_types WHERE id = ?", rel);
            jdbc.update("DELETE FROM entity_types WHERE id = ?", type);
        }
    }

    // ---- O3：approve 的门口 ----

    @Test
    void approveRefinementGuards() throws Exception {
        String url = "/api/v1/kbs/" + kbId + "/ontology/type-resolution/approve";
        // 空 body / 缺键 → 422（不再 500）
        assertEquals(422, post(url, userId, "{}").status());
        // 非 UUID → 422
        Resp bad = post(url, userId,
                "{\"from_type_id\": \"not-a-uuid\", \"to_type_id\": \"also-not\"}");
        assertEquals(422, bad.status(), bad.raw());
        assertEquals("bad_type_id", bad.body().path("code").asText());
        // 不存在的类 → 422 unknown_entity_type（此前 FK 炸 500）
        Resp missing = post(url, userId, "{\"from_type_id\": \"" + DEAD + "\", \"to_type_id\": \""
                + DEAD + "\"}");
        assertEquals(422, missing.status(), missing.raw());
        assertEquals("unknown_entity_type", missing.body().path("code").asText());

        // 合法配对：重复批准幂等（200 两次，不撞唯一约束）
        UUID from = insertEntityType("vehicle");
        UUID to = insertEntityType("car");
        Resp first = post(url, userId, "{\"from_type_id\": \"" + from + "\", \"to_type_id\": \""
                + to + "\"}");
        Resp second = post(url, userId, "{\"from_type_id\": \"" + from + "\", \"to_type_id\": \""
                + to + "\"}");
        assertEquals(200, first.status(), first.raw());
        assertEquals(200, second.status(), second.raw());
    }

    // ---- O7：删除不存在的类 / 关系 404 ----

    @Test
    void deletingMissingTypesIs404() throws Exception {
        assertEquals(404, delete("/api/v1/kbs/" + kbId + "/ontology/entity-types/" + DEAD, userId)
                .status(), "不存在的类是 404，不是 409「内置不可删」");
        assertEquals(404, delete("/api/v1/kbs/" + kbId + "/ontology/relation-types/" + DEAD, userId)
                .status());
    }

    // ---- O5：超长检索词 422 ----

    @Test
    void overlongSearchQueryIs422() throws Exception {
        Resp resp = post("/api/v1/kbs/" + kbId + "/search", userId,
                "{\"q\": \"" + "词".repeat(1500) + "\"}");
        assertEquals(422, resp.status(), resp.raw());
        assertEquals("query_too_long", resp.body().path("code").asText());
    }

    // ---- O4：PATCH 不存在的问题 / 规则 404（store 层 0 行 → NOT_FOUND，测试锁定） ----

    @Test
    void patchingMissingQuestionAndRuleIs404() throws Exception {
        assertEquals(404, patch("/api/v1/kbs/" + kbId + "/questions/" + DEAD, userId,
                "{\"question\": \"x\"}").status());
        assertEquals(404, patch("/api/v1/kbs/" + kbId + "/rules/" + DEAD, userId,
                "{\"enabled\": true}").status());
    }

    // ---- CH5：对话带坏 conversation_id 422（不静默开新对话） ----

    @Test
    void chatRejectsNonUuidConversationId() throws Exception {
        Resp resp = post("/api/v1/kbs/" + kbId + "/chat", userId,
                "{\"message\": \"你好\", \"conversation_id\": \"not-a-uuid\"}");
        assertEquals(422, resp.status(), resp.raw());
        assertTrue(resp.raw().contains("Failed to deserialize"),
                "反序列化拒绝的 422 文本形状：" + resp.raw());
    }
}
