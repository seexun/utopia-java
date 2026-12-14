-- V0116__sys_menu_uniform_names：侧栏菜单名统一成 3–5 个字（用户走查 2026-12-14：菜单名
-- 字数太散）。系统那一半（若依自带）清一色 4 个字；知识这一半原来 2 个字（图谱 / 检索 /
-- 对话 / 文库 / 审核 / 本体 / 模型 / 部署）、3 个字（数据源 / 库设置）、4 个字（数据映射 /
-- 单点登录）混排。
--
-- 取名守 V0110 定下的原则——菜单跟着页面自己的用词（页签 / 面包屑取菜单名，页内文案取
-- 词典）：只加前后缀凑长度，不换词。
--   工作台：  知识图谱 / 知识检索 / 智能对话（不叫「问答」，见 V0110）
--   知识管理：知识文库 / 知识审核 / 知识本体（数据映射不变）
--   基础配置：模型配置 / 部署设置；「库设置」→「知识库设置」——它和「数据源」同在一组，
--             「库设置」容易被当成数据库设置。「数据源」保留 3 个字：系统里到处叫数据源，
--             凑长度只能叫「数据源管理」（5 个字）或换词。
-- 一级菜单不动（工作台 3 个字，其余都是 4 个字）。页头标题不跟着改——页面里仍显示
-- 「文库」「本体」这类短叫法，那是词典的事。
--
-- 2161 / 2162 是文库页的按钮权限行（角色授权树里可见），原叫「摄取列表 / 摄取编辑」，
-- 随页面改成「文库列表 / 文库编辑」。
-- 只改 menu_name：path / icon / order_num / 行数 / 树形 / perms / route_name 零变动
-- （MigrationTests MENU_COUNT 115 不变）。
UPDATE sys_menu SET menu_name = '知识图谱'   WHERE menu_id = 2120;
UPDATE sys_menu SET menu_name = '知识检索'   WHERE menu_id = 2202;
UPDATE sys_menu SET menu_name = '智能对话'   WHERE menu_id = 2203;
UPDATE sys_menu SET menu_name = '知识文库'   WHERE menu_id = 2211;
UPDATE sys_menu SET menu_name = '知识审核'   WHERE menu_id = 2212;
UPDATE sys_menu SET menu_name = '知识本体'   WHERE menu_id = 2213;
UPDATE sys_menu SET menu_name = '模型配置'   WHERE menu_id = 2300;
UPDATE sys_menu SET menu_name = '部署设置'   WHERE menu_id = 2303;
UPDATE sys_menu SET menu_name = '知识库设置' WHERE menu_id = 2221;
UPDATE sys_menu SET menu_name = '文库列表'   WHERE menu_id = 2161;
UPDATE sys_menu SET menu_name = '文库编辑'   WHERE menu_id = 2162;
