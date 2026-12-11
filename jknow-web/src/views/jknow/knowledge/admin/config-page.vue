<!-- 基础配置下的页面框（2026-12-11：模型 / 数据源 / 单点登录 / 部署从「个人中心 → 管理」
     的页签挪进侧栏，各自成页，菜单 V0109）：整页单列滚动（检索 / 文库 / 审查同款根，
     kb 页在若依 Layout 的 AppMain 内渲染，h-full 即内容窗口高）+ 标准页头（22/800 标题 +
     右侧动作区）。四页共用；各页本体仍是同目录的 *-tab 组件，内容与接线不动。
     页根不带内边距：留白只由壳的内容区包裹层给 16px（全站统一，与示例系统一致）。
     页头与页本体外面再包一层「至少占满高度」的纵向弹性层：列表型的页（数据源）让表格卡
     flex-1 撑到底边（示例系统的列表页口径）；内容超长时这一层跟着变高，仍是整页滚动。 -->
<script setup lang="ts">
import PageHeader from "@/components/PageHeader/index.vue";

defineOptions({ name: "ConfigPage" });

defineProps<{ title: string }>();
</script>

<template>
  <div class="knowledge-page h-full overflow-y-auto overscroll-contain">
    <div class="flex min-h-full flex-col">
      <PageHeader :title="title">
        <template v-if="$slots.extra" #extra>
          <slot name="extra" />
        </template>
      </PageHeader>
      <slot />
    </div>
  </div>
</template>
