<!-- 基础配置 → 单点登录（菜单路由 /config/sso，V0109）：OIDC 登录的状态与身份绑定。
     页头（说明句作副题）+ 本体（sso-tab）。 -->
<script setup lang="ts">
import { S } from "@/i18n";
import { usePageTitle } from "@/composables/usePageTitle";
import ConfigPage from "./config-page.vue";
import SsoTab from "./sso-tab.vue";

defineOptions({ name: "ConfigSso" });

usePageTitle(S.app.name, S.settings.tabSso as string);
</script>

<template>
  <ConfigPage fill :title="S.settings.tabSso" :subtitle="S.settings.sso.hint">
    <SsoTab />
  </ConfigPage>
</template>
