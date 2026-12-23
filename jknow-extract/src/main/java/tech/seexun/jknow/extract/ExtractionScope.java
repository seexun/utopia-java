package tech.seexun.jknow.extract;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;

/**
 * 库的抽取范围（knowledge_bases.extraction_kinds / extraction_scope，V0125）：两样、两种力度。
 *
 * <p>{@code kinds} 是类别词清单——<b>硬闸</b>：清单非空时，模型回复里类别不在清单上的东西不
 * 进图（{@link #dropOutOfKind}），代码逐条核对，不靠模型自觉。{@code text} 是范围说明——
 * <b>软约束</b>：逐字进提示词（{@link OpenPrompts#scopeBlock}），由模型照着判断。
 *
 * <p>两样都空 = 不限制（{@link #NONE}）：范围块是空串，提示词与没有这个功能时逐字相同，闸不开。
 */
public record ExtractionScope(List<String> kinds, String text) {

    /** 不限制。 */
    public static final ExtractionScope NONE = new ExtractionScope(List.of(), "");

    /** 库里存的两列 → 范围。清单里的项去首尾空白、去空（保存时已校验过，这里只认形状）。 */
    public static ExtractionScope of(JsonNode kinds, String text) {
        Objects.requireNonNull(kinds, "kinds");
        List<String> out = new ArrayList<>();
        for (JsonNode kind : kinds) {
            String word = kind.asText().strip();
            if (!word.isEmpty()) {
                out.add(word);
            }
        }
        return new ExtractionScope(List.copyOf(out), text == null ? "" : text.strip());
    }

    /** 类别清单非空：闸要开。 */
    public boolean gated() {
        return !kinds.isEmpty();
    }

    /** 两样都没有：不限制。 */
    public boolean isEmpty() {
        return kinds.isEmpty() && text.isEmpty();
    }

    /**
     * 这个类别词在不在清单上：去首尾空白、折叠空白、不分大小写——与名字同一条规矩
     * （{@link OpenParser#nameKey}）。模型照抄清单里的词时多一个空格、换个大小写不算错。
     * 清单为空时没有东西会被判成清单外。
     */
    public boolean covers(String kind) {
        if (kinds.isEmpty()) {
            return true;
        }
        String key = OpenParser.nameKey(kind);
        for (String k : kinds) {
            if (OpenParser.nameKey(k).equals(key)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 把类别不在清单上的东西从回复里摘出去（就地改 {@code x.entities}），返回摘掉的。
     * 清单为空时什么都不摘。
     */
    public List<OpenParser.OpenEntity> dropOutOfKind(OpenParser.OpenExtraction x) {
        List<OpenParser.OpenEntity> dropped = new ArrayList<>();
        if (kinds.isEmpty()) {
            return dropped;
        }
        for (Iterator<OpenParser.OpenEntity> it = x.entities.iterator(); it.hasNext(); ) {
            OpenParser.OpenEntity e = it.next();
            if (!covers(e.kind())) {
                it.remove();
                dropped.add(e);
            }
        }
        return dropped;
    }
}
