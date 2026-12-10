package tech.seexun.jknow.web.knowledge.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.sql.Connection;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.JobsService;
import tech.seexun.jknow.store.PhraseBindingsService;
import tech.seexun.jknow.store.TypedMaterializeService;
import tech.seexun.jknow.store.TypedMaterializeService.Outcome;
import tech.seexun.jknow.store.mapper.PhraseBindingsMapper.PhraseSignature;

/**
 * 移植自 crates/utopia-store/src/phrase_bindings_delivery_tests.rs（232 行，4 例）+
 * phrase_bindings.rs 内联 mod tests（normalize 1 例）——人的判定与它的重算任务是一次提交
 * （0051）。四件事：判定和 job 一起落库、载荷指着这个库；排队失败时判定也没了；别人握着
 * 物化锁时 {@code try_materialize} 立刻让开而不是等；两次判定各自的 job 不管先后处理，
 * 类型化图都收敛到最后一次判定。
 */
class PhraseBindingsDeliveryTests extends HeartStoreTestBase {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PhraseBindingsService phraseBindings;
    @Autowired
    TypedMaterializeService materialize;
    @Autowired
    JobsService jobs;

    // ---- phrase_bindings.rs:503-509 内联：一个短语不管怎么写都是一个短语 ----

    @Test
    void aPhraseIsOnePhraseHoweverSpacedOrCased() {
        assertEquals("was designed by", PhraseBindingsService.normalize("  Was   Designed By "));
        assertEquals("revenue", PhraseBindingsService.normalize("Revenue"));
        assertEquals("细化解读", PhraseBindingsService.normalize("细化解读"));
        assertEquals("", PhraseBindingsService.normalize("   "));
    }

    record Fx(UUID org, UUID kb, UUID property, PhraseSignature sig) {
    }

    private Fx seed() {
        UUID org = Uuids.nowV7();
        UUID ws = Uuids.nowV7();
        UUID kb = Uuids.nowV7();
        UUID subject = Uuids.nowV7();
        UUID object = Uuids.nowV7();
        UUID property = Uuids.nowV7();
        UUID statement = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations(id,name) VALUES (?, 'phrase-delivery')", org);
        jdbc.update("INSERT INTO workspaces(id,org_id,name) VALUES (?, ?, 'phrase-delivery')", ws, org);
        jdbc.update("INSERT INTO knowledge_bases(id,workspace_id,name) VALUES (?, ?, 'phrase-delivery')",
                kb, ws);
        for (Object[] row : new Object[][]{{subject, "Acme"}, {object, "London"}}) {
            jdbc.update("INSERT INTO entities(id,kb_id,canonical_name) VALUES (?, ?, ?)",
                    row[0], kb, row[1]);
        }
        jdbc.update(
                "INSERT INTO relation_types(id,kb_id,key,label,temporal) VALUES (?, ?, 'based_in', 'based in', 'state')",
                property, kb);
        jdbc.update(
                "INSERT INTO facts(id,kb_id,subject_id,object_id,layer,phrase) VALUES (?, ?, ?, ?, 'open', 'based in')",
                statement, kb, subject, object);
        PhraseSignature sig = phraseBindings.signatures(kb).get(0);
        return new Fx(org, kb, property, sig);
    }

    private void cleanup(Fx f) {
        jdbc.update("DELETE FROM jobs WHERE payload->>'kb_id' = ?", f.kb().toString());
        jdbc.update("DELETE FROM organizations WHERE id = ?", f.org());
    }

    /** 另一条连接抱着 typed_materialize 会话锁（模拟别处正在物化）；用完 rollback 释放。 */
    private Connection lockHolder(UUID kb) throws Exception {
        Connection holder = java.sql.DriverManager.getConnection(DB_URL, DB_USER, DB_PASS);
        holder.setAutoCommit(false);
        try (var ps = holder.prepareStatement(
                "SELECT pg_advisory_lock(hashtext('typed_materialize'), hashtext(?))")) {
            ps.setString(1, kb.toString());
            ps.executeQuery();
        }
        return holder;
    }

    private PhraseBindingsService.Decision bound(UUID property) {
        return new PhraseBindingsService.Decision(property, "forward", "bound",
                JsonNodeFactory.instance.nullNode(), "person", null, null, false);
    }

    private PhraseBindingsService.Decision none() {
        return new PhraseBindingsService.Decision(null, null, "none",
                JsonNodeFactory.instance.nullNode(), "person", null, null, false);
    }

    private List<Object[]> jobsFor(UUID kb) {
        return jdbc.query("SELECT id, kind, status FROM jobs WHERE payload->>'kb_id' = ? ORDER BY id",
                (rs, i) -> new Object[]{rs.getLong(1), rs.getString(2), rs.getString(3)},
                kb.toString());
    }

    @Test
    void aDecisionAndItsJobCommitTogether() throws Exception {
        Fx f = seed();
        try {
            Long id = phraseBindings.decideWithDelivery(f.kb(), f.sig(), bound(f.property()));
            assertNotNull(id, "a person's decision is always written");
            List<Object[]> jobs = jobsFor(f.kb());
            assertEquals(1, jobs.size());
            assertEquals(id, jobs.get(0)[0]);
            assertEquals(PhraseBindingsService.MATERIALIZE_KIND, jobs.get(0)[1]);
            assertEquals("queued", jobs.get(0)[2]);
            var bindings = phraseBindings.bindings(f.kb());
            assertEquals(1, bindings.size());
            assertEquals("bound", bindings.get(0).status());
            // 载荷只带库：job 读当前绑定，不回放这次判定的属性
            JsonNode payload = new com.fasterxml.jackson.databind.ObjectMapper().readTree(
                    jdbc.queryForObject("SELECT payload::text FROM jobs WHERE id = ?",
                            String.class, id));
            assertEquals(f.kb().toString(), payload.get("kb_id").asText());
            assertEquals(1, payload.size(), "载荷只带库");
        } finally {
            cleanup(f);
        }
    }

    @Test
    void anEnqueueFailureTakesTheDecisionWithIt() {
        Fx f = seed();
        try {
            // 预算 0 被 enqueue 拒掉：一次发生在判定写入之后的真实失败
            assertThrows(Exception.class, () -> phraseBindings.decideWithDeliveryBudget(f.kb(),
                    f.sig(), bound(f.property()), 0));
            assertTrue(phraseBindings.bindings(f.kb()).isEmpty());
            assertTrue(jobsFor(f.kb()).isEmpty());
        } finally {
            cleanup(f);
        }
    }

    @Test
    void aBusyProjectionIsDeclinedNotWaitedFor() throws Exception {
        Fx f = seed();
        try {
            phraseBindings.decideWithDelivery(f.kb(), f.sig(), bound(f.property()));
            try (Connection gate = lockHolder(f.kb())) {
                // 另一条连接抱着锁：try 版本立刻回 null，不占第二条连接排队
                long started = System.nanoTime();
                assertNull(materialize.tryMaterialize(f.kb()));
                assertTrue(System.nanoTime() - started < Duration.ofSeconds(1).toNanos());
                gate.rollback();
            }
            Outcome outcome = materialize.tryMaterialize(f.kb());
            assertNotNull(outcome, "lock released");
            assertEquals(1L, outcome.added());
        } finally {
            cleanup(f);
        }
    }

    @Test
    void jobsProcessedInAnyOrderConvergeOnTheLastDecision() throws Exception {
        Fx f = seed();
        try {
            Long first = phraseBindings.decideWithDelivery(f.kb(), f.sig(), bound(f.property()));
            Long second = phraseBindings.decideWithDelivery(f.kb(), f.sig(), none());
            assertTrue(first < second);
            // 两个 job 都排着；先处理后来的，再处理先来的——每次都读当前绑定
            assertEquals(2, jobsFor(f.kb()).size());
            materialize.tryMaterialize(f.kb());
            materialize.tryMaterialize(f.kb());
            assertEquals(0L, materialize.count(f.kb()), "the last decision was none");
            // 反过来：先绑、再解绑、先处理老的
            phraseBindings.decideWithDelivery(f.kb(), f.sig(), bound(f.property()));
            materialize.tryMaterialize(f.kb());
            assertEquals(1L, materialize.count(f.kb()));
        } finally {
            cleanup(f);
        }
    }
}
