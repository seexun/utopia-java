package tech.seexun.jknow.web.knowledge.versions;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.apache.jena.riot.Lang;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.store.entity.UserRow;
import tech.seexun.jknow.web.knowledge.auth.AuditService;
import tech.seexun.jknow.web.knowledge.auth.ClientContext;
import tech.seexun.jknow.web.knowledge.auth.SessionFilter;
import tech.seexun.jknow.web.knowledge.rbac.KbAccess;
import tech.seexun.jknow.web.knowledge.rbac.Role;

/**
 * 本体版本的 HTTP 面（原系统没有）：列表、发布、下载、对比、恢复预览与恢复。
 *
 * <p><b>权限</b>：看、下载、对比只要能看本体（{@code knowledge:ontology:list}）；发布与恢复要本体
 * 编辑权（{@code knowledge:ontology:edit}——恢复走的是本体导入那条路）。库角色：看是 VIEWER 起，
 * 写是 EDITOR 起。
 *
 * <p><b>下载</b>：那一版的 Turtle（{@code format} 取 ttl、nt、rdfxml、jsonld，缺省 ttl）。
 */
@RestController
@RequestMapping("/api/v1/kbs/{id}/ontology/versions")
public class OntologyVersionsController {

    private static final String READ = "knowledge:ontology:list";
    private static final String WRITE = "knowledge:ontology:edit";

    private final OntologyVersionsService versions;
    private final KbAccess rbac;
    private final AuditService audit;

    public OntologyVersionsController(OntologyVersionsService versions, KbAccess rbac, AuditService audit) {
        this.versions = versions;
        this.rbac = rbac;
        this.audit = audit;
    }

    /** 全部版本，新的在前。 */
    @GetMapping
    @PreAuthorize("@ss.hasPermi('" + READ + "')")
    public JsonNode list(@PathVariable UUID id, HttpServletRequest request) {
        rbac.requireKb(user(request), id, Role.VIEWER);
        return versions.list(id);
    }

    /** 发布此刻的本体为一版；请求体可带一句说明（{@code {"note": "…"}}，可省）。 */
    @PostMapping
    @PreAuthorize("@ss.hasPermi('" + WRITE + "')")
    public JsonNode publish(@PathVariable UUID id, @RequestBody(required = false) JsonNode body,
                            HttpServletRequest request) {
        UserRow user = user(request);
        rbac.requireKb(user, id, Role.EDITOR);
        String note = body == null ? null : body.path("note").asText(null);
        JsonNode version = versions.publish(id, user.id(), note);
        audit.record((ClientContext) request.getAttribute(SessionFilter.CLIENT_ATTR), id, user.id(),
                "ontology.version_published", "ontology_version", UUID.fromString(version.path("id").asText()),
                "{\"seq\":" + version.path("seq").asInt() + "}");
        return version;
    }

    /** 那一版的 Turtle（或别的 RDF 格式）。 */
    @GetMapping("/{versionId}")
    @PreAuthorize("@ss.hasPermi('" + READ + "')")
    public ResponseEntity<byte[]> download(@PathVariable UUID id, @PathVariable UUID versionId,
                                           @RequestParam(required = false) String format,
                                           HttpServletRequest request) {
        rbac.requireKb(user(request), id, Role.VIEWER);
        byte[] body = versions.download(id, versionId, format);
        String ext = format == null ? "ttl" : format.trim().toLowerCase();
        String type = switch (ext) {
            case "nt" -> Lang.NTRIPLES.getContentType().toHeaderString();
            case "rdfxml", "rdf", "xml" -> Lang.RDFXML.getContentType().toHeaderString();
            case "jsonld", "json" -> Lang.JSONLD.getContentType().toHeaderString();
            default -> Lang.TURTLE.getContentType().toHeaderString();
        };
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, type)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"kb-" + id + "-ontology-" + versionId + "." + ext + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(body);
    }

    /**
     * 两版对比：{@code a}、{@code b} 是版本的 id 或 {@code current}（此刻的本体）。
     * added = b 有 a 没有，removed = a 有 b 没有。
     */
    @GetMapping("/compare")
    @PreAuthorize("@ss.hasPermi('" + READ + "')")
    public JsonNode compare(@PathVariable UUID id, @RequestParam String a, @RequestParam String b,
                            HttpServletRequest request) {
        rbac.requireKb(user(request), id, Role.VIEWER);
        return versions.compare(id, a, b);
    }

    /** 恢复预览：那一版走本体导入的计划（新建 / 更新各几条），不落库。 */
    @GetMapping("/{versionId}/restore")
    @PreAuthorize("@ss.hasPermi('" + READ + "')")
    public JsonNode restorePreview(@PathVariable UUID id, @PathVariable UUID versionId,
                                   HttpServletRequest request) {
        rbac.requireKb(user(request), id, Role.VIEWER);
        return versions.restorePreview(id, versionId);
    }

    /** 恢复：那一版当一次本体导入落库，记成一条导入记录。 */
    @PostMapping("/{versionId}/restore")
    @PreAuthorize("@ss.hasPermi('" + WRITE + "')")
    public JsonNode restore(@PathVariable UUID id, @PathVariable UUID versionId,
                            HttpServletRequest request) {
        UserRow user = user(request);
        rbac.requireKb(user, id, Role.EDITOR);
        JsonNode out = versions.restore(id, user.id(), versionId);
        audit.record((ClientContext) request.getAttribute(SessionFilter.CLIENT_ATTR), id, user.id(),
                "ontology.version_restored", "ontology_version", versionId,
                "{\"seq\":" + out.path("version").path("seq").asInt()
                        + ",\"import_id\":\"" + out.path("import_id").asText() + "\"}");
        return out;
    }

    private static UserRow user(HttpServletRequest request) {
        UserRow user = (UserRow) request.getAttribute(SessionFilter.USER_ATTR);
        if (user == null) {
            throw AppException.UNAUTHORIZED;
        }
        return user;
    }
}
