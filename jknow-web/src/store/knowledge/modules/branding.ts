// 站点品牌（V0128）：全站一份的系统名称与 logo。启动时取一次（main.ts），之后只有
// 「系统管理 → 系统信息」保存成功时换新——侧栏、登录页、浏览器标签页标题、标签页小图标
// 都只读这一份。原先是写死的：名称在构建配置里一个、词典里一个（两处还各写各的），logo 是
// 打包进来的资源；真源现在在库里。
import { computed } from "vue";
import { defineStore } from "pinia";
import { fetchBranding, type Branding } from "@/api/knowledge/branding";
import store from "@/store";

/** 浏览器标签页上的小图标：index.html 里不再写死，由这份 logo 指定。 */
function setFavicon(href: string) {
  let link = document.head.querySelector<HTMLLinkElement>('link[rel="icon"]');
  if (!link) {
    link = document.createElement("link");
    link.rel = "icon";
    document.head.appendChild(link);
  }
  link.href = href;
}

export const useBrandingStore = defineStore("site-branding", {
  state: () => ({ name: "", logo: "" }),
  actions: {
    async load() {
      this.set(await fetchBranding());
    },
    set(branding: Branding) {
      this.name = branding.name;
      this.logo = branding.logo;
      setFavicon(branding.logo);
    }
  }
});

export function useBrandingStoreHook() {
  return useBrandingStore(store);
}

/** 系统名称（响应式）：页面标题的前一段，登录页与字标上显示的那个名字。 */
export const appName = computed(() => useBrandingStoreHook().name);
