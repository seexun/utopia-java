-- V0121__sparql_menu：SPARQL 查询页的菜单与权限位（端点 GET/POST /api/v1/kbs/{id}/sparql 的界面入口；
-- 端点的 @PreAuthorize 面引用 knowledge:sparql:list，由 F 行承载）。
-- 页面挂工作台（2200）下、知识图谱（2120，order 1）之后：order 2，检索 / 对话各后移一位。
-- 名字守 V0116 的 3–5 个字与「只加前后缀凑长度、不换词」：只叫「查询」两个字不合规，
-- 且与旁边的「知识检索」只差一个近义词——加前缀成「图谱查询」。
-- 行数 +2（MENU_COUNT 116 → 118；知识区间 27 → 29）：C 2204 + F 2191。
-- 授权：两行都授 role 2（普通角色持知识区间全量——V0105 / V0117 的口径）。role 3（演示只读）
-- 不动：它的权限集是定下来的，要不要让演示账号看到这一页由管理员在角色管理里勾。
-- 幂等：sys_menu 主键 menu_id、sys_role_menu 复合主键 (role_id, menu_id)（V0000 DDL 核对）。
-- 列序模板 = V0000 的 sys_menu insert 行（20 列）。

insert into sys_menu values('2204', '图谱查询', '2200', '2', 'sparql', 'jknow/knowledge/kb-entry/index', '', '', 1, 0, 'C', '0', '0', 'knowledge:sparql:list', 'code', 'admin', now(), '', null, 'SPARQL 查询');
insert into sys_menu values('2191', '查询列表', '2204', '1', '#', '', '', '', 1, 0, 'F', '0', '0', 'knowledge:sparql:list', '#', 'admin', now(), '', null, 'V0121：SPARQL 端点的权限位载体');

UPDATE sys_menu SET order_num = 3 WHERE menu_id = 2202;
UPDATE sys_menu SET order_num = 4 WHERE menu_id = 2203;

INSERT INTO sys_role_menu (role_id, menu_id)
VALUES (2, 2204), (2, 2191)
ON CONFLICT DO NOTHING;
