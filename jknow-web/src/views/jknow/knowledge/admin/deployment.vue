<!-- 基础配置 → 部署（菜单路由 /config/deployment，V0109）：开放注册、默认本体语言、
     后台工作线程、模型并发。页头 + 本体（deployment-tab）。 -->
<script setup lang="ts">
import { S } from "@/i18n";
import { usePageTitle } from "@/composables/usePageTitle";
import { appName } from "@/store/knowledge/modules/branding";
import ConfigPage from "./config-page.vue";
import DeploymentTab from "./deployment-tab.vue";

defineOptions({ name: "ConfigDeployment" });

usePageTitle(appName, S.settings.tabDeployment as string);
</script>

<template>
  <ConfigPage :title="S.settings.tabDeployment">
    <DeploymentTab />
  </ConfigPage>
</template>
