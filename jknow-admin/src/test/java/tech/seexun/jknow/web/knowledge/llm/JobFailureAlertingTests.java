package tech.seexun.jknow.web.knowledge.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import tech.seexun.jknow.common.jobs.JobFailures;
import tech.seexun.jknow.llm.ChatClient;
import tech.seexun.jknow.store.entity.Job;
import tech.seexun.jknow.web.knowledge.events.AppEventBus;
import tech.seexun.jknow.web.knowledge.store.HeartStoreTestBase;
import tech.seexun.jknow.web.knowledge.jobs.JobWorker;

/**
 * A28 接线（main.rs:197-205 + alerting.rs:25-57 的移植）：任务失败 → hopeless 判定 →
 * Terminal 标记 → observe_job_failure 三分类。原版断言在 alerting.rs 内联测试
 * （分类纯函数）+ extraction_open_out_of_credit_tests.rs（欠费端到端）——这里补的是
 * worker 侧的接线契约：终态（次数用完或挂了 Terminal）才报、报的是系统级一行、
 * 写完发告警事件；未到终次的重试失败不报（报了等于把重试的意义抵消掉）。
 */
class JobFailureAlertingTests extends HeartStoreTestBase {

    /** 记录 emitAlert 的旁听 bus（告警事件没有查询面，只能挂在发送口上）。 */
    static class RecordingBus extends AppEventBus {
        final List<String> alerts = new CopyOnWriteArrayList<>();

        RecordingBus(ObjectMapper mapper) {
            super(mapper);
        }

        @Override
        public void emitAlert() {
            alerts.add("alert");
            super.emitAlert();
        }
    }

    @TestConfiguration
    static class BusConfig {
        @Bean
        @Primary
        AppEventBus recordingBus(ObjectMapper mapper) {
            return new RecordingBus(mapper);
        }
    }

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AlertingSupport alerting;
    @Autowired
    AppEventBus events;

    @org.junit.jupiter.api.BeforeEach
    void sweepOwnAlerts() {
        // 自建自拆（StoreTestBase 纪律）：本测试的告警行只在两次运行之间清自己的
        jdbc.update("DELETE FROM alerts WHERE kind = 'llm.unreachable'"
                + " AND detail->>'job' = 'extract_document'");
    }

    private static Job job(int attempts, int maxAttempts) {
        return new Job(0, "extract_document",
                JsonNodeFactory.instance.objectNode(), attempts, maxAttempts);
    }

    private static ChatClient.LlmError unreachable() {
        return new ChatClient.LlmError(ChatClient.LlmError.Kind.UNREACHABLE, 0, null,
                "connection refused to 10.255.255.1:443");
    }

    private List<Map<String, Object>> unreachableAlerts() {
        return jdbc.queryForList(
                "SELECT severity, min_role, subject_type, subject_id, kb_id,"
                        + " detail->>'error' AS error FROM alerts WHERE kind = 'llm.unreachable'"
                        + " AND detail->>'job' = 'extract_document'");
    }

    private List<String> recordedAlerts() {
        return ((RecordingBus) events).alerts;
    }

    /** 次数用完的不可达失败：一条 llm.unreachable 系统级告警 + 告警事件。 */
    @Test
    void exhaustedUnreachableFailureRaisesOneSystemLevelAlertAndEmits() {
        int eventsBefore = recordedAlerts().size();
        alerting.observeJobFailure(job(3, 3), unreachable());
        var rows = unreachableAlerts();
        assertEquals(1, rows.size(), "一个任务至多一条告警，不需要任何去重状态");
        var row = rows.get(0);
        assertEquals("error", row.get("severity"), "端点连不上不会自己好，error 不是 warning");
        assertEquals("admin", row.get("min_role"), "端点与配额是整个部署共用的");
        assertEquals("system", row.get("subject_type"));
        assertNull(row.get("subject_id"));
        assertNull(row.get("kb_id"), "哪个库的任务撞上的不重要");
        assertTrue(String.valueOf(row.get("error")).contains("connection refused"),
                "detail.error 存原话：" + row.get("error"));
        assertEquals(eventsBefore + 1, recordedAlerts().size(),
                "写完告警必须发事件（alerting.rs:56）");
    }

    /** 未到终次的失败不报（重试就是为了不惊动人）。 */
    @Test
    void midRetryFailureRaisesNothing() {
        int before = unreachableAlerts().size();
        int eventsBefore = recordedAlerts().size();
        alerting.observeJobFailure(job(1, 3), unreachable());
        assertEquals(before, unreachableAlerts().size(), "中间那几次重试报了就是同一件事发三遍");
        assertEquals(eventsBefore, recordedAlerts().size());
    }

    /** hopeless 判定与队列认的 Terminal 标记同源（runOne 包出来的失败立刻是终态）。 */
    @Test
    void hopelessFailureIsWrappedInTheMarkerTheQueueRecognizes() {
        ChatClient.LlmError credit = new ChatClient.LlmError(
                ChatClient.LlmError.Kind.OUT_OF_CREDIT, 402, null, "insufficient balance");
        Throwable wrapped = JobWorker.markHopelessTerminal(credit);
        assertTrue(JobFailures.isTerminal(wrapped), "欠费包上 TerminalFailure，队列不再退避");
        assertTrue(AlertingSupport.hopeless(wrapped), "包一层不丢分类（判定沿链穿透）");
        assertTrue(String.valueOf(wrapped.getMessage())
                        .contains("will not recover by retrying"),
                "链文本与 Rust {err:#} 同形：" + wrapped.getMessage());
        ChatClient.LlmError limited = new ChatClient.LlmError(
                ChatClient.LlmError.Kind.RATE_LIMITED, 429, null, "slow down");
        assertSame(limited, JobWorker.markHopelessTerminal(limited),
                "限流会自己好，照常退避不挂标记");
    }
}
