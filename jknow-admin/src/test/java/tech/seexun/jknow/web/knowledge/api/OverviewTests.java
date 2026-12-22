package tech.seexun.jknow.web.knowledge.api;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.web.knowledge.import_.RdfImportService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 首页总览（GET /api/v1/overview）：这个人看得到的库合成一份。合计是各库行之和、日序列补 0、
 * 各库按规模排；别人的库不出现。真库 + MockMvc 走完整的面。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OverviewTests extends ApiTestBase {

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    private static final String OWNER_EMAIL = "t-ov-" + RUN + "@test.local";
    private static final String OUTSIDER_EMAIL = "t-ov-o-" + RUN + "@test.local";
    private static final String LONELY_EMAIL = "t-ov-l-" + RUN + "@test.local";

    /** 两个类、一个对象属性、两个实体、一条边。 */
    private static final String FILE = """
            @prefix owl: <http://www.w3.org/2002/07/owl#> .
            @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix ex: <%s> .

            ex:Company a owl:Class ; rdfs:label "Company" .
            ex:Person a owl:Class ; rdfs:label "Person" .
            ex:ceo a owl:ObjectProperty ; rdfs:domain ex:Company ; rdfs:range ex:Person .
            ex:acme a ex:Company ; rdfs:label "Acme" ; ex:ceo ex:kim .
            ex:kim a ex:Person ; rdfs:label "Kim" .
            """;

    @Autowired
    RdfImportService imports;

    private UUID orgId;
    private UUID ownerId;
    private UUID outsiderId;
    private UUID lonelyId;
    private final List<UUID> workspaces = new ArrayList<>();
    private final List<UUID> kbs = new ArrayList<>();
    private UUID kbA;
    private UUID kbB;
    private String nameA;

    @BeforeAll
    void fixture() {
        orgId = Uuids.nowV7();
        jdbc.update("INSERT INTO organizations (id, name) VALUES (?, 'org-t-ov-" + RUN + "')", orgId);
        ownerId = user(OWNER_EMAIL, "Overview Owner");
        outsiderId = user(OUTSIDER_EMAIL, "Overview Outsider");
        lonelyId = user(LONELY_EMAIL, "Overview Lonely");
        UUID ws = workspace(ownerId);
        UUID wsOut = workspace(outsiderId);
        workspace(lonelyId);

        nameA = "kb-t-ov-A-" + RUN;
        kbA = kb(ws, ownerId, nameA);
        kbB = kb(ws, ownerId, "kb-t-ov-B-" + RUN);
        UUID kbC = kb(wsOut, outsiderId, "kb-t-ov-C-" + RUN);

        for (UUID kb : List.of(kbA, kbB)) {
            assertEquals("done",
                    imports.get(kb, imports.importNow(kb, ownerId, "f.ttl", bytes(FILE.formatted(
                            "http://example.org/" + kb + "#")))).status());
        }

        // A：三份文档——就绪、还在抽图（加工中）、失败
        document(kbA, 1, "ready", "done", 0);
        document(kbA, 2, "ready", "extracting", 0);
        document(kbA, 3, "failed", "none", 0);
        // B：一份 40 天前的文档（窗口之前的存量）；实体一个 40 天前、一个 10 天前；事实 10 天前
        document(kbB, 4, "ready", "done", 40);
        List<UUID> bEntities = jdbc.queryForList("SELECT id FROM entities WHERE kb_id = ? ORDER BY id",
                UUID.class, kbB);
        jdbc.update("UPDATE entities SET created_at = now() - interval '40 days' WHERE id = ?", bEntities.get(0));
        jdbc.update("UPDATE entities SET created_at = now() - interval '10 days' WHERE id = ?", bEntities.get(1));
        jdbc.update("UPDATE facts SET recorded_at = now() - interval '10 days' WHERE kb_id = ?", kbB);

        // A：把一个实体并进另一个（未撤销）——并掉的那个不再算实体，它身上那条边还在
        List<UUID> pair = jdbc.queryForList("SELECT id FROM entities WHERE kb_id = ? ORDER BY id", UUID.class, kbA);
        jdbc.update("INSERT INTO entity_merges (id, kb_id, source_id, target_id) VALUES (?, ?, ?, ?)",
                UUID.randomUUID(), kbA, pair.get(1), pair.get(0));
        jdbc.update("UPDATE entities SET merged_into = ? WHERE id = ?", pair.get(0), pair.get(1));
        // A：一对疑似重复待裁（审核页「待处理」里的重复档）
        jdbc.update("INSERT INTO resolution_reviews (id, kb_id, left_id, right_id) VALUES (?, ?, ?, ?)",
                UUID.randomUUID(), kbA, pair.get(0), pair.get(1));
        // A：近 30 天的审核处理两条（一条人办的、一条后台自裁的）；40 天前的那条和别的动作不算
        audit(kbA, ownerId, "review.confirm", 0);
        audit(kbA, null, "fact.reject", 0);
        audit(kbA, ownerId, "review.confirm", 40);
        audit(kbA, ownerId, "kb.updated", 0);
        // C 一份文档：不在 owner 的视野里，哪一项合计都不该带上它
        document(kbC, 5, "ready", "done", 0);
    }

    @AfterAll
    void cleanup() {
        for (UUID kb : kbs) {
            jdbc.update("DELETE FROM jobs WHERE payload->>'kb_id' = ?", kb.toString());
            jdbc.update("DELETE FROM knowledge_bases WHERE id = ?", kb);
        }
        for (UUID ws : workspaces) {
            jdbc.update("DELETE FROM workspaces WHERE id = ?", ws);
        }
        jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
        for (String email : List.of(OWNER_EMAIL, OUTSIDER_EMAIL, LONELY_EMAIL)) {
            jdbc.update("CALL jknow_test_user_cleanup(?)", email);
        }
    }

    private UUID user(String email, String label) {
        UUID id = Uuids.nowV7();
        jdbc.update("CALL jknow_test_user(?, ?, ?, ?)", id, orgId, email, label);
        return id;
    }

    private UUID workspace(UUID owner) {
        UUID id = Uuids.nowV7();
        jdbc.update("INSERT INTO workspaces (id, org_id, name) VALUES (?, ?, ?)", id, orgId,
                "ws-t-ov-" + RUN);
        jdbc.update("INSERT INTO memberships (user_id, workspace_id, role) VALUES (?, ?, 'owner')",
                owner, id);
        workspaces.add(id);
        return id;
    }

    private UUID kb(UUID ws, UUID member, String name) {
        UUID id = Uuids.nowV7();
        jdbc.update("INSERT INTO knowledge_bases (id, workspace_id, name) VALUES (?, ?, ?)", id, ws, name);
        jdbc.update("INSERT INTO kb_members (kb_id, user_id, role) VALUES (?, ?, 'admin')", id, member);
        kbs.add(id);
        return id;
    }

    /** daysAgo = 0 是现在，否则是几天前。 */
    private void document(UUID kb, int n, String status, String graphStatus, int daysAgo) {
        jdbc.update("INSERT INTO documents (id, kb_id, filename, sha256, status, graph_status, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, now() - make_interval(days => ?))",
                UUID.randomUUID(), kb, "d" + n + ".md", String.format("%064x", n), status, graphStatus,
                daysAgo);
    }

    private void audit(UUID kb, UUID actor, String action, int daysAgo) {
        jdbc.update("INSERT INTO audit_events (id, kb_id, actor_id, action, target_kind, detail, created_at) "
                        + "VALUES (?, ?, ?, ?, 'kb', '{}', now() - make_interval(days => ?))",
                UUID.randomUUID(), kb, actor, action, daysAgo);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private JsonNode overview(UUID as) throws Exception {
        Resp r = get("/api/v1/overview", as);
        assertEquals(200, r.status(), r.raw());
        return r.body();
    }

    @Test
    void totalsAreTheSumOfTheLibrariesThisUserSees() throws Exception {
        JsonNode t = overview(ownerId).path("totals");
        assertEquals(2, t.path("kbs").asInt(), t.toString());
        assertEquals(4, t.path("documents").asInt(), "C 的那份文档不在视野里");
        assertEquals(2, t.path("ready").asInt());
        assertEquals(1, t.path("processing").asInt());
        assertEquals(1, t.path("failed").asInt());
        assertEquals(3, t.path("entities").asInt(), "A 并掉一个剩一个，B 两个");
        assertEquals(2, t.path("facts").asInt(), "两个库各一条边");
        assertEquals(0, t.path("pending").asInt());
        assertEquals(1, t.path("duplicates").asInt());
        assertEquals(0, t.path("conflicts").asInt());
        assertEquals(0, t.path("violations").asInt());
        assertEquals(0, t.path("others").asInt());
        assertEquals(0, t.path("sources").asInt());
        assertEquals(2, t.path("decided_30d").asInt(), "40 天前的与别的动作不算");
        assertEquals(1, t.path("decided_30d_automatic").asInt());
    }

    @Test
    void dailySeriesIsThirtyZeroFilledDaysInsideTheWindow() throws Exception {
        JsonNode o = overview(ownerId);
        JsonNode w = o.path("last_30d");
        assertEquals(3, w.path("documents").asInt(), "40 天前的那份出了窗");
        assertEquals(2, w.path("entities").asInt(), "A 没被并掉的那个 + B 十天前的那个");
        assertEquals(2, w.path("facts").asInt());
        JsonNode daily = o.path("daily");
        assertEquals(30, daily.size(), daily.toString());
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        assertEquals(today.toString(), daily.get(29).path("day").asText());
        assertEquals(today.minusDays(29).toString(), daily.get(0).path("day").asText());
        // 今天：A 的三份文档、一个没被并掉的实体、一条边
        assertEquals(3, daily.get(29).path("documents").asInt(), daily.get(29).toString());
        assertEquals(1, daily.get(29).path("entities").asInt());
        assertEquals(1, daily.get(29).path("facts").asInt());
        // 10 天前：B 的一个实体、一条边
        assertEquals(1, daily.get(19).path("entities").asInt(), daily.get(19).toString());
        assertEquals(1, daily.get(19).path("facts").asInt());
        // 其余的日子都补了 0
        for (int i = 0; i < 19; i++) {
            assertEquals(0, daily.get(i).path("documents").asInt(), "day " + i);
            assertEquals(0, daily.get(i).path("entities").asInt(), "day " + i);
        }
    }

    @Test
    void stockPlusDailyIsTheHeadlineNumber() throws Exception {
        JsonNode o = overview(ownerId);
        JsonNode base = o.path("base");
        assertEquals(1, base.path("documents").asInt(), "B 40 天前的那份");
        assertEquals(1, base.path("entities").asInt(), "B 40 天前的那个");
        assertEquals(0, base.path("facts").asInt());
        // 曲线的末端 = 存量 + 这 30 天的逐日 = 顶部的大数（三项各自成立）
        for (String metric : List.of("documents", "entities", "facts")) {
            long sum = 0;
            for (JsonNode d : o.path("daily")) {
                sum += d.path(metric).asLong();
            }
            assertEquals(o.path("totals").path(metric).asLong(), base.path(metric).asLong() + sum, metric);
        }
    }

    @Test
    void eachLibraryIsOneLineBiggestFirst() throws Exception {
        JsonNode perKb = overview(ownerId).path("per_kb");
        assertEquals(2, perKb.size(), perKb.toString());
        JsonNode a = perKb.get(0);
        assertEquals(nameA, a.path("name").asText());
        assertEquals(kbA.toString(), a.path("id").asText());
        assertEquals(3, a.path("documents").asInt());
        assertEquals(1, a.path("entities").asInt(), "并掉的那个不算");
        assertEquals(1, a.path("facts").asInt());
        assertEquals(1, a.path("pending").asInt(), "与合计里的待处理同口径");
        assertEquals(1, a.path("failed").asInt());
        assertTrue(a.hasNonNull("updated_at"));
        JsonNode b = perKb.get(1);
        assertEquals(kbB.toString(), b.path("id").asText());
        assertEquals(1, b.path("documents").asInt());
        assertEquals(0, b.path("pending").asInt());
    }

    @Test
    void nobodySeesLibrariesTheyCannotReach() throws Exception {
        JsonNode outsider = overview(outsiderId);
        assertEquals(1, outsider.path("totals").path("kbs").asInt(), outsider.toString());
        assertEquals(1, outsider.path("per_kb").size());
        assertEquals(1, outsider.path("totals").path("documents").asInt(), "只有 C 的那一份");

        JsonNode lonely = overview(lonelyId);
        JsonNode totals = lonely.path("totals");
        for (String key : List.of("kbs", "documents", "entities", "facts", "pending", "decided_30d")) {
            assertEquals(0, totals.path(key).asInt(), key);
        }
        assertEquals(0, lonely.path("per_kb").size());
        assertEquals(30, lonely.path("daily").size(), "没有库也照给 30 天的空序列");
        assertEquals(0, lonely.path("last_30d").path("entities").asInt());
        assertEquals(0, lonely.path("base").path("entities").asInt());
    }
}
