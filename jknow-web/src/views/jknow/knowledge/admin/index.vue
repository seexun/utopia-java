<!-- 用户（个人中心里的「用户」页签，地址仍是 /admin）。原先这里是五个页签
     （模型/成员/数据源/SSO/部署，对照旧仓 pages/Settings.tsx），叫「管理」。2026-12-11
     （用户拍板）：模型 / 数据源 / 单点登录 / 部署四节挪进侧栏的「基础配置」，各自成页
     （同目录 models.vue 等，菜单 V0109）——模型配置是让系统跑起来的第一步，不该藏在
     头像菜单里。「用户」没有跟着挪：它不是配置，且与系统管理 → 用户管理管的是同一批
     人，另议；页签只剩它一节之后改叫「用户」。
     本页仍在账户壳内渲染；留白 16px 与全站一致，页头 / 搜索卡 / 表格卡都在
     MembersTab 里（动作与筛选的状态在它手上）。页根定高（h-full）：表格卡吃掉余下
     高度，一页放不下时表体在卡内滚（.list-page，见 theme.scss）。 -->
<script setup lang="ts">
import { S } from "@/i18n";
import { usePageTitle } from "@/composables/usePageTitle";
import MembersTab from "./members-tab.vue";

defineOptions({ name: "AdminSettings" });

usePageTitle(S.settings.tabMembers as string, S.account.titleTag as string);
</script>

<template>
  <div class="knowledge-page flex h-full min-h-0 flex-col px-4 py-4">
    <MembersTab />
  </div>
</template>
