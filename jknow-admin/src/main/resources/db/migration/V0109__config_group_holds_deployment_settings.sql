-- V0109__config_group_holds_deployment_settings：基础配置下挂四个部署级配置页
-- （模型 / 数据源 / 单点登录 / 部署），用户拍板 2026-12-11。
--
-- 原先这四页藏在「头像 → 个人中心 → 管理」的页签里：模型配置是让系统跑起来的第一步
-- （不配模型，对话与抽取都不能用），却不在侧栏看得见的位置；而侧栏的「配置」组里只有
-- 库设置一项，组名比内容大。挪进基础配置后：部署级配置集中在侧栏，个人中心只留个人
-- 自己的东西。「用户」页签不动——它不是配置，且与系统管理 → 用户管理管的是同一批人，
-- 另议。
--
-- menu_id 取 2300–2399 新段，不进 2100–2299：那段是「非 admin 角色整段授权」的知识菜单
-- （V0105 / V0106 把整段授给 role 2 / role 3，MigrationTests 逐行双向钉死），而这四页只有
-- 部署管理员看得到——不授 role 2 / role 3，admin 走超级管理员直通。普通用户的「基础配置」
-- 里仍然只有库设置。
-- component 直接指页面（不是 kb-entry：这四页不依赖当前库）。库设置（2221）order 1 → 5，
-- 排到最后：前面四个是部署级的，它是「当前这个库的」。
-- 行数 +4（MENU_COUNT 111 → 115）。
-- 列序模板 = V0000 的 sys_menu insert 行（20 列）。
--
-- 路由名撞车（V0103 遗留，随本迁移一并修）：若依给每条菜单生成路由名——route_name 有值
-- 取它，否则取 path 首字母大写。2220 的 path 是 config → 路由名 Config，与若依自带的
-- 「系统管理 → 参数设置」（menu_id 106，path 也是 config）同名。vue-router 注册后到的
-- 同名路由时，会删掉先注册的那条：系统管理排在基础配置之后注册，于是「基础配置」整组
-- （含库设置）被从路由表里删掉，点侧栏任何一项都是 404。修法用 route_name 列给 2220
-- 显式命名，path（地址栏的 /config/…）不动，若依自带的参数设置也不动。
-- 图标取若依自带集：模型 component、数据源 table、单点登录 password（挂锁 = 认证；
-- 不用 link——那是「跳外站」的箭头）、部署 server。均为侧栏内独一份的图标。

insert into sys_menu values('2300', '模型',     '2220', '1', 'models',     'jknow/knowledge/admin/models',     '', '', 1, 0, 'C', '0', '0', 'knowledge:settings:list', 'component', 'admin', now(), '', null, '');
insert into sys_menu values('2301', '数据源',   '2220', '2', 'datasources', 'jknow/knowledge/admin/datasources', '', '', 1, 0, 'C', '0', '0', 'knowledge:settings:list', 'table',     'admin', now(), '', null, '');
insert into sys_menu values('2302', '单点登录', '2220', '3', 'sso',         'jknow/knowledge/admin/sso',         '', '', 1, 0, 'C', '0', '0', 'knowledge:settings:list', 'password',  'admin', now(), '', null, '');
insert into sys_menu values('2303', '部署',     '2220', '4', 'deployment',  'jknow/knowledge/admin/deployment',  '', '', 1, 0, 'C', '0', '0', 'knowledge:settings:list', 'server',    'admin', now(), '', null, '');

UPDATE sys_menu SET order_num = 5 WHERE menu_id = 2221;
UPDATE sys_menu SET route_name = 'BasicConfig' WHERE menu_id = 2220;
