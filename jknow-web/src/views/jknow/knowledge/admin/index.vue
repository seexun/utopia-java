<!-- 用户（个人中心里的「用户」页签，地址仍是 /admin）。原先这里是五个页签
     （模型/成员/数据源/SSO/部署，对照旧仓 pages/Settings.tsx），叫「管理」。2026-12-11
     （用户拍板）：模型 / 数据源 / 单点登录 / 部署四节挪进侧栏的「基础配置」，各自成页
     （同目录 models.vue 等，菜单 V0109）——模型配置是让系统跑起来的第一步，不该藏在
     头像菜单里。「用户」没有跟着挪：它不是配置，且与系统管理 → 用户管理管的是同一批
     人，另议；页签只剩它一节之后改叫「用户」。
     本页仍在账户壳内渲染，版式与个人中心其余三页一致（居中限宽）。 -->
<script setup lang="ts">
import { S } from "@/i18n";
import { usePageTitle } from "@/composables/usePageTitle";
import MembersTab from "./members-tab.vue";
/* PageHeader（reskin-b1 自 gvdata 零改写迁入）：22/800 标题 */
import PageHeader from "@/components/PageHeader/index.vue";

defineOptions({ name: "AdminSettings" });

usePageTitle(S.settings.tabMembers as string, S.account.titleTag as string);
</script>

<template>
  <div class="knowledge-page flex min-h-full flex-col px-8 py-6">
    <div class="flex w-full flex-1 flex-col">
      <!-- 页头：报当前节名（与旧 h1 同源） -->
      <PageHeader :title="S.settings.tabMembers" />
      <MembersTab />
    </div>
  </div>
</template>
