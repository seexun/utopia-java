<!-- 页面标配页头：22px/800 标题 + 标题后的元信息（meta 插槽：统计这类小字，与标题同行、
     基线对齐，不单独占行）+ 右侧动作区（主行动每页唯一）。
     没有副标题位：页面不写介绍 / 说明性的文字（2026-12-14 全站去除，约定见 tests/no-intro-copy.spec.ts）。
     统计并进标题行（2026-12-15 用户走查）：原范式是页头下面跟一条统计卡，表格被压到
     半屏以下；数字留着，位置挪到标题后面。 -->
<template>
  <div class="page-header">
    <div class="page-header-lead">
      <h1 class="page-title">{{ title }}</h1>
      <div v-if="$slots.meta" class="page-header-meta">
        <slot name="meta" />
      </div>
    </div>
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
  gap: 16px;
  align-items: flex-start;
  justify-content: space-between;

  /* 标题与元信息同一行、基线对齐；窄屏时元信息自己换行，不挤右边的动作区 */
  .page-header-lead {
    display: flex;
    flex: 1 1 auto;
    gap: 16px;
    align-items: baseline;
    min-width: 0;
  }

  .page-title {
    flex-shrink: 0;
    margin: 0;
    font-size: 22px;
    font-weight: 800;
    line-height: 1.3;
    color: var(--color-ink);
  }

  .page-header-meta {
    display: flex;
    flex-wrap: wrap;
    gap: 4px 0;
    align-items: baseline;
    min-width: 0;
  }

  .page-header-extra {
    display: flex;
    gap: 8px;
    flex-shrink: 0;
  }
}
</style>

<!-- 非作用域：meta 插槽里的条目由调用方给（文库 / 审核两页的统计），写法与外观只在这里定一次。
     必须住 components 层——未分层规则恒压 utilities，调用方就没法用工具类给数字标黄 / 标红 -->
<style lang="scss">
@layer components {
  .page-stat {
    display: inline-flex;
    align-items: baseline;
    font-size: var(--text-sub);
    color: var(--color-ink-2);
    white-space: nowrap;
  }

  /* 条目之间用间隔点分开，两侧各 12px；换行后新起一行的条目前面也有一个点 */
  .page-stat + .page-stat::before {
    margin: 0 12px;
    content: "·";
    color: var(--color-ink-3);
  }

  .page-stat-value {
    margin-right: 4px;
    font-size: 16px;
    font-weight: 700;
    font-variant-numeric: tabular-nums;
    color: var(--color-ink);
  }
}
</style>
