package tech.seexun.jknow.web.knowledge.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tech.seexun.jknow.store.mapper.AlertsMapper;
import tech.seexun.jknow.web.knowledge.events.AppEventBus;

/**
 * 告警保留期清理（逐字对齐旧仓库 crates/utopia-server/src/alerting.rs:10-14
 * RETAIN_DAYS + :176-192 spawn_retention_sweep；删除语句在
 * {@link AlertsMapper#purgeOlderThan}，alerts.rs:113-119 逐字）。
 *
 * <p>纯原子的代价就在这里：一个坏掉的来源按小时同步，一天写 24 行，不清理这张表会长成
 * 第二个日志文件。30 天够回答「上个月那次是怎么回事」，更久远的事该去翻 audit_events
 * 与日志（alerting.rs:10-14 原注）。
 *
 * <p><b>与原版的有意差异（双打期）</b>：main.rs:211 无条件挂起清理；这里沿用本项目
 * 「写路径归 worker-enabled 实例」的约定（{@code jknow.jobs.worker-enabled} 门控，与
 * JobWorker / SourceSyncScheduler 同一信号）——共享库双打形态下两个实例都清虽然幂等，
 * 删行的消息却会双发，写路径统一归持有队列的那个实例。
 */
@Component
public class AlertRetentionSweep {

    private static final Logger log = LoggerFactory.getLogger(AlertRetentionSweep.class);

    /** alerting.rs:14 RETAIN_DAYS=30。 */
    public static final int RETAIN_DAYS = 30;

    /** alerting.rs:178：每 24 小时一轮。 */
    static final long INTERVAL_MS = 24L * 60 * 60 * 1000;

    private final AlertsMapper alerts;
    private final AppEventBus events;
    private final boolean enabled;

    public AlertRetentionSweep(AlertsMapper alerts, AppEventBus events,
                               @Value("${jknow.jobs.worker-enabled:false}") boolean enabled) {
        this.alerts = alerts;
        this.events = events;
        this.enabled = enabled;
    }

    /**
     * alerting.rs:176-192：首轮立即（tokio interval 的第一个 tick 即刻触发），此后每
     * 24h 一轮（fixedDelay——上一轮没跑完不叠 tick，与 MissedTickBehavior::Skip 同效果）。
     */
    @Scheduled(fixedDelay = INTERVAL_MS, initialDelay = 0)
    public void tick() {
        if (!enabled) {
            return;
        }
        try {
            purgeOnce();
        } catch (Exception e) {
            log.warn("清理过期告警失败: {}", e.getMessage());
        }
    }

    /**
     * 清一轮（alerting.rs:181-189）：删过期的，真删掉了才吭声——info 日志 + 告警事件
     * （角标要刷新，列表短了一截）。返回删掉的行数。包级可见：测试直驱，绕开开关。
     */
    int purgeOnce() {
        int n = alerts.purgeOlderThan(RETAIN_DAYS);
        if (n > 0) {
            log.info("清理过期告警 count={} days={}", n, RETAIN_DAYS);
            events.emitAlert();
        }
        return n;
    }
}
