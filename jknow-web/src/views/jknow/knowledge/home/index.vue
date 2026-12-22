<!-- 首页：面向领导展示的总览（原系统没有首页，/ 直接跳图谱）。这个人看得到的所有库合成一份——
     横幅、四个规模数、近 30 天累计、文档加工与治理、各库一览；进图谱走横幅按钮、图谱速览或库表的一行。
     视觉照 gvdata 首页的语法（淡蓝横幅 / 带图标圆盘的统计卡 / 蓝竖条卡片标题 / 渐隐面积的图表）。
     只画不算，数字全来自 GET /v1/overview（合计是各库行之和）。
     没有副标题、没有说明性文字（2026-12-14 全站约定，tests/no-intro-copy.spec.ts）。 -->
<template>
  <div class="knowledge-page h-full overflow-y-auto overscroll-contain">
    <div class="flex flex-col gap-3.5">
      <header
        class="home-banner flex items-center justify-between gap-4 rounded-card border border-line px-5 py-4"
        data-testid="home-banner"
      >
        <h1 class="m-0 text-page font-extrabold text-ink">{{ S.home.title }}</h1>
        <div class="flex items-center gap-3">
          <span class="badge-soft badge-soft-primary tabular-nums" data-testid="home-date">
            {{ dateText }}
          </span>
          <el-button v-if="kb" type="primary" data-testid="home-enter-graph" @click="openGraph">
            {{ S.home.enterGraph }}
          </el-button>
        </div>
      </header>

      <div v-if="q.isLoading.value" class="flex flex-col gap-3.5" data-testid="home-loading">
        <div class="grid grid-cols-2 gap-3.5 xl:grid-cols-4">
          <USkeleton v-for="i in 4" :key="i" class="h-[84px] rounded-card" />
        </div>
        <USkeleton class="h-80 rounded-card" />
        <USkeleton class="h-52 rounded-card" />
      </div>
      <EmptyState v-else-if="totals.kbs === 0" :title="S.home.empty" data-testid="home-empty" />
      <template v-else>
        <!-- 四个规模数：图标圆盘 + 大数 + 近 30 天的增量 -->
        <div class="grid grid-cols-2 gap-3.5 xl:grid-cols-4" data-testid="home-kpi">
          <div
            v-for="c in cards"
            :key="c.key"
            class="flex items-center gap-3.5 p-5"
            :class="CARD"
            :data-testid="`home-kpi-${c.key}`"
          >
            <span
              class="flex size-[42px] shrink-0 items-center justify-center rounded-full"
              :class="c.disc"
            >
              <Icon :icon="c.icon" width="20" height="20" />
            </span>
            <div class="min-w-0">
              <div class="flex flex-wrap items-baseline gap-x-2 gap-y-0">
                <span class="text-stat font-extrabold tracking-tight tabular-nums text-ink">
                  {{ c.value }}
                </span>
                <span
                  v-if="c.delta"
                  class="whitespace-nowrap text-aux font-semibold text-success-text"
                  data-testid="home-kpi-delta"
                >
                  {{ c.delta }}
                </span>
              </div>
              <div class="mt-0.5 text-sub text-ink-3">{{ c.label }}</div>
            </div>
          </div>
        </div>

        <div class="grid gap-3.5 xl:grid-cols-[minmax(0,3fr)_minmax(0,2fr)]">
          <section :class="[CARD, 'p-4', { 'xl:col-span-2': !previewKb }]" data-testid="home-trend">
            <div class="flex-bc gap-3">
              <h2 :class="[CARD_TITLE, 'm-0 min-w-0 truncate']">{{ S.home.trendTitle }}</h2>
              <USegmented
                :value="metric"
                :options="metricOptions"
                size="sm"
                data-testid="home-trend-segmented"
                @change="onMetric"
              />
            </div>
            <div ref="trendEl" class="mt-2 h-64" data-testid="home-trend-chart" />
          </section>
          <GraphPreview
            v-if="previewKb"
            :key="previewKb.id"
            :kb-id="previewKb.id"
            :title="S.home.graphPreview"
            :open-label="S.home.graphOpen"
            @open="openGraph"
          />
        </div>

        <div class="grid gap-3.5 md:grid-cols-2">
          <section :class="[CARD, 'p-4']" data-testid="home-ingest">
            <h2 :class="[CARD_TITLE, 'm-0']">{{ S.home.ingestTitle }}</h2>
            <div class="mt-3 flex items-center gap-5">
              <div class="relative h-36 w-36 shrink-0" data-testid="home-ingest-ring">
                <div ref="ringEl" class="h-full w-full" />
                <div
                  class="pointer-events-none absolute inset-0 flex flex-col items-center justify-center"
                >
                  <div
                    class="text-stat font-extrabold tabular-nums text-ink"
                    data-testid="home-ingest-rate"
                  >
                    {{ readyRate }}
                  </div>
                  <div class="text-aux text-ink-3">{{ S.home.readyRate }}</div>
                </div>
              </div>
              <ul class="flex min-w-0 flex-1 flex-col gap-2.5">
                <li
                  v-for="s in ingestLegend"
                  :key="s.label"
                  class="flex items-center gap-2 text-sub"
                  data-testid="home-ingest-legend"
                >
                  <i class="size-2 shrink-0 rounded-full" :style="{ background: s.color }" />
                  <span class="text-ink-2">{{ s.label }}</span>
                  <span class="ml-auto font-medium tabular-nums text-ink">{{ fmt(s.value) }}</span>
                </li>
              </ul>
            </div>
            <div class="mt-3 border-t border-line pt-3 text-sub text-ink-2">
              {{ S.home.sources }}
              <span class="font-medium tabular-nums text-ink">{{ fmt(totals.sources) }}</span>
            </div>
          </section>

          <section :class="[CARD, 'p-4']" data-testid="home-governance">
            <h2 :class="[CARD_TITLE, 'm-0']">{{ S.home.governanceTitle }}</h2>
            <div class="mt-3 grid grid-cols-2 gap-3">
              <div class="rounded-ctl bg-fill p-3" data-testid="home-gov-waiting">
                <div class="flex items-center gap-2 text-sub text-ink-2">
                  <span
                    class="flex size-7 shrink-0 items-center justify-center rounded-full bg-warning-soft text-warning-text"
                  >
                    <Icon icon="lucide:triangle-alert" width="15" height="15" />
                  </span>
                  {{ S.home.waiting }}
                </div>
                <div
                  class="mt-1.5 text-stat font-extrabold tabular-nums text-ink"
                  data-testid="home-waiting"
                >
                  {{ fmt(waiting) }}
                </div>
                <div class="mt-2 flex flex-wrap gap-1.5">
                  <span
                    v-for="p in waitingParts"
                    :key="p.key"
                    class="badge-soft tabular-nums"
                    :class="p.tone"
                    :data-part="p.key"
                    data-testid="home-waiting-part"
                  >
                    {{ p.label }} {{ fmt(p.count) }}
                  </span>
                </div>
              </div>
              <div class="rounded-ctl bg-fill p-3" data-testid="home-gov-decided">
                <div class="flex items-center gap-2 text-sub text-ink-2">
                  <span
                    class="flex size-7 shrink-0 items-center justify-center rounded-full bg-success-soft text-success-text"
                  >
                    <Icon icon="lucide:check-check" width="15" height="15" />
                  </span>
                  {{ S.home.decided30 }}
                </div>
                <div
                  class="mt-1.5 text-stat font-extrabold tabular-nums text-ink"
                  data-testid="home-decided"
                >
                  {{ fmt(totals.decided_30d) }}
                </div>
                <div class="mt-2">
                  <span class="badge-soft badge-soft-info tabular-nums" data-testid="home-decided-auto">
                    {{ S.home.automaticOf(fmt(totals.decided_30d_automatic)) }}
                  </span>
                </div>
              </div>
            </div>
          </section>
        </div>

        <section :class="[CARD, 'overflow-hidden']" data-testid="home-kb-table">
          <div class="flex-bc border-b border-line px-4 py-3">
            <h2 :class="[CARD_TITLE, 'm-0']">{{ S.home.kbListTitle }}</h2>
            <span class="badge-soft badge-soft-info tabular-nums" data-testid="home-kb-count">
              {{ S.home.kbsCount(fmt(perKb.length)) }}
            </span>
          </div>
          <table class="w-full text-body">
            <thead>
              <tr class="bg-fill text-sub text-ink-2">
                <th :class="[TH, 'w-12 text-center']">#</th>
                <th :class="TH">{{ S.home.colName }}</th>
                <th v-for="c in COUNT_COLS" :key="c.key" :class="[TH, 'text-right']">
                  {{ c.label }}
                </th>
                <th :class="TH">{{ S.home.colUpdated }}</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="(k, i) in perKb"
                :key="k.id"
                class="border-b border-line transition-colors last:border-0 hover:bg-fill"
                data-testid="home-kb-row"
                :data-kb="k.id"
                @click="openKb(k.id)"
              >
                <td :class="[TD, 'text-center tabular-nums text-ink-3']">{{ i + 1 }}</td>
                <td :class="[TD, 'max-w-72 truncate font-medium']">
                  <RouterLink :to="`/kb/${k.id}/graph`" class="text-ink hover:text-primary">
                    {{ k.name }}
                  </RouterLink>
                </td>
                <td
                  v-for="c in COUNT_COLS"
                  :key="c.key"
                  :class="[TD, 'text-right']"
                >
                  <span v-if="k[c.key] === 0" class="text-ink-3">—</span>
                  <span
                    v-else-if="c.chip"
                    class="badge-soft tabular-nums"
                    :class="c.chip"
                    data-testid="home-kb-chip"
                  >
                    {{ fmt(k[c.key]) }}
                  </span>
                  <span v-else class="tabular-nums text-ink-2">{{ fmt(k[c.key]) }}</span>
                </td>
                <td :class="[TD, 'whitespace-nowrap tabular-nums text-ink-2']">
                  {{ localDateTime(k.updated_at) }}
                </td>
              </tr>
            </tbody>
          </table>
        </section>
      </template>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from "vue";
import { useRouter } from "vue-router";
import { useQuery } from "@tanstack/vue-query";
import { Icon } from "@iconify/vue/dist/offline";
import { EmptyState, USegmented, USkeleton } from "@/components/knowledge/kit";
import { S, lang } from "@/i18n";
import { overview } from "@/api/knowledge/overview";
import type { Overview, OverviewMetric } from "@/api/knowledge/types";
import { localDateTime } from "@/domain/ui";
import { useKbContext } from "@/composables/useKbContext";
import { GraphPreview } from "./graph-preview";
import { CARD, CARD_TITLE } from "./card";
import {
  readColor,
  useIngestRing,
  useTrendChart,
  type RingSlice,
  type TrendPoint
} from "./charts";

const router = useRouter();
const { kb } = useKbContext();

const TH = "border-b border-line px-4 py-3 text-left font-medium";
const TD = "px-4 py-3";

/** 横幅上的日期药丸：按界面语言写今天 */
const dateText = new Intl.DateTimeFormat(lang === "zh" ? "zh-CN" : "en-US", {
  month: "long",
  day: "numeric",
  weekday: "short"
}).format(new Date());

const q = useQuery({ queryKey: ["overview"], queryFn: overview, staleTime: 60_000 });
const ZERO: Overview["totals"] = {
  kbs: 0,
  documents: 0,
  ready: 0,
  processing: 0,
  failed: 0,
  sources: 0,
  entities: 0,
  facts: 0,
  pending: 0,
  duplicates: 0,
  conflicts: 0,
  violations: 0,
  others: 0,
  decided_30d: 0,
  decided_30d_automatic: 0
};
const totals = computed(() => q.data.value?.totals ?? ZERO);
const perKb = computed(() => q.data.value?.per_kb ?? []);

const fmt = (n: number) => n.toLocaleString();

/* ---- 四个规模数 ---- */
const cards = computed(() => {
  const w = q.data.value?.last_30d;
  const added = (n: number) => S.home.added30(fmt(n));
  return [
    {
      key: "kbs",
      icon: "lucide:database",
      disc: "bg-primary-soft text-primary-text",
      value: fmt(totals.value.kbs),
      delta: "",
      label: S.home.kbs
    },
    {
      key: "documents",
      icon: "lucide:file-text",
      disc: "bg-success-soft text-success-text",
      value: fmt(totals.value.documents),
      delta: added(w?.documents ?? 0),
      label: S.home.documents
    },
    {
      key: "entities",
      icon: "lucide:network",
      disc: "bg-[rgb(124_58_237/10%)] text-violet",
      value: fmt(totals.value.entities),
      delta: added(w?.entities ?? 0),
      label: S.home.entities
    },
    {
      key: "facts",
      icon: "lucide:arrow-left-right",
      disc: "bg-primary-soft text-primary-text",
      value: fmt(totals.value.facts),
      delta: added(w?.facts ?? 0),
      label: S.home.facts
    }
  ];
});

/* ---- 近 30 天累计：存量起步，逐日往上加；一次只画一个指标（三个量级差得多） ---- */
const metric = ref<OverviewMetric>("entities");
const metricOptions = (["entities", "facts", "documents"] as OverviewMetric[]).map(value => ({
  value,
  label: { documents: S.home.documents, entities: S.home.entities, facts: S.home.facts }[value]
}));
const onMetric = (v: string) => {
  metric.value = v as OverviewMetric;
};
const trendEl = ref<HTMLElement | null>(null);
const points = computed<TrendPoint[]>(() => {
  const data = q.data.value;
  if (!data) return [];
  let sum = data.base[metric.value];
  return data.daily.map(d => ({ day: d.day, count: (sum += d[metric.value]) }));
});
useTrendChart(trendEl, points);

/* ---- 文档加工：环形 + 图例 ---- */
const ringEl = ref<HTMLElement | null>(null);
const ringColors = {
  ready: readColor("--color-success"),
  processing: readColor("--color-warning"),
  failed: readColor("--color-danger")
};
const ringSlices = computed<RingSlice[]>(() => {
  const t = totals.value;
  const live = [
    { value: t.ready, color: ringColors.ready },
    { value: t.processing, color: ringColors.processing },
    { value: t.failed, color: ringColors.failed }
  ].filter(s => s.value > 0);
  // 一份文档都没有：画一个灰色的空环，免得卡片里缺一块
  return live.length > 0 ? live : [{ value: 1, color: readColor("--color-fill") }];
});
useIngestRing(ringEl, ringSlices);
// 一份文档都没有时不写 100%——那不是「全部就绪」，是没东西可算
const readyRate = computed(() =>
  totals.value.documents
    ? `${Math.round((totals.value.ready / totals.value.documents) * 100)}%`
    : "—"
);
const ingestLegend = computed(() => [
  { label: S.home.ready, value: totals.value.ready, color: ringColors.ready },
  { label: S.home.processing, value: totals.value.processing, color: ringColors.processing },
  { label: S.home.failed, value: totals.value.failed, color: ringColors.failed }
]);

/* ---- 治理：待处理 = 五档之和（审核页同一套口径），为 0 的档不列；违规不为 0 才见红 ---- */
const waiting = computed(
  () =>
    totals.value.pending +
    totals.value.duplicates +
    totals.value.conflicts +
    totals.value.violations +
    totals.value.others
);
const waitingParts = computed(() =>
  (
    [
      { key: "pending", label: S.home.pending, count: totals.value.pending, tone: "badge-soft-warning" },
      { key: "duplicates", label: S.home.duplicates, count: totals.value.duplicates, tone: "badge-soft-warning" },
      { key: "conflicts", label: S.home.conflicts, count: totals.value.conflicts, tone: "badge-soft-warning" },
      { key: "violations", label: S.home.violations, count: totals.value.violations, tone: "badge-soft-danger" },
      { key: "others", label: S.home.others, count: totals.value.others, tone: "badge-soft-info" }
    ] as const
  ).filter(p => p.count > 0)
);

/* ---- 各库一览：待处理 / 失败不为 0 时是药丸，为 0 是灰色的「—」 ---- */
type CountKey = "documents" | "entities" | "facts" | "pending" | "failed";
const COUNT_COLS: { key: CountKey; label: string; chip?: string }[] = [
  { key: "documents", label: S.home.documents },
  { key: "entities", label: S.home.entities },
  { key: "facts", label: S.home.facts },
  { key: "pending", label: S.home.waiting, chip: "badge-soft-warning" },
  { key: "failed", label: S.home.failed, chip: "badge-soft-danger" }
];

/* 图谱速览：当前库在总览里有一行、且确实有实体才放 */
const previewKb = computed(
  () => perKb.value.find(k => k.id === kb.value?.id && k.entities > 0) ?? null
);

/* 进图谱走旧的 /graph 接管链（等当前库解析出来再 replace 到 /kb/{id}/graph） */
const openGraph = () => router.push("/graph");
const openKb = (id: string) => router.push(`/kb/${id}/graph`);
</script>

<style lang="scss">
/* 横幅：gvdata 首页同款的淡蓝渐变，叠一层登录页那款主色柔光。住进 components 层——
   未分层规则恒压 utilities，写在层外调用方就压不过它（层序见 style/tailwind.css 首行）。 */
@layer components {
  .home-banner {
    background:
      radial-gradient(640px 220px at 82% -40%, var(--color-primary-glow), transparent 70%),
      linear-gradient(120deg, #eaf1ff, #f6f9ff 60%, #eef4ff);
  }

  html.dark .home-banner {
    background:
      radial-gradient(640px 220px at 82% -40%, var(--color-primary-glow), transparent 70%),
      linear-gradient(120deg, rgb(37 99 235 / 24%), var(--color-card) 60%, rgb(37 99 235 / 12%));
  }
}
</style>
