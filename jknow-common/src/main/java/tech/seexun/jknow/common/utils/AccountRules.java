package tech.seexun.jknow.common.utils;

import tech.seexun.jknow.common.constant.UserConstants;

/**
 * 账号与口令的统一写入口规则（CH2/sys 问题 6）：登录前置校验只认 5–20 位口令，
 * 写路径却不校验——24 位密码改得进去、登不进来，会把人锁在门外。所有写入口
 * （用户新增/修改/重置密码、个人资料改密、手机号/邮箱）都引用本类，长度常量
 * 只取 UserConstants 一处，别处不许再散落魔法数。
 */
public final class AccountRules
{
    /** 手机号：1 开头、第二位 3-9、共 11 位数字（填了才校验，空值表示不填）。 */
    private static final String PHONE_PATTERN = "1[3-9]\\d{9}";

    /** 邮箱：本地部分 @ 域名（域名至少两段），基本格式即可——细粒度可达性不在此判。 */
    private static final String EMAIL_PATTERN = "[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+";

    private AccountRules()
    {
    }

    /** 口令是否落在登录前置校验认可的长度区间（5–20 位）。 */
    public static boolean isPasswordValid(String password)
    {
        int length = password == null ? 0 : password.length();
        return length >= UserConstants.PASSWORD_MIN_LENGTH && length <= UserConstants.PASSWORD_MAX_LENGTH;
    }

    /** 手机号格式（填了才校验；未填返回 true）。 */
    public static boolean isPhoneValid(String phone)
    {
        return StringUtils.isEmpty(phone) || phone.matches(PHONE_PATTERN);
    }

    /** 邮箱格式（填了才校验；未填返回 true）。 */
    public static boolean isEmailValid(String email)
    {
        return StringUtils.isEmpty(email) || email.matches(EMAIL_PATTERN);
    }
}
