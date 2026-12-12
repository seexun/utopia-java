package tech.seexun.jknow.web.system;

import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tech.seexun.jknow.common.core.domain.entity.SysMenu;
import tech.seexun.jknow.common.core.domain.entity.SysRole;
import tech.seexun.jknow.system.domain.SysNotice;
import tech.seexun.jknow.system.domain.SysNoticeRead;
import tech.seexun.jknow.system.mapper.SysMenuMapper;
import tech.seexun.jknow.system.mapper.SysNoticeMapper;
import tech.seexun.jknow.system.mapper.SysNoticeReadMapper;
import tech.seexun.jknow.system.mapper.SysRoleMapper;
import tech.seexun.jknow.web.knowledge.store.StoreTestBase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 若依侧 mapper 的 PostgreSQL 适配回归（M1/M2/sys 问题 3/sys 问题 5）：菜单 insert/update
 * 用前端实发的 String "1"/"0" 绑 integer 列、角色 insert/update 用基本类型 boolean 绑
 * smallint 列、公告长正文原样读回（原 cast(... as char) 在 PG 下截成 1 字符）、已读用户
 * Map 的键是驼峰（PG 会把不带引号的别名折成全小写，前端按 userName 取）。直调 mapper，
 * 走 TestStack 真库。
 */
public class RuoyiMapperPgTests extends StoreTestBase {

    private static final String MENU_NAME = "PG适配回归菜单";
    private static final String ROLE_KEY = "pgRegressionRole";
    private static final String NOTICE_TITLE = "PG适配回归公告";

    @Autowired
    private SysMenuMapper menuMapper;
    @Autowired
    private SysRoleMapper roleMapper;
    @Autowired
    private SysNoticeMapper noticeMapper;
    @Autowired
    private SysNoticeReadMapper noticeReadMapper;

    @AfterAll
    void cleanFixtures() {
        jdbc.update("delete from sys_notice_read where notice_id in"
                + " (select notice_id from sys_notice where notice_title = ?)", NOTICE_TITLE);
        jdbc.update("delete from sys_notice where notice_title = ?", NOTICE_TITLE);
        jdbc.update("delete from sys_role where role_key = ?", ROLE_KEY);
        jdbc.update("delete from sys_menu where menu_name = ?", MENU_NAME);
    }

    @Test
    void menuInsertAndUpdateWithStringFrameFlags() {
        SysMenu menu = new SysMenu();
        menu.setParentId(0L);
        menu.setMenuName(MENU_NAME);
        menu.setMenuType("M");
        menu.setOrderNum(9);
        // 前端实发的就是字符串（is_frame 列是 integer、实体字段是 String）
        menu.setIsFrame("1");
        menu.setIsCache("0");
        menu.setPath("pg-regression");
        menu.setVisible("0");
        menu.setStatus("0");
        menuMapper.insertMenu(menu);

        SysMenu stored = menuMapper.checkMenuNameUnique(MENU_NAME, 0L);
        assertNotNull(stored, "插入后应能按名称查回菜单");
        assertEquals("1", stored.getIsFrame(), "is_frame 应读回字符串 \"1\"");
        assertEquals("0", stored.getIsCache(), "is_cache 应读回字符串 \"0\"");

        stored.setIsFrame("0");
        stored.setIsCache("1");
        stored.setUpdateBy("admin");
        menuMapper.updateMenu(stored);

        SysMenu reloaded = menuMapper.selectMenuById(stored.getMenuId());
        assertEquals("0", reloaded.getIsFrame(), "update 后 is_frame 应为 \"0\"");
        assertEquals("1", reloaded.getIsCache(), "update 后 is_cache 应为 \"1\"");
    }

    @Test
    void roleInsertAndUpdateWithStrictlyFlags() {
        SysRole role = new SysRole();
        role.setRoleName("PG适配回归角色");
        role.setRoleKey(ROLE_KEY);
        role.setRoleSort(99);
        role.setMenuCheckStrictly(true);
        role.setDeptCheckStrictly(true);
        role.setStatus("0");
        role.setCreateBy("admin");
        roleMapper.insertRole(role);
        assertTrue(role.getRoleId() != null, "insertRole 应回填自增 role_id");

        SysRole stored = roleMapper.selectRoleById(role.getRoleId());
        assertTrue(stored.isMenuCheckStrictly(), "menu_check_strictly 应读回 true");
        assertTrue(stored.isDeptCheckStrictly(), "dept_check_strictly 应读回 true");

        stored.setMenuCheckStrictly(false);
        stored.setDeptCheckStrictly(false);
        stored.setUpdateBy("admin");
        roleMapper.updateRole(stored);

        SysRole reloaded = roleMapper.selectRoleById(role.getRoleId());
        assertFalse(reloaded.isMenuCheckStrictly(), "update 后 menu_check_strictly 应为 false");
        assertFalse(reloaded.isDeptCheckStrictly(), "update 后 dept_check_strictly 应为 false");
    }

    @Test
    void noticeLongContentSurvivesRoundTrip() {
        SysNotice notice = new SysNotice();
        notice.setNoticeTitle(NOTICE_TITLE);
        notice.setNoticeType("1");
        // 原 cast(notice_content as char) 在 PG 下是 character(1)——正文只剩首字符
        String content = "公告正文开头。" + "这是一段用来验证长正文不被截断的中文内容。".repeat(200);
        notice.setNoticeContent(content);
        notice.setStatus("0");
        notice.setCreateBy("admin");
        noticeMapper.insertNotice(notice);

        SysNotice query = new SysNotice();
        query.setNoticeTitle(NOTICE_TITLE);
        SysNotice stored = noticeMapper.selectNoticeList(query).get(0);
        assertEquals(content, stored.getNoticeContent(), "公告长正文应原样读回");
    }

    @Test
    void noticeReadUsersMapKeysAreCamelCase() {
        SysNotice notice = new SysNotice();
        notice.setNoticeTitle(NOTICE_TITLE);
        notice.setNoticeType("2");
        notice.setNoticeContent("已读键名回归");
        notice.setStatus("0");
        notice.setCreateBy("admin");
        noticeMapper.insertNotice(notice);
        Long noticeId = jdbc.queryForObject(
                "select notice_id from sys_notice where notice_title = ?", Long.class, NOTICE_TITLE);

        SysNoticeRead read = new SysNoticeRead();
        read.setNoticeId(noticeId);
        read.setUserId(1L);
        noticeReadMapper.insertNoticeRead(read);
        assertEquals(1, noticeReadMapper.selectIsRead(noticeId, 1L), "已读记录应写入并查到");

        Map<String, Object> row = noticeReadMapper.selectReadUsersByNoticeId(noticeId, null).get(0);
        // PG 把不带引号的驼峰别名折成全小写，前端按 userName 等驼峰键取值——键必须保持驼峰
        assertEquals(1L, ((Number) row.get("userId")).longValue(), "Map 键应为 userId");
        assertEquals("admin", row.get("userName"), "Map 键应为 userName");
        assertEquals("若依", row.get("nickName"), "Map 键应为 nickName");
        assertTrue(row.containsKey("deptName"), "Map 键应含 deptName");
        assertTrue(row.containsKey("phonenumber"), "Map 键应含 phonenumber");
        assertNotNull(row.get("readTime"), "Map 键应为 readTime");

        // 带已读状态的公告列表（resultType=SysNotice，别名不带引号折小写后靠大小写不敏感映射）
        SysNotice withStatus = noticeReadMapper.selectNoticeListWithReadStatus(1L, 50).stream()
                .filter(n -> NOTICE_TITLE.equals(n.getNoticeTitle())).findFirst().orElseThrow();
        assertTrue(withStatus.getIsRead(), "已读公告的 isRead 应为 true");
        assertFalse(noticeReadMapper.selectNoticeListWithReadStatus(2L, 50).stream()
                .filter(n -> NOTICE_TITLE.equals(n.getNoticeTitle())).findFirst().orElseThrow().getIsRead(),
                "其他用户的同公告 isRead 应为 false");
    }
}
