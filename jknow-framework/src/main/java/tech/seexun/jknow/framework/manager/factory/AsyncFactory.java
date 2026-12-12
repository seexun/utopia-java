package tech.seexun.jknow.framework.manager.factory;

import java.util.TimerTask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tech.seexun.jknow.common.constant.Constants;
import tech.seexun.jknow.common.utils.LogUtils;
import tech.seexun.jknow.common.utils.ServletUtils;
import tech.seexun.jknow.common.utils.StringUtils;
import tech.seexun.jknow.common.utils.http.UserAgentUtils;
import tech.seexun.jknow.common.utils.ip.AddressUtils;
import tech.seexun.jknow.common.utils.ip.IpUtils;
import tech.seexun.jknow.common.utils.spring.SpringUtils;
import tech.seexun.jknow.system.domain.SysLogininfor;
import tech.seexun.jknow.system.domain.SysOperLog;
import tech.seexun.jknow.system.service.ISysLogininforService;
import tech.seexun.jknow.system.service.ISysOperLogService;

/**
 * 异步工厂（产生任务用）
 * 
 * @author jknow
 */
public class AsyncFactory
{
    private static final Logger sys_user_logger = LoggerFactory.getLogger("sys-user");

    /**
     * 记录登录信息
     * 
     * @param username 用户名
     * @param status 状态
     * @param message 消息
     * @param args 列表
     * @return 任务task
     */
    public static TimerTask recordLogininfor(final String username, final String status, final String message,
            final Object... args)
    {
        final String userAgent = ServletUtils.getRequest().getHeader("User-Agent");
        final String ip = IpUtils.getIpAddr();
        return new TimerTask()
        {
            @Override
            public void run()
            {
                String address = AddressUtils.getRealAddressByIP(ip);
                StringBuilder s = new StringBuilder();
                s.append(LogUtils.getBlock(ip));
                s.append(address);
                s.append(LogUtils.getBlock(username));
                s.append(LogUtils.getBlock(status));
                s.append(LogUtils.getBlock(message));
                // 打印信息到日志
                sys_user_logger.info(s.toString(), args);
                // 获取客户端操作系统
                String os = UserAgentUtils.getOperatingSystem(userAgent);
                // 获取客户端浏览器
                String browser = UserAgentUtils.getBrowser(userAgent);
                // 封装对象
                SysLogininfor logininfor = new SysLogininfor();
                // 按列宽截断（M7）：用户名超 50 字符的失败登录此前整条丢——varchar(50)
                // 报 value too long，审计面上恰恰是这种请求最需要留痕
                logininfor.setUserName(substringToColumnWidth(username, 50));
                logininfor.setIpaddr(substringToColumnWidth(ip, 128));
                logininfor.setLoginLocation(substringToColumnWidth(address, 255));
                logininfor.setBrowser(substringToColumnWidth(browser, 50));
                logininfor.setOs(substringToColumnWidth(os, 50));
                logininfor.setMsg(substringToColumnWidth(message, 255));
                // 日志状态
                if (StringUtils.equalsAny(status, Constants.LOGIN_SUCCESS, Constants.LOGOUT, Constants.REGISTER))
                {
                    logininfor.setStatus(Constants.SUCCESS);
                }
                else if (Constants.LOGIN_FAIL.equals(status))
                {
                    logininfor.setStatus(Constants.FAIL);
                }
                // 插入数据
                SpringUtils.getBean(ISysLogininforService.class).insertLogininfor(logininfor);
            }
        };
    }

    /**
     * 按 varchar 列宽截断（PG varchar(n) 按字符计）：登录日志是审计面，恰恰是
     * 超长输入（80 字符用户名爆破）最需要留痕的请求，不能因为超长整条丢。
     */
    private static String substringToColumnWidth(String text, int columnLength)
    {
        if (text == null || text.length() <= columnLength)
        {
            return text;
        }
        return text.substring(0, columnLength);
    }

    /**
     * 操作日志记录
     * 
     * @param operLog 操作日志信息
     * @return 任务task
     */
    public static TimerTask recordOper(final SysOperLog operLog)
    {
        return new TimerTask()
        {
            @Override
            public void run()
            {
                // 远程查询操作地点
                operLog.setOperLocation(AddressUtils.getRealAddressByIP(operLog.getOperIp()));
                SpringUtils.getBean(ISysOperLogService.class).insertOperlog(operLog);
            }
        };
    }
}
