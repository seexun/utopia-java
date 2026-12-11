-- V0108__sys_menu_config_group_name：顶级分组 2220「配置」改名「基础配置」
-- （用户走查 2026-12-11）。
--
-- 原因：一级菜单里它是唯一的两个字——首页 / 工作台 / 知识管理 / 配置 / 系统管理 /
-- 系统监控 / 系统工具——与相邻的「知识管理」长度差太多，用户要求定成四个字。
-- 组内只有库设置（V0103），取「基础配置」这个企业后台的朴实叫法（用户从候选里选定）。
--
-- 只改 menu_name：path / icon / order_num / 行数 / 树形 / perms 零变动
-- （MigrationTests MENU_COUNT 111 不变）。
UPDATE sys_menu SET menu_name = '基础配置' WHERE menu_id = 2220;
