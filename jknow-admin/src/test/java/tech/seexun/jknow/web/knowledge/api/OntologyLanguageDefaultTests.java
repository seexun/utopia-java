package tech.seexun.jknow.web.knowledge.api;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import tech.seexun.jknow.common.uuids.Uuids;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 本体语言的缺省（V0126）：新建库的本体语言取部署设置里的「默认本体语言」；裸插入时列自己的
 * 缺省是中文。两处缺省原来都是英文。已经建好的库不受影响——改缺省不回头改库（V0050 改库级
 * 缺省时的同一条规矩）。真库 + MockMvc；两列的缺省与种子行由 MigrationTests 钉着。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OntologyLanguageDefaultTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    private static final String OWNER_EMAIL = "t-lang-" + RUN + "@test.local";

    private UUID orgId;
    private UUID ownerId;
    private UUID wsId;
    private final List<UUID> kbs = new ArrayList<>();

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-t-lang-" + RUN + "')", orgId);
        ownerId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Language Owner')", ownerId, orgId, OWNER_EMAIL);
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, ?)", wsId, orgId,
                "ws-t-lang-" + RUN);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'owner')",
                ownerId, wsId);
    }

    @AfterAll
    void cleanup() {
        for (UUID kb : kbs) {
            jdbc.update("DELETE FROM jobs WHERE payload->>'kb_id' = ?", kb.toString());
            jdbc.update("DELETE FROM knowledge_bases WHERE id = ?", kb);
        }
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?)", OWNER_EMAIL);
    }

    /** 新库跟着部署设置走：部署管理员选了哪种语言，新库就是哪种——这是改缺省之后仍然成立的事。 */
    @Test
    void aNewKnowledgeBaseTakesTheDeploymentDefault() throws Exception {
        String before = jdbc.queryForObject(
                "SELECT default_ontology_lang FROM deployment_settings", String.class);
        try {
            for (String lang : new String[]{"en", "zh"}) {
                jdbc.update("UPDATE deployment_settings SET default_ontology_lang = ?", lang);
                Resp r = post("/api/v1/workspaces/" + wsId + "/kbs", ownerId,
                        "{\"name\":\"kb-t-lang-" + RUN + "-" + lang + "\"}");
                assertEquals(200, r.status(), r.raw());
                assertEquals(lang, r.body().path("ontology_lang").asText(),
                        "部署设置是 " + lang + " 时新建的库");
                kbs.add(UUID.fromString(r.body().path("id").asText()));
            }
        } finally {
            // 部署设置是全库共用的一行：用完立刻还原，不留给别的用例
            jdbc.update("UPDATE deployment_settings SET default_ontology_lang = ?", before);
        }
    }

    /** 不写这一列的插入（建库以外的路径：测试夹具、脚本）取列缺省——中文。 */
    @Test
    void aKnowledgeBaseInsertedWithoutTheLanguageIsChinese() throws Exception {
        UUID kb = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, ?)",
                kb, wsId, "kb-t-lang-raw-" + RUN);
        kbs.add(kb);
        assertEquals("zh", get("/api/v1/kbs/" + kb, ownerId).body().path("ontology_lang").asText());
    }
}
