// 首页卡片的两种外观，只在这里定一次（index.vue 与 graph-preview.tsx 共用）。
// 卡：白面、细边框、12px 圆角、一层几乎看不见的阴影（gvdata 首页同款）。
// 标题：左侧一道主色竖条 + 13px/600 的灰字——gvdata 首页的标志性写法。
export const CARD = "rounded-card border border-line bg-card shadow-card";
export const CARD_TITLE = "border-l-3 border-primary pl-2 text-sub font-semibold text-ink-2";
