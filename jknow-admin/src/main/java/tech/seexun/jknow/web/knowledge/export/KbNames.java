package tech.seexun.jknow.web.knowledge.export;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.store.entity.KbRow;
import tech.seexun.jknow.store.mapper.KbMapper;

/**
 * 一个库的命名空间（knowledge_bases.base_iri / prefixes）：IRI 怎么铸（{@link Names}）与前缀表。
 * 导出、SPARQL 快照、SHACL 的形状与报告、本体版本快照都从这里取——配一次，处处生效。
 */
@Component
public class KbNames {

    private final KbMapper kbs;

    public KbNames(KbMapper kbs) {
        this.kbs = kbs;
    }

    /** IRI 怎么铸、前缀表（按键排序）。 */
    public record Ns(Names names, Map<String, String> prefixes) {
    }

    /** 库不存在回 404：走到这里的请求多半过了库权限判定，查不到就是调用方的错。 */
    public Ns of(UUID kbId) {
        KbRow kb = kbs.selectById(kbId);
        if (kb == null) {
            throw AppException.NOT_FOUND;
        }
        return new Ns(Names.of(kbId, kb.baseIri()), prefixesOf(kb));
    }

    /** 库行上的前缀表（JSON 对象 → 键排序的 Map）。 */
    public static Map<String, String> prefixesOf(KbRow kb) {
        Map<String, String> out = new TreeMap<>();
        if (kb.prefixes() != null) {
            for (Iterator<Map.Entry<String, JsonNode>> it = kb.prefixes().fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> e = it.next();
                if (e.getValue().isTextual()) {
                    out.put(e.getKey(), e.getValue().asText());
                }
            }
        }
        return out;
    }
}
