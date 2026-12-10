package tech.seexun.jknow.web.knowledge.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.GraphWriteService;
import tech.seexun.jknow.store.OntologyRegressionsService;
import tech.seexun.jknow.store.OntologyRegressionsService.NewCase;
import tech.seexun.jknow.store.PhraseBindingsService;
import tech.seexun.jknow.store.mapper.OntologyRegressionsMapper.Case;
import tech.seexun.jknow.store.mapper.PhraseBindingsMapper.PhraseSignature;

/**
 * 移植自 tests/store/ontology_regressions.rs（committed_decisions_report_matches_and_human_bindings）
 * ——人的例子比较现有对齐账本：提交了的判定按它说的报（passed），人绑定的行报
 * human_bound（护住≠机器独立答对）。
 */
class OntologyRegressionsTests extends HeartStoreTestBase {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    OntologyRegressionsService regressions;
    @Autowired
    PhraseBindingsService phraseBindings;
    @Autowired
    GraphWriteService writes;

    @Test
    void committedDecisionsReportMatchesAndHumanBindings() {
        UUID org = Uuids.nowV7();
        UUID workspace = Uuids.nowV7();
        UUID kb = Uuids.nowV7();
        UUID actor = Uuids.nowV7();
        UUID subject = Uuids.nowV7();
        UUID object = Uuids.nowV7();
        UUID property = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations(id,name) VALUES (?, 'regression-cases')", org);
        try {
            jdbc.update("INSERT INTO workspaces(id,org_id,name) VALUES (?, ?, 'regression-cases')",
                    workspace, org);
            jdbc.update("INSERT INTO knowledge_bases(id,workspace_id,name) VALUES (?, ?, 'regression-cases')",
                    kb, workspace);
            jdbc.update("""
                    CALL jknow_test_user(?, ?, ?, 'Reviewer')
                    """, actor, org, actor + "@example.test");
            for (Object[] row : new Object[][]{{subject, "A"}, {object, "B"}}) {
                jdbc.update("INSERT INTO entities(id,kb_id,canonical_name) VALUES (?, ?, ?)",
                        row[0], kb, row[1]);
            }
            jdbc.update("INSERT INTO relation_types(id,kb_id,key,label) VALUES (?, ?, 'acquired', 'acquired')",
                    property, kb);
            UUID statementId = writes.insertOpenStatement(kb, subject, "acquired", object, null,
                    null, 1.0f).id();
            UUID caseId = regressions.add(kb, new NewCase(statementId, property, "forward", actor,
                    "person"));
            PhraseSignature signature = phraseBindings.signatures(kb).get(0);
            for (Object[] row : new Object[][]{{"forward", "agent", true, false},
                    {"reverse", "agent", false, false}, {"reverse", "person", true, true}}) {
                phraseBindings.decide(kb, signature, new PhraseBindingsService.Decision(
                        property, (String) row[0], "bound",
                        JsonNodeFactory.instance.nullNode(), (String) row[1], null, null, false));
                Case c = regressions.get(kb, caseId);
                assertNotNull(c);
                var report = c.lastResult();
                assertEquals(row[2], report.get("passed").asBoolean());
                assertEquals(row[3], report.get("human_bound").asBoolean());
                assertEquals(row[0], report.get("actual_direction").asText());
                assertNotNull(c.lastCheckedAt());
            }
        } finally {
            jdbc.update("DELETE FROM organizations WHERE id = ?", org);
        }
    }
}
