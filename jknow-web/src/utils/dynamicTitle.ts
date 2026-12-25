import useSettingsStore from '@/store/modules/settings'
import { useBrandingStoreHook } from '@/store/knowledge/modules/branding'

/**
 * 动态修改标题。系统名称来自站点品牌（系统管理 → 系统信息里改，V0128 起不再取构建配置里的
 * VITE_APP_TITLE）。知识页面族自己用 usePageTitle 写「名称 | 页面」，这里管的是若依壳的路由标题。
 */
export function useDynamicTitle(): void {
  const settingsStore = useSettingsStore()
  const name = useBrandingStoreHook().name
  if (settingsStore.dynamicTitle) {
    document.title = settingsStore.title + ' - ' + name
  } else {
    document.title = name
  }
}
