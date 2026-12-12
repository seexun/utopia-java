package tech.seexun.jknow.web.knowledge.auth;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * pt- 令牌「限定知识库」的 REST 面（CH3/H.2）：库 id 的解析一处收口，判定仍用
 * {@link PersonalTokenService.Authenticated#covers}（MCP 面同款）——限定过的令牌
 * 够不着别的库。
 *
 * <p>覆盖三类带库 id 的路径：{@code /api/v1/kbs/{kbId}/**}（库 id 在路径上），
 * {@code /api/v1/documents/{id}/**} 与 {@code /api/v1/sources/{sourceId}/**}
 * （库 id 由 id 反查一次）。检索 / 对话 / 摄取等接口的库 id 全在路径上，没有
 * 库 id 藏在请求体的知识路由（盘点过全部 /api/v1 路由字面量）；/api/v1/me/**、
 * 工作区与 admin 面不按库限定，不在覆盖内。id 不是 UUID 的路径不在此解析
 * （后面的参数解析自会回 400）。
 */
@Component
public class TokenKbScope {

    private static final Pattern KB_PATH =
            Pattern.compile("^/api/v1/kbs/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})(/.*)?$");
    private static final Pattern DOC_PATH =
            Pattern.compile("^/api/v1/documents/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})(/.*)?$");
    private static final Pattern SOURCE_PATH =
            Pattern.compile("^/api/v1/sources/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})(/.*)?$");

    private final JdbcTemplate jdbc;

    public TokenKbScope(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 该请求命中的库 id；不涉库（或 id 不存在）返回 null——不存在的 id 交给业务层回 404。 */
    public UUID kbIdOf(HttpServletRequest request) {
        String uri = request.getRequestURI();
        Matcher m = KB_PATH.matcher(uri);
        if (m.matches()) {
            return UUID.fromString(m.group(1));
        }
        m = DOC_PATH.matcher(uri);
        if (m.matches()) {
            return selectKbId("SELECT kb_id FROM documents WHERE id = ?", UUID.fromString(m.group(1)));
        }
        m = SOURCE_PATH.matcher(uri);
        if (m.matches()) {
            return selectKbId("SELECT kb_id FROM sources WHERE id = ?", UUID.fromString(m.group(1)));
        }
        return null;
    }

    private UUID selectKbId(String sql, UUID id) {
        return jdbc.query(sql, rs -> rs.next() ? rs.getObject("kb_id", UUID.class) : null, id);
    }
}
