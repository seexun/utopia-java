package tech.seexun.jknow.web.knowledge.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.RssFullContentService;
import tech.seexun.jknow.store.entity.DocumentRow;
import tech.seexun.jknow.store.entity.RssEntries;
import tech.seexun.jknow.store.mapper.DocumentsWriteMapper;
import tech.seexun.jknow.web.knowledge.ingest.SourceIngestService;
import tech.seexun.jknow.web.knowledge.store.HeartStoreTestBase;

/**
 * RSS 同步链路契约（crates/utopia-server/src/rss_sync_contract_tests.rs:13-232 的
 * rss_sync_large_empty_failed_and_stale_responses 全量移植，8 段断言一条用例串完）：
 * 大 feed 首同步进基线、增量只领新的、坏响应不能激活、空响应激活、抓取进行中换代际、
 * 原生全文条目补全落文档、共享摄入的恢复语义。驱动的是生产路径
 * {@link SyncSourceJob#sync}（HTTP→解析→台账→领取）+ {@link HydrateRssEntryJob}
 * （自带正文的条目不联网）；订阅源用本机回环 HttpServer（feed 是 OPERATOR 档，回环正当）。
 *
 * <p>建库与收尾照 {@code RssFullContentStoreTests}：自建自拆，org 一删级联全清。
 */
class RssSyncContractTests extends HeartStoreTestBase {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    SyncSourceJob syncJob;
    @Autowired
    RssFullContentService rss;
    @Autowired
    HydrateRssEntryJob hydrate;
    @Autowired
    SourceIngestService ingest;
    @Autowired
    tech.seexun.jknow.search.EsChunkIndex esIndex;

    /** documents 读侧（findByExternalKey）——§8 恢复语义断言用。 */
    @Autowired
    DocumentsWriteMapper documentsMapper;
    @Autowired
    tech.seexun.jknow.store.DocumentsWriteService documents;

    /** 回环订阅源（wiremock 的替身）：当前响应体 + 可选响应延迟 + 到达请求数。 */
    private HttpServer server;
    private ExecutorService httpPool;
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<String> body = new AtomicReference<>("");
    private final AtomicLong delayMs = new AtomicLong();
    private ExecutorService syncPool;

    private void startFeed() throws IOException {
        server = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            long delay = delayMs.get();
            if (delay > 0) {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/rss+xml");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        httpPool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "rss-fixture-http");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(httpPool);
        server.start();
    }

    /** 换响应（wiremock 的 reset+remount：请求数归零）。 */
    private void serve(String content) {
        requests.set(0);
        delayMs.set(0);
        body.set(content);
    }

    private String feedUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    @AfterEach
    void stopFeed() {
        if (server != null) {
            server.stop(0);
        }
        if (httpPool != null) {
            httpPool.shutdownNow();
        }
        if (syncPool != null) {
            syncPool.shutdownNow();
        }
    }

    /** rss_sync_contract_tests.rs:8-11 feed(ids)。 */
    private static String feed(int... ids) {
        StringBuilder items = new StringBuilder();
        for (int id : ids) {
            items.append("<item><guid>id-").append(id).append("</guid><title>Entry ")
                    .append(id).append("</title><link>https://example.com/").append(id)
                    .append("</link><description>Summary</description></item>");
        }
        return "<rss version=\"2.0\"><channel><title>Fixture</title>"
                + "<link>https://example.com/</link><description>Fixture</description>"
                + items + "</channel></rss>";
    }

    private record Seed(UUID org, UUID kb, UUID source) {
    }

    private Seed seedSource() {
        UUID org = Uuids.nowV7();
        UUID ws = Uuids.nowV7();
        UUID kb = Uuids.nowV7();
        UUID source = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations(id,name) VALUES (?, 'rss-sync-contract')", org);
        jdbc.update("INSERT INTO workspaces(id,org_id,name) VALUES (?, ?, 'rss-sync-contract')",
                ws, org);
        jdbc.update("INSERT INTO knowledge_bases(id,workspace_id,name) VALUES (?, ?, 'rss-sync-contract')",
                kb, ws);
        jdbc.update("""
                INSERT INTO sources(id,kb_id,kind,name,config)
                 VALUES (?, ?, 'rss', 'fixture',
                 '{"feed_url":"%s","content_mode":"full_new_items"}'::jsonb)
                """.formatted(feedUrl()), source, kb);
        // Rust 测试建源直插 rss_generation=1（rss_full_content.rs:179 建源即开第一代）
        jdbc.update("UPDATE sources SET rss_generation=1 WHERE id = ?", source);
        return new Seed(org, kb, source);
    }

    /** rss_full_content.rs:186-194 enable_source：代际自增、基线清空。 */
    private void enableSource(UUID source) {
        jdbc.update(
                "UPDATE sources SET rss_generation=rss_generation+1, rss_baselined_at=NULL"
                        + " WHERE id = ?", source);
    }

    private void cleanup(Seed f) {
        // 台账任务先清（payload 里只有 source_id 可寻），org 一删级联其余
        jdbc.update("DELETE FROM jobs WHERE payload->>'source_id' = ?", f.source().toString());
        jdbc.update("DELETE FROM organizations WHERE id = ?", f.org());
    }

    /**
     * 8 段契约（rss_sync_contract_tests.rs:14-232 逐步）。断言里 stats.queued_for_content
     * 用 counts().queuedCount() 读——Java 的 sync() 返回 void，同一事实走台账投影，
     * 按当前代际过滤（rss_full_content.rs:534-542 同款）。
     */
    @Test
    void rssSyncLargeEmptyFailedAndStaleResponses() throws Exception {
        startFeed();
        Seed f = seedSource();
        try {
            // ---- 段 1（:48-58）：首次同步 201 条全量进基线，正文零存 ----
            serve(feed(range(0, 201)));
            syncJob.sync(f.source());
            ActivationView a = activation(f.source());
            assertEquals(201, a.baselineCount(), "201 条基线");
            Long bodies = jdbc.queryForObject("""
                    SELECT count(*) FROM rss_full_content_entries WHERE source_id = ?
                     AND (summary <> '' OR embedded_html IS NOT NULL)
                    """, Long.class, f.source());
            assertEquals(0L, bodies, "基线只存身份，正文零存");

            // ---- 段 2（:59-70）：第二次同步（202 条、倒序）只领 1 条新条目 ----
            // （queued_for_content 用 hydrate 任务的增量读：stats 的那个数就是本轮领取入队
            // 的条数；任务行的 status 是瞬态——开发实例的 worker 同库实时认领，查状态
            // 会竞态，查行数不会）
            long jobsBefore = hydrateJobs(f.source());
            serve(feed(reversed(range(0, 202))));
            syncJob.sync(f.source());
            assertEquals(201, rss.counts(f.source()).baselineCount());
            assertEquals(jobsBefore + 1, hydrateJobs(f.source()), "增量只领新的");

            // ---- 段 3（:71-87）：坏响应不能激活，激活态保持 pending ----
            enableSource(f.source());
            serve("not a feed");
            assertThrows(Exception.class, () -> syncJob.sync(f.source()),
                    "not a feed 必须让同步失败");
            assertEquals("pending", activation(f.source()).activationState());
            // 任务 4 口径锁定：来源行上的失败文案 = 消息 + 原因链，无 Java 类名前缀
            String lastError = jdbc.queryForObject(
                    "SELECT last_sync_error FROM sources WHERE id = ?", String.class, f.source());
            assertTrue(lastError.startsWith("Failed to parse feed: "), lastError);
            assertFalse(lastError.contains("java.lang."),
                    "同步历史不该看到异常类名：" + lastError);

            // ---- 段 4（:88-100）：空响应成功激活 pending→active ----
            serve(feed());
            syncJob.sync(f.source());
            assertEquals("active", activation(f.source()).activationState());

            // ---- 段 5（:101-106）：激活后新条目 queued_for_content=1 ----
            long jobsAt5 = hydrateJobs(f.source());
            serve(feed(999));
            syncJob.sync(f.source());
            assertEquals(jobsAt5 + 1, hydrateJobs(f.source()));

            // ---- 段 6（:107-141）：抓取进行中换代际——旧同步失败、代际重置 pending、
            //      baseline=0。等真实请求到达再换代际（:107 注释：not an assumed sleep） ----
            serve(feed(1000));
            delayMs.set(500);
            syncPool = Executors.newSingleThreadExecutor();
            var task = syncPool.submit(() -> {
                syncJob.sync(f.source());
                return null;
            });
            long deadline = System.currentTimeMillis() + 5_000;
            while (requests.get() == 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(5);
            }
            assertTrue(requests.get() > 0, "旧同步已发起抓取");
            enableSource(f.source());
            assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> task.get(15, TimeUnit.SECONDS),
                    "换代际后旧同步的发现必须失败（RSS activation changed before discovery）");
            assertEquals("pending", activation(f.source()).activationState());
            assertEquals(0, activation(f.source()).baselineCount());

            // 空响应重新走基线（:142-147）
            serve(feed());
            syncJob.sync(f.source());

            // ---- 段 7（:149-184）：原生全文条目 hydrate 完成：state=complete、
            //      embedded_html 清空、文档 text/markdown、size>1000、process_document 1 条 ----
            String content = "Detailed reporting examines implementation choices, testing"
                    + " evidence, operational risks, historical context, and specific"
                    + " consequences for engineers maintaining reliable software systems. "
                    .repeat(30);
            String full = "<rss version=\"2.0\""
                    + " xmlns:content=\"http://purl.org/rss/1.0/modules/content/\">"
                    + "<channel><title>Fixture</title><link>https://example.com/</link>"
                    + "<description>Fixture</description>"
                    + "<item><guid>native-full</guid><title>Native article</title>"
                    + "<description>Summary</description>"
                    + "<content:encoded><![CDATA[<article><h1>Native article</h1><p>"
                    + content + "</p></article>]]></content:encoded>"
                    + "</item></channel></rss>";
            serve(full);
            long jobsAt7 = hydrateJobs(f.source());
            syncJob.sync(f.source());
            assertEquals(jobsAt7 + 1, hydrateJobs(f.source()), "queued_for_content=1");
            RssEntries.Entry entry = rss.listCurrentEntries(f.source(), 100).get(0);
            long hydrationJob = entry.hydrationJobId();
            int parked = jdbc.update(
                    "UPDATE jobs SET status='running', attempts=1 WHERE id=? AND status='queued'",
                    hydrationJob);
            if (parked == 0) {
                // 开发实例的 worker 同库实时认领（已知竞态，报告注记）：它做的正是同一件事
                // ——status=running、attempts=1；发布闸保证补全只落一次
                Integer attempts = jdbc.queryForObject(
                        "SELECT attempts FROM jobs WHERE id = ?", Integer.class, hydrationJob);
                assertEquals(1, attempts, "被 worker 抢走的任务也是 attempts=1 running");
            }
            hydrate.hydrateEntry(hydrationJob, f.source(), entry.id());
            RssEntries.Entry completed = rss.getEntry(entry.id());
            assertEquals("complete", completed.state());
            assertNull(completed.embeddedHtml(), "补全后台账正文清空");
            UUID documentId = completed.documentId();
            assertNotNull(documentId);
            Map<String, Object> doc = jdbc.queryForMap(
                    "SELECT mime, size_bytes FROM documents WHERE id = ?", documentId);
            assertEquals("text/markdown", doc.get("mime"));
            assertTrue(((Number) doc.get("size_bytes")).longValue() > 1000);
            Long processing = jdbc.queryForObject(
                    "SELECT count(*) FROM jobs WHERE kind='process_document'"
                            + " AND payload->>'document_id' = ?",
                    Long.class, documentId.toString());
            assertEquals(1L, processing, "恰好一条处理任务");

            // ---- 段 8（:185-226）：共享摄入的恢复语义——删除后再现按 Updated 复活 ----
            // 恢复路径会写检索索引（reindex=先删后加）；Rust 侧 SearchIndex 是测试自开的
            // 本地索引，Java 侧是共享 ES——本库的索引先建上（名字只含本库 id，收尾再删，
            // 不碰别人的）。开发实例的 worker 可能在任何间隙替我们建了（它在跑本测试
            // 入队的 process_document），already-exists 不算错
            try {
                if (!esIndex.exists(f.kb())) {
                    esIndex.create(f.kb());
                }
            } catch (co.elastic.clients.elasticsearch._types.ElasticsearchException e) {
                if (e.status() != 400) {
                    throw e;
                }
            }
            for (String[] spec : new String[][] {{"ordinary-same", "false"},
                    {"ordinary-changed", "true"}}) {
                String key = spec[0];
                boolean changed = Boolean.parseBoolean(spec[1]);
                String original = "Original content for " + key;
                ingest.ingestItem(f.kb(), f.source(), key, "ordinary.md", "text/markdown",
                        original.getBytes(StandardCharsets.UTF_8), null);
                DocumentRow docRow = documentsMapper.findByExternalKey(f.source(), key);
                assertNotNull(docRow, key + " 落了文档");
                documents.delete(f.kb(), docRow.id(), null);
                String fresh = changed ? "Changed content for " + key : original;
                var action = ingest.ingestItem(f.kb(), f.source(), key, "ordinary.md",
                        "text/markdown", fresh.getBytes(StandardCharsets.UTF_8), null);
                assertEquals(SourceIngestService.IngestAction.Updated, action,
                        "删除后的同身份再现是 Updated（恢复语义）");
                DocumentRow restored = documentsMapper.findByExternalKey(f.source(), key);
                assertNotNull(restored);
                assertEquals(docRow.id(), restored.id(), "复活的还是那一篇");
                assertNull(restored.deletedAt());
                assertEquals(shaHex(fresh.getBytes(StandardCharsets.UTF_8)), restored.sha256());
            }
        } finally {
            if (esIndex != null) {
                try {
                    esIndex.delete(f.kb());
                } catch (IOException ignored) {
                    // 索引收尾尽力而为；行级数据由 cleanup 回收
                }
            }
            cleanup(f);
        }
    }

    /**
     * 任务 4 口径的直驱锁定（ingest_sources.rs:129-143）：缺 feed_url 的失败落到
     * sources.last_sync_error / source_sync_runs.error 的只有消息，没有 Java 类名前缀。
     */
    @Test
    void syncFailureTextCarriesTheMessageNotTheJavaClassName() throws IOException {
        startFeed();
        UUID org = Uuids.nowV7();
        UUID ws = Uuids.nowV7();
        UUID kb = Uuids.nowV7();
        UUID source = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations(id,name) VALUES (?, 'rss-sync-failure-text')", org);
        jdbc.update("INSERT INTO workspaces(id,org_id,name) VALUES (?, ?, 'rss-sync-failure-text')",
                ws, org);
        jdbc.update("INSERT INTO knowledge_bases(id,workspace_id,name) VALUES (?, ?, 't')",
                kb, ws);
        // 缺 feed_url（content_mode 缺省 = feed）：第一道检查就失败，不需要网络
        jdbc.update("INSERT INTO sources(id,kb_id,kind,name,config) VALUES (?, ?, 'rss', 't',"
                + " '{}'::jsonb)", source, kb);
        Seed f = new Seed(org, kb, source);
        try {
            var ex = assertThrows(IllegalStateException.class, () -> syncJob.sync(source));
            assertEquals("rss source is missing config.feed_url", ex.getMessage());
            String err = jdbc.queryForObject(
                    "SELECT last_sync_error FROM sources WHERE id = ?", String.class, source);
            assertEquals("rss source is missing config.feed_url", err,
                    "来源状态条看到的就是那句话，不带 java.lang. 前缀");
            String runError = jdbc.queryForObject(
                    "SELECT error FROM source_sync_runs WHERE source_id = ?"
                            + " ORDER BY started_at DESC LIMIT 1", String.class, source);
            assertEquals("rss source is missing config.feed_url", runError);
        } finally {
            cleanup(f);
        }
    }

    // ---- 小工具 ----

    /** 本源已入队的补全任务数（领取入队的事实，行的 status 是与开发实例竞态的瞬态）。 */
    private long hydrateJobs(UUID source) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM jobs WHERE kind='hydrate_rss_entry'"
                        + " AND payload->>'source_id' = ?",
                Long.class, source.toString());
    }

    /** 激活断言的窄视图（baselineCount + activationState），读不到行时先报缺。 */
    private record ActivationView(int baselineCount, String activationState) {
    }

    private ActivationView activation(UUID source) {
        var row = rss.getActivation(source);
        assertNotNull(row, "激活行必在（建源即开第一代）");
        return new ActivationView(row.baselineCount(), row.activationState());
    }

    private static int[] range(int from, int to) {
        int[] ids = new int[to - from];
        for (int i = from; i < to; i++) {
            ids[i - from] = i;
        }
        return ids;
    }

    private static int[] reversed(int[] ids) {
        int[] out = new int[ids.length];
        for (int i = 0; i < ids.length; i++) {
            out[i] = ids[ids.length - 1 - i];
        }
        return out;
    }

    private static String shaHex(byte[] bytes) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
