package tech.seexun.jknow.web.knowledge.store;

import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;
import tech.seexun.jknow.TestStack;

/**
 * store 读层测试基类（源 utopia-server M1 任务 3）：Spring 全栈上下文（jknow 若依全栈），
 * 连的是 {@link TestStack} 的整套容器中间件——库全新（表结构由 Flyway 迁移跑出来），
 * 测试不碰开发库。与源版的差异：
 * <ul>
 * <li>数据源走若依 Druid 动态源——override 键从 spring.datasource.* 换成
 *     spring.datasource.druid.master.*；</li>
 * <li>上下文还需要 Redis（若依配置缓存/登录态）与 ES（检索）——同在 TestStack 里；</li>
 * <li>jknow.data-dir 指 JVM 临时目录（封印钥匙与开发数据目录隔离）；</li>
 * <li>worker 与各调度器显式关掉（jknow.jobs.worker-enabled=false，生产默认是开）：
 *     任务行只被测试自己动，要测 worker 本身的类用 @TestPropertySource 覆盖成 true。</li>
 * </ul>
 * 造数自律保持源版承诺：只做 INSERT fixture + @AfterAll 物理清理，库里除了本 JVM 各测试类
 * 自建的数据没有别的行——夹具要用的组织/库一律自己建。身份主档在 sys_user（V0101）：
 * 用户 fixture 走 sys_user（utopia_uuid 桥接列）。
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties =
        "jknow.jobs.worker-enabled=false")
// PER_CLASS：fixture 的 @BeforeAll/@AfterAll 为非静态方法，才能拿到注入的 JdbcTemplate
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class StoreTestBase {

    @DynamicPropertySource
    static void testStack(DynamicPropertyRegistry registry) {
        TestStack.register(registry);
    }

    /** 本 JVM 那个容器库——绕开 Spring 另开 JDBC 连接的测试用（门闩、独立连接池、挂载源）。 */
    protected static final String DB_URL = TestStack.jdbcUrl();
    protected static final String DB_USER = TestStack.dbUser();
    protected static final String DB_PASS = TestStack.dbPassword();

    @Autowired
    protected JdbcTemplate jdbc;

    /**
     * 直调 controller 的登录态供给（P2 任务 4 起 controller 挂 @PreAuthorize）：
     * MockMvc 面的登录态由 postprocessor 逐请求挂（ApiTestBase.ruoyi）；直接调
     * bean 方法的测试（ChatFx 直调 chatAttached、PhraseAlignmentTests 直调
     * createRelationType 等）要自备 SecurityContext，否则 @ss.hasPermi 取不到
     * LoginUser 直接抛「获取用户信息异常」。与 ApiTestBase.ruoyi 同形状，
     * permissions 取 admin 全通 {@code *:*:*}——权限语义不是这些测试的考察点。
     * 用完 {@link #logoutDirectCall()} 清线程，防串味到其它测试面。
     */
    protected static void loginAsAdminDirectCall() {
        tech.seexun.jknow.common.core.domain.entity.SysUser sysUser =
                new tech.seexun.jknow.common.core.domain.entity.SysUser();
        sysUser.setUserId(1L);
        tech.seexun.jknow.common.core.domain.model.LoginUser loginUser =
                new tech.seexun.jknow.common.core.domain.model.LoginUser(
                        1L, null, sysUser, java.util.Set.of("*:*:*"));
        org.springframework.security.core.context.SecurityContextHolder.getContext()
                .setAuthentication(new org.springframework.security.authentication
                        .UsernamePasswordAuthenticationToken(
                        loginUser, null, loginUser.getAuthorities()));
        // hasPermi 里的 PermissionContextHolder.setContext 要线程绑定的 request 属性——
        // 直调没有真请求，挂一个 mock 的（与 MockMvc 面的 ServletRequestAttributes 同构）
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(
                        new org.springframework.mock.web.MockHttpServletRequest()));
    }

    /** {@link #loginAsAdminDirectCall()} 的收尾：清线程 SecurityContext 与请求属性。 */
    protected static void logoutDirectCall() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
    }

    /**
     * sys_user 造数/清理助手（P1 任务 7 身份主档切 sys_user 后的 fixture 桥）：
     * 旧 users 表 fixture（INSERT INTO users (id, org_id, email, ...) / DELETE WHERE email）
     * 在测试 SQL 里统一改写为对这几个函数的调用——Java 侧实参表零改动（org 参数被吸收
     * 忽略、密码列丢弃、is_admin 折成超级管理员角色 sys_user_role(role_id=1)）。
     * user_name/nick_name 是 varchar(30)，函数内 LEFT 截断；幂等（CREATE OR REPLACE）。
     */
    @org.junit.jupiter.api.BeforeAll
    void ensureSysUserFixtureHelpers() {
        jdbc.execute("""
                CREATE OR REPLACE PROCEDURE jknow_test_user(p_id uuid, p_org uuid, p_email text,
                                                            p_name text, p_admin boolean DEFAULT false)
                LANGUAGE plpgsql AS $fn$
                BEGIN
                    INSERT INTO sys_user (utopia_uuid, user_name, nick_name, password)
                    VALUES (p_id, LEFT(p_email, 30), LEFT(p_name, 30), 'test-fixture');
                    IF p_admin THEN
                        INSERT INTO sys_user_role (user_id, role_id)
                        SELECT user_id, 1 FROM sys_user WHERE utopia_uuid = p_id;
                    END IF;
                END
                $fn$""");
        jdbc.execute("""
                CREATE OR REPLACE PROCEDURE jknow_test_user_cleanup(VARIADIC p_names text[])
                LANGUAGE plpgsql AS $fn$
                BEGIN
                    DELETE FROM sys_user_role WHERE user_id IN
                        (SELECT user_id FROM sys_user WHERE user_name = ANY(p_names));
                    DELETE FROM sys_user WHERE user_name = ANY(p_names);
                END
                $fn$""");
        jdbc.execute("""
                CREATE OR REPLACE PROCEDURE jknow_test_user_cleanup_like(p_pattern text)
                LANGUAGE plpgsql AS $fn$
                BEGIN
                    DELETE FROM sys_user_role WHERE user_id IN
                        (SELECT user_id FROM sys_user WHERE user_name LIKE p_pattern);
                    DELETE FROM sys_user WHERE user_name LIKE p_pattern;
                END
                $fn$""");
        jdbc.execute("""
                CREATE OR REPLACE PROCEDURE jknow_test_user_cleanup_uuid(p_id uuid)
                LANGUAGE plpgsql AS $fn$
                BEGIN
                    DELETE FROM sys_user_role WHERE user_id IN
                        (SELECT user_id FROM sys_user WHERE utopia_uuid = p_id);
                    DELETE FROM sys_user WHERE utopia_uuid = p_id;
                END
                $fn$""");
    }
}
