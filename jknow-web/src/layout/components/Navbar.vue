<template>
  <div class="navbar" :class="'nav' + settingsStore.navType">
    <hamburger id="hamburger-container" :is-active="appStore.sidebar.opened" class="hamburger-container" @toggleClick="toggleSideBar" />
    <breadcrumb v-if="settingsStore.navType == 1" id="breadcrumb-container" class="breadcrumb-container" />
    <top-nav v-if="settingsStore.navType == 2" id="topmenu-container" class="topmenu-container" />
    <template v-if="settingsStore.navType == 3">
      <logo v-show="settingsStore.sidebarLogo" :collapse="false"></logo>
      <top-bar id="topbar-container" class="topbar-container" />
    </template>

    <div class="right-menu">
      <template v-if="appStore.device !== 'mobile'">
        <header-search id="header-search" class="right-menu-item" />

        <!-- 国内风收口（走查 A6）：GitHub 入口移除（国内管理后台非常规元素）；
             RuoYiGit 组件本体保留（components/RuoYi/Git）。
             「文档地址」入口同理移除（2026-12-10 用户走查：链到若依官网文档） -->

        <screenfull id="screenfull" class="right-menu-item hover-effect" />

        <el-tooltip content="主题模式" effect="dark" placement="bottom">
          <div class="right-menu-item hover-effect theme-switch-wrapper" @click="toggleTheme">
            <svg-icon v-if="settingsStore.isDark" icon-class="sunny" />
            <svg-icon v-if="!settingsStore.isDark" icon-class="moon" />
          </div>
        </el-tooltip>

        <el-tooltip content="布局大小" effect="dark" placement="bottom">
          <size-select id="size-select" class="right-menu-item hover-effect" />
        </el-tooltip>

        <!-- 知识域告警铃（跨库未读角标 + 分组已读），在公告铃左边：
             公告是若依的「通知公告」，这颗是摄入/模型/同步的故障告警。
             列表/未读数要 knowledge:settings:list——没有知识区角色的账号
             （自助注册、纯若依侧）整颗不显示，不吃 403 的全局提示 -->
        <el-tooltip content="告警" effect="dark" placement="bottom">
          <div
            id="alert-bell"
            v-hasPermi="['knowledge:settings:list']"
            class="right-menu-item hover-effect alert-bell-item"
          >
            <alert-bell />
          </div>
        </el-tooltip>

        <el-tooltip content="消息通知" effect="dark" placement="bottom">
          <header-notice id="header-notice" class="right-menu-item hover-effect" />
        </el-tooltip>
      </template>

      <el-dropdown @command="handleCommand" class="avatar-container right-menu-item hover-effect" trigger="hover">
        <div class="avatar-wrapper">
          <!-- 首字母头像，与账户「个人资料」页同一口径（utils/initials）。原先取
               sys_user.avatar——那上面存的是若依示例照片，和个人资料页「头像由
               你的名字生成」互相矛盾（2026-12-10 用户走查） -->
          <span class="user-avatar">{{ initials }}</span>
          <span class="user-nickname"> {{ userStore.nickName }} </span>
        </div>
        <template #dropdown>
          <el-dropdown-menu>
            <!-- 个人中心 = 产品自己的个人资料页（2026-12-10 用户走查：原先指若依
                 自带的 /user/profile——示例人像 + 实底红「关闭」，模板痕迹） -->
            <router-link to="/account/profile">
              <el-dropdown-item>个人中心</el-dropdown-item>
            </router-link>
            <!-- 我的库（2026-11-27 用户走查：头像菜单里找不到建库入口）——
                 /account/kbs = 我的库列表 + 新建知识库 -->
            <router-link to="/account/kbs">
              <el-dropdown-item>我的库</el-dropdown-item>
            </router-link>
            <el-dropdown-item command="setLayout" v-if="settingsStore.showSettings">
                <span>布局设置</span>
            </el-dropdown-item>
            <el-dropdown-item command="lockScreen">
                <span>锁定屏幕</span>
            </el-dropdown-item>
            <el-dropdown-item divided command="logout">
              <span>退出登录</span>
            </el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ElMessageBox } from 'element-plus'
import Breadcrumb from '@/components/Breadcrumb/index.vue'
import TopNav from './TopNav/index.vue'
import TopBar from './TopBar/index.vue'
import Logo from './Sidebar/Logo.vue'
import Hamburger from '@/components/Hamburger/index.vue'
import Screenfull from '@/components/Screenfull/index.vue'
import SizeSelect from '@/components/SizeSelect/index.vue'
import HeaderSearch from '@/components/HeaderSearch/index.vue'
// 知识域告警铃（审查 CH4：组件此前全仓无人引用，未读告警在界面上无处可看）
import AlertBell from '@/components/knowledge/alert-bell/index.vue'
import { initialsOf } from '@/utils/initials'
import useAppStore from '@/store/modules/app'
import useUserStore from '@/store/modules/user'
import useLockStore from '@/store/modules/lock'
import useSettingsStore from '@/store/modules/settings'
import HeaderNotice from './HeaderNotice/index.vue'

const route = useRoute()
const router = useRouter()
const appStore = useAppStore()
const userStore = useUserStore()
const lockStore = useLockStore()
const settingsStore = useSettingsStore()
const initials = computed(() => initialsOf(userStore.nickName))

function toggleSideBar(): void {
  appStore.toggleSideBar()
}

function handleCommand(command: string): void {
  switch (command) {
    case "setLayout":
      setLayout()
      break
    case "lockScreen":
      lockScreen()
      break
    case "logout":
      logout()
      break
    default:
      break
  }
}

function logout(): void {
  ElMessageBox.confirm('确定注销并退出系统吗？', '提示', {
    confirmButtonText: '确定',
    cancelButtonText: '取消',
    type: 'warning'
  }).then(() => {
    userStore.logOut().then(() => {
      // 首页直达链（menu-ia T2）：登出落点 '/'（原硬编码 '/index' 会把
      // redirect=/index 带进登录回跳，下次登录落回若依默认首页而非当前库
      // 图谱）。'/' 经无 token 守卫 → /login?redirect=/ → 登录 push '/' →
      // 根记录 redirect /graph → KbRedirect 解析当前库。
      location.href = '/'
    })
  }).catch(() => { })
}

const emits = defineEmits(['setLayout'])
function setLayout(): void {
  emits('setLayout')
}

function lockScreen() {
  const currentPath = route.fullPath
  lockStore.lockScreen(currentPath)
  router.push('/lock')
}

async function toggleTheme(event?: MouseEvent): Promise<void> {
  const x = event?.clientX || window.innerWidth / 2
  const y = event?.clientY || window.innerHeight / 2
  const wasDark = settingsStore.isDark

  const isReducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches
  const isSupported = typeof (document as any).startViewTransition === 'function' && !isReducedMotion

  if (!isSupported) {
    settingsStore.toggleTheme()
    return
  }

  try {
    const transition = document.startViewTransition(async () => {
      await new Promise((resolve) => setTimeout(resolve, 10))
      settingsStore.toggleTheme()
      await nextTick()
    })
    await transition.ready

    const endRadius = Math.hypot(Math.max(x, window.innerWidth - x), Math.max(y, window.innerHeight - y))
    const clipPath = [`circle(0px at ${x}px ${y}px)`, `circle(${endRadius}px at ${x}px ${y}px)`]
    document.documentElement.animate(
      {
        clipPath: !wasDark ? [...clipPath].reverse() : clipPath
      }, {
        duration: 650,
        easing: "cubic-bezier(0.4, 0, 0.2, 1)",
        fill: "forwards",
        pseudoElement: !wasDark ? "::view-transition-old(root)" : "::view-transition-new(root)"
      }
    )
    await transition.finished
  } catch (error) {
    console.warn("View transition failed, falling back to immediate toggle:", error)
    settingsStore.toggleTheme()
  }
}
</script>

<style lang='scss' scoped>
.navbar.nav3 {
  .hamburger-container {
    display: none !important;
  }
}

.navbar {
  height: 54px;
  overflow: hidden;
  position: relative;
  background: var(--navbar-bg);
  // 顶栏观感对齐 gvdata：shadow-card 软影 + 底部分割线（原先无线时与内容区分不足）
  box-shadow: var(--shadow-card, 0 1px 2px rgba(15, 23, 42, 0.06));
  border-bottom: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  // padding: 0 8px;
  box-sizing: border-box;

  .hamburger-container {
    line-height: 50px;
    height: 100%;
    cursor: pointer;
    transition: background 0.3s;
    -webkit-tap-highlight-color: transparent;
    display: flex;
    align-items: center;
    flex-shrink: 0;
    margin-right: 8px;

    &:hover {
      background: rgba(0, 0, 0, 0.025);
    }
  }

  .breadcrumb-container {
    flex-shrink: 0;
  }

  .topmenu-container {
    position: absolute;
    left: 50px;
  }

  .topbar-container {
    flex: 1;
    min-width: 0;
    display: flex;
    align-items: center;
    overflow: hidden;
    margin-left: 8px;
  }

  .right-menu {
    height: 100%;
    line-height: 54px;
    display: flex;
    align-items: center;
    margin-left: auto;

    &:focus {
      outline: none;
    }

    .right-menu-item {
      display: inline-block;
      padding: 0 8px;
      height: 100%;
      font-size: 18px;
      // 图标与昵称同取常规文字色：亮态 #475569，暗态 #d0d0d0（原写死 #5a5e66，
      // 压暗态顶栏底 #141414 只有 2.83:1）
      color: var(--el-text-color-regular);
      vertical-align: text-bottom;

      &.hover-effect {
        cursor: pointer;
        transition: background 0.3s;

        &:hover {
          background: rgba(0, 0, 0, 0.025);
        }
      }

      &.theme-switch-wrapper {
        display: flex;
        align-items: center;

        svg {
          transition: transform 0.3s;

          &:hover {
            transform: scale(1.15);
          }
        }
      }

      // 告警铃：触发器自带 32px 方形热区（utopia.scss .alert-bell-trigger），
      // flex 居中放进 54px 高的顶栏（与主题开关同款处理）
      &.alert-bell-item {
        display: flex;
        align-items: center;
      }
    }

    .avatar-container {
      margin-right: 0px;
      padding-right: 0px;

      .avatar-wrapper {
        margin-top: 10px;
        right: 8px;
        position: relative;

        .user-avatar {
          // 与 <img> 同一种基线对齐（overflow 非 visible 时 inline-block 的基线
          // 就是底边），行内的昵称不用跟着改
          cursor: pointer;
          display: inline-block;
          overflow: hidden;
          width: 30px;
          height: 30px;
          margin-right: 8px;
          border-radius: 50%;
          background: var(--color-primary-soft);
          color: var(--color-primary-text);
          font-size: 12px;
          font-weight: 700;
          line-height: 30px;
          text-align: center;
        }

        .user-nickname{
          position: relative;
          left: 0px;
          bottom: 10px;
          font-size: 14px;
          font-weight: bold;
        }

        i {
          cursor: pointer;
          position: absolute;
          right: -20px;
          top: 25px;
          font-size: 12px;
        }
      }
    }
  }
}
</style>
