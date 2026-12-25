<!-- 系统管理 → 系统信息（菜单路由 /branding，V0128）：全站一份的系统名称与 logo。
     页头 + 本体（branding-tab）。 -->
<script setup lang="ts">
import { S } from "@/i18n";
import { usePageTitle } from "@/composables/usePageTitle";
import { appName } from "@/store/knowledge/modules/branding";
import ConfigPage from "./config-page.vue";
import BrandingTab from "./branding-tab.vue";

defineOptions({ name: "ConfigBranding" });

usePageTitle(appName, S.settings.tabBranding as string);
</script>

<template>
  <ConfigPage :title="S.settings.tabBranding">
    <BrandingTab />
  </ConfigPage>
</template>
