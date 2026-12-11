<!-- 基础配置 → 模型（菜单路由 /config/models，V0109）：对话 / 向量 / OCR / 转写四个端点，
     带测试连接。页头 + 本体（models-tab）。 -->
<script setup lang="ts">
import { S } from "@/i18n";
import { usePageTitle } from "@/composables/usePageTitle";
import ConfigPage from "./config-page.vue";
import ModelsTab from "./models-tab.vue";

defineOptions({ name: "ConfigModels" });

usePageTitle(S.app.name, S.settings.tabModels as string);
</script>

<template>
  <ConfigPage :title="S.settings.tabModels">
    <ModelsTab />
  </ConfigPage>
</template>
