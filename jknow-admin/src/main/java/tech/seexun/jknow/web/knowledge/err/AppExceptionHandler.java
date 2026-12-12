package tech.seexun.jknow.web.knowledge.err;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import tech.seexun.jknow.common.AppException;

/**
 * 统一错误形状（对齐旧仓库 utopia-server/src/error.rs:18-66 IntoResponse 全表）：
 * {@code {"error":"<msg>"}} + 可选 {@code code}/{@code detail}。
 * <pre>
 * Invalid      → 422  {"error", "code", "detail"?}
 * Validation   → 422  {"error"}
 * NotFound     → 404  {"error":"Not found"}
 * Unauthorized → 401  {"error":"Not signed in or invalid credentials"}
 * Forbidden    → 403  {"error":"You don't have permission to do that"}
 * Conflict     → 409  {"error"}
 * CodedConflict→ 409  {"error", "code"}
 * Db / Other   → 500  {"error":"Internal server error"}   // 细节只进日志
 * </pre>
 * 另承接两个 HTTP 层对等：未配路由 404（axum api/mod.rs:622 fallback）、
 * 请求体反序列化失败 422（axum Json 拒绝的原文文案，auth 契约剧本逐步比对）。
 */
@RestControllerAdvice
public class AppExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(AppExceptionHandler.class);

    private final ObjectMapper mapper;

    public AppExceptionHandler(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @ExceptionHandler(AppException.class)
    ResponseEntity<String> appError(AppException e) {
        ObjectNode body = mapper.createObjectNode();
        body.put("error", e.getMessage());
        switch (e.kind()) {
            case INVALID -> {
                body.put("code", e.code().orElseThrow());
                e.detail().ifPresent(d -> body.put("detail", d));
                return respond(HttpStatus.UNPROCESSABLE_ENTITY, body);
            }
            case VALIDATION -> {
                return respond(HttpStatus.UNPROCESSABLE_ENTITY, body);
            }
            case NOT_FOUND -> {
                return respond(HttpStatus.NOT_FOUND, body);
            }
            case UNAUTHORIZED -> {
                return respond(HttpStatus.UNAUTHORIZED, body);
            }
            case FORBIDDEN -> {
                return respond(HttpStatus.FORBIDDEN, body);
            }
            case CONFLICT -> {
                return respond(HttpStatus.CONFLICT, body);
            }
            case CODED_CONFLICT -> {
                body.put("code", e.code().orElseThrow());
                return respond(HttpStatus.CONFLICT, body);
            }
            case PAYLOAD_TOO_LARGE -> {
                // 413（D-7 收口）：axum DefaultBodyLimit 超帽同状态；响应体走本项目的
                // {"error": …} 形状而非 axum 的纯文本 "Failed to buffer the request body"
                return respond(HttpStatus.PAYLOAD_TOO_LARGE, body);
            }
            default -> {
                // Db/Other：细节只进日志（error.rs:49-60），响应体恒定一句
                log.error("internal error: kind={} message={}", e.kind(), e.getMessage(), e);
                body.put("error", "Internal server error");
                return respond(HttpStatus.INTERNAL_SERVER_ERROR, body);
            }
        }
    }

    /** 未配路由（对齐 axum api.fallback：404 {"error":"Not found"}，api/mod.rs:622）。
     *  Spring Boot 4 实抛 NoResourceFoundException（Boot 3.2+ 弃用 NoHandlerFoundException 路径）——
     *  两个都接，未知路由不再落 Exception 兜底变形 500/200。 */
    @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
    ResponseEntity<String> noRoute(NoResourceFoundException e) {
        ObjectNode body = mapper.createObjectNode();
        body.put("error", "Not found");
        return respond(HttpStatus.NOT_FOUND, body);
    }

    /** 已配路径但方法不符：axum 405 空 body（无 JSON 包装），原样对齐。 */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<String> methodNotAllowed(HttpRequestMethodNotSupportedException e) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).build();
    }

    /**
     * 缺必填 query 参数（P1 终审 I3，对齐 axum Query 提取器拒绝）：400 文本
     * "Failed to deserialize query string: missing field `x`"（mappings/relevant 缺 q
     * 的源金样本逐字；chunk_id/entity 面同形）。此前 MVC 缺参冒泡 500，契约回归。
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    ResponseEntity<String> missingParam(MissingServletRequestParameterException e, HttpServletRequest request) {
        if (!isKnowledgeRequest(request)) {
            return ruoyiMessage("缺少必需的请求参数[" + e.getParameterName() + "]");
        }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body("Failed to deserialize query string: missing field `" + e.getParameterName() + "`");
    }

    /**
     * 请求体反序列化失败（对齐 axum Json 提取器拒绝）：422 文本
     * "Failed to deserialize the JSON body into the target type: …"。
     * 缺字段时 axum/serde 带行列定位（"missing field `display_name` at line 1 column 71"），
     * 契约剧本 register-missing-display-name 比对该原文——Jackson 的定位换算成同一格式。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<String> unreadable(HttpMessageNotReadableException e, HttpServletRequest request) {
        if (!isKnowledgeRequest(request)) {
            return ruoyiMessage("请求体不能为空或不是合法的 JSON");
        }
        String detail;
        if (e.getCause() instanceof com.fasterxml.jackson.databind.exc.MismatchedInputException mismatch) {
            // 缺必填字段：Jackson 报 "Missing required creator property 'display_name' (index N)"，
            // serde 等价文案是 "missing field `display_name` at line 1 column <对象收尾列>"；
            // 字段名从消息取（getPropertyName 对缺 creator 属性不可靠），行列取 Jackson 定位
            // （指向对象收尾 token，与 serde 报点一致——契约剧本逐步比对，双打时实测校准）。
            java.util.regex.Matcher name = java.util.regex.Pattern
                    .compile("property '([^']+)'").matcher(mismatch.getOriginalMessage());
            if (name.find()) {
                detail = "missing field `" + name.group(1) + "` at line "
                        + mismatch.getLocation().getLineNr()
                        + " column " + mismatch.getLocation().getColumnNr();
            } else {
                detail = mismatch.getOriginalMessage();
            }
        } else if (e.getCause() instanceof com.fasterxml.jackson.core.JsonParseException parse) {
            detail = parse.getOriginalMessage();
        } else {
            detail = e.getCause() != null ? String.valueOf(e.getCause().getMessage()) : e.getMessage();
        }
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                .body("Failed to deserialize the JSON body into the target type: " + detail);
    }

    /** 兜底：任何未映射异常 → 500 内部错误形状（不出细节）。 */
    @ExceptionHandler(Exception.class)
    ResponseEntity<String> unexpected(Exception e) {
        log.error("unhandled exception", e);
        ObjectNode body = mapper.createObjectNode();
        body.put("error", "Internal server error");
        return respond(HttpStatus.INTERNAL_SERVER_ERROR, body);
    }

    /**
     * 客户端断开（KB 页面挂着 SSE 事件流，离开页面即断）：容器把「连接没了」以错误
     * 通知派回异步请求，Spring 包成 {@link AsyncRequestNotUsableException}——栈根是
     * 断管一族的 IOException（Broken pipe / Connection reset / Windows 连接中止，
     * 实测全部落在 keepAlive 心跳与事件直发的 SSE 写上）。这不是服务端故障：DEBUG
     * 记录、不写响应体、不算 500（响应已不可用，写了也送不出去——返回值只是给
     * 容器的收尾信号，Spring 对该类型也明确不许改写响应）。
     *
     * <p>到达本 advice 的只有这一种形状：AppEventBus 的发送口自己接住 IOException/
     * IllegalStateException 并注销订阅（掉线即断），断开冒上来靠的是容器的错误派发，
     * 而那条路只产 {@code AsyncRequestNotUsableException}。非异步路径的
     * ClientAbortException 在日志里从未到过这里（sys-error.log 全量核对），不接。
     */
    @ExceptionHandler(org.springframework.web.context.request.async.AsyncRequestNotUsableException.class)
    ResponseEntity<Void> clientDisconnected(
            org.springframework.web.context.request.async.AsyncRequestNotUsableException e) {
        log.debug("客户端已断开（异步响应不再可用）: {}", e.getMessage());
        return ResponseEntity.ok().build();
    }

    /**
     * 若依用户异常族（BaseException：CaptchaExpire/UserPasswordNotMatch 等，登录链抛出）——
     * 回若依 AjaxResult 惯例形状 HTTP 200 + {"msg":...,"code":500}；此前落 Exception 兜底
     * 变形 {"error":"Internal server error"}，对外语义缺陷（2026-11-23 批，错误形状对齐）。
     */
    @ExceptionHandler(tech.seexun.jknow.common.exception.base.BaseException.class)
    ResponseEntity<String> service(tech.seexun.jknow.common.exception.base.BaseException e) {
        return ruoyiMessage(e.getMessage());
    }

    /**
     * 若依业务异常（ServiceException）。本类的 Exception 兜底优先于若依自带的
     * GlobalExceptionHandler：同一条消息在若依那边本该回 {"msg","code":500}，落到这里
     * 却成了 500 Internal server error——与上面 BaseException 族是同一个漏洞，2026-11-23
     * 那批只补了那一半。登录输错密码走的就是这条：SysLoginService.login 把
     * UserPasswordNotMatchException 重新包成 ServiceException 抛出，页面只看到
     * 「系统接口500异常」（2026-12-11 去掉登录验证码后暴露）。知识域 /api/v1 接口
     * 不抛这一类，错误形状契约不受影响。
     */
    @ExceptionHandler(tech.seexun.jknow.common.exception.ServiceException.class)
    ResponseEntity<String> ruoyiService(tech.seexun.jknow.common.exception.ServiceException e) {
        return ruoyiMessage(e.getMessage());
    }

    /**
     * 若依控制器侧的表单校验失败（M4）：MethodArgumentNotValidException 是 BindException
     * 的子类，一个出口都接住——消息取第一个校验错误（与若依 GlobalExceptionHandler 的
     * 两个出口同口径）。知识接口不用 bean 校验，此出口只服务若依形状。
     */
    @ExceptionHandler(org.springframework.validation.BindException.class)
    ResponseEntity<String> ruoyiValidation(org.springframework.validation.BindException e) {
        return ruoyiMessage(e.getAllErrors().get(0).getDefaultMessage());
    }

    /** 路径模板变量缺失（若依 GlobalExceptionHandler 同文案）。 */
    @ExceptionHandler(org.springframework.web.bind.MissingPathVariableException.class)
    ResponseEntity<String> missingPathVariable(org.springframework.web.bind.MissingPathVariableException e) {
        return ruoyiMessage(String.format("请求路径中缺少必需的路径变量[%s]", e.getVariableName()));
    }

    /** multipart 请求缺文件 part（/system/user/importData 不带 file 时 MVC 进不了方法体）。 */
    @ExceptionHandler(org.springframework.web.multipart.support.MissingServletRequestPartException.class)
    ResponseEntity<String> missingPart(
            org.springframework.web.multipart.support.MissingServletRequestPartException e) {
        return ruoyiMessage("缺少上传文件[" + e.getRequestPartName() + "]");
    }

    /**
     * 路径 / 查询参数类型不匹配（M5、B.2）：知识接口回 400 + {"error","code":"bad_request"}
     * （非法入参不许再 500）；若依接口照它自己的文案回 {"msg","code":500}。
     */
    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    ResponseEntity<String> typeMismatch(
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException e,
            HttpServletRequest request) {
        String msg = String.format("请求参数类型不匹配，参数[%s]要求类型为：'%s'，但输入值为：'%s'",
                e.getName(), e.getRequiredType().getName(), String.valueOf(e.getValue()));
        if (!isKnowledgeRequest(request)) {
            return ruoyiMessage(msg);
        }
        ObjectNode body = mapper.createObjectNode();
        body.put("error", "Invalid value '" + e.getValue() + "' for parameter '" + e.getName()
                + "', expected " + e.getRequiredType().getSimpleName());
        body.put("code", "bad_request");
        return respond(HttpStatus.BAD_REQUEST, body);
    }

    /**
     * 其余运行时异常（M4）：若依接口回它自己的 RuntimeException 出口形状
     * （HTTP 200 + {"msg","code":500}，消息空时退异常类名——null msg 对前端不可读）；
     * /api/** 保持 500 {"error":"Internal server error"} 契约（AppException 等专用出口
     * 均比它更具体，不受影响）。
     */
    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<String> ruoyiRuntime(RuntimeException e, HttpServletRequest request) {
        if (isKnowledgeRequest(request)) {
            return unexpected(e);
        }
        String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        return ruoyiMessage(msg);
    }

    /** 知识接口判定：两套错误形状的分界（context-path=/，URI 即路由）。 */
    private static boolean isKnowledgeRequest(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri != null && uri.startsWith("/api/");
    }

    /** 若依 AjaxResult.error 惯例形状（HTTP 200 + {"msg","code":500}）。 */
    private ResponseEntity<String> ruoyiMessage(String msg) {
        ObjectNode body = mapper.createObjectNode();
        body.put("msg", msg);
        body.put("code", 500);
        return respond(HttpStatus.OK, body);
    }

    /**
     * RBAC 拒绝（P2 任务 4：业务 controller 挂 @PreAuthorize/@ss.hasPermi 后，
     * AccessDeniedException 从方法拦截器抛进 handler 链）。必须显式接住——本类的
     * Exception 兜底在本工程优先于若依 GlobalExceptionHandler 的同名处理，不接就会
     * 把「权限不够」误报成 500 内部错误。形状对齐源 Forbidden 契约（403 + 上表文案）。
     */
    @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
    ResponseEntity<String> accessDenied(org.springframework.security.access.AccessDeniedException e) {
        ObjectNode body = mapper.createObjectNode();
        body.put("error", "You don't have permission to do that");
        return respond(HttpStatus.FORBIDDEN, body);
    }

    private ResponseEntity<String> respond(HttpStatus status, ObjectNode body) {
        return ResponseEntity.status(status)
                .header("Content-Type", "application/json")
                .body(body.toString());
    }
}
