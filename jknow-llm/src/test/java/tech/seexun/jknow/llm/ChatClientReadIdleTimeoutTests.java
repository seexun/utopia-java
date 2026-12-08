package tech.seexun.jknow.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tech.seexun.jknow.llm.ChatClient.ChatMessage;
import tech.seexun.jknow.llm.ChatClient.LlmError;
import tech.seexun.jknow.llm.ChatClient.Reply;

/**
 * 读空闲超时（lib.rs:452-464/540 READ_TIMEOUT 的真移植）逐条断言——对等移植原版
 * lib.rs:2720 附近「read_timeout 没生效」的测试意图：<b>端点沉默时客户端自己要在读超时
 * 量级内死掉</b>，而不是永远挂着（生产实测：流式响应中途停住后 6 个任务线程在线程池里
 * WAITING 于 {@code reader.read()} 最久 17 分钟，抽取名额被永久占住）。
 *
 * <p>假端点用本地 {@link HttpServer} 起（不访问外网）；读超时经包级构造注入成 500ms，
 * 跑完整套 1-2 秒量级。场景：
 *
 * <ul>
 *   <li>头已发、发了几帧后停住 → 读超时失败，分类=读超时（UNREACHABLE + 链上有非连接档
 *       {@link HttpTimeoutException}，{@link ChatClient#transientHit} 认不出=不重试，
 *       {@link ChatClient#isUnreachable} 认得出=告警照发）；
 *   <li>头已发、正文一个字节都不发 → 同上；
 *   <li><b>慢但活着</b>的流（帧间隔 &lt; 读超时、总时长 &gt; 读超时）→ 成功拿到完整回答
 *       ——量的是沉默不是总时长；
 *   <li>流式工具调用路径（chatToolsStream / chatStreamRaw）停流 → 同第一条；
 *   <li>非流式 chatTools 正文停住/慢但活着 → 同上（正文与流式同一只钟）；
 *   <li>503 错误体发一半停住 → 同第一条（read_timeout 盖到每一次正文读）。
 * </ul>
 *
 * <p>另钉两条不许被这次修复带坏的既有语义：干净断流（EOF 无 [DONE]）仍按 INTERRUPTED
 * 抛、且在可重试之列；看门狗不泄漏——并发/连续调用全部结束后调度器里没有残留任务、
 * 调度器本身只有那一个线程（{@link ChatClient#liveWatchdogs()} 是可观测面）。
 */
class ChatClientReadIdleTimeoutTests {

    /** 注入的读空闲超时：500ms——所有用例在它的一两倍时长里见分晓。 */
    private static final Duration READ_IDLE = Duration.ofMillis(500);

    /** 外层保险：看门狗真失效时用例在这里失败，而不是把整个跑测挂死。 */
    private static final Duration GUARD = Duration.ofSeconds(15);

    private final List<HttpServer> servers = new ArrayList<>();
    private final List<StallAfterFrames> stalledHandlers = new ArrayList<>();

    @AfterEach
    void stopServers() {
        for (StallAfterFrames h : stalledHandlers) {
            h.release();
        }
        stalledHandlers.clear();
        for (HttpServer s : servers) {
            s.stop(0);
        }
        servers.clear();
    }

    // ---- 场景一：头已发、发了几帧后停住 --------------------------------------

    /** 看门狗开火 → read 脱身 → UNREACHABLE + 链上有非连接档 HttpTimeoutException。 */
    @Test
    void aStreamThatStallsMidwayFailsAtReadIdleTimeoutAndIsNotRetriable() throws Exception {
        ChatClient client = client(startServer(
                stall(200, List.of(contentFrame("Hello "), contentFrame("world")))));
        long startedAt = System.nanoTime();
        Throwable failure = assertTimeoutPreemptively(GUARD, () ->
                capture(() -> client.chatAtStreaming(List.of(ChatMessage.user("hi")), null)));
        long elapsedMs = elapsedMs(startedAt);

        assertReadTimeoutShape(failure);
        assertTimingFitsReadIdle(elapsedMs);
    }

    /**
     * 头已发、正文一个字节都不发——原版 lib.rs:2720 附近测试的对等意图：沉默的端点不该
     * 被当成成功，客户端必须自己掐掉。
     */
    @Test
    void headersWithNoBodyAtAllFailsAtReadIdleTimeout() throws Exception {
        ChatClient client = client(startServer(stall(200, List.of())));
        long startedAt = System.nanoTime();
        Throwable failure = assertTimeoutPreemptively(GUARD, () ->
                capture(() -> client.chatAtStreaming(List.of(ChatMessage.user("hi")), null)));
        long elapsedMs = elapsedMs(startedAt);

        assertReadTimeoutShape(failure);
        assertTimingFitsReadIdle(elapsedMs);
    }

    // ---- 场景二：慢但活着 -----------------------------------------------------

    /**
     * 帧间隔（200ms）小于读超时（500ms）、总时长（约 1.6s）大于读超时：必须<b>成功</b>
     * 拿到完整回答——量的是沉默不是总时长（lib.rs:452-464 的核心注释）。
     */
    @Test
    void aSlowButAliveStreamSurvivesEvenWhenItsTotalTimeExceedsTheReadTimeout()
            throws Exception {
        List<byte[]> chunks = new ArrayList<>();
        StringBuilder expected = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            String piece = "piece" + i + " ";
            expected.append(piece);
            chunks.add(contentFrame(piece));
        }
        chunks.add(stopFrame());
        chunks.add(doneFrame());
        ChatClient client = client(startServer(
                new CompleteStream(chunks, Duration.ofMillis(200))));
        long startedAt = System.nanoTime();
        Reply reply = assertTimeoutPreemptively(GUARD, () ->
                client.chatAtStreaming(List.of(ChatMessage.user("hi")), null));
        long elapsedMs = elapsedMs(startedAt);

        assertEquals(expected.toString(), reply.text());
        assertEquals("stop", reply.finishReason());
        assertTrue(elapsedMs > READ_IDLE.toMillis(),
                "总时长应当超过读超时才对得起「慢但活着」：" + elapsedMs + "ms");
        assertTrue(elapsedMs < 5_000, elapsedMs + "ms");
    }

    // ---- 场景三：流式工具调用路径 ---------------------------------------------

    @Test
    void chatToolsStreamStallingMidwayFailsAtReadIdleTimeout() throws Exception {
        ChatClient client = client(startServer(stall(200, List.of(toolCallFrame()))));
        long startedAt = System.nanoTime();
        Throwable failure = assertTimeoutPreemptively(GUARD, () ->
                capture(() -> client.chatToolsStream(jsonUserTurn("search it"), null, null, null)));
        long elapsedMs = elapsedMs(startedAt);

        assertReadTimeoutShape(failure);
        assertTimingFitsReadIdle(elapsedMs);
    }

    @Test
    void chatStreamRawStallingMidwayFailsAtReadIdleTimeout() throws Exception {
        ChatClient client = client(startServer(stall(200, List.of(contentFrame("half")))));
        long startedAt = System.nanoTime();
        Throwable failure = assertTimeoutPreemptively(GUARD, () ->
                capture(() -> client.chatStreamRaw(jsonUserTurn("hi"), null)));
        long elapsedMs = elapsedMs(startedAt);

        assertReadTimeoutShape(failure);
        assertTimingFitsReadIdle(elapsedMs);
    }

    // ---- 场景四：错误体也是正文读 ----------------------------------------------

    /**
     * 503 的头发了、错误体发一半停住：lib.rs 的 read_timeout 盖到每一次正文读——
     * {@code resp.text().await.map_err(Unreachable)} 同款，按读超时归 UNREACHABLE，
     * 不是 UNAVAILABLE（那会进退避重试，而一个总在沉默的端点不会因为多等变好）。
     */
    @Test
    void aStalledErrorBodyFailsAtReadIdleTimeoutToo() throws Exception {
        ChatClient client = client(startServer(stall(503, List.of(
                "{\"error\":{\"message\":\"upstream died".getBytes(StandardCharsets.UTF_8)))));
        long startedAt = System.nanoTime();
        Throwable failure = assertTimeoutPreemptively(GUARD, () ->
                capture(() -> client.chatAtStreaming(List.of(ChatMessage.user("hi")), null)));
        long elapsedMs = elapsedMs(startedAt);

        assertReadTimeoutShape(failure);
        assertTimingFitsReadIdle(elapsedMs);
    }

    // ---- 非流式 chatTools：正文与流式同一只钟 -----------------------------------

    /** 头已发、正文发一半停住：ofString 的 send 要等正文读完，看门狗必须放人。 */
    @Test
    void chatToolsStallingMidBodyFailsAtReadIdleTimeout() throws Exception {
        ChatClient client = client(startServer(stall(200, List.of(
                "{\"choices\":[{\"message\":{\"content\":\"hal"
                        .getBytes(StandardCharsets.UTF_8)))));
        long startedAt = System.nanoTime();
        Throwable failure = assertTimeoutPreemptively(GUARD, () ->
                capture(() -> client.chatTools(jsonUserTurn("hi"), null)));
        long elapsedMs = elapsedMs(startedAt);

        assertReadTimeoutShape(failure);
        assertTimingFitsReadIdle(elapsedMs);
    }

    /**
     * 非流式正文也是「慢但活着」：块间隔（200ms）小于读超时（500ms）、总时长大于读超时
     * ——必须成功拿到完整回答，量的是沉默不是总时长。
     */
    @Test
    void chatToolsSlowButAliveBodyCompletesEvenWhenTotalExceedsTheReadTimeout()
            throws Exception {
        String json = "{\"choices\":[{\"message\":{\"content\":\"slow answer\"},"
                + "\"finish_reason\":\"stop\"}]}";
        List<byte[]> chunks = List.of(
                json.substring(0, 28).getBytes(StandardCharsets.UTF_8),
                json.substring(28, 56).getBytes(StandardCharsets.UTF_8),
                json.substring(56).getBytes(StandardCharsets.UTF_8));
        ChatClient client = client(startServer(
                new CompleteStream(chunks, Duration.ofMillis(200))));
        long startedAt = System.nanoTime();

        ChatClient.AssistantTurn turn = assertTimeoutPreemptively(GUARD, () ->
                client.chatTools(jsonUserTurn("hi"), null));
        long elapsedMs = elapsedMs(startedAt);

        assertEquals("slow answer", turn.content);
        assertTrue(elapsedMs > READ_IDLE.toMillis(),
                "总时长应当超过读超时才对得起「慢但活着」：" + elapsedMs + "ms");
        assertTrue(elapsedMs < 5_000, elapsedMs + "ms");
    }

    // ---- 不许被带坏的既有语义 ---------------------------------------------------

    /** 干净断流（EOF 无 [DONE]）仍按 INTERRUPTED 抛，且在可重试之列。 */
    @Test
    void aCleanMidStreamCloseStillClassifiesAsInterrupted() throws Exception {
        ChatClient client = client(startServer(new CompleteStream(
                List.of(contentFrame("cut short")), Duration.ZERO)));

        Throwable failure = assertTimeoutPreemptively(GUARD, () ->
                capture(() -> client.chatAtStreaming(List.of(ChatMessage.user("hi")), null)));

        LlmError err = assertInstanceOf(LlmError.class, failure);
        assertEquals(LlmError.Kind.INTERRUPTED, err.kind());
        assertTrue(ChatClient.transientHit(err) != null,
                "INTERRUPTED 在 transient 之列——这次修复不许改它");
    }

    /** 看门狗不泄漏：并发+连续、成功+失败都跑过之后，调度器里没有残留任务。 */
    @Test
    void watchdogsLeaveNothingBehindAfterSequentialAndConcurrentCalls() throws Exception {
        ChatClient successClient = client(startServer(new CompleteStream(
                List.of(contentFrame("ok "), stopFrame(), doneFrame()), Duration.ZERO)));
        ChatClient stallClient = client(startServer(
                stall(200, List.of(contentFrame("hi")))));

        // 连续：两次成功 + 一次停流失败（停流那次要在读超时里死掉）
        successClient.chatAtStreaming(List.of(ChatMessage.user("hi")), null);
        successClient.chatAtStreaming(List.of(ChatMessage.user("hi")), null);
        assertTimeoutPreemptively(GUARD, () ->
                capture(() -> stallClient.chatAtStreaming(
                        List.of(ChatMessage.user("hi")), null)));
        assertEquals(0, ReadIdleWatchdog.liveWatchdogs());

        // 并发：8 线程共用同一个 client（与共享 http 同理），各自 3 次成功 + 1 次停流失败
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Callable<Void>> jobs = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                jobs.add(() -> {
                    for (int c = 0; c < 3; c++) {
                        successClient.chatAtStreaming(List.of(ChatMessage.user("hi")), null);
                    }
                    capture(() -> stallClient.chatToolsStream(
                            jsonUserTurn("hi"), null, null, null));
                    return null;
                });
            }
            for (var f : pool.invokeAll(jobs)) {
                f.get(15, TimeUnit.SECONDS); // 停流那次的读超时异常包在 ExecutionException 里
            }
        } finally {
            pool.shutdownNow();
        }

        // 收口后的残留只可能是调度器还没醒——给它一小段余量，然后断言归零
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (ReadIdleWatchdog.liveWatchdogs() > 0 && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertEquals(0, ReadIdleWatchdog.liveWatchdogs(),
                "看门狗泄漏：调用全部结束后调度器里还挂着任务");
        long watchdogThreads = Thread.getAllStackTraces().keySet().stream()
                .filter(t -> "jknow-llm-read-watchdog".equals(t.getName()))
                .count();
        assertEquals(1, watchdogThreads,
                "看门狗调度器应是且只是一个共享线程，不随调用数增长");
    }

    // ---- 断言与夹具 ------------------------------------------------------------

    /** 读超时形态：UNREACHABLE 主类、isUnreachable 认、transientHit 不认、链上有超时。 */
    private static void assertReadTimeoutShape(Throwable t) {
        LlmError err = assertInstanceOf(LlmError.class, t);
        assertEquals(LlmError.Kind.UNREACHABLE, err.kind(),
                "读超时归 Unreachable（lib.rs is_timeout() 对 Unreachable 不过滤）");
        assertTrue(ChatClient.isUnreachable(err), "告警面：读超时要按 llm.unreachable 报");
        assertNull(ChatClient.transientHit(err),
                "重试面：读超时必须被 transient 的 is_timeout 过滤滤掉——总在超时的调用不会因为多等变好");
        boolean hasPlainTimeout = false;
        for (Throwable c = t; c != null; c = c.getCause() == c ? null : c.getCause()) {
            if (c instanceof HttpTimeoutException
                    && !(c instanceof HttpConnectTimeoutException)) {
                hasPlainTimeout = true;
            }
        }
        assertTrue(hasPlainTimeout, "异常链上要有非连接档的 HttpTimeoutException（读超时标记）");
    }

    /** 返回时机要落在读超时的量级里：早于它是没等够沉默期，晚于它是看门狗没开火。 */
    private static void assertTimingFitsReadIdle(long elapsedMs) {
        assertTrue(elapsedMs >= READ_IDLE.multipliedBy(8).dividedBy(10).toMillis(),
                "读超时之前就返回了：" + elapsedMs + "ms");
        assertTrue(elapsedMs < 5_000,
                "远超读超时才返回——看门狗没开火（这次修复修的就是它）：" + elapsedMs + "ms");
    }

    private static Throwable capture(BlockingCall call) {
        try {
            call.run();
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    private interface BlockingCall {
        void run() throws Exception;
    }

    private static long elapsedMs(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

    private static ChatClient client(String baseUrl) {
        return new ChatClient(baseUrl, null, "test-model", null, READ_IDLE);
    }

    private static List<JsonNode> jsonUserTurn(String text) {
        ObjectNode m = JsonNodeFactory.instance.objectNode();
        m.put("role", "user");
        m.put("content", text);
        return List.of(m);
    }

    /** 每台测试服务器登记进收尾清单；URL 只指向本机回环，不访问外网。 */
    private String startServer(HttpHandler handler) throws IOException {
        HttpServer server = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/chat/completions", handler);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "fake-llm-endpoint");
            t.setDaemon(true);
            return t;
        }));
        server.start();
        servers.add(server);
        if (handler instanceof StallAfterFrames s) {
            stalledHandlers.add(s);
        }
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static StallAfterFrames stall(int code, List<byte[]> chunks) {
        return new StallAfterFrames(code, chunks);
    }

    private static byte[] sseFrame(String data) {
        return ("data: " + data + "\n\n").getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] contentFrame(String text) {
        return sseFrame("{\"choices\":[{\"index\":0,\"delta\":{\"content\":\""
                + text + "\"}}]}");
    }

    private static byte[] stopFrame() {
        return sseFrame("{\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}],"
                + "\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":7}}");
    }

    private static byte[] doneFrame() {
        return sseFrame("[DONE]");
    }

    private static byte[] toolCallFrame() {
        return sseFrame("{\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{\"index\":0,"
                + "\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"search\","
                + "\"arguments\":\"{\\\"q\\\":\"}}]}}]}");
    }

    /** 头 + 逐块写完即关（EOF 档）：给「慢但活着」和「干净断流」用。 */
    private static final class CompleteStream implements HttpHandler {

        private final List<byte[]> chunks;
        private final Duration gap;

        CompleteStream(List<byte[]> chunks, Duration gap) {
            this.chunks = chunks;
            this.gap = gap;
        }

        @Override
        public void handle(HttpExchange ex) throws IOException {
            ex.getResponseHeaders().set("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, 0);
            OutputStream out = ex.getResponseBody();
            try {
                for (byte[] chunk : chunks) {
                    out.write(chunk);
                    out.flush();
                    if (!gap.isZero()) {
                        Thread.sleep(gap.toMillis());
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                ex.close();
            }
        }
    }

    /**
     * 头 + 若干块后<b>永远沉默</b>（连接一直开着，handler 挂在闩上直到用例收尾）——
     * 看门狗要杀的正是它。code=503 时给 JSON 错误体形态。
     */
    private static final class StallAfterFrames implements HttpHandler {

        private final int code;
        private final List<byte[]> chunks;
        private final CountDownLatch park = new CountDownLatch(1);

        StallAfterFrames(int code, List<byte[]> chunks) {
            this.code = code;
            this.chunks = chunks;
        }

        @Override
        public void handle(HttpExchange ex) throws IOException {
            ex.getResponseHeaders().set("Content-Type",
                    code == 200 ? "text/event-stream" : "application/json");
            ex.sendResponseHeaders(code, 0);
            OutputStream out = ex.getResponseBody();
            for (byte[] chunk : chunks) {
                out.write(chunk);
                out.flush();
            }
            try {
                park.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            ex.close();
        }

        void release() {
            park.countDown();
        }
    }
}
