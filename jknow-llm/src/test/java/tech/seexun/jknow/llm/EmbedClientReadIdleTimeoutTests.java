package tech.seexun.jknow.llm;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tech.seexun.jknow.llm.ChatClient.LlmError;

/**
 * EmbedClient 的读空闲超时（与 ChatClient 正文路径同一只钟、同一套分类）：原版 embed
 * 就是同一个 LlmClient——lib.rs:530-540 with_timeouts 的 read_timeout 也盖着它
 * （lib.rs:1071 起的 embed：send、错误体 response_failure、成功体 resp.json() 三处
 * 读取全在 read_timeout 之下，读超时归 Unreachable）。JDK 的 {@code ofString} 句柄在
 * send 里等正文读完才返回——正文停住就永久阻塞，与流式路径是同一个洞。
 *
 * <p>假端点用本地 {@link HttpServer} 起（不访问外网）；读超时经包级构造注入成 500ms。
 * 钉两条：正文发一半停住 → 读超时量级内失败且分类一致（UNREACHABLE +
 * {@link HttpTimeoutException}，transientHit 认不出=不重试，isUnreachable 认得出=照常
 * 告警）；慢但活着 → 成功拿到向量。看门狗泄漏面在 {@link
 * ChatClientReadIdleTimeoutTests}（同一只调度器与计数）。
 */
class EmbedClientReadIdleTimeoutTests {

    /** 注入的读空闲超时：500ms——所有用例在它的一两倍时长里见分晓。 */
    private static final Duration READ_IDLE = Duration.ofMillis(500);

    /** 外层保险：看门狗真失效时用例在这里失败，而不是把整个跑测挂死。 */
    private static final Duration GUARD = Duration.ofSeconds(15);

    private final List<HttpServer> servers = new ArrayList<>();
    private final List<StallAfterBytes> stalledHandlers = new ArrayList<>();

    @AfterEach
    void stopServers() {
        for (StallAfterBytes h : stalledHandlers) {
            h.release();
        }
        stalledHandlers.clear();
        for (HttpServer s : servers) {
            s.stop(0);
        }
        servers.clear();
    }

    /** 头已发、正文发一半停住 → 读超时量级内失败，分类与流式路径完全一致。 */
    @Test
    void aStreamThatStallsMidBodyFailsAtReadIdleTimeoutAndIsNotRetriable() throws Exception {
        EmbedClient client = client(startServer(stall(200, List.of(
                "{\"data\":[{\"index\":0,\"embedding\":[0.1,"
                        .getBytes(StandardCharsets.UTF_8)))));
        long startedAt = System.nanoTime();
        Throwable failure = assertTimeoutPreemptively(GUARD, () ->
                capture(() -> client.embed(List.of("a"))));
        long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000;

        assertReadTimeoutShape(failure);
        assertTrue(elapsedMs >= READ_IDLE.multipliedBy(8).dividedBy(10).toMillis(),
                "读超时之前就返回了：" + elapsedMs + "ms");
        assertTrue(elapsedMs < 5_000, "看门狗没开火：" + elapsedMs + "ms");
    }

    /** 慢但活着：块间隔（200ms）< 读超时（500ms）、总时长 > 读超时 → 成功拿到向量。 */
    @Test
    void aSlowButAliveBodyCompletesEvenWhenItsTotalTimeExceedsTheReadTimeout()
            throws Exception {
        String json = "{\"data\":[{\"index\":0,\"embedding\":[0.1,0.2,0.3]}]}";
        List<byte[]> chunks = List.of(
                json.substring(0, 24).getBytes(StandardCharsets.UTF_8),
                json.substring(24, 48).getBytes(StandardCharsets.UTF_8),
                json.substring(48).getBytes(StandardCharsets.UTF_8));
        EmbedClient client = client(startServer(
                new CompleteStream(chunks, Duration.ofMillis(200))));
        long startedAt = System.nanoTime();

        List<float[]> vectors = assertTimeoutPreemptively(GUARD, () ->
                client.embed(List.of("a")));
        long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000;

        assertEquals(1, vectors.size());
        assertArrayEquals(new float[]{0.1f, 0.2f, 0.3f}, vectors.get(0), 1e-6f);
        assertTrue(elapsedMs > READ_IDLE.toMillis(),
                "总时长应当超过读超时才对得起「慢但活着」：" + elapsedMs + "ms");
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

    private static EmbedClient client(String baseUrl) {
        return new EmbedClient(baseUrl, null, "test-model", READ_IDLE);
    }

    /** 每台测试服务器登记进收尾清单；URL 只指向本机回环，不访问外网。 */
    private String startServer(HttpHandler handler) throws IOException {
        HttpServer server = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/embeddings", handler);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "fake-embed-endpoint");
            t.setDaemon(true);
            return t;
        }));
        server.start();
        servers.add(server);
        if (handler instanceof StallAfterBytes s) {
            stalledHandlers.add(s);
        }
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static StallAfterBytes stall(int code, List<byte[]> chunks) {
        return new StallAfterBytes(code, chunks);
    }

    /** 头 + 逐块写完即关（EOF 档）：给「慢但活着」用。 */
    private static final class CompleteStream implements HttpHandler {

        private final List<byte[]> chunks;
        private final Duration gap;

        CompleteStream(List<byte[]> chunks, Duration gap) {
            this.chunks = chunks;
            this.gap = gap;
        }

        @Override
        public void handle(HttpExchange ex) throws IOException {
            ex.getResponseHeaders().set("Content-Type", "application/json");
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
     * 看门狗要杀的正是它。
     */
    private static final class StallAfterBytes implements HttpHandler {

        private final int code;
        private final List<byte[]> chunks;
        private final CountDownLatch park = new CountDownLatch(1);

        StallAfterBytes(int code, List<byte[]> chunks) {
            this.code = code;
            this.chunks = chunks;
        }

        @Override
        public void handle(HttpExchange ex) throws IOException {
            ex.getResponseHeaders().set("Content-Type", "application/json");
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
