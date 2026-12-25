package tech.seexun.jknow;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P1 闸门：空 PG 重放全链 V0000-V0105（106 个迁移）。
 * 镜像用 pgvector/pgvector:pg16——V0001 起业务迁移依赖 vector 扩展，与 compose 本地库同源。
 * 仿 utopia-java MigrationTests 模式（整类共用一个容器：首测重放，次测幂等）。
 * V0001-V0099 逐字拷自 utopia-server（V0090-V0110 顺位改号为 V0081-V0099，内容字节一致）；
 * V0100 菜单种子、V0101 用户重绑（sys_user.utopia_uuid 桥接列 + FK 改指 + DROP users）、
 * V0102 菜单开启（visible='0' + C 页 component 统一指 kb-entry 入口组件）、
 * V0103 菜单三分组重排（工作台/知识管理/配置对齐原程序 IA；账目 85+25-11+10=109，
 * -1 若依官网 -8 旧目录/C -2 工作空间 F +10 新 M/C（2120 图谱保留改造不计新增）；F perms 一字不动仅重挂）、
 * V0104 系统组后移（T2 走查发现三组与系统组 order 同为 1/2/3、PG 稳定排序按 menu_id 决胜致侧栏交错；
 * 系统管理/监控/工具 order+3→4/5/6，行数零变动）与
 * V0105 普通角色知识菜单授权+演示访客绑定（补回工作空间 perms 载体 F 2111/2112 挂 2200 下、
 * 区间 27 行整体授 role 2、9999→2；用户本体由 seed-demo 造）与
 * V0106 演示访客只读角色（role 3 demo 只授知识区间 27 行、系统菜单零授予、
 * 9999 解绑 2 改绑 3、sys_role_menu 孤儿行通用清——V0103 删菜单未清关联遗留 (2,4)）、
 * V0107 清若依基线的 3 条示例公告（顶栏铃铛不再列出模板宣传内容）与
 * V0108 顶级分组 2220 改名「基础配置」（原「配置」两个字，与一级菜单里其余名称长度差太多）与
 * V0109 基础配置下挂四个部署级配置页（模型 / 数据源 / 单点登录 / 部署，2300-2303，
 * 不授普通角色——普通用户的基础配置里仍只有库设置）与 2220 显式路由名 BasicConfig
 * （path=config 与若依自带参数设置撞名，基础配置整组曾被 vue-router 删掉）与
 * V0110 侧栏两页改随页面用词（2212 审查→审核、2203 问答→对话，按钮权限行 2171/2172 随页面；
 * 只改 menu_name，行数零变动）、
 * V0116 侧栏菜单名统一 3–5 个字（九个页面名只加前后缀、不换词；文库页按钮行 2161/2162
 * 摄取→文库；只改 menu_name，行数零变动）与
 * V0117 普通角色收回系统菜单（role 2 只留知识区间 27 行——代开的知识区账号连「只读」都曾拿到
 * 系统管理 / 监控 / 工具的全部权限位；关联行 111 → 27，只删不增）与
 * V0118 RDF 导入（ontology_imports 改名 rdf_imports 并加状态/进度；entities 加 iri 与 import_id，
 * facts 加 import_id——表数不变：改名一、加列三）与
 * V0119 RDF 导入记下名字语言（rdf_imports 加 name_lang——导入自己的导出时多语言名字按它定主名；
 * 表数不变：加列一）与
 * V0120 导入记录改名 data_imports（装两类导入：rdf | table——加 kind 与 mapping，索引、
 * 约束的名跟着改；表数不变：改名一、加列二）与
 * V0121 SPARQL 查询页的菜单（2204 图谱查询，挂工作台下、知识图谱之后；权限位载体 2191；
 * 行数 +2）为本工程新写。
 */
@Testcontainers(disabledWithoutDocker = true)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MigrationTests {

    /** V0000 + 99（源拷） + V0100 + V0101 + V0102 + V0103 + V0104 + V0105 + V0106 + V0107 + V0108
     *  + V0109 + V0110 + V0111 + V0112 + V0113 + V0114 + V0115 + V0116 + V0117 + V0118 + V0119
     *  + V0120 + V0121 + V0122 + V0123 + V0124 + V0125 + V0126 + V0127 + V0128 */
    private static final int MIGRATION_COUNT = 129;

    /** V0105 后 2100-2299 区间 27 行（3 M + 8 C + 16 F，见下）+ V0121 的 2 行（C 2204 图谱查询
     *  + F 2191 权限位载体）= 29 */
    private static final int KNOWLEDGE_MENU_COUNT = 29;

    /** 31（V0000：20 sys/gen + 11 qrtz）+ 80（V0001-V0099 业务表）+ 1 视图 derivation_premises
     *  - 1（V0101 DROP users）+ 1（V0122 entity_iri_aliases）+ 2（V0123 shacl_violations、kb_shacl_state）
     *  + 1（V0124 ontology_versions）+ 1（V0127 source_table_rows）+ 1（V0128 site_branding）；
     *  information_schema.tables 含普通视图 */
    private static final int TABLE_COUNT = 117;

    /** V0000 种子 85 行 + V0100 新增 25 行 + V0103 净变动 -1（删 11：官网 1 + 旧目录/C 8 + 工作空间 F 2；
     *  增 10：新 M 3 + 新 C 7——2120 图谱为保留 UPDATE 不计新增）+ V0105 补回 2（工作空间
     *  perms 载体 F）+ V0109 部署级配置页 4（2300-2303，不在知识区间内）+ V0111 通用上传
     *  权限位载体 F（2310，也不在知识区间内）+ V0121 SPARQL 查询页 2（C 2204 + F 2191）
     *  = 118 + V0128 系统信息页 1（C 118，挂在系统管理下，不在知识区间内）= 119；
     *  V0116 只改 menu_name，不增不减行 */
    private static final int MENU_COUNT = 119;

    /** V0121 加的权限位（SPARQL 端点）：区间内 knowledge:* F 行里唯一不来自 V0100 原集合的一项。 */
    private static final String SPARQL_PERM = "knowledge:sparql:list";

    /** V0100 F 按钮 16 项 perms 原集合；V0103 曾删除工作空间 2 行（workspace:list/edit），
     *  V0105 补回为 perms 载体行（@PreAuthorize 面仍引用）——区间 16 行 F 应逐项取自此集合 */
    private static final Set<String> KNOWLEDGE_F_PERMS_V0100 = Set.of(
            "knowledge:workspace:list", "knowledge:workspace:edit",
            "knowledge:graph:list", "knowledge:graph:edit",
            "knowledge:ontology:list", "knowledge:ontology:edit",
            "knowledge:search:list", "knowledge:search:edit",
            "knowledge:chat:list", "knowledge:chat:edit",
            "knowledge:ingest:list", "knowledge:ingest:edit",
            "knowledge:review:list", "knowledge:review:edit",
            "knowledge:settings:list", "knowledge:settings:edit");

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    private static Flyway flyway() {
        return Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .load();
    }

    private static int queryInt(String sql) throws SQLException {
        return Integer.parseInt(queryString(sql));
    }

    private static String queryString(String sql) throws SQLException {
        try (var conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var stmt = conn.createStatement();
             var rs = stmt.executeQuery(sql)) {
            assertTrue(rs.next(), "查询应返回一行: " + sql);
            return rs.getString(1);
        }
    }

    @Test
    @Order(1)
    void replayFullChainCreatesAllTables() throws SQLException {
        var result = flyway().migrate();
        assertEquals(MIGRATION_COUNT, result.migrationsExecuted, "应执行 V0000-V0128 共 129 个迁移");
        assertEquals(TABLE_COUNT, queryInt(
                "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'"
                        + " AND table_name <> 'flyway_schema_history'"),
                "public schema 应有 117 张表（31 sys/qrtz + 80 业务表 + 1 视图 - 1 已删 users + 1 身份别名"
                        + " + 2 SHACL + 1 本体版本 + 1 数据库来源的行状态 + 1 系统信息，不含 flyway_schema_history）");
        assertEquals("admin", queryInt2Str("select user_name from sys_user where user_id=1"));
        assertEquals(MENU_COUNT, queryInt("select count(*) from sys_menu"),
                "sys_menu 应为 119 行（V0000 种子 85 + V0100 菜单 25 + V0103 净变动 -1 + V0105 补回 2"
                        + " + V0109 部署级配置页 4 + V0111 通用上传权限位 1 + V0121 SPARQL 查询页 2"
                        + " + V0128 系统信息页 1）");
        assertEquals(3, queryInt("select count(*) from sys_job where invoke_target like 'jknowTask.%'"),
                "sys_job 3 个任务 invoke_target 应全部为 jknowTask.* 前缀（钉住任务 2 改名联动）");
        // —— V0120 断言：导入记录改名 data_imports、装两类导入（kind / mapping），索引与约束的名跟到位 ——
        assertEquals(1, queryInt("SELECT count(*) FROM information_schema.tables "
                + "WHERE table_schema='public' AND table_name='data_imports'"),
                "V0120：导入记录表应叫 data_imports");
        assertEquals(0, queryInt("SELECT count(*) FROM information_schema.tables "
                + "WHERE table_schema='public' AND table_name='rdf_imports'"),
                "V0120：旧表名 rdf_imports 不应还在");
        assertEquals(2, queryInt("SELECT count(*) FROM information_schema.columns "
                + "WHERE table_name='data_imports' AND column_name IN ('kind','mapping')"),
                "V0120：data_imports 应有 kind 与 mapping 两列");
        assertEquals(0, queryInt("SELECT count(*) FROM information_schema.columns "
                + "WHERE table_name='data_imports' AND column_name='kind' "
                + "AND column_default IS NOT NULL"),
                "V0120：kind 没有默认值——每一行都写明自己是哪一类");
        assertEquals(0, queryInt("SELECT count(*) FROM pg_constraint "
                + "WHERE conrelid='data_imports'::regclass "
                + "AND (conname LIKE 'ontology_imports%' OR conname LIKE 'rdf_imports%')"),
                "V0120：约束名不应留着旧表名");
        assertEquals(0, queryInt("SELECT count(*) FROM pg_indexes WHERE tablename='data_imports' "
                + "AND (indexname LIKE 'ontology_imports%' OR indexname LIKE 'rdf_imports%')"),
                "V0120：索引名不应留着旧表名");
        // —— V0121 断言：SPARQL 查询页挂工作台下、知识图谱之后，检索 / 对话各后移一位；权限位载体与授权 ——
        assertEquals(2, queryInt(
                "select count(*) from sys_menu where"
                        + " (menu_id = 2204 and menu_name = '图谱查询' and parent_id = 2200 and order_num = 2"
                        + " and path = 'sparql' and menu_type = 'C' and visible = '0' and status = '0'"
                        + " and perms = 'knowledge:sparql:list' and component = 'jknow/knowledge/kb-entry/index')"
                        + " or (menu_id = 2191 and menu_name = '查询列表' and parent_id = 2204 and menu_type = 'F'"
                        + " and visible = '0' and status = '0' and perms = 'knowledge:sparql:list')"),
                "V0121：C 2204「图谱查询」挂 2200 下 order 2、走 kb-entry；F 2191 是它的权限位载体");
        assertEquals(4, queryInt(
                "select count(*) from sys_menu where (menu_id = 2120 and parent_id = 2200 and order_num = 1)"
                        + " or (menu_id = 2204 and parent_id = 2200 and order_num = 2)"
                        + " or (menu_id = 2202 and parent_id = 2200 and order_num = 3)"
                        + " or (menu_id = 2203 and parent_id = 2200 and order_num = 4)"),
                "V0121：工作台下的顺序应为 知识图谱(1) → 图谱查询(2) → 知识检索(3) → 智能对话(4)");
        assertEquals(2, queryInt(
                "select count(*) from sys_role_menu where role_id = 2 and menu_id in (2204, 2191)"),
                "V0121：两行都授给 role 2（普通角色持知识区间全量）");
        assertEquals(0, queryInt(
                "select count(*) from sys_role_menu where role_id = 3 and menu_id in (2204, 2191)"),
                "V0121：演示只读角色不动（要不要让演示账号看到这一页由管理员在角色管理里勾）");
        // —— V0122 断言：实体的身份别名——库内唯一、与主 IRI 不重合（触发器）、与所指实体同库（复合外键） ——
        assertEquals(1, queryInt(
                "SELECT count(*) FROM information_schema.tables "
                        + "WHERE table_schema='public' AND table_name='entity_iri_aliases'"),
                "V0122：别名表 entity_iri_aliases 应存在");
        assertEquals(2, queryInt(
                "SELECT count(*) FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid "
                        + "JOIN pg_namespace n ON n.oid = c.relnamespace AND n.nspname = 'public' "
                        + "WHERE c.relname = 'entity_iri_aliases' AND NOT t.tgisinternal "
                        + "AND t.tgname IN ('entity_iri_aliases_keep_their_kb', "
                        + "'entity_iri_aliases_are_not_main_iris')"),
                "V0122：别名表上应有「库归属不可过户」与「别名不是任何实体的主 IRI」两个触发器，都在 public");
        assertEquals(1, queryInt(
                "SELECT count(*) FROM pg_constraint WHERE contype = 'f' "
                        + "AND conname = 'entity_iri_aliases_entity_same_kb' "
                        + "AND condeferrable = false AND array_length(conkey, 1) = 2"),
                "V0122：别名 → 实体是 (kb_id, entity_id) → (kb_id, id) 的复合外键（同库）");
        // —— V0123 断言：SHACL 约束校验——两张表、data_imports.shape_count、违规与实体 / 导入同库（复合外键） ——
        assertEquals(2, queryInt(
                "SELECT count(*) FROM information_schema.tables WHERE table_schema='public' "
                        + "AND table_name IN ('shacl_violations', 'kb_shacl_state')"),
                "V0123：shacl_violations 与 kb_shacl_state 应存在");
        assertEquals(1, queryInt(
                "SELECT count(*) FROM information_schema.columns WHERE table_schema='public' "
                        + "AND table_name='data_imports' AND column_name='shape_count' "
                        + "AND column_default = '0' AND is_nullable = 'NO'"),
                "V0123：data_imports.shape_count 缺省 0、不许空");
        assertEquals(1, queryInt(
                "SELECT count(*) FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid "
                        + "JOIN pg_namespace n ON n.oid = c.relnamespace AND n.nspname = 'public' "
                        + "WHERE c.relname = 'shacl_violations' AND NOT t.tgisinternal "
                        + "AND t.tgname = 'shacl_violations_keep_their_kb'"),
                "V0123：违规表上有「库归属不可过户」触发器");
        assertEquals(2, queryInt(
                "SELECT count(*) FROM pg_constraint WHERE contype = 'f' "
                        + "AND conname IN ('shacl_violations_entity_same_kb', "
                        + "'shacl_violations_shape_import_same_kb') AND array_length(conkey, 1) = 2"),
                "V0123：违规 → 实体、违规 → 形状文档都是 (kb_id, x) 的复合外键（同库）");
        assertEquals(1, queryInt(
                "SELECT count(*) FROM pg_constraint WHERE contype='f' "
                        + "AND conname = 'shacl_violations_entity_same_kb' "
                        + "AND pg_get_constraintdef(oid) LIKE '%ON DELETE SET NULL (entity_id)%'"),
                "V0123：实体删了违规留着——只置 entity_id（复合键整行置空会把 kb_id 也置空）");
        assertEquals(1, queryInt(
                "SELECT count(*) FROM pg_constraint WHERE contype='f' "
                + "AND conname = 'shacl_violations_shape_import_same_kb' "
                + "AND pg_get_constraintdef(oid) LIKE '%ON DELETE CASCADE%'"),
                "V0123：形状文档的记录删了，它检出的违规跟着删");
        // —— V0124 断言：本体版本与命名空间——版本表（库内序号唯一、「库归属不可过户」触发器）、
        //    knowledge_bases 的命名空间两列（base_iri 缺省空串、prefixes 缺省空对象且必须是对象） ——
        assertEquals(1, queryInt(
                "SELECT count(*) FROM information_schema.tables "
                        + "WHERE table_schema='public' AND table_name='ontology_versions'"),
                "V0124：版本表 ontology_versions 应存在");
        assertEquals(1, queryInt(
                "SELECT count(*) FROM pg_constraint WHERE contype = 'u' "
                + "AND conname = 'ontology_versions_kb_seq' AND array_length(conkey, 1) = 2"),
                "V0124：(kb_id, seq) 唯一——一个库的序号不重复");
        assertEquals(1, queryInt(
                "SELECT count(*) FROM pg_constraint WHERE contype='f' "
                + "AND conname = 'ontology_versions_kb_id_fkey' "
                + "AND pg_get_constraintdef(oid) LIKE '%ON DELETE CASCADE%'"),
                "V0124：库删了它的版本跟着删");
        assertEquals(1, queryInt(
                "SELECT count(*) FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid "
                        + "JOIN pg_namespace n ON n.oid = c.relnamespace AND n.nspname = 'public' "
                        + "WHERE c.relname = 'ontology_versions' AND NOT t.tgisinternal "
                        + "AND t.tgname = 'ontology_versions_keep_their_kb'"),
                "V0124：版本表上有「库归属不可过户」触发器");
        assertEquals(2, queryInt(
                "SELECT count(*) FROM information_schema.columns WHERE table_schema='public' "
                        + "AND table_name='knowledge_bases' AND column_name IN ('base_iri', 'prefixes') "
                        + "AND is_nullable = 'NO'"),
                "V0124：knowledge_bases 应有 base_iri 与 prefixes 两列，都不许空");
        assertEquals(1, queryInt(
                "SELECT count(*) FROM information_schema.columns WHERE table_schema='public' "
                        + "AND table_name='knowledge_bases' AND column_name='prefixes' "
                        + "AND data_type='jsonb' AND column_default LIKE '%jsonb%'"),
                "V0124：prefixes 是 jsonb，缺省空对象");
        // —— V0125 断言：抽取范围——knowledge_bases 的两列（extraction_kinds 缺省空数组且必须是数组、
        //    extraction_scope 可空）。只加列不加表，上面的表数不变 ——
        assertEquals(2, queryInt(
                "SELECT count(*) FROM information_schema.columns WHERE table_schema='public' "
                        + "AND table_name='knowledge_bases' "
                        + "AND column_name IN ('extraction_kinds', 'extraction_scope')"),
                "V0125：knowledge_bases 应有 extraction_kinds 与 extraction_scope 两列");
        assertEquals(1, queryInt(
                "SELECT count(*) FROM information_schema.columns WHERE table_schema='public' "
                        + "AND table_name='knowledge_bases' AND column_name='extraction_kinds' "
                        + "AND data_type='jsonb' AND is_nullable='NO' AND column_default LIKE '%[]%'"),
                "V0125：extraction_kinds 是 jsonb，不许空，缺省空数组");
        assertEquals(1, queryInt(
                "SELECT count(*) FROM information_schema.columns WHERE table_schema='public' "
                        + "AND table_name='knowledge_bases' AND column_name='extraction_scope' "
                        + "AND data_type='text' AND is_nullable='YES'"),
                "V0125：extraction_scope 是 text，可空");
        assertEquals(1, queryInt(
                "SELECT count(*) FROM pg_constraint con JOIN pg_class rel ON rel.oid = con.conrelid "
                        + "WHERE con.contype='c' AND rel.relname='knowledge_bases' "
                        + "AND pg_get_constraintdef(con.oid) LIKE '%jsonb_typeof(extraction_kinds) = %'"),
                "V0125：extraction_kinds 上有「必须是数组」的 CHECK");
        // —— V0126 断言：本体语言缺省中文——两列的缺省都是 'zh'；种子的部署设置行（V0001 按旧缺省
        //    种下的是 'en'）被迁移改成 'zh'，全新部署与升级上来的部署一个样，新建库读的正是它 ——
        assertEquals(2, queryInt(
                "SELECT count(*) FROM information_schema.columns WHERE table_schema='public' "
                        + "AND table_name IN ('deployment_settings', 'knowledge_bases') "
                        + "AND column_name IN ('default_ontology_lang', 'ontology_lang') "
                        + "AND column_default LIKE '%''zh''%'"),
                "V0126：default_ontology_lang 与 ontology_lang 两列的缺省都应是 'zh'");
        assertEquals("zh", queryString("SELECT default_ontology_lang FROM deployment_settings"),
                "V0126：种子的部署设置行应是中文——只改列缺省改不动它，全新部署装出来仍是英文");
        // —— V0127 断言：数据库表来源——data_imports 的 kind 放开 'database'、带可空的 source_id
        //    （部分唯一索引：一个来源一条锚点）；行状态表在，三个外键都是级联删；同步记录的
        //    三个实体计数缺省 0 ——
        assertEquals(1, queryInt(
                "SELECT count(*) FROM pg_constraint con JOIN pg_class rel ON rel.oid = con.conrelid "
                        + "WHERE con.conname = 'data_imports_kind_check' AND rel.relname = 'data_imports' "
                        + "AND pg_get_constraintdef(con.oid) LIKE '%database%'"),
                "V0127：data_imports.kind 的 CHECK 应放开 database");
        assertEquals(1, queryInt(
                "SELECT count(*) FROM information_schema.columns WHERE table_schema = 'public' "
                        + "AND table_name = 'data_imports' AND column_name = 'source_id' "
                        + "AND is_nullable = 'YES'"),
                "V0127：data_imports 应有可空的 source_id（只有数据库来源的锚点才有）");
        assertEquals(1, queryInt(
                "SELECT count(*) FROM pg_indexes WHERE indexname = 'data_imports_source_idx' "
                        + "AND indexdef LIKE '%UNIQUE%'"),
                "V0127：一个来源只有一条锚点");
        assertEquals(10, queryInt(
                "SELECT count(*) FROM information_schema.columns WHERE table_schema = 'public' "
                        + "AND table_name = 'source_table_rows'"),
                "V0127：source_table_rows 应有 10 列（来源、表、身份键、摘要、实体、三个时间、本次运行、关系待连）");
        assertEquals(3, queryInt(
                "SELECT count(*) FROM information_schema.key_column_usage "
                        + "WHERE table_schema = 'public' AND table_name = 'source_table_rows' "
                        + "AND constraint_name = 'source_table_rows_pkey'"),
                "V0127：行状态的主键是（来源, 表, 身份键）三列");
        assertEquals(2, queryInt(
                "SELECT count(*) FROM pg_constraint con JOIN pg_class rel ON rel.oid = con.conrelid "
                        + "WHERE con.contype = 'f' AND rel.relname = 'source_table_rows' "
                        + "AND con.confdeltype = 'c'"),
                "V0127：行状态指向来源与实体的外键都应级联删除——来源删了、实体删了，这一行没有存在的意义");
        assertEquals(3, queryInt(
                "SELECT count(*) FROM information_schema.columns WHERE table_schema = 'public' "
                        + "AND table_name = 'source_sync_runs' AND column_name IN "
                        + "('created_entities', 'updated_entities', 'removed_entities') "
                        + "AND column_default = '0'"),
                "V0127：同步记录的三个实体计数缺省 0（其他类型的来源不动它们）");
        // —— V0103 三分组重排断言：2100-2299 区间 = 3 M + 9 C（2120 保留+新 7+V0121 的 2204）+ 17 F = 29 ——
        assertEquals(KNOWLEDGE_MENU_COUNT, queryInt(
                "select count(*) from sys_menu where menu_id between 2100 and 2299"),
                "知识菜单（2100-2299 区间）应为 29 行（3 M + 9 C + 17 F——含补回的工作空间载体 2 与 V0121 的 2）");
        assertEquals(KNOWLEDGE_MENU_COUNT, queryInt(
                "select count(*) from sys_menu where menu_id between 2100 and 2299 and visible = '0'"),
                "知识菜单 29 行应全部 visible='0'（V0102 开启 + V0103 新增行直接显示 + V0105 补回行同口径）");
        assertEquals(0, queryInt(
                "select count(*) from sys_menu where menu_id between 2100 and 2299 and visible = '1'"),
                "区间内不应残留 visible='1' 隐藏行");
        assertEquals(9, queryInt(
                "select count(*) from sys_menu where menu_id between 2100 and 2299 and menu_type = 'C'"
                        + " and component = 'jknow/knowledge/kb-entry/index'"),
                "9 个 C 页（2120 保留改造 + 新 7 + V0121 的 2204）component 应统一指菜单入口组件 kb-entry"
                        + "（kb 页 kbId 取自路由参数，kb-entry 解析当前库后跳转——V0102/V0103 一致口径）");
        assertEquals(3, queryInt(
                "select count(*) from sys_menu where menu_id in (2200,2210,2220)"
                        + " and menu_type = 'M' and parent_id = 0 and visible = '0' and status = '0'"),
                "三个分组目录 2200 工作台/2210 知识管理/2220 基础配置应存在（M、顶级、显示、正常）");
        assertEquals("基础配置", queryInt2Str("select menu_name from sys_menu where menu_id = 2220"),
                "顶级分组 2220 应名为「基础配置」（V0108：原「配置」两个字，与其余一级菜单名称长度差太多）");
        assertEquals(3, queryInt(
                "select count(*) from sys_menu where (menu_id = 2200 and order_num = 1)"
                        + " or (menu_id = 2210 and order_num = 2) or (menu_id = 2220 and order_num = 3)"),
                "工作台/知识管理/基础配置 order_num 应为 1/2/3（三组排系统菜单之前）");
        // —— V0109 断言：基础配置下的四个部署级配置页（2300-2303，独立于知识区间 2100-2299）——
        //    挂 2220、排在库设置之前、admin 专属（不授 role 2 / role 3）。
        //    段内另有 V0111 的通用上传权限位载体（2310，F 型 perms=common:upload，单独钉）。
        assertEquals(0, queryInt(
                "select count(*) from sys_menu where menu_id between 2300 and 2399"
                        + " and menu_id <> 2310"
                        + " and not (parent_id = 2220 and menu_type = 'C' and visible = '0' and status = '0'"
                        + " and perms = 'knowledge:settings:list' and component like 'jknow/knowledge/admin/%')"),
                "2300-2399 段应只有 V0109 的部署级配置页：C 型挂 2220 下、显示、正常、perms 同库设置、"
                        + "component 直指页面（不经 kb-entry——这四页不依赖当前库）与 V0111 的 2310 载体");
        assertEquals(1, queryInt(
                "select count(*) from sys_menu where menu_id = 2310 and parent_id = 2220"
                        + " and menu_type = 'F' and visible = '1' and perms = 'common:upload'"),
                "V0111 的通用上传权限位载体应在位（F 型、隐藏、perms=common:upload，不授任何角色）");
        assertEquals(0, queryInt(
                "select count(*) from sys_role_menu where menu_id = 2310"),
                "通用上传权限位载体不应授给任何角色（admin 走超级管理员直通）");
        assertEquals(4, queryInt(
                "select count(*) from sys_menu where"
                        + " (menu_id = 2300 and menu_name = '模型配置' and order_num = 1 and path = 'models'"
                        + " and component = 'jknow/knowledge/admin/models')"
                        + " or (menu_id = 2301 and menu_name = '数据源' and order_num = 2 and path = 'datasources'"
                        + " and component = 'jknow/knowledge/admin/datasources')"
                        + " or (menu_id = 2302 and menu_name = '单点登录' and order_num = 3 and path = 'sso'"
                        + " and component = 'jknow/knowledge/admin/sso')"
                        + " or (menu_id = 2303 and menu_name = '部署设置' and order_num = 4 and path = 'deployment'"
                        + " and component = 'jknow/knowledge/admin/deployment')"),
                "四页的名称 / 顺序 / 路径 / 组件应与 V0109 一致（模型 → 数据源 → 单点登录 → 部署；"
                        + "其中模型 / 部署的名字 V0116 加长为模型配置 / 部署设置）");
        assertEquals(5, queryInt("select order_num from sys_menu where menu_id = 2221"),
                "库设置（2221）应排到四个部署级配置页之后（order_num = 5：前面是部署级的，它是当前这个库的）");
        assertEquals(0, queryInt(
                "select count(*) from sys_role_menu where menu_id between 2300 and 2399"),
                "四个部署级配置页不应授给任何角色（admin 走超级管理员直通；普通用户的基础配置里只有库设置）");
        //    路由名：若依取 route_name，为空时取 path 首字母大写；vue-router 注册后到的同名路由会删掉
        //    先注册的那条——2220 的 path=config 曾与若依自带「参数设置」（106，path 也是 config）撞名，
        //    基础配置整组被从路由表删掉（V0103 起侧栏点库设置即 404）。
        assertEquals("BasicConfig", queryInt2Str("select route_name from sys_menu where menu_id = 2220"),
                "2220 应显式指定路由名：path=config 生成的路由名与参数设置（106）同名");
        assertEquals(0, queryInt(
                "select count(*) from (select 1 from sys_menu where menu_type in ('M', 'C')"
                        + " group by upper(substr(coalesce(nullif(route_name, ''), path), 1, 1))"
                        + " || substr(coalesce(nullif(route_name, ''), path), 2) having count(*) > 1) d"),
                "路由名应全局唯一：重名会让后注册的路由把先注册的整组从路由表里删掉（整组 404，且无报错）");
        // —— V0110 断言：侧栏两页改随页面用词（页签 / 面包屑取菜单名，页内文案取词典）——
        //    2212 / 2203 的菜单名 V0116 加长为「知识审核」「智能对话」，用词不变 ——
        assertEquals(4, queryInt(
                "select count(*) from sys_menu where"
                        + " (menu_id = 2212 and menu_name = '知识审核' and menu_type = 'C')"
                        + " or (menu_id = 2203 and menu_name = '智能对话' and menu_type = 'C')"
                        + " or (menu_id = 2171 and menu_name = '审核列表' and menu_type = 'F')"
                        + " or (menu_id = 2172 and menu_name = '审核编辑' and menu_type = 'F')"),
                "审核页 2212 / 对话页 2203 的菜单名应沿用页面的用词（审核 / 对话），审核页的按钮权限行"
                        + " 2171/2172 随页面（V0110 定词，V0116 加长）");
        assertEquals(0, queryInt(
                "select count(*) from sys_menu where menu_name like '%审查%' or menu_name like '%问答%'"),
                "sys_menu 不应再有「审查」「问答」字样（词典与页面一律叫审核 / 对话）");
        // —— V0116 断言：侧栏菜单名统一成 3–5 个字（系统那一半本就都是 4 个字；知识这一半
        //    原来 2 / 3 / 4 个字混排）。新名字只加前后缀、不换词——守 V0110 的原则 ——
        assertEquals(9, queryInt(
                "select count(*) from sys_menu where"
                        + " (menu_id = 2120 and menu_name = '知识图谱')"
                        + " or (menu_id = 2202 and menu_name = '知识检索')"
                        + " or (menu_id = 2203 and menu_name = '智能对话')"
                        + " or (menu_id = 2211 and menu_name = '知识文库')"
                        + " or (menu_id = 2212 and menu_name = '知识审核')"
                        + " or (menu_id = 2213 and menu_name = '知识本体')"
                        + " or (menu_id = 2300 and menu_name = '模型配置')"
                        + " or (menu_id = 2303 and menu_name = '部署设置')"
                        + " or (menu_id = 2221 and menu_name = '知识库设置')"),
                "V0116：九个菜单名统一长度（图谱 / 检索 / 对话 / 文库 / 审核 / 本体 / 模型 / 部署 / 库设置）");
        assertEquals(2, queryInt(
                "select count(*) from sys_menu where"
                        + " (menu_id = 2161 and menu_name = '文库列表')"
                        + " or (menu_id = 2162 and menu_name = '文库编辑')"),
                "文库页的按钮权限行 2161/2162 随页面（原「摄取列表 / 摄取编辑」）");
        assertEquals(0, queryInt(
                "select count(*) from sys_menu where menu_name like '%摄取%'"),
                "sys_menu 不应再有「摄取」字样（页面叫文库）");
        assertEquals(0, queryInt(
                "select count(*) from sys_menu where menu_type in ('M', 'C') and visible = '0'"
                        + " and char_length(menu_name) not between 3 and 5"),
                "侧栏上显示的目录与页面名都应是 3–5 个字");
        // —— V0104 系统组后移断言（规格"系统组在后"收口；T2 走查发现 V0103 后三组与系统组
        //    order 同为 1/2/3，PG 稳定排序按 menu_id 决胜 → 侧栏交错）——
        assertEquals(3, queryInt(
                "select count(*) from sys_menu where (menu_id = 1 and order_num = 4)"
                        + " or (menu_id = 2 and order_num = 5) or (menu_id = 3 and order_num = 6)"),
                "系统管理/系统监控/系统工具 order_num 应为 4/5/6（V0104 系统组后移）");
        assertEquals(0, queryInt(
                "select count(*) from sys_menu where parent_id = 0 and menu_type = 'M'"
                        + " and order_num <= 3 and menu_id not in (2200, 2210, 2220)"),
                "顶级 M 中 order 1-3 应只有三分组（其余顶级目录（系统组）order 必须 >3——\"系统组在后\"不变式）");
        // —— 树形挂边逐行钉死（审查 Important-1 加固）：C→M 与 F→C 的 per-row parent 映射 ——
        // 区间 27 行全量 case（含 3 M 的 parent=0）；任何一行 parent 与期望不符即计数>0 变红
        //（防错挂：如 2211 误挂 2200、2141 误挂 2211 这类计数面全对但挂边错的回归）。
        // 期望：M 2200/2210/2220→0；C 2120→2200, 2202/2203→2200, 2211/2212/2213/2214→2210, 2221→2220；
        //      F 2111/2112→2200（V0105 补回的工作空间 perms 载体行）,
        //         2121/2122→2120, 2131/2132→2213, 2141/2142→2202, 2151/2152→2203,
        //         2161/2162→2211, 2171/2172→2212, 2181/2182→2221, 2191→2204（V0121）。
        assertEquals(0, queryInt(
                "select count(*) from sys_menu m where m.menu_id between 2100 and 2299"
                        + " and m.parent_id <> (case m.menu_id"
                        + " when 2200 then 0 when 2210 then 0 when 2220 then 0"
                        + " when 2120 then 2200 when 2202 then 2200 when 2203 then 2200 when 2204 then 2200"
                        + " when 2211 then 2210 when 2212 then 2210 when 2213 then 2210 when 2214 then 2210"
                        + " when 2221 then 2220"
                        + " when 2111 then 2200 when 2112 then 2200"
                        + " when 2121 then 2120 when 2122 then 2120"
                        + " when 2131 then 2213 when 2132 then 2213"
                        + " when 2141 then 2202 when 2142 then 2202"
                        + " when 2151 then 2203 when 2152 then 2203"
                        + " when 2161 then 2211 when 2162 then 2211"
                        + " when 2171 then 2212 when 2172 then 2212"
                        + " when 2181 then 2221 when 2182 then 2221 when 2191 then 2204 end)"),
                "树形挂边逐行校验：区间 29 行 parent 应与期望映射完全一致（错挂行数应为 0）");
        assertEquals(0, queryInt(
                "select count(*) from sys_menu m where m.parent_id <> 0"
                        + " and not exists (select 1 from sys_menu p where p.menu_id = m.parent_id)"),
                "sys_menu 不应存在孤儿行（parent 指向不存在的菜单）");
        // F perms 面：V0105 补回工作空间载体 2 行后回到 16 行，perms 值应逐项取自 V0100 原 16 项集合
        //（permission 值面零变动；V0103 曾仅剩 14 行——@PreAuthorize 面引用 knowledge:workspace:*
        //  导致非 admin workspaces 403，V0105 补回收口）；V0121 多一行 SPARQL 端点的权限位
        var fPerms = queryStrings(
                "select perms from sys_menu where menu_type = 'F' and perms like 'knowledge:%' order by perms");
        assertEquals(17, fPerms.size(), "菜单内 knowledge:* F 行应为 17（V0105 后的 16 + V0121 的 SPARQL 权限位）");
        assertEquals(17, fPerms.stream().distinct().count(), "17 行 F perms 应无重复（list/edit 成对）");
        assertTrue(fPerms.stream().allMatch(p -> KNOWLEDGE_F_PERMS_V0100.contains(p) || SPARQL_PERM.equals(p)),
                "F perms 应逐项取自 V0100 原 16 项集合，外加 V0121 的 knowledge:sparql:list（其余权限值一字不动）");
        // —— V0101 用户重绑断言 ——
        assertEquals(1, queryInt(
                "select count(*) from information_schema.columns"
                        + " where table_name='sys_user' and column_name='utopia_uuid'"),
                "sys_user.utopia_uuid 桥接列应存在");
        assertEquals(1, queryInt(
                "select count(*) from pg_constraint"
                        + " where conname='memberships_user_id_fkey'"
                        + " and conrelid='memberships'::regclass and confrelid='sys_user'::regclass"),
                "memberships_user_id_fkey 应存在且指向 sys_user（V0101 改指）");
        // —— V0105 授权断言：role 2 补齐知识区间全量 + 演示访客绑定 ——
        assertEquals(KNOWLEDGE_MENU_COUNT, queryInt(
                "select count(*) from sys_role_menu where role_id = 2 and menu_id between 2100 and 2299"),
                "role 2 应持有知识区间全量 29 行授权（3 分组 M + 9 C + 17 F——非 admin 侧栏三分组可见的前提；"
                        + "V0106 孤儿清/改绑均不动 role 2 此集——V0105 不回退；V0121 的两行同授）");
        assertEquals(0, queryInt(
                "select count(*) from sys_menu m where m.menu_id between 2100 and 2299"
                        + " and not exists (select 1 from sys_role_menu rm"
                        + " where rm.role_id = 2 and rm.menu_id = m.menu_id)"),
                "知识区间不应存在 role 2 未授权的菜单（逐行双向钉死，防部分授权）");
        assertEquals(0, queryInt(
                "select count(*) from sys_role_menu where role_id not in (2, 3) and menu_id between 2100 and 2299"),
                "知识区间不应授权给 role 2/role 3 以外的角色（admin 走超级管理员直通，不需关联行；"
                        + "V0106 起 role 3 同持区间——demo 只读角色与 role 2 同口径）");
        assertEquals(2, queryInt(
                "select count(*) from sys_menu where menu_id in (2111, 2112)"
                        + " and menu_type = 'F' and parent_id = 2200 and visible = '0' and status = '0'"),
                "V0105 补回的工作空间 perms 载体行 2111/2112 应为 F 型挂 2200 下、显示且正常"
                        + "（F 不进侧栏导航，仅向权限集合贡献 knowledge:workspace:list/edit）");
        assertEquals(KNOWLEDGE_MENU_COUNT, queryInt(
                "select count(*) from sys_role_menu where role_id = 2"),
                "role 2 关联总数应为 29（V0000 基线 85 系统菜单 + V0105 知识区间 27 = 112，"
                        + "V0106 孤儿行通用清去 (2,4) 若依官网关联 = 111；V0117 把系统菜单整段收回，"
                        + "只剩知识区间；V0121 加 SPARQL 查询页 2 行）");
        assertEquals(0, queryInt(
                "select count(*) from sys_role_menu rm join sys_menu m on m.menu_id = rm.menu_id"
                        + " where rm.role_id = 2 and coalesce(m.perms, '') <> ''"
                        + " and m.perms not like 'knowledge:%'"),
                "role 2 不应再持有任何非知识区权限位（代开的知识区账号不碰系统管理 / 监控 / 工具；"
                        + "三个分组目录行没有权限位串，不算）");
        // —— V0106 演示访客只读角色断言群（安全核心：demo 侧栏只见三分组；V0113 起真只读）——
        assertEquals("demo", queryInt2Str(
                "select role_key from sys_role where role_id = 3"),
                "role 3 应存在且 role_key=demo（演示访客只读角色）");
        assertEquals(1, queryInt(
                "select count(*) from sys_role where role_id = 3 and status = '0' and del_flag = '0'"),
                "role 3 应为正常启用状态（status='0'、del_flag='0'）");
        assertEquals(20, queryInt(
                "select count(*) from sys_role_menu where role_id = 3 and menu_id between 2100 and 2299"),
                "role 3 应持有知识区间 20 行授权（V0106 全量 27 行，V0113 收回 7 个非对话的"
                        + " :edit 按钮行——真只读，图谱/检索/对话全链读面放行）");
        assertEquals(0, queryInt(
                "select count(*) from sys_role_menu rm join sys_menu m on m.menu_id = rm.menu_id"
                        + " where rm.role_id = 3 and m.perms like 'knowledge:%:edit'"
                        + " and m.perms <> 'knowledge:chat:edit'"),
                "role 3 的 :edit 权限位应只剩 knowledge:chat:edit（V0113：demo 不能建库/写图谱/改设置）");
        assertEquals(1, queryInt(
                "select count(*) from sys_role_menu rm join sys_menu m on m.menu_id = rm.menu_id"
                        + " where rm.role_id = 3 and m.perms = 'knowledge:chat:edit'"),
                "knowledge:chat:edit 必须保留——viewer 以只读模式对话要这个权限位（V0113）");
        assertEquals(0, queryInt(
                "select count(*) from sys_role_menu where role_id = 3 and menu_id < 2100"),
                "role 3 系统菜单授权必须为 0（安全核心断言——demo 登录侧栏不得见系统管理/监控/工具）");
        assertEquals(1, queryInt(
                "select count(*) from sys_user_role where user_id = 9999 and role_id = 3"),
                "sys_user_role 应存在 9999→3 绑定（V0106 改绑演示访客 demo——用户本体由 seed-demo.sql §0.5 造，"
                        + "sys_user_role 无外键故空库重放先行建绑定）");
        assertEquals(1, queryInt(
                "select count(*) from sys_user_role where user_id = 9999"),
                "9999 应只绑 role 3 一个角色（V0105 的 2 绑定已解——绑 2 会带出 85 行系统菜单）");
        assertEquals(0, queryInt(
                "select count(*) from sys_role_menu rm"
                        + " where not exists (select 1 from sys_menu m where m.menu_id = rm.menu_id)"),
                "全表 sys_role_menu 不应存在孤儿行（menu_id 指向已删菜单——V0106 通用清后归零）");
        // —— V0128 断言：系统信息——单行表带着种好的品牌（名称 = 后端应用名、logo = 原先内置那张的
        //    图形）；菜单挂在系统管理下、不授任何角色 ——
        assertEquals(1, queryInt("SELECT count(*) FROM site_branding"),
                "V0128：site_branding 恒有一行");
        assertEquals("JKnow", queryInt2Str("SELECT name FROM site_branding"),
                "V0128：种进去的系统名称是后端应用名");
        assertEquals("image/svg+xml", queryInt2Str("SELECT media_type FROM site_branding"),
                "V0128：种进去的 logo 是 SVG");
        assertEquals(1, queryInt("SELECT count(*) FROM site_branding"
                        + " WHERE convert_from(logo, 'UTF8') LIKE '<svg%' AND octet_length(logo) > 400"),
                "V0128：logo 是原先内置那张的图形（<svg 起头）");
        assertEquals(1, queryInt("select count(*) from sys_menu where menu_id = 118 and parent_id = 1"
                        + " and menu_type = 'C' and path = 'branding'"
                        + " and component = 'jknow/knowledge/admin/branding'"),
                "V0128：系统管理下有「系统信息」页");
        assertEquals(0, queryInt("select count(*) from sys_role_menu where menu_id = 118"),
                "V0128：这一页不授任何角色（系统管理本来就只有超级管理员看得见）");
    }

    @Test
    @Order(2)
    void secondMigrateIsIdempotent() {
        var result = flyway().migrate();
        assertEquals(0, result.migrationsExecuted, "第二次 migrate 不应执行任何迁移");
    }

    private static String queryInt2Str(String sql) throws SQLException {
        try (var conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var stmt = conn.createStatement();
             var rs = stmt.executeQuery(sql)) {
            assertTrue(rs.next());
            return rs.getString(1);
        }
    }

    private static List<String> queryStrings(String sql) throws SQLException {
        var rows = new ArrayList<String>();
        try (var conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var stmt = conn.createStatement();
             var rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                rows.add(rs.getString(1));
            }
        }
        return rows;
    }
}
