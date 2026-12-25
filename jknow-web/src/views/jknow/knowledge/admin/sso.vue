<!-- 基础配置 → 单点登录（菜单路由 /config/sso，V0109）：OIDC 登录的状态与身份绑定。
     页头 + 本体（sso-tab）。 -->
<script setup lang="ts">
import { S } from "@/i18n";
import { usePageTitle } from "@/composables/usePageTitle";
import { appName } from "@/store/knowledge/modules/branding";
import ConfigPage from "./config-page.vue";
import SsoTab from "./sso-tab.vue";

defineOptions({ name: "ConfigSso" });

usePageTitle(appName, S.settings.tabSso as string);
</script>

<template>
  <ConfigPage fill :title="S.settings.tabSso">
    <SsoTab />
  </ConfigPage>
</template>
