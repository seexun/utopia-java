<!-- 基础配置下的页面框（2026-12-11：模型 / 数据源 / 单点登录 / 部署从「个人中心 → 管理」
     的页签挪进侧栏，各自成页，菜单 V0109）：整页单列滚动（检索 / 文库 / 审查同款根，
     kb 页在若依 Layout 的 AppMain 内渲染，h-full 即内容窗口高）+ 标准页头（22/800 标题 +
     副题 + 右侧动作区）。四页共用；各页本体仍是同目录的 *-tab 组件。
     页根不带内边距：留白只由壳的内容区包裹层给 16px（全站统一，与示例系统一致）。
     页头与页本体外面再包一层纵向弹性层，缺省「至少占满高度」：内容超长时这一层跟着变高，
     仍是整页滚动（模型 / 部署）。列表型的页（数据源 / 单点登录）传 fill：这一层改成定高，
     表格卡吃掉余下高度——矮视口下一页放不下时表体在卡内滚、分页条钉在卡底（示例系统 /
     若依列表页的撑满模型；骨架见 theme.scss 的 .list-page）。 -->
<script setup lang="ts">
import PageHeader from "@/components/PageHeader/index.vue";

defineOptions({ name: "ConfigPage" });

defineProps<{
  title: string;
  subtitle?: string;
  /** 列表型的页：弹性层定高，表格卡撑到底边（见文件头） */
  fill?: boolean;
}>();
</script>

<template>
  <div class="knowledge-page h-full overflow-y-auto overscroll-contain">
    <div class="flex flex-col" :class="fill ? 'h-full min-h-0' : 'min-h-full'">
      <PageHeader :title="title" :subtitle="subtitle">
        <template v-if="$slots.extra" #extra>
          <slot name="extra" />
        </template>
      </PageHeader>
      <slot />
    </div>
  </div>
</template>
