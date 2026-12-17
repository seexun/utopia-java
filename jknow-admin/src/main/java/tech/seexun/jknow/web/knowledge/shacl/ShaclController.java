package tech.seexun.jknow.web.knowledge.shacl;

import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFDataMgr;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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
 * SHACL 约束校验的 HTTP 面（原系统没有）：看情况、跑一遍、处置违规、导出形状与报告。
 *
 * <p><b>权限</b>：看只要能看本体（{@code knowledge:ontology:list}）；跑一遍要本体编辑权或审核编辑权
 * （它写违规行）；接受一处违规与处置公理违规同一个口子（{@code knowledge:review:edit}）。
 * 库角色：看是 VIEWER 起，写是 EDITOR 起。
 *
 * <p><b>下载</b>：形状文档与校验报告都是 RDF（{@code format} 取 ttl、nt、rdfxml、jsonld，缺省 ttl）。
 */
@RestController
public class ShaclController {

    private static final String READ = "knowledge:ontology:list";
    private static final String RUN = "knowledge:ontology:edit,knowledge:review:edit";

    private final ShaclService shacl;
    private final KbAccess rbac;
    private final AuditService audit;

    public ShaclController(ShaclService shacl, KbAccess rbac, AuditService audit) {
        this.shacl = shacl;
        this.rbac = rbac;
        this.audit = audit;
    }

    /** 面板开头的那一块：最近一次校验、形状文档、开着的各几条。 */
    @GetMapping("/api/v1/kbs/{id}/shacl")
    @PreAuthorize("@ss.hasPermi('" + READ + "')")
    public ObjectNode summary(@PathVariable UUID id, HttpServletRequest request) {
        rbac.requireKb(user(request), id, Role.VIEWER);
        return shacl.summary(id);
    }

    /** 跑一遍：对着默认图快照校验导入的形状，结果落库。回这一轮的账与面板要的那一块。 */
    @PostMapping("/api/v1/kbs/{id}/shacl/validate")
    @PreAuthorize("@ss.hasAnyPermi('" + RUN + "')")
    public ObjectNode validate(@PathVariable UUID id, HttpServletRequest request) throws Exception {
        UserRow user = user(request);
        rbac.requireKb(user, id, Role.EDITOR);
        ShaclService.Outcome outcome = shacl.validate(id);
        ObjectNode out = outcome.toJson();
        if (outcome.ran()) {
            ObjectNode detail = out.deepCopy();
            detail.put("shapes", shacl.summary(id).path("shapes").size());
            audit.record((ClientContext)
                    request.getAttribute(SessionFilter.CLIENT_ATTR), id, user.id(),
                    "shacl.validated", "knowledge_base", id, detail.toString());
        }
        out.set("summary", shacl.summary(id));
        return out;
    }

    /** 违规列表：{@code status} 缺省 open；{@code severity} 可筛；一页最多 {@value ShaclService#MAX_RESULTS} 行。 */
    @GetMapping("/api/v1/kbs/{id}/shacl/results")
    @PreAuthorize("@ss.hasPermi('" + READ + "')")
    public ObjectNode results(@PathVariable UUID id,
                              @RequestParam(required = false) String status,
                              @RequestParam(required = false) String severity,
                              @RequestParam(required = false) Integer limit,
                              @RequestParam(required = false) Integer offset,
                              HttpServletRequest request) {
        rbac.requireKb(user(request), id, Role.VIEWER);
        String s = status == null || status.isBlank() ? "open" : status;
        if (!Set.of("open", "resolved", "accepted").contains(s)) {
            throw AppException.validation("`status` must be open, resolved or accepted");
        }
        if (severity != null && !severity.isBlank()
                && !Set.of(Shacl.VIOLATION, Shacl.WARNING, Shacl.INFO).contains(severity)) {
            throw AppException.validation("`severity` must be violation, warning or info");
        }
        int size = limit == null ? 100 : limit;
        if (size < 1 || size > ShaclService.MAX_RESULTS) {
            throw AppException.validation("`limit` must be between 1 and " + ShaclService.MAX_RESULTS);
        }
        int from = offset == null ? 0 : offset;
        if (from < 0) {
            throw AppException.validation("`offset` must not be negative");
        }
        return shacl.results(id, s, severity == null || severity.isBlank() ? null : severity, size, from);
    }

    /** 人认可这一处违规。 */
    @PostMapping("/api/v1/kbs/{id}/shacl/results/{violationId}/accept")
    @PreAuthorize("@ss.hasPermi('knowledge:review:edit')")
    public Map<String, Boolean> accept(@PathVariable UUID id, @PathVariable UUID violationId,
                                       HttpServletRequest request) {
        UserRow user = user(request);
        rbac.requireKb(user, id, Role.EDITOR);
        shacl.accept(id, violationId, user.id());
        audit.record((ClientContext)
                request.getAttribute(SessionFilter.CLIENT_ATTR), id, user.id(), "shacl.accepted",
                "shacl_violation", violationId, "{}");
        return Map.of("ok", true);
    }

    /** 形状文档（导入的形状 + 本体的约束写成的 SHACL）。 */
    @GetMapping("/api/v1/kbs/{id}/shacl/shapes")
    @PreAuthorize("@ss.hasPermi('" + READ + "')")
    public ResponseEntity<byte[]> shapes(@PathVariable UUID id,
                                         @RequestParam(required = false) String format,
                                         HttpServletRequest request) throws Exception {
        rbac.requireKb(user(request), id, Role.VIEWER);
        return download(shacl.shapesDocument(id), format, id, "shapes");
    }

    /** 校验报告（sh:ValidationReport：开着的 SHACL 违规 + 开着的原生公理违规）。 */
    @GetMapping("/api/v1/kbs/{id}/shacl/report")
    @PreAuthorize("@ss.hasPermi('" + READ + "')")
    public ResponseEntity<byte[]> report(@PathVariable UUID id,
                                         @RequestParam(required = false) String format,
                                         HttpServletRequest request) throws Exception {
        rbac.requireKb(user(request), id, Role.VIEWER);
        return download(shacl.reportModel(id), format, id, "report");
    }

    private static ResponseEntity<byte[]> download(Model model,
                                                   String format, UUID kbId, String what) {
        Lang lang = switch (format == null ? "ttl" : format.trim().toLowerCase()) {
            case "ttl", "turtle" -> Lang.TURTLE;
            case "nt" -> Lang.NTRIPLES;
            case "rdfxml", "rdf", "xml" -> Lang.RDFXML;
            case "jsonld", "json" -> Lang.JSONLD;
            default -> throw AppException.validation("Unknown `format` (expected ttl, nt, rdfxml or jsonld)");
        };
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        RDFDataMgr.write(out, model, lang);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, lang.getContentType().toHeaderString())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"kb-" + kbId + "-shacl-" + what + "." + lang.getFileExtensions().get(0) + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(out.toByteArray());
    }

    private static UserRow user(HttpServletRequest request) {
        UserRow user = (UserRow) request.getAttribute(SessionFilter.USER_ATTR);
        if (user == null) {
            throw AppException.UNAUTHORIZED;
        }
        return user;
    }
}
