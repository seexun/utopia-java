package tech.seexun.jknow.web.knowledge.api;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * PostgreSQL 那一遍：源表建在测试库自建的一个 schema 里，与 jknow 自己的库走同一个连接。
 * MySQL 那一遍在 {@link TableSourceMysqlSyncTests}；行为都在 {@link TableSourceSyncContract}。
 */
class TableSourceSyncTests extends TableSourceSyncContract {

    @Override
    protected String tag() {
        return "pg";
    }

    @Override
    protected String engine() {
        return "postgres";
    }

    @Override
    protected String connString() {
        return "postgres://" + DB_USER + ":" + DB_PASS + "@"
                + DB_URL.substring("jdbc:postgresql://".length());
    }

    /** 源表就在测试库里（自建的 schema）：与 jknow 自己的库同一个连接。 */
    @Override
    protected JdbcTemplate src() {
        return jdbc;
    }

    @Override
    protected void createTables() {
        jdbc.execute("CREATE SCHEMA " + S);
        jdbc.execute("CREATE TABLE " + S + ".company (id integer PRIMARY KEY, name text NOT NULL, "
                + "founded text, headcount integer, ceo text)");
        jdbc.execute("CREATE TABLE " + S + ".person (id integer PRIMARY KEY, name text NOT NULL, "
                + "email text)");
        jdbc.execute("CREATE TABLE " + S + ".plant (id integer PRIMARY KEY, name text NOT NULL, "
                + "city text)");
        jdbc.execute("CREATE TABLE " + S + ".machine (id integer PRIMARY KEY, name text NOT NULL, "
                + "plant_id integer REFERENCES " + S + ".plant(id))");
        jdbc.execute("COMMENT ON TABLE " + S + ".machine IS '设备表'");
        jdbc.execute("CREATE TABLE " + S + ".part (region text NOT NULL, sn text NOT NULL, "
                + "name text NOT NULL, price numeric(10,2), PRIMARY KEY (region, sn))");
        // big 的员工数是文本列：放得下对不上类型的格子（「很多」）
        jdbc.execute("CREATE TABLE " + S + ".big (id integer PRIMARY KEY, name text NOT NULL, "
                + "headcount text, active boolean NOT NULL DEFAULT true)");
        // 没有主键约束的一张：主键重复、主键为空、主键是小数（翻到最后一页才碰到）都从这里来
        jdbc.execute("CREATE TABLE " + S + ".dup (id numeric, name text, headcount integer)");
    }

    @Override
    protected void dropTables() {
        jdbc.execute("DROP SCHEMA " + S + " CASCADE");
    }

    @Override
    protected void resetRows() {
        jdbc.execute("TRUNCATE " + S + ".company, " + S + ".person, " + S + ".plant, " + S
                + ".machine, " + S + ".part, " + S + ".big, " + S + ".dup");
        jdbc.update("INSERT INTO " + S + ".company (id, name, founded, headcount, ceo) VALUES "
                + "(1, 'Acme', '2019', 1200, 'Zhang'), "
                + "(2, '蓝海能源', '2020', 300, 'No One'), "
                + "(3, '新星', '2011', 5, NULL)");
        jdbc.update("INSERT INTO " + S + ".person VALUES (10, 'Zhang', 'zhang@acme.test')");
        jdbc.update("INSERT INTO " + S + ".plant VALUES (100, '一厂', '上海'), (101, '二厂', '苏州')");
        jdbc.update("INSERT INTO " + S + ".machine VALUES "
                + "(1000, '车床一号', 101), (1001, '铣床', 100), (1002, '空闲设备', NULL)");
        jdbc.update("INSERT INTO " + S + ".part VALUES ('EU', 'A-1', '螺栓', 12.50), "
                + "('US', 'A-1', '垫圈', 13.00)");
    }

    @Override
    protected void truncate(String... tables) {
        StringBuilder names = new StringBuilder();
        for (String t : tables) {
            names.append(names.length() > 0 ? ", " : "").append(S).append(".").append(t);
        }
        jdbc.execute("TRUNCATE " + names);
    }

    @Override
    protected void insertNumbered(String table, int from, int to, boolean oddIsActive) {
        jdbc.update("INSERT INTO " + S + "." + table + (oddIsActive ? " (id, name, headcount, active)"
                        : " (id, name, headcount)")
                + " SELECT g, '行' || g, g" + (oddIsActive ? ", g % 2 = 1" : "")
                + " FROM generate_series(?, ?) g", from, to);
    }

    @Override
    protected void dropMachinePlantFk() {
        jdbc.execute("ALTER TABLE " + S + ".machine DROP CONSTRAINT machine_plant_id_fkey");
    }

    @Override
    protected void restoreMachinePlantFk() {
        // 约束放回去之前先把两张表清空（下一例开头会重新灌数据）
        truncate("machine", "plant");
        jdbc.execute("ALTER TABLE " + S + ".machine ADD CONSTRAINT machine_plant_id_fkey "
                + "FOREIGN KEY (plant_id) REFERENCES " + S + ".plant(id)");
    }

    @Override
    protected String integerType() {
        return "integer";
    }

    @Override
    protected void insertLateBadRows() {
        jdbc.update("INSERT INTO " + S + ".dup VALUES (999.5, '小数主键', 1)");
    }

    @Override
    protected String lateFailureMessage() {
        return "integers or text";
    }

    @Override
    protected void removeLateBadRows() {
        jdbc.update("DELETE FROM " + S + ".dup WHERE id = 999.5");
    }
}
