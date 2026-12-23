package tech.seexun.jknow.extract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.List;
import org.junit.jupiter.api.Test;
import tech.seexun.jknow.extract.OpenParser.OpenEntity;
import tech.seexun.jknow.extract.OpenParser.OpenExtraction;
import tech.seexun.jknow.llm.ChatClient.ChatMessage;

/**
 * 库的抽取范围（V0125，原系统没有）的纯函数面：提示词末尾的范围块、回复里的 oos、类别闸。
 * 不起库；落库那一半在 jknow-admin 的 ExtractionScopeFlowTests。
 */
class ExtractionScopeTests {

    private static final String PASSAGE = "The council met on March 4, 2011.";

    private static final String TABLE = "| Item | Q3 2025 |\n|---|---|\n| Revenue | 12 |";

    private static final ExtractionScope BOTH = new ExtractionScope(List.of("企业", "产品", "零部件"),
            "只关心动力电池产业链；不关心人事变动与赛事赞助。");

    private static final String MIXED = "{\"e\": [[\"宁德时代\", \"企业\", 1], [\"麒麟电池\", \" product \", 1],"
            + " [\"曾毓群\", \"人物\", 1], [\"某公司\", \"\", 0]], \"s\": [], \"n\": [], \"t\": []}";

    private static OpenExtraction parse(String raw) {
        return OpenParser.parseOpenResponse(raw);
    }

    private static List<String> names(OpenExtraction x) {
        return x.entities.stream().map(OpenEntity::name).toList();
    }

    // ---- oos ----

    /** e / s / n 都空、带 oos：为真的几种写法。 */
    @Test
    void outOfScopeIsReadFromTheFlagWhenTheReplyIsEmpty() {
        for (String flag : new String[]{"1", "true", "\"1\"", "\"true\"", "\"TRUE\""}) {
            OpenExtraction x = parse("{\"e\":[],\"s\":[],\"n\":[],\"t\":[],\"oos\":" + flag + "}");
            assertTrue(x.outOfScope, flag);
            assertFalse(x.truncated, flag);
            assertEquals(0, x.skipped, flag);
        }
    }

    /** 没有这个键、写的是别的、或回复里列了东西（以内容为准）：都不算。 */
    @Test
    void outOfScopeIsFalseUnlessTheFlagSaysSoAndNothingIsListed() {
        for (String raw : new String[]{
                "{\"e\":[],\"s\":[],\"n\":[],\"t\":[]}",
                "{\"e\":[],\"s\":[],\"n\":[],\"t\":[],\"oos\":0}",
                "{\"e\":[],\"s\":[],\"n\":[],\"t\":[],\"oos\":false}",
                "{\"e\":[],\"s\":[],\"n\":[],\"t\":[],\"oos\":null}",
                "{\"e\":[],\"s\":[],\"n\":[],\"t\":[],\"oos\":\"yes\"}",
                "{\"e\":[[\"Acme\",\"organization\",1]],\"s\":[],\"n\":[],\"t\":[],\"oos\":1}",
                "{\"e\":[],\"s\":[[\"Acme is based in London.\",\"Acme\",\"based in\",null,\"London\",null,null,null]],"
                        + "\"n\":[],\"t\":[],\"oos\":1}",
                "{\"e\":[],\"s\":[],\"n\":[[\"Acme\",\"Acme Corp\",\"Acme is based in London.\"]],\"t\":[],\"oos\":1}"}) {
            OpenExtraction x = parse(raw);
            assertFalse(x.outOfScope, raw);
            assertEquals(0, x.skipped, raw);
        }
    }

    /** oos 只解释空的 e / s / n：这一段陈述了文档自身的日期（t）时它仍然成立。 */
    @Test
    void documentDatesDoNotUndoTheFlag() {
        OpenExtraction x = parse("{\"e\":[],\"s\":[],\"n\":[],"
                + "\"t\":[[\"now\",\"发布时间\",\"2025年10月1日\",{\"y\":2025,\"m\":10,\"d\":1},null]],\"oos\":1}");
        assertTrue(x.outOfScope);
        assertEquals(1, x.time.size());
    }

    /** 逐条宽容读只认 e / s / n / t，产物里没有 oos：那条路上标志读不出来，也不出乱子。 */
    @Test
    void aReplyReadItemByItemLosesTheFlagWithoutHarm() {
        OpenExtraction x = parse("{\"e\": [[\"Acme\", \"organization\", 1]], \"s\": [], \"n\": [],"
                + " \"t\": [], \"oos\": 1}}");
        assertTrue(x.truncated, "尾随的 } 让它走逐条读");
        assertEquals(0, x.skipped);
        assertEquals(1, x.entities.size());
        assertFalse(x.outOfScope);
    }

    /** named 的读法没被 oos 的读法带着变：第三格缺了、是 null、是别的类型，都仍算点了名。 */
    @Test
    void theNamedFlagKeepsItsOwnReading() {
        for (String third : new String[]{"", ", null", ", \"0\"", ", \"false\"", ", {}"}) {
            OpenExtraction x = parse("{\"e\": [[\"Acme\", \"organization\"" + third + "]],"
                    + " \"s\": [], \"n\": [], \"t\": []}");
            assertTrue(x.entities.get(0).named(), "第三格 [" + third + "]");
        }
        for (String third : new String[]{"0", "false"}) {
            OpenExtraction x = parse("{\"e\": [[\"Acme\", \"organization\", " + third + "]],"
                    + " \"s\": [], \"n\": [], \"t\": []}");
            assertFalse(x.entities.get(0).named(), "第三格 [" + third + "]");
        }
    }

    // ---- 提示词 ----

    /** 没配范围：范围块是空串，系统消息与用户消息都和原来逐字相同（普通段落与表格段落各一遍）。 */
    @Test
    void noScopeLeavesThePromptUntouched() {
        assertEquals("", OpenPrompts.scopeBlock(ExtractionScope.NONE));
        for (String passage : new String[]{PASSAGE, TABLE}) {
            List<ChatMessage> plain = OpenPrompts.buildOpenMessages("a.txt", List.of(), null, passage);
            List<ChatMessage> none = OpenPrompts.buildOpenMessages("a.txt", List.of(), null, passage,
                    ExtractionScope.NONE);
            assertEquals(plain.get(0).content(), none.get(0).content(), "系统消息");
            assertEquals(plain.get(1).content(), none.get(1).content(), "用户消息");
        }
    }

    /** 配了范围：接在系统消息末尾，之前的部分一字不动；用户消息一字不动；两次构造相同。 */
    @Test
    void theScopeRidesAtTheEndOfTheSystemMessage() {
        List<ChatMessage> plain = OpenPrompts.buildOpenMessages("a.txt", List.of(), null, PASSAGE);
        List<ChatMessage> scoped = OpenPrompts.buildOpenMessages("a.txt", List.of(), null, PASSAGE, BOTH);
        String base = plain.get(0).content();
        String system = scoped.get(0).content();
        assertEquals(base + OpenPrompts.scopeBlock(BOTH), system, "规则与示例仍是共享的前缀");
        assertTrue(system.endsWith("date of the document itself)."));
        assertTrue(system.contains("\n10. This knowledge base records only what its owner has defined"));
        assertTrue(system.contains("Its kinds of thing are exactly these: 企业, 产品, 零部件."));
        assertTrue(system.contains("with its word from this list as its kind, copied exactly"));
        assertTrue(system.contains("never squeeze another thing into a listed kind"));
        assertTrue(system.contains("What the owner says this knowledge base is about:\n\"\"\"\n"
                + "只关心动力电池产业链；不关心人事变动与赛事赞助。\n\"\"\""));
        assertTrue(system.contains("with \"oos\": 1, in place of the empty output of rule 9"));
        assertEquals(plain.get(1).content(), scoped.get(1).content(), "用户消息不带范围");
        assertEquals(system, OpenPrompts.buildOpenMessages("a.txt", List.of(), null, PASSAGE, BOTH)
                .get(0).content(), "只由库里的两列决定，每次都一样");
        // 表格段落：表格那几句照带，范围块照接在末尾
        assertEquals(OpenPrompts.systemFor(TABLE) + OpenPrompts.scopeBlock(BOTH),
                OpenPrompts.systemFor(TABLE, BOTH));
        // 旧提示词里筛子的名字与句柄仍然不出现
        for (String gone : new String[]{"Document date", "Entity types", "Relation types",
                "Attributes (", "\"q\"", "k1"}) {
            assertFalse(system.contains(gone), gone);
        }
    }

    /** 两样各自独立：只有类别清单时没有说明那段，只有说明时没有清单那句。 */
    @Test
    void eachHalfRidesAlone() {
        String kindsOnly = OpenPrompts.scopeBlock(new ExtractionScope(List.of("企业"), ""));
        assertTrue(kindsOnly.contains("Its kinds of thing are exactly these: 企业."));
        assertFalse(kindsOnly.contains("\"\"\""));
        String textOnly = OpenPrompts.scopeBlock(new ExtractionScope(List.of(), "只关心供应链。"));
        assertFalse(textOnly.contains("Its kinds of thing"));
        assertTrue(textOnly.contains("\"\"\"\n只关心供应链。\n\"\"\""));
        assertEquals("", OpenPrompts.scopeBlock(new ExtractionScope(List.of(), "")));
    }

    // ---- 库里的两列与类别闸 ----

    @Test
    void theColumnsBecomeTheScope() {
        ArrayNode kinds = JsonNodeFactory.instance.arrayNode().add(" 企业 ").add("产品");
        assertEquals(new ExtractionScope(List.of("企业", "产品"), "说明"),
                ExtractionScope.of(kinds, " 说明 "));
        assertEquals(ExtractionScope.NONE,
                ExtractionScope.of(JsonNodeFactory.instance.arrayNode(), null));
        assertFalse(new ExtractionScope(List.of(), "只关心供应链。").isEmpty(), "只有说明也算配了范围");
        assertTrue(new ExtractionScope(List.of("企业"), "").gated());
    }

    /** 只摘类别不在清单上的东西；比对不分大小写与首尾空白；清单为空时什么都不摘。 */
    @Test
    void theGateDropsOnlyThingsOutsideTheKinds() {
        ExtractionScope scope = new ExtractionScope(List.of("企业", "Product"), "");
        OpenExtraction x = parse(MIXED);
        List<OpenEntity> dropped = scope.dropOutOfKind(x);
        assertEquals(List.of("曾毓群", "某公司"), dropped.stream().map(OpenEntity::name).toList());
        assertEquals(List.of("宁德时代", "麒麟电池"), names(x), "留下的保持原顺序");
        assertTrue(scope.covers("PRODUCT"));
        assertFalse(scope.covers("公司"));

        // 只有说明、没有清单：闸不开
        ExtractionScope textOnly = new ExtractionScope(List.of(), "只关心供应链。");
        OpenExtraction ungated = parse(MIXED);
        assertTrue(textOnly.dropOutOfKind(ungated).isEmpty());
        assertEquals(4, names(ungated).size());
        assertTrue(textOnly.covers("人物"));
    }
}
