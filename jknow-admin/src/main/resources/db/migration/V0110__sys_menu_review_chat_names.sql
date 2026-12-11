-- V0110__sys_menu_review_chat_names：侧栏两页改随页面用词——2212「审查」→「审核」、
-- 2203「问答」→「对话」（用户走查 2026-12-11，布局检查：名称三处不一致）。
--
-- 原因：点侧栏「审查」落到的页面标题是「审核」，点「问答」落到的页面标题是「对话」，
-- 页签、面包屑跟着菜单叫，页内文案跟着词典叫，各叫各的。词典里「审核」二十行、
-- 「对话」三十行（待审核 / 审核决定 / 新对话 / 对话模型 / 「到『审核』里核对」……），
-- 「审查」「问答」一处没有。V0103 的这两个菜单名取自原程序的菜单配置，而原程序的
-- 词典同样是审核 / 对话——不一致是从原程序带过来的。页面用的是通行叫法
-- （待审核 / 审核通过 / 驳回），改菜单一侧。
--
-- 2171 / 2172 是审核页的按钮权限行（角色授权树里可见），随页面改名。
-- 只改 menu_name：path / icon / order_num / 行数 / 树形 / perms 零变动
-- （MigrationTests MENU_COUNT 115 不变）。
UPDATE sys_menu SET menu_name = '审核' WHERE menu_id = 2212;
UPDATE sys_menu SET menu_name = '审核列表' WHERE menu_id = 2171;
UPDATE sys_menu SET menu_name = '审核编辑' WHERE menu_id = 2172;
UPDATE sys_menu SET menu_name = '对话' WHERE menu_id = 2203;
