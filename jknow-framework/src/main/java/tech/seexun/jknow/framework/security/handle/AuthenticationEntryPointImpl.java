package tech.seexun.jknow.framework.security.handle;

import java.io.IOException;
import java.io.Serializable;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.JSON;
import tech.seexun.jknow.common.constant.HttpStatus;
import tech.seexun.jknow.common.core.domain.AjaxResult;
import tech.seexun.jknow.common.utils.ServletUtils;
import tech.seexun.jknow.common.utils.StringUtils;

/**
 * 认证失败处理类 返回未授权
 *
 * <p>分流（M17）：对接外部系统的知识接口（/api/**）要真实状态码——未登录回真 401 +
 * 知识契约体 {"error":"Not signed in or invalid credentials"}，监控与 MCP/JSON-RPC
 * 客户端不再被 200 骗到；若依自己的接口保持 HTTP 200 + {"msg","code":401} 的原形状。
 * 与 PersonalTokenAuthFilter 的先后：pt- 凭据失效由过滤器直接写 401 不进本入口，
 * 这里只接「走到若依链仍无凭据」的请求。
 *
 * @author jknow
 */
@Component
public class AuthenticationEntryPointImpl implements AuthenticationEntryPoint, Serializable
{
    private static final long serialVersionUID = -8970718410437077606L;

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException e)
            throws IOException
    {
        if (request.getRequestURI().startsWith("/api/"))
        {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json");
            response.setCharacterEncoding("utf-8");
            response.getWriter().print("{\"error\":\"Not signed in or invalid credentials\"}");
            return;
        }
        int code = HttpStatus.UNAUTHORIZED;
        String msg = StringUtils.format("请求访问：{}，认证失败，无法访问系统资源", request.getRequestURI());
        ServletUtils.renderString(response, JSON.toJSONString(AjaxResult.error(code, msg)));
    }
}
