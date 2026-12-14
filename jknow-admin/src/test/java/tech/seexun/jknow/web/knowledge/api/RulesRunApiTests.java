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
 * 「立即运行」（POST /kbs/{id}/rules/run）走的是<b>推理物化</b>——业务规则只在那条路上求值
 * （rule_routes.rs:227-246 调的是 reasoning::materialize）。移植时错接到了类型化物化：
 * 那条路只把陈述折算成事实、不读业务规则，于是规则数 / 命中数 / 轮数恒为 0，结论也算不出来，
 * 而响应形状看着一切正常。这里钉住：一个满足前提的实体 + 一条归类规则 → 运行后报出参与
 * 求值的规则与命中、派生行落库、matches 看得到；重跑不重复落；只读身份不能触发。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RulesRunApiTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    private static final String OWNER_EMAIL = "t-rulesrun-" + RUN + "@test.local";
    private static final String VIEWER_EMAIL = "t-rulesrun-v-" + RUN + "@test.local";

    private UUID orgId;
    private UUID ownerId;
    private UUID viewerId;
    private UUID wsId;
    private UUID kbId;
    private UUID well;
    private UUID gasWell;
    private UUID category;

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-t-rulesrun-" + RUN + "')",
                orgId);
        ownerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Rules Owner')", ownerId, orgId, OWNER_EMAIL);
        viewerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Rules Viewer')", viewerId, orgId, VIEWER_EMAIL);
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, ?)", wsId, orgId,
                "ws-t-rulesrun-" + RUN);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'owner')",
                ownerId, wsId);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'viewer')",
                viewerId, wsId);
        kbId = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, ?)",
                kbId, wsId, "kb-t-rulesrun-" + RUN);
        // 写权限只来自本库矩阵（工作区成员身份对开放库只等于只读）
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')",
                kbId, ownerId);

        // 本体：两个类 + 一个属性谓词 + 内建 is_a（形状同 ARuleConcludesATypeTests）
        well = Uuids.nowV7();
        gasWell = Uuids.nowV7();
        for (Object[] row : new Object[][]{{well, "well", "Well"},
                {gasWell, "gas_well", "GasBearingWell"}}) {
            jdbc.update("INSERT INTO entity_types (id, kb_id, key, label) VALUES (?, ?, ?, ?)",
                    row[0], kbId, row[1], row[2]);
        }
        category = Uuids.nowV7();
        for (Object[] row : new Object[][]{{category, "interpretation_category", "解释结论", false},
                {Uuids.nowV7(), "is_a", "is a", true}}) {
            jdbc.update("""
                    INSERT INTO relation_types (id, kb_id, key, label, kind, datatype, builtin)
                     VALUES (?, ?, ?, ?, 'attribute', 'text', ?)
                    """, row[0], kbId, row[1], row[2], row[3]);
        }
        // 一个实体 + 一条满足前提的读数
        jdbc.update(
                "INSERT INTO entities (id, kb_id, type_id, canonical_name) VALUES (?, ?, ?, 'W-1')",
                Uuids.nowV7(), kbId, well);
        jdbc.update("""
                INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_value,
                                    valid_from, valid_from_precision, confidence)
                 VALUES (?, ?, (SELECT id FROM entities WHERE kb_id = ?), ?, ?::jsonb,
                         ?::timestamptz, 'day', 0.9)
                """, Uuids.nowV7(), kbId, kbId, category, "{\"value\": \"气测异常\"}",
                "2023-06-01T00:00:00Z");
    }

    @AfterAll
    void cleanup() {
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?, ?)", OWNER_EMAIL, VIEWER_EMAIL);
    }

    private UUID createRule() throws Exception {
        Resp created = post("/api/v1/kbs/" + kbId + "/rules", ownerId, """
                {"name": "gas-bearing", "subject_type_id": "%s", "conclusion": "typing",
                 "conclude_type_id": "%s",
                 "conditions": [{"group": 0, "predicate_id": "%s", "op": "in",
                                  "operand": ["气测异常", "气测异常后效"], "side": "x"}]}
                """.formatted(well, gasWell, category));
        assertEquals(200, created.status(), created.raw());
        return UUID.fromString(created.body().path("id").asText());
    }

    @Test
    void runReportsTheRuleItsHitsAndLeavesTheConclusionWhereMatchesCanSeeIt() throws Exception {
        UUID rule = createRule();

        Resp run = post("/api/v1/kbs/" + kbId + "/rules/run", ownerId, null);
        assertEquals(200, run.status(), run.raw());
        assertEquals(1, run.body().path("rules").asInt(-1), "参与求值的业务规则\n" + run.raw());
        assertEquals(1, run.body().path("hits").asInt(-1), "读数满足合取，命中一次\n" + run.raw());
        assertEquals(1, run.body().path("inserted").asInt(-1), "结论落库\n" + run.raw());
        assertEquals(0, run.body().path("invalidated").asInt(-1));
        assertTrue(run.body().path("capped").isNumber(), "capped 是「没展开完的对数」，不是布尔");
        assertEquals(0, run.body().path("capped").asInt(-1));
        assertTrue(run.body().path("rounds").asInt(0) >= 1, "跑过至少一轮\n" + run.raw());
        assertTrue(!run.body().path("rounds_capped").asBoolean(true));

        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM derived_facts WHERE kb_id = ? AND attribute_rule_id = ?",
                Integer.class, kbId, rule), "派生行指回它的规则");

        Resp matches = get("/api/v1/kbs/" + kbId + "/rules/" + rule + "/matches", ownerId);
        assertEquals(200, matches.status(), matches.raw());
        assertEquals(1, matches.body().path("total").asInt(-1), matches.raw());
        assertEquals("W-1", matches.body().path("matches").path(0).path("entity").asText());

        // 重跑：同一条结论不再插，命中照旧报
        Resp again = post("/api/v1/kbs/" + kbId + "/rules/run", ownerId, null);
        assertEquals(0, again.body().path("inserted").asInt(-1), again.raw());
        assertEquals(1, again.body().path("hits").asInt(-1), again.raw());
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM derived_facts WHERE kb_id = ? AND attribute_rule_id = ?",
                Integer.class, kbId, rule), "库里还是一行");
    }

    @Test
    void aViewerCannotRun() throws Exception {
        // 权限判定排在一切之前：库里有没有规则无关
        Resp run = post("/api/v1/kbs/" + kbId + "/rules/run", viewerId, null);
        assertEquals(403, run.status(), run.raw());
    }
}
