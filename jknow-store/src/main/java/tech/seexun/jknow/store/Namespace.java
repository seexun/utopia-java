package tech.seexun.jknow.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import tech.seexun.jknow.common.AppException;

/**
 * 库的命名空间（knowledge_bases.base_iri / prefixes，V0124）：保存前的校验与归一。
 *
 * <p>base 是导出、SPARQL、本体版本快照里给本库自己铸的 IRI 的地址前缀——必须是 http(s)，不能带
 * 查询串与片段（后面还要接 {@code /kb/{库}/…}），不能有 IRI 里不可能出现的字符；空串 = 用 URN。
 *
 * <p>前缀是给 Turtle 头与 SPARQL 的 PREFIX 行用的：名字得是合法的前缀名，不得占用保留名
 * （rdf、rdfs、owl、xsd、prov、schema、utopia、sh、skos、dcterms——系统的常量前缀与词表自己的
 * 名字），值必须是绝对的 IRI。
 */
public final class Namespace {

    /** 导出常量前缀表与本系统认得的词表的名字：库不能拿来指别的地址。 */
    public static final Set<String> RESERVED = Set.of("rdf", "rdfs", "owl", "xsd", "prov", "schema",
            "utopia", "sh", "skos", "dcterms");

    /** 前缀名：字母开头，后面是字母、数字、下划线、点、连字符，不能以点结尾（PN_PREFIX 的 ASCII 子集）。 */
    private static final Pattern PREFIX_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]*[A-Za-z0-9_-]|[A-Za-z]");

    private static final int MAX_LENGTH = 2000;

    private static final int MAX_PREFIXES = 50;

    /** IRI 里不可能出现的字符（与 Names.of 的 {@code ?base=} 校验同一份）。 */
    private static final char[] BAD_CHARS = {'<', '>', '"', '{', '}', '|', '\\', '^', '`', ' '};

    private Namespace() {
    }

    /** 归一后的 base：去首尾空白与结尾的斜杠；空串 = 用 URN。不合法抛 422 {@code bad_base_iri}。 */
    public static String checkBase(String base) {
        String out = base.strip();
        while (out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        if (out.isEmpty()) {
            return "";
        }
        if (!(out.startsWith("http://") || out.startsWith("https://"))) {
            throw AppException.invalid("bad_base_iri", "`base_iri` must be an http(s) address");
        }
        if (out.length() > MAX_LENGTH) {
            throw AppException.invalid("bad_base_iri", "`base_iri` must be at most " + MAX_LENGTH + " characters");
        }
        for (char bad : BAD_CHARS) {
            if (out.indexOf(bad) >= 0) {
                throw AppException.invalid("bad_base_iri",
                        "`base_iri` contains characters that cannot appear in an IRI");
            }
        }
        if (out.indexOf('?') >= 0 || out.indexOf('#') >= 0) {
            throw AppException.invalid("bad_base_iri", "`base_iri` must not contain a query string or a fragment");
        }
        return out;
    }

    /**
     * 归一后的前缀表（按键排序）。必须是 JSON 对象；每个名字合法且不占保留名（422
     * {@code reserved_prefix} / {@code bad_prefix}），每个值是绝对的 IRI（422 {@code bad_prefix_iri}）。
     */
    public static JsonNode checkPrefixes(JsonNode prefixes) {
        if (prefixes == null || prefixes.isNull()) {
            return JsonNodeFactory.instance.objectNode();
        }
        if (!prefixes.isObject()) {
            throw AppException.invalid("bad_prefixes", "`prefixes` must be a JSON object of prefix → IRI");
        }
        if (prefixes.size() > MAX_PREFIXES) {
            throw AppException.invalid("bad_prefixes", "`prefixes` must have at most " + MAX_PREFIXES + " entries");
        }
        Map<String, String> out = new TreeMap<>();
        for (Iterator<Map.Entry<String, JsonNode>> it = prefixes.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> e = it.next();
            String name = e.getKey();
            if (RESERVED.contains(name.toLowerCase(Locale.ROOT))) {
                throw AppException.invalid("reserved_prefix", "`" + name + "` is a reserved prefix");
            }
            if (!PREFIX_NAME.matcher(name).matches()) {
                throw AppException.invalid("bad_prefix", "`" + name + "` is not a valid prefix name");
            }
            JsonNode value = e.getValue();
            if (!value.isTextual() || !isAbsoluteIri(value.asText())) {
                throw AppException.invalid("bad_prefix_iri", "`" + name + "` must map to an absolute IRI");
            }
            out.put(name, value.asText());
        }
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        for (Map.Entry<String, String> e : out.entrySet()) {
            node.put(e.getKey(), e.getValue());
        }
        return node;
    }

    private static boolean isAbsoluteIri(String iri) {
        if (iri.isEmpty() || iri.length() > MAX_LENGTH || !iri.equals(iri.strip())) {
            return false;
        }
        if (!(iri.startsWith("http://") || iri.startsWith("https://") || iri.startsWith("urn:"))) {
            return false;
        }
        for (char bad : BAD_CHARS) {
            if (iri.indexOf(bad) >= 0) {
                return false;
            }
        }
        return true;
    }
}
