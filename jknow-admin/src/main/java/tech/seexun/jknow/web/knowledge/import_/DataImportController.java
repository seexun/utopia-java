package tech.seexun.jknow.web.knowledge.import_;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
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
 * 数据导入的 HTTP 面：两类导入各自的预览与导入（RDF、表格），加上两类共用的记录
 * （历史、进度、重新导入）。
 *
 * <p>预览与导入分开两个端点，<b>绝不让上传一个文件就不可逆地改掉本体和图</b>；两者跑同一个
 * 计划。导入是排一个后台任务（{@link RdfImportService#JOB_KIND}、
 * {@link TableImportService#JOB_KIND}），进度看记录。
 *
 * <p>权限按导入的是什么查：RDF 文件里带本体词表要本体编辑权，带实例数据要图谱编辑权；
 * 表格导入只落实体与事实，要图谱编辑权。看历史与进度只要能看图谱或本体。
 */
@RestController
public class DataImportController {

    static final String ONTOLOGY_EDIT = "knowledge:ontology:edit";
    static final String GRAPH_EDIT = "knowledge:graph:edit";
    private static final String READ = "knowledge:graph:list,knowledge:ontology:list";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final RdfImportService rdf;
    private final TableImportService table;
    private final ImportRunner runner;
    private final KbAccess rbac;
    private final PermissionService perms;

    public DataImportController(RdfImportService rdf, TableImportService table, ImportRunner runner,
                                KbAccess rbac, PermissionService perms) {
        this.rdf = rdf;
        this.table = table;
        this.runner = runner;
        this.rbac = rbac;
        this.perms = perms;
    }

    // ---- RDF ----

    /** 先看会发生什么。只算不写。 */
    @PostMapping("/api/v1/kbs/{kbId}/imports/preview")
    @PreAuthorize("@ss.hasAnyPermi('" + ONTOLOGY_EDIT + "," + GRAPH_EDIT + "')")
    public ObjectNode rdfPreview(@PathVariable UUID kbId, MultipartHttpServletRequest multipart,
                                 HttpServletRequest request) {
        rbac.requireKb(user(request), kbId, Role.EDITOR);
        ImportRunner.Upload upload = ImportRunner.readUpload(multipart);
        RdfImportService.FilePlan planned = rdf.plan(kbId, upload.filename(), upload.bytes(),
                nameLang(multipart));
        requireParts(planned);
        return planned.toJson();
    }

    /** 导入：原文进库、建记录、排任务。表单里的 {@code name_lang}（可缺）是实体的主名字用哪种语言。 */
    @PostMapping("/api/v1/kbs/{kbId}/imports")
    @PreAuthorize("@ss.hasAnyPermi('" + ONTOLOGY_EDIT + "," + GRAPH_EDIT + "')")
    public ObjectNode rdfApply(@PathVariable UUID kbId, MultipartHttpServletRequest multipart,
                               HttpServletRequest request) {
        UserRow user = user(request);
        rbac.requireKb(user, kbId, Role.EDITOR);
        ImportRunner.Upload upload = ImportRunner.readUpload(multipart);
        RdfImportService.FilePlan planned = rdf.plan(kbId, upload.filename(), upload.bytes(),
                nameLang(multipart));
        requireParts(planned);
        return queued(rdf.enqueue(kbId, user.id(), planned, upload.bytes()));
    }

    // ---- 表格 ----

    /**
     * 表格导入的预览：表单里 {@code sheet}（可缺，换工作表看表头用）、{@code mapping}
     * （可缺，JSON：没带只看表的形状，带了再算计划）。
     */
    @PostMapping("/api/v1/kbs/{kbId}/imports/table/preview")
    @PreAuthorize("@ss.hasPermi('" + GRAPH_EDIT + "')")
    public ObjectNode tablePreview(@PathVariable UUID kbId, MultipartHttpServletRequest multipart,
                                   HttpServletRequest request) {
        rbac.requireKb(user(request), kbId, Role.EDITOR);
        ImportRunner.Upload upload = ImportRunner.readUpload(multipart);
        return table.preview(kbId, upload.filename(), upload.bytes(),
                multipart.getParameter("sheet"), mapping(multipart));
    }

    /** 表格导入：表单里的 {@code mapping} 必带。 */
    @PostMapping("/api/v1/kbs/{kbId}/imports/table")
    @PreAuthorize("@ss.hasPermi('" + GRAPH_EDIT + "')")
    public ObjectNode tableApply(@PathVariable UUID kbId, MultipartHttpServletRequest multipart,
                                 HttpServletRequest request) {
        UserRow user = user(request);
        rbac.requireKb(user, kbId, Role.EDITOR);
        ImportRunner.Upload upload = ImportRunner.readUpload(multipart);
        return queued(table.enqueue(kbId, user.id(), upload.filename(), upload.bytes(),
                mapping(multipart)));
    }

    // ---- 记录（两类共用） ----

    /** 导入历史（近 50 条）。 */
    @GetMapping("/api/v1/kbs/{kbId}/imports")
    @PreAuthorize("@ss.hasAnyPermi('" + READ + "')")
    public ObjectNode history(@PathVariable UUID kbId, HttpServletRequest request) {
        rbac.requireKb(user(request), kbId, Role.VIEWER);
        ObjectNode out = JSON.createObjectNode();
        var arr = out.putArray("imports");
        for (var row : runner.history(kbId)) {
            arr.add(runner.toJson(row));
        }
        return out;
    }

    /** 一条记录：进度轮询看它。 */
    @GetMapping("/api/v1/kbs/{kbId}/imports/{importId}")
    @PreAuthorize("@ss.hasAnyPermi('" + READ + "')")
    public ObjectNode get(@PathVariable UUID kbId, @PathVariable UUID importId,
                          HttpServletRequest request) {
        rbac.requireKb(user(request), kbId, Role.VIEWER);
        return runner.toJson(runner.get(kbId, importId));
    }

    /** 重新导入：用那条记录的原文（和当时的选择）再排一次，按它是哪一类导入走，权限照旧查。 */
    @PostMapping("/api/v1/kbs/{kbId}/imports/{importId}/retry")
    @PreAuthorize("@ss.hasAnyPermi('" + ONTOLOGY_EDIT + "," + GRAPH_EDIT + "')")
    public ObjectNode retry(@PathVariable UUID kbId, @PathVariable UUID importId,
                            HttpServletRequest request) {
        UserRow user = user(request);
        rbac.requireKb(user, kbId, Role.EDITOR);
        ImportRunner.Source source = runner.source(kbId, importId);
        switch (source.kind()) {
            case ImportRunner.RDF -> {
                RdfImportService.FilePlan planned = rdf.plan(kbId, source.filename(),
                        source.bytes(), source.nameLang());
                requireParts(planned);
                return queued(rdf.enqueue(kbId, user.id(), planned, source.bytes()));
            }
            case ImportRunner.TABLE -> {
                if (!perms.hasPermi(GRAPH_EDIT)) {
                    throw AppException.FORBIDDEN;
                }
                return queued(table.enqueue(kbId, user.id(), source.filename(), source.bytes(),
                        source.mapping()));
            }
            default -> throw new IllegalStateException("unknown import kind: " + source.kind());
        }
    }

    /** 图谱重建确认框要的数：库里现在有多少实体、事实是导进来的。 */
    @GetMapping("/api/v1/kbs/{kbId}/imports/summary")
    @PreAuthorize("@ss.hasAnyPermi('" + READ + "')")
    public ObjectNode importedCounts(@PathVariable UUID kbId, HttpServletRequest request) {
        rbac.requireKb(user(request), kbId, Role.VIEWER);
        return runner.importedCounts(kbId);
    }

    private ObjectNode queued(ImportRunner.Queued queued) {
        ObjectNode out = JSON.createObjectNode();
        out.put("id", queued.importId().toString());
        return out;
    }

    /** 表单里选定的名字语言；没带、带了空白都算没选。 */
    private static String nameLang(MultipartHttpServletRequest multipart) {
        String lang = multipart.getParameter("name_lang");
        return lang == null || lang.isBlank() ? null : lang.strip();
    }

    /** 表单里的映射（JSON 文本）；没带回 null，不是 JSON 是 422。 */
    private static JsonNode mapping(MultipartHttpServletRequest multipart) {
        String raw = multipart.getParameter("mapping");
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return JSON.readTree(raw);
        } catch (JsonProcessingException e) {
            throw AppException.invalid("bad_mapping", "mapping is not valid JSON");
        }
    }

    /** RDF 文件里有的那一层，得有对应的编辑权。SHACL 形状是本体的约束，跟本体一层走。 */
    private void requireParts(RdfImportService.FilePlan planned) {
        if ((planned.hasVocabulary() || planned.shapes() > 0) && !perms.hasPermi(ONTOLOGY_EDIT)) {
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
