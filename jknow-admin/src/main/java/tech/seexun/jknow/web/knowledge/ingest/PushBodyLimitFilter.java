package tech.seexun.jknow.web.knowledge.ingest;

import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.ReadListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import tech.seexun.jknow.common.AppException;

/**
 * 推送面请求体硬帽（审计 D-7 收口，对齐旧仓库 api/mod.rs:491-500）：
 * <ul>
 * <li>{@code POST /api/v1/sources/{id}/ingest} 与 {@code POST /api/v1/kbs/{kb}/ingest}
 *     上限 2 MiB（axum 0.8 DefaultBodyLimit 缺省值，超过回 413）；</li>
 * <li>{@code POST /api/v1/sources/{id}/statements} 上限 256 KiB（4×65536——原版在该路由
 *     层压 {@code DefaultBodyLimit::max(4 * STATEMENTS_MAX_BYTES)}，超过回 413；门口的
 *     64 KiB 判定仍是 422，见 {@link StatementsContract}）。</li>
 * </ul>
 *
 * <p><b>内存有界</b>：超限请求不许先整个读进内存再判断。先看 Content-Length 头直接拒；
 * 没有/不超再以「最多读到上限 + 1 字节」的方式读体，读满即拒——任何时候单请求最多缓冲
 * 上限 + 1 字节。入口在 servlet 链最前（HIGHEST_PRECEDENCE，先于 RepeatableFilter 的
 * 整体缓冲），三条路径上的响应体一律换成上限内的缓冲副本（JSON 之外的 Content-Type
 * 也照限——两条推送路由收 {@code byte[]}，不挑 Content-Type）。
 *
 * <p>413 响应体沿用本项目错误形状 {@code {"error": …}}（AppException.PAYLOAD_TOO_LARGE；
 * axum 原版是纯文本 "Failed to buffer the request body"，形状差异已记录）。注意本 Filter
 * 在安全链之前：三条路径的超限请求 413 先于 401/404——与 Rust 一致（axum 的体提取先于
 * handler 内的鉴权），KB 级 ingest 原版鉴权先于体提取、这里统一 413 先行（边缘分叉）。
 */
public class PushBodyLimitFilter implements Filter {

    /** api 推送与 KB 级 ingest：2 MiB（axum 0.8 缺省体上限）。 */
    static final int PUSH_MAX_BYTES = 2 * 1024 * 1024;

    /** statements 路由硬帽：4 × STATEMENTS_MAX_BYTES（mod.rs:493-500）。 */
    static final int STATEMENTS_ROUTE_MAX_BYTES = 4 * StatementsContract.MAX_BYTES;

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    @Override
    public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        if (!(req instanceof HttpServletRequest request)
                || !(res instanceof HttpServletResponse response)) {
            chain.doFilter(req, res);
            return;
        }
        int limit = limitOf(request);
        if (limit < 0) {
            chain.doFilter(req, res);
            return;
        }
        // 第一刀：Content-Length 超帽直接拒，一个字节都不读
        long declared = request.getContentLengthLong();
        if (declared > limit) {
            reject(response);
            return;
        }
        // 第二刀：最多读上限 + 1 字节——读满即超限（不必知道真实体积，内存有界）。
        // 缓冲按声明长度起步、长度未知时从小块起翻倍增长：小推送不必每次都占 2MiB
        int cap = declared >= 0 ? (int) Math.min(declared + 1, limit + 1L) : Math.min(8192, limit + 1);
        byte[] buffer = new byte[cap];
        int filled = 0;
        try (InputStream in = request.getInputStream()) {
            while (true) {
                if (filled == buffer.length) {
                    if (buffer.length > limit) {
                        break; // 读满上限 + 1 字节
                    }
                    buffer = java.util.Arrays.copyOf(buffer, Math.min(limit + 1, buffer.length * 2));
                }
                int n = in.read(buffer, filled, buffer.length - filled);
                if (n < 0) {
                    break;
                }
                filled += n;
            }
        }
        if (filled > limit) {
            reject(response);
            return;
        }
        byte[] body = new byte[filled];
        System.arraycopy(buffer, 0, body, 0, filled);
        chain.doFilter(new BoundedBodyRequest(request, body), res);
    }

    /** 三条推送路由的体上限；其余请求 -1 放行。段数对齐路由（URI 即路径，context-path 为 /）。 */
    private static int limitOf(HttpServletRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return -1;
        }
        String uri = request.getRequestURI();
        // 路径里的矩阵参数（/ingest;x=1、/{id};v=2/ingest）：框架路由时会剥掉再匹配，
        // 这里同样剥掉——否则这种写法能绕开体上限
        uri = uri.replaceAll(";[^/]*", "");
        if (matches(uri, "/api/v1/sources/", "/ingest")
                || matches(uri, "/api/v1/kbs/", "/ingest")) {
            return PUSH_MAX_BYTES;
        }
        if (matches(uri, "/api/v1/sources/", "/statements")) {
            return STATEMENTS_ROUTE_MAX_BYTES;
        }
        return -1;
    }

    /** {@code prefix + 一段 + suffix}（中间段不再含 /），对应 {id}/{kb} 两个路径变量。 */
    private static boolean matches(String uri, String prefix, String suffix) {
        if (!uri.startsWith(prefix) || !uri.endsWith(suffix)) {
            return false;
        }
        int middleStart = prefix.length();
        int middleEnd = uri.length() - suffix.length();
        return middleEnd > middleStart
                && uri.indexOf('/', middleStart, middleEnd - middleStart) < 0;
    }

    /** 413：本项目错误形状（AppExceptionHandler 同款 {"error": …}；Filter 层抛不出
     *  RestControllerAdvice，就地写）。 */
    private static void reject(HttpServletResponse response) throws IOException {
        // servlet API 的历史命名：SC_REQUEST_ENTITY_TOO_LARGE = 413
        response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        ObjectNode body = JSON.createObjectNode();
        body.put("error", AppException.PAYLOAD_TOO_LARGE.getMessage());
        response.getWriter().write(body.toString());
    }

    /** 上限内缓冲副本：下游（RepeatableFilter/消息转换器）只读这份，不再触原始流。 */
    private static final class BoundedBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        BoundedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream bais = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return bais.read();
                }

                @Override
                public int available() {
                    return bais.available();
                }

                @Override
                public boolean isFinished() {
                    return bais.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener readListener) {
                    // 非异步面，不参与
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(),
                    StandardCharsets.UTF_8));
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }
    }
}
