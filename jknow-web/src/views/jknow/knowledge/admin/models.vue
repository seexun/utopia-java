<!-- 基础配置 → 模型（菜单路由 /config/models，V0109）：对话 / 向量 / OCR / 转写四个端点，带测试连接。
     页头（「全部测试」在动作区）+ 本体（models-tab，两栏）。全部测试的开跑与忙碌
     状态在 tab 手上，页头的按钮经 tab 暴露的 testAll() 去跑（数据源页 openCreate() 同款）。 -->
<script setup lang="ts">
import { ref } from "vue";
import { S } from "@/i18n";
import { usePageTitle } from "@/composables/usePageTitle";
import { appName } from "@/store/knowledge/modules/branding";
import ConfigPage from "./config-page.vue";
import ModelsTab from "./models-tab.vue";

defineOptions({ name: "ConfigModels" });

usePageTitle(appName, S.settings.tabModels as string);

const tab = ref<InstanceType<typeof ModelsTab>>();
</script>

<template>
  <ConfigPage :title="S.settings.tabModels">
    <ModelsTab ref="tab" />
    <template #extra>
      <el-button :loading="!!tab?.testingAll" @click="tab?.testAll()">
        {{ S.models.testAll }}
      </el-button>
    </template>
  </ConfigPage>
</template>
