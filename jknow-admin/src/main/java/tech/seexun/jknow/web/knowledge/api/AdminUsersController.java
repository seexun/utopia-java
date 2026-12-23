package tech.seexun.jknow.web.knowledge.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.common.utils.AccountRules;
import tech.seexun.jknow.web.knowledge.auth.AuditService;
import tech.seexun.jknow.web.knowledge.auth.ClientContext;
import tech.seexun.jknow.web.knowledge.auth.SessionFilter;
import tech.seexun.jknow.web.knowledge.query.QueryEngines;
import tech.seexun.jknow.store.entity.ModelLimitRow;
import tech.seexun.jknow.store.entity.OrgUser;
import tech.seexun.jknow.store.entity.UserRow;
import tech.seexun.jknow.store.DatasourcesService;
import tech.seexun.jknow.store.mapper.AdminMapper;
import tech.seexun.jknow.store.mapper.DeploymentSettingsMapper;
import tech.seexun.jknow.store.mapper.WorkspaceMapper;

/**
 * 组织用户面 + 管理员面 + 部署配置（对齐旧仓库 members_routes.rs:30-54、
 * admin_routes.rs:15-41）。**15×403 判定链**：/users/deactivated 与 /admin/* 全部端点
 * 在 Rust 都是 require_admin 首步（admin_routes.rs:15-21 require_admin /
 * members_routes.rs:48-50 / datasource_routes 的管理员分支），非 admin 一律
 * 403 "You don't have permission to do that"——Java 侧同一道门先于一切。
 *
 * <p>管理员 happy path 全量接真：读面 SQL 逐字（AdminMapper）；数据源写面自 M5 任务 3
 * 起（query 包六引擎）；代开账号走若依 ISysUserService 同一条路（账号 + memberships
 * 角色），停/复活是状态位软口径（角色与成员资格全保留），部署配置与模型限额落
 * {@link AdminWrites}。停用/删除类操作同步踢在线会话并清知识接口身份缓存（C2）。
 * 注册开关只剩若依参数 sys.account.registerUser 一处管（部署页的 open_registration
 * 已随列删除退役——界面上它是死的，还和实际打架）。
 */
@RestController
@PreAuthorize("@ss.hasPermi('knowledge:settings:list')")
public class AdminUsersController {

    /** SecretsBox 打不开密文时的约定 code（G.1， SecretsBox 归知识域任务改）。 */
    private static final String SECRET_UNOPENABLE = "secret_unopenable";

    private final WorkspaceMapper workspaces;
    private final AdminMapper admin;
    private final DatasourcesService datasources;
    private final DeploymentSettingsMapper deploymentSettings;
    private final AuditService audit;
    private final ObjectMapper mapper;
    private final AdminWrites adminWrites;
    private final tech.seexun.jknow.system.service.ISysUserService userService;
    private final tech.seexun.jknow.framework.web.service.TokenService tokenService;
    private final tech.seexun.jknow.web.knowledge.auth.UtopiaUuidResolver utopiaUuidResolver;
    private final tech.seexun.jknow.store.mapper.MembersWriteMapper membersWrite;

    public AdminUsersController(WorkspaceMapper workspaces, AdminMapper admin,
                                DatasourcesService datasources,
                                DeploymentSettingsMapper deploymentSettings,
                                AuditService audit, ObjectMapper mapper, AdminWrites adminWrites,
                                tech.seexun.jknow.system.service.ISysUserService userService,
                                tech.seexun.jknow.framework.web.service.TokenService tokenService,
                                tech.seexun.jknow.web.knowledge.auth.UtopiaUuidResolver utopiaUuidResolver,
                                tech.seexun.jknow.store.mapper.MembersWriteMapper membersWrite) {
        this.workspaces = workspaces;
        this.admin = admin;
        this.datasources = datasources;
        this.deploymentSettings = deploymentSettings;
        this.audit = audit;
        this.mapper = mapper;
        this.adminWrites = adminWrites;
        this.userService = userService;
        this.tokenService = tokenService;
        this.utopiaUuidResolver = utopiaUuidResolver;
        this.membersWrite = membersWrite;
    }

    // ---- GET /api/v1/users（members_routes.rs:30-37 org_users：非 admin 可读的选人器） ----

    @GetMapping("/api/v1/users")
    public List<OrgUser> orgUsers(HttpServletRequest request) {
        UserRow user = user(request);
        return workspaces.selectOrgUsers(user.orgId());
    }

    // ---- GET /api/v1/users/deactivated（members_routes.rs:44-54：仅管理员） ----

    @GetMapping("/api/v1/users/deactivated")
    public List<OrgUser> deactivatedUsers(HttpServletRequest request) {
        UserRow user = requireAdmin(request);
        return workspaces.selectDeactivatedUsers(user.orgId());
    }

    // ---- GET /api/v1/admin/deployment（admin_routes.rs:23-41） ----

    @GetMapping("/api/v1/admin/deployment")
    public JsonNode getDeployment(HttpServletRequest request) {
        requireAdmin(request);
        String ontoLang = admin.selectDefaultOntologyLang();
        Integer workers = admin.selectWorkerConcurrency();
        List<ModelLimitRow> limits = admin.selectModelLimits();
        Integer dflt = admin.selectDefaultModelConcurrency();
        ArrayNode inUse = mapper.createArrayNode();
        for (AdminMapper.InUseModel m : admin.selectModelsInUse()) {
            ObjectNode row = mapper.createObjectNode();
            row.put("base_url", m.baseUrl());
            row.put("model", m.model());
            row.put("kind", m.kind());
            inUse.add(row);
        }
        ObjectNode out = mapper.createObjectNode();
        out.put("worker_concurrency", workers == null ? 64 : workers);
        // 没有部署设置行时的兜底是中文（V0126 起与列缺省一致；原系统 'en'）
        out.put("default_ontology_lang", ontoLang == null ? "zh" : ontoLang);
        out.set("model_limits", mapper.valueToTree(limits));
        out.put("default_model_concurrency", dflt == null ? 10 : dflt);
        out.set("models_in_use", inUse);
        return out;
    }

    // ---- admin 面账号写路径（admin_routes.rs:107-200；M13 空壳收口） ----

    /** 若依内置「普通角色」（role_key=common，V0000 基线自带）：知识区的 :list/:edit
     *  权限位都挂在它身上——代开账号必须授它，否则账号登得进去、进系统处处 403、
     *  菜单是空的。V0117 起它只持知识菜单（27 行）：授它拿不到系统管理 / 监控 / 工具。
     *  绝不授角色 1：界面下拉的 admin/editor/viewer 是**工作区角色**
     *  （落点 memberships.role），工作区管理员 ≠ 部署级系统管理员。 */
    private static final long COMMON_ROLE_ID = 2L;

    /** admin_routes.rs:107-146 create_user：账号走若依同一条路（ISysUserService.insertUser，
     *  user_name=email、BCrypt 口令、utopia_uuid 由库缺省生成），授若依「普通角色」
     *  （{@link #COMMON_ROLE_ID}），memberships 落请求指定工作区的 admin/editor/viewer
     *  角色——工作区层面的权限高低由成员角色决定，与系统管理建用户的现有做法一致。
     *  校验 422：邮箱非空且 ≤50、显示名 1–30（nick_name varchar(30)）、口令 5–20
     *  （与登录前置校验同一把尺）、role 三值、在职邮箱唯一；工作区不存在 404。 */
    @PreAuthorize("@ss.hasPermi('knowledge:settings:edit')")
    @PostMapping("/api/v1/admin/users")
    public JsonNode createUser(@RequestBody JsonNode body, HttpServletRequest request) {
        requireAdmin(request);
        String email = body.path("email").asText("").trim();
        String displayName = body.path("display_name").asText("").trim();
        String password = body.path("password").asText("");
        String role = body.path("role").asText("");
        // 邮箱在本接口是登录名，必填（AccountRules 的「填了才校验」口径对登录名不适用）
        if (email.isEmpty() || !AccountRules.isEmailValid(email) || email.length() > 50) {
            throw AppException.invalid("bad_email", "Email must be a non-empty address of at most 50 characters");
        }
        if (displayName.isEmpty() || displayName.codePointCount(0, displayName.length()) > 30) {
            throw AppException.invalid("bad_display_name", "Display name must be 1-30 characters");
        }
        if (!AccountRules.isPasswordValid(password)) {
            throw AppException.invalid("bad_password", "Password must be 5-20 characters");
        }
        if (!"admin".equals(role) && !"editor".equals(role) && !"viewer".equals(role)) {
            throw AppException.invalid("bad_role", "Role must be admin, editor or viewer");
        }
        if (adminWrites.activeUuidByUserName(email) != null) {
            throw AppException.invalid("email_taken", "Email already exists");
        }
        UUID workspaceId = workspaceIdOf(body);
        tech.seexun.jknow.common.core.domain.entity.SysUser newUser =
                new tech.seexun.jknow.common.core.domain.entity.SysUser();
        newUser.setUserName(email);
        newUser.setNickName(displayName);
        newUser.setEmail(email);
        newUser.setStatus("0");
        newUser.setPassword(tech.seexun.jknow.common.utils.SecurityUtils.encryptPassword(password));
        // 三种工作区角色都授若依「普通角色」（知识接口的 @ss.hasPermi 挂在若依角色上），
        // 不授超管——工作区管理员只是 memberships.role=admin
        newUser.setRoleIds(new Long[]{COMMON_ROLE_ID});
        userService.insertUser(newUser);
        UUID newUuid = adminWrites.activeUuidByUserName(email);
        membersWrite.upsertMembership(newUuid, workspaceId, role);
        ObjectNode out = mapper.createObjectNode();
        ObjectNode user = out.putObject("user");
        user.put("id", newUuid.toString());
        user.put("email", email);
        user.put("display_name", displayName);
        // 建出来的人只挂「普通角色」，不是系统管理员——is_admin 照实为 false
        user.put("is_admin", false);
        return out;
    }

    /** 建号落点的工作区：请求体必填（成员表显示的是当前工作区，建完人刷的也是它）。 */
    private UUID workspaceIdOf(JsonNode body) {
        String raw = body.path("workspace_id").asText("");
        UUID workspaceId;
        try {
            workspaceId = UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw AppException.invalid("bad_workspace", "workspace_id is required and must be a UUID");
        }
        if (!adminWrites.workspaceExists(workspaceId)) {
            throw AppException.NOT_FOUND;
        }
        return workspaceId;
    }

    /** admin_routes.rs:157-175 deactivate_user：DELETE=断访问不是删行——状态位软口径
     *  （status='1'，roles/memberships 全保留，deactivated 列表按同一口径取回）；自己与
     *  内置超管不许停。停完踢在线会话 + 清知识接口身份缓存（C2，立即生效）。 */
    @PreAuthorize("@ss.hasPermi('knowledge:settings:edit')")
    @DeleteMapping("/api/v1/admin/users/{id}")
    public JsonNode deactivateUser(@PathVariable UUID id, HttpServletRequest request) {
        UserRow caller = requireAdmin(request);
        Long userId = adminWrites.userIdByUuid(id);
        if (userId == null) {
            throw AppException.NOT_FOUND;
        }
        if (id.equals(caller.id())) {
            throw AppException.conflict("Cannot deactivate yourself");
        }
        if (userId == 1L) {
            throw AppException.conflict("The built-in admin cannot be deactivated");
        }
        adminWrites.setUserActive(id, false);
        utopiaUuidResolver.evict(userId);
        tokenService.deleteLoginUserByUserId(userId);
        ObjectNode out = mapper.createObjectNode();
        out.put("ok", true);
        return out;
    }

    /** admin_routes.rs:182-200 reactivate_user：状态位回正常（顺带清掉若依侧软删位）。 */
    @PreAuthorize("@ss.hasPermi('knowledge:settings:edit')")
    @PostMapping("/api/v1/admin/users/{id}")
    public JsonNode reactivateUser(@PathVariable UUID id, HttpServletRequest request) {
        requireAdmin(request);
        if (adminWrites.userIdByUuid(id) == null) {
            throw AppException.NOT_FOUND;
        }
        adminWrites.setUserActive(id, true);
        ObjectNode out = mapper.createObjectNode();
        out.put("ok", true);
        return out;
    }

    /** admin_routes.rs:68-94 put_deployment：键全可省（界面一次送一件）。**先把请求体
     *  里出现的键全部校验完，再统一落库**——边校验边写会在后面的键 422 时留下一截
     *  更新。校验域对齐迁移 CHECK：worker 1..256（store 侧 default 方法同判）、缺省
     *  并发 ≥1、本体语言 en/zh、模型限额 1..256（null=删限额行回缺省）。
     *  open_registration 不再收——注册由若依参数 sys.account.registerUser 管。 */
    @PreAuthorize("@ss.hasPermi('knowledge:settings:edit')")
    @PutMapping("/api/v1/admin/deployment")
    public JsonNode putDeployment(@RequestBody JsonNode body, HttpServletRequest request) {
        requireAdmin(request);
        // —— 校验轮：只读不写 ——
        Integer worker = null;
        Integer defaultConcurrency = null;
        String ontologyLang = null;
        String limitBaseUrl = null;
        String limitModel = null;
        Integer limitMax = null;
        boolean hasModelLimit = false;
        if (body.has("worker_concurrency")) {
            worker = body.path("worker_concurrency").asInt();
            if (worker < 1 || worker > 256) {
                throw AppException.invalid("concurrency_range",
                        "worker_concurrency must be between 1 and 256");
            }
        }
        if (body.has("default_model_concurrency")) {
            defaultConcurrency = body.path("default_model_concurrency").asInt(-1);
            if (defaultConcurrency < 1) {
                throw AppException.invalid("concurrency_range",
                        "default_model_concurrency must be at least 1");
            }
        }
        if (body.has("default_ontology_lang")) {
            ontologyLang = body.path("default_ontology_lang").asText("");
            if (!"en".equals(ontologyLang) && !"zh".equals(ontologyLang)) {
                throw AppException.invalid("bad_ontology_lang", "default_ontology_lang must be en or zh");
            }
        }
        if (body.has("model_limit")) {
            com.fasterxml.jackson.databind.JsonNode limit = body.path("model_limit");
            limitBaseUrl = limit.path("base_url").asText("");
            limitModel = limit.path("model").asText("");
            if (limitBaseUrl.isEmpty() || limitModel.isEmpty()) {
                throw AppException.invalid("bad_model_limit", "model_limit needs base_url and model");
            }
            limitMax = limit.path("max_concurrent").isNumber()
                    ? limit.path("max_concurrent").asInt() : null;
            if (limitMax != null && (limitMax < 1 || limitMax > 256)) {
                throw AppException.invalid("concurrency_range",
                        "max_concurrent must be between 1 and 256");
            }
            hasModelLimit = true;
        }
        // —— 写轮：全部键通过才到这里 ——
        if (worker != null) {
            deploymentSettings.updateWorkerConcurrency(worker);
        }
        if (defaultConcurrency != null) {
            adminWrites.updateDefaultModelConcurrency(defaultConcurrency);
        }
        if (ontologyLang != null) {
            adminWrites.updateDefaultOntologyLang(ontologyLang);
        }
        if (hasModelLimit) {
            adminWrites.upsertModelLimit(limitBaseUrl, limitModel, limitMax);
        }
        ObjectNode out = mapper.createObjectNode();
        out.put("ok", true);
        return out;
    }

    // OIDC 管理面（GET/DELETE /api/v1/admin/oidc/identities…）自 M5 任务 2 起由
    // oidc/OidcController 真实现持有（此前的 422 未配置占位随之退役）。

    // ---- 管理员数据源面（datasource_routes.rs admin 分支；M5 任务 3 写面接真） ----

    /** datasource_routes list：全部署每一个源（连接串→无凭据摘要）。 */
    @GetMapping("/api/v1/admin/data-sources")
    public JsonNode listDataSources(HttpServletRequest request) {
        requireAdmin(request);
        ObjectNode out = mapper.createObjectNode();
        out.set("data_sources", mapper.valueToTree(datasources.listAll()));
        return out;
    }

    /**
     * datasource_routes.rs:50-87 create。引擎跟着 scheme 走，界面只有一个连接串输入框；
     * body.engine 只为兼容旧调用留着。连接串的形状在登记时就校验（缺令牌、缺
     * warehouse……），错误信息里带写法——否则要等到「测试」才知道，而那一步只回 ok:false。
     *
     * <p><b>登记完就能挂。</b> 授权是按工作区的（0014），可工作区在界面上已经隐形——
     * 单租户部署只有一个，谁也没见过它的名字。从前登记完还要在卡片上先「授权给工作区」，
     * 等于让人授权一件从没见过的东西，挂载时只得到一句「未授权」。所以登记人所在的每个
     * 工作区一并授权；要收窄，卡片上仍能撤销。
     */
    @PreAuthorize("@ss.hasPermi('knowledge:settings:edit')")
    @PostMapping("/api/v1/admin/data-sources")
    public JsonNode createDataSource(@RequestBody JsonNode body, HttpServletRequest request) {
        UserRow user = requireAdmin(request);
        String connString = body.path("conn_string").asText("");
        String engine = DatasourcesController.engineOf(connString);
        try {
            QueryEngines.engineFor(engine, connString);
        } catch (Exception e) {
            throw AppException.invalid("bad_conn_string", String.valueOf(e.getMessage()));
        }
        UUID id = datasources.create(body.path("name").asText(""), engine, connString, user.id());
        for (var ws : workspaces.listForUser(user.id())) {
            datasources.grant(id, ws.id(), user.id());
        }
        ObjectNode out = mapper.createObjectNode();
        out.put("id", id.toString());
        return out;
    }

    /**
     * datasource_routes.rs:99-133 test_conn：存之前先试一次。<b>这一步不落库</b>——登记
     * 表单里那个「测试连接」按的是它。把引擎的报错原样带回去：密码错、库名拼错、端口不通，
     * 是三件不同的事，人得知道是哪一件。
     */
    @PreAuthorize("@ss.hasPermi('knowledge:settings:edit')")
    @PostMapping("/api/v1/admin/data-sources/test")
    public JsonNode testDataSources(@RequestBody JsonNode body, HttpServletRequest request) {
        requireAdmin(request);
        String connString = body.path("conn_string").asText("");
        String engine = DatasourcesController.engineOf(connString);
        // 连接串的形状（缺令牌、缺 warehouse……）与连得上连不上分开报：前者是写错了，
        // 后者是环境问题，两句话对人的下一步动作不一样
        ObjectNode out = mapper.createObjectNode();
        try {
            QueryEngines.engineFor(engine, connString);
        } catch (Exception e) {
            throw AppException.invalid("bad_conn_string", String.valueOf(e.getMessage()));
        }
        out.put("ok", true);
        out.put("engine", engine);
        try {
            QueryEngines.engineFor(engine, connString).test();
        } catch (Exception e) {
            out.put("ok", false);
            out.put("error", connectFailureReason(e));
        }
        return out;
    }

    /** datasource_routes.rs:135-148 test（按 id）：结果落行（record_test）。密文用旧钥匙
     *  封的源打不开不是服务器故障（M14/MP1）——照常记最近测试失败，原因带给页面，
     *  上一版这里 500 且「最近测试」不动（开封在 try 之外）。 */
    @PreAuthorize("@ss.hasPermi('knowledge:settings:edit')")
    @PostMapping("/api/v1/admin/data-sources/{id}/test")
    public JsonNode testDataSource(@PathVariable UUID id, HttpServletRequest request) {
        requireAdmin(request);
        DatasourcesService.EngineAndConn ec;
        try {
            ec = datasources.engineAndConn(id);
        } catch (Exception e) {
            // 404（源没了）等真异常原样抛；只有密文打不开才折成 ok:false
            if (!isSecretUnopenable(e)) {
                throw e;
            }
            datasources.recordTest(id, false);
            return testResult(false, readableReason(e));
        }
        boolean ok;
        String error = null;
        try {
            QueryEngines.engineFor(ec.engine(), ec.conn()).test();
            ok = true;
        } catch (Exception e) {
            ok = false;
            error = connectFailureReason(e);
        }
        datasources.recordTest(id, ok);
        return testResult(ok, error);
    }

    /** 测试结果（失败带可读原因，页面的「最近测试」随 ok 刷新）。 */
    private JsonNode testResult(boolean ok, String error) {
        ObjectNode out = mapper.createObjectNode();
        out.put("ok", ok);
        if (error != null) {
            out.put("error", error);
        }
        return out;
    }

    /**
     * 连不上的原因，给人看的一句。驱动顶层的话常常笼统——PG 的「尝试连线已失败」，
     * 分不出域名解析不到、端口不通还是超时，这些在异常链的下一层；把下一层的话
     * （取第一行）接在后面。
     */
    static String connectFailureReason(Throwable e) {
        String top = String.valueOf(e.getMessage());
        Throwable cause = e.getCause();
        if (cause == null || cause == e || cause.getMessage() == null) {
            return top;
        }
        String detail = cause.getMessage().split("\n")[0];
        if (detail.isBlank() || top.contains(detail)) {
            return top;
        }
        return top + "（" + cause.getClass().getSimpleName() + ": " + detail + "）";
    }

    /** 密文打不开的判定：DatasourcesService.engineAndConn 抛约定 code（M14/G.1）。 */
    private static boolean isSecretUnopenable(Throwable e) {
        return e instanceof AppException ae && SECRET_UNOPENABLE.equals(ae.code().orElse(null));
    }

    /** 打不开的原因文案（engineAndConn 的中文提示），给页面的 error 字段。 */
    private static String readableReason(Throwable e) {
        return String.valueOf(e.getMessage());
    }

    /** datasource_routes.rs:89-97 delete。 */
    @PreAuthorize("@ss.hasPermi('knowledge:settings:edit')")
    @DeleteMapping("/api/v1/admin/data-sources/{id}")
    public JsonNode deleteDataSource(@PathVariable UUID id, HttpServletRequest request) {
        requireAdmin(request);
        datasources.delete(id);
        ObjectNode out = mapper.createObjectNode();
        out.put("ok", true);
        return out;
    }

    /** datasource_routes.rs:404-416 grants：一个源授给了哪些工作区。 */
    @GetMapping("/api/v1/admin/data-sources/{id}/grants")
    public JsonNode grants(@PathVariable UUID id, HttpServletRequest request) {
        requireAdmin(request);
        ObjectNode out = mapper.createObjectNode();
        out.set("workspaces", mapper.valueToTree(datasources.grantsForSource(id)));
        return out;
    }

    /**
     * datasource_routes.rs:418-436 grant：授权一个工作区用这个源（幂等）。
     * 授权与挂载是两层，各有各的主人（0014）——两层都是多对多，挂载只能在授权过的集合里挑。
     */
    @PreAuthorize("@ss.hasPermi('knowledge:settings:edit')")
    @PutMapping("/api/v1/admin/data-sources/{id}/grants/{workspaceId}")
    public JsonNode grant(@PathVariable UUID id, @PathVariable UUID workspaceId,
                          HttpServletRequest request) {
        UserRow user = requireAdmin(request);
        requireExists(adminWrites.dataSourceExists(id), adminWrites.workspaceExists(workspaceId));
        datasources.grant(id, workspaceId, user.id());
        audit.recordOpt(client(request), null, user.id(), "data_source.granted", "data_source",
                id, mapper.createObjectNode().put("workspace_id", workspaceId.toString())
                        .toString());
        ObjectNode out = mapper.createObjectNode();
        out.put("ok", true);
        return out;
    }

    /**
     * datasource_routes.rs:441-459 revoke：收回授权，<b>连同该工作区里已挂上的一起卸掉</b>
     * （store 层一个事务）。返回卸掉了几个，好让界面说得出「顺带卸了 3 个库」而不是悄悄
     * 断人家的连接。
     */
    @PreAuthorize("@ss.hasPermi('knowledge:settings:edit')")
    @DeleteMapping("/api/v1/admin/data-sources/{id}/grants/{workspaceId}")
    public JsonNode revoke(@PathVariable UUID id, @PathVariable UUID workspaceId,
                           HttpServletRequest request) {
        UserRow user = requireAdmin(request);
        requireExists(adminWrites.dataSourceExists(id), adminWrites.workspaceExists(workspaceId));
        long unmounted = datasources.revoke(id, workspaceId);
        audit.recordOpt(client(request), null, user.id(), "data_source.revoked", "data_source",
                id, mapper.createObjectNode().put("workspace_id", workspaceId.toString())
                        .put("unmounted", unmounted).toString());
        ObjectNode out = mapper.createObjectNode();
        out.put("ok", true);
        out.put("unmounted", unmounted);
        return out;
    }

    /** admin_routes.rs:15-21 require_admin：非 admin → 403（同形状）。 */
    private static UserRow requireAdmin(HttpServletRequest request) {
        UserRow user = user(request);
        if (!user.isAdmin()) {
            throw AppException.FORBIDDEN;
        }
        return user;
    }

    /** 授权两面先查存在性（C6）：不存在回 404，别让外键炸成 500。 */
    private static void requireExists(boolean dataSourceExists, boolean workspaceExists) {
        if (!dataSourceExists || !workspaceExists) {
            throw AppException.NOT_FOUND;
        }
    }

    /** OIDC 审计同位的 client ctx（M5 任务 2 起 admin 写面带 ip/ua）。 */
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
