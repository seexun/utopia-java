package tech.seexun.jknow.web.knowledge.err;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tech.seexun.jknow.common.exception.base.BaseException;
import tech.seexun.jknow.common.utils.spring.SpringUtils;

/** 错误形状对齐（2026-11-23 批）：未知路由 404 与若依 BaseException 族分流的双 handler 钉形状。 */
class AppExceptionHandlerShapeTests {

    private final AppExceptionHandler handler = new AppExceptionHandler(new ObjectMapper());

    @BeforeAll
    static void bootstrapMessageUtils() {
        // BaseException.getMessage() 走 MessageUtils → SpringUtils 静态 beanFactory，
        // 纯单测无 Spring 上下文时为 null（NPE）——借 SpringUtils 专为非 Spring 环境留的
        // 入口注册真实 i18n/messages 束，测试即钉线上字面量（user.password.not.match=用户不存在/密码错误）。
        // 用裸 DefaultListableBeanFactory：StaticApplicationContext 构造即内置 StaticMessageSource，
        // 同名 'messageSource' 单例注册会撞车。
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        ReloadableResourceBundleMessageSource messages = new ReloadableResourceBundleMessageSource();
        messages.setBasename("classpath:i18n/messages");
        // 镜像生产：Boot 自动配置默认 UTF-8 读 properties；不设则按 ISO-8859-1 读出 mojibake
        messages.setDefaultEncoding("UTF-8");
        beanFactory.registerSingleton("messageSource", messages);
        new SpringUtils().postProcessBeanFactory(beanFactory);
    }

    @Test
    void unknownRouteIs404NotJsonInternalError() {
        // Spring Framework 7.0.x 实况：构造器三参 (HttpMethod, resourcePath, servletContextPath)
        // （简报骨架的两参构造在该版本不存在，testCompile 红灯时报错校准）
        var res = handler.noRoute(
                new NoResourceFoundException(org.springframework.http.HttpMethod.GET, "/api/v1/nonexistent", ""));
        assertEquals(HttpStatus.NOT_FOUND, res.getStatusCode());
        assertEquals("{\"error\":\"Not found\"}", res.getBody());
    }

    @Test
    void ruoyiUserExceptionFamilyGoesBackAsMsgCode() {
        // 登录链仍在抛的 BaseException 族代表（验证码异常已随验证码一起退役）
        var res = handler.service(new tech.seexun.jknow.common.exception.user.UserPasswordNotMatchException());
        assertEquals(HttpStatus.OK, res.getStatusCode());
        // msg 字面量实测（jknow-admin/src/main/resources/i18n/messages.properties:4）：
        // user.password.not.match=用户不存在/密码错误
        String body = res.getBody();
        assertTrue(body != null && body.contains("\"msg\":\"用户不存在/密码错误\"") && body.contains("\"code\":500"),
                "shape must be {\"msg\":\"用户不存在/密码错误\",\"code\":500}, got: " + body);
    }

    /**
     * 若依业务异常与 BaseException 族同一个形状。登录输错密码走这条——SysLoginService.login
     * 把 UserPasswordNotMatchException 重新包成 ServiceException；此前落 Exception 兜底，
     * 页面只看到「系统接口500异常」（2026-12-11 去掉登录验证码后暴露）。
     */
    @Test
    void ruoyiServiceExceptionGoesBackAsMsgCodeNotInternalError() {
        var res = handler.ruoyiService(new tech.seexun.jknow.common.exception.ServiceException("用户不存在/密码错误"));
        assertEquals(HttpStatus.OK, res.getStatusCode());
        assertEquals("{\"msg\":\"用户不存在/密码错误\",\"code\":500}", res.getBody());
    }

    /**
     * 客户端断开（SSE 事件流随浏览器离开页面断掉）不算未处理异常：DEBUG 记录、
     * 不写响应体、不是 500。异常形状照 sys-error.log 实测构造——容器错误通知包成的
     * AsyncRequestNotUsableException（"Servlet container error notification for
     * disconnected client"），根因是 SSE 写上的断管一族 IOException（Windows 实文案）。
     */
    @Test
    void disconnectedSseClientIsQuietNotAnInternalError() {
        var cause = new java.io.IOException("你的主机中的软件中止了一个已建立的连接");
        var e = new org.springframework.web.context.request.async.AsyncRequestNotUsableException(
                "Servlet container error notification for disconnected client", cause);
        var res = handler.clientDisconnected(e);
        assertEquals(HttpStatus.OK, res.getStatusCode());
        assertNull(res.getBody(), "响应已不可用，不写响应体");
    }

    // —— 若依控制器侧的入参 / 运行时异常出口（M4/M5 批，B 组）——
    // 本类的兜底优先于若依 GlobalExceptionHandler，下面这些在那边各有出口的异常此前
    // 统统落成 500 {"error":"Internal server error"}；分界用请求 URI（/api/** 走知识契约）。

    private static org.springframework.mock.web.MockHttpServletRequest request(String uri) {
        var req = new org.springframework.mock.web.MockHttpServletRequest();
        req.setRequestURI(uri);
        return req;
    }

    /** 表单校验失败（MethodArgumentNotValidException 是 BindException 子类）→ 若依形状。 */
    @Test
    void ruoyiValidationFailureGoesBackAsMsgCode() {
        var bind = new org.springframework.validation.BindException(new Object(), "dept");
        bind.addError(new org.springframework.validation.FieldError("dept", "deptName", "部门名称不能为空"));
        var res = handler.ruoyiValidation(bind);
        assertEquals(HttpStatus.OK, res.getStatusCode());
        assertEquals("{\"msg\":\"部门名称不能为空\",\"code\":500}", res.getBody());
    }

    /** 缺 multipart 的文件 part → 若依形状可读提示。 */
    @Test
    void missingMultipartPartGoesBackAsMsgCode() {
        var res = handler.missingPart(
                new org.springframework.web.multipart.support.MissingServletRequestPartException("file"));
        assertEquals(HttpStatus.OK, res.getStatusCode());
        assertEquals("{\"msg\":\"缺少上传文件[file]\",\"code\":500}", res.getBody());
    }

    /** 类型不匹配：若依接口照它的文案回 msg/code。 */
    @Test
    void typeMismatchOnRuoyiFaceGoesBackAsMsgCode() {
        var e = new org.springframework.web.method.annotation.MethodArgumentTypeMismatchException(
                "abc", Long.class, "userId", null, new java.lang.NumberFormatException("abc"));
        var res = handler.typeMismatch(e, request("/system/user/abc"));
        assertEquals(HttpStatus.OK, res.getStatusCode());
        assertTrue(res.getBody().contains("参数[userId]要求类型为：'java.lang.Long'")
                && res.getBody().contains("\"code\":500"), "got: " + res.getBody());
    }

    /** 类型不匹配：知识接口 400 + {"error","code":"bad_request"}（M5，不再 500）。 */
    @Test
    void typeMismatchOnKnowledgeFaceGoesBackAs400BadRequest() {
        var e = new org.springframework.web.method.annotation.MethodArgumentTypeMismatchException(
                "not-a-uuid", java.util.UUID.class, "kbId", null, new IllegalArgumentException("x"));
        var res = handler.typeMismatch(e, request("/api/v1/kbs/not-a-uuid/documents"));
        assertEquals(HttpStatus.BAD_REQUEST, res.getStatusCode());
        assertTrue(res.getBody().contains("\"code\":\"bad_request\""), "got: " + res.getBody());
    }

    /** 其余运行时异常：若依接口回它的 RuntimeException 出口形状。 */
    @Test
    void runtimeExceptionOnRuoyiFaceGoesBackAsMsgCode() {
        var res = handler.ruoyiRuntime(new IllegalStateException("部门层级数据损坏"),
                request("/system/dept"));
        assertEquals(HttpStatus.OK, res.getStatusCode());
        assertEquals("{\"msg\":\"部门层级数据损坏\",\"code\":500}", res.getBody());
    }

    /** 其余运行时异常：知识接口保持 500 {"error":"Internal server error"} 契约。 */
    @Test
    void runtimeExceptionOnKnowledgeFaceStaysInternalError() {
        var res = handler.ruoyiRuntime(new IllegalStateException("boom"), request("/api/v1/me/tokens"));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, res.getStatusCode());
        assertEquals("{\"error\":\"Internal server error\"}", res.getBody());
    }

    /** 缺查询参数：知识接口保持 400 文本契约；若依接口回 msg/code。 */
    @Test
    void missingQueryParamSplitsByFace() {
        var e = new org.springframework.web.bind.MissingServletRequestParameterException("q", "String");
        var knowledge = handler.missingParam(e, request("/api/v1/kbs/00000000-0000-0000-0000-000000000000/mappings/relevant"));
        assertEquals(HttpStatus.BAD_REQUEST, knowledge.getStatusCode());
        assertTrue(knowledge.getBody().startsWith("Failed to deserialize query string"));
        var ruoyi = handler.missingParam(e, request("/system/dict/data/type"));
        assertEquals(HttpStatus.OK, ruoyi.getStatusCode());
        assertEquals("{\"msg\":\"缺少必需的请求参数[q]\",\"code\":500}", ruoyi.getBody());
    }

    /** 请求体反序列化失败：知识接口保持 422 文本契约；若依接口回 msg/code。 */
    @Test
    void unreadableBodySplitsByFace() {
        var e = new org.springframework.http.converter.HttpMessageNotReadableException(
                "JSON parse error",
                new com.fasterxml.jackson.core.JsonParseException(null, "x"),
                new org.springframework.mock.http.MockHttpInputMessage(new byte[0]));
        var knowledge = handler.unreadable(e, request("/api/v1/kbs"));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, knowledge.getStatusCode());
        assertTrue(knowledge.getBody().startsWith("Failed to deserialize the JSON body"));
        var ruoyi = handler.unreadable(e, request("/system/dept"));
        assertEquals(HttpStatus.OK, ruoyi.getStatusCode());
        assertEquals("{\"msg\":\"请求体不能为空或不是合法的 JSON\",\"code\":500}", ruoyi.getBody());
    }
}
