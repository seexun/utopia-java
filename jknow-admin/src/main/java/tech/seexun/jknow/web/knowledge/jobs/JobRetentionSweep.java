package tech.seexun.jknow.web.knowledge.jobs;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tech.seexun.jknow.store.JobsService;

/**
 * 任务保留期清扫（M18：jobs 表从部署起只增不删——698 行里多半是 done 的历史，失败面板
 * 上挂着早已无关的旧失败）。机制照 {@link tech.seexun.jknow.web.knowledge.llm.AlertRetentionSweep}
 * 同一份：@Scheduled 每 24h 一轮、首轮即跑、worker-enabled 门控、删除语句在
 * {@link JobsService#purgeFinishedOlderThan}。保留期：done 1 天（答「刚才那次成了吗」
 * 足够，更久该看台账）；failed 7 天（失败值得看一星期，再久的失败重排也无益）。
 * queued/running 永不清——那是活人的队列。
 */
@Component
public class JobRetentionSweep {

    private static final Logger log = LoggerFactory.getLogger(JobRetentionSweep.class);

    /** done 的保留天数。 */
    public static final int DONE_RETAIN_DAYS = 1;

    /** failed 的保留天数。 */
    public static final int FAILED_RETAIN_DAYS = 7;

    /** 与告警清扫同一节奏：每 24 小时一轮。 */
    static final long INTERVAL_MS = 24L * 60 * 60 * 1000;

    private final JobsService jobs;
    private final boolean enabled;

    public JobRetentionSweep(JobsService jobs,
                             @Value("${jknow.jobs.worker-enabled}") boolean enabled) {
        this.jobs = jobs;
        this.enabled = enabled;
    }

    /** 首轮立即，此后每 24h 一轮（fixedDelay——上一轮没跑完不叠 tick）。 */
    @Scheduled(fixedDelay = INTERVAL_MS, initialDelay = 0)
    public void tick() {
        if (!enabled) {
            return;
        }
        try {
            purgeOnce();
        } catch (Exception e) {
            log.warn("清理过期任务失败: {}", e.getMessage());
        }
    }

    /**
     * 清一轮：done 超 1 天、failed 超 7 天的删掉。返回删掉的行数。包级可见：测试直驱，
     * 绕开开关。
     */
    int purgeOnce() {
        int n = jobs.purgeFinishedOlderThan(DONE_RETAIN_DAYS, FAILED_RETAIN_DAYS);
        if (n > 0) {
            log.info("清理过期任务 count={} done_days={} failed_days={}", n,
                    DONE_RETAIN_DAYS, FAILED_RETAIN_DAYS);
        }
        return n;
    }
}
