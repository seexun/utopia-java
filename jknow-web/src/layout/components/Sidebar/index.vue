<template>
  <!-- sidebar-light：对齐 gvdata 容器类接线——激活 sidebar.scss 的 gvdata SaaS-Light
       菜单形态块（40px/圆角 8px/hover/active），theme-light 类仍走 jknow 壳换色跟随段 -->
  <div :class="['sidebar-theme-wrapper', {'has-logo':showLogo, 'sidebar-light': sideTheme === 'theme-light'}, sideTheme]" class="sidebar-container">
    <logo v-if="showLogo" :collapse="isCollapse" />
    <el-scrollbar wrap-class="scrollbar-wrapper">
      <!-- 选中项字色走 --color-link（亮态即运行时主色，抽屉改主色照样跟随；暗态换浅蓝档，
           原取 store.theme #2563eb 压侧栏底 3.56:1）。它落成 el-menu 的行内变量，管的是折叠后
           teleport 到 body 的弹层菜单——展开态的菜单项由 sidebar.scss 直接落色 -->
      <el-menu
        :default-active="activeMenu"
        :collapse="isCollapse"
        :background-color="getMenuBackground"
        :text-color="getMenuTextColor"
        :unique-opened="true"
        active-text-color="var(--color-link)"
        :collapse-transition="false"
        mode="vertical"
        :class="sideTheme"
      >
        <sidebar-item
          v-for="(route, index) in sidebarRouters"
          :key="route.path + index"
          :item="route"
          :base-path="route.path"
        />
      </el-menu>
    </el-scrollbar>
    <!-- 库切换器（menu-ia T2）：菜单区之下钉底（el-scrollbar 撑满剩余高，
         组件自带折叠态/暗色样式，全员可见不加 v-hasRole） -->
    <kb-switcher />
  </div>
</template>

<script setup lang="ts">
import { onUnmounted, watch } from 'vue'
import Logo from './Logo.vue'
import SidebarItem from './SidebarItem.vue'
import KbSwitcher from '@/components/knowledge/kb-switcher/index.vue'
import variables from '@/assets/styles/variables.module.scss'
import useAppStore from '@/store/modules/app'
import useSettingsStore from '@/store/modules/settings'
import usePermissionStore from '@/store/modules/permission'

const route = useRoute()
const appStore = useAppStore()
const settingsStore = useSettingsStore()
const permissionStore = usePermissionStore()

const sidebarRouters = computed(() => permissionStore.sidebarRouters)
const showLogo = computed(() => settingsStore.sidebarLogo)
const sideTheme = computed(() => settingsStore.sideTheme)
const isCollapse = computed(() => !appStore.sidebar.opened)

// 折叠弹层 teleport 到 body，逃出 .sidebar-light 作用域——body 类桥接（ui-ledger-cleanup §4）
function syncSidebarLightMode(light: boolean): void {
  document.body.classList.toggle('sidebar-light-mode', light)
}
watch(sideTheme, v => syncSidebarLightMode(v === 'theme-light'), { immediate: true })
onUnmounted(() => syncSidebarLightMode(false))

// 获取菜单背景色
const getMenuBackground = computed(() => {
  if (settingsStore.isDark) {
    return 'var(--sidebar-bg)'
  }
  return sideTheme.value === 'theme-dark' ? variables.menuBg : variables.menuLightBg
})

// 获取菜单文字颜色
const getMenuTextColor = computed(() => {
  if (settingsStore.isDark) {
    return 'var(--sidebar-text)'
  }
  return sideTheme.value === 'theme-dark' ? variables.menuText : variables.menuLightText
})

const activeMenu = computed(() => {
  const { meta, path } = route
  if (meta.activeMenu) {
    return meta.activeMenu
  }
  return path
})
</script>

<style lang="scss" scoped>
.sidebar-container {
  display: flex;
  flex-direction: column; // Logo/菜单区/切库器纵排，切库器钉底（menu-ia T2）
  background-color: v-bind(getMenuBackground);

  // 菜单滚动区吃掉剩余高（切库器恒在视口底部可见，不与其重叠）
  > .el-scrollbar {
    flex: 1;
    min-height: 0;
  }

  .scrollbar-wrapper {
    background-color: v-bind(getMenuBackground);
  }

  .el-menu {
    border: none;
    height: 100%;
    width: 100% !important;
    
    .el-menu-item, .el-sub-menu__title {
      &:hover {
        background-color: var(--menu-hover, rgba(0, 0, 0, 0.06)) !important;
      }
    }

    .el-menu-item {
      color: v-bind(getMenuTextColor);
      
      &.is-active {
        color: var(--menu-active-text, var(--color-primary));
        background-color: var(--menu-hover, rgba(0, 0, 0, 0.06)) !important;
      }
    }

    .el-sub-menu__title {
      color: v-bind(getMenuTextColor);
    }
  }
}
</style>
