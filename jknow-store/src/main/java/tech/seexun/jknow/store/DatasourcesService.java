package tech.seexun.jknow.store;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tech.seexun.jknow.store.entity.DataSourceView;
import tech.seexun.jknow.store.mapper.DatasourcesMapper;
import tech.seexun.jknow.store.mapper.DatasourcesMapper.DataSourceRow;
import tech.seexun.jknow.store.mapper.SourcesMapper;
import tech.seexun.jknow.store.secrets.SecretsBox;

/**
 * 数据源视图组装（datasources.rs:23-58 conn_summary / row_to_view）：
 * 连接串在库里是封印的（secrets.rs AES-256-GCM，{@code enc:v1:} 前缀），**摘要只露
 * host:port/db、凭据不外流**——「行 → 视图」的那道关口。开不了（没装钥匙/换过钥匙）就说
 * 开不了（"(sealed with another key)"），不把密文当 URL 去解析。
 *
 * <p>封印 / 开封走进程里那一个 {@link SecretsBox}（钥匙装配见 SecretsConfiguration：
 * 环境变量优先，否则数据目录下的 secret.key），与来源令牌、模型密钥、启动时的补封
 * 是同一把钥匙。这里曾自带一套只认环境变量的开封：没设环境变量的部署里，启动补封用
 * secret.key 封上的连接串它永远打不开（数据源活不过一次重启），新录入的又落明文。
 */
@Service
public class DatasourcesService {

    private final DatasourcesMapper datasources;
    private final SecretsBox secrets;
    private final SourcesMapper sources;

    public DatasourcesService(DatasourcesMapper datasources, SecretsBox secrets,
                              SourcesMapper sources) {
        this.datasources = datasources;
        this.secrets = secrets;
        this.sources = sources;
    }

    /**
     * 有数据库来源的配置指向这个数据源时拒绝（V0127）：卸载、收回授权、删除之后，那些来源
     * 下一次同步必然失败，而且失败在后台——不如在点按钮的这一下说清楚。{@code kbId} /
     * {@code workspaceId} 为 null 表示不限那一项。
     */
    private void requireNotInUse(UUID dataSourceId, UUID kbId, UUID workspaceId) {
        List<SourcesMapper.DatabaseDependent> using =
                sources.selectDatabaseSourcesUsing(dataSourceId, kbId, workspaceId);
        if (!using.isEmpty()) {
            throw tech.seexun.jknow.common.AppException.invalid("data_source_in_use",
                    "Data source is used by database sources: "
                            + using.stream().map(d -> d.name() + " (" + d.kbName() + ")")
                                    .collect(java.util.stream.Collectors.joining(", ")));
        }
    }

    /** datasources.rs:163-175 mounted：本库挂载的。 */
    public List<DataSourceView> mounted(UUID kbId) {
        return datasources.selectMounted(kbId).stream().map(this::rowToView).toList();
    }

    /** datasources.rs:192-207 granted_to_workspace：授给工作区的（available 面）。 */
    public List<DataSourceView> grantedToWorkspace(UUID workspaceId) {
        return datasources.selectGrantedToWorkspace(workspaceId).stream()
                .map(this::rowToView).toList();
    }

    /** datasources.rs:61-68 list：全部署（admin 面）。 */
    public List<DataSourceView> listAll() {
        return datasources.selectAll().stream().map(this::rowToView).toList();
    }

    /** datasources.rs:209-222 grants_for_source：一个源授给了哪些工作区。 */
    public List<DatasourcesMapper.WorkspaceGrant> grantsForSource(UUID dataSourceId) {
        return datasources.selectGrantsForSource(dataSourceId);
    }

    /** datasources.rs:223-240：授权一个工作区用这个源（幂等）。 */
    public void grant(UUID dataSourceId, UUID workspaceId, UUID actor) {
        datasources.insertGrant(dataSourceId, workspaceId, actor);
    }

    /**
     * 收回授权，<b>连同该工作区里已挂上的一起卸掉</b>（datasources.rs:242-268）——只删
     * 授权行不够：mounted 读的是 kb_data_sources，留着挂载等于收回了授权而访问照旧，
     * 一个不生效的权限撤销比没有还危险。返回卸掉的挂载数。
     */
    @org.springframework.transaction.annotation.Transactional
    public long revoke(UUID dataSourceId, UUID workspaceId) {
        requireNotInUse(dataSourceId, null, workspaceId);
        int unmounted = datasources.deleteMountsInWorkspace(dataSourceId, workspaceId);
        datasources.deleteGrant(dataSourceId, workspaceId);
        return unmounted;
    }

    /** datasources.rs:271-283：这个源对这个知识库是不是授权过的（挂载前必查）。 */
    public boolean isGranted(UUID kbId, UUID dataSourceId) {
        return datasources.selectGranted(kbId, dataSourceId) != null;
    }

    /** datasources.rs:142-152 mount（幂等）。 */
    public void mount(UUID kbId, UUID dataSourceId) {
        datasources.insertMount(kbId, dataSourceId);
    }

    /** datasources.rs:154-160 unmount（幂等——0 行也是 ok）。被数据库来源用着的不能卸。 */
    public void unmount(UUID kbId, UUID dataSourceId) {
        requireNotInUse(dataSourceId, kbId, null);
        datasources.deleteMount(kbId, dataSourceId);
    }

    /**
     * datasources.rs:71-105 create：登记一个源。连接串<b>封印入库</b>（{@link SecretsBox#seal}，
     * 与启动补封同一把钥匙——补封扫的就是这里落下去的行）。名字空白/连接串空白是 422
     * （invalid），引擎合法取值在迁移 0020 的 CHECK 里，这里不复制一份。
     */
    public UUID create(String name, String engine, String connString, UUID createdBy) {
        if (name == null || name.trim().isEmpty()) {
            throw tech.seexun.jknow.common.AppException.invalid("ds_name_required",
                    "Data source name is required");
        }
        if (engine == null || engine.isEmpty() || connString == null
                || connString.trim().isEmpty()) {
            throw tech.seexun.jknow.common.AppException.invalid("bad_conn_string",
                    "A connection string is required");
        }
        UUID id = tech.seexun.jknow.common.uuids.Uuids.nowV7();
        datasources.insertDataSource(id, name.trim(), engine, secrets.seal(connString.trim()),
                createdBy);
        return id;
    }

    /**
     * datasources.rs:107-117 delete：删一个源。0 行 → NotFound（不存在/已删）。
     */
    public void delete(UUID id) {
        requireNotInUse(id, null, null);
        if (datasources.deleteDataSource(id) == 0) {
            throw tech.seexun.jknow.common.AppException.NOT_FOUND;
        }
    }

    /** datasources.rs:129-139 record_test：测试结果落行。 */
    public void recordTest(UUID id, boolean ok) {
        datasources.updateTestResult(id, ok);
    }

    /**
     * datasources.rs:177-190 engine_and_conn：(engine, 明文连接串)——查询执行/测试/拉
     * schema 用。凭据不出服务端；开封失败（换过钥匙）按 409 secret_unopenable 上抛
     * （与 {@link SecretsBox#open} 同一口径——「测试连接」「刷新结构」按这个 code 给
     * 「重新录入连接串」的出口）。
     */
    public EngineAndConn engineAndConn(UUID id) {
        DatasourcesMapper.EngineAndConn row = datasources.selectEngineAndConn(id);
        if (row == null) {
            throw tech.seexun.jknow.common.AppException.NOT_FOUND;
        }
        return new EngineAndConn(row.engine(), secrets.open(row.conn()));
    }

    /** engine_and_conn 的返回形。 */
    public record EngineAndConn(String engine, String conn) {
    }

    /** datasources.rs:39-57 row_to_view：连接串换成无凭据摘要（四条查询共用的那道关口）。 */
    private DataSourceView rowToView(DataSourceRow row) {
        String summary;
        try {
            summary = connSummary(secrets.open(row.conn()));
        } catch (Exception e) {
            summary = "(sealed with another key)";
        }
        return new DataSourceView(row.id(), row.name(), row.engine(), summary,
                row.createdAt(), row.lastTestAt(), row.lastTestOk());
    }

    /** datasources.rs:23-35 conn_summary：host[:port]path；解析不出 "(unparsed)"。 */
    static String connSummary(String conn) {
        try {
            URI u = URI.create(conn);
            String host = u.getHost() == null ? "?" : u.getHost();
            String port = u.getPort() == -1 ? "" : ":" + u.getPort();
            String path = u.getPath() == null ? "" : u.getPath();
            return host + port + path;
        } catch (Exception e) {
            return "(unparsed)";
        }
    }
}
