<!-- 首页：面向领导展示的总览（原系统没有首页，/ 直接跳图谱）。这个人看得到的所有库合成一份——
     一排规模数字、近 30 天新增、文档加工与治理的账、各库一览；进图谱走页头按钮、图谱速览或库表的一行。
     只画不算，数字全来自 GET /v1/overview（合计是各库行之和）。
     没有副标题、没有说明性文字（2026-12-14 全站约定，tests/no-intro-copy.spec.ts）。 -->
<template>
  <div class="knowledge-page h-full overflow-y-auto overscroll-contain">
    <div class="flex flex-col gap-6">
      <PageHeader :title="S.home.title" class="mb-0">
        <template v-if="kb" #extra>
          <el-button type="primary" data-testid="home-enter-graph" @click="openGraph">
            {{ S.home.enterGraph }}
          </el-button>
        </template>
      </PageHeader>

      <div v-if="q.isLoading.value" class="flex flex-col gap-4" data-testid="home-loading">
        <USkeleton class="h-20 w-full" />
        <USkeleton class="h-72 w-full" />
      </div>
      <EmptyState v-else-if="totals.kbs === 0" :title="S.home.empty" data-testid="home-empty" />
      <template v-else>
        <!-- 一排大数字：不带卡片，数字本身就是内容 -->
        <div class="grid grid-cols-2 gap-x-8 gap-y-5 md:grid-cols-4" data-testid="home-kpi">
          <div v-for="item in kpis" :key="item.key" :data-testid="`home-kpi-${item.key}`">
            <div class="text-stat font-extrabold tabular-nums text-ink">{{ item.value }}</div>
            <div class="mt-1 text-sub text-ink-2">
              {{ item.label }}<template v-if="item.delta"> · {{ item.delta }}</template>
            </div>
          </div>
        </div>

        <div class="grid gap-4 xl:grid-cols-[minmax(0,3fr)_minmax(0,2fr)]">
          <section
            class="rounded-card border border-line bg-card p-4"
            :class="{ 'xl:col-span-2': !previewKb }"
            data-testid="home-trend"
          >
            <div class="flex-bc mb-3 gap-3">
              <h2 class="m-0 min-w-0 truncate text-card-title font-semibold text-ink">
                {{ S.home.trendTitle }}
              </h2>
              <USegmented
                :value="metric"
                :options="metricOptions"
                size="sm"
                data-testid="home-trend-segmented"
                @change="onMetric"
              />
            </div>
            <div ref="trendEl" class="h-56" data-testid="home-trend-chart" />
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

        <div class="grid gap-4 md:grid-cols-2">
          <section class="rounded-card border border-line bg-card p-4" data-testid="home-ingest">
            <div class="flex-bc mb-3 gap-3">
              <h2 class="m-0 text-card-title font-semibold text-ink">{{ S.home.ingestTitle }}</h2>
              <span class="shrink-0 text-sub text-ink-2 tabular-nums" data-testid="home-ingest-rate">
                {{ S.home.readyRate }} {{ readyRate }}%
              </span>
            </div>
            <div class="flex h-2.5 overflow-hidden rounded-full bg-fill" data-testid="home-ingest-bar">
              <div class="bg-success" :style="{ width: pct(totals.ready) }" />
              <div class="bg-warning" :style="{ width: pct(totals.processing) }" />
              <div class="bg-danger" :style="{ width: pct(totals.failed) }" />
            </div>
            <ul class="mt-3 flex flex-wrap gap-x-6 gap-y-1 text-sub">
              <li class="flex items-center gap-1.5">
                <i class="size-2 rounded-full bg-success" />{{ S.home.ready }}
                <span class="tabular-nums text-ink">{{ fmt(totals.ready) }}</span>
              </li>
              <li class="flex items-center gap-1.5">
                <i class="size-2 rounded-full bg-warning" />{{ S.home.processing }}
                <span class="tabular-nums text-ink">{{ fmt(totals.processing) }}</span>
              </li>
              <li class="flex items-center gap-1.5">
                <i class="size-2 rounded-full bg-danger" />{{ S.home.failed }}
                <span class="tabular-nums text-ink">{{ fmt(totals.failed) }}</span>
              </li>
            </ul>
            <div class="mt-3 border-t border-line pt-3 text-sub text-ink-2">
              {{ S.home.sources }}
              <span class="font-medium tabular-nums text-ink">{{ fmt(totals.sources) }}</span>
            </div>
          </section>

          <section class="rounded-card border border-line bg-card p-4" data-testid="home-governance">
            <h2 class="m-0 mb-3 text-card-title font-semibold text-ink">
              {{ S.home.governanceTitle }}
            </h2>
            <div class="flex flex-wrap items-baseline gap-x-2 gap-y-1">
              <span class="text-stat font-extrabold tabular-nums text-ink" data-testid="home-waiting">
                {{ fmt(waiting) }}
              </span>
              <span class="text-sub text-ink-2">{{ S.home.waiting }}</span>
            </div>
            <ul class="mt-2 flex flex-wrap gap-x-4 gap-y-1 text-sub text-ink-2">
              <li
                v-for="p in waitingParts"
                :key="p.key"
                :data-part="p.key"
                data-testid="home-waiting-part"
              >
                {{ p.label }}
                <span class="tabular-nums text-ink">{{ fmt(p.count) }}</span>
              </li>
            </ul>
            <div class="mt-4 flex flex-wrap items-baseline gap-x-2 gap-y-1 border-t border-line pt-3">
              <span class="text-sub text-ink-2">{{ S.home.decided30 }}</span>
              <span class="text-title font-bold tabular-nums text-ink" data-testid="home-decided">
                {{ fmt(totals.decided_30d) }}
              </span>
              <span class="text-sub text-ink-2">· {{ S.home.automaticOf(fmt(totals.decided_30d_automatic)) }}</span>
            </div>
          </section>
        </div>

        <section
          class="overflow-hidden rounded-card border border-line bg-card"
          data-testid="home-kb-table"
        >
          <div class="flex-bc border-b border-line px-4 py-3">
            <h2 class="m-0 text-card-title font-semibold text-ink">{{ S.home.kbListTitle }}</h2>
          </div>
          <table class="w-full text-body">
            <thead>
              <tr class="text-sub text-ink-2">
                <th :class="TH">{{ S.home.colName }}</th>
                <th v-for="c in COUNT_COLS" :key="c.key" :class="`${TH} text-right`">
                  {{ c.label }}
                </th>
                <th :class="TH">{{ S.home.colUpdated }}</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="k in perKb"
                :key="k.id"
                class="cursor-pointer border-b border-line last:border-0 hover:bg-fill"
                data-testid="home-kb-row"
                :data-kb="k.id"
                @click="openKb(k.id)"
              >
                <td :class="TD">
                  <RouterLink :to="`/kb/${k.id}/graph`" class="font-medium text-ink">
                    {{ k.name }}
                  </RouterLink>
                </td>
                <td
                  v-for="c in COUNT_COLS"
                  :key="c.key"
                  :class="[`${TD} text-right tabular-nums`, k[c.key] === 0 ? 'text-ink-3' : 'text-ink-2']"
                >
                  {{ fmt(k[c.key]) }}
                </td>
                <td :class="`${TD} whitespace-nowrap tabular-nums text-ink-2`">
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
import PageHeader from "@/components/PageHeader/index.vue";
import { EmptyState, USegmented, USkeleton } from "@/components/knowledge/kit";
import { S } from "@/i18n";
import { overview } from "@/api/knowledge/overview";
import type { Overview, OverviewMetric } from "@/api/knowledge/types";
import { localDateTime } from "@/domain/ui";
import { useKbContext } from "@/composables/useKbContext";
import { GraphPreview } from "./graph-preview";
import { useTrendChart, type TrendPoint } from "./trend-chart";

const router = useRouter();
const { kb } = useKbContext();

const TH = "border-b border-line px-4 py-3 text-left font-medium";
const TD = "px-4 py-3";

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

/* ---- 近 30 天新增：三个量级差得多，叠在一张图里小的看不见——一次只画一个指标 ---- */
const metric = ref<OverviewMetric>("entities");
const metricOptions = (["entities", "facts", "documents"] as OverviewMetric[]).map(value => ({
  value,
  label: { documents: S.home.documents, entities: S.home.entities, facts: S.home.facts }[value]
}));
const onMetric = (v: string) => {
  metric.value = v as OverviewMetric;
};
const trendEl = ref<HTMLElement | null>(null);
const points = computed<TrendPoint[]>(() =>
  (q.data.value?.daily ?? []).map(d => ({ day: d.day, count: d[metric.value] }))
);
useTrendChart(trendEl, points);

/* ---- 一排大数字 ---- */
const kpis = computed(() => {
  const w = q.data.value?.last_30d;
  return [
    { key: "kbs", value: fmt(totals.value.kbs), label: S.home.kbs, delta: "" },
    {
      key: "documents",
      value: fmt(totals.value.documents),
      label: S.home.documents,
      delta: S.home.added30(fmt(w?.documents ?? 0))
    },
    {
      key: "entities",
      value: fmt(totals.value.entities),
      label: S.home.entities,
      delta: S.home.added30(fmt(w?.entities ?? 0))
    },
    {
      key: "facts",
      value: fmt(totals.value.facts),
      label: S.home.facts,
      delta: S.home.added30(fmt(w?.facts ?? 0))
    }
  ];
});

/* ---- 文档加工 ---- */
const readyRate = computed(() =>
  totals.value.documents ? Math.round((totals.value.ready / totals.value.documents) * 100) : 100
);
const pct = (n: number) => (totals.value.documents ? `${(n / totals.value.documents) * 100}%` : "0%");

/* ---- 治理：待处理 = 五档之和（审核页同一套口径），为 0 的档不列 ---- */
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
      { key: "pending", label: S.home.pending, count: totals.value.pending },
      { key: "duplicates", label: S.home.duplicates, count: totals.value.duplicates },
      { key: "conflicts", label: S.home.conflicts, count: totals.value.conflicts },
      { key: "violations", label: S.home.violations, count: totals.value.violations },
      { key: "others", label: S.home.others, count: totals.value.others }
    ] as const
  ).filter(p => p.count > 0)
);

/* ---- 各库一览 ---- */
type CountKey = "documents" | "entities" | "facts" | "pending" | "failed";
const COUNT_COLS: { key: CountKey; label: string }[] = [
  { key: "documents", label: S.home.documents },
  { key: "entities", label: S.home.entities },
  { key: "facts", label: S.home.facts },
  { key: "pending", label: S.home.waiting },
  { key: "failed", label: S.home.failed }
];

/* 图谱速览：当前库在总览里有一行、且确实有实体才放 */
const previewKb = computed(
  () => perKb.value.find(k => k.id === kb.value?.id && k.entities > 0) ?? null
);

/* 进图谱走旧的 /graph 接管链（等当前库解析出来再 replace 到 /kb/{id}/graph） */
const openGraph = () => router.push("/graph");
const openKb = (id: string) => router.push(`/kb/${id}/graph`);
</script>
