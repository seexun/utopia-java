/* 首页的「图谱速览」：当前库的一小片图。只读——不能拖、不能缩，它是门面不是工作台，
   要看细节点「打开图谱」进图谱页。
   数据用图谱页同一个总览接口（节点上限 80），布局用图谱页同一套力导（同步跑，不开 worker：
   就几十个节点）。当前库一个实体都没有时整块不出，由调用方按总览里的那一行判断。 */
import { computed, defineComponent, nextTick, onBeforeUnmount, ref, watch } from "vue";
import { useQuery } from "@tanstack/vue-query";
import Graphology from "graphology";
import { circular } from "graphology-layout";
import forceAtlas2 from "graphology-layout-forceatlas2";
import Sigma from "sigma";
import { graphOverview } from "@/api/knowledge/graph";

/** 取多少个节点：图谱页总览接口的节点上限（钳 [10,1000]）。 */
const LIMIT = 80;

function cssVar(name: string): string {
  return getComputedStyle(document.documentElement).getPropertyValue(name).trim();
}

export const GraphPreview = defineComponent({
  name: "GraphPreview",
  props: {
    kbId: { type: String, required: true },
    title: { type: String, required: true },
    openLabel: { type: String, required: true }
  },
  emits: ["open"],
  setup(props, { emit }) {
    const container = ref<HTMLDivElement | null>(null);
    const scene = useQuery({
      queryKey: computed(() => ["graph-overview", props.kbId, LIMIT]),
      queryFn: () => graphOverview(props.kbId, LIMIT)
    });
    let sigma: Sigma | null = null;

    function mount() {
      const el = container.value;
      const data = scene.data.value;
      if (!el || !data || data.nodes.length === 0) return;
      sigma?.kill();
      sigma = null;
      const g = new Graphology({ multi: true });
      for (const n of data.nodes) {
        g.addNode(n.id, {
          label: n.name,
          color: n.color,
          // 像素尺寸（itemSizesReference = screen）：度数高的更大，封顶免得盖住邻居
          size: 5 + Math.min(7, Math.sqrt(n.degree) * 1.6),
          x: Math.random(),
          y: Math.random()
        });
      }
      const edgeColor = cssVar("--color-line-strong");
      for (const e of data.edges) {
        if (g.hasNode(e.source) && g.hasNode(e.target)) {
          g.addEdgeWithKey(e.id, e.source, e.target, { color: edgeColor, size: 1 });
        }
      }
      circular.assign(g, { scale: 300 });
      // 与图谱页的「可读性轮」同一组参数：斥力增强、向心减弱，散开占满画布
      forceAtlas2.assign(g, {
        iterations: 80,
        settings: {
          ...forceAtlas2.inferSettings(g),
          gravity: 0.15,
          scalingRatio: 32,
          outboundAttractionDistribution: true
        }
      });
      sigma = new Sigma(g, el, {
        renderEdgeLabels: false,
        labelSize: 11,
        labelColor: { color: cssVar("--color-ink-2") },
        labelRenderedSizeThreshold: 6,
        itemSizesReference: "screen",
        stagePadding: 20,
        minEdgeThickness: 1,
        enableCameraZooming: false,
        enableCameraPanning: false,
        allowInvalidContainer: true
      });
      // 整张图收进画框，四边留一点
      sigma.getCamera().setState({ x: 0.5, y: 0.5, ratio: 1.15, angle: 0 });
    }

    watch(
      [container, () => scene.data.value],
      async () => {
        await nextTick();
        mount();
      },
      { immediate: true }
    );

    onBeforeUnmount(() => {
      sigma?.kill();
      sigma = null;
    });

    return () => (
      <section class="rounded-card border border-line bg-card p-4" data-testid="home-graph-preview">
        <div class="flex-bc mb-3 gap-3">
          <h2 class="m-0 min-w-0 truncate text-card-title font-semibold text-ink">{props.title}</h2>
          <button
            type="button"
            class="link-inline shrink-0 text-sub"
            data-testid="home-graph-open"
            onClick={() => emit("open")}
          >
            {props.openLabel}
          </button>
        </div>
        <div
          ref={container}
          class="h-60 cursor-pointer"
          data-testid="home-graph-canvas"
          onClick={() => emit("open")}
        />
      </section>
    );
  }
});
