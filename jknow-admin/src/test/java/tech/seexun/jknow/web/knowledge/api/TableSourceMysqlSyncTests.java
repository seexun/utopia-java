package tech.seexun.jknow.web.knowledge.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tech.seexun.jknow.store.OntologyService;

/**
 * MySQL 那一遍：同一套行为（都在 {@link TableSourceSyncContract}），对着一台真的 MySQL 8.0 跑
 * （Testcontainers 起的，照 {@code MysqlEngineTests} 的做法用裸 GenericContainer：就绪探日志行，
 * 连接串自己拼）。原来只在 PostgreSQL 上验过，MySQL 的引号、游标翻页、取值类型、主键与外键的读法
 * 都是自己的一套，值得整套装着跑。
 *
 * <p>表建在一个自建的库里，测完整个库一起删。MySQL 清表用 DELETE、不用 TRUNCATE：TRUNCATE 一张
 * 被外键引用的表会被拒，删行则按「子表在前」的顺序来就不违反约束。
 */
@Testcontainers(disabledWithoutDocker = true)
class TableSourceMysqlSyncTests extends TableSourceSyncContract {

    private static final String ROOT_PASSWORD = "utopia-mysql-test";

    @Container
    static final GenericContainer<?> MYSQL = new GenericContainer<>("mysql:8.0")
            .withEnv("MYSQL_ROOT_PASSWORD", ROOT_PASSWORD)
            .withEnv("MYSQL_ROOT_HOST", "%")
            .withExposedPorts(3306)
            // 日志里 "ready for connections" 会打四遍：X 插件一遍、初始化阶段的临时服务器一遍
            // （port: 0，随后就被停掉）、正式起来后各一遍。要等的是 mysqld 那一行里 port: 3306 的
            .waitingFor(Wait.forLogMessage(".*\\[Server\\] /usr/sbin/mysqld: ready for connections.*"
                    + "port: 3306.*", 1));

    private static JdbcTemplate src;

    @Autowired
    OntologyService ontology;

    @Override
    protected String tag() {
        return "mysql";
    }

    @Override
    protected String engine() {
        return "mysql";
    }

    @Override
    protected String connString() {
        return "mysql://root:" + ROOT_PASSWORD + "@" + MYSQL.getHost() + ":" + MYSQL.getMappedPort(3306);
    }

    @Override
    protected JdbcTemplate src() {
        return src;
    }

    @Override
    protected void createTables() {
        // 有 Docker 但镜像拉不下来时容器起不来：这一遍整体跳过，不当作失败
        Assumptions.assumeTrue(MYSQL.isRunning(), "MySQL 容器没起来");
        src = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:mysql://" + MYSQL.getHost() + ":" + MYSQL.getMappedPort(3306) + "/",
                "root", ROOT_PASSWORD));
        src.execute("CREATE DATABASE `" + S + "` CHARACTER SET utf8mb4");
        String t = "`" + S + "`.";
        src.execute("CREATE TABLE " + t + "company (id INT PRIMARY KEY, name VARCHAR(200) NOT NULL, "
                + "founded VARCHAR(20), headcount INT, ceo VARCHAR(200))");
        src.execute("CREATE TABLE " + t + "person (id INT PRIMARY KEY, name VARCHAR(200) NOT NULL, "
                + "email VARCHAR(200))");
        src.execute("CREATE TABLE " + t + "plant (id INT PRIMARY KEY, name VARCHAR(200) NOT NULL, "
                + "city VARCHAR(200))");
        src.execute("CREATE TABLE " + t + "machine (id INT PRIMARY KEY, name VARCHAR(200) NOT NULL, "
                + "plant_id INT, CONSTRAINT machine_plant_id_fk FOREIGN KEY (plant_id) REFERENCES "
                + t + "plant(id)) COMMENT='设备表'");
        src.execute("CREATE TABLE " + t + "part (region VARCHAR(50) NOT NULL, sn VARCHAR(50) NOT NULL, "
                + "name VARCHAR(200) NOT NULL, price DECIMAL(10,2), PRIMARY KEY (region, sn))");
        // big 的员工数是文本列：放得下对不上类型的格子（「很多」）
        src.execute("CREATE TABLE " + t + "big (id INT PRIMARY KEY, name VARCHAR(200) NOT NULL, "
                + "headcount VARCHAR(200), active TINYINT(1) NOT NULL DEFAULT 1)");
        // 没有主键约束的一张：主键重复、主键为空都从这里来。PostgreSQL 那边是不定标的 numeric，
        // 再放一行小数主键进去；MySQL 的数值列都定标——DECIMAL(12,1) 里的 1 读出来是 1.0，产品
        // 按「主键值只能是整数或文本」照样拒绝（与 PostgreSQL 的 numeric(12,1) 一个口径）。
        // 这里用 DECIMAL(12,0)，放不进小数，那一例换成主键重复的一对（见 insertLateBadRows）。
        src.execute("CREATE TABLE " + t + "dup (id DECIMAL(12,0), name VARCHAR(200), headcount INT)");
    }

    @Override
    protected void dropTables() {
        if (src != null) {
            src.execute("DROP DATABASE IF EXISTS `" + S + "`");
        }
    }

    @Override
    protected void resetRows() {
        truncate("machine", "plant", "company", "person", "part", "big", "dup");
        src.update("INSERT INTO " + S + ".company (id, name, founded, headcount, ceo) VALUES "
                + "(1, 'Acme', '2019', 1200, 'Zhang'), "
                + "(2, '蓝海能源', '2020', 300, 'No One'), "
                + "(3, '新星', '2011', 5, NULL)");
        src.update("INSERT INTO " + S + ".person VALUES (10, 'Zhang', 'zhang@acme.test')");
        src.update("INSERT INTO " + S + ".plant VALUES (100, '一厂', '上海'), (101, '二厂', '苏州')");
        src.update("INSERT INTO " + S + ".machine VALUES "
                + "(1000, '车床一号', 101), (1001, '铣床', 100), (1002, '空闲设备', NULL)");
        src.update("INSERT INTO " + S + ".part VALUES ('EU', 'A-1', '螺栓', 12.50), "
                + "('US', 'A-1', '垫圈', 13.00)");
    }

    /** 按给的顺序逐张删行：调用方把子表排在父表前面。 */
    @Override
    protected void truncate(String... tables) {
        for (String table : tables) {
            src.update("DELETE FROM `" + S + "`." + table);
        }
    }

    @Override
    protected void insertNumbered(String table, int from, int to, boolean oddIsActive) {
        List<Object[]> rows = new ArrayList<>();
        for (int g = from; g <= to; g++) {
            rows.add(oddIsActive
                    ? new Object[]{g, "行" + g, g, g % 2 == 1}
                    : new Object[]{g, "行" + g, g});
        }
        src.batchUpdate("INSERT INTO `" + S + "`." + table
                + (oddIsActive ? " (id, name, headcount, active) VALUES (?, ?, ?, ?)"
                        : " (id, name, headcount) VALUES (?, ?, ?)"), rows);
    }

    @Override
    protected void dropMachinePlantFk() {
        src.execute("ALTER TABLE `" + S + "`.machine DROP FOREIGN KEY machine_plant_id_fk");
    }

    @Override
    protected void restoreMachinePlantFk() {
        // 约束放回去之前先把两张表清空（下一例开头会重新灌数据）
        truncate("machine", "plant");
        src.execute("ALTER TABLE `" + S + "`.machine ADD CONSTRAINT machine_plant_id_fk "
                + "FOREIGN KEY (plant_id) REFERENCES `" + S + "`.plant(id)");
    }

    /** 向导里这一列的类型名是 information_schema 的 column_type：不带符号的整数就是 int。 */
    @Override
    protected String integerType() {
        return "int";
    }

    @Override
    protected void insertLateBadRows() {
        src.update("INSERT INTO `" + S + "`.dup VALUES (999, '重复甲', 1), (999, '重复乙', 2)");
    }

    @Override
    protected String lateFailureMessage() {
        return "share the primary key";
    }

    @Override
    protected void removeLateBadRows() {
        src.update("DELETE FROM `" + S + "`.dup WHERE id = 999");
    }

    // ---- 只有 MySQL 才有的几种情况（上面那一套的列类型是从 PostgreSQL 那边照搬过来的） ----

    /**
     * MySQL 上常见的列类型都读得出来、都按属性的类型落值：定标的 DECIMAL、TINYINT(1) 的布尔、
     * DATE / DATETIME、TEXT / JSON，外加 BIGINT UNSIGNED 的最大值当主键。表名、列名撞上保留字
     * （order、desc）也行：标识符都带反引号。
     *
     * <p>YEAR 是个例外：驱动按日期给，读出来是「2026-01-01」而不是 2026（数据探查里也这么显示）。
     * 映射成数字属性就对不上，预演会列出来；要它就映射成日期属性。
     */
    @Test
    void mysqlColumnTypesMapIntoTheGraph() throws Exception {
        UUID kb = freshKb();
        UUID company = jdbc.queryForObject("SELECT id FROM entity_types WHERE kb_id = ? "
                + "AND key = 'company'", UUID.class, kb);
        String[][] attrs = {{"amount", "number"}, {"flag", "bool"}, {"placed_on", "date"},
                {"created_at", "date"}, {"extra", "text"}, {"made_year", "number"},
                {"made_on", "date"}};
        for (String[] a : attrs) {
            ontology.createRelationType(kb, a[0], a[0], "state", OntologyService.RelationAxioms.empty(),
                    "", "attribute", List.of(company), List.of(), a[1], null);
        }
        String t = "`" + S + "`.";
        try {
            src.execute("CREATE TABLE " + t + "`order` (\n"
                    + "  id BIGINT UNSIGNED NOT NULL PRIMARY KEY,\n"
                    + "  `order` VARCHAR(50) NOT NULL,\n"
                    + "  amount DECIMAL(12,2),\n"
                    + "  qty INT,\n"
                    + "  flag TINYINT(1),\n"
                    + "  placed_on DATE,\n"
                    + "  created_at DATETIME,\n"
                    + "  `desc` TEXT,\n"
                    + "  extra JSON,\n"
                    + "  made_year YEAR)");
            src.update("INSERT INTO " + t + "`order` VALUES\n"
                    + "  (1, 'SO-1001', 1234.56, 7, 1, '2026-12-25', '2026-12-25 10:20:30', "
                    + "'first order', '{\"a\": 1}', 2026),\n"
                    + "  (2, 'SO-1002', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL),\n"
                    + "  (18446744073709551615, 'SO-MAX', 0.10, 1, NULL, '2026-01-01', "
                    + "'2026-01-01 08:00:00', 'big id', '{\"b\": [1, 2]}', 2025)");
            String table = "{\"table\":\"" + S + ".order\",\"key_columns\":[\"id\"],"
                    + "\"entity_type\":\"company\",\"name_column\":\"order\",\"columns\":["
                    + attr("amount", "amount") + "," + attr("qty", "headcount") + ","
                    + attr("flag", "flag") + "," + attr("placed_on", "placed_on") + ","
                    + attr("created_at", "created_at") + "," + attr("desc", "note") + ","
                    + attr("extra", "extra") + "," + attr("made_year", "made_year") + "]}";
            UUID source = createSource(kb, "订单", config(ds, table));
            run(source);

            assertEquals("ok", status(source), lastRun(source).toString());
            assertEquals(3, counts(source, "created_entities"), lastRun(source).toString());
            assertEquals(2, tableCount(source, "order").get("value_mismatch").asInt(),
                    "YEAR 对不上数字属性（两行各一格），别的格都对得上：" + lastRun(source));
            Map<String, String> first = facts(kb, entity(kb, "SO-1001"));
            assertEquals(Set.of("amount", "headcount", "flag", "placed_on", "created_at", "note",
                    "extra"), first.keySet(), first.toString());
            assertEquals("{\"value\":1234.56}", first.get("amount"), first.toString());
            assertEquals("{\"value\":7}", first.get("headcount"), first.toString());
            assertEquals("{\"value\":true}", first.get("flag"), first.toString());
            assertEquals("{\"value\":\"first order\"}", first.get("note"), first.toString());
            assertEquals("{\"value\":\"{\\\"a\\\": 1}\"}", first.get("extra"), "JSON 列当文字用");
            // 日期的值保留原文：MySQL 的 DATETIME 是「日期 空格 时间」
            assertEquals("{\"value\":\"2026-12-25\"}", first.get("placed_on"), first.toString());
            assertEquals("{\"value\":\"2026-12-25 10:20:30\"}", first.get("created_at"), first.toString());
            // 全空的一行只有名字；无符号大整数的最大值当主键也读得出来
            assertEquals(Map.of(), facts(kb, entity(kb, "SO-1002")));
            assertNotNull(entity(kb, "SO-MAX"), "BIGINT UNSIGNED 的最大值当主键");
            assertEquals(3, rowCount(source));

            // 换成日期属性：YEAR 就落成它读出来的那一天
            patch(base(kb) + "/sources/" + source, ownerId, "{\"config\":"
                    + config(ds, table.replace(attr("made_year", "made_year"),
                            attr("made_year", "made_on"))) + "}");
            run(source);
            assertEquals("ok", status(source), lastRun(source).toString());
            assertEquals("{\"value\":\"2026-01-01\"}", facts(kb, entity(kb, "SO-1001")).get("made_on"),
                    lastRun(source).toString());
            assertEquals(0, tableCount(source, "order").get("value_mismatch").asInt(),
                    lastRun(source).toString());
        } finally {
            src.execute("DROP TABLE IF EXISTS " + t + "`order`");
        }
    }

    /**
     * 无符号大整数当主键、文本加整数当组合主键：按主键游标翻页在 MySQL 上也不重不漏（两页以上）。
     * 表名 group、主键列名 key 都是保留字。
     */
    @Test
    void unsignedBigKeysAndCompositeKeysPageOnMysql() throws Exception {
        UUID kb = freshKb();
        String t = "`" + S + "`.";
        try {
            src.execute("CREATE TABLE " + t + "`group` (`key` BIGINT UNSIGNED PRIMARY KEY, "
                    + "name VARCHAR(50) NOT NULL, `order` INT)");
            src.execute("CREATE TABLE " + t + "slots (region VARCHAR(10) NOT NULL, "
                    + "sn INT NOT NULL, name VARCHAR(50) NOT NULL, PRIMARY KEY (region, sn))");
            // 比有符号长整数的上限还大：只能用 BigInteger 写进去，字面量也得照原样写出来
            BigInteger base = new BigInteger("18446744073709551000");
            List<Object[]> groups = new ArrayList<>();
            for (int i = 0; i < 205; i++) {
                groups.add(new Object[]{base.add(BigInteger.valueOf(i)), "组" + i, i});
            }
            src.batchUpdate("INSERT INTO " + t + "`group` VALUES (?, ?, ?)", groups);
            List<Object[]> slots = new ArrayList<>();
            for (String region : new String[]{"EU", "US", "CN"}) {
                for (int i = 0; i < 70; i++) {
                    slots.add(new Object[]{region, i, region + "-" + i});
                }
            }
            src.batchUpdate("INSERT INTO " + t + "slots VALUES (?, ?, ?)", slots);
            UUID source = createSource(kb, "翻页", config(ds,
                    "{\"table\":\"" + S + ".group\",\"key_columns\":[\"key\"],"
                            + "\"entity_type\":\"company\",\"name_column\":\"name\",\"columns\":["
                            + attr("order", "headcount") + "]}",
                    table("slots", "\"region\",\"sn\"", "person", null, attr("region", "email"))));

            run(source);

            assertEquals("ok", status(source), lastRun(source).toString());
            assertEquals(415, counts(source, "created_entities"), "205 + 210：" + lastRun(source));
            assertEquals(205, entities(kb, "company"));
            assertEquals(210, entities(kb, "person"));
            assertEquals("{\"value\":204}", facts(kb, entity(kb, "组204")).get("headcount"),
                    "第二页的最后一行也读到了");
            assertEquals("CN-69", jdbc.queryForObject("SELECT canonical_name FROM entities e "
                    + "JOIN source_table_rows r ON r.entity_id = e.id WHERE r.source_id = ? "
                    + "AND r.table_key = ? AND r.row_key = ?", String.class, source, S + ".slots",
                    "[\"CN\",69]"));

            // 再同步一次：跨页之后的行一行都不该当成变了
            run(source);
            assertEquals(0, counts(source, "updated_entities") + counts(source, "removed_entities"),
                    lastRun(source).toString());
            // 第一页（前 200 行）没了：跨页之后的「消失」也判得出来
            src.update("DELETE FROM " + t + "`group` WHERE `key` < ?", base.add(BigInteger.valueOf(200)));
            src.update("DELETE FROM " + t + "slots WHERE region <> 'CN'");
            run(source);
            assertEquals(340, counts(source, "removed_entities"), "200 + 140：" + lastRun(source));
            assertEquals(5, entities(kb, "company"));
            assertEquals(70, entities(kb, "person"));
            assertEquals(75, rowCount(source));
        } finally {
            src.execute("DROP TABLE IF EXISTS " + t + "`group`, " + t + "slots");
        }
    }
}
