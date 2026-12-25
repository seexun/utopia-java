<template>
  <div class="sidebar-logo-container" :class="{ 'collapse': collapse }">
    <transition name="sidebarLogoFade">
      <router-link v-if="collapse" key="collapse" class="sidebar-logo-link" to="/">
        <img v-if="branding.logo" :src="branding.logo" class="sidebar-logo" />
        <h1 v-else class="sidebar-title">{{ branding.name }}</h1>
      </router-link>
      <router-link v-else key="expand" class="sidebar-logo-link" to="/">
        <img v-if="branding.logo" :src="branding.logo" class="sidebar-logo" />
        <h1 class="sidebar-title">{{ branding.name }}</h1>
      </router-link>
    </transition>
  </div>
</template>

<script setup lang="ts">
import useSettingsStore from '@/store/modules/settings'
import { useBrandingStoreHook } from '@/store/knowledge/modules/branding'
import variables from '@/assets/styles/variables.module.scss'

defineProps({
  collapse: {
    type: Boolean,
    required: true
  }
})

const branding = useBrandingStoreHook()
const settingsStore = useSettingsStore()
const sideTheme = computed(() => settingsStore.sideTheme)

// 获取Logo背景色
const getLogoBackground = computed(() => {
  if (settingsStore.isDark) {
    return 'var(--sidebar-bg)'
  }
  if (settingsStore.navType == 3) {
    return variables.menuLightBg
  }
  return sideTheme.value === 'theme-dark' ? variables.menuBg : variables.menuLightBg
})

// 获取Logo文字颜色
const getLogoTextColor = computed(() => {
  if (settingsStore.isDark) {
    return 'var(--sidebar-logo-text)'
  }
  if (settingsStore.navType == 3) {
    return variables.menuLightText
  }
  return sideTheme.value === 'theme-dark' ? '#fff' : variables.menuLightText
})
</script>

<style lang="scss" scoped>
.sidebarLogoFade-enter-active {
  transition: opacity 1.5s;
}

.sidebarLogoFade-enter,
.sidebarLogoFade-leave-to {
  opacity: 0;
}

.sidebar-logo-container {
  position: relative;
  height: 54px;
  line-height: 54px;
  background: v-bind(getLogoBackground);
  overflow: hidden;

  & .sidebar-logo-link {
    // 左对齐（2026-12-25 用户要求与下面的菜单对齐）：logo 的左缘落在菜单图标的左缘上。
    // 菜单项是 margin 8px + padding-left 20px（sidebar.scss 一级分档的两处规则），合计 28px。
    // 这条链接是 inline-block、overflow hidden（sidebar.scss 给侧栏里所有 a 的规则，带 id
    // 权重改不回来），所以对齐靠内边距，排法仍是行内 + vertical-align
    box-sizing: border-box;
    height: 100%;
    padding-left: 28px;
    text-align: left;
    white-space: nowrap;

    & .sidebar-logo {
      width: 32px;
      height: 32px;
      vertical-align: middle;
      margin-right: 12px;
    }

    & .sidebar-title {
      // 系统名称最长 40 个字符，侧栏只有 240px：放不下时省略，与菜单项同一处理。
      // 可用宽度要扣掉前面的 logo（32）和间距（12）
      display: inline-block;
      max-width: calc(100% - 44px);
      margin: 0;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
      color: v-bind(getLogoTextColor);
      font-weight: 600;
      line-height: 54px;
      font-size: 14px;
      font-family: Avenir, Helvetica Neue, Arial, Helvetica, sans-serif;
      vertical-align: middle;
    }
  }

  // 折叠成窄条时只放 logo：居中
  &.collapse {
    .sidebar-logo-link {
      padding-left: 0;
      text-align: center;
    }

    .sidebar-logo {
      margin-right: 0px;
    }
  }
}
</style>