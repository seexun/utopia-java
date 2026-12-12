package tech.seexun.jknow.web.knowledge.api;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管理面部署配置与账号的写面（M13 收口）：读面 SQL 在 jknow-store 的 AdminMapper /
 * DeploymentSettingsMapper（只读，不动），写面此前没有落点——账号写走若依
 * ISysUserService（同一条路），部署三件套与模型限额、存在性检查落在这里的
 * JdbcTemplate。表结构与校验域对齐迁移：worker_concurrency 1..256（V0011）、
 * model_concurrency.max_concurrent 1..256 与 (base_url, model) 主键（V0001）、
 * default_ontology_lang IN ('en','zh')（V0001 的 CHECK——先在服务层挡，别把 422
 * 炸成 500）。
 */
@Component
public class AdminWrites {

    private final JdbcTemplate jdbc;

    public AdminWrites(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 部署的主工作区（单租户语义下取最早建的；没有工作区时 null——建用户无工作区可落）。 */
    public UUID firstWorkspaceId() {
        return jdbc.query("SELECT id FROM workspaces ORDER BY created_at, id LIMIT 1",
                rs -> rs.next() ? rs.getObject("id", UUID.class) : null);
    }

    public boolean workspaceExists(UUID id) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM workspaces WHERE id = ?", Integer.class, id);
        return n != null && n > 0;
    }

    public boolean dataSourceExists(UUID id) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM data_sources WHERE id = ?", Integer.class, id);
        return n != null && n > 0;
    }

    /** 模型限额：max_concurrent 为 null 是「删掉这条限额」（回缺省并发），非空即 UPSERT。 */
    @Transactional
    public void upsertModelLimit(String baseUrl, String model, Integer maxConcurrent) {
        if (maxConcurrent == null) {
            jdbc.update("DELETE FROM model_concurrency WHERE base_url = ? AND model = ?", baseUrl, model);
            return;
        }
        jdbc.update("""
                INSERT INTO model_concurrency (base_url, model, max_concurrent, updated_at)
                VALUES (?, ?, ?, now())
                ON CONFLICT (base_url, model) DO UPDATE
                  SET max_concurrent = EXCLUDED.max_concurrent, updated_at = now()
                """, baseUrl, model, maxConcurrent);
    }

    public void updateDefaultModelConcurrency(int value) {
        jdbc.update("UPDATE deployment_settings SET default_model_concurrency = ?", value);
    }

    public void updateDefaultOntologyLang(String lang) {
        jdbc.update("UPDATE deployment_settings SET default_ontology_lang = ?", lang);
    }

    /** 登录名（=邮箱）在职用户唯一，撞了给清楚的原因——把 utopia_uuid 一并取回备用。 */
    public UUID activeUuidByUserName(String userName) {
        return jdbc.query("SELECT utopia_uuid FROM sys_user WHERE user_name = ? AND del_flag = '0'",
                rs -> rs.next() ? rs.getObject(1, UUID.class) : null, userName);
    }

    /** utopia_uuid → 若依 userId（不在职/不存在返回 null）。 */
    public Long userIdByUuid(UUID utopiaUuid) {
        return jdbc.query("SELECT user_id FROM sys_user WHERE utopia_uuid = ?",
                rs -> rs.next() ? rs.getLong(1) : null, utopiaUuid);
    }

    /** 停用（状态位，软口径：roles/memberships 全保留）与恢复共用；rows=0 由调用方报 404。 */
    public int setUserActive(UUID utopiaUuid, boolean active) {
        return jdbc.update(active
                ? "UPDATE sys_user SET status = '0', del_flag = '0' WHERE utopia_uuid = ?"
                : "UPDATE sys_user SET status = '1' WHERE utopia_uuid = ?", utopiaUuid);
    }
}
