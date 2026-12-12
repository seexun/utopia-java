package tech.seexun.jknow.web.controller.system;

import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tech.seexun.jknow.common.annotation.Log;
import tech.seexun.jknow.common.config.JknowConfig;
import tech.seexun.jknow.common.core.controller.BaseController;
import tech.seexun.jknow.common.core.domain.AjaxResult;
import tech.seexun.jknow.common.core.domain.entity.SysUser;
import tech.seexun.jknow.common.core.domain.model.LoginUser;
import tech.seexun.jknow.common.enums.BusinessType;
import tech.seexun.jknow.common.utils.AccountRules;
import tech.seexun.jknow.common.utils.DateUtils;
import tech.seexun.jknow.common.utils.SecurityUtils;
import tech.seexun.jknow.common.utils.StringUtils;
import tech.seexun.jknow.common.utils.file.FileUploadUtils;
import tech.seexun.jknow.common.utils.file.FileUtils;
import tech.seexun.jknow.common.utils.file.MimeTypeUtils;
import tech.seexun.jknow.framework.web.service.TokenService;
import tech.seexun.jknow.web.knowledge.auth.UtopiaUuidResolver;
import tech.seexun.jknow.system.service.ISysUserService;

/**
 * 个人信息 业务处理
 * 
 * @author jknow
 */
@RestController
@RequestMapping("/system/user/profile")
public class SysProfileController extends BaseController
{
    @Autowired
    private ISysUserService userService;

    @Autowired
    private TokenService tokenService;

    @Autowired
    private UtopiaUuidResolver utopiaUuidResolver;

    /**
     * 个人信息
     */
    @GetMapping
    public AjaxResult profile()
    {
        LoginUser loginUser = getLoginUser();
        SysUser user = loginUser.getUser();
        AjaxResult ajax = AjaxResult.success(user);
        ajax.put("roleGroup", userService.selectUserRoleGroup(loginUser.getUsername()));
        ajax.put("postGroup", userService.selectUserPostGroup(loginUser.getUsername()));
        return ajax;
    }

    /**
     * 修改用户
     */
    @Log(title = "个人信息", businessType = BusinessType.UPDATE)
    @PutMapping
    public AjaxResult updateProfile(@RequestBody SysUser user)
    {
        LoginUser loginUser = getLoginUser();
        SysUser currentUser = loginUser.getUser();
        // 本入口没有 @Validated（实体默认组会连 userName 一起校验），格式规则手动套同一把尺
        if (!AccountRules.isEmailValid(user.getEmail()))
        {
            return error("修改用户'" + loginUser.getUsername() + "'失败，邮箱账号格式不正确");
        }
        if (!AccountRules.isPhoneValid(user.getPhonenumber()))
        {
            return error("修改用户'" + loginUser.getUsername() + "'失败，手机号码格式不正确");
        }
        currentUser.setNickName(user.getNickName());
        currentUser.setEmail(user.getEmail());
        currentUser.setPhonenumber(user.getPhonenumber());
        currentUser.setSex(user.getSex());
        if (StringUtils.isNotEmpty(user.getPhonenumber()) && !userService.checkPhoneUnique(currentUser))
        {
            return error("修改用户'" + loginUser.getUsername() + "'失败，手机号码已存在");
        }
        if (StringUtils.isNotEmpty(user.getEmail()) && !userService.checkEmailUnique(currentUser))
        {
            return error("修改用户'" + loginUser.getUsername() + "'失败，邮箱账号已存在");
        }
        if (userService.updateUserProfile(currentUser) > 0)
        {
            // 更新缓存用户信息；知识接口的身份缓存（昵称面）一并失效（C2）
            tokenService.setLoginUser(loginUser);
            utopiaUuidResolver.evict(loginUser.getUserId());
            return success();
        }
        return error("修改个人信息异常，请联系管理员");
    }

    /**
     * 重置密码
     */
    @Log(title = "个人信息", businessType = BusinessType.UPDATE)
    @PutMapping("/updatePwd")
    public AjaxResult updatePwd(@RequestBody Map<String, String> params)
    {
        String oldPassword = params.get("oldPassword");
        String newPassword = params.get("newPassword");
        LoginUser loginUser = getLoginUser();
        Long userId = loginUser.getUserId();
        SysUser user = userService.selectUserById(userId);
        String password = user.getPassword();
        if (!SecurityUtils.matchesPassword(oldPassword, password))
        {
            return error("修改密码失败，旧密码错误");
        }
        // 与登录前置校验同一把尺：出界外的新密码会把人锁在门外（CH2）
        if (!AccountRules.isPasswordValid(newPassword))
        {
            return error("修改密码失败，新密码长度必须在5到20位之间");
        }
        if (SecurityUtils.matchesPassword(newPassword, password))
        {
            return error("新密码不能与旧密码相同");
        }
        newPassword = SecurityUtils.encryptPassword(newPassword);
        if (userService.resetUserPwd(userId, newPassword) > 0)
        {
            // 密码变了，与「管理员重置密码」同口径：先踢掉该用户全部在线会话（其它端
            // 下线），再把**当前**会话放回去——若依 token 只认 redis 缓存，不清的话旧
            // 会话照旧有效；当前请求的 token uuid 随 setLoginUser 重建，本端不掉线。
            // 知识接口的身份缓存一并失效（C2）。
            tokenService.deleteLoginUserByUserId(userId);
            loginUser.getUser().setPwdUpdateDate(DateUtils.getNowDate());
            loginUser.getUser().setPassword(newPassword);
            tokenService.setLoginUser(loginUser);
            utopiaUuidResolver.evict(loginUser.getUserId());
            return success();
        }
        return error("修改密码异常，请联系管理员");
    }

    /**
     * 头像上传
     */
    @Log(title = "用户头像", businessType = BusinessType.UPDATE)
    @PostMapping("/avatar")
    public AjaxResult avatar(@RequestParam("avatarfile") MultipartFile file) throws Exception
    {
        if (!file.isEmpty())
        {
            LoginUser loginUser = getLoginUser();
            String avatar = FileUploadUtils.upload(JknowConfig.getAvatarPath(), file, MimeTypeUtils.IMAGE_EXTENSION, true);
            if (userService.updateUserAvatar(loginUser.getUserId(), avatar))
            {
                String oldAvatar = loginUser.getUser().getAvatar();
                if (StringUtils.isNotEmpty(oldAvatar))
                {
                    FileUtils.deleteFile(JknowConfig.getProfile() + FileUtils.stripPrefix(oldAvatar));
                }
                AjaxResult ajax = AjaxResult.success();
                ajax.put("imgUrl", avatar);
                // 更新缓存用户头像
                loginUser.getUser().setAvatar(avatar);
                tokenService.setLoginUser(loginUser);
                return ajax;
            }
        }
        return error("上传图片异常，请联系管理员");
    }
}
