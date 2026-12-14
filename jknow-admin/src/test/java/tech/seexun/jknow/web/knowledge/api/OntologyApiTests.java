package tech.seexun.jknow.web.knowledge.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.GraphWriteService;

/**
 * ontology HTTP 面重建（P1 任务 8；源 OntologyApiTests+OntologyReadFamilyApiTests 核心
 * 语义合并——MockMvc+LoginUser 重建）：双视图字段集、实例分页钳位、未知类空形、
 * 401/404 面 + 读族（uniqueness/questions/rules 的形状主路径）+ 回归用例的工作台读写
 * （2026-12-14 接上；此前与参照二进制同形落 404）。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OntologyApiTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);

    @Autowired
    private GraphWriteService writes;

    private UUID orgId;
    private UUID adminId;
    private UUID wsId;
    private UUID kbId;
    private UUID orgType;
    private UUID employs;
    private UUID acme;
    private UUID beta;

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-t8-onto-" + RUN + "')", orgId);
        adminId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Onto Api Admin', TRUE)",
                adminId, orgId, "t8-onto-" + RUN + "@test.local");
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, ?)", wsId, orgId,
                "ws-t8-onto-" + RUN);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'owner')",
                adminId, wsId);
        kbId = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, ?)",
                kbId, wsId, "kb-t8-onto-" + RUN);
        // 自播种本体视图数据（库里只有本测试自建的数据）：两个类 + 三实例
        orgType = Uuids.nowV7();
        jdbc.update("INSERT INTO entity_types (id, kb_id, key, label, description) "
                + "VALUES (?, ?, 'organization', 'Organization', 'ORG desc')", orgType, kbId);
        UUID personType = Uuids.nowV7();
        jdbc.update("INSERT INTO entity_types (id, kb_id, key, label) VALUES (?, ?, 'person', 'Person')",
                personType, kbId);
        employs = Uuids.nowV7();
        jdbc.update("INSERT INTO relation_types (id, kb_id, key, label) VALUES (?, ?, 'employs', 'Employs')",
                employs, kbId);
        for (String name : new String[]{"Acme", "Beta", "Gamma"}) {
            UUID id = Uuids.nowV7();
            jdbc.update("INSERT INTO entities (id, kb_id, canonical_name, type_id, created_at) "
                    + "VALUES (?, ?, ?, ?, now())", id, kbId, name, orgType);
            if (name.equals("Acme")) {
                acme = id;
            } else if (name.equals("Beta")) {
                beta = id;
            }
        }
    }

    @AfterAll
    void cleanup() {
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?)", "t8-onto-" + RUN + "@test.local");
    }

    @Test
    void ontologyViewsShapeOnRealData() throws Exception {
        Resp resp = get("/api/v1/kbs/" + kbId + "/ontology", adminId);
        assertEquals(200, resp.status(), resp.raw());
        assertTrue(resp.body().has("entity_types") && resp.body().has("relation_types"), "两视图键");
        assertTrue(resp.body().get("entity_types").size() >= 2, "自播种的类");
        var et = resp.body().get("entity_types").get(0);
        for (String f : new String[]{"id", "key", "label", "color", "shape", "builtin", "parents",
                "primary_parent", "disjoint", "description", "usage"}) {
            assertTrue(et.has(f), "entity_types 字段集含 " + f);
        }
        var rt = resp.body().get("relation_types").get(0);
        for (String f : new String[]{"id", "key", "label", "temporal", "functional",
                "inverse_functional", "is_transitive", "is_symmetric", "is_asymmetric",
                "is_irreflexive", "inverse_of", "sub_property_of", "builtin", "description",
                "kind", "domains", "ranges", "qualifiers", "datatype", "unit", "usage"}) {
            assertTrue(rt.has(f), "relation_types 字段集含 " + f);
        }
        assertTrue(rt.get("usage").asLong() >= 0);
    }

    @Test
    void instancesClampPerPage() throws Exception {
        Resp resp = get("/api/v1/kbs/" + kbId
                + "/ontology/entity-types/" + orgType + "/entities?page=0&per=0", adminId);
        assertEquals(200, resp.status(), resp.raw());
        assertEquals(1, resp.body().get("entities").size(), "per=0 钳到 1");
        var row = resp.body().get("entities").get(0);
        assertTrue(row.has("id") && row.has("name") && row.has("fact_count"), "实例字段集");
        assertEquals(3, resp.body().get("total").asLong(), "自播种的 3 实例");
    }

    @Test
    void unknownTypeInstancesAreEmptyShape() throws Exception {
        Resp resp = get("/api/v1/kbs/" + kbId + "/ontology/entity-types/"
                + UUID.randomUUID() + "/entities?page=0&per=10", adminId);
        assertEquals(200, resp.status());
        assertEquals(0, resp.body().get("entities").size(), "未知类 → 空形不炸");
        assertEquals(0, resp.body().get("total").asLong());
    }

    @Test
    void readFamilyShapesOnFreshKb() throws Exception {
        // uniqueness / questions / rules / imports：新库的空形主路径
        Resp uniqueness = get("/api/v1/kbs/" + kbId + "/ontology/uniqueness", adminId);
        assertEquals(200, uniqueness.status(), uniqueness.raw());
        assertTrue(uniqueness.body().has("candidates"), "uniqueness 响应形（candidates）");
        Resp questions = get("/api/v1/kbs/" + kbId + "/questions", adminId);
        assertEquals(200, questions.status());
        assertTrue(questions.body().isArray() || questions.body().has("questions"), "questions 响应形");
        Resp rules = get("/api/v1/kbs/" + kbId + "/rules", adminId);
        assertEquals(200, rules.status());
        assertTrue(rules.body().isArray() || rules.body().has("rules"), "rules 响应形");
        Resp imports = get("/api/v1/kbs/" + kbId + "/ontology/imports", adminId);
        assertEquals(200, imports.status());
        assertTrue(imports.body().has("imports"), "imports 响应形");
    }

    @Test
    void ontologyWithoutCredentialsIs401() throws Exception {
        assertEquals(401, get("/api/v1/kbs/" + kbId + "/ontology", null).code(), "无凭据拒之门外");
    }

    @Test
    void unknownKbIs404() throws Exception {
        assertEquals(404, get("/api/v1/kbs/" + UUID.randomUUID() + "/ontology", adminId).status());
    }

    /**
     * 回归用例：新库空形 → 工作台留一例（POST）→ 读面字段一个不少；陈述不存在回 404
     * （契约剧本 regressions-create-route-absent 的请求与期望，和参照实例同形）。
     */
    @Test
    void regressionCasesAreAddedAndReadFromTheWorkbench() throws Exception {
        String path = "/api/v1/kbs/" + kbId + "/ontology/regressions";
        Resp fresh = get(path, adminId);
        assertEquals(200, fresh.status(), fresh.raw());
        assertTrue(fresh.body().get("cases").isArray(), "cases 数组");
        assertEquals(0, fresh.body().get("cases").size(), "新库没有用例");

        UUID statement = writes.insertOpenStatement(kbId, acme, "employs", beta, null, null, 1.0f)
                .id();
        Resp added = post(path, adminId, "{\"statement_id\": \"" + statement
                + "\", \"relation_type_id\": \"" + employs + "\", \"direction\": \"forward\"}");
        assertEquals(200, added.status(), added.raw());
        UUID caseId = UUID.fromString(added.body().get("id").asText());

        Resp resp = get(path, adminId);
        assertEquals(200, resp.status(), resp.raw());
        assertEquals(1, resp.body().get("cases").size(), resp.raw());
        var view = resp.body().get("cases").get(0);
        for (String f : new String[]{"id", "kb_id", "statement_id", "expected_property_id",
                "expected_direction", "created_by", "created_at", "origin", "last_checked_at",
                "last_result", "subject_id", "subject_label", "phrase", "object_id",
                "object_label", "object_value", "expected_property_label",
                "expected_property_key", "actual_property_label", "actual_property_key",
                "created_by_label"}) {
            assertTrue(view.has(f), "cases 字段集含 " + f + "：" + resp.raw());
        }
        assertEquals(caseId.toString(), view.get("id").asText());
        assertEquals("Acme", view.get("subject_label").asText(), "活的源标签");
        assertEquals("Beta", view.get("object_label").asText());
        assertEquals("employs", view.get("expected_property_key").asText());
        assertEquals("forward", view.get("expected_direction").asText());
        assertEquals("person", view.get("origin").asText());
        assertEquals("Onto Api Admin", view.get("created_by_label").asText());
        assertTrue(view.get("last_result").isNull(), "没有短语判定就没有结果");
        assertTrue(view.get("actual_property_key").isNull(), "没判过就没有实际属性");

        // 契约剧本里的那条请求：陈述不存在 → 404 {"error":"Not found"}（参照实例因路由缺失也是这个形状）
        Resp missing = post(path, adminId, "{\"statement_id\": \""
                + "00000000-0000-0000-0000-000000000000\", \"relation_type_id\": \""
                + "00000000-0000-0000-0000-000000000000\", \"direction\": \"forward\"}");
        assertEquals(404, missing.status(), missing.raw());
        assertEquals("Not found", missing.body().get("error").asText());
        // 同一例再留一次是幂等的（撞键捡回原例），不是 500
        Resp again = post(path, adminId, "{\"statement_id\": \"" + statement
                + "\", \"relation_type_id\": \"" + employs + "\", \"direction\": \"forward\"}");
        assertEquals(200, again.status(), again.raw());
        assertEquals(caseId.toString(), again.body().get("id").asText());
        // 方向乱写 → 422
        Resp sideways = post(path, adminId, "{\"statement_id\": \"" + statement
                + "\", \"relation_type_id\": \"" + employs + "\", \"direction\": \"sideways\"}");
        assertEquals(422, sideways.status(), sideways.raw());
    }

    @Test
    void regressionsGuardsMatchTheReadFamily() throws Exception {
        assertEquals(401, get("/api/v1/kbs/" + kbId + "/ontology/regressions", null).code(),
                "无凭据拒之门外");
        assertEquals(404, get("/api/v1/kbs/" + UUID.randomUUID() + "/ontology/regressions", adminId)
                .status(), "未知的库");
    }
}
