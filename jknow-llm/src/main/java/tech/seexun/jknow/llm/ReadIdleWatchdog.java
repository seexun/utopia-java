package tech.seexun.jknow.llm;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 一次调用的读空闲看门狗——lib.rs:452-464/540 {@code read_timeout} 的真移植：
 * reqwest 的 read_timeout 生效到正文的每一次读，JDK HttpClient 没有这个原语，这里
 * 以「调度器上一只闹钟 + 关流逼停阻塞中的 read」补齐。闹钟醒来量「现在 − 最后一次
 * 读到字节」：沉默满 {@code readTimeout} 就关掉响应流，阻塞中的 {@code read()} 于是
 * 抛 IOException 脱身，调用侧再按读超时成型（{@link #bodyReadFailure}）；还有字节在
 * 来就把闹钟往后挪。流一直活着就永远点不着——量的<b>是沉默不是总时长</b>。
 *
 * <p><b>ChatClient 与 EmbedClient 共用这一套</b>（同一个 builder 的 read_timeout 对位，
 * 不分家）：调度器 {@link #READ_WATCHDOG} 是全类共享的单线程（daemon：不挡 JVM 退场），
 * 一次调用在它上面只挂一个任务，次数与并发调用数无关——不每次起线程。热路径（每次
 * 读到字节）只有 {@link #touch()} 的一次 volatile 写，量级是「刷新一个时间戳」；闹钟
 * 每轮沉默期最多醒一次，与字节数无关。生命周期由调用侧的 finally 收口
 * （{@link #close()}）：正常结束、异常、开火三条路都只发生一次收口（{@code settled}
 * 的 CAS），任务要么被取消要么已跑完，不滞留调度器。
 *
 * <p>并发安全：所有状态要么 final 要么 volatile，一只看门狗只属于一次调用，多线程
 * 各用各的（与共享 {@code http} 客户端同理）。{@code readTimeout} 由调用方给定——
 * 两个客户端的可注入构造都已把 null/非正值归一到缺省口径。
 */
final class ReadIdleWatchdog implements AutoCloseable {

    /**
     * 读空闲看门狗共用的单线程调度器（daemon：不挡 JVM 退场）。一次调用在它上面只挂
     * 一个任务，次数与并发调用数无关——不每次起线程。
     */
    private static final ScheduledExecutorService READ_WATCHDOG =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "jknow-llm-read-watchdog");
                t.setDaemon(true);
                return t;
            });

    /** 还挂着没收口的看门狗数（已开火或已取消都算收口）：只给测试断言泄漏用。 */
    private static final AtomicInteger LIVE_WATCHDOGS = new AtomicInteger();

    /** 测试观测面：并发/连续调用全部结束后应回到 0。 */
    static int liveWatchdogs() {
        return LIVE_WATCHDOGS.get();
    }

    private final java.io.InputStream source;
    private final Duration timeout;
    private final long timeoutNanos;
    private volatile long lastByteAt;
    private volatile ScheduledFuture<?> scheduled;
    /** 开火标记：只由 {@link #fire()} 置位——close() 不能碰它，否则 catch 里分不出。 */
    private volatile boolean fired;
    /** 收口（开火或取消）只发生一次，配 {@link #LIVE_WATCHDOGS} 的加减对齐。 */
    private final AtomicBoolean settled = new AtomicBoolean();

    ReadIdleWatchdog(java.io.InputStream source, Duration readTimeout) {
        this.source = source;
        this.timeout = readTimeout;
        this.timeoutNanos = readTimeout.toNanos();
    }

    ReadIdleWatchdog start() {
        lastByteAt = System.nanoTime();
        LIVE_WATCHDOGS.incrementAndGet();
        scheduled = READ_WATCHDOG.schedule(this::check, timeoutNanos, TimeUnit.NANOSECONDS);
        return this;
    }

    /** 每次读到字节后调一次。 */
    void touch() {
        lastByteAt = System.nanoTime();
    }

    /**
     * 给源流套一层「读到就刷新」的皮：读循环本体（逐字符的 SSE 组帧、{@code
     * readAllBytes}）一概不改，byte 级每次读到就摸一下钟。StreamDecoder 按块向皮
     * 要字节，热路径一次字符读摊不到一次 touch。
     */
    java.io.InputStream touching(java.io.InputStream in) {
        return new java.io.FilterInputStream(in) {
            @Override
            public int read() throws IOException {
                int c = super.read();
                if (c != -1) {
                    touch();
                }
                return c;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                int n = super.read(b, off, len);
                if (n > 0) {
                    touch();
                }
                return n;
            }
        };
    }

    /** 闹钟醒：沉默已满就开火，否则挪到下一只（沉默还差的时长）。 */
    private void check() {
        long silence = System.nanoTime() - lastByteAt;
        if (silence >= timeoutNanos) {
            fire();
            return;
        }
        scheduled = READ_WATCHDOG.schedule(this::check, timeoutNanos - silence,
                TimeUnit.NANOSECONDS);
    }

    private void fire() {
        fired = true;
        if (settled.compareAndSet(false, true)) {
            LIVE_WATCHDOGS.decrementAndGet();
        }
        try {
            // 关流就是杀请求：阻塞中的 read 抛 IOException 脱身（HttpInputStream
            // 的 close 会把挂在队列上的读放出来）。读早完了的场合关了也无害。
            source.close();
        } catch (IOException ignored) {
            // 关流自身失败不碍事：调用线程要么已读完，要么很快自己报 IO 错
        }
    }

    /** 开火了吗——开了就按读超时成型，而不是普通传输错误。 */
    boolean fired() {
        return fired;
    }

    /**
     * 正文读取失败的统一成型：看门狗开过火就按<b>读超时</b>归档——主类 UNREACHABLE
     * （lib.rs:119-121 is_unreachable 的 is_timeout() 不过滤：告警照发），cause 挂一条
     * 非连接档的 {@link java.net.http.HttpTimeoutException}（lib.rs:163 transient 的
     * {@code !u.0.is_timeout()} 过滤：{@code ChatClient.transientHit} 据此把它滤出
     * 重试）。文案与 send 档的「gave no usable answer」同款。普通 IO 错维持原样。
     */
    ChatClient.LlmError bodyReadFailure(int status, IOException e) {
        if (fired()) {
            java.net.http.HttpTimeoutException timeout = new java.net.http.HttpTimeoutException(
                    "no bytes for " + this.timeout.toSeconds() + "s (read idle timeout)");
            timeout.initCause(e);
            ChatClient.LlmError err = new ChatClient.LlmError(
                    ChatClient.LlmError.Kind.UNREACHABLE, status, null,
                    "LLM endpoint gave no usable answer: " + timeout);
            err.initCause(timeout);
            return err;
        }
        ChatClient.LlmError err = new ChatClient.LlmError(
                ChatClient.LlmError.Kind.UNREACHABLE, status, null,
                "LLM endpoint gave no usable answer: " + e);
        err.initCause(e);
        return err;
    }

    @Override
    public void close() {
        ScheduledFuture<?> f = scheduled;
        if (f != null) {
            // false：任务若已在跑就让它跑完——它顶多把已关/将关的流再关一遍
            f.cancel(false);
        }
        if (settled.compareAndSet(false, true)) {
            LIVE_WATCHDOGS.decrementAndGet();
        }
    }
}
