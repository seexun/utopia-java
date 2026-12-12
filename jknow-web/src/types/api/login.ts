import type { AjaxResult } from './common'
import type { SysUser } from './system/user'

// 登录响应
export interface LoginInfoResult extends AjaxResult {
  /** 令牌 */
  token: string
}

/** 用户信息响应 */
export interface UserInfoResult extends AjaxResult {
  /** 用户信息 */
  user: SysUser
  /** 角色数据 */
  roles: string[]
  /** 权限数据 */
  permissions: string[]
  /** 初始密码是否提醒修改 */
  isDefaultModifyPwd?: boolean
  /** 密码可输入字符类型（SysLoginController.getInfo 的 pwdChrtype 键） */
  pwdChrtype?: string
  /** 密码是否过期 */
  isPasswordExpired?: boolean
}

/** 注册提交信息（注册不再要验证码——照 0f036fa 登录页那次的做法） */
export interface RegisterForm {
  username: string
  password: string
  confirmPassword: string
}

/** 登录提交信息 */
export interface LoginForm {
  username: string
  password: string
  rememberMe?: boolean | string
}
