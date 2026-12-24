package tech.seexun.jknow.web.knowledge.import_;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.framework.web.service.PermissionService;
import tech.seexun.jknow.store.SourcesService;
import tech.seexun.jknow.store.entity.KbRow;
import tech.seexun.jknow.store.entity.SourceRow;
import tech.seexun.jknow.store.entity.UserRow;
import tech.seexun.jknow.web.knowledge.auth.SessionFilter;
import tech.seexun.jknow.web.knowledge.rbac.KbAccess;
import tech.seexun.jknow.web.knowledge.rbac.Role;

/**
 * 数据库表来源的 HTTP 面（V0127，原系统没有这个功能）：向导三步各要一个读接口（可选的数据源、
 * 表结构、单表预演），加上右侧的实体列表。来源本身的建 / 改 / 删除了 {@code kind = database}
 * 之外与别的来源同一条路，仍在 {@code SourcesController}。
 *
 * <p>权限：向导与预演要写图谱的门槛（库编辑者 + 来源编辑权 + 图谱编辑权）；实体列表能看库就能看。
 */
@RestController
public class TableSourceController {

    private final TableSourceService service;
    private final SourcesService sources;
    private final KbAccess rbac;
    private final PermissionService perms;

    public TableSourceController(TableSourceService service, SourcesService sources, KbAccess rbac,
                                 PermissionService perms) {
        this.service = service;
        this.sources = sources;
        this.rbac = rbac;
        this.perms = perms;
    }

    // ---- 向导 ----

    /** 第一步的下拉：已挂载的数据源；能挂载的人还看得到授给工作区、没挂载的。 */
    @GetMapping("/api/v1/kbs/{kbId}/database-sources/options")
    @PreAuthorize("@ss.hasPermi('" + TableSourceService.INGEST_EDIT + "')")
    public ObjectNode options(@PathVariable UUID kbId, HttpServletRequest request) {
        UserRow user = user(request);
        return service.options(requireEditor(kbId, user), user);
    }

    /** 第二步的表结构：{@code data_source_id} 必带。 */
    @GetMapping("/api/v1/kbs/{kbId}/database-sources/schema")
    @PreAuthorize("@ss.hasPermi('" + TableSourceService.INGEST_EDIT + "')")
    public ObjectNode schema(@PathVariable UUID kbId, @RequestParam("data_source_id") UUID dataSourceId,
                             HttpServletRequest request) {
        UserRow user = user(request);
        return service.schema(requireEditor(kbId, user), user, dataSourceId);
    }

    /** 映射一步的下拉：能选的实体类；带 {@code entity_type} 再给这个类能映射的属性与关系。 */
    @GetMapping("/api/v1/kbs/{kbId}/database-sources/ontology")
    @PreAuthorize("@ss.hasPermi('" + TableSourceService.INGEST_EDIT + "')")
    public ObjectNode ontology(@PathVariable UUID kbId,
                               @RequestParam(value = "entity_type", required = false) String entityType,
                               HttpServletRequest request) {
        UserRow user = user(request);
        return service.ontology(requireEditor(kbId, user).id(), entityType);
    }

    /** 第三步的预演：{ data_source_id, table: {…}, source_id? }。只读不写。 */
    @PostMapping("/api/v1/kbs/{kbId}/database-sources/preview")
    @PreAuthorize("@ss.hasPermi('" + TableSourceService.INGEST_EDIT + "')")
    public ObjectNode preview(@PathVariable UUID kbId, @RequestBody JsonNode body,
                              HttpServletRequest request) {
        UserRow user = user(request);
        return service.preview(requireEditor(kbId, user), user, body);
    }

    // ---- 实体列表 ----

    /** 这个来源同步进来的实体：{@code q} 名称模糊、{@code type} 类的 key、{@code table} 表、分页。 */
    @GetMapping("/api/v1/kbs/{kbId}/database-sources/{sourceId}/entities")
    public ObjectNode entities(@PathVariable UUID kbId, @PathVariable UUID sourceId,
                               @RequestParam(value = "q", required = false) String q,
                               @RequestParam(value = "type", required = false) String type,
                               @RequestParam(value = "table", required = false) String table,
                               @RequestParam(value = "page", defaultValue = "1") int page,
                               @RequestParam(value = "size", defaultValue = "20") int size,
                               HttpServletRequest request) {
        rbac.requireKb(user(request), kbId, Role.VIEWER);
        SourceRow source = sources.require(sourceId);
        if (!source.kbId().equals(kbId) || !TableSourceConfig.KIND.equals(source.kind())) {
            throw AppException.NOT_FOUND;
        }
        return service.entities(source, q, type, table, page, size);
    }

    // ==== 共用 ====

    /** 库编辑者，且另有图谱编辑权——数据库来源往图谱里写实。返回库行（服务层判挂载要用）。 */
    private KbRow requireEditor(UUID kbId, UserRow user) {
        KbRow kb = rbac.requireKb(user, kbId, Role.EDITOR);
        if (!perms.hasPermi(TableSourceService.GRAPH_EDIT)) {
            throw AppException.FORBIDDEN;
        }
        return kb;
    }

    private static UserRow user(HttpServletRequest request) {
        UserRow user = (UserRow) request.getAttribute(SessionFilter.USER_ATTR);
        if (user == null) {
            throw AppException.UNAUTHORIZED;
        }
        return user;
    }
}
