package tech.seexun.jknow.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * HTML → Markdown 的文本保真（原版是 htmd：按文档顺序输出所有文本，html.rs:490-514）。
 * 这里钉住三类此前会丢字/乱序的形状：
 * <ul>
 *   <li>块级子元素之间夹着的裸文本——仅订阅模式的 RSS 文档天然是这种（&lt;h1&gt;标题&lt;/h1&gt;
 *       &lt;p&gt;链接&lt;/p&gt; 后面直接跟条目摘要，SyncSourceJob 拼的），摘要此前整段不进正文；</li>
 *   <li>行内元素后面的字被挪到它前面（&lt;p&gt;见&lt;a&gt;文档&lt;/a&gt;了解详情。&lt;/p&gt;）；</li>
 *   <li>只含行内内容的容器丢掉自己前后的文字。</li>
 * </ul>
 */
class HtmlTextTests {

    private static String page(String body) throws IOException {
        return HtmlText.parse(("<html><body>" + body + "</body></html>")
                .getBytes(StandardCharsets.UTF_8)).strip();
    }

    @Test
    void bareTextAmongBlockChildrenIsKeptInDocumentOrder() throws IOException {
        String md = page("<h1>老式条目一</h1>\n<p><a href=\"https://example.com/a\">https://example.com/a</a></p>\n"
                + "这是条目摘要，只有一段。");
        assertEquals("""
                # 老式条目一

                [https://example.com/a](https://example.com/a)

                这是条目摘要，只有一段。""", md);
    }

    @Test
    void textAfterAnInlineChildStaysAfterIt() throws IOException {
        assertEquals("见[文档](https://example.com/docs)了解详情。",
                page("<p>见<a href=\"https://example.com/docs\">文档</a>了解详情。</p>"));
        assertEquals("## 第二[节](https://example.com/x)的标题",
                page("<h2>第二<a href=\"https://example.com/x\">节</a>的标题</h2>"));
    }

    @Test
    void aContainerOfInlineContentKeepsItsLeadingAndTrailingText() throws IOException {
        assertEquals("作者 张三，2026 年", page("<div>作者 <b>张三</b>，2026 年</div>"));
    }

    @Test
    void mixedContainerGroupsEachInlineRunAndWalksBlocksInOrder() throws IOException {
        String md = page("<section>导语<a href=\"https://example.com/x\">链接</a>。"
                + "<h2>小标题</h2><p>段落</p>收尾一句。</section>");
        assertEquals("""
                导语[链接](https://example.com/x)。

                ## 小标题

                段落

                收尾一句。""", md);
    }

    @Test
    void fragmentsKeepBareTextAndOrderToo() {
        assertEquals("见[文档](https://example.com/docs)了解详情。",
                HtmlText.fragment("<p>见<a href=\"https://example.com/docs\">文档</a>了解详情。</p>").strip());
        assertTrue(HtmlText.fragment("<h2>标题</h2><p>段</p>尾注").contains("尾注"), "片段里的裸文本同样不丢");
    }

    @Test
    void droppedControlsStayDroppedAndUnsafeLinksKeepOnlyAnchorText() throws IOException {
        assertEquals("继续阅读。",
                page("<p><script>track()</script>继续<a href=\"javascript:alert(1)\">阅读</a>。</p>"));
    }

    @Test
    void blockChildrenInsideAnInlineContextStayAPart() throws IOException {
        // 列表项里套着两个段落：文字都在，但两段之间要隔开
        assertEquals("- 一段\n\n- 第一段 第二段", page("<ul><li>一段</li><li><p>第一段</p><p>第二段</p></li></ul>"));
    }
}
