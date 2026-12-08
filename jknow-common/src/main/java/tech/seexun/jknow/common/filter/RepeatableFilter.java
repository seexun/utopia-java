package tech.seexun.jknow.common.filter;

import java.io.IOException;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import tech.seexun.jknow.common.utils.StringUtils;

/**
 * Repeatable 过滤器
 *
 * @author jknow
 */

public class RepeatableFilter implements Filter
{
    @Override
    public void init(FilterConfig filterConfig) throws ServletException
    {

    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException
    {
        ServletRequest requestWrapper = null;
        if (request instanceof HttpServletRequest
                && !isPushRoute((HttpServletRequest) request)
                && StringUtils.startsWithIgnoreCase(request.getContentType(), MediaType.APPLICATION_JSON_VALUE))
        {
            requestWrapper = new RepeatedlyRequestWrapper((HttpServletRequest) request, response);
        }
        if (null == requestWrapper)
        {
            chain.doFilter(request, response);
        }
        else
        {
            chain.doFilter(requestWrapper, response);
        }
    }

    /**
     * 推送面三条路由（sources/{id}/ingest、sources/{id}/statements、kbs/{kb}/ingest）不走
     * 可重复包装：{@link RepeatedlyRequestWrapper} 的「读流→解码→回写 UTF-8」会把非法
     * 字节洗成 U+FFFD、把多行体压平，body 长度与声明的 Content-Length 随之不符——消息
     * 转换器（ByteArrayHttpMessageConverter 按 Content-Length readNBytes）就按声明长度
     * 截读，坏字节请求在包装层被变形后才到业务层。推送路由的字节必须原样到达 controller：
     * 体上限与有界缓冲由 PushBodyLimitFilter（servlet 链最前）负责，非法 UTF-8 由业务层
     * 的严格解码拒绝（审计 D-8 收口）。
     */
    private boolean isPushRoute(HttpServletRequest request)
    {
        if (!"POST".equalsIgnoreCase(request.getMethod()))
        {
            return false;
        }
        // 路径里的矩阵参数（/ingest;x=1）同 PushBodyLimitFilter 的处理：框架路由时会剥掉
        // 再匹配，这里也剥掉，两条过滤器的路由判定才是同一个
        String uri = request.getRequestURI().replaceAll(";[^/]*", "");
        return matchesPushRoute(uri, "/api/v1/sources/", "/ingest")
                || matchesPushRoute(uri, "/api/v1/sources/", "/statements")
                || matchesPushRoute(uri, "/api/v1/kbs/", "/ingest");
    }

    /** {@code prefix + 一段 + suffix}（中间段不再含 /），对应 {id}/{kb} 路径变量。 */
    private static boolean matchesPushRoute(String uri, String prefix, String suffix)
    {
        if (!uri.startsWith(prefix) || !uri.endsWith(suffix))
        {
            return false;
        }
        int middleStart = prefix.length();
        int middleEnd = uri.length() - suffix.length();
        return middleEnd > middleStart
                && uri.indexOf('/', middleStart, middleEnd - middleStart) < 0;
    }

    @Override
    public void destroy()
    {

    }
}
