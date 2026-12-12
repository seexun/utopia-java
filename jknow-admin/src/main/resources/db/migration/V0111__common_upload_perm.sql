-- V0111__common_upload_perm：给 /common/upload、/common/uploads 补权限门槛的权限位载体。
--
-- 此前这两个接口没有任何 @PreAuthorize——只读账号也能往服务器传文件（M17）。接口补上
-- @ss.hasPermi('common:upload') 后，需要一行菜单承载这个 perms（若依的权限集合取自
-- sys_role_menu → sys_menu.perms）：F 型按钮权限行，visible='1' 隐藏（F 不进侧栏导航，
-- 隐藏属性按 V0100 惯例照旧带上），挂在基础配置（2220）下、menu_id 接 2300 段取 2310。
--
-- 超级管理员走 *:*:* 直通，不需要关联行；不授给任何角色（sys_role_menu 零关联）——
-- 有谁需要「能传文件」的普通角色时，由管理员在角色管理里显式勾选。
-- 行数 +1（MENU_COUNT 115 → 116）。
-- 列序模板 = V0000 的 sys_menu insert 行（20 列）。

insert into sys_menu values('2310', '通用上传', '2220', '6', '#', '', '', '', 1, 0, 'F', '1', '0', 'common:upload', '#', 'admin', now(), '', null, '');
