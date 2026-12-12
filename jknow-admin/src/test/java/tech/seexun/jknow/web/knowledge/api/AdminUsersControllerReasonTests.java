package tech.seexun.jknow.web.knowledge.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.UnknownHostException;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;

/**
 * 「测试连接」连不上时给页面的那句原因：驱动顶层的话笼统时，把异常链下一层的话接上。
 * 这里直接喂异常链——笼统的那句只在域名解析不到时出现，得靠真实的解析失败才造得出来，
 * 换个网络环境（解析器把不存在的名字解析到别处）就不成立，不适合走接口。
 */
class AdminUsersControllerReasonTests {

    @Test
    void genericDriverMessageCarriesTheCause() {
        // PG 驱动对「域名解析不到」的顶层话就一句「尝试连线已失败」，是哪件事在下一层
        SQLException e = new SQLException("尝试连线已失败。", "08001",
                new UnknownHostException("mes-db.internal"));
        assertEquals("尝试连线已失败。（UnknownHostException: mes-db.internal）",
                AdminUsersController.connectFailureReason(e));
    }

    @Test
    void specificTopLevelMessageStaysAsIs() {
        // 连接被拒 / 口令错：驱动顶层自己就说清了，没有下一层可接
        String refused = "Connection to 127.0.0.1:1 refused. Check that the hostname and port "
                + "are correct and that the postmaster is accepting TCP/IP connections.";
        assertEquals(refused, AdminUsersController.connectFailureReason(
                new SQLException(refused, "08001")));
    }

    @Test
    void repeatedOrEmptyCauseIsNotAppendedTwice() {
        String top = "Communications link failure";
        assertEquals(top, AdminUsersController.connectFailureReason(
                new SQLException(top, "08S01", new SQLException(top))));
        assertEquals(top, AdminUsersController.connectFailureReason(
                new SQLException(top, "08S01", new RuntimeException((String) null))));
    }

    @Test
    void onlyTheFirstLineOfTheCauseIsTaken() {
        SQLException e = new SQLException("The connection attempt failed.", "08001",
                new RuntimeException("first line\nsecond line"));
        assertEquals("The connection attempt failed.（RuntimeException: first line）",
                AdminUsersController.connectFailureReason(e));
    }
}
