package tech.seexun.jknow.web.knowledge.import_;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import tech.seexun.jknow.common.AppException;

/**
 * 表格导入的映射与上限这两样不碰库的规则（行 → 实体 → 事实的规则在
 * {@code TableImportTests} 里拿真库验）：映射的结构不对是 422、名字的身份键、上限在边上判。
 */
class TableImportPlannerTests {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static TableImportPlanner.Mapping mapping(String json) throws Exception {
        return TableImportPlanner.mapping(JSON.readTree(json));
    }

    private interface Action {

        void run() throws Exception;
    }

    /** 跑一下，回它抛的 422 的码；没抛回 null。 */
    private static String code(Action action) {
        try {
            action.run();
        } catch (AppException e) {
            return e.code().orElse(null);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return null;
    }

    @Test
    void mapping_reads_the_four_parts_and_the_name_column_may_wait() throws Exception {
        TableImportPlanner.Mapping m = mapping("""
                {"entity_type":"company","name_column":"名称","sheet":"公司","columns":[
                  {"column":"成立日期","target":{"kind":"attribute","key":"founded"}},
                  {"column":"供货","target":{"kind":"relation","key":"supplies"}},
                  {"column":"备注","target":null}]}
                """);
        assertEquals("company", m.entityType());
        assertEquals("名称", m.nameColumn());
        assertEquals("公司", m.sheet());
        assertEquals(3, m.columns().size());
        assertEquals("founded", m.columns().get(0).target().key());
        assertEquals("attribute", m.columns().get(0).target().kind());
        assertEquals("relation", m.columns().get(1).target().kind());
        assertNull(m.columns().get(2).target(), "target 为空 = 这一列不导");

        // 预览的前半程用不到名称列：可以先没有
        TableImportPlanner.Mapping early = mapping("{\"entity_type\":\"company\"}");
        assertNull(early.nameColumn());
        assertNull(early.sheet());
        assertEquals(0, early.columns().size());
    }

    @Test
    void a_malformed_mapping_is_refused_with_its_own_code() {
        assertEquals("bad_mapping", code(() -> mapping("{\"name_column\":\"名称\"}")), "缺实体类");
        assertEquals("bad_mapping", code(() -> mapping("[1,2]")), "不是对象");
        assertEquals("bad_mapping", code(() -> mapping(
                "{\"entity_type\":\"company\",\"columns\":{}}")), "columns 不是数组");
        assertEquals("bad_mapping", code(() -> mapping(
                "{\"entity_type\":\"company\",\"columns\":[{\"target\":{\"kind\":\"attribute\",\"key\":\"x\"}}]}")),
                "列条目没写列名");
        assertEquals("bad_mapping", code(() -> mapping(
                "{\"entity_type\":\"company\",\"columns\":[{\"column\":\"a\",\"target\":{\"kind\":\"entity\",\"key\":\"x\"}}]}")),
                "目标只有属性与关系两种");
        assertEquals("bad_mapping", code(() -> mapping(
                "{\"entity_type\":\"company\",\"columns\":[{\"column\":\"a\",\"target\":{\"kind\":\"attribute\"}}]}")),
                "目标要写 key");
    }

    @Test
    void the_identity_key_of_a_name_ignores_case_width_and_whitespace() {
        assertEquals(TableImportPlanner.keyOf("acme inc"), TableImportPlanner.keyOf("Ａｃｍｅ   Inc"),
                "全角当半角、大小写不分、连续空白当一个");
        assertNotEquals(TableImportPlanner.keyOf("acme"), TableImportPlanner.keyOf("acme inc"));
    }

    @Test
    void limits_hold_on_the_edge_and_never_truncate() {
        assertDoesNotThrow(() -> TableImportPlanner.within(TableImportPlanner.MAX_ROWS,
                TableImportPlanner.MAX_CELLS));
        assertEquals("too_many_rows", code(() -> TableImportPlanner.within(
                TableImportPlanner.MAX_ROWS + 1, 0)));
        assertEquals("too_many_cells", code(() -> TableImportPlanner.within(1,
                TableImportPlanner.MAX_CELLS + 1)));
    }
}
