// 首页的两张 ECharts 图：近 30 天累计（面积折线）与文档加工（环形）。共用一个内核 useEChart：
// 建实例、深浅色切换时重画、随容器缩放、卸载时销毁。按需引入（写法同 views/monitor/cache）。
// 配色照 gvdata 首页的图表：面积从主色渐隐到透明、坐标轴字是灰色小字、分割线极淡。
import { computed, nextTick, onBeforeUnmount, watch, type ComputedRef, type Ref } from "vue";
import { useDark, useResizeObserver } from "@vueuse/core";
import * as echarts from "echarts/core";
import { LineChart, PieChart } from "echarts/charts";
import { GridComponent, TooltipComponent } from "echarts/components";
import { CanvasRenderer } from "echarts/renderers";

echarts.use([LineChart, PieChart, GridComponent, TooltipComponent, CanvasRenderer]);

type Option = echarts.EChartsCoreOption;

/** 曲线上的一个点：哪天、到那天为止累计多少。 */
export interface TrendPoint {
  day: string;
  count: number;
}

/** 环形的一段：几个、什么颜色。 */
export interface RingSlice {
  value: number;
  color: string;
}

/** 读一个 CSS 变量当前的值（图表与图例的颜色都从令牌取，深浅色各自成套）。 */
export function readColor(name: string): string {
  return getComputedStyle(document.documentElement).getPropertyValue(name).trim();
}

/** 主色加透明度：面积图的渐变要用同一个主色的不同透明度。变量值是 #rrggbb。 */
function primaryAlpha(alpha: number): string {
  const hex = readColor("--color-primary");
  const m = /^#([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})$/i.exec(hex);
  if (!m) return `rgb(37 99 235 / ${alpha * 100}%)`;
  const [r, g, b] = [m[1], m[2], m[3]].map(x => parseInt(x, 16));
  return `rgb(${r} ${g} ${b} / ${alpha * 100}%)`;
}

const compact = (v: number) =>
  new Intl.NumberFormat(undefined, { notation: "compact", maximumFractionDigits: 1 }).format(v);

interface TooltipParam {
  axisValue: string;
  data: number;
}

/**
 * 内核：option 变了或深浅色换了就重画。根元素在挂载后才在（v-if 的分支里），
 * 所以 watch 带 immediate，并在 nextTick 之后才去取。
 */
function useEChart(container: Ref<HTMLElement | null>, option: ComputedRef<Option | null>) {
  let chart: echarts.EChartsType | null = null;
  const isDark = useDark();

  function render() {
    const el = container.value;
    const o = option.value;
    if (!el || !o) return;
    chart = chart ?? echarts.init(el);
    chart.setOption(o, true);
  }

  watch(
    option,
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

/** 近 30 天累计：平滑折线 + 从主色渐隐到透明的面积。 */
export function useTrendChart(container: Ref<HTMLElement | null>, points: ComputedRef<TrendPoint[]>) {
  const option = computed<Option | null>(() => {
    if (points.value.length === 0) return null;
    const line = readColor("--color-border");
    const muted = readColor("--color-ink-3");
    return {
      animationDuration: 500,
      grid: { left: 8, right: 20, top: 28, bottom: 4, containLabel: true },
      tooltip: {
        trigger: "axis",
        axisPointer: { type: "line", lineStyle: { color: line } },
        backgroundColor: readColor("--color-card"),
        borderColor: line,
        padding: [6, 10],
        textStyle: { color: readColor("--color-ink"), fontSize: 12 },
        extraCssText: "box-shadow: 0 8px 24px rgb(15 23 42 / 12%); border-radius: 8px;",
        formatter: (raw: unknown) => {
          const p = (raw as TooltipParam[])[0];
          return `${p.axisValue} · ${p.data.toLocaleString()}`;
        }
      },
      xAxis: {
        type: "category",
        boundaryGap: false,
        data: points.value.map(p => p.day.slice(5)),
        axisTick: { show: false },
        axisLine: { lineStyle: { color: line } },
        axisLabel: { color: muted, fontSize: 12, interval: 4 }
      },
      yAxis: {
        type: "value",
        scale: true,
        splitLine: { lineStyle: { color: line, type: "dashed" } },
        axisLabel: { color: muted, fontSize: 12, formatter: (v: number) => compact(v) }
      },
      series: [
        {
          type: "line",
          smooth: 0.25,
          showSymbol: false,
          data: points.value.map(p => p.count),
          lineStyle: { color: readColor("--color-primary"), width: 2 },
          itemStyle: { color: readColor("--color-primary") },
          areaStyle: {
            color: {
              type: "linear",
              x: 0,
              y: 0,
              x2: 0,
              y2: 1,
              colorStops: [
                { offset: 0, color: primaryAlpha(0.28) },
                { offset: 1, color: primaryAlpha(0) }
              ]
            }
          }
        }
      ]
    };
  });
  useEChart(container, option);
}

/** 文档加工的环形：段与段之间留一道卡面色的缝，圆心的字由调用方叠在画布上。 */
export function useIngestRing(container: Ref<HTMLElement | null>, slices: ComputedRef<RingSlice[]>) {
  const option = computed<Option | null>(() =>
    slices.value.length === 0
      ? null
      : {
          animationDuration: 500,
          tooltip: { show: false },
          series: [
            {
              type: "pie",
              radius: ["68%", "92%"],
              center: ["50%", "50%"],
              startAngle: 90,
              silent: true,
              label: { show: false },
              labelLine: { show: false },
              itemStyle: {
                borderColor: readColor("--color-card"),
                borderWidth: 3,
                borderRadius: 6
              },
              data: slices.value
            }
          ]
        }
  );
  useEChart(container, option);
}
