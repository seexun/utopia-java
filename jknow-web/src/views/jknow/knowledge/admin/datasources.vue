<!-- 基础配置 → 数据源（菜单路由 /config/datasources，V0109）：登记只读数据库连接。
     页头 + 本体（datasources-tab）。 -->
<script setup lang="ts">
import { S } from "@/i18n";
import { usePageTitle } from "@/composables/usePageTitle";
import ConfigPage from "./config-page.vue";
import DataSourcesTab from "./datasources-tab.vue";

defineOptions({ name: "ConfigDatasources" });

usePageTitle(S.app.name, S.settings.datasources.tab as string);
</script>

<template>
  <ConfigPage :title="S.settings.datasources.tab">
    <DataSourcesTab />
  </ConfigPage>
</template>
