// 首页「近 30 天新增」的柱状图。ECharts 按需引入（写法同 views/monitor/cache）：
// 只带柱图、坐标轴、提示框。颜色从 CSS 变量取，深浅色切换时重画；容器变宽变高时跟着变。
import { nextTick, onBeforeUnmount, watch, type Ref } from "vue";
import { useDark, useResizeObserver } from "@vueuse/core";
import * as echarts from "echarts/core";
import { BarChart } from "echarts/charts";
import { GridComponent, TooltipComponent } from "echarts/components";
import { CanvasRenderer } from "echarts/renderers";

echarts.use([BarChart, GridComponent, TooltipComponent, CanvasRenderer]);

/** 一根柱：哪天、几个。 */
export interface TrendPoint {
  day: string;
  count: number;
}

interface TooltipParam {
  axisValue: string;
  data: number;
}

/** 12345 → 1.2万（中文）… 走浏览器自己的紧凑写法，纵轴刻度不占宽。 */
const compact = (v: number) =>
  new Intl.NumberFormat(undefined, { notation: "compact", maximumFractionDigits: 1 }).format(v);

function cssVar(name: string): string {
  return getComputedStyle(document.documentElement).getPropertyValue(name).trim();
}

/**
 * 在 container 里画一张柱图。points 换了（切指标、数据到）或深浅色换了就重画，卸载时销毁。
 * 根元素在挂载后才在（v-if 的分支里），所以 watch 带 immediate，并在 nextTick 之后取。
 */
export function useTrendChart(container: Ref<HTMLElement | null>, points: Ref<TrendPoint[]>) {
  let chart: echarts.EChartsType | null = null;
  const isDark = useDark();

  function render() {
    const el = container.value;
    if (!el) return;
    chart = chart ?? echarts.init(el);
    const line = cssVar("--color-border");
    const muted = cssVar("--color-ink-3");
    chart.setOption(
      {
        animationDuration: 300,
        grid: { left: 8, right: 8, top: 28, bottom: 4, containLabel: true },
        tooltip: {
          trigger: "axis",
          axisPointer: { type: "shadow" },
          formatter: (raw: unknown) => {
            const ps = raw as TooltipParam[];
            const p = ps[0];
            return `${p.axisValue} · ${p.data.toLocaleString()}`;
          }
        },
        xAxis: {
          type: "category",
          data: points.value.map(p => p.day.slice(5)),
          axisTick: { show: false },
          axisLine: { lineStyle: { color: line } },
          axisLabel: { color: muted, interval: 4 }
        },
        yAxis: {
          type: "value",
          splitLine: { lineStyle: { color: line } },
          axisLabel: { color: muted, formatter: (v: number) => compact(v) }
        },
        series: [
          {
            type: "bar",
            data: points.value.map(p => p.count),
            barMaxWidth: 18,
            itemStyle: { color: cssVar("--color-primary"), borderRadius: [3, 3, 0, 0] }
          }
        ]
      },
      true
    );
  }

  watch(
    points,
    async () => {
      await nextTick();
      render();
    },
    { immediate: true }
  );

  // useDark 的 html.dark 类是 post-flush 才落 DOM：等一拍再取变量，取到的才是新色的
  watch(isDark, async () => {
    await nextTick();
    render();
  });

  useResizeObserver(container, () => chart?.resize());

  onBeforeUnmount(() => {
    chart?.dispose();
    chart = null;
  });
}
