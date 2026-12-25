package tech.seexun.jknow.web.knowledge.branding;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.store.entity.UserRow;
import tech.seexun.jknow.web.knowledge.auth.AuditService;
import tech.seexun.jknow.web.knowledge.auth.ClientContext;
import tech.seexun.jknow.web.knowledge.auth.SessionFilter;

/**
 * 系统信息（名称与 logo，迁移 V0128；原系统没有——写死在前端）。
 *
 * <ul>
 *   <li>GET /api/v1/branding：名称与 logo 地址，免登录——登录页、浏览器标签页标题在登录前就要用。
 *       不缓存，改完下一次打开就是新的。</li>
 *   <li>GET /api/v1/branding/logo?v=：图片本体。地址带版本号，所以可以长缓存。</li>
 *   <li>PUT /api/v1/admin/branding：multipart，name 必带，logo 可省（省 = 不换图）。只认系统管理员，
 *       记审计。</li>
 * </ul>
 */
@RestController
public class SiteBrandingController {

    private final SiteBrandingService service;
    private final AuditService audit;
    private final ObjectMapper mapper;

    public SiteBrandingController(SiteBrandingService service, AuditService audit, ObjectMapper mapper) {
        this.service = service;
        this.audit = audit;
        this.mapper = mapper;
    }

    // ---- GET /api/v1/branding（免登录） ----

    @GetMapping("/api/v1/branding")
    public ResponseEntity<SiteBrandingService.Branding> branding() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.get());
    }

    // ---- GET /api/v1/branding/logo（免登录） ----

    /**
     * 图片按原样发回。{@code CSP: sandbox}：直接打开这个地址时，SVG 里就算混进了行为也执行不了
     * （上传时 {@link ImageLogos} 已经拒收，这里是第二道）；{@code <img>} 里加载不受它影响。
     */
    @GetMapping("/api/v1/branding/logo")
    public ResponseEntity<byte[]> logo() {
        SiteBrandingService.Stored stored = service.load();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(stored.mediaType()))
                .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable())
                .header("Content-Security-Policy", "sandbox")
                .header("X-Content-Type-Options", "nosniff")
                .body(stored.logo());
    }

    // ---- PUT /api/v1/admin/branding ----

    /** 系统管理员才能改（user_id = 1 或超级管理员角色）；非管理员 403。 */
    @PutMapping(value = "/api/v1/admin/branding", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public SiteBrandingService.Branding update(@RequestParam("name") String name,
                                               @RequestParam(value = "logo", required = false) MultipartFile logo,
                                               HttpServletRequest request) {
        UserRow user = user(request);
        if (!user.isAdmin()) {
            throw AppException.FORBIDDEN;
        }
        boolean logoChanged = logo != null && !logo.isEmpty();
        SiteBrandingService.Branding out = service.update(name, logo, user.id());
        ObjectNode detail = mapper.createObjectNode();
        detail.put("name", out.name());
        detail.put("logo_changed", logoChanged);
        audit.record(client(request), null, user.id(), "branding.updated", "branding", null,
                detail.toString());
        return out;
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
