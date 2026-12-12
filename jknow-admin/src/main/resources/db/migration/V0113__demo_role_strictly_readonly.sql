-- V0113__demo_role_strictly_readonly：演示访客（role 3 demo）改成真只读。
--
-- V0106 给 role 3 授了知识区间全量 27 行（8 个 :list 的 C/F + 8 个 :edit 的 F + 3 M），
-- 备注虽然写「只读演示角色」，权限位却带着整段 :edit——demo 能建库、能写图谱、能改
-- 设置（L5 实测在演示库建过实体类型）。只读用户要能发消息（ChatController 发消息要
-- knowledge:chat:edit，viewer 以只读模式对话），所以 :edit 只留 chat 一项，其余七项
-- 权限位收回；:list 全留（列库/看图谱/检索的读面）。
--
-- 按 perms 精确删（join sys_menu 取 perms 判定），不按 menu_id 区间——2172 这类按钮行
-- 和 2182 不同名，误删 :list 会把读面一起带走。
--
-- demo 的部署面角色同步收窄：9999 在 memberships / kb_members 里原是 admin
-- （seed-demo.sql 给 demo 配的是工作区 admin + 演示库 admin），与「只读」自相矛盾——
-- 一律改 viewer；seed-demo.sql 同步改。
--
-- 代价：AlertsController 的标已读（read-all / read-group）要 knowledge:settings:edit，
-- demo 收回后不能再标记告警已读——角标常亮，只影响 demo 自己的铃铛，读不受影响。
--
-- 行数：role 3 的 sys_role_menu 27 → 20（3 M + 5 C…见下：8 C + 3 M + 8 F - 7 F = 20）。

DELETE FROM sys_role_menu rm
 USING sys_menu m
 WHERE rm.menu_id = m.menu_id
   AND rm.role_id = 3
   AND m.perms IN (
     'knowledge:workspace:edit',
     'knowledge:graph:edit',
     'knowledge:ontology:edit',
     'knowledge:search:edit',
     'knowledge:ingest:edit',
     'knowledge:review:edit',
     'knowledge:settings:edit');

UPDATE memberships SET role = 'viewer'
 WHERE user_id = (SELECT utopia_uuid FROM sys_user WHERE user_id = 9999);

UPDATE kb_members SET role = 'viewer'
 WHERE user_id = (SELECT utopia_uuid FROM sys_user WHERE user_id = 9999);
