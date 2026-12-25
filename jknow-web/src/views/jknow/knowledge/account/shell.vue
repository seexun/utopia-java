<!-- 账户层壳（对照旧仓 pages/AccountShell.tsx）：个人资料 / 知识库 / Agent 与令牌 / 用户的宿主。
     kb/account 若依壳内联（规格 2026-11-18-kb-inline-layout）——去壳化：原自带
     的全屏侧栏/顶栏（w-64 aside + h-14 header）退役，侧栏/顶栏/页签职责交若依
     Layout，本组件只保留页内 tab 导航 + router-view。根上的 knowledge-page 保留：
     profile/my-kbs/tokens 页根本身不带该类，EP 主题令牌（utopia.scss）靠这层祖先作用域。
     2026-12-11（用户拍板）：管理页的模型 / 数据源 / 单点登录 / 部署四节挪进侧栏的
     「基础配置」（菜单 V0109），子页签行随之退役——个人中心只留个人自己的东西，
     原「管理」页签只剩用户一节，随后改名「用户」（地址仍是 /admin）。 -->
<script setup lang="ts">
import { computed } from "vue";
import { useRoute, RouterLink } from "vue-router";
import { useQuery } from "@tanstack/vue-query";
import { Icon } from "@iconify/vue/dist/offline";
import { me as meApi } from "@/api/knowledge/auth";
import { S } from "@/i18n";
import { usePageTitle } from "@/composables/usePageTitle";
import { appName } from "@/store/knowledge/modules/branding";

defineOptions({ name: "AccountShell" });

const route = useRoute();
const onAdmin = computed(() => route.path === "/admin");

const me = useQuery({ queryKey: ["me"], queryFn: meApi });

// 标题跟随当前页：`Utopia | 账户`（品牌在前，与主壳同口径）
usePageTitle(appName, S.account.titleTag as string);
</script>

<template>
  <div class="knowledge-page knowledge-account flex h-full min-h-0 flex-col">
    <!-- 页内 tab 导航（去壳化：原左侧菜单组改横向页签；若依壳供侧栏/顶栏） -->
    <nav class="account-tabs" :aria-label="S.account.groupPersonal as string">
      <RouterLink
        to="/account/profile"
        class="account-tab"
        :class="route.path === '/account/profile' ? 'is-active' : ''"
      >
        <Icon icon="lucide:user-round" width="15" height="15" />
        {{ S.account.profile }}
      </RouterLink>
      <RouterLink
        to="/account/kbs"
        class="account-tab"
        :class="route.path === '/account/kbs' ? 'is-active' : ''"
      >
        <Icon icon="lucide:layers" width="15" height="15" />
        {{ S.account.kbsNav }}
      </RouterLink>
      <RouterLink
        to="/account/tokens"
        class="account-tab"
        :class="route.path === '/account/tokens' ? 'is-active' : ''"
      >
        <Icon icon="lucide:key-round" width="15" height="15" />
        {{ S.account.tokensNav }}
      </RouterLink>
      <RouterLink
        v-if="me.data.value?.is_admin"
        to="/admin"
        class="account-tab"
        :class="onAdmin ? 'is-active' : ''"
      >
        <Icon icon="lucide:users" width="15" height="15" />
        {{ S.account.usersNav }}
      </RouterLink>
    </nav>

    <main class="account-main min-h-0 flex-1 overflow-y-auto">
      <RouterView />
    </main>
  </div>
</template>

<style scoped>
/* 页签条（antd Tabs 底线式）：高 44px、下分割线；选中 = 主色 + 2px 底线。
   贴边（路由 meta.flush）后条的左缘就是侧栏右缘：左右各留 16px，与全站内容区的
   留白同一口径（原先 32px，四页的内容也跟着缩进 32px，比其余页面窄一圈） */
.account-tabs {
  display: flex;
  gap: 4px;
  padding: 0 16px;
  border-bottom: 1px solid var(--el-border-color-light, var(--color-border));
  background: var(--el-bg-color, var(--color-card));
}

.account-tab {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  height: 44px;
  padding: 0 14px;
  font-size: 14px;
  font-weight: 500;
  color: var(--el-text-color-regular, var(--color-ink-2));
  border-bottom: 2px solid transparent;
  transition:
    color 120ms,
    border-color 120ms;
}

.account-tab:hover {
  color: var(--el-text-color-primary, var(--color-ink));
}

.account-tab.is-active {
  font-weight: 600;
  color: var(--color-link);
  border-bottom-color: var(--color-link);
}
</style>
