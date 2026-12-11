package tech.seexun.jknow.common.core.domain.model;

/**
 * 用户注册对象（验证码只在注册这里要；登录已经不要了）
 * 
 * @author jknow
 */
public class RegisterBody extends LoginBody
{
    /**
     * 验证码
     */
    private String code;

    /**
     * 唯一标识
     */
    private String uuid;

    public String getCode()
    {
        return code;
    }

    public void setCode(String code)
    {
        this.code = code;
    }

    public String getUuid()
    {
        return uuid;
    }

    public void setUuid(String uuid)
    {
        this.uuid = uuid;
    }
}
