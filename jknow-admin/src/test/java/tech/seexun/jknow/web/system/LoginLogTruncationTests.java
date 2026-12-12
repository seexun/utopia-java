package tech.seexun.jknow.web.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tech.seexun.jknow.framework.manager.factory.AsyncFactory;
import tech.seexun.jknow.web.knowledge.store.StoreTestBase;

/**
 * 登录日志按列宽截断（J.6，M7）：用户名超 50 字符的失败登录此前因 varchar(50) 报
 * value too long 整条丢——审计面上恰恰是这种请求最需要留痕。异步任务直调
 * （recordLogininfor 的 TimerTask 直接 run，RequestContextHolder 挂 mock 请求）。
 */
public class LoginLogTruncationTests extends StoreTestBase {

    private static final String LONG_USER = "brute-force-".repeat(8) + "@attacker.example.com"; // 104 字符
    private static final String LONG_MSG = "很长的失败原因。".repeat(40); // 320 字符

    @AfterAll
    void cleanup() {
        jdbc.update("DELETE FROM sys_logininfor WHERE user_name IN (?, ?)",
                LONG_USER.substring(0, 50), LONG_USER);
    }

    @Test
    void overflowingLoginAttemptIsStillLoggedTruncated() {
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(new MockHttpServletRequest()));
        try {
            AsyncFactory.recordLogininfor(LONG_USER, "1", LONG_MSG).run();
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
        // 用户名截到 50 字符落库，消息截到 255
        Integer rows = jdbc.queryForObject(
                "SELECT count(*) FROM sys_logininfor WHERE user_name = ?",
                Integer.class, LONG_USER.substring(0, 50));
        assertEquals(1, rows, "超长用户名的失败登录应截断后落库（不再整条丢）");
        Integer len = jdbc.queryForObject(
                "SELECT length(msg) FROM sys_logininfor WHERE user_name = ?",
                Integer.class, LONG_USER.substring(0, 50));
        assertNotNull(len);
        assertEquals(255, len, "msg 应截到 255 字符");
    }
}
