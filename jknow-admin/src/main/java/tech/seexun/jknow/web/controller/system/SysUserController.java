package tech.seexun.jknow.web.controller.system;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.lang3.ArrayUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tech.seexun.jknow.common.annotation.Log;
import tech.seexun.jknow.common.constant.UserConstants;
import tech.seexun.jknow.common.utils.AccountRules;
import tech.seexun.jknow.common.core.controller.BaseController;
import tech.seexun.jknow.common.core.domain.AjaxResult;
import tech.seexun.jknow.common.core.domain.entity.SysDept;
import tech.seexun.jknow.common.core.domain.entity.SysRole;
import tech.seexun.jknow.common.core.domain.entity.SysUser;
import tech.seexun.jknow.common.core.page.TableDataInfo;
import tech.seexun.jknow.common.enums.BusinessType;
import tech.seexun.jknow.common.utils.SecurityUtils;
import tech.seexun.jknow.common.utils.StringUtils;
import tech.seexun.jknow.common.utils.poi.ExcelUtil;
import tech.seexun.jknow.common.exception.ServiceException;
import tech.seexun.jknow.framework.web.service.TokenService;
import tech.seexun.jknow.web.knowledge.auth.UtopiaUuidResolver;
import tech.seexun.jknow.system.service.ISysDeptService;
import tech.seexun.jknow.system.service.ISysPostService;
import tech.seexun.jknow.system.service.ISysRoleService;
import tech.seexun.jknow.system.service.ISysUserService;

/**
 * 用户信息
 * 
 * @author jknow
 */
@RestController
@RequestMapping("/system/user")
public class SysUserController extends BaseController
{
    private static final Logger log = LoggerFactory.getLogger(SysUserController.class);

    @Autowired
    private ISysUserService userService;

    @Autowired
    private ISysRoleService roleService;

    @Autowired
    private ISysDeptService deptService;

    @Autowired
    private ISysPostService postService;

    @Autowired
    private TokenService tokenService;

    @Autowired
    private UtopiaUuidResolver utopiaUuidResolver;

    /**
     * 获取用户列表
     */
    @PreAuthorize("@ss.hasPermi('system:user:list')")
    @GetMapping("/list")
    public TableDataInfo list(SysUser user)
    {
        startPage();
        List<SysUser> list = userService.selectUserList(user);
        return getDataTable(list);
    }

    @Log(title = "用户管理", businessType = BusinessType.EXPORT)
    @PreAuthorize("@ss.hasPermi('system:user:export')")
    @PostMapping("/export")
    public void export(HttpServletResponse response, SysUser user)
    {
        List<SysUser> list = userService.selectUserList(user);
        ExcelUtil<SysUser> util = new ExcelUtil<SysUser>(SysUser.class);
        util.exportExcel(response, list, "用户数据");
    }

    @Log(title = "用户管理", businessType = BusinessType.IMPORT)
    @PreAuthorize("@ss.hasPermi('system:user:import')")
    @PostMapping("/importData")
    public AjaxResult importData(MultipartFile file, boolean updateSupport) throws Exception
    {
        if (StringUtils.isNull(file) || file.isEmpty())
        {
            return error("导入数据不能为空，请下载模板填写后上传");
        }
        ExcelUtil<SysUser> util = new ExcelUtil<SysUser>(SysUser.class);
        List<SysUser> userList;
        try
        {
            userList = util.importExcel(file.getInputStream());
        }
        catch (Exception e)
        {
            // 坏文件（非 Excel/损坏）POI 直接抛——原异常留 warn，对客户端转业务提示
            log.warn("导入用户文件解析失败: {}", e.getMessage());
            throw new ServiceException("导入文件不是有效的 Excel 文件，请使用下载的模板填写");
        }
        String operName = getUsername();
        String message = userService.importUser(userList, updateSupport, operName);
        return success(message);
    }

    @PostMapping("/importTemplate")
    public void importTemplate(HttpServletResponse response)
    {
        ExcelUtil<SysUser> util = new ExcelUtil<SysUser>(SysUser.class);
        util.importTemplateExcel(response, "用户数据");
    }

    /**
     * 根据用户编号获取详细信息
     */
    @PreAuthorize("@ss.hasPermi('system:user:query')")
    @GetMapping(value = { "/", "/{userId}" })
    public AjaxResult getInfo(@PathVariable(value = "userId", required = false) Long userId)
    {
        AjaxResult ajax = AjaxResult.success();
        if (StringUtils.isNotNull(userId))
        {
            userService.checkUserDataScope(userId);
            SysUser sysUser = userService.selectUserById(userId);
            if (StringUtils.isNull(sysUser))
            {
                throw new ServiceException("用户不存在");
            }
            ajax.put(AjaxResult.DATA_TAG, sysUser);
            ajax.put("postIds", postService.selectPostListByUserId(userId));
            ajax.put("roleIds", sysUser.getRoles().stream().map(SysRole::getRoleId).collect(Collectors.toList()));
        }
        List<SysRole> roles = roleService.selectRoleAll();
        ajax.put("roles", SecurityUtils.isAdmin(userId) ? roles : roles.stream().filter(r -> !r.isAdmin()).collect(Collectors.toList()));
        ajax.put("posts", postService.selectPostAll());
        return ajax;
    }

    /**
     * 新增用户
     */
    @PreAuthorize("@ss.hasPermi('system:user:add')")
    @Log(title = "用户管理", businessType = BusinessType.INSERT)
    @PostMapping
    public AjaxResult add(@Validated @RequestBody SysUser user)
    {
        deptService.checkDeptDataScope(user.getDeptId());
        roleService.checkRoleDataScope(user.getRoleIds());
        // 写路径与登录前置校验同一把尺（CH2）：新增必须带 5–20 位密码，否则把人锁在门外
        if (StringUtils.isEmpty(user.getPassword()) || !AccountRules.isPasswordValid(user.getPassword()))
        {
            return error("新增用户'" + user.getUserName() + "'失败，密码长度必须在5到20位之间");
        }
        else if (!AccountRules.isPhoneValid(user.getPhonenumber()))
        {
            return error("新增用户'" + user.getUserName() + "'失败，手机号码格式不正确");
        }
        else if (!userService.checkUserNameUnique(user))
        {
            return error("新增用户'" + user.getUserName() + "'失败，登录账号已存在");
        }
        else if (StringUtils.isNotEmpty(user.getPhonenumber()) && !userService.checkPhoneUnique(user))
        {
            return error("新增用户'" + user.getUserName() + "'失败，手机号码已存在");
        }
        else if (StringUtils.isNotEmpty(user.getEmail()) && !userService.checkEmailUnique(user))
        {
            return error("新增用户'" + user.getUserName() + "'失败，邮箱账号已存在");
        }
        user.setCreateBy(getUsername());
        user.setPassword(SecurityUtils.encryptPassword(user.getPassword()));
        return toAjax(userService.insertUser(user));
    }

    /**
     * 修改用户
     */
    @PreAuthorize("@ss.hasPermi('system:user:edit')")
    @Log(title = "用户管理", businessType = BusinessType.UPDATE)
    @PutMapping
    public AjaxResult edit(@Validated @RequestBody SysUser user)
    {
        userService.checkUserAllowed(user);
        userService.checkUserDataScope(user.getUserId());
        deptService.checkDeptDataScope(user.getDeptId());
        roleService.checkRoleDataScope(user.getRoleIds());
        if (StringUtils.isNotEmpty(user.getPassword()) && !AccountRules.isPasswordValid(user.getPassword()))
        {
            return error("修改用户'" + user.getUserName() + "'失败，密码长度必须在5到20位之间");
        }
        else if (!AccountRules.isPhoneValid(user.getPhonenumber()))
        {
            return error("修改用户'" + user.getUserName() + "'失败，手机号码格式不正确");
        }
        else if (!userService.checkUserNameUnique(user))
        {
            return error("修改用户'" + user.getUserName() + "'失败，登录账号已存在");
        }
        else if (StringUtils.isNotEmpty(user.getPhonenumber()) && !userService.checkPhoneUnique(user))
        {
            return error("修改用户'" + user.getUserName() + "'失败，手机号码已存在");
        }
        else if (StringUtils.isNotEmpty(user.getEmail()) && !userService.checkEmailUnique(user))
        {
            return error("修改用户'" + user.getUserName() + "'失败，邮箱账号已存在");
        }
        user.setUpdateBy(getUsername());
        // 角色集合与「这次带没带密码」要在落库前取：updateUser 会改写入参里的口令、
        // 并按入参重写用户角色（没传 roleIds 时是把角色清掉）
        Set<Long> rolesBefore = new HashSet<>(Arrays.asList(
                roleIdsOf(userService.selectUserById(user.getUserId()))));
        boolean passwordSet = StringUtils.isNotEmpty(user.getPassword());
        int rows = userService.updateUser(user);
        if (rows > 0)
        {
            // 改动触及「旧会话还能不能继续用」的三样——停用、换密码、换角色——就把该用户的
            // 在线会话全部踢掉（与列表上的停用开关、重置密码同一口径，C2）：若依的权限集
            // 缓存在会话里（LoginUser.permissions），角色变了不重登不会变。只改昵称 / 邮箱
            // 这类不动会话的，只让知识接口的身份缓存失效（is_admin 面）
            Set<Long> rolesAfter = new HashSet<>(Arrays.asList(
                    roleIdsOf(userService.selectUserById(user.getUserId()))));
            if (UserConstants.USER_DISABLE.equals(user.getStatus()) || passwordSet
                    || !rolesBefore.equals(rolesAfter))
            {
                revokeKnowledgeSessions(user.getUserId());
            }
            else
            {
                utopiaUuidResolver.evict(user.getUserId());
            }
        }
        return toAjax(rows);
    }

    /**
     * 删除用户
     */
    @PreAuthorize("@ss.hasPermi('system:user:remove')")
    @Log(title = "用户管理", businessType = BusinessType.DELETE)
    @DeleteMapping("/{userIds}")
    public AjaxResult remove(@PathVariable Long[] userIds)
    {
        if (ArrayUtils.contains(userIds, getUserId()))
        {
            return error("当前用户不能删除");
        }
        int rows = userService.deleteUserByIds(userIds);
        if (rows > 0)
        {
            for (Long userId : userIds)
            {
                revokeKnowledgeSessions(userId);
            }
        }
        return toAjax(rows);
    }

    /**
     * 重置密码
     */
    @PreAuthorize("@ss.hasPermi('system:user:resetPwd')")
    @Log(title = "用户管理", businessType = BusinessType.UPDATE)
    @PutMapping("/resetPwd")
    public AjaxResult resetPwd(@RequestBody SysUser user)
    {
        userService.checkUserAllowed(user);
        userService.checkUserDataScope(user.getUserId());
        // 与登录前置校验同一把尺：重置出界外密码同样把人锁在门外（CH2）
        if (!AccountRules.isPasswordValid(user.getPassword()))
        {
            return error("重置密码失败，密码长度必须在5到20位之间");
        }
        user.setPassword(SecurityUtils.encryptPassword(user.getPassword()));
        user.setUpdateBy(getUsername());
        int rows = userService.resetPwd(user);
        if (rows > 0)
        {
            // 密码变了，旧会话不许再用（C2：停用/删除/重置密码踢会话）
            revokeKnowledgeSessions(user.getUserId());
        }
        return toAjax(rows);
    }

    /**
     * 状态修改
     */
    @PreAuthorize("@ss.hasPermi('system:user:edit')")
    @Log(title = "用户管理", businessType = BusinessType.UPDATE)
    @PutMapping("/changeStatus")
    public AjaxResult changeStatus(@RequestBody SysUser user)
    {
        userService.checkUserAllowed(user);
        userService.checkUserDataScope(user.getUserId());
        user.setUpdateBy(getUsername());
        int rows = userService.updateUserStatus(user);
        if (rows > 0)
        {
            if (UserConstants.USER_DISABLE.equals(user.getStatus()))
            {
                // 停用立即生效：知识接口身份缓存清掉、在线会话全部踢掉（C2；
                // 若依原版的 delLoginUser(userName) 是把用户名当 uuid 传的空操作）
                revokeKnowledgeSessions(user.getUserId());
            }
            else
            {
                utopiaUuidResolver.evict(user.getUserId());
            }
        }
        return toAjax(rows);
    }

    /**
     * 根据用户编号获取授权角色
     */
    @PreAuthorize("@ss.hasPermi('system:user:query')")
    @GetMapping("/authRole/{userId}")
    public AjaxResult authRole(@PathVariable("userId") Long userId)
    {
        AjaxResult ajax = AjaxResult.success();
        SysUser user = userService.selectUserById(userId);
        List<SysRole> roles = roleService.selectRolesByUserId(userId);
        ajax.put("user", user);
        ajax.put("roles", SecurityUtils.isAdmin(userId) ? roles : roles.stream().filter(r -> !r.isAdmin()).collect(Collectors.toList()));
        return ajax;
    }

    /**
     * 用户授权角色
     */
    @PreAuthorize("@ss.hasPermi('system:user:edit')")
    @Log(title = "用户管理", businessType = BusinessType.GRANT)
    @PutMapping("/authRole")
    public AjaxResult insertAuthRole(Long userId, Long[] roleIds)
    {
        userService.checkUserDataScope(userId);
        // sys_user_role 无外键，不校验就把不存在的 userId 写成孤儿行
        if (StringUtils.isNull(userService.selectUserById(userId)))
        {
            return error("授权失败，用户不存在");
        }
        roleService.checkRoleDataScope(roleIds);
        userService.insertUserAuth(userId, roleIds);
        // 角色变了：权限集缓存在会话里，旧会话不重登不会变——连知识接口的身份缓存
        // （is_admin 折算）一起，会话全部踢掉（C2）
        revokeKnowledgeSessions(userId);
        return success();
    }

    /** 该用户当前的角色 id（没有角色时是空数组）。 */
    private static Long[] roleIdsOf(SysUser user)
    {
        if (user == null || user.getRoles() == null)
        {
            return new Long[0];
        }
        return user.getRoles().stream().map(SysRole::getRoleId).toArray(Long[]::new);
    }

    /**
     * 账号生命周期收尾（C2）：知识接口的身份缓存清掉 + 该用户全部在线会话踢掉——
     * 停用 / 删除 / 重置密码三处共用；旧 token 打 /getInfo 与知识接口立即失效。
     */
    private void revokeKnowledgeSessions(Long userId)
    {
        utopiaUuidResolver.evict(userId);
        tokenService.deleteLoginUserByUserId(userId);
    }

    /**
     * 获取部门树列表
     */
    @PreAuthorize("@ss.hasPermi('system:user:list')")
    @GetMapping("/deptTree")
    public AjaxResult deptTree(SysDept dept)
    {
        return success(deptService.selectDeptTreeList(dept));
    }
}
