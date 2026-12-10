package tech.seexun.jknow;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * 集成测试的整套中间件：PostgreSQL（pgvector）、Redis、Elasticsearch（IK），与
 * docker-compose.dev.yml 同三个镜像。每个 JVM 起一次，全是用完即弃的容器——测试不连
 * 开发库；库是全新的，表结构由 Flyway 迁移跑出来。
 *
 * <p>没装 Docker 时这些测试整类跳过（{@code @Testcontainers(disabledWithoutDocker = true)}，
 * 与 MigrationTests 同一约定）；镜像缺失则直接失败。
 */
public final class TestStack {

    private static final PostgreSQLContainer<?> PG =
            new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    private static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

    /** 镜像 1.9 GB，冷启动可能超过缺省的一分钟——放宽到三分钟。 */
    private static final GenericContainer<?> ES = new GenericContainer<>(
            DockerImageName.parse("utopia-es-ik:8.14.3"))
            .withEnv("discovery.type", "single-node")
            .withEnv("xpack.security.enabled", "false")
            .withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m")
            .withExposedPorts(9200)
            .waitingFor(Wait.forHttp("/").forPort(9200).forStatusCode(200))
            .withStartupTimeout(Duration.ofMinutes(3));

    /**
     * 一次性数据目录（封印钥匙、测试上传的文件落这里，不进仓库、不与开发数据目录混用）：
     * JVM 退出时整个删掉，不在临时目录里攒垃圾。
     */
    private static final Path DATA_DIR = createTempDir();

    static {
        PG.start();
        REDIS.start();
        ES.start();
    }

    private TestStack() {
    }

    private static Path createTempDir() {
        try {
            Path dir = Files.createTempDirectory("jknow-test");
            Runtime.getRuntime().addShutdownHook(
                    new Thread(() -> deleteRecursively(dir), "test-stack-data-dir-cleanup"));
            return dir;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 退出时的收尾：被占着删不掉的文件留在临时目录里，不让 JVM 的退出因此失败。 */
    private static void deleteRecursively(Path dir) {
        List<Path> paths;
        try (Stream<Path> walk = Files.walk(dir)) {
            paths = walk.sorted(Comparator.reverseOrder()).toList();
        } catch (IOException e) {
            return;
        }
        for (Path path : paths) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException e) {
                // 留给下一个，接着删
            }
        }
    }

    /**
     * 本 JVM 那个容器库的 JDBC 串，不带查询串——绕开 Spring 另开 JDBC 连接的测试里有的按
     * 字符串再拼 {@code ?user=…}、有的换库名，串里自带查询参数会把它们带偏。
     */
    public static String jdbcUrl() {
        return "jdbc:postgresql://" + PG.getHost() + ":" + PG.getMappedPort(5432) + "/"
                + PG.getDatabaseName();
    }

    public static String dbUser() {
        return PG.getUsername();
    }

    public static String dbPassword() {
        return PG.getPassword();
    }

    /** 把三样中间件的地址登记进 Spring 测试上下文（基类的 @DynamicPropertySource 调用）。 */
    public static void register(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.druid.master.url", TestStack::jdbcUrl);
        registry.add("spring.datasource.druid.master.username", PG::getUsername);
        registry.add("spring.datasource.druid.master.password", PG::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("jknow.elasticsearch.url",
                () -> "http://" + ES.getHost() + ":" + ES.getMappedPort(9200));
        registry.add("jknow.data-dir", () -> DATA_DIR.toString());
    }
}
