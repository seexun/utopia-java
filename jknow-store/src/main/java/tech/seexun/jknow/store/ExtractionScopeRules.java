package tech.seexun.jknow.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.HashSet;
import java.util.Set;
import tech.seexun.jknow.common.AppException;

/**
 * 库的抽取范围（knowledge_bases.extraction_kinds / extraction_scope，V0125）：保存前的校验与归一。
 *
 * <p>类别词清单是硬闸——抽取回复里类别不在清单上的东西不进图，所以每一项必须是干净的词：去首尾
 * 空白后非空、不重复、有长度上限。范围说明逐字进每一块的抽取提示词，所以比描述（2000）的口子
 * 小：写得短既省 token，也更容易被模型遵守。
 *
 * <p>越界一律 422，不悄悄裁掉：被裁掉的清单项会让闸悄悄放宽或收紧，而库主人不知道。
 */
public final class ExtractionScopeRules {

    public static final int MAX_TEXT = 1000;

    public static final int MAX_KINDS = 30;

    public static final int MAX_KIND_LENGTH = 30;

    private ExtractionScopeRules() {
    }

    /** 归一后的范围说明（去首尾空白）；超过 {@link #MAX_TEXT} 码点抛 422 {@code bad_extraction_scope}。 */
    public static String checkText(String text) {
        String out = text.strip();
        if (out.codePoints().count() > MAX_TEXT) {
            throw AppException.invalid("bad_extraction_scope",
                    "`extraction_scope` must be at most " + MAX_TEXT + " characters");
        }
        return out;
    }

    /**
     * 归一后的类别词清单（每项去首尾空白，保持输入顺序）：必须是字符串数组，至多
     * {@link #MAX_KINDS} 项，每项 1–{@link #MAX_KIND_LENGTH} 码点，不重复。不合法抛 422
     * {@code bad_extraction_kinds}。
     */
    public static JsonNode checkKinds(JsonNode kinds) {
        if (!kinds.isArray()) {
            throw AppException.invalid("bad_extraction_kinds",
                    "`extraction_kinds` must be an array of strings");
        }
        if (kinds.size() > MAX_KINDS) {
            throw AppException.invalid("bad_extraction_kinds",
                    "`extraction_kinds` must have at most " + MAX_KINDS + " entries");
        }
        ArrayNode out = JsonNodeFactory.instance.arrayNode();
        Set<String> seen = new HashSet<>();
        for (JsonNode item : kinds) {
            if (!item.isTextual()) {
                throw AppException.invalid("bad_extraction_kinds",
                        "`extraction_kinds` must be an array of strings");
            }
            String kind = item.asText().strip();
            long length = kind.codePoints().count();
            if (length == 0 || length > MAX_KIND_LENGTH) {
                throw AppException.invalid("bad_extraction_kinds",
                        "each entry of `extraction_kinds` must be 1-" + MAX_KIND_LENGTH + " characters");
            }
            if (!seen.add(kind)) {
                throw AppException.invalid("bad_extraction_kinds",
                        "`extraction_kinds` must not repeat an entry");
            }
            out.add(kind);
        }
        return out;
    }
}
