<!-- 页面标配页头：22px/800 标题 + 右侧动作区（主行动每页唯一）。
     没有副标题位：页面不写介绍 / 说明性的文字（2026-12-14 全站去除，约定见 tests/no-intro-copy.spec.ts） -->
<template>
  <div class="page-header">
    <h1 class="page-title">{{ title }}</h1>
    <div v-if="$slots.extra" class="page-header-extra">
      <slot name="extra" />
    </div>
  </div>
</template>

<script setup name="PageHeader">
defineProps({
  title: { type: String, required: true }
})
</script>

<style scoped lang="scss">
/* 默认下距单独住 components 层（层序 base < components < utilities，见
   style/tailwind.css 首行）：本文件未分层规则恒压 utilities，写在这里调用方
   的 mb-* 永远不生效；住进层里，紧凑页头（doc-viewer 的 mb-1）就能压过 */
@layer components {
  .page-header {
    margin-bottom: 20px;
  }
}

.page-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;

  .page-title {
    margin: 0;
    font-size: 22px;
    font-weight: 800;
    line-height: 1.3;
    color: var(--color-ink);
  }

  .page-header-extra {
    display: flex;
    gap: 8px;
    flex-shrink: 0;
  }
}
</style>
