package tech.seexun.jknow.web.knowledge.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * RSS/Atom/JSON Feed 观察面（对齐旧仓库 sync_rss 的 feed-rs 观察段——ingest_sources.rs:565-735）：
 * 只做「条目识别」（guid→链接兜底→>4096B 摘要身份），content_mode=feed 的正文合成由
 * {@link SyncSourceJob} 完成；full_new_items 的台账/发现/领取属 M3 挂账。
 *
 * <p><b>分派与根元素（feed-rs parser/mod.rs:150-212）</b>：体里第一个 {@code <} 或
 * {@code />} 决定 XML / JSON Feed 分派，都没有 → NoFeedRoot。XML 根元素只认
 * {@code feed}（Atom）/ {@code entry}（Atom 单条目根）/ {@code rss}（version 2.0 / 0.91 /
 * 0.92）/ {@code RDF}（RSS 1.0），其它（普通网页、非订阅 XML、缺 version 的 rss）一律
 * 同步失败——不再是「同步成功、零条目」。合法但为空的订阅（{@code <feed></feed>}）
 * 仍然成功。
 *
 * <p><b>宽容面与 quick-xml 对齐</b>：DOCTYPE 声明只是被跳过（RSS 0.91 规范自带的 DTD
 * 声明不成问题），预定义五个之外的实体引用（{@code &nbsp;} 这类网页风格写法）不当错误、
 * 原样留在文本里。合规订阅走严格解析，行为不变（见 {@link #parseTolerantly}）。
 *
 * <p><b>只认本地名不认前缀</b>（与 WebdavConnector 同一铁律）：rss: RDF 前缀、atom: 前缀、
 * 无前缀的裸 XML 都合法，按前缀硬匹配换一台服务端就「同步成功，零个条目」。
 * feed-rs 会给缺 id 的条目合成 id（链接+标题或随机 UUID）——那不是应用级稳定身份，
 * 这里照旧留空让链接兜底（ingest_sources.rs:583-587 注释原意）：解析层不给缺 id 的
 * 条目合成 id，身份只认 guid / 文章链接。
 */
public final class RssFeeds {

    private static final ObjectMapper JSON = new ObjectMapper();

    private RssFeeds() {
    }

    /** 一条观察（ingest_sources.rs:43-52 RssObservation 的 feed 判定子集）。 */
    public record Observation(String key, String title, String articleUrl, String summary,
                              String embeddedHtml, OffsetDateTime docTime) {
    }

    /** RSS_EXTERNAL_KEY_MAX_BYTES（ingest_sources.rs:478）。 */
    static final int RSS_EXTERNAL_KEY_MAX_BYTES = 4_096;

    /** 嵌入正文截断（ingest_sources.rs:602-607 truncate_utf8 2MiB）。 */
    private static final int MAX_EMBEDDED_BYTES = 2 * 1024 * 1024;

    /**
     * 解析 feed：体里第一个 {@code <} 或 {@code />} 分派 XML / JSON Feed（feed-rs
     * parser/mod.rs:150-157）；解析失败抛 IllegalArgumentException（文案
     * {@code Failed to parse feed: …}，同步任务按失败收尾）。
     */
    public static List<Observation> parse(byte[] bytes) {
        try {
            int marker = firstMarker(bytes);
            if (marker == '{') {
                return parseJsonFeed(bytes);
            }
            if (marker != '<') {
                throw noFeedRoot();
            }
            return parseXmlFeed(bytes);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to parse feed: " + e.getMessage(), e);
        }
    }

    /** feed-rs 的 peek 语义：体里第一个 {@code <} 或 {@code /}；都没有 → 0。 */
    private static int firstMarker(byte[] bytes) {
        for (byte b : bytes) {
            if (b == '<') {
                return '<';
            }
            if (b == '{') {
                return '{';
            }
        }
        return 0;
    }

    private static List<Observation> parseXmlFeed(byte[] bytes) throws Exception {
        Document doc;
        try {
            // 第一遍严格：DOCTYPE 一律不要——合规订阅在这一遍就过，后面的宽容面碰不到它
            doc = xmlParser(true).parse(new ByteArrayInputStream(bytes));
        } catch (SAXParseException strict) {
            doc = parseTolerantly(bytes);
        }
        Element root = doc.getDocumentElement();
        // 根元素按本地名分派（feed-rs 解析时丢前缀；parser/mod.rs:189-208 同一张表）
        String rootName = root.getLocalName() != null ? root.getLocalName() : root.getNodeName();
        List<Element> entries;
        switch (rootName) {
            case "feed" -> entries = children(root, "entry");
            // atom::parse_entry：根元素即单条目
            case "entry" -> entries = List.of(root);
            case "rss" ->
                // 有意比 feed-rs 宽（parser/mod.rs:194-201 只认 version 2.0 / 0.91 / 0.92）：
                // 省略 version 或写了别的版本号的订阅按 RSS 2.0 的 item 读毫无歧义，不该判成
                // 「不是订阅」——根元素是 rss 本身已经说明它是什么
                entries = children(root, "item");
            // RSS 1.0：RDF 大小写照原版（小写 rdf: 根不算）
            case "RDF" -> entries = children(root, "item");
            default -> throw noFeedRoot();
        }
        List<Observation> out = new ArrayList<>(entries.size());
        for (Element entry : entries) {
            Observation o = observe(entry);
            if (o != null) {
                out.add(o);
            }
        }
        return out;
    }

    /** ParseErrorKind::NoFeedRoot 的原文（parser/mod.rs:97）经 ingest_sources.rs:594 包壳。 */
    private static IllegalArgumentException noFeedRoot() {
        return new IllegalArgumentException(
                "Failed to parse feed: unable to parse feed: no root element");
    }

    /**
     * 严格那一遍没过才走这里——feed-rs 落在 quick-xml 上的两处宽容，严格解析器都判致命：
     * ① DOCTYPE 声明只是被跳过（事件循环里没有 DocType 分支，xml/mod.rs:277-346），RSS 0.91
     * 规范自带的 Netscape DTD 声明因此不成问题；② 实体引用不校验是否声明过，预定义五个
     * 之外的（{@code &nbsp;} 这类网页风格写法）原样留在文本里。做法是先按
     * {@link #neutralizeEntityRefs} 把内容位置上的这类引用改写成普通文本，再用「允许
     * DOCTYPE、但从不处理它」的解析器解析：外部 DTD 与外部实体永不加载，内容里也没有
     * 留下可展开的引用——不出网、点不着十亿笑话。两遍都不过报第二遍的错：那才是这份
     * 文档真正过不去的地方。
     */
    private static Document parseTolerantly(byte[] bytes) throws Exception {
        return xmlParser(false).parse(new ByteArrayInputStream(neutralizeEntityRefs(bytes)));
    }

    /**
     * namespace-aware、不展开 XInclude。{@code strict}：DOCTYPE 一律拒绝；否则允许写
     * DOCTYPE 但从不处理它——外部子集与外部实体都不加载，实体引用不展开。
     */
    private static DocumentBuilder xmlParser(boolean strict) throws ParserConfigurationException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", strict);
        if (!strict) {
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        }
        DocumentBuilder builder = factory.newDocumentBuilder();
        if (!strict) {
            // 双保险：真要来取外部子集/外部实体，给个空文档，绝不连网
            builder.setEntityResolver(
                    (publicId, systemId) -> new InputSource(new StringReader("")));
        }
        // 预期内的失败（订阅地址填错）只走同步记录与告警，不再往标准错误流打一行 [Fatal Error]
        builder.setErrorHandler(new DefaultHandler());
        return builder;
    }

    /** 未声明的实体引用最长认这么多字节（XML 名的合理上限；再长就不是引用，原样留着）。 */
    private static final int MAX_ENTITY_NAME_BYTES = 64;

    private static final byte[] AMP_SEMI = "amp;".getBytes(StandardCharsets.US_ASCII);

    /**
     * 把「内容位置」上预定义五个之外的具名实体引用改写成普通文本（{@code &nbsp;} →
     * {@code &amp;nbsp;}，解析后得到字面量 {@code &nbsp;}——quick-xml 留下的就是这个）。
     * 内容位置 = 元素文本与属性值；CDATA、注释、处理指令、DOCTYPE 内部的 {@code &}
     * 本来就不是引用，原样不动。只插入、不删改任何原字节，结构不可能被改坏。
     * UTF-16/32 的 ASCII 字节会落在别的字符里，按字节扫不安全——不改写（调用方照严格
     * 解析的错报）。有改写才返回新数组。
     */
    static byte[] neutralizeEntityRefs(byte[] bytes) {
        for (int i = 0; i < Math.min(4, bytes.length); i++) {
            if (bytes[i] == 0) {
                return bytes;
            }
        }
        Patch patch = new Patch(bytes);
        int i = 0;
        while (i < bytes.length) {
            int b = bytes[i] & 0xFF;
            if (b == '<') {
                int after = specialEnd(bytes, i);
                i = after > i ? after : scanTag(bytes, i, patch);
            } else if (b == '&') {
                i = scanRef(bytes, i, patch);
            } else {
                i++;
            }
        }
        return patch.emit();
    }

    /** {@code bytes[i] == '&'}：{@code &名字;} 且不是预定义的 → 在 & 后插 {@code amp;}。 */
    private static int scanRef(byte[] bytes, int i, Patch patch) {
        int j = i + 1;
        boolean numeric = j < bytes.length && bytes[j] == '#';
        if (numeric) {
            j++;
        }
        int start = j;
        while (j < bytes.length && j - start < MAX_ENTITY_NAME_BYTES && isNameByte(bytes[j])) {
            j++;
        }
        if (j == start || j >= bytes.length || bytes[j] != ';') {
            // 不是「&名字;」的形状：只越过这个 &，免得把普通的 & 越读越远
            return i + 1;
        }
        if (!numeric && !predefined(bytes, start, j)) {
            patch.insert(i + 1, AMP_SEMI);
        }
        return j + 1;
    }

    private static boolean isNameByte(byte b) {
        return b >= 'a' && b <= 'z' || b >= 'A' && b <= 'Z' || b >= '0' && b <= '9'
                || b == '_' || b == ':' || b == '-' || b == '.';
    }

    /** XML 预定义的五个（amp lt gt quot apos）——解析器自己认，不用改写。 */
    private static boolean predefined(byte[] bytes, int start, int end) {
        return switch (end - start) {
            case 2 -> matches(bytes, start, "lt") || matches(bytes, start, "gt");
            case 3 -> matches(bytes, start, "amp");
            case 4 -> matches(bytes, start, "quot") || matches(bytes, start, "apos");
            default -> false;
        };
    }

    private static boolean matches(byte[] bytes, int start, String name) {
        for (int k = 0; k < name.length(); k++) {
            if (bytes[start + k] != name.charAt(k)) {
                return false;
            }
        }
        return true;
    }

    /**
     * {@code bytes[i] == '<'} 且不是 CDATA/注释/处理指令/DOCTYPE：即开始或结束标签。
     * 引号里才是属性值，引用只可能出现在那里。
     */
    private static int scanTag(byte[] bytes, int i, Patch patch) {
        int j = i + 1;
        while (j < bytes.length) {
            int c = bytes[j] & 0xFF;
            if (c == '"' || c == '\'') {
                j = scanQuoted(bytes, j + 1, c, patch);
            } else if (c == '>') {
                return j + 1;
            } else {
                j++;
            }
        }
        return j;
    }

    /** 引号里的属性值：遇到闭引号返回其后的下标；到尾返回 length。 */
    private static int scanQuoted(byte[] bytes, int i, int quote, Patch patch) {
        while (i < bytes.length) {
            int c = bytes[i] & 0xFF;
            if (c == quote) {
                return i + 1;
            }
            i = c == '&' ? scanRef(bytes, i, patch) : i + 1;
        }
        return i;
    }

    /** {@code bytes[i] == '<'}：CDATA / 注释 / 处理指令 / DOCTYPE 返回其结束后的下标；不是则 -1。 */
    private static int specialEnd(byte[] bytes, int i) {
        int end;
        if (startsWith(bytes, i, "<!--")) {
            end = indexOf(bytes, i + 4, "-->");
            return end < 0 ? bytes.length : end + 3;
        }
        if (startsWith(bytes, i, "<![CDATA[")) {
            end = indexOf(bytes, i + 9, "]]>");
            return end < 0 ? bytes.length : end + 3;
        }
        if (startsWith(bytes, i, "<?")) {
            end = indexOf(bytes, i + 2, "?>");
            return end < 0 ? bytes.length : end + 2;
        }
        if (startsWith(bytes, i, "<!DOCTYPE")) {
            return doctypeEnd(bytes, i);
        }
        return -1;
    }

    /** DOCTYPE 到深度 0 的 {@code >} 为止：内部子集的 {@code [ ]} 计深，引号里的尖括号不算。 */
    private static int doctypeEnd(byte[] bytes, int i) {
        int depth = 0;
        int quote = 0;
        for (int j = i + 9; j < bytes.length; j++) {
            int c = bytes[j] & 0xFF;
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth = Math.max(0, depth - 1);
            } else if (c == '>' && depth == 0) {
                return j + 1;
            }
        }
        return bytes.length;
    }

    private static boolean startsWith(byte[] bytes, int i, String prefix) {
        if (i + prefix.length() > bytes.length) {
            return false;
        }
        return matches(bytes, i, prefix);
    }

    private static int indexOf(byte[] bytes, int from, String needle) {
        for (int i = Math.max(from, 0); i + needle.length() <= bytes.length; i++) {
            if (matches(bytes, i, needle)) {
                return i;
            }
        }
        return -1;
    }

    /** 改写缓冲：第一次要插入才分配，此前与没改写过一样零拷贝。 */
    private static final class Patch {
        private final byte[] src;
        private ByteArrayOutputStream out;
        private int copied;

        Patch(byte[] src) {
            this.src = src;
        }

        /** 把 {@code src[copied..at)} 原样抄过去，再插入 {@code insertion}。 */
        void insert(int at, byte[] insertion) {
            if (out == null) {
                out = new ByteArrayOutputStream(src.length + 64);
            }
            out.write(src, copied, at - copied);
            out.writeBytes(insertion);
            copied = at;
        }

        byte[] emit() {
            if (out == null) {
                return src;
            }
            out.write(src, copied, src.length - copied);
            return out.toByteArray();
        }
    }

    /**
     * JSON Feed（feed-rs parser/json/mod.rs）。JsonFeed 结构缺 {@code version}/
     * {@code title}/{@code items} 即拒；version 必须以 {@code https://jsonfeed.org/version/1}
     * 开头（JsonUnsupportedVersion）；条目字段非串即拒（serde_json 同——JSON Feed 规范
     * 允许数字 id，feed-rs 的 Option&lt;String&gt; 不收）。
     */
    private static List<Observation> parseJsonFeed(byte[] bytes) throws Exception {
        JsonNode root;
        try {
            // serde_json::from_reader 同样强制合法 UTF-8（与 ingest 包 StrictUtf8 同款 REPORT 解码）
            root = JSON.readTree(decodeStrictUtf8(bytes));
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException(
                    "Failed to parse feed: unable to parse JSON: invalid utf-8 sequence", e);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException(
                    "Failed to parse feed: unable to parse JSON: " + e.getMessage(), e);
        }
        if (!root.isObject()) {
            throw jsonError("invalid type: " + serdeKind(root) + ", expected struct JsonFeed");
        }
        // serde 阶段：缺键/类型错先于 convert() 的 version 前缀检查
        JsonNode version = requireText(root, "version");
        requireText(root, "title");
        JsonNode items = root.get("items");
        if (items == null) {
            throw jsonError("missing field `items`");
        }
        if (!items.isArray()) {
            throw jsonError("items: invalid type: " + serdeKind(items) + ", expected a sequence");
        }
        if (!version.asText().startsWith("https://jsonfeed.org/version/1")) {
            throw new IllegalArgumentException(
                    "Failed to parse feed: unsupported version: " + version.asText());
        }
        List<Observation> out = new ArrayList<>();
        for (JsonNode item : items) {
            if (!item.isObject()) {
                throw jsonError("items: invalid type: " + serdeKind(item)
                        + ", expected struct JsonItem");
            }
            Observation o = observeJson(item);
            if (o != null) {
                out.add(o);
            }
        }
        return out;
    }

    /**
     * JSON Feed 条目 → 观察（feed-rs json/mod.rs:158-199 handle_item + 应用层映射
     * ingest_sources.rs:589-635）：身份 id 优先、链接兜底；皆缺 = 没有稳定身份，跳过。
     */
    private static Observation observeJson(JsonNode item) {
        String id = optionalText(item, "id");
        String url = optionalText(item, "url");
        String externalUrl = optionalText(item, "external_url");
        String title = optionalText(item, "title");
        String contentHtml = optionalText(item, "content_html");
        String contentText = optionalText(item, "content_text");
        String summary = optionalText(item, "summary");
        OffsetDateTime published = optionalTimestamp(item, "date_published");
        OffsetDateTime updated = optionalTimestamp(item, "date_modified");

        String trimmedTitle = title != null && !title.trim().isEmpty() ? title.trim() : "untitled";
        // handle_item：content_html 成 content；没有 HTML 时 content_text 充 content；
        // 两者都有而 summary 缺时 content_text 顶 summary
        String embedded;
        String summaryText;
        if (contentHtml != null) {
            embedded = contentHtml.trim();
            summaryText = summary != null ? summary.trim()
                    : contentText != null ? contentText.trim() : "";
        } else {
            embedded = contentText != null ? contentText.trim() : null;
            summaryText = summary != null ? summary.trim() : "";
        }
        // article link：ji.url 先、ji.external_url 兜底，http/https 才要（rss_article_link）
        String articleUrl = httpUrl(url) ? url.trim()
                : httpUrl(externalUrl) ? externalUrl.trim() : null;
        String identity = id != null && !id.trim().isEmpty() ? id.trim() : articleUrl;
        if (identity == null || identity.trim().isEmpty()) {
            return null;
        }
        return new Observation(boundIdentity(identity), trimmedTitle, articleUrl, summaryText,
                boundEmbedded(embedded), published != null ? published : updated);
    }

    /** serde 阶段的条目字段：缺省/显式 null → 无值；非串即拒（Option&lt;String&gt; 语义）。 */
    private static String optionalText(JsonNode item, String field) {
        JsonNode node = item.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw jsonError(field + ": invalid type: " + serdeKind(node) + ", expected a string");
        }
        return node.asText();
    }

    /** date_published/date_modified：非串即拒；串但解析不动 → 无日期（feed-rs 的
     *  parse_timestamp_lenient 同样只返回 None，不报错）。 */
    private static OffsetDateTime optionalTimestamp(JsonNode item, String field) {
        JsonNode node = item.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw jsonError(field + ": invalid type: " + serdeKind(node)
                    + ", expected an RFC 3339 timestamp");
        }
        return parseTime(node.asText().trim());
    }

    private static JsonNode requireText(JsonNode obj, String field) {
        JsonNode node = obj.get(field);
        if (node == null) {
            throw jsonError("missing field `" + field + "`");
        }
        if (!node.isTextual()) {
            throw jsonError(field + ": invalid type: " + serdeKind(node) + ", expected a string");
        }
        return node;
    }

    /** JsonSerde 错误的包壳（parser/mod.rs:50 Display "unable to parse JSON: …"）。 */
    private static IllegalArgumentException jsonError(String reason) {
        return new IllegalArgumentException("Failed to parse feed: unable to parse JSON: " + reason);
    }

    /** serde 对 JSON 值的 Debug 形态（错误文案用）。 */
    private static String serdeKind(JsonNode node) {
        if (node.isNull()) {
            return "null";
        }
        if (node.isBoolean()) {
            return "boolean `" + node.booleanValue() + "`";
        }
        if (node.isIntegralNumber()) {
            return "integer `" + node.asText() + "`";
        }
        if (node.isNumber()) {
            return "floating point `" + node.asText() + "`";
        }
        if (node.isTextual()) {
            return "string \"" + node.asText() + "\"";
        }
        if (node.isArray()) {
            return "sequence";
        }
        return "map";
    }

    /** REPORT 严格解码：非法 UTF-8 字节不洗成 U+FFFD（serde_json 对字节流强制合法 UTF-8）。 */
    private static String decodeStrictUtf8(byte[] raw) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(raw))
                .toString();
    }

    private static Observation observe(Element entry) {
        String id = textOf(entry, "guid");
        if (id == null || id.isBlank()) {
            id = textOf(entry, "id");
        }
        String title = textOf(entry, "title");
        title = title == null || title.isBlank() ? "untitled" : title.trim();
        String articleUrl = articleLinkOf(entry);
        // identity：guid 优先、链接兜底；两者皆空 = 没有稳定身份，跳过
        String identity = id != null && !id.trim().isEmpty() ? id.trim()
                : articleUrl != null && !articleUrl.trim().isEmpty() ? articleUrl.trim() : null;
        if (identity == null || identity.isEmpty()) {
            return null;
        }
        String summary = orEmpty(textOf(entry, "description"));
        if (summary.isEmpty()) {
            summary = orEmpty(textOf(entry, "summary"));
        }
        String embedded = textOf(entry, "encoded");
        if (embedded == null || embedded.isBlank()) {
            embedded = textOf(entry, "content");
        }
        return new Observation(boundIdentity(identity), title, articleUrl, summary.trim(),
                boundEmbedded(embedded == null ? null : embedded.trim()), docTimeOf(entry));
    }

    /** 嵌入正文：空 → null；超 2MiB 按字节截断（ingest_sources.rs:602-607）。 */
    private static String boundEmbedded(String embedded) {
        if (embedded == null || embedded.isEmpty()) {
            return null;
        }
        if (embedded.getBytes(StandardCharsets.UTF_8).length > MAX_EMBEDDED_BYTES) {
            return truncateUtf8(embedded, MAX_EMBEDDED_BYTES);
        }
        return embedded;
    }

    /** article 链接：rel=alternate（或缺省）、type 不是 html/xhtml 的不要、http/https 才要。 */
    private static String articleLinkOf(Element entry) {
        List<Element> links = children(entry, "link");
        // RSS：<link>正文即地址</link>
        if (!links.isEmpty() && links.get(0).getTextContent() != null
                && !links.get(0).getTextContent().isBlank()) {
            String href = links.get(0).getTextContent().trim();
            return httpUrl(href) ? href : null;
        }
        // Atom：<link href=… rel=… type=…/>
        for (Element link : links) {
            String rel = link.getAttribute("rel");
            if (!rel.isEmpty() && !"alternate".equalsIgnoreCase(rel)) {
                continue;
            }
            String type = link.getAttribute("type");
            if (!type.isEmpty() && !type.equalsIgnoreCase("text/html")
                    && !type.equalsIgnoreCase("application/xhtml+xml")) {
                continue;
            }
            String href = link.getAttribute("href").trim();
            if (httpUrl(href)) {
                return href;
            }
        }
        return null;
    }

    private static boolean httpUrl(String url) {
        return url != null && (url.startsWith("http://") || url.startsWith("https://"));
    }

    /** >4096B 摘身份：绝不截断出版方的 GUID/URL（同前缀合并成一条），全量摘要保留身份材料。 */
    static String boundIdentity(String identity) {
        if (identity.getBytes(StandardCharsets.UTF_8).length <= RSS_EXTERNAL_KEY_MAX_BYTES) {
            return identity;
        }
        return "rss:v1:sha256:" + sha256Hex(identity.getBytes(StandardCharsets.UTF_8));
    }

    /** pubDate（RFC 1123/RFC 822 族）→ dc:date/published/updated（ISO 8601）；解析不了 null。 */
    private static OffsetDateTime docTimeOf(Element entry) {
        for (String field : new String[] {"pubDate", "published", "updated", "date"}) {
            String raw = textOf(entry, field);
            if (raw == null || raw.isBlank()) {
                continue;
            }
            OffsetDateTime t = parseTime(raw.trim());
            if (t != null) {
                return t;
            }
        }
        return null;
    }

    private static OffsetDateTime parseTime(String raw) {
        try {
            return OffsetDateTime.parse(raw);
        } catch (DateTimeParseException ignored) {
            // 继续
        }
        try {
            return OffsetDateTime.parse(raw,
                    DateTimeFormatter.RFC_1123_DATE_TIME.withLocale(Locale.US));
        } catch (DateTimeParseException ignored) {
            // 继续
        }
        // RFC 822 旧形（GMT 之外的军用时区缩写/无星期）——Zulu 兜底
        for (String zone : new String[] {"UT", "Z", "EST", "EDT", "CST", "CDT", "MST", "MDT",
            "PST", "PDT"}) {
            try {
                return OffsetDateTime.parse(raw.endsWith(" " + zone) ? raw.substring(0,
                        raw.length() - zone.length()) + "GMT"
                        : raw,
                        DateTimeFormatter.RFC_1123_DATE_TIME.withLocale(Locale.US));
            } catch (DateTimeParseException ignored) {
                // 试下一个
            }
        }
        return null;
    }

    // ---- DOM 小工具（本地名匹配，前缀无关） ----

    private static List<Element> children(Element element, String localName) {
        List<Element> out = new ArrayList<>();
        collect(element.getElementsByTagName("*"), localName, out);
        return out;
    }

    private static void collect(NodeList all, String localName, List<Element> out) {
        for (int i = 0; i < all.getLength(); i++) {
            org.w3c.dom.Node n = all.item(i);
            if (n instanceof Element e && localName.equals(e.getLocalName())) {
                out.add(e);
            }
        }
    }

    /** 第一个非空文本子元素（本地名匹配）。 */
    private static String textOf(Element entry, String localName) {
        NodeList all = entry.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            org.w3c.dom.Node n = all.item(i);
            if (n instanceof Element e && localName.equals(e.getLocalName())
                    && n.getTextContent() != null && !n.getTextContent().isBlank()) {
                return n.getTextContent();
            }
        }
        return null;
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    /** ingest_sources.rs:469-476 truncate_utf8（按字节截、不切断多字节字符）。 */
    static String truncateUtf8(String value, int maxBytes) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return value;
        }
        int end = maxBytes;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
            end--;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest(bytes)) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
