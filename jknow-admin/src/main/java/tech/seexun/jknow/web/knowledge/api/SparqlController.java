package tech.seexun.jknow.web.knowledge.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StreamUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.web.knowledge.auth.AuditService;
import tech.seexun.jknow.web.knowledge.auth.ClientContext;
import tech.seexun.jknow.web.knowledge.auth.SessionFilter;
import tech.seexun.jknow.web.knowledge.rbac.KbAccess;
import tech.seexun.jknow.web.knowledge.rbac.Role;
import tech.seexun.jknow.web.knowledge.sparql.SparqlService;
import tech.seexun.jknow.web.knowledge.sparql.SparqlService.Refusal;
import tech.seexun.jknow.web.knowledge.sparql.SparqlService.Refused;
import tech.seexun.jknow.store.entity.UserRow;

/**
 * SPARQL 端点（SPARQL 1.1 协议）：{@code GET/POST /api/v1/kbs/{id}/sparql}。执行与护栏在
 * {@link SparqlService}。原系统把 SPARQL 端点列为计划项、没做。
 *
 * <p><b>提交</b>：GET 的 {@code ?query=}；POST 表单（application/x-www-form-urlencoded，
 * {@code query=}）；或直接 POST application/sparql-query（正文就是查询）。
 *
 * <p><b>结果</b>按 Accept 协商（{@link SparqlService#negotiate}）；截断时带
 * {@code X-Result-Truncated: 1}。不缓存（Cache-Control: no-store）：图随时在变，快照只对
 * 这一次查询成立。
 *
 * <p><b>鉴权</b>：库角色 VIEWER 起 + 菜单权限 {@code knowledge:sparql:list}。外部工具用账户页的
 * 个人令牌走 Authorization 头。
 *
 * <p><b>审计</b>：跑过的查询每次一条（{@code kb.sparql}），跑到一半被掐的（超时、超出读取预算）也记——
 * 与导出同级；协议层的拒绝（没带查询、Accept 不认、忙）还没开始跑，不记。
 */
@RestController
@PreAuthorize("@ss.hasPermi('knowledge:sparql:list')")
public class SparqlController {

    /** 协议里指定数据集的两个参数：本端点的数据集是定的，带了就明说不行。 */
    private static final String[] GRAPH_PARAMS = {"default-graph-uri", "named-graph-uri"};
    /** 审计里留的查询原文上限。 */
    private static final int AUDITED_QUERY_CHARS = 500;
    static final String TRUNCATED_HEADER = "X-Result-Truncated";
    /** 忙的时候让客户端等这么几秒再来（秒）。 */
    private static final int RETRY_AFTER_SECONDS = 2;

    private final KbAccess kbAccess;
    private final AuditService audit;
    private final SparqlService sparql;
    private final ObjectMapper mapper;

    public SparqlController(KbAccess kbAccess, AuditService audit, SparqlService sparql,
                            ObjectMapper mapper) {
        this.kbAccess = kbAccess;
        this.audit = audit;
        this.sparql = sparql;
        this.mapper = mapper;
    }

    @GetMapping("/api/v1/kbs/{id}/sparql")
    public ResponseEntity<byte[]> get(@PathVariable UUID id,
                                      @RequestParam(required = false) String query,
                                      @RequestHeader(value = HttpHeaders.ACCEPT, required = false) String accept,
                                      HttpServletRequest request) {
        return run(id, query, accept, request);
    }

    /** POST：正文是 application/sparql-query（正文就是查询），或者表单（query=…；没带内容类型也按表单算）。
     *  别的内容类型（含 multipart）与解析不了的内容类型明说不收——交给 Spring 会变成全局处理器的 500。 */
    @PostMapping("/api/v1/kbs/{id}/sparql")
    public ResponseEntity<byte[]> post(@PathVariable UUID id,
                                       @RequestHeader(value = HttpHeaders.ACCEPT, required = false) String accept,
                                       @RequestHeader(value = HttpHeaders.CONTENT_TYPE, required = false) String contentType,
                                       HttpServletRequest request) throws IOException {
        MediaType type = contentType == null || contentType.isBlank()
                ? MediaType.APPLICATION_FORM_URLENCODED : parseType(contentType);
        boolean direct = type != null && type.isCompatibleWith(SPARQL_QUERY);
        boolean form = type != null && type.isCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED);
        if (!direct && !form) {
            return refuse(id, user(request), request, null, new Refused(Refusal.MEDIA_TYPE, contentType));
        }
        String query = direct
                ? StreamUtils.copyToString(request.getInputStream(), StandardCharsets.UTF_8)
                : request.getParameter("query");
        return run(id, query, accept, request);
    }

    private static final MediaType SPARQL_QUERY = MediaType.valueOf("application/sparql-query");

    /**
     * 快照里有哪些命名图（查询页的「图」下拉）：有派生事实时的派生图，加上有未撤销断言事实的
     * 来源图 / 导入图。不装快照，只查库；鉴权与查询同一个口子。
     */
    @GetMapping("/api/v1/kbs/{id}/sparql/graphs")
    public ResponseEntity<Map<String, List<SparqlService.GraphInfo>>> graphs(
            @PathVariable UUID id, HttpServletRequest request) {
        kbAccess.requireKb(user(request), id, Role.VIEWER);
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(Map.of("graphs", sparql.graphs(id)));
    }

    /** 解析不了的内容类型回 null。 */
    private static MediaType parseType(String contentType) {
        try {
            return MediaType.parseMediaType(contentType);
        } catch (InvalidMediaTypeException e) {
            return null;
        }
    }

    private ResponseEntity<byte[]> run(UUID id, String query, String accept,
                                       HttpServletRequest request) {
        UserRow user = user(request);
        // 能看见的东西本来就能查——Viewer 起步
        kbAccess.requireKb(user, id, Role.VIEWER);
        for (String param : GRAPH_PARAMS) {
            if (request.getParameter(param) != null) {
                return refuse(id, user, request, query, new Refused(Refusal.GRAPH_PARAM, null));
            }
        }
        if (query == null || query.isBlank()) {
            return refuse(id, user, request, query, new Refused(Refusal.MISSING_QUERY, null));
        }
        List<MediaType> types;
        try {
            types = accept == null || accept.isBlank()
                    ? List.of() : MediaType.parseMediaTypes(accept);
        } catch (InvalidMediaTypeException e) {
            return refuse(id, user, request, query, new Refused(Refusal.BAD_ACCEPT, e.getMessage()));
        }
        try {
            SparqlService.Answer answer = sparql.query(id, query, types);
            ObjectNode detail = mapper.createObjectNode();
            detail.put("kind", answer.kind().name());
            detail.put("count", answer.count());
            detail.put("took_ms", answer.tookMs());
            detail.put("truncated", answer.truncated());
            record(id, user, request, query, detail);
            return respond(200, answer.format().contentType, answer.body(), answer.truncated(),
                    null);
        } catch (Refused refused) {
            return refuse(id, user, request, query, refused);
        }
    }

    private ResponseEntity<byte[]> refuse(UUID id, UserRow user, HttpServletRequest request,
                                          String query, Refused refused) {
        Refusal refusal = refused.refusal();
        // 跑起来了才被掐的两种（超时、读得太多）各记一条，写明是哪一种；协议层的拒绝还没开始跑，不记
        if (refusal == Refusal.TIMEOUT || refusal == Refusal.SCAN_LIMIT) {
            ObjectNode detail = mapper.createObjectNode();
            detail.put("outcome", refusal.code());
            record(id, user, request, query, detail);
        }
        ObjectNode body = mapper.createObjectNode();
        body.put("error", refusal.message());
        body.put("code", refusal.code());
        if (refused.detail() != null) {
            body.put("detail", refused.detail());
        }
        return respond(refusal.status(), MediaType.APPLICATION_JSON_VALUE,
                body.toString().getBytes(StandardCharsets.UTF_8), false,
                refusal == Refusal.BUSY ? RETRY_AFTER_SECONDS : null);
    }

    /** 审计里带上查询原文（超过上限的截断）。 */
    private void record(UUID id, UserRow user, HttpServletRequest request, String query,
                        ObjectNode detail) {
        detail.put("query", query.length() > AUDITED_QUERY_CHARS
                ? query.substring(0, AUDITED_QUERY_CHARS) : query);
        audit.record(client(request), id, user.id(), "kb.sparql", "knowledge_base", id,
                detail.toString());
    }

    private static ResponseEntity<byte[]> respond(int status, String contentType, byte[] body,
                                                  boolean truncated, Integer retryAfterSeconds) {
        HttpHeaders headers = new HttpHeaders();
        // Content-Type 原样串（带 charset）——只设 header，不再走 contentType()（同 ExportController）
        headers.add(HttpHeaders.CONTENT_TYPE, contentType);
        headers.add(HttpHeaders.CACHE_CONTROL, "no-store");
        if (truncated) {
            headers.add(TRUNCATED_HEADER, "1");
        }
        if (retryAfterSeconds != null) {
            headers.add(HttpHeaders.RETRY_AFTER, retryAfterSeconds.toString());
        }
        return ResponseEntity.status(status).headers(headers).body(body);
    }

    private static ClientContext client(HttpServletRequest request) {
        return (ClientContext) request.getAttribute(SessionFilter.CLIENT_ATTR);
    }

    private static UserRow user(HttpServletRequest request) {
        UserRow user = (UserRow) request.getAttribute(SessionFilter.USER_ATTR);
        if (user == null) {
            throw AppException.UNAUTHORIZED;
        }
        return user;
    }
}
