package tech.seexun.jknow.web.knowledge.extraction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.web.knowledge.store.HeartStoreTestBase;
import tech.seexun.jknow.store.MemoryService;
import tech.seexun.jknow.store.SettingsService;
import tech.seexun.jknow.store.WorkspaceKbWriteService;

/**
 * 库的抽取范围（V0125，原系统没有）落库的那一半：类别清单是硬闸（清单外的东西不进图，以它为
 * 主语或宾语的陈述、它的别名整条不写），整段不在范围内的段落跳过但文档照样完成，每一样都记进
 * extraction_drops（{@code out_of_scope}）。没配范围的库提示词逐字不变；记忆文档不受范围限制。
 *
 * <p>脚本化 SSE 模型端点（{@link ScriptedModelServer}，不打真模型）+ 真库（容器库，自建自拆）。
 * 范围走真实的写路径（{@link WorkspaceKbWriteService#updateKb}）。收尾删掉本测试排下的 job 行
 * （任务行不随库级联）。
 */
class ExtractionScopeFlowTests extends HeartStoreTestBase {

    private static final String KINDS = "企业,产品";

    private static final String TEXT = "只关心动力电池产业链；不关心人事变动。";

    private static final String THING = "a thing is of a kind this knowledge base does not record";

    private static final String STATEMENT =
            "a statement is about a thing this knowledge base does not record";

    private static final String NAME =
            "an extra name belongs to a thing this knowledge base does not record";

    private static final String PASSAGE = "the passage states nothing this knowledge base records";

    /** 一段里既有清单内的东西，也有清单外的人：陈述与别名都指到了那个人。 */
    private static final String MIXED_CHUNK = "宁德时代发布了麒麟电池。麒麟电池的能量密度为255Wh/kg。"
            + "曾毓群出席了发布会。宁德时代董事长是曾毓群。曾总还跑了马拉松。";

    private static final String MIXED_REPLY = "{\"e\": [[\"宁德时代\", \"企业\", 1],"
            + " [\"麒麟电池\", \"产品\", 1], [\"曾毓群\", \"人物\", 1]],"
            + " \"s\": [[\"宁德时代发布了麒麟电池。\", \"宁德时代\", \"发布了\", \"麒麟电池\", null, null, null, null],"
            + " [\"麒麟电池的能量密度为255Wh/kg。\", \"麒麟电池\", \"能量密度\", null, \"255Wh/kg\", null, null, null],"
            + " [\"曾毓群出席了发布会。\", \"曾毓群\", \"出席了\", \"发布会\", null, null, null, null],"
            + " [\"宁德时代董事长是曾毓群。\", \"宁德时代\", \"董事长是\", \"曾毓群\", null, null, null, null]],"
            + " \"n\": [[\"曾毓群\", \"曾总\", \"曾总还跑了马拉松。\"]],"
            + " \"t\": []}";

    private static final String OUTSIDE_CHUNK = "今日赛事：城市马拉松鸣枪开跑，三千名跑者参加。";

    private static final String OUTSIDE_REPLY = "{\"e\": [], \"s\": [], \"n\": [], \"t\": [], \"oos\": 1}";

    private static final String MEMORY_REPLY = "{\"e\": [[\"曾毓群\", \"人物\", 1]],"
            + " \"s\": [[\"曾毓群出席了发布会。\", \"曾毓群\", \"出席了\", \"发布会\", null, null, null, null]],"
            + " \"n\": [], \"t\": []}";

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ExtractionJob extraction;
    @Autowired
    SettingsService settings;
    @Autowired
    WorkspaceKbWriteService store;
    @Autowired
    MemoryService memoryService;

    private static final class Fx {
        final UUID org;
        final UUID kb;
        final UUID doc;
        final ScriptedModelServer model;

        Fx(UUID org, UUID kb, UUID doc, ScriptedModelServer model) {
            this.org = org;
            this.kb = kb;
            this.doc = doc;
            this.model = model;
        }
    }

    /**
     * 一座库 + 一篇文档（{@code chunks} 每块一行，回复脚本与块一一对应）。
     * {@code kinds} / {@code text} 是库的范围，都空 = 不限制。
     */
    private Fx seed(List<String> replies, List<String> chunks, String kinds, String text)
            throws Exception {
        UUID org = Uuids.nowV7();
        UUID ws = Uuids.nowV7();
        UUID kb = Uuids.nowV7();
        UUID doc = Uuids.nowV7();
        // 插进去的只有本地生成的 UUID
        jdbc.update("INSERT INTO organizations(id,name) VALUES (?, 'scope-flow')", org);
        jdbc.update("INSERT INTO workspaces(id,org_id,name) VALUES (?, ?, 'scope-flow')", ws, org);
        jdbc.update("INSERT INTO knowledge_bases(id,workspace_id,name) VALUES (?, ?, 'scope-flow')",
                kb, ws);
        jdbc.update("INSERT INTO documents(id,kb_id,filename,sha256) VALUES (?, ?, 'scope.txt', 'x')",
                doc, kb);
        for (int i = 0; i < chunks.size(); i++) {
            jdbc.update("INSERT INTO chunks(id,kb_id,document_id,seq,text) VALUES (?, ?, ?, ?, ?)",
                    Uuids.nowV7(), kb, doc, i, chunks.get(i));
        }
        // 范围走真实的写路径（校验 + COALESCE UPDATE）
        ArrayNode kindList = JsonNodeFactory.instance.arrayNode();
        for (String k : kinds.split(",")) {
            if (!k.strip().isEmpty()) {
                kindList.add(k.strip());
            }
        }
        store.updateKb(kb, null, null, null, null, null, null, null, null, null, null, null, null,
                text, kindList);
        ScriptedModelServer model = ScriptedModelServer.start(replies);
        settings.upsert(ws, model.endpoint(), null, "scripted", null, null, null, null);
        return new Fx(org, kb, doc, model);
    }

    private void cleanup(Fx f) {
        jdbc.update("DELETE FROM jobs WHERE payload->>'document_id' = ? OR payload->>'kb_id' = ?",
                f.doc.toString(), f.kb.toString());
        jdbc.update("DELETE FROM organizations WHERE id = ?", f.org);
        // 删库后仍在飞的 job 行清尾（worker 认领走的那条不再有意义）
        jdbc.update("DELETE FROM jobs WHERE payload->>'document_id' = ? OR payload->>'kb_id' = ?",
                f.doc.toString(), f.kb.toString());
    }

    private void extract(Fx f) throws Exception {
        extraction.extractDocument(f.doc, ExtractionJob.Proposer.none());
    }

    /** 这个库的实体名，按字的顺序排（不依赖库的字符序）。 */
    private List<String> entities(Fx f) {
        return jdbc.queryForList(
                "SELECT canonical_name FROM entities WHERE kb_id = ?", String.class, f.kb)
                .stream().sorted().toList();
    }

    /** 这个库全部开放陈述，每条写成「主语 —短语→ 值」（宾语是实体的没有值），按字的顺序排。 */
    private List<String> openStatements(Fx f) {
        return jdbc.queryForList(
                "SELECT e.canonical_name || ' —' || f.phrase || '→ '"
                        + " || coalesce(f.object_value->>'value', '')"
                        + " FROM facts f JOIN entities e ON e.id = f.subject_id WHERE f.kb_id = ? AND f.layer = 'open'",
                String.class, f.kb)
                .stream().sorted().toList();
    }

    /** 这个库里值等于某个文字的事实条数（名字事实、字面值都算）。 */
    private long factsWithValue(Fx f, String value) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM facts WHERE kb_id = ? AND object_value->>'value' = ?",
                Long.class, f.kb, value);
    }

    /** 这篇文档 {@code out_of_scope} 的各条：detail → 条数。 */
    private Map<String, Integer> outOfScope(UUID documentId) {
        Map<String, Integer> out = new LinkedHashMap<>();
        jdbc.query("SELECT detail, count FROM extraction_drops WHERE document_id = ?"
                + " AND reason = 'out_of_scope'", rs -> {
                    out.put(rs.getString("detail"), rs.getInt("count"));
                }, documentId);
        return out;
    }

    private String example(UUID documentId, String detail) {
        return jdbc.queryForObject("SELECT example FROM extraction_drops WHERE document_id = ?"
                + " AND detail = ?", String.class, documentId, detail);
    }

    private String graphStatus(Fx f) {
        return jdbc.queryForObject("SELECT graph_status FROM documents WHERE id = ?", String.class,
                f.doc);
    }

    private String systemPrompt(ScriptedModelServer model, int chunk) {
        return model.requests().get(chunk).path("messages").path(0).path("content").asText();
    }

    private static Map<String, Integer> counts(Object... pairs) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            out.put((String) pairs[i], (Integer) pairs[i + 1]);
        }
        return out;
    }

    /** 类别闸：清单外的东西不建实体，以它为主语或宾语的陈述不写（也不落成字面值），别名不记。 */
    @Test
    void thingsOutsideTheKindsNeverEnterTheGraph() throws Exception {
        Fx f = seed(List.of(MIXED_REPLY), List.of(MIXED_CHUNK), KINDS, TEXT);
        try {
            extract(f);
            assertEquals(List.of("宁德时代", "麒麟电池"), entities(f));
            assertEquals(List.of("宁德时代 —发布了→ ", "麒麟电池 —能量密度→ 255Wh/kg"), openStatements(f));
            assertEquals(0, factsWithValue(f, "曾毓群"), "清单外的人不落成任何值");
            assertEquals(0, factsWithValue(f, "曾总"), "清单外的东西的别名不记");
            // 摘掉的东西 1 个；以它为主语、宾语的陈述各 1 条；别名 1 条
            assertEquals(counts(THING, 1, STATEMENT, 2, NAME, 1), outOfScope(f.doc));
            assertEquals("曾毓群 (人物)", example(f.doc, THING));
            assertEquals("done", graphStatus(f), "按设定行事，不是故障");
            // 范围进了系统消息；用户消息里没有
            String system = systemPrompt(f.model, 0);
            assertTrue(system.contains("Its kinds of thing are exactly these: 企业, 产品."), system);
            assertTrue(system.contains("What the owner says this knowledge base is about:\n\"\"\"\n"
                    + TEXT + "\n\"\"\""), system);
            assertFalse(f.model.requests().get(0).path("messages").path(1).path("content").asText()
                    .contains("Its kinds of thing"), "范围不进用户消息");
        } finally {
            f.model.stop();
            cleanup(f);
        }
    }

    /** 整段不在范围内：跳过并记一笔，分块照样打标，文档照样完成。 */
    @Test
    void aPassageOutsideTheScopeIsCountedAndTheDocumentStillFinishes() throws Exception {
        Fx f = seed(List.of(MIXED_REPLY, OUTSIDE_REPLY), List.of(MIXED_CHUNK, OUTSIDE_CHUNK),
                KINDS, TEXT);
        try {
            extract(f);
            assertEquals("done", graphStatus(f));
            assertEquals(2, f.model.requests().size(), "每一块照常问一次");
            assertEquals(2, jdbc.queryForObject(
                    "SELECT count(*) FROM chunks WHERE document_id = ? AND extracted_at IS NOT NULL",
                    Integer.class, f.doc), "跳过的那一段也打上标");
            assertEquals(0, jdbc.queryForObject(
                    "SELECT count(*) FROM extraction_drops WHERE document_id = ? AND reason <> 'out_of_scope'",
                    Integer.class, f.doc), "没有别的丢弃原因");
            assertEquals(counts(PASSAGE, 1, THING, 1, STATEMENT, 2, NAME, 1), outOfScope(f.doc));
            assertEquals("#1: " + OUTSIDE_CHUNK, example(f.doc, PASSAGE), "样例是块序加段首");
            assertEquals(List.of("宁德时代", "麒麟电池"), entities(f));
        } finally {
            f.model.stop();
            cleanup(f);
        }
    }

    /** 没配范围的库：提示词逐字不变，清单外的类别照常进图，没有 out_of_scope。 */
    @Test
    void aKnowledgeBaseWithoutAScopeExtractsExactlyAsBefore() throws Exception {
        Fx f = seed(List.of(MIXED_REPLY), List.of(MIXED_CHUNK), "", "");
        try {
            extract(f);
            assertEquals(List.of("宁德时代", "曾毓群", "麒麟电池"), entities(f));
            assertEquals(1, factsWithValue(f, "曾总"), "别名照记");
            assertEquals(1, factsWithValue(f, "曾毓群"),
                    "宾语落成字面值：没有范围时这是「模型漏列」的既有处理");
            assertTrue(outOfScope(f.doc).isEmpty());
            String system = systemPrompt(f.model, 0);
            assertFalse(system.contains("10. This knowledge base"), system);
            assertFalse(system.contains("\"oos\""), system);
        } finally {
            f.model.stop();
            cleanup(f);
        }
    }

    /** 前面的分块以合规的类别认下的东西，后面的分块类别写错了：东西照摘（记一笔），陈述照落。 */
    @Test
    void aThingKnownUnderAListedKindSurvivesALaterWrongKind() throws Exception {
        Fx f = seed(List.of(
                "{\"e\": [[\"宁德时代\", \"企业\", 1]],"
                        + " \"s\": [[\"宁德时代的总部在宁德。\", \"宁德时代\", \"总部在\", null, \"宁德\", null, null, null]],"
                        + " \"n\": [], \"t\": []}",
                "{\"e\": [[\"宁德时代\", \"公司\", 1]],"
                        + " \"s\": [[\"宁德时代去年营收超过三千亿。\", \"宁德时代\", \"营收\", null, \"超过三千亿\", null, null, null]],"
                        + " \"n\": [], \"t\": []}"),
                List.of("宁德时代的总部在宁德。", "宁德时代去年营收超过三千亿。"), KINDS, TEXT);
        try {
            extract(f);
            assertEquals(List.of("宁德时代"), entities(f));
            assertEquals(List.of("宁德时代 —总部在→ 宁德", "宁德时代 —营收→ 超过三千亿"), openStatements(f));
            assertEquals(counts(THING, 1), outOfScope(f.doc), "只记被摘的那次列出，陈述不算");
        } finally {
            f.model.stop();
            cleanup(f);
        }
    }

    /** 记忆文档是人明说要记的：同一个库里配了范围，记忆的抽取也不受限、提示词不带范围。 */
    @Test
    void aMemoryDocumentIsNotScoped() throws Exception {
        Fx f = seed(List.of(MEMORY_REPLY), List.of(), KINDS, TEXT);
        // 记忆日志一句一块（appendEpisode 每次一条）；seed 的那篇文档没有分块，不抽
        var episode = memoryService.appendEpisode(f.kb, "曾毓群出席了发布会。",
                java.time.OffsetDateTime.now());
        try {
            extraction.extractDocument(episode.documentId(), ExtractionJob.Proposer.none());
            assertEquals(1L, jdbc.queryForObject(
                    "SELECT count(*) FROM pending_facts WHERE chunk_id = ?", Long.class, episode.chunkId()),
                    "清单外的类别照样进了待确认");
            assertTrue(outOfScope(episode.documentId()).isEmpty());
            assertEquals(1, f.model.requests().size());
            assertFalse(systemPrompt(f.model, 0).contains("10. This knowledge base"));
        } finally {
            jdbc.update("DELETE FROM jobs WHERE payload->>'document_id' = ? OR payload->>'kb_id' = ?",
                    episode.documentId().toString(), f.kb.toString());
            f.model.stop();
            cleanup(f);
        }
    }
}
