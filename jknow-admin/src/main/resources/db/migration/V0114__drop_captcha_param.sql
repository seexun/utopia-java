-- V0114__drop_captcha_param：删掉验证码开关参数。
--
-- 0f036fa 给登录去了验证码，紧随其后的一批修复把注册这条也去干净（SysRegisterService
-- 不再校验、CaptchaController / CaptchaConfig 退役、SecurityConfig 不再放行
-- /captchaImage）——参数 sys.account.captchaEnabled 无人再读，连行带缓存键一起清。

DELETE FROM sys_config WHERE config_key = 'sys.account.captchaEnabled';
