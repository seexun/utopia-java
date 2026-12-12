<!-- 基础配置 → 数据源（菜单路由 /config/datasources，V0109）：登记只读数据库连接。
     页头（说明句作副题、「添加数据源」在动作区）+ 本体（datasources-tab）。登记弹窗的
     开合状态在 tab 手上，页头的按钮经 tab 暴露的 openCreate() 去开。 -->
<script setup lang="ts">
import { ref } from "vue";
import { Icon } from "@iconify/vue/dist/offline";
import { S } from "@/i18n";
import { usePageTitle } from "@/composables/usePageTitle";
import ConfigPage from "./config-page.vue";
import DataSourcesTab from "./datasources-tab.vue";

defineOptions({ name: "ConfigDatasources" });

usePageTitle(S.app.name, S.settings.datasources.tab as string);

const tab = ref<InstanceType<typeof DataSourcesTab>>();
</script>

<template>
  <ConfigPage
    fill
    :title="S.settings.datasources.tab"
    :subtitle="S.settings.datasources.hint"
  >
    <DataSourcesTab ref="tab" />
    <template #extra>
      <el-button type="primary" @click="tab?.openCreate()">
        <Icon icon="lucide:plus" width="14" height="14" class="mr-1" />
        {{ S.settings.datasources.add }}
      </el-button>
    </template>
  </ConfigPage>
</template>
