package tech.seexun.jknow.web.knowledge.import_;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.framework.web.service.PermissionService;
import tech.seexun.jknow.web.knowledge.auth.SessionFilter;
import tech.seexun.jknow.web.knowledge.rbac.KbAccess;
import tech.seexun.jknow.web.knowledge.rbac.Role;
import tech.seexun.jknow.store.entity.UserRow;

/**
 * RDF 导入的 HTTP 面：预览、导入、历史、进度、重新导入。
 *
 * <p>预览与导入分开两个端点，<b>绝不让上传一个文件就不可逆地改掉本体和图</b>；两者跑同一个
 * plan。导入是排一个后台任务（{@link RdfImportService#JOB_KIND}），进度看记录。
 *
 * <p>权限按文件里有什么查：带本体词表要本体编辑权，带实例数据要图谱编辑权。看历史与进度
 * 只要能看图谱或本体。
 */
@RestController
public class RdfImportController {

    static final String ONTOLOGY_EDIT = "knowledge:ontology:edit";
    static final String GRAPH_EDIT = "knowledge:graph:edit";
    private static final String READ = "knowledge:graph:list,knowledge:ontology:list";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final RdfImportService service;
    private final KbAccess rbac;
    private final PermissionService perms;

    public RdfImportController(RdfImportService service, KbAccess rbac, PermissionService perms) {
        this.service = service;
        this.rbac = rbac;
        this.perms = perms;
    }

    /** 先看会发生什么。只算不写。 */
    @PostMapping("/api/v1/kbs/{kbId}/imports/preview")
    @PreAuthorize("@ss.hasAnyPermi('" + ONTOLOGY_EDIT + "," + GRAPH_EDIT + "')")
    public ObjectNode preview(@PathVariable UUID kbId, MultipartHttpServletRequest multipart,
                              HttpServletRequest request) {
        rbac.requireKb(user(request), kbId, Role.EDITOR);
        RdfImportService.Upload upload = RdfImportService.readUpload(multipart);
        RdfImportService.FilePlan planned = service.plan(kbId, upload.filename(), upload.bytes(),
                nameLang(multipart));
        requireParts(planned);
        return planned.toJson();
    }

    /** 导入：原文进库、建记录、排任务。表单里的 {@code name_lang}（可缺）是实体的主名字用哪种语言。 */
    @PostMapping("/api/v1/kbs/{kbId}/imports")
    @PreAuthorize("@ss.hasAnyPermi('" + ONTOLOGY_EDIT + "," + GRAPH_EDIT + "')")
    public ObjectNode apply(@PathVariable UUID kbId, MultipartHttpServletRequest multipart,
                            HttpServletRequest request) {
        UserRow user = user(request);
        rbac.requireKb(user, kbId, Role.EDITOR);
        RdfImportService.Upload upload = RdfImportService.readUpload(multipart);
        RdfImportService.FilePlan planned = service.plan(kbId, upload.filename(), upload.bytes(),
                nameLang(multipart));
        requireParts(planned);
        return queued(service.enqueue(kbId, user.id(), planned, upload.bytes()));
    }

    /** 导入历史（近 50 条）。 */
    @GetMapping("/api/v1/kbs/{kbId}/imports")
    @PreAuthorize("@ss.hasAnyPermi('" + READ + "')")
    public ObjectNode history(@PathVariable UUID kbId, HttpServletRequest request) {
        rbac.requireKb(user(request), kbId, Role.VIEWER);
        ObjectNode out = JSON.createObjectNode();
        var arr = out.putArray("imports");
        for (var row : service.history(kbId)) {
            arr.add(service.toJson(row));
        }
        return out;
    }

    /** 一条记录：进度轮询看它。 */
    @GetMapping("/api/v1/kbs/{kbId}/imports/{importId}")
    @PreAuthorize("@ss.hasAnyPermi('" + READ + "')")
    public ObjectNode get(@PathVariable UUID kbId, @PathVariable UUID importId,
                          HttpServletRequest request) {
        rbac.requireKb(user(request), kbId, Role.VIEWER);
        return service.toJson(service.get(kbId, importId));
    }

    /** 重新导入：用那条记录的原文再排一次，权限照文件里有的那一层查。 */
    @PostMapping("/api/v1/kbs/{kbId}/imports/{importId}/retry")
    @PreAuthorize("@ss.hasAnyPermi('" + ONTOLOGY_EDIT + "," + GRAPH_EDIT + "')")
    public ObjectNode retry(@PathVariable UUID kbId, @PathVariable UUID importId,
                            HttpServletRequest request) {
        UserRow user = user(request);
        rbac.requireKb(user, kbId, Role.EDITOR);
        var source = service.source(kbId, importId);
        RdfImportService.FilePlan planned = service.plan(kbId, source.filename(), source.bytes(),
                source.nameLang());
        requireParts(planned);
        return queued(service.enqueue(kbId, user.id(), planned, source.bytes()));
    }

    /** 图谱重建确认框要的数：库里现在有多少实体、事实是导进来的。 */
    @GetMapping("/api/v1/kbs/{kbId}/imports/summary")
    @PreAuthorize("@ss.hasAnyPermi('" + READ + "')")
    public ObjectNode importedCounts(@PathVariable UUID kbId, HttpServletRequest request) {
        rbac.requireKb(user(request), kbId, Role.VIEWER);
        return service.importedCounts(kbId);
    }

    private ObjectNode queued(RdfImportService.Queued queued) {
        ObjectNode out = JSON.createObjectNode();
        out.put("id", queued.importId().toString());
        return out;
    }

    /** 表单里选定的名字语言；没带、带了空白都算没选。 */
    private static String nameLang(MultipartHttpServletRequest multipart) {
        String lang = multipart.getParameter("name_lang");
        return lang == null || lang.isBlank() ? null : lang.strip();
    }

    /** 文件里有的那一层，得有对应的编辑权。 */
    private void requireParts(RdfImportService.FilePlan planned) {
        if (planned.hasVocabulary() && !perms.hasPermi(ONTOLOGY_EDIT)) {
            throw AppException.FORBIDDEN;
        }
        if (planned.hasEntities() && !perms.hasPermi(GRAPH_EDIT)) {
            throw AppException.FORBIDDEN;
        }
    }

    private static UserRow user(HttpServletRequest request) {
        UserRow user = (UserRow) request.getAttribute(SessionFilter.USER_ATTR);
        if (user == null) {
            throw AppException.UNAUTHORIZED;
        }
        return user;
    }
}
