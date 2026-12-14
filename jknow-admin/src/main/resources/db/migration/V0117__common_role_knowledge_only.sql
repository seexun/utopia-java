-- V0117：普通角色（role_id=2，role_key=common）只保留知识菜单。
--
-- 背景：知识区代开账号一律授 role 2（AdminUsersController.COMMON_ROLE_ID——知识区的
-- :list/:edit 权限位都挂在它身上，不授就登得进去、处处 403）。V0000 基线照搬若依，把
-- 系统管理 / 系统监控 / 系统工具的菜单全部配给了 role 2，V0105 又补上知识区间。合起来：
-- 任何一个知识区账号（连「只读」也是）都拿着 111 个菜单——能读菜单全表、定时任务、操作日志、
-- 登录日志、在线会话；新增 / 修改用户、重置密码、修改角色、修改菜单、修改参数的权限检查
-- 全放行（2026-12-14 流程测试实测：95 项权限位里只有 16 项是知识区的）。
--
-- 决定：界面下拉的 admin / editor / viewer 是工作区角色，管的是知识库；部署级的系统管理只属于
-- 超级管理员（role 1，*:*:* 直通）。role 2 收回到知识区间 2100-2299（3 M + 8 C + 16 F）。
-- 头部通知（/system/notice/listTop、markRead、markReadAll）与个人资料（/system/user/profile**）
-- 不挂权限位，不受影响；内置账号 ry 同持 role 2，一并收回。
--
-- 行数：role 2 的 sys_role_menu 111 → 27（只删行）。

DELETE FROM sys_role_menu
 WHERE role_id = 2
   AND menu_id NOT BETWEEN 2100 AND 2299;
