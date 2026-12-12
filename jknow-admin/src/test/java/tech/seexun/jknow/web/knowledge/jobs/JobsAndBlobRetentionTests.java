package tech.seexun.jknow.web.knowledge.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.DocumentsWriteService;
import tech.seexun.jknow.store.JobsService;
import tech.seexun.jknow.store.mapper.DocumentsWriteMapper;
import tech.seexun.jknow.web.knowledge.api.ApiTestBase;
import tech.seexun.jknow.web.knowledge.ingest.BlobGc;
import tech.seexun.jknow.web.knowledge.ingest.BlobStore;

/**
 * 任务表只增不删的收口（M18）与文件内容回收（13）：随真删文档 / 删来源 / 删库级联清
 * 任务行（payload 只有文本引用，外键级联够不着）；保留期清扫 done 1 天 / failed 7 天
 * （queued 永不清，机制照 AlertRetentionSweep）；BlobGc 按三张引用表（documents 未 purge、
 * document_versions、ontology_imports）判回收，只收「无引用且 mtime 早于 24h」的文件
 * ——墓碑文档的行仍算引用（还能恢复），刚落盘还没提交文档行的上传不动。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JobsAndBlobRetentionTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);

    private UUID orgId;
    private UUID userId;
    private UUID wsId;
    private UUID kbId;
    private Path blobDir;

    @Autowired
    private JobsService jobs;
    @Autowired
    private DocumentsWriteService documentsService;
    @Autowired
    private DocumentsWriteMapper writes;

    @BeforeAll
    void fixture() throws Exception {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-jbr-" + RUN + "')", orgId);
        userId = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, 'Jbr User', TRUE)", userId, orgId,
                "jbr-" + RUN + "@test.local");
        wsId = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, 'ws-jbr-" + RUN + "')",
                wsId, orgId);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'owner')",
                userId, wsId);
        kbId = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, 'kb-jbr-"
                + RUN + "')", kbId, wsId);
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')",
                kbId, userId);
        blobDir = Files.createTempDirectory("jbr-blobs-");
    }

    @AfterAll
    void cleanup() {
        jdbc.update("DELETE FROM jobs WHERE payload->>'kb_id' IN "
                + "(SELECT id::text FROM knowledge_bases WHERE workspace_id = ?)", wsId);
        jdbc.update("DELETE FROM workspaces WHERE id = ?", wsId);
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        jdbc.update("CALL jknow_test_user_cleanup(?)", "jbr-" + RUN + "@test.local");
    }

    private void insertJob(String kind, String payload, String status, String age) {
        jdbc.update("INSERT INTO jobs (kind, payload, status, updated_at) "
                        + "VALUES (?, ?::jsonb, ?, now() - interval '" + age + "')",
                kind, payload, status);
    }

    private boolean jobExists(String payloadFragment) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM jobs WHERE payload::text LIKE ?",
                Long.class, "%" + payloadFragment + "%");
        return n != null && n > 0;
    }

    /** 整份 payload 的在不在（jsonb 文本渲染带空格，LIKE 对整份 payload 不可靠——用包含）。 */
    private boolean jobContains(String payloadJson) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM jobs WHERE payload @> ?::jsonb",
                Long.class, payloadJson);
        return n != null && n > 0;
    }

    // ---- 保留期清扫：done 1 天、failed 7 天 ----

    @Test
    void retentionSweepPurgesAgedDoneAndFailedJobs() {
        UUID gone = UUID.randomUUID();
        String keepFailedPayload = "{\"kb_id\":\"" + UUID.randomUUID() + "\"}";
        String keepDonePayload = "{\"kb_id\":\"" + UUID.randomUUID() + "\"}";
        String keepQueuedPayload = "{\"kb_id\":\"" + UUID.randomUUID() + "\"}";
        insertJob("govern", "{\"kb_id\":\"" + gone + "\"}", "done", "2 days");
        insertJob("govern", "{\"kb_id\":\"" + UUID.randomUUID() + "\"}", "failed", "8 days");
        insertJob("govern", keepFailedPayload, "failed", "2 days");
        insertJob("govern", keepDonePayload, "done", "2 hours");
        insertJob("govern", keepQueuedPayload, "queued", "9 days");
        try {
            int purged = new JobRetentionSweep(jobs, true).purgeOnce();
            assertTrue(purged >= 2, "至少清掉 done 2 天与 failed 8 天那两条");
            assertFalse(jobExists(gone.toString()), "done 超 1 天该清掉");
            assertTrue(jobContains(keepFailedPayload), "failed 2 天还在保留期内");
            assertTrue(jobContains(keepDonePayload), "done 2 小时还在保留期内");
            assertTrue(jobContains(keepQueuedPayload), "queued 永不清");
        } finally {
            jdbc.update("DELETE FROM jobs WHERE payload @> ?::jsonb OR payload @> ?::jsonb "
                            + "OR payload @> ?::jsonb OR payload @> ?::jsonb",
                    "{\"kb_id\":\"" + gone + "\"}", keepFailedPayload, keepDonePayload,
                    keepQueuedPayload);
        }
    }

    // ---- 随删除级联：删来源 / 删库 / 真删文档 ----

    @Test
    void deletingSourceRemovesItsJobs() throws Exception {
        UUID source = Uuids.nowV7();
        jdbc.update("INSERT INTO sources (id, kb_id, kind, name) VALUES (?, ?, 'url', 'jbr-src-"
                + RUN + "')", source, kbId);
        insertJob("sync_source", "{\"source_id\":\"" + source + "\"}", "failed", "3 days");
        try {
            assertEquals(200, delete("/api/v1/kbs/" + kbId + "/sources/" + source, userId).status());
            assertFalse(jobExists(source.toString()), "来源删了，它的任务行该跟着删");
        } finally {
            jdbc.update("DELETE FROM jobs WHERE payload->>'source_id' = ?::text", source.toString());
        }
    }

    @Test
    void deletingKbRemovesJobsReferencingItAnyWay() throws Exception {
        UUID kb = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, 'kb-jbr-del-"
                + RUN + "')", kb, wsId);
        UUID source = Uuids.nowV7();
        jdbc.update("INSERT INTO sources (id, kb_id, kind, name) VALUES (?, ?, 'rss', 'jbr-kbdel-"
                + RUN + "')", source, kb);
        UUID doc = Uuids.nowV7();
        jdbc.update("INSERT INTO documents (id, kb_id, filename, sha256, size_bytes, status) "
                + "VALUES (?, ?, ?, ?, 1, 'ready')", doc, kb, "d.txt", "jbr-" + UUID.randomUUID());
        insertJob("govern", "{\"kb_id\":\"" + kb + "\"}", "failed", "3 days");
        insertJob("sync_source", "{\"source_id\":\"" + source + "\"}", "failed", "3 days");
        insertJob("process_document", "{\"document_id\":\"" + doc + "\"}", "failed", "3 days");
        try {
            assertEquals(200, delete("/api/v1/kbs/" + kb, userId).status());
            assertFalse(jobExists("jbr-kbdel-" + RUN), "库删了：kb_id 直引的任务该删");
            assertFalse(jobExists(source.toString()), "库删了：顺着来源解到的任务该删");
            assertFalse(jobExists(doc.toString()), "库删了：顺着文档解到的任务该删");
        } finally {
            jdbc.update("DELETE FROM jobs WHERE payload::text IN (?, ?, ?)",
                    "{\"kb_id\":\"" + kb + "\"}", "{\"source_id\":\"" + source + "\"}",
                    "{\"document_id\":\"" + doc + "\"}");
        }
    }

    @Test
    void purgingDocumentRemovesItsJobs() {
        UUID doc = Uuids.nowV7();
        jdbc.update("INSERT INTO documents (id, kb_id, filename, sha256, size_bytes, status, "
                + "deleted_at) VALUES (?, ?, ?, ?, 1, 'ready', now())",
                doc, kbId, "jbr-purge.txt", "jbr-purge-" + UUID.randomUUID());
        insertJob("process_document", "{\"document_id\":\"" + doc + "\"}", "failed", "1 day");
        try {
            assertTrue(jobExists(doc.toString()), "fixture 就位");
            documentsService.purge(kbId, doc);
            assertFalse(jobExists(doc.toString()), "真删（purge）文档后任务行该跟着删");
        } finally {
            jdbc.update("DELETE FROM jobs WHERE payload->>'document_id' = ?::text", doc.toString());
        }
    }

    // ---- 13：BlobGc 的引用全集与 24h 宽限 ----

    /** 64 位十六进制指纹（2 位前缀 + 随机 uuid 补零——内容寻址文件名只当字符串用）。 */
    private static String sha(String prefix) {
        String uuid = UUID.randomUUID().toString().replace("-", "");
        return (prefix + uuid + "0".repeat(64)).substring(0, 64);
    }

    @Test
    void blobGcCollectsOnlyUnreferencedAndAgedFiles() throws Exception {
        BlobStore store = new BlobStore("", blobDir.toString());
        String shaDoc = sha("aa");
        String shaVersion = sha("bb");
        String shaOnto = sha("cc");
        String shaOrphan = sha("dd");
        String shaFresh = sha("ee");
        for (String sha : new String[] {shaDoc, shaVersion, shaOnto, shaOrphan}) {
            store.put(sha, new byte[] {1});
            // 置成 25 小时前——过宽限
            Files.setLastModifiedTime(blobDir.resolve("files").resolve(sha),
                    FileTime.from(Instant.now().minus(java.time.Duration.ofHours(25))));
        }
        store.put(shaFresh, new byte[] {1}); // 刚落盘：宽限期内（进行中上传的那一半）
        UUID doc = Uuids.nowV7();
        jdbc.update("INSERT INTO documents (id, kb_id, filename, sha256, size_bytes, status) "
                + "VALUES (?, ?, ?, ?, 1, 'ready')", doc, kbId, "jbr-gc.txt", shaDoc);
        jdbc.update("INSERT INTO document_versions (id, document_id, version, sha256) "
                + "VALUES (?, ?, 1, ?)", Uuids.nowV7(), doc, shaVersion);
        jdbc.update("INSERT INTO ontology_imports (id, kb_id, sha256, filename, format, byte_size) "
                + "VALUES (?, ?, ?, 'onto.ttl', 'turtle', 1)", Uuids.nowV7(), kbId, shaOnto);
        try {
            BlobGc gc = new BlobGc(store, writes, true);
            assertEquals(1, gc.sweepOnce(), "只收无引用且过宽限的那一份");
            assertTrue(store.exists(shaDoc), "documents 行（墓碑也一样）算引用");
            assertTrue(store.exists(shaVersion), "document_versions 行算引用");
            assertTrue(store.exists(shaOnto), "ontology_imports 行算引用");
            assertTrue(store.exists(shaFresh), "刚落盘的无引用文件在宽限期内不动");
            assertFalse(store.exists(shaOrphan), "无引用且过宽限的收走");

            // 墓碑变真删（purge 落 purged_at）之后，同一口径把它放手
            jdbc.update("UPDATE documents SET deleted_at = now(), purged_at = now() WHERE id = ?",
                    doc);
            assertEquals(1, gc.sweepOnce(), "第二轮收走被 purge 释放的那一份");
            assertFalse(store.exists(shaDoc), "purge 过的文档行不再算引用");
        } finally {
            jdbc.update("DELETE FROM document_versions WHERE document_id = ?", doc);
            jdbc.update("DELETE FROM ontology_imports WHERE sha256 = ?", shaOnto);
            jdbc.update("DELETE FROM documents WHERE id = ?", doc);
        }
    }
}
