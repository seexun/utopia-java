package tech.seexun.jknow.web.knowledge.import_;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.web.knowledge.query.QueryRunner;

/**
 * 数据库表来源读表的通道（V0127）：语句一律经 {@link QueryRunner}——只读闸、只读会话、语句超时、
 * 外包 LIMIT 原样生效。读回来每行一个 JSON 对象，键是列名。
 *
 * <p>错误分两类：配置与表的错（筛选条件写错了、列或表没了）是 422，同步时据此按「不重试」收场；
 * 连接断了、语句超时这类原样上抛，交给任务框架退避重试。
 */
@Component
final class TableSourceReader {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final QueryRunner runner;

    TableSourceReader(QueryRunner runner) {
        this.runner = runner;
    }

    /** 读一批行（至多查询通道的单页上限）。 */
    List<ObjectNode> read(UUID dataSourceId, String sql) throws Exception {
        List<String> lines;
        try {
            lines = runner.executeQuery(dataSourceId, sql).rows();
        } catch (IllegalArgumentException e) {
            // 过不了只读闸：生成的语句是这里拼的，解析不了多半是筛选条件写错了
            throw AppException.invalid("bad_filter", e.getMessage());
        } catch (SQLException e) {
            // SQLSTATE 42 类（语法错、表或列不存在、没有权限）重试不会变好
            String state = e.getSQLState();
            if (state != null && state.startsWith("42")) {
                throw AppException.invalid("table_read_failed", String.valueOf(e.getMessage()));
            }
            throw e;
        }
        List<ObjectNode> out = new ArrayList<>(lines.size());
        for (String line : lines) {
            out.add((ObjectNode) JSON.readTree(line));
        }
        return out;
    }
}
