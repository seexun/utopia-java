-- V0112__sys_user_user_name_widen：sys_user.user_name 放宽到 varchar(50)，与 email 同宽。
--
-- 登录前置校验原本只认 2–20 位用户名（UserConstants.USERNAME_MAX_LENGTH=20），而列是
-- varchar(30)——超过 20 字符的账号建得出来、登不进去（CH2 的口令是同一类锁门问题）。
-- 基础配置 → 用户 的建账号把 email 直接当 user_name，邮箱超 20 字符很常见。
-- 放宽到 50 后两处常量（登录前置校验、实体 @Size）同步到 50，列宽=校验宽。
-- email 列本来就是 varchar(50)，一并在此声明口径：user_name ≤ email ≤ 50。

ALTER TABLE sys_user ALTER COLUMN user_name TYPE varchar(50);
