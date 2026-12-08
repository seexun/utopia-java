package tech.seexun.jknow.web.knowledge.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * feed 观察面单测（原版在 ingest_sources.rs:1233-1263 的内联测试 + feed-rs parser 行为）：
 * RSS 2.0 / Atom / RSS 1.0 / JSON Feed 四形解析、非订阅根元素报错（B1——普通网页不再
 * 「同步成功、零条目」）、合法空订阅成功、解析层不给缺 id 条目合成 id、超长身份全量
 * sha256 摘要、{@link SyncSourceJob#hasUsableRssContent} 三态（内嵌正文过质量门或
 * 有文章链接）。
 */
class RssFeedsTests {

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** refuse 的消息读取（null 兜底空串）。 */
    private static String refuse(String body) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> RssFeeds.parse(utf8(body)));
        return e.getMessage() == null ? "" : e.getMessage();
    }

    @Test
    void rss20ParsesObservations() {
        List<RssFeeds.Observation> obs = RssFeeds.parse(utf8("""
                <?xml version="1.0"?>
                <rss version="2.0"><channel>
                  <title>Ch</title>
                  <item>
                    <guid>g-1</guid>
                    <title>One</title>
                    <link>https://example.com/one</link>
                    <description>sum one</description>
                    <content:encoded xmlns:content="http://purl.org/rss/1.0/modules/content/"><![CDATA[<p>body one</p>]]></content:encoded>
                    <pubDate>Tue, 10 Mar 2026 08:00:00 GMT</pubDate>
                  </item>
                </channel></rss>"""));
        assertEquals(1, obs.size());
        RssFeeds.Observation o = obs.get(0);
        assertEquals("g-1", o.key(), "guid 优先作身份");
        assertEquals("One", o.title());
        assertEquals("https://example.com/one", o.articleUrl());
        assertEquals("sum one", o.summary());
        assertEquals("<p>body one</p>", o.embeddedHtml());
        assertEquals(OffsetDateTime.parse("2026-03-10T08:00:00Z").toInstant(),
                o.docTime().toInstant(), "pubDate（RFC 1123）进时间轴");
    }

    @Test
    void atomParsesObservations() {
        List<RssFeeds.Observation> obs = RssFeeds.parse(utf8("""
                <feed xmlns="http://www.w3.org/2005/Atom">
                  <entry>
                    <id>a-1</id>
                    <title>Atom One</title>
                    <link rel="alternate" type="text/html" href="https://example.com/atom-one"/>
                    <summary>atom sum</summary>
                    <content type="html">&lt;p&gt;atom body&lt;/p&gt;</content>
                    <published>2026-01-02T03:04:05Z</published>
                  </entry>
                </feed>"""));
        assertEquals(1, obs.size());
        RssFeeds.Observation o = obs.get(0);
        assertEquals("a-1", o.key());
        assertEquals("https://example.com/atom-one", o.articleUrl());
        assertEquals("atom sum", o.summary());
        assertEquals("<p>atom body</p>", o.embeddedHtml());
        assertEquals(OffsetDateTime.parse("2026-01-02T03:04:05Z").toInstant(),
                o.docTime().toInstant());
    }

    @Test
    void rss10RdfRootParsesObservations() {
        List<RssFeeds.Observation> obs = RssFeeds.parse(utf8("""
                <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                         xmlns="http://purl.org/rss/1.0/"
                         xmlns:dc="http://purl.org/dc/elements/1.1/">
                  <item rdf:about="https://example.com/r1">
                    <title>R1</title>
                    <link>https://example.com/r1</link>
                    <description>r1 sum</description>
                    <dc:date>2026-02-03T04:05:06Z</dc:date>
                  </item>
                </rdf:RDF>"""));
        assertEquals(1, obs.size());
        RssFeeds.Observation o = obs.get(0);
        assertEquals("https://example.com/r1", o.key(), "无 guid 以链接为身份（本地名匹配，前缀无关）");
        assertEquals("https://example.com/r1", o.articleUrl());
        assertEquals(OffsetDateTime.parse("2026-02-03T04:05:06Z").toInstant(),
                o.docTime().toInstant(), "dc:date 进时间轴");
    }

    @Test
    void jsonFeedParsesObservations() {
        List<RssFeeds.Observation> obs = RssFeeds.parse(utf8("""
                {
                  "version": "https://jsonfeed.org/version/1.1",
                  "title": "My Feed",
                  "items": [
                    {
                      "id": "jf-1",
                      "url": "https://example.com/j1",
                      "title": "J One",
                      "content_html": "<p>j body</p>",
                      "summary": "j sum",
                      "date_published": "2026-01-02T03:04:05Z"
                    },
                    {
                      "id": "jf-2",
                      "external_url": "https://example.com/j2",
                      "content_text": "plain text body"
                    },
                    {
                      "url": "https://example.com/j3"
                    }
                  ]
                }"""));
        assertEquals(3, obs.size());
        RssFeeds.Observation one = obs.get(0);
        assertEquals("jf-1", one.key(), "身份 id 优先");
        assertEquals("J One", one.title());
        assertEquals("https://example.com/j1", one.articleUrl());
        assertEquals("j sum", one.summary());
        assertEquals("<p>j body</p>", one.embeddedHtml());
        assertEquals(OffsetDateTime.parse("2026-01-02T03:04:05Z").toInstant(),
                one.docTime().toInstant(), "date_published 进时间轴");
        RssFeeds.Observation two = obs.get(1);
        assertEquals("jf-2", two.key());
        assertEquals("https://example.com/j2", two.articleUrl(), "url 缺 → external_url 兜底");
        assertEquals("", two.summary(), "无 HTML 时 content_text 充正文、不顶 summary");
        assertEquals("plain text body", two.embeddedHtml(), "无 HTML 时 content_text 充正文");
        RssFeeds.Observation three = obs.get(2);
        assertEquals("https://example.com/j3", three.key(), "无 id 以链接兜底");
        assertEquals("untitled", three.title(), "缺题回退 untitled");
        assertEquals("https://example.com/j3", three.articleUrl());
    }

    @Test
    void jsonFeedContentTextTopsSummaryWhenHtmlPresentWithoutSummary() {
        List<RssFeeds.Observation> obs = RssFeeds.parse(utf8("""
                {
                  "version": "https://jsonfeed.org/version/1",
                  "title": "f",
                  "items": [
                    {
                      "id": "x",
                      "content_html": "<p>html body</p>",
                      "content_text": "text body",
                      "summary": "explicit sum"
                    },
                    {
                      "id": "y",
                      "content_html": "<p>html body 2</p>",
                      "content_text": "text body 2"
                    }
                  ]
                }"""));
        assertEquals(2, obs.size());
        assertEquals("explicit sum", obs.get(0).summary(), "显式 summary 优先");
        assertEquals("<p>html body</p>", obs.get(0).embeddedHtml());
        assertEquals("text body 2", obs.get(1).summary(),
                "有 HTML 无 summary 时 content_text 顶 summary（feed-rs handle_item）");
        assertEquals("<p>html body 2</p>", obs.get(1).embeddedHtml());
    }

    // ==== B1：非订阅根元素 / 非订阅负载报错，空订阅成功 ====

    @Test
    void webPageRootIsRefused() {
        assertEquals("Failed to parse feed: unable to parse feed: no root element",
                refuse("<html><body><p>not a feed</p></body></html>"));
    }

    @Test
    void nonSubscriptionXmlRootIsRefused() {
        assertTrue(refuse("<?xml version=\"1.0\"?><catalog><book/></catalog>")
                .startsWith("Failed to parse feed: unable to parse feed: no root element"));
    }

    @Test
    void rssRootIsAcceptedWhateverTheVersionAttributeSays() {
        // 有意比 feed-rs 宽（parser/mod.rs:197-202 只认 2.0 / 0.91 / 0.92）：现实里有订阅
        // 省略 version 或写了别的版本号，按 RSS 2.0 的 item 读毫无歧义——移植版此前一直
        // 能解析它们，对齐不该让原本能用的订阅变成「不是订阅」
        List<RssFeeds.Observation> noVersion = RssFeeds.parse(utf8(
                "<rss><channel><item><guid>g</guid><title>t</title></item></channel></rss>"));
        assertEquals(1, noVersion.size());
        assertEquals("g", noVersion.get(0).key());
        assertEquals(1, RssFeeds.parse(utf8("<rss version=\"0.90\"><channel><item><guid>g</guid>"
                + "</item></channel></rss>")).size());
    }

    @Test
    void plainTextAndEmptyBodyAreRefused() {
        assertTrue(refuse("hello world")
                .startsWith("Failed to parse feed: unable to parse feed: no root element"));
        assertTrue(refuse("")
                .startsWith("Failed to parse feed: unable to parse feed: no root element"));
    }

    @Test
    void emptyFeedStillSucceeds() {
        assertTrue(RssFeeds.parse(utf8("<feed></feed>")).isEmpty(), "合法空订阅仍成功");
        assertTrue(RssFeeds.parse(utf8(
                "<rss version=\"2.0\"><channel><title>t</title></channel></rss>")).isEmpty());
    }

    // ==== 宽容面：feed-rs 的事件循环里没有 DocType 分支（声明只是被跳过），实体引用
    //      也不校验是否声明过——预定义五个之外的（网页风格的 &nbsp;）原样留在文本里
    //      （xml/mod.rs:277-346）。严格解析器这两处都判致命，合规订阅于是「同步失败」 ====

    @Test
    void doctypeDeclarationIsSkippedAndItsDtdIsNeverFetched() throws Exception {
        // RSS 0.91 规范本身就带 Netscape DTD 声明，原版明确支持 0.91（parser/mod.rs:198-201）
        AtomicInteger dtdHits = new AtomicInteger();
        HttpServer dtd = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        dtd.createContext("/rss-0.91.dtd", ex -> {
            dtdHits.incrementAndGet();
            ex.sendResponseHeaders(404, -1);
            ex.close();
        });
        dtd.start();
        try {
            String base = "http://127.0.0.1:" + dtd.getAddress().getPort();
            List<RssFeeds.Observation> obs = RssFeeds.parse(utf8("""
                    <?xml version="1.0"?>
                    <!DOCTYPE rss PUBLIC "-//Netscape Communications//DTD RSS 0.91//EN" "%s/rss-0.91.dtd">
                    <rss version="0.91"><channel>
                      <title>Legacy</title>
                      <item><title>Old one</title><link>https://example.com/old/1</link><description>d1</description></item>
                      <item><title>Old two</title><link>https://example.com/old/2</link><description>d2</description></item>
                    </channel></rss>""".formatted(base)));
            assertEquals(2, obs.size());
            assertEquals("https://example.com/old/1", obs.get(0).key(), "无 guid：链接兜底作身份");
            // 带 DOCTYPE 的规范网页（XHTML）照样判不是订阅，原因与不带声明时一致
            assertEquals("Failed to parse feed: unable to parse feed: no root element",
                    refuse("<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.0 Strict//EN\" \"" + base
                            + "/xhtml1-strict.dtd\"><html xmlns=\"http://www.w3.org/1999/xhtml\">"
                            + "<body><p>not a feed</p></body></html>"));
            assertEquals(0, dtdHits.get(), "外部 DTD 永不去取：不出网，也不被慢站点拖住");
        } finally {
            dtd.stop(0);
        }
    }

    @Test
    void undeclaredHtmlEntitiesAreKeptLiteral() {
        // 网页风格的描述里常混着 &nbsp; / &copy;：XML 里没声明就不是合法引用——quick-xml
        // 不校验、原样留在文本里；严格解析器当致命错误，整个订阅因此同步失败
        List<RssFeeds.Observation> obs = RssFeeds.parse(utf8("""
                <rss version="2.0"><channel><item>
                  <guid>g-lit</guid>
                  <title>A&nbsp;B &copy; 2026</title>
                  <description>x &lt; y &amp; z &nbsp; w &unknown; v &#20013; &#x6587; &not-a-ref; tail &amp;end</description>
                </item></channel></rss>"""));
        assertEquals(1, obs.size());
        assertEquals("A&nbsp;B &copy; 2026", obs.get(0).title());
        assertEquals("x < y & z &nbsp; w &unknown; v 中 文 &not-a-ref; tail &end", obs.get(0).summary(),
                "预定义五个与数字引用照常解析，其余按字面量留下");
    }

    @Test
    void entityLookingTextInsideCdataCommentsAndDoctypeIsNotRewritten() {
        // 改写只落在「内容位置」上：CDATA、注释、DOCTYPE 内部的 & 本来就不是引用，原样不动
        List<RssFeeds.Observation> obs = RssFeeds.parse(utf8("""
                <!DOCTYPE rss [ <!ENTITY declared "never expanded"> ]>
                <rss version="2.0"><channel><!-- &nbsp; in a comment -->
                  <item><guid>g-cdata</guid><title>t&nbsp;</title>
                    <description><![CDATA[code: a &nbsp; b &copy; ]]> tail</description>
                  </item></channel></rss>"""));
        assertEquals(1, obs.size());
        assertEquals("t&nbsp;", obs.get(0).title());
        assertEquals("code: a &nbsp; b &copy;  tail", obs.get(0).summary());
    }

    @Test
    void internalEntityDeclarationsAreNeverExpanded() {
        // 声明了内部实体也按字面量留下——从不展开，十亿笑话在这里根本点不着
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            List<RssFeeds.Observation> obs = RssFeeds.parse(utf8("""
                    <!DOCTYPE rss [ <!ENTITY a "&b;&b;&b;"> <!ENTITY b "&c;&c;&c;"> <!ENTITY c "boom"> ]>
                    <rss version="2.0"><channel><item><guid>g-ent</guid><title>&a;</title></item></channel></rss>"""));
            assertEquals("&a;", obs.get(0).title());
        });
    }

    @Test
    void malformedXmlStillFailsWithoutLeakingParserFeatureNames() {
        // 最常见的填错——把网页地址当订阅地址（网页几乎都带 DOCTYPE）：仍判不是订阅，
        // 但原因不该是解析器内部的功能名
        String message = refuse("""
                <!DOCTYPE html>
                <html lang="zh"><head><meta charset="utf-8"><title>News</title></head>
                <body><p>not a feed</p></body></html>""");
        assertTrue(message.startsWith("Failed to parse feed: "), message);
        assertFalse(message.contains("disallow-doctype-decl"), message);
        assertFalse(message.contains("org.apache"), message);
        assertTrue(refuse("<rss version=\"2.0\"><channel><item><title>unclosed</item></channel></rss>")
                .startsWith("Failed to parse feed: "), "真的不合规范的照旧报错");
    }

    @Test
    void lenientPassNeverLoadsTheExternalSubsetOrAnyExternalEntity() throws Exception {
        // 宽容那一遍允许了 DOCTYPE（原来是一律拒绝）：XXE 的几条老路必须都是断的——
        // 外部子集、内部子集里引用的外部参数实体、内容里引用的外部通用实体（后者改写后
        // 已是普通文本）。拿本机假服务器当「内网地址」：解析器一次都不该来取
        AtomicInteger hits = new AtomicInteger();
        List<String> fetched = Collections.synchronizedList(new ArrayList<>());
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", ex -> {
            hits.incrementAndGet();
            fetched.add(ex.getRequestURI().getPath());
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            List<RssFeeds.Observation> obs = RssFeeds.parse(utf8("""
                    <!DOCTYPE rss SYSTEM "%s/external.dtd" [
                      <!ENTITY %% remote SYSTEM "%s/param.dtd"> %%remote;
                      <!ENTITY xxe SYSTEM "%s/secret"> ]>
                    <rss version="2.0"><channel>
                      <item><guid>g-xxe</guid><title>&xxe;&nbsp;</title></item>
                    </channel></rss>""".formatted(base, base, base)));
            assertEquals("&xxe;&nbsp;", obs.get(0).title(), "外部实体按字面量留下，从不展开");
            assertEquals(List.of(), fetched, "外部子集 / 外部参数实体 / 外部通用实体：一个都不去取");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void utf16DocumentsAreNeverRewrittenBytewise() {
        // 按字节扫描对 UTF-16 不安全（ASCII 字节会落在别的字符里）：不改写，照严格解析的错报
        String body = "<rss version=\"2.0\"><channel><item><guid>g16</guid><title>a&nbsp;b</title>"
                + "</item></channel></rss>";
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> RssFeeds.parse(("\uFEFF" + body).getBytes(StandardCharsets.UTF_16LE)));
        assertTrue(e.getMessage().startsWith("Failed to parse feed: "), e.getMessage());
    }

    // ==== JSON Feed 结构校验（feed-rs JsonFeed/JsonItem 的 serde 语义） ====

    @Test
    void jsonFeedStructErrorsAreRefused() {
        assertEquals("Failed to parse feed: unable to parse JSON: missing field `version`",
                refuse("{}"));
        assertEquals("Failed to parse feed: unable to parse JSON: missing field `title`",
                refuse("{\"version\":\"https://jsonfeed.org/version/1\"}"));
        assertEquals("Failed to parse feed: unable to parse JSON: missing field `items`",
                refuse("{\"version\":\"https://jsonfeed.org/version/1\",\"title\":\"t\"}"));
        assertEquals("Failed to parse feed: unsupported version: https://jsonfeed.org/version/99",
                refuse("{\"version\":\"https://jsonfeed.org/version/99\",\"title\":\"t\",\"items\":[]}"));
        assertTrue(refuse("{\"version\":\"https://jsonfeed.org/version/1\",\"title\":\"t\","
                        + "\"items\":[{\"id\":1}]}").contains("id: invalid type: integer"),
                "数字 id 被拒（feed-rs JsonItem.id 是 Option<String>）");
        assertTrue(refuse("{\"version\":\"https://jsonfeed.org/version/1\",\"title\":\"t\","
                        + "\"items\":\"nope\"}").contains("items: invalid type: string"),
                "items 非数组被拒");
    }

    // ==== ingest_sources.rs:1233-1263 内联测试的等价用例 ====

    @Test
    void entryWithoutGuidOrLinkIsDroppedWithoutSynthesizedId() {
        // parser_leaves_missing_entry_ids_empty…：解析层不给缺 id 的条目合成 id——
        // 没链接就没身份，跳过；有链接以链接兜底
        String feed = "<rss version=\"2.0\"><channel><title>Test</title>"
                + "<link>https://example.com/</link><description>Test</description>"
                + "<item><title>Original</title><description>Summary</description></item>"
                + "</channel></rss>";
        assertTrue(RssFeeds.parse(utf8(feed)).isEmpty(), "无 guid 无 link → 不合成身份");
        String withLink = feed.replace("<item><title>Original</title>",
                "<item><link>https://example.com/article</link><title>Original</title>");
        List<RssFeeds.Observation> obs = RssFeeds.parse(utf8(withLink));
        assertEquals(1, obs.size());
        assertEquals("https://example.com/article", obs.get(0).key(), "链接兜底作身份");
    }

    @Test
    void overlongIdentityIsHashedWithoutPrefixCollisions() {
        // overlong_rss_identity_is_hashed…：4096B 同前缀异尾的两条身份 → 全量 sha256
        // 摘要（rss:v1:sha256: 前缀），互不相同且短于上限
        String first = "a".repeat(RssFeeds.RSS_EXTERNAL_KEY_MAX_BYTES) + "-one";
        String second = "a".repeat(RssFeeds.RSS_EXTERNAL_KEY_MAX_BYTES) + "-two";
        String firstBound = RssFeeds.boundIdentity(first);
        String secondBound = RssFeeds.boundIdentity(second);
        assertNotEquals(firstBound, secondBound, "前缀截断会把两条合并——摘要不会");
        assertTrue(firstBound.startsWith("rss:v1:sha256:"));
        assertTrue(firstBound.length() < RssFeeds.RSS_EXTERNAL_KEY_MAX_BYTES);
    }

    @Test
    void hasUsableRssContentNeedsEmbeddedQualityOrArticleLink() {
        // summary_only_does_not_make_an_rss_entry_hydratable…：只有摘要（质量门不过）且
        // 无链接不可补全；有链接即可；内嵌正文过质量门即可（无需链接）
        String substantive = "<p>" + ("alpha beta gamma delta epsilon zeta eta theta iota kappa "
                + "lambda mu nu xi omicron pi rho sigma tau upsilon phi chi psi omega ")
                .repeat(4) + "</p>";
        assertFalse(SyncSourceJob.hasUsableRssContent(new RssFeeds.Observation(
                        "k", "t", null, "short summary", null, null)),
                "无内嵌正文无链接 → 不可用");
        assertTrue(SyncSourceJob.hasUsableRssContent(new RssFeeds.Observation(
                        "k", "t", "https://example.com/a", "short summary", null, null)),
                "有文章链接即可用");
        assertTrue(SyncSourceJob.hasUsableRssContent(new RssFeeds.Observation(
                        "k", "t", null, "short summary", substantive, null)),
                "内嵌正文过质量门即可用");
    }
}
