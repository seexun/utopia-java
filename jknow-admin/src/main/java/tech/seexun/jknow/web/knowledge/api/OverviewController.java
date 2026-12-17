package tech.seexun.jknow.web.knowledge.api;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.store.entity.UserRow;
import tech.seexun.jknow.web.knowledge.auth.SessionFilter;

/**
 * 首页总览：**跨库**，不挂在某个 KB 下面。能列库（knowledge:workspace:list，与工作空间、
 * 知识库列表同一个权限）就能看总览——数字只覆盖这个人本来看得见的库（{@code VisibleKbs}）。
 * 首页面向领导展示，只读账号也有这个权限。
 */
@RestController
@PreAuthorize("@ss.hasPermi('knowledge:workspace:list')")
public class OverviewController {

    private final OverviewService overview;

    public OverviewController(OverviewService overview) {
        this.overview = overview;
    }

    @GetMapping("/api/v1/overview")
    public OverviewService.Overview get(HttpServletRequest request) {
        return overview.of(user(request));
    }

    private static UserRow user(HttpServletRequest request) {
        UserRow user = (UserRow) request.getAttribute(SessionFilter.USER_ATTR);
        if (user == null) {
            throw AppException.UNAUTHORIZED;
        }
        return user;
    }
}
