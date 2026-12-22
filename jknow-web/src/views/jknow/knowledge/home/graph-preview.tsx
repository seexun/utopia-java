/* 首页的「图谱速览」：当前库的一小片图，用的是图谱页同一个渲染引擎（sigmaOptions + 胶囊节点：
   类型色实心、白描边、名字写在节点里，标签由引擎的网格筛避让）——门面与点进去的那一页长得像
   同一个引擎画的。只读：不能拖、不能缩，看细节点「打开图谱」进图谱页。
   数据是图谱页同一个总览接口（节点上限 80）；静态布局照本体模式图的参数（circular 起步 + 力导
   600 步——步数不够，图就停在还没舒展开的那一刻）。当前库一个实体都没有时整块不出，由调用方判断。 */
import { computed, defineComponent, nextTick, onBeforeUnmount, ref, watch } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { useDark } from "@vueuse/core";
import Graphology from "graphology";
import { circular } from "graphology-layout";
import forceAtlas2 from "graphology-layout-forceatlas2";
import Sigma from "sigma";
import { EdgeRectangleProgram } from "sigma/rendering";
import EdgeCurveProgram from "@sigma/edge-curve";
import { graphOverview } from "@/api/knowledge/graph";
import {
  NODE_TYPE_SHELL,
  NODE_TYPE_SQUARE,
  refreshWhenFontsReady,
  sigmaOptions,
  withTopLayer
} from "@/domain/pages/graphCanvas";
import {
  EDGE,
  EDGE_DERIVED,
  EDGE_INFERRED,
  STROKE_WHITE,
  TRANSPARENT,
  refreshPalette
} from "@/domain/pages/graphVisuals";
import { CARD, CARD_TITLE } from "./card";

/** 取多少个节点：图谱页总览接口的节点上限（钳 [10,1000]）。 */
const LIMIT = 80;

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
      // 调色板从 CSS 令牌读（ES live binding）：深浅色各是各的值，每次重建前刷新一遍
      refreshPalette();
      sigma?.kill();
      sigma = null;
      const g = new Graphology({ multi: true });
      for (const n of data.nodes) {
        g.addNode(n.id, {
          label: n.name,
          color: n.color,
          shellColor: n.color,
          borderColor: STROKE_WHITE,
          ringColor: TRANSPARENT,
          typeColor: n.color,
          typeLabel: n.type_label ?? "",
          typeKey: n.type_key ?? "",
          type: n.shape === "square" ? NODE_TYPE_SQUARE : NODE_TYPE_SHELL,
          size: 9 + Math.min(9, Math.sqrt(Number(n.degree)) * 1.8)
        });
      }
      for (const e of data.edges) {
        if (!g.hasNode(e.source) || !g.hasNode(e.target)) continue;
        g.addEdgeWithKey(e.id, e.source, e.target, {
          label: "",
          size: 2.5,
          color: e.derived ? EDGE_DERIVED : e.inferred ? EDGE_INFERRED : EDGE,
          type: "line"
        });
      }
      circular.assign(g, { scale: 300 });
      forceAtlas2.assign(g, {
        iterations: 600,
        settings: {
          ...forceAtlas2.inferSettings(g),
          gravity: 0.35,
          scalingRatio: 22,
          outboundAttractionDistribution: true
        }
      });
      sigma = new Sigma(g, el, {
        ...sigmaOptions({
          defaultEdgeType: "line",
          edgeProgramClasses: withTopLayer({ line: EdgeRectangleProgram, curved: EdgeCurveProgram }),
          minEdgeThickness: 2,
          minCameraRatio: 0.5,
          maxCameraRatio: 4,
          // 速览的画框小：格子小一点，留的名字比图谱页多一点
          labelDensity: 1.2
        }),
        stagePadding: 20,
        enableCameraZooming: false,
        enableCameraPanning: false
      });
      // 整张图收进画框，四边留一点
      sigma.getCamera().setState({ x: 0.5, y: 0.5, ratio: 1.1, angle: 0 });
      refreshWhenFontsReady(sigma);
    }

    watch(
      [container, () => scene.data.value],
      async () => {
        await nextTick();
        mount();
      },
      { immediate: true }
    );

    // 深浅色切换：等 html.dark 落 DOM 后重建（调色板要在那之后读）
    const isDark = useDark();
    watch(isDark, async () => {
      await nextTick();
      mount();
    });

    onBeforeUnmount(() => {
      sigma?.kill();
      sigma = null;
    });

    return () => (
      <section class={`${CARD} p-4`} data-testid="home-graph-preview">
        <div class="flex-bc mb-3 gap-3">
          <h2 class={`m-0 min-w-0 truncate ${CARD_TITLE}`}>{props.title}</h2>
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
          class="h-64 cursor-pointer"
          data-testid="home-graph-canvas"
          onClick={() => emit("open")}
        />
      </section>
    );
  }
});
