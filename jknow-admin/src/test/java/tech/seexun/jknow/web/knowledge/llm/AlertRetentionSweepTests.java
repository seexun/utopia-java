package tech.seexun.jknow.web.knowledge.llm;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.web.knowledge.store.HeartStoreTestBase;

/**
 * A29（alerting.rs:14 + :176-192 + alerts.rs:113-119 的移植）：30 天保留期清理。
 * 边界锁定在语句本身——31 天前该删、29 天前该留（created_at &lt; now()-30d 严格不等）。
 */
class AlertRetentionSweepTests extends HeartStoreTestBase {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AlertRetentionSweep sweep;

    private UUID insertAlertAgedDays(int days) {
        UUID id = Uuids.nowV7();
        jdbc.update("""
                INSERT INTO alerts (id, kb_id, severity, kind, min_role, subject_type,
                 subject_id, detail, created_at)
                 VALUES (?, NULL, 'warning', 'llm.rate_limited', 'admin', 'system',
                 NULL, '{"job":"retention-fixture"}'::jsonb, now() - make_interval(days => ?))
                """, id, days);
        return id;
    }

    private boolean alertExists(UUID id) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM alerts WHERE id = ?", Integer.class,
                id);
        return n != null && n > 0;
    }

    /** 31 天前的告警清掉，29 天前的留下。 */
    @Test
    void sweepPurgesAlertsOlderThanThirtyDays() {
        UUID old = insertAlertAgedDays(31);
        UUID recent = insertAlertAgedDays(29);
        try {
            assertTrue(alertExists(old), "fixture 就位");
            assertTrue(alertExists(recent));
            int purged = sweep.purgeOnce();
            assertTrue(purged >= 1, "至少删掉了 31 天前那条（同库可能有别的过期行）");
            assertFalse(alertExists(old), "31 天前的告警该被清掉");
            assertTrue(alertExists(recent), "29 天前的还在保留期内");
        } finally {
            jdbc.update("DELETE FROM alerts WHERE id IN (?, ?)", old, recent);
        }
    }
}
