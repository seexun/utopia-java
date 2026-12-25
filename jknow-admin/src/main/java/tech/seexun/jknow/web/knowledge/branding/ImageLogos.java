package tech.seexun.jknow.web.knowledge.branding;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import tech.seexun.jknow.common.AppException;

/**
 * logo 上传的内容检查：按字节认出 PNG 或 SVG；SVG 只收「静态图形」这一个子集。
 *
 * <p>logo 会以本站同源地址原样发回浏览器——{@code <img>} 里用，直接打开地址也看得到。
 * 所以带得了行为的东西一律不收：脚本、事件属性、外链、动画、处理指令、内嵌的别的网页。
 * 收不收在服务端按内容判，不看上传时自报的类型。原系统没有这一层（logo 是写死的资源）。
 */
final class ImageLogos {

    /** 上限：logo 是 32 像素级的小图，200 KB 足够，也免得把大文件存进库。 */
    static final int MAX_BYTES = 200 * 1024;
    static final String SVG = "image/svg+xml";
    static final String PNG = "image/png";

    private static final byte[] PNG_SIGNATURE = {
        (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A
    };

    /** SVG 里画静态图形的元素。fe* 一族（滤镜原语）与它们的容器 filter 按名放行；其余一律不收。 */
    private static final Set<String> STATIC_ELEMENTS = Set.of(
            "svg", "g", "path", "circle", "ellipse", "rect", "line", "polyline", "polygon",
            "defs", "linearGradient", "radialGradient", "stop", "clipPath", "mask", "pattern",
            "marker", "symbol", "use", "title", "desc", "style", "text", "tspan", "image", "filter");

    /** 属性值与文本里不许出现的东西：脚本项目、远程地址、内嵌网页。 */
    private static final Pattern SCRIPT_OR_REMOTE = Pattern.compile(
            "javascript:|vbscript:|data:text/|https?://");

    /** 样式里的 url()：只许指向本文档里的片段（#id）。 */
    private static final Pattern CSS_URL = Pattern.compile("url\\(\\s*['\"]?\\s*(.)", Pattern.CASE_INSENSITIVE);

    private ImageLogos() {
    }

    /** 认类型；认不出、过大、带行为，都是 422（code 见各分支）。 */
    static String mediaTypeOf(byte[] bytes) {
        if (bytes.length > MAX_BYTES) {
            throw AppException.invalid("branding_logo_too_large", "logo must be at most 200 KB");
        }
        if (bytes.length >= PNG_SIGNATURE.length
                && ByteBuffer.wrap(bytes, 0, PNG_SIGNATURE.length).equals(
                        ByteBuffer.wrap(PNG_SIGNATURE))) {
            return PNG;
        }
        if (looksLikeSvg(bytes)) {
            checkSvg(bytes);
            return SVG;
        }
        throw AppException.invalid("branding_logo_type", "logo must be an SVG or PNG image");
    }

    private static boolean looksLikeSvg(byte[] bytes) {
        // 只看开头一小段：去 BOM、去空白后以 < 起头，且很快出现 <svg
        String head = new String(bytes, 0, Math.min(bytes.length, 2048), StandardCharsets.ISO_8859_1);
        if (head.startsWith("\uFEFF")) {
            head = head.substring(1);
        }
        head = head.stripLeading();
        return head.startsWith("<") && head.toLowerCase(Locale.ROOT).contains("<svg");
    }

    private static void checkSvg(byte[] bytes) {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        // DTD 与外部实体整个关掉：logo 里没有它们的用处，只会在解析器上开口子
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, Boolean.FALSE);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, Boolean.FALSE);
        factory.setProperty(XMLInputFactory.IS_COALESCING, Boolean.TRUE);
        // 先按 UTF-8 严格解一遍：解不出（别的编码、二进制垃圾）直接拒，不让解析器去猜
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes));
        } catch (CharacterCodingException e) {
            throw unsafe("logo is not UTF-8");
        }
        try {
            XMLStreamReader r = factory.createXMLStreamReader(new ByteArrayInputStream(bytes));
            boolean rootSeen = false;
            while (r.hasNext()) {
                switch (r.next()) {
                    case XMLStreamConstants.START_ELEMENT -> {
                        // SVG 是 XML：元素名区分大小写（linearGradient、clipPath、feGaussianBlur）
                        String name = r.getLocalName();
                        if (!rootSeen && !"svg".equals(name)) {
                            throw unsafe("logo must be an <svg> document");
                        }
                        rootSeen = true;
                        if (!STATIC_ELEMENTS.contains(name) && !name.startsWith("fe")) {
                            throw unsafe("logo contains <" + name + ">");
                        }
                        checkAttributes(r);
                    }
                    case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> checkText(r.getText());
                    case XMLStreamConstants.PROCESSING_INSTRUCTION, XMLStreamConstants.DTD,
                         XMLStreamConstants.ENTITY_REFERENCE -> throw unsafe(
                                 "logo contains a processing instruction, DTD or entity");
                    default -> {
                        // 开始文档、结束元素、注释、空白：与安全无关
                    }
                }
            }
        } catch (XMLStreamException e) {
            throw unsafe("logo is not well-formed XML");
        }
    }

    private static void checkAttributes(XMLStreamReader r) {
        for (int i = 0; i < r.getAttributeCount(); i++) {
            String attr = r.getAttributeLocalName(i).toLowerCase(Locale.ROOT);
            String value = r.getAttributeValue(i);
            if (attr.startsWith("on")) {
                throw unsafe("logo contains the event attribute " + attr);
            }
            if (SCRIPT_OR_REMOTE.matcher(value.toLowerCase(Locale.ROOT)).find()) {
                throw unsafe("logo attribute " + attr + " points outside the document");
            }
            if ("href".equals(attr) || "src".equals(attr)) {
                // 只许引本文档里的片段，或内嵌的图片数据
                if (!(value.startsWith("#") || value.startsWith("data:image/"))) {
                    throw unsafe("logo attribute " + attr + " points outside the document");
                }
            }
        }
    }

    private static void checkText(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        if (SCRIPT_OR_REMOTE.matcher(lower).find()) {
            throw unsafe("logo text contains a script or a remote address");
        }
        // <style> 里的 url()：捕获组是目标的首个字符，不是 # 就是在往外引
        Matcher m = CSS_URL.matcher(text);
        while (m.find()) {
            if (!"#".equals(m.group(1))) {
                throw unsafe("logo style refers to something outside the document");
            }
        }
    }

    private static AppException unsafe(String message) {
        return AppException.invalid("branding_logo_unsafe", message);
    }
}
