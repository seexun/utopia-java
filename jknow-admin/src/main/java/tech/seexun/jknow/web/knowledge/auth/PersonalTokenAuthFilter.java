package tech.seexun.jknow.web.knowledge.auth;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.common.core.domain.entity.SysUser;
import tech.seexun.jknow.common.core.domain.model.LoginUser;

/**
 * pt- 个人令牌的若依安全链兜底（P1 任务 8）：<b>Authorization: Bearer pt-...</b> 时
 * 验个人令牌（摘要查表 + 未撤 + 未过期，见 {@link PersonalTokenService#authenticate}），
 * 过了就以「发它的人」的若依身份进链——构造 {@link LoginUser}（userId=utopia_uuid
 * 反查 sys_user 的主档，permissions=V0100 全集 16 项 + V0121 的 SPARQL 一项）塞 SecurityContext；身后的
 * {@link ClientContextBridgeFilter} 照常把 LoginUser 折算成业务 UserRow/ClientContext
 * 请求属性，业务端点零改动。
 *
 * <p>链序（SecurityConfig 实挂）：JwtAuthenticationTokenFilter 之后、桥接之前——
 * 若依 token 先解析（pt- 串在若依 parser 里解析失败被吞，不会 401），轮到本 filter
 * 时凭 pt- 前缀兜底；非 pt- 前缀（若依 token/无凭据）直接放行给若依链。
 *
 * <p>pt- 凭据失效（坏签/查无此令牌/已撤/已过期/发令人已不在职）→ 401，响应体保持
 * 源 SessionFilter 的契约形状 {@code {"error":"Not signed in or invalid credentials"}}。
 * pt- 是长命的无状态凭据（无 Redis 会话），LoginUser 不落缓存——撤销靠表行，
 * 下一次请求立即生效（源 tokens.rs 的语义）。
 */
public class PersonalTokenAuthFilter extends OncePerRequestFilter {

    /**
     * pt- 面的权限集（P2 任务 4 展开，P1 落字「全集展开」裁定兑现）：V0100 的 8 域
     * list/edit 共 16 项逐字展开，外加 V0121 的 knowledge:sparql:list（SPARQL 查询端点
     * 是给外部工具用的，个人令牌是它认的三种凭据之一）。<b>不能写 {@code knowledge:*}</b>
     * ——若依 {@code @ss.hasPermi} 是精确匹配（仅 {@code *:*:*} 是通配），业务 controller
     * 挂上 {@code @PreAuthorize} 后通配串一律 403，这正是 P1 终审预告的坑。
     */
    private static final java.util.Set<String> PT_PERMISSIONS = java.util.Set.of(
            "knowledge:workspace:list", "knowledge:workspace:edit",
            "knowledge:graph:list", "knowledge:graph:edit",
            "knowledge:ontology:list", "knowledge:ontology:edit",
            "knowledge:search:list", "knowledge:search:edit",
            "knowledge:chat:list", "knowledge:chat:edit",
            "knowledge:ingest:list", "knowledge:ingest:edit",
            "knowledge:review:list", "knowledge:review:edit",
            "knowledge:settings:list", "knowledge:settings:edit",
            "knowledge:sparql:list");

    private final PersonalTokenService tokens;
    private final UtopiaUuidResolver resolver;
    private final TokenKbScope kbScope;

    public PersonalTokenAuthFilter(PersonalTokenService tokens, UtopiaUuidResolver resolver,
                                   TokenKbScope kbScope) {
        this.tokens = tokens;
        this.resolver = resolver;
        this.kbScope = kbScope;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // 仅 REQUEST 派发（与 ClientContextBridgeFilter 同口径：/error 转发与异步派发不再鉴权）
        return request.getDispatcherType() != DispatcherType.REQUEST;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        String raw = header != null && header.startsWith("Bearer ")
                ? header.substring("Bearer ".length()).trim() : null;
        if (raw == null || !raw.startsWith(PersonalTokenService.PREFIX)) {
            // 非 pt- 凭据：放行给若依链（jwt filter 已跑过，这里不再碰）
            chain.doFilter(request, response);
            return;
        }
        PersonalTokenService.Authenticated auth;
        try {
            auth = tokens.authenticate(raw);
        } catch (AppException e) {
            unauthorized(response);
            return;
        }
        // pt- scope 的 REST 面强制（P1 终审 I1）：read 令牌只读（GET/HEAD），
        // 写方法要 scope=write（tokens.rs:192-194 can_write 同判）——scope 是上限，
        // RBAC 的第二道收窄在其后的业务 controller 里照常。
        // <b>豁免 MCP 面</b>（复审第 2 轮收口）：POST /api/v1/kbs/{id}/mcp 有意向读取
        // 令牌开放只读工具（源 mcp.rs：require_kb Viewer 即可，can_write 只决定写工具
        // 是否暴露）——范围语义由 McpController 按源自持，这里一刀切会把它误杀在门外
        // <b>豁免 SPARQL 面</b>（V0121）：POST /api/v1/kbs/{id}/sparql 是协议里的查询提交
        // 方式（查询长的时候客户端都走它），端点自己不写任何东西——读取令牌照常可查
        String method = request.getMethod();
        String uri = request.getRequestURI();
        boolean mcpFace = uri.matches("/api/v1/kbs/[^/]+/mcp");
        boolean sparqlFace = uri.matches("/api/v1/kbs/[^/]+/sparql");
        if (!mcpFace && !sparqlFace && !"GET".equalsIgnoreCase(method)
                && !"HEAD".equalsIgnoreCase(method) && !auth.canWrite()) {
            unauthorized(response);
            return;
        }
        // 发令人以发令时的 utopia 身份行事；uuid 反查 sys_user（在职口径 del_flag='0'
        // AND status='0'，源 accounts.rs:234-241 语义）。注意：resolver 的反查带进程内
        // 缓存、无失效（T7 裁定的 YAGNI 同口径）——停用/解绑的生效窗口到进程重启，
        // 不是「下一次请求立即生效」；表行的撤销/过期（authenticate 的 SQL 判定）才是
        // 立即生效面。查无此人（首次反查即不在职）= 401。
        UtopiaUuidResolver.Binding binding = resolver.bindingOf(auth.userId());
        if (binding == null) {
            unauthorized(response);
            return;
        }
        // 令牌「限定知识库」对 REST 也生效（CH3/H.2）：带库 id 的路径解析出库后用
        // covers() 判（MCP 面同款判定）——限定过的令牌走 REST 够不着别的库。判定在
        // 身份装配之前：403 不必等反查。/api/v1/me/** 等不涉库的路径解析为 null，照常放行。
        UUID kbId = kbScope.kbIdOf(request);
        if (kbId != null && !auth.covers(kbId)) {
            forbidden(response);
            return;
        }
        SysUser sysUser = new SysUser();
        sysUser.setUserId(binding.userId());
        sysUser.setDeptId(binding.deptId());
        sysUser.setUserName(binding.userName());
        sysUser.setNickName(binding.nickName());
        LoginUser loginUser = new LoginUser(binding.userId(), binding.deptId(), sysUser,
                PT_PERMISSIONS);
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(loginUser, null, loginUser.getAuthorities());
        authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        chain.doFilter(request, response);
    }

    /** 403 形状（AppException.FORBIDDEN 同款，知识契约 403 体）。 */
    private static void forbidden(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":\"You don't have permission to do that\"}");
    }

    /** 401 形状对等（源 SessionFilter.unauthorized → auth_routes.rs 401 体逐字）。 */
    private static void unauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":\"Not signed in or invalid credentials\"}");
    }
}
