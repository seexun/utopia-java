package tech.seexun.jknow.web.knowledge.store;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.ExportStore;
import tech.seexun.jknow.store.ResolutionService;

/**
 * 合并之后不许再有任何行指着被并方（与原系统的偏离）：派生事实的主宾、限定词里的实体值同样
 * 改挂存活方。原系统的合并只搬断言事实，这两处仍指着被并方，而导出对「同库但不在导出集」的
 * 行整份拒导——合并过一个带派生事实的实体，这个库就再也导不出来。以前只有人工合并会踩到；
 * RDF 导入按 owl:sameAs 自动合并之后，带传递 / 对称 / 逆关系的本体一导就走得到。
 */
class AMergeLeavesNothingPointingAtTheMergedEntityTests extends HeartStoreTestBase {

    @Autowired
    ResolutionService resolution;

    @Autowired
    DataSource dataSource;

    @Test
    void derived_facts_and_qualifier_entities_move_too_so_the_export_stays_open() throws Exception {
        UUID org = Uuids.nowV7();
        UUID workspace = Uuids.nowV7();
        UUID kb = Uuids.nowV7();
        UUID merged = Uuids.nowV7();
        UUID survivor = Uuids.nowV7();
        UUID other = Uuids.nowV7();
        UUID rel = Uuids.nowV7();
        UUID attr = Uuids.nowV7();
        UUID rule = Uuids.nowV7();
        UUID fact = Uuids.nowV7();
        UUID derivedSubject = Uuids.nowV7();
        UUID derivedObject = Uuids.nowV7();

        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'merge-pointers-test')", org);
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, 'merge-pointers-test')",
                workspace, org);
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, 'merge-pointers-test')",
                kb, workspace);
        for (Object[] e : new Object[][]{{merged, "gone"}, {survivor, "stays"}, {other, "other"}}) {
            jdbc.update("INSERT INTO entities (id, kb_id, canonical_name) VALUES (?, ?, ?)",
                    e[0], kb, e[1]);
        }
        jdbc.update("INSERT INTO relation_types (id, kb_id, key, label) VALUES (?, ?, 'knows', 'knows')",
                rel, kb);
        jdbc.update("INSERT INTO relation_types (id, kb_id, key, label, kind) "
                + "VALUES (?, ?, 'via', 'via', 'relation')", attr, kb);
        jdbc.update("INSERT INTO rules (id, kb_id, predicate_id, kind) "
                + "VALUES (?, ?, ?, 'transitive')", rule, kb, rel);
        // 一条留在 other 身上的事实，它的限定词指着将被合并的那个；两条派生各有一头指着它
        jdbc.update("INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_id, confidence) "
                + "VALUES (?, ?, ?, ?, ?, 0.9)", fact, kb, other, rel, survivor);
        jdbc.update("INSERT INTO fact_qualifiers (fact_id, qualifier_type_id, entity_id) "
                + "VALUES (?, ?, ?)", fact, attr, merged);
        jdbc.update("INSERT INTO derived_facts (id, kb_id, subject_id, predicate_id, object_id, rule_id) "
                + "VALUES (?, ?, ?, ?, ?, ?)", derivedSubject, kb, merged, rel, other, rule);
        jdbc.update("INSERT INTO derived_facts (id, kb_id, subject_id, predicate_id, object_id, rule_id) "
                + "VALUES (?, ?, ?, ?, ?, ?)", derivedObject, kb, other, rel, merged, rule);
        try {
            // 合并之前：这些行指着活着的实体，导出放行
            assertExportOpen(kb);

            UUID mergeId = resolution.mergeEntities(kb, merged, survivor, null, "test");

            // 合并之后：两头都改挂到了存活方，没有一行再指着被并方
            assertEquals(survivor, jdbc.queryForObject(
                    "SELECT subject_id FROM derived_facts WHERE id = ?", UUID.class, derivedSubject));
            assertEquals(survivor, jdbc.queryForObject(
                    "SELECT object_id FROM derived_facts WHERE id = ?", UUID.class, derivedObject));
            assertEquals(survivor, jdbc.queryForObject(
                    "SELECT entity_id FROM fact_qualifiers WHERE fact_id = ? AND qualifier_type_id = ?",
                    UUID.class, fact, attr));
            assertExportOpen(kb);

            // 对照：真有一行指着已合并的实体，导出照旧整份拒导（那一道预检没有放松）
            jdbc.update("UPDATE derived_facts SET object_id = ? WHERE id = ?", merged, derivedObject);
            try (Connection tx = dataSource.getConnection()) {
                tx.setAutoCommit(false);
                AppException refused = assertThrows(AppException.class,
                        () -> ExportStore.derivedPage(tx, kb, null));
                assertEquals("unexported_target", refused.code().orElse(null),
                        String.valueOf(refused.detail()));
                tx.rollback();
            }
            jdbc.update("UPDATE derived_facts SET object_id = ? WHERE id = ?", survivor, derivedObject);

            // 撤销合并：被并方复活；派生与限定词的实体值不搬回（派生由下一轮推理重算）
            resolution.revertMerge(kb, mergeId);
            assertEquals(0L, jdbc.queryForObject(
                    "SELECT count(*) FROM entities WHERE id = ? AND merged_into IS NOT NULL",
                    Long.class, merged));
            assertEquals(survivor, jdbc.queryForObject(
                    "SELECT entity_id FROM fact_qualifiers WHERE fact_id = ? AND qualifier_type_id = ?",
                    UUID.class, fact, attr));
            assertExportOpen(kb);
        } finally {
            jdbc.update("DELETE FROM knowledge_bases WHERE id = ?", kb);
            jdbc.update("DELETE FROM organizations WHERE id = ?", org);
        }
    }

    /** 导出的三道预检（出处体检、事实页、派生页）都不抛。 */
    private void assertExportOpen(UUID kb) throws Exception {
        try (Connection tx = dataSource.getConnection()) {
            tx.setAutoCommit(false);
            assertDoesNotThrow(() -> ExportStore.provenanceIntegrity(tx, kb));
            assertDoesNotThrow(() -> ExportStore.factsPage(tx, kb, null));
            assertDoesNotThrow(() -> ExportStore.derivedPage(tx, kb, null));
            tx.rollback();
        }
    }
}
