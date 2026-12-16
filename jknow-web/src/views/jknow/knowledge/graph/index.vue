<!-- 图谱页（对照旧仓 pages/Graph.tsx，W1：数据正确 + 静态视觉对齐；W3/任务 9：交互全量）。
     sigma + graphology：胶囊节点/内联标签（drawNodeLabel 规格）、边色映射
     （graphVisuals 的 live 调色板）、平行边扇开、世界坐标网格；
     FA2 worker 布局动画（stabilizing ~2.5s）+ 拖拽钉位（拖哪钉哪）；
     hover 邻居聚焦 + 其余按 focusK 渐变压暗（graphCanvas 状态表）；
     派生边入场时序/呼吸/开关渐变；边悬停并读逆关系说法；
     面板事实行指/钉与画布边双向联动（panelFocus 优先级）；
     播放淡入（时间岛推进时新元素 320ms 渐入）；
     底部时间岛（TimeScrubber）做双时间轴过滤；实体侧栏（EntityPanel）读面。
     WebGL 拾取合成事件打不进（Playwright 实证）：hover 态在 dev 由
     window.__graphHover 句柄驱动，验收走深链 + DOM 可点面 + 人工走查。 -->
<script setup lang="ts">
import { ref, computed, watch, onBeforeUnmount, nextTick } from "vue";
import { useRoute, useRouter, RouterLink } from "vue-router";
import { useQuery } from "@tanstack/vue-query";
import { useResizeObserver } from "@vueuse/core";
import Graphology from "graphology";
import { circular, circlepack } from "graphology-layout";
import forceAtlas2 from "graphology-layout-forceatlas2";
import FA2Layout from "graphology-layout-forceatlas2/worker";
import Sigma from "sigma";
import { EdgeRectangleProgram } from "sigma/rendering";
import EdgeCurveProgram from "@sigma/edge-curve";
import SearchIcon from "~icons/lucide/search";
import OrbitIcon from "~icons/lucide/orbit";
import CircleDashedIcon from "~icons/lucide/circle-dashed";
import GrapeIcon from "~icons/lucide/grape";
import ZoomInIcon from "~icons/lucide/zoom-in";
import ZoomOutIcon from "~icons/lucide/zoom-out";
import Loader2Icon from "~icons/lucide/loader-2";
import Maximize2Icon from "~icons/lucide/maximize-2";
import WaypointsIcon from "~icons/lucide/waypoints";
import RouteIcon from "~icons/lucide/route";
import ChartColumnIcon from "~icons/lucide/chart-column";
import ChevronDownIcon from "~icons/lucide/chevron-down";
import ChevronLeftIcon from "~icons/lucide/chevron-left";
import ChevronRightIcon from "~icons/lucide/chevron-right";
import {
  graphOverview,
  graphNeighborhood,
  graphPath,
  graphCentrality,
  searchEntities,
  type GraphScene
} from "@/api/knowledge/graph";
import { toApiError } from "@/api/knowledge/client";
import { readiness as readinessApi } from "@/api/knowledge/kbs";
import { me as meApi } from "@/api/knowledge/auth";
import type {
  GraphEdge,
  GraphNode,
  CentralityKind
} from "@/api/knowledge/types";
import { S } from "@/i18n";
import { nextStep } from "@/domain/nextStep";
import { highlightSegments } from "@/utils/highlightSegments";
import { zhEdge } from "./predicate-zh";
import { useKbContextHook } from "@/store/knowledge/modules/kb";
import { useKbScope } from "@/composables/useKbScope";
/* 库不存在/无权访问的共用状态页（审查 L6） */
import KbScopeStatus from "@/components/knowledge/kb-scope-status/index.vue";
import useSettingsStore from "@/store/modules/settings";
import {
  EDGE,
  EDGE_CONTEST,
  EDGE_DERIVED,
  EDGE_DERIVED_DIM,
  EDGE_DIM,
  EDGE_FOCUS,
  EDGE_FOCUS_CONTEST,
  EDGE_FOCUS_DERIVED,
  EDGE_INFERRED,
  STROKE_WHITE,
  TRANSPARENT,
  drawWorldGrid,
  refreshPalette,
  lerpColor,
  MUTED_SHELL,
  NODE_CORE_BASE,
  NODE_SHELL_BASE,
  NODE_BORDER_BASE,
  HOVER_MUTE,
  RING_SELECT
} from "@/domain/pages/graphVisuals";
import {
  NODE_TYPE_SHELL,
  NODE_TYPE_SQUARE,
  sigmaOptions,
  withTopLayer,
  drawLast,
  attachDrag,
  selectedNode,
  hoveredNode,
  neighborNode,
  mutedNode,
  softMutedNode,
  dimmedNode,
  deferToHoverLayer,
  refreshWhenFontsReady
} from "@/domain/pages/graphCanvas";
import {
  panelFocus,
  focusRampTarget,
  focusRampStep,
  resolveNodeRole,
  derivedPhase,
  triangleWave,
  mergeAlsoLabels,
  pinnedPosition,
  type XY
} from "@/domain/pages/graphInteraction";
import { layOutParallelEdges, computeActiveAt } from "./parallel-edges";
import { TimeScrubber } from "./time-scrubber";
import { EntityPanel } from "./entity-panel";
import { PathPanel } from "./path-panel";
import { CentralityPanel } from "./centrality-panel";
import {
  ToolButton,
  ToolDivider,
  ToolTower,
  URow,
  CanvasLoading
} from "@/components/knowledge/kit";
defineOptions({ name: "UtopiaGraphPage" });

/* 画多少个节点的可选档位。最大值与后端 GRAPH_NODE_CAP_MAX 对齐 */
const NODE_BUDGETS: number[] = [150, 300, 600, 1000];
/** 邻域最多铺几跳（后端同一个上限） */
const MAX_HOPS = 5;
/** 介数围绕选中实体算时取几跳 */
const SCOPE_HOPS = 3;
const DAY_MS = 24 * 3600 * 1000;
/** 小库（≤100）聚焦态不压暗（走查微调 4）——静态态用它决定常显标签集 */
const SMALL_LIB = 100;
/* ---------- 交互节奏常数（旧仓逐值） ---------- */
/** 播放中新元素的淡入时长 */
const FADE_MS = 320;
/** 聚焦压暗的过渡时长（走查微调 7）：与播放淡入同一量级、略快——它是"对焦" */
const FOCUS_RAMP_MS = 240;
// 呼吸周期。动画不是为了好看，是因为静态的一个色差在几百条边里根本注意不到
const DERIVED_PULSE_MS = 2200;
// 超过这个数就只上色不动画。**写出来而不是悄悄降级**：每帧重算几千条边的颜色，
// 换来的是拖不动图，而那时候用户要的是能拖得动
const DERIVED_ANIMATE_MAX = 400;
// 开关的淡入淡出时长。**比 FADE_MS(320) 略长**：播放淡入是一批边陆续到位，
// 这个是一整批边同时进出，走慢一点才看得清「那批金线是一起退场的」
const DERIVED_TOGGLE_MS = 420;
/* 推出来的边**比事实晚一点进来**，然后整体淡入（旧仓 DERIVE_SETTLE/FADE） */
const DERIVE_SETTLE_MS = 500;
const DERIVE_FADE_MS = 620;

/* 幽灵边（没落地的派生）同一个色相往 EDGE_DIM 混——sigma 的边着色器在预乘混合
   下 alpha 压不暗边，暗度必须编码进 RGB——所以是函数，切主题后重算（旧仓逐字） */
const edgeGhost = () => lerpColor(EDGE_FOCUS_CONTEST, EDGE_DIM, 0.55);
const edgeGhostFocus = () => lerpColor(EDGE_FOCUS_CONTEST, EDGE_DIM, 0.2);

/* ---------- 数据与 URL 双向同步 ---------- */

const route = useRoute();
const router = useRouter();
const kbStore = useKbContextHook();
// KbScope 对等物（每个 kb 页面 setup 调一次）：载详情/记上下文/重组菜单
const scope = useKbScope();
const kbId = scope.kbId;
const kb = computed(() => kbStore.kbDetail ?? scope.kb.value);

const entityParam = computed(() =>
  typeof route.query.entity === "string" ? route.query.entity : ""
);
const selected = ref<string | null>(entityParam.value || null);
const focusEntity = ref<string | null>(
  (typeof route.query.focus === "string" && route.query.focus) ||
    entityParam.value ||
    null
);
/** null = 全时段；数值 = as-of 时刻(ms)。默认 as-of 今天（时态平台默认呈现"现在的世界"） */
const timeT = ref<number | null>((() => {
  if (route.query.at === "all") return null;
  if (typeof route.query.at === "string") {
    const t = Date.parse(route.query.at);
    if (!Number.isNaN(t)) return t;
  }
  return Date.now();
})());
const playing = ref(false);
/** 正在退场的实体。面板不能一取消选中就卸载 */
const exiting = ref<string | null>(null);

/* ---------- 图算法：最短路径 / 中心度 ---------- */

/** 路径模式：画布切到路径视图（只画途经的节点与它们之间的边，路径上的边高亮）。
 *  两端靠点节点或搜索来选；地址栏记 ?path=起点,终点 */
const pathMode = ref(false);
const pathFrom = ref<string | null>(null);
const pathTo = ref<string | null>(null);
{
  const raw = typeof route.query.path === "string" ? route.query.path : "";
  const [a, b] = raw.split(",");
  if (a && b) {
    pathMode.value = true;
    pathFrom.value = a;
    pathTo.value = b;
  }
}
/** 时间轴停在哪个时刻：路径与中心度都按那一刻成立的边算（与画布同一个时间门）。
 *  带上时分秒——只给日期的话后端按当天零点算，今天刚导入的事实全都「还没开始成立」 */
const atParam = computed(() =>
  timeT.value === null ? undefined : new Date(timeT.value).toISOString()
);

// 地址栏 → 画面：这一半是给后退/前进用的
watch(entityParam, v => (selected.value = v || null));

// 画面 → 地址栏（replace 不是 push：点节点是浏览不是导航）。播放中整段跳过
function syncUrl() {
  if (playing.value) return;
  const at =
    timeT.value === null
      ? "all"
      : // 停在「现在」就不写。否则每次打开都在地址栏拖一串今天的日期，
        // 而那本来就是默认值
        Math.abs(timeT.value - Date.now()) < DAY_MS
        ? undefined
        : new Date(timeT.value).toISOString().slice(0, 10);
  const next: Record<string, string> = {};
  if (selected.value) next.entity = selected.value;
  if (focusEntity.value && focusEntity.value !== selected.value)
    next.focus = focusEntity.value;
  if (pathMode.value && pathFrom.value && pathTo.value)
    next.path = `${pathFrom.value},${pathTo.value}`;
  if (at) next.at = at;
  router.replace({ path: `/kb/${kbId.value}/graph`, query: next });
}

function deselect() {
  const cur = selected.value;
  if (!cur) return;
  exiting.value = cur;
  selected.value = null;
  syncUrl();
  window.setTimeout(() => (exiting.value = null), 170);
}

/* ---------- 空状态与统计 ---------- */

const me = useQuery({ queryKey: ["me"], queryFn: meApi });
const readiness = useQuery({
  queryKey: computed(() => ["readiness", kbId.value]),
  queryFn: () => readinessApi(kbId.value),
  enabled: computed(() => !!kbId.value),
  staleTime: 10_000
});
const step = computed(() =>
  nextStep(readiness.data.value, {
    kbId: kbId.value,
    isAdmin: !!me.data.value?.is_admin,
    canUpload: kb.value?.my_role !== "viewer"
  })
);

/** 画多少个。进 queryKey——不进的话调了档位不会重新取数 */
const nodeBudget = ref<number>(NODE_BUDGETS[0]);
/** 邻域铺几跳（1–5）。节点上限跟着 nodeBudget 走 */
const hops = ref(2);
const data = useQuery<GraphScene>({
  queryKey: computed(() => [
    "graph",
    kb.value?.id,
    focusEntity.value,
    nodeBudget.value,
    hops.value
  ]),
  queryFn: () =>
    focusEntity.value
      ? graphNeighborhood(
          kb.value!.id,
          focusEntity.value,
          hops.value,
          nodeBudget.value
        )
      : graphOverview(kb.value!.id, nodeBudget.value),
  enabled: computed(() => !!kb.value)
});

const pathQuery = useQuery({
  queryKey: computed(() => [
    "graphPath",
    kb.value?.id,
    pathFrom.value,
    pathTo.value,
    atParam.value
  ]),
  queryFn: () =>
    graphPath(kb.value!.id, pathFrom.value!, pathTo.value!, atParam.value),
  enabled: computed(
    () =>
      !!kb.value &&
      !!pathFrom.value &&
      !!pathTo.value &&
      pathFrom.value !== pathTo.value
  ),
  // 换一端时旧路径先留着，新的到了再换（否则画布会先跳回总览再跳回来）
  placeholderData: (prev: unknown) => prev as never,
  retry: false
});
const pathError = computed(() =>
  pathQuery.error.value ? toApiError(pathQuery.error.value).message : null
);
/** 画布此刻画的东西：路径模式下有结果就是路径视图，否则是总览 / 邻域 */
const scene = computed<GraphScene | undefined>(() => {
  if (!pathMode.value) return data.data.value;
  const r = pathQuery.data.value;
  return r ? { nodes: r.nodes, edges: r.edges } : data.data.value;
});
/** 路径上的事实：画布上这些边提亮 */
const pathFactIds = computed(() => {
  const ids = new Set<string>();
  if (!pathMode.value) return ids;
  for (const p of pathQuery.data.value?.paths ?? [])
    for (const step of p.steps) for (const f of step.facts) ids.add(f);
  return ids;
});

/** 见过的节点（名字、类型、颜色）：面板里两端与每一跳的名字从这里取 */
const known = ref<Record<string, GraphNode>>({});
function rememberNodes(list: GraphNode[] | undefined) {
  if (!list?.length) return;
  let added = false;
  const next = { ...known.value };
  for (const n of list)
    if (!next[n.id]) {
      next[n.id] = n;
      added = true;
    }
  if (added) known.value = next;
}
watch(scene, s => rememberNodes(s?.nodes), { immediate: true });
const nameOf = (id: string) => known.value[id]?.name ?? id;
const labelOf = (factId: string) => {
  const e = scene.value?.edges.find(x => x.id === factId);
  return e ? zhEdge(e.label ?? "") : "";
};

/** 中心度面板。介数在全图算不动时，围绕选中的实体算（范围切到 focus） */
const centralityOpen = ref(false);
const centralityKind = ref<CentralityKind>("degree");
const centralityScope = ref<"graph" | "focus">("graph");
const centralityFocus = computed(() =>
  centralityKind.value === "betweenness" && centralityScope.value === "focus"
    ? selected.value
    : null
);
const centralityQuery = useQuery({
  queryKey: computed(() => [
    "graphCentrality",
    kb.value?.id,
    centralityKind.value,
    centralityFocus.value,
    atParam.value
  ]),
  queryFn: () =>
    graphCentrality(kb.value!.id, centralityKind.value, {
      focus: centralityFocus.value,
      hops: SCOPE_HOPS,
      at: atParam.value
    }),
  enabled: computed(
    () =>
      !!kb.value &&
      centralityOpen.value &&
      (centralityScope.value === "graph" || !!centralityFocus.value)
  ),
  placeholderData: (prev: unknown) => prev as never,
  retry: false
});
const centralityError = computed(() =>
  centralityQuery.error.value
    ? toApiError(centralityQuery.error.value).message
    : null
);
watch(
  () => centralityQuery.data.value,
  d => rememberNodes(d?.rows.flatMap(r => (r.node ? [r.node] : [])))
);

function openPath() {
  centralityOpen.value = false;
  pathMode.value = true;
  // 已经选中了一个实体：它就是起点。选端点期间不开实体面板——它会盖住画布右半边
  if (selected.value) {
    if (!pathFrom.value) pathFrom.value = selected.value;
    deselect();
  }
}
function closePath() {
  pathMode.value = false;
  pathFrom.value = null;
  pathTo.value = null;
  syncUrl();
}
/** 路径模式下点一个实体：先定起点，再定终点；两头都有了就从头再来 */
function pickPathEnd(node: string) {
  if (!pathFrom.value || pathTo.value) {
    pathFrom.value = node;
    pathTo.value = null;
  } else if (node !== pathFrom.value) {
    pathTo.value = node;
  }
  syncUrl();
}
function clearPathEnd(which: "from" | "to") {
  if (which === "from") pathFrom.value = null;
  else pathTo.value = null;
  syncUrl();
}
function swapPathEnds() {
  [pathFrom.value, pathTo.value] = [pathTo.value, pathFrom.value];
  syncUrl();
}
function clearPath() {
  pathFrom.value = null;
  pathTo.value = null;
  syncUrl();
}
function changeCentralityScope(v: "graph" | "focus") {
  // 围绕选中实体算：没有选中的就不切，选了实体再点
  if (v === "focus" && !selected.value) return;
  centralityScope.value = v;
}
/** 点了排行里的一行：选中它；不在画布上的进它的邻域 */
function pickCentrality(id: string) {
  const row = centralityQuery.data.value?.rows.find(r => r.entity_id === id);
  if (row?.node) rememberNodes([row.node]);
  selected.value = id;
  if (!sigmaRef.value?.getGraph().hasNode(id)) focusEntity.value = id;
  syncUrl();
}

// 全图模式走全库实体搜索；子图模式只在已加载的子图内客户端过滤。
// 路径模式下两端可以是库里任何实体：照样走全库搜索
const inSubgraph = computed(() => !!focusEntity.value);
const localSearch = computed(() => inSubgraph.value && !pathMode.value);
const searchInput = ref("");
const searchQ = ref("");
watch(
  () => searchInput.value,
  v => (searchQ.value = v.trim())
);
const searchLimit = ref(10);
watch(searchQ, () => (searchLimit.value = 10));
const candidates = useQuery({
  queryKey: computed(() => [
    "entitySearch",
    kb.value?.id,
    searchQ.value,
    searchLimit.value
  ]),
  queryFn: () => searchEntities(kb.value!.id, searchQ.value, searchLimit.value),
  enabled: computed(
    () =>
      !!kb.value && searchQ.value.length > 0 && !localSearch.value
  ),
  placeholderData: (prev: unknown) => prev as never
});
const subgraphHits = computed(() => {
  if (!localSearch.value || !searchQ.value || !data.data.value) return [];
  const q = searchQ.value.toLowerCase();
  return data.data.value.nodes
    .filter(
      n =>
        n.name.toLowerCase().includes(q) ||
        n.disambiguator?.toLowerCase().includes(q)
    )
    .slice(0, 10);
});
const searchHits = computed(() =>
  localSearch.value
    ? subgraphHits.value
    : (candidates.data.value?.entities ?? [])
);

/* 实体名按命中词切段（reskin-b4 归一到 highlightSegments）：hit 段渲染成
   <mark>——与检索结果卡 .result-quote mark 同一形态（主色 glow 底+主色深档字，
   蓝=检索/浮搜命中；琥珀 warning 系是 chat 引用预览/docs 查看器的引文定位——
   两色区分是设计意图，见规格 §3），切段语义（长词优先/转义/全命中都标）与
   检索/对话引用/docs 同一份实现。只读 searchQ 做展示切分，不碰上面的过滤 */

/* ---------- 图例（类型显隐） ---------- */

const hiddenTypes = ref(new Set<string>());
const showDerived = ref(true);
/* 边样式点选显隐（国内面板图例即过滤器）：与 hiddenTypes 同构，按建边时
   归档的 kind 藏边；实体行点显隐同款交互（隐藏项 35% 透明+删除线） */
const hiddenEdgeKinds = ref(new Set<string>());
function toggleEdgeKind(kind: string) {
  const next = new Set(hiddenEdgeKinds.value);
  if (next.has(kind)) next.delete(kind);
  else next.add(kind);
  hiddenEdgeKinds.value = next;
}
/* 关系组行数据：五类边线样本 + 计数（计数按数据边归类，回应"24 是什么"——
   总数在底部统计条，组内不再放无上下文的总数徽章）。S 为模块常量、
   切语言整页重载，普通数组不会滞留旧语言 */
const EDGE_KIND_ROWS = [
  { key: "fact", label: S.graph.edgeFact, sample: EDGE, size: 3, warn: false },
  {
    key: "inferred",
    label: S.graph.edgeInferred,
    sample: EDGE_INFERRED,
    size: 3,
    warn: false
  },
  {
    key: "derived",
    label: S.graph.edgeDerived,
    sample: EDGE_DERIVED,
    size: 4,
    warn: false
  },
  {
    key: "contested",
    label: S.graph.edgeContested,
    sample: EDGE_CONTEST,
    size: 4,
    warn: true
  },
  {
    key: "blocked",
    label: S.graph.edgeBlocked,
    sample: edgeGhost(),
    size: 2,
    warn: false
  }
];
const edgeKindCounts = computed(() => {
  const m = new Map<string, number>();
  for (const e of scene.value?.edges ?? []) {
    const k = e.blocked
      ? "blocked"
      : e.contested
        ? "contested"
        : e.derived
          ? "derived"
          : e.inferred
            ? "inferred"
            : "fact";
    m.set(k, (m.get(k) ?? 0) + 1);
  }
  return m;
});
/* 左栏面板（gvdata 同款）：整栏折叠 + 分组折叠（会话内状态，不持久化） */
const panelCollapsed = ref(false);
const entityGroupOpen = ref(true);
const edgeGroupOpen = ref(true);
const viewGroupOpen = ref(true);

const types = computed(() => {
  const map = new Map<
    string,
    { label: string; color: string; shape: string; count: number }
  >();
  for (const n of scene.value?.nodes ?? []) {
    const key = n.type_key ?? "";
    const cur = map.get(key);
    if (cur) cur.count++;
    else
      map.set(key, {
        label: n.type_label ?? S.graph.untyped,
        color: n.color,
        shape: n.shape,
        count: 1
      });
  }
  return [...map.entries()].sort(
    (a, b) => b[1].count - a[1].count || a[1].label.localeCompare(b[1].label)
  );
});
const derivedCount = computed(
  () => (scene.value?.edges ?? []).filter(e => e.derived).length
);
function toggleHidden(key: string) {
  const next = new Set(hiddenTypes.value);
  if (next.has(key)) next.delete(key);
  else next.add(key);
  hiddenTypes.value = next;
  sigmaRef.value?.refresh();
}

/* ---------- 交互态（reducer/事件共读的那一帧） ---------- */

const sigmaRef = ref<Sigma | null>(null);
/** 画布上正被指着的节点（sigma enterNode / 面板 pointEntity） */
const hoverNode = ref<string | null>(null);
/** 画布上正被指着的边：把并进来的逆关系说法亮出来 */
const hoverEdgeId = ref<string | null>(null);
/** 面板指着的那条事实（指针停在事实行上） */
const panelEdge = ref<string | null>(null);
/** 点了一条事实：钉住那条边。记着是在哪个实体的面板里钉的：换了实体就不作数 */
const pin = ref<{ entity: string; fact: string } | null>(null);
const pinnedFact = computed(() =>
  pin.value && pin.value.entity === selected.value ? pin.value.fact : null
);
/** 面板此刻在指哪条边（旧仓 panelFocus：指着优先，钉住次之，指到节点时让开） */
const panelEdgeFocus = computed(() =>
  panelFocus(panelEdge.value, pin.value, hoverNode.value, selected.value)
);
/** 聚焦强度 k（走查微调 7）：进出聚焦用 rAF 渐变，reducer 按 k 插值 dim/boost */
const focusK = ref(0);
/** 播放淡入表：本轮新激活的节点/边 id → 激活时刻（rAF 循环驱动至到位） */
const fadeMap = new Map<string, number>();
/** 推出来的边：演完之前不出现（"开关是显不显示，这个是演到了没有"） */
const derivedRevealed = ref(false);
/** 开关/入场的渐变：{ 起始时刻, 朝哪个方向 }；null = 没有过渡在飞 */
const derivedToggle = ref<{ at: number; on: boolean } | null>(null);
/** 国内风收口（走查 A3）：边标签显示开关——默认隐藏（off），开=全量显示中文
 *  标签。hover/钉住单条边的显示走 edgeChip 浮层，与本开关互斥（开关开着时
 *  浮层不出现，避免重复）。renderEdgeLabels 由它作为唯一事实源驱动 */
const showAllEdgeLabels = ref(false);
/** 相机变动记号：边标签浮层（edgeChip）按它重算视口坐标 */
const camTick = ref(0);

/* 开关是 renderEdgeLabels 的唯一事实源（zoom 联动已移除，国内风收口走查 A3）；
   路径视图里标签恒开 */
watch([showAllEdgeLabels, pathMode], ([v]) => {
  sigmaRef.value?.setSetting("renderEdgeLabels", v || pathMode.value);
});

/* 主题切换时画布整套重上妆（国内风收口走查 A1 暗色档）：refreshPalette 读
   令牌（computed style 随 html.dark 翻转）→ sigma 重画节点/边 → 网格层重铺
   底色与点阵。此前主题切换画布不重绘（pill/边沿用旧主题妆），底色填充会
   把这一点放大成暗色下刺眼的亮灰，故补齐 */
const settingsStore = useSettingsStore();
watch(
  () => settingsStore.isDark,
  () => {
    /* 先等一拍：useDark 的 html.dark 类是 post-flush 才落 DOM，本回调
       （pre-flush）跑在它之前——立刻取令牌会拿到旧主题值（走查实证：
       暗色下画布被画成亮灰）。nextTick 在整条 flush 队列之后，类已落好 */
    nextTick(() => {
      refreshPalette();
      sigmaRef.value?.refresh();
      if (gridRef.value && sigmaRef.value)
        drawWorldGrid(gridRef.value, sigmaRef.value);
    });
  }
);

/* 悬停/钉住那条边的中文标签浮层：开关关闭时在边中点显示（开关开着全量已显，
   浮层退场避免重复）。坐标随相机变动（camTick 在 sigma init 的 updated 钩子里
   自增）重算；钉住（panelEdgeFocus）优先级低于悬停（正在悬停哪条看哪条） */
const edgeChip = computed(() => {
  const sigma = sigmaRef.value;
  if (!sigma || showAllEdgeLabels.value) return null;
  const id = hoverEdgeId.value ?? panelEdgeFocus.value;
  const gg = sigma.getGraph();
  if (!id || !gg.hasEdge(id)) return null;
  const s = gg.source(id);
  const t = gg.target(id);
  if (!gg.hasNode(s) || !gg.hasNode(t)) return null;
  void camTick.value;
  const sx = gg.getNodeAttribute(s, "x") as number;
  const sy = gg.getNodeAttribute(s, "y") as number;
  const tx = gg.getNodeAttribute(t, "x") as number;
  const ty = gg.getNodeAttribute(t, "y") as number;
  const v = sigma.graphToViewport({ x: (sx + tx) / 2, y: (sy + ty) / 2 });
  const raw = String(gg.getEdgeAttribute(id, "label") ?? "");
  return { x: v.x, y: v.y - 16, label: zhEdge(raw) };
});
/** 幽灵边点进来：面板停在「推出来的」那一档、展开那一行（读一次就清） */
const panelIntentHolder: { current: { view: "derived"; open: string } | null } = {
  current: null
};

/* ---------- 时间过滤：计算 T 时刻的活跃边/节点集合 ---------- */

const activeEdges = ref<Set<string> | null>(null);
const activeNodes = ref<Set<string> | null>(null);
const activeCount = ref(0);

function recomputeActive(t: number | null) {
  const d = scene.value;
  if (!d) return;
  if (t === null) {
    activeNodes.value = null;
    activeEdges.value = null;
    activeCount.value = d.edges.length;
  } else {
    const prevNodes = activeNodes.value;
    const prevEdges = activeEdges.value;
    const r = computeActiveAt(d, t);
    // 播放推进时新出现的元素淡入登场；手动拖动保持瞬时切换
    if (playing.value) {
      const now = performance.now();
      for (const id of r.edges ?? [])
        if (prevEdges && !prevEdges.has(id)) fadeMap.set(id, now);
      for (const id of r.nodes ?? [])
        if (prevNodes && !prevNodes.has(id)) fadeMap.set(id, now);
      if (fadeMap.size) kickFade();
    }
    activeNodes.value = r.nodes;
    activeEdges.value = r.edges;
    activeCount.value = r.count;
  }
  sigmaRef.value?.refresh();
}
watch(
  [timeT, scene],
  () => recomputeActive(timeT.value),
  { immediate: true }
);

/* ---------- 动画驱动（rAF 循环；句柄 cancel 后必须清零——否则「已在跑」守卫从此拒诊） ---------- */

let fadeRaf = 0;
let focusRaf = 0;
function kickFade() {
  if (fadeRaf) return;
  const step = () => {
    const now = performance.now();
    for (const [id, start] of fadeMap)
      if (now - start >= FADE_MS) fadeMap.delete(id);
    sigmaRef.value?.refresh();
    fadeRaf = fadeMap.size ? requestAnimationFrame(step) : 0;
  };
  fadeRaf = requestAnimationFrame(step);
}

function kickFocus() {
  if (focusRaf) return; // 已在跑：目标值每帧现读，无需重启
  const step = () => {
    const target = focusRampTarget({
      hovered: hoverNode.value,
      selected: selected.value,
      panelEdge: panelEdge.value
    });
    focusK.value = focusRampStep(focusK.value, target);
    sigmaRef.value?.refresh();
    focusRaf = focusK.value !== target ? requestAnimationFrame(step) : 0;
  };
  focusRaf = requestAnimationFrame(step);
}

// 播放停止：未完成的淡入直接到位
watch(playing, v => {
  if (!v) {
    fadeMap.clear();
    sigmaRef.value?.refresh();
  }
});

/* ---------- 派生边的入场/开关/呼吸 ---------- */

let deriveRaf = 0;
let revealTimer: ReturnType<typeof setTimeout> | null = null;
/** 进页面/手动打开开关之后：事实先落位，推出来的后到，整体淡入 */
function revealDerived() {
  derivedRevealed.value = true;
  // 复用开关那套淡入：方向为"开"，从近背景色亮到常态
  derivedToggle.value = { at: performance.now(), on: true };
  const step = () => {
    const tr = derivedToggle.value;
    const done = !tr || performance.now() - tr.at >= DERIVE_FADE_MS;
    if (done) derivedToggle.value = null;
    sigmaRef.value?.refresh();
    deriveRaf = done ? 0 : requestAnimationFrame(step);
  };
  cancelAnimationFrame(deriveRaf);
  deriveRaf = requestAnimationFrame(step);
}

watch(
  [showDerived, scene, derivedRevealed],
  ([shown], _prev, onCleanup) => {
    if (!shown || !scene.value) {
      if (!shown) derivedRevealed.value = false;
      return;
    }
    if (derivedRevealed.value) return;
    if (revealTimer) clearTimeout(revealTimer);
    revealTimer = setTimeout(revealDerived, DERIVE_SETTLE_MS);
    onCleanup(() => {
      if (revealTimer) clearTimeout(revealTimer);
      revealTimer = null;
    });
  },
  { immediate: true }
);

let derivedRaf = 0;
// 开关切换时走一段渐变，而不是瞬间消失。**判「是不是真的切换了」只能靠上一值**
// ——watch 的依赖里还有 derivedCount，「Run now 推出新边」会改 count 却没碰开关
let prevShowDerived = showDerived.value;
watch([showDerived, derivedCount], ([shown, count]) => {
  const changed = prevShowDerived !== shown;
  prevShowDerived = shown;
  if (!changed) return;
  // 数量太多时不淡：与呼吸同一条线——每帧重算几千条边的颜色换来的是卡顿
  if (count > DERIVED_ANIMATE_MAX) return;
  const now = performance.now();
  const prev = derivedToggle.value;
  // 半途反向（用户连点两下）：从当前进度接着走，而不是从头开始——
  // 否则会看见一次亮度的跳变
  const at =
    prev && prev.on !== shown
      ? now - Math.max(0, DERIVED_TOGGLE_MS - (now - prev.at))
      : now;
  derivedToggle.value = { at, on: shown };
  // **得自己驱动重绘**——关掉时呼吸定时器不转了，没人推 sigma 重画，
  // 淡出就会卡在第一帧。循环自己会终止；取消只该发生在卸载时
  const step = () => {
    const tr = derivedToggle.value;
    const done = !tr || performance.now() - tr.at >= DERIVED_TOGGLE_MS;
    if (done) derivedToggle.value = null;
    sigmaRef.value?.refresh();
    derivedRaf = done ? 0 : requestAnimationFrame(step);
  };
  cancelAnimationFrame(derivedRaf);
  derivedRaf = requestAnimationFrame(step);
});

let pulseTimer: ReturnType<typeof setInterval> | null = null;
// 派生边的呼吸。**只在有派生边、且开着显示、且数量不多时才转**——
// 一个没开推理的库不该为这件事每两秒重画一次（30fps：呼吸是慢动作）
watch([showDerived, derivedCount], ([shown, n]) => {
  if (pulseTimer) {
    clearInterval(pulseTimer);
    pulseTimer = null;
  }
  if (!shown || n === 0 || n > DERIVED_ANIMATE_MAX) return;
  pulseTimer = setInterval(() => sigmaRef.value?.refresh(), 1000 / 30);
});

/* ---------- 画布 ---------- */

const containerRef = ref<HTMLDivElement | null>(null);
const gridRef = ref<HTMLCanvasElement | null>(null);
type LayoutMode = "force" | "circular" | "pack";
const layoutMode = ref<LayoutMode>("force");
const layoutCtlRef = ref<{ apply: (m: LayoutMode) => void } | null>(null);
const stabilizing = ref(false);

onBeforeUnmount(() => {
  // 每一颗可能在飞的定时器/帧都收掉，句柄清零（旧仓「地雷」条注的同一条规矩）
  if (focusRaf) cancelAnimationFrame(focusRaf);
  focusRaf = 0;
  if (fadeRaf) cancelAnimationFrame(fadeRaf);
  fadeRaf = 0;
  if (deriveRaf) cancelAnimationFrame(deriveRaf);
  deriveRaf = 0;
  if (derivedRaf) cancelAnimationFrame(derivedRaf);
  derivedRaf = 0;
  if (pulseTimer) clearInterval(pulseTimer);
  pulseTimer = null;
  if (stabilizeTimer) clearTimeout(stabilizeTimer);
  stabilizeTimer = null;
  if (settleTimer) clearTimeout(settleTimer);
  settleTimer = null;
  if (revealTimer) clearTimeout(revealTimer);
  revealTimer = null;
  fa2Ref?.kill();
  fa2Ref = null;
  sigmaRef.value?.kill();
  sigmaRef.value = null;
});
useResizeObserver(containerRef, () => sigmaRef.value?.refresh());

watch(
  () => [scene.value, containerRef.value] as const,
  async () => {
    await nextTick();
    buildCanvas();
  },
  { immediate: true }
);

/* FA2 worker 句柄与拖拽态——buildCanvas 闭包内直握，这里只留清理口 */
let fa2Ref: InstanceType<typeof FA2Layout> | null = null;
let stabilizeTimer: ReturnType<typeof setTimeout> | null = null;
let settleTimer: ReturnType<typeof setTimeout> | null = null;

function stopStabilizing() {
  if (stabilizeTimer) clearTimeout(stabilizeTimer);
  stabilizeTimer = null;
  fa2Ref?.stop();
  stabilizing.value = false;
}

function buildCanvas() {
  const d = scene.value;
  const container = containerRef.value;
  if (!container || !d) return;
  // 路径视图：画布上只有途经的节点；路径上的事实提亮（reducer 读 onPath）
  const onPath = pathMode.value ? pathFactIds.value : null;
  // 上一轮的机器先停干净（换库/换邻域重建闭包：钉位随之作废）
  stopStabilizing();
  if (settleTimer) clearTimeout(settleTimer);
  settleTimer = null;
  fa2Ref?.kill();
  fa2Ref = null;
  refreshPalette();
  const g = new Graphology({ multi: true });
  for (const n of d.nodes) {
    if (!g.hasNode(n.id)) {
      g.addNode(n.id, {
        label: n.name,
        // 方向 A（规格 §2）：类型色 100% 实心 + 白描边
        color: n.color,
        shellColor: n.color,
        borderColor: STROKE_WHITE,
        ringColor: TRANSPARENT,
        typeColor: n.color,
        typeLabel: n.type_label ?? S.graph.untyped,
        typeKey: n.type_key ?? "",
        type: n.shape === "square" ? NODE_TYPE_SQUARE : NODE_TYPE_SHELL,
        size: 9 + Math.min(9, Math.sqrt(Number(n.degree)) * 1.8)
      });
    }
  }
  /* 标签分级常显（规格 graph-capsule-nodes.md）：小图全部常显；大图取度数前 25 */
  const smallLib = d.nodes.length <= SMALL_LIB;
  const pinned = new Set(
    smallLib
      ? d.nodes.map(n => n.id)
      : [...d.nodes]
          .sort((a, b) => Number(b.degree) - Number(a.degree))
          .slice(0, 25)
          .map(n => n.id)
  );
  const placed = layOutParallelEdges(
    d.edges.filter(e => g.hasNode(e.source) && g.hasNode(e.target))
  );
  for (const { edge: e, curvature, alsoLabels } of placed.edges) {
    g.addEdgeWithKey(e.id, e.source, e.target, {
      // 国内风收口（走查 A3）：谓词键/逆说法中文化（未知键 fallback 原文）
      label: (e.contested ? "⚠ " : "") + zhEdge(e.label ?? ""),
      alsoLabels: alsoLabels?.map(zhEdge),
      // 方向 A（规格 §3）：普通/推断 2.5、禁用 1.5、派生/争议 3
      size: e.blocked ? 1.5 : e.derived || e.contested ? 3 : 2.5,
      color: e.blocked
        ? edgeGhost()
        : e.contested
          ? EDGE_CONTEST
          : e.derived
            ? EDGE_DERIVED
            : e.inferred
              ? EDGE_INFERRED
              : EDGE,
      contested: e.contested,
      blocked: e.blocked,
      /* 边样式点选显隐（国内面板图例即过滤器）：建边时归类存档，
         edgeReducer 与邻接缓存按此藏边 */
      kind: e.blocked
        ? "blocked"
        : e.contested
          ? "contested"
          : e.derived
            ? "derived"
            : e.inferred
              ? "inferred"
              : "fact",
      type: curvature === 0 ? "line" : "curved",
      curvature,
      derived: e.derived,
      /* 只在路径视图里设：有这个属性 = 画布是路径视图；true = 这条边在最短路径上 */
      onPath: onPath ? onPath.has(e.id) : undefined
    });
  }

  // 布局：先静态铺开，再用 worker 动画稳定 ~2.5s（Semantica 式 stabilizing）
  // 拖拽状态先于 fa2 声明：outputReducer 闭包引用它们
  let dragged: string | null = null;
  let dragPos: XY | null = null;
  /* 用户摆放位（走查微调 5「拖哪钉哪」）：拖过的节点松手后钉在松手位，
     FA2 稳定窗口内连边的弹簧不再把它弹回去——机器摆的听机器，用户摆的
     永远听用户的；只有切布局（apply 里 clear）或换库（重建闭包）才重置 */
  const userPlaced = new Map<string, XY>();
  let fa2Settings: ReturnType<typeof forceAtlas2.inferSettings> | null = null;
  if (g.order > 0 && onPath) {
    // 路径视图：按途经顺序排成一个圈，不开力导——就那么几个节点，力导把它们推到画布四角
    circular.assign(g, { scale: 300 });
  } else if (g.order > 0) {
    circular.assign(g, { scale: 300 });
    /* 可读性轮（规格 §2）：斥力增强 + 向心减弱 = 散开占满画布 */
    const settings = {
      ...forceAtlas2.inferSettings(g),
      gravity: 0.15,
      scalingRatio: 32,
      outboundAttractionDistribution: true
    };
    fa2Settings = settings;
    forceAtlas2.assign(g, { iterations: 60, settings });
    fa2Ref = new FA2Layout(g, {
      settings,
      // 关键：回写时把被拖节点钉回光标（不闪）；松手后从钉光标换到钉松手位
      outputReducer: (node, attr) => {
        const pos = pinnedPosition(node, dragged, dragPos, userPlaced);
        if (pos) {
          attr.x = pos.x;
          attr.y = pos.y;
        }
        return attr;
      }
    });
    fa2Ref.start();
    stabilizing.value = true;
    stabilizeTimer = setTimeout(() => {
      fa2Ref?.stop();
      stabilizing.value = false;
    }, 2500);
  }
  // 数据重建后布局回到 force（世界重新长出来）；路径视图本来就是环形
  layoutMode.value = onPath ? "circular" : "force";

  // 任意布局结果统一缩放到 FA2 同量级世界（±target），相机 reset 观感一致
  const rescaleWorld = (target = 300) => {
    let minX = Infinity,
      maxX = -Infinity,
      minY = Infinity,
      maxY = -Infinity;
    g.forEachNode((_n, a) => {
      minX = Math.min(minX, a.x as number);
      maxX = Math.max(maxX, a.x as number);
      minY = Math.min(minY, a.y as number);
      maxY = Math.max(maxY, a.y as number);
    });
    const span = Math.max(maxX - minX, maxY - minY) || 1;
    const k = (target * 2) / span;
    const cx = (minX + maxX) / 2;
    const cy = (minY + maxY) / 2;
    g.updateEachNodeAttributes((_n, a) => ({
      ...a,
      x: (a.x - cx) * k,
      y: (a.y - cy) * k
    }));
  };

  // 布局切换控制（挂到 ref 供组件层按钮调用；闭包内直握 g / fa2）
  layoutCtlRef.value = {
    apply: mode => {
      if (g.order === 0) return;
      // 用户主动要求重新布局 = 放弃手工摆放：钉位全部解除（走查微调 5）
      userPlaced.clear();
      stopStabilizing();
      if (mode === "force") {
        forceAtlas2.assign(g, {
          iterations: 60,
          settings: fa2Settings ?? undefined
        });
        fa2Ref?.start();
        stabilizing.value = true;
        stabilizeTimer = setTimeout(() => {
          fa2Ref?.stop();
          stabilizing.value = false;
        }, 2500);
      } else if (mode === "circular") {
        circular.assign(g, { scale: 300 });
      } else {
        // 按实体类型聚簇：同类型挤进同一个圆
        circlepack.assign(g, { hierarchyAttributes: ["typeKey"] });
        rescaleWorld(300);
      }
      sigma.setCustomBBox(null);
      sigma.refresh();
      sigma.getCamera().animatedReset({ duration: 300 });
    }
  };

  /* **此刻还连着吗**：areNeighbors 只问图上有没有这条边，不问时间轴停的这一刻
     它还成不成立；两边不一致，画出来就是「节点亮着、线却没有」。按焦点缓存
     （旧仓 liveNbr 同思路）：键带 activeEdges 身份 + showDerived + 边数兜底 */
  const liveNbr = {
    focus: "",
    edges: null as Set<string> | null,
    derived: true,
    kinds: null as Set<string> | null,
    size: -1,
    set: new Set<string>()
  };
  const isLiveNeighbor = (focus: string, node: string) => {
    const ae = activeEdges.value;
    if (
      liveNbr.focus !== focus ||
      liveNbr.edges !== ae ||
      liveNbr.derived !== showDerived.value ||
      liveNbr.kinds !== hiddenEdgeKinds.value ||
      liveNbr.size !== g.size
    ) {
      const set = new Set<string>();
      g.forEachEdge(focus, (e, attrs, src, tgt) => {
        if (ae && !ae.has(e)) return;
        if (!showDerived.value && attrs.derived === true) return;
        /* 被点选藏掉的边类同样不算"还连着"——与画布隐身保持一致 */
        if (hiddenEdgeKinds.value.has(attrs.kind as string)) return;
        set.add(src === focus ? tgt : src);
      });
      liveNbr.focus = focus;
      liveNbr.edges = ae;
      liveNbr.derived = showDerived.value;
      liveNbr.kinds = hiddenEdgeKinds.value;
      liveNbr.size = g.size;
      liveNbr.set = set;
    }
    return liveNbr.set.has(node);
  };

  sigmaRef.value?.kill();
  refreshPalette();
  const sigma = new Sigma(g, container, {
    ...sigmaOptions({
      defaultEdgeType: "line",
      edgeProgramClasses: withTopLayer({
        line: EdgeRectangleProgram,
        curved: EdgeCurveProgram
      }),
      // 边上写的是谓词（已中文化）：**默认隐藏**（国内风收口走查 A3）——
      // 显示由 showAllEdgeLabels 开关作唯一事实源；hover/钉住单边走 edgeChip 浮层。
      // 路径视图例外：路径就那么几条边，谓词是这条视图要说的东西
      renderEdgeLabels: showAllEdgeLabels.value || onPath !== null,
      minEdgeThickness: 2,
      // 上千个节点，得缩得比本体页更远才看得见全貌
      minCameraRatio: 0.04,
      maxCameraRatio: 8
    }),
    nodeReducer: (node, attrs) => {
      const res = { ...attrs };
      const base = attrs.size as number;
      if (hiddenTypes.value.has(attrs.typeKey as string)) {
        res.hidden = true;
        return res;
      }
      const sel =
        selected.value && g.hasNode(selected.value) ? selected.value : null;
      const hov =
        hoverNode.value && g.hasNode(hoverNode.value) ? hoverNode.value : null;
      const pe =
        panelEdgeFocus.value && g.hasEdge(panelEdgeFocus.value)
          ? panelEdgeFocus.value
          : null;
      const role = resolveNodeRole(
        {
          selected: sel,
          hovered: hov,
          panelEdge: pe,
          panelEdgeActive: !!pe,
          activeNodes: activeNodes.value,
          smallLib
        },
        node,
        {
          isPanelEndpoint: !!pe && g.extremities(pe).includes(node),
          isSelNeighbor: !!sel && isLiveNeighbor(sel, node),
          isHoverNeighbor: !!hov && isLiveNeighbor(hov, node)
        }
      );
      const k = focusK.value;
      switch (role) {
        case "selected": {
          selectedNode(res, attrs, base);
          // 选中的这一个同时被指着：名字改由高亮层画，标签层让开
          return hov === node ? deferToHoverLayer(res) : res;
        }
        case "panelEndpoint":
          // 端点按「指到」画：先回到 ×0.8 静止基准
          res.size = (res.size as number) * 0.8;
          return hoveredNode(res);
        case "hovered":
          // 悬停不放大（微调 1）：早退在默认 ×0.8 缩放之前，同一基准
          res.size = (res.size as number) * 0.8;
          return hoveredNode(res);
        case "dimmed":
          return dimmedNode(res, attrs, k);
        case "softMuted":
          return softMutedNode(res, attrs, base);
        case "muted":
          return mutedNode(res, base);
        case "neighbor":
          // 不提前 return：时间滤门已并入角色判定，这里落到尾部播淡入
          neighborNode(res, base, 0.76, k);
          if (smallLib) res.forceLabel = true;
          break;
        default: {
          // default ×0.8——节点提档到 9–18（规格 §2）后默认态跟着提一档
          res.size = base * 0.8;
          // 标签分级常显（规格 §2.3）：top-25 的名字不随缩放阈值藏
          if (pinned.has(node)) {
            res.forceLabel = true;
            // 胶囊高 26 → 命中区提到半高 13，胶囊可点即命中（规格 §2）
            res.size = Math.max(res.size as number, 13);
          }
        }
      }
      // 播放淡入：从 muted 形态渐变到本帧算出的正常形态
      const fs = fadeMap.get(node);
      if (fs !== undefined) {
        const t = Math.min(1, (performance.now() - fs) / FADE_MS);
        res.size = (res.size as number) * (0.55 + 0.45 * t);
        res.color = lerpColor(
          MUTED_SHELL,
          String(res.color ?? NODE_CORE_BASE),
          t
        );
        res.shellColor = lerpColor(
          MUTED_SHELL,
          String(res.shellColor ?? NODE_SHELL_BASE),
          t
        );
        res.borderColor = lerpColor(
          "rgba(0,0,0,0)",
          String(res.borderColor ?? NODE_BORDER_BASE),
          t
        );
        if (t < 0.7) res.label = "";
      }
      return res;
    },
    edgeReducer: (edge, attrs) => {
      const res = { ...attrs };
      const s = g.source(edge);
      const t = g.target(edge);
      // 近距离写字的 zoom 联动已移除（国内风收口走查 A3）：renderEdgeLabels
      // 由 showAllEdgeLabels 开关作唯一事实源；hover/钉住单边显示走 edgeChip 浮层
      /* 并进这条边的逆关系说法，接在本名后面（`PART OF ⁻¹ CONTAINS`）。
         两个触发点：鼠标压在这条边上，或压在它两端任一个节点上——
         后者才是实际用得上的那个（边只有一像素宽，精确悬停很难命中） */
      const also = attrs.alsoLabels as string[] | undefined;
      if (also && also.length > 0) {
        const hov = hoverNode.value;
        const sel =
          selected.value && g.hasNode(selected.value) ? selected.value : null;
        const focused =
          edge === hoverEdgeId.value ||
          hov === s ||
          hov === t ||
          sel === s ||
          sel === t;
        if (focused) {
          const merged = mergeAlsoLabels(attrs.label, also);
          if (merged) res.label = merged;
        }
      }
      const sk = g.getNodeAttribute(s, "typeKey") as string;
      const tk = g.getNodeAttribute(t, "typeKey") as string;
      if (hiddenTypes.value.has(sk) || hiddenTypes.value.has(tk)) {
        res.hidden = true;
        return res;
      }
      /* 边样式点选：藏掉的类直接隐身（置于派生呼吸动画之前——藏起来的
         边不必再算后面那些提亮/压暗，与上方端点隐藏同一收口） */
      if (hiddenEdgeKinds.value.has(attrs.kind as string)) {
        res.hidden = true;
        return res;
      }
      // 推出来的边：先看藏不藏/渐变到哪一档，再决定呼吸色。
      // **放在最前面**——藏起来的边不必再算后面那些提亮/压暗
      const isDerived = attrs.derived === true;
      if (isDerived) {
        const phase = derivedPhase({
          revealed: derivedRevealed.value,
          showDerived: showDerived.value,
          toggle: derivedToggle.value,
          now: performance.now(),
          toggleMs: DERIVED_TOGGLE_MS
        });
        if (phase.kind === "concealed" || phase.kind === "hidden") {
          res.hidden = true;
          return res;
        }
        if (phase.kind === "fade" && !phase.on) {
          /* 由它此刻本来的样子渐灭到近背景色。起点不能一律写死成满亮的金：
             一条本来被压成暗色的无关派生边会先跳回满亮再淡出——那一跳就是
             "关派生时无关的边闪一下" */
          const selNow =
            selected.value && g.hasNode(selected.value) ? selected.value : null;
          const focused = selNow ?? hoverNode.value;
          const ghost = attrs.blocked === true;
          const from = !focused
            ? ghost
              ? edgeGhost()
              : EDGE_DERIVED
            : s === focused || t === focused
              ? ghost
                ? edgeGhostFocus()
                : EDGE_FOCUS_DERIVED
              : EDGE_DIM;
          res.color = lerpColor(from, EDGE_DIM, phase.k);
          res.label = "";
          return res;
        }
        // 幽灵边不呼吸：它不是知识，是一条没走通的路
        const pulse =
          attrs.blocked === true
            ? edgeGhost()
            : lerpColor(
                EDGE_DERIVED_DIM,
                EDGE_DERIVED,
                triangleWave(performance.now(), DERIVED_PULSE_MS)
              );
        // 打开中：从近背景色亮起来，接上呼吸
        res.color =
          phase.kind === "fade" ? lerpColor(EDGE_DIM, pulse, phase.k) : pulse;
      }
      /* 提亮：聚焦强度 k 渐变——进出聚焦的那一帧不再全图换色 */
      const boost = () => {
        const k = focusK.value;
        const to =
          attrs.blocked === true
            ? edgeGhostFocus()
            : attrs.contested === true
              ? EDGE_FOCUS_CONTEST
              : isDerived
                ? EDGE_FOCUS_DERIVED
                : EDGE_FOCUS;
        res.color = lerpColor(String(res.color), to, k);
        res.size = Math.max((attrs.size as number) * (1 + 0.42 * k), 1.85);
        res.zIndex = 5;
        // 换到最后画的那批（见 edgeProgramClasses）：光有 zIndex 压不住别的程序
        res.type = drawLast(String(res.type ?? "line"));
      };
      /* **时间轴停在某一刻时，这条边此刻存不存在**。悬停的两条分支都会提前
         return，绕过下面那道时间过滤——不带上它的话，一 hover，所有"还没长
         出来"的边会从近背景色跳到常态色的 45%，看起来是被点亮了 */
      const liveNow = !activeEdges.value || activeEdges.value.has(edge);
      /* 路径视图：最短路径上的边提亮写字，其余的（途经节点之间没走的那几条）退成背景色 */
      if (attrs.onPath !== undefined) {
        if (attrs.onPath === true && liveNow) {
          res.color = EDGE_FOCUS;
          res.size = Math.max((attrs.size as number) * 1.6, 3);
          res.zIndex = 5;
          res.type = drawLast(String(res.type ?? "line"));
          res.forceLabel = true;
          return res;
        }
        res.color = EDGE_DIM;
        res.label = "";
        res.type = attrs.type as string;
        return res;
      }
      /* **面板指着的那一条压过一切**：选中一个实体时，连着它的边本来就全亮，
         指着的那条得比它们更亮、写字；同一实体的其余边退回一半 */
      const pe =
        panelEdgeFocus.value && g.hasEdge(panelEdgeFocus.value)
          ? panelEdgeFocus.value
          : null;
      if (pe) {
        if (edge === pe) {
          boost();
          // 钉住那一条的 ×2.4 也随 k 渐变（微调 7；k=1 时与原值一致）
          res.size = Math.max(
            (attrs.size as number) * (1 + 1.4 * focusK.value),
            2.8
          );
          res.forceLabel = true;
          return res;
        }
        const from = liveNow ? String(res.color) : EDGE_DIM;
        res.color = lerpColor(from, EDGE_DIM, HOVER_MUTE * focusK.value);
        res.size = (attrs.size as number) * (1 - 0.4 * focusK.value);
        res.label = "";
        return res;
      }
      const hov =
        hoverNode.value && g.hasNode(hoverNode.value) ? hoverNode.value : null;
      const sel =
        selected.value && g.hasNode(selected.value) ? selected.value : null;
      if (hov && (s === hov || t === hov) && liveNow) {
        boost();
      } else if (hov && !sel) {
        // 悬停时其余的边也退下去，但**只退一半**（HOVER_MUTE）。粗细不动、
        // 只降亮度（走查微调 8）：悬停是轻量动作，变细是点选的待遇
        const from = liveNow ? String(res.color) : EDGE_DIM;
        res.color = lerpColor(from, EDGE_DIM, HOVER_MUTE * focusK.value);
        res.label = "";
        return res;
      } else if (sel) {
        if (s === sel || t === sel) {
          boost();
        } else {
          // 压暗程度随聚焦强度 k 渐变（微调 7）：k=0 时保持常态色
          res.color = lerpColor(String(res.color), EDGE_DIM, focusK.value);
          res.size = (attrs.size as number) * (1 - 0.4 * focusK.value);
          res.label = "";
          return res;
        }
      }
      if (activeEdges.value && !activeEdges.value.has(edge)) {
        res.color = EDGE_DIM;
        /* **压暗了就退出最上层那批**（见 boost()）。这一档在 boost() 之后：
           一条挨着选中项、但此刻时间轴上还不存在的边，颜色已被压回背景色，
           却还留着置顶程序——那就成了画在所有高亮边之上的暗线 */
        res.type = attrs.type as string;
        res.label = "";
        return res;
      }
      // 播放淡入：边从近背景色渐亮到常规色
      const fs = fadeMap.get(edge);
      if (fs !== undefined) {
        const t = Math.min(1, (performance.now() - fs) / FADE_MS);
        res.color = lerpColor(EDGE_DIM, String(res.color), t);
        if (t < 0.8) res.label = "";
      }
      return res;
    }
  });

  /* ---------- 事件（旧仓交互清单逐项） ---------- */
  sigma.on("clickNode", ({ node }) => {
    // 路径模式：点一下是在选端点，不开实体面板（面板会盖住画布右半边）
    if (pathMode.value) {
      pickPathEnd(node);
      if (selected.value) deselect();
      return;
    }
    selected.value = node;
    syncUrl();
  });
  // 幽灵边点一下：打开它主语的面板，停在「推出来的」那一档、展开那一行（0017 §3）
  sigma.on("clickEdge", ({ edge }) => {
    if (g.getEdgeAttribute(edge, "blocked") !== true) return;
    panelIntentHolder.current = { view: "derived", open: edge };
    selected.value = g.source(edge);
    syncUrl();
  });
  sigma.on("doubleClickNode", ({ node, event }) => {
    event.preventSigmaDefault();
    // 进某个实体的邻域：路径视图让开
    if (pathMode.value) closePath();
    focusEntity.value = node;
    selected.value = node;
    syncUrl();
  });
  sigma.on("clickStage", () => {
    if (!selected.value) return;
    deselect();
  });
  sigma.on("enterNode", ({ node }) => {
    hoverNode.value = node;
    kickFocus();
    sigma.refresh();
  });
  sigma.on("leaveNode", () => {
    hoverNode.value = null;
    kickFocus();
    sigma.refresh();
  });
  // 悬停一条边，把并进来的说法亮出来（reducer 的 also 段读 hoverEdgeId）
  sigma.on("enterEdge", ({ edge }) => {
    hoverEdgeId.value = edge;
    sigma.refresh();
  });
  sigma.on("leaveEdge", () => {
    hoverEdgeId.value = null;
    sigma.refresh();
  });

  /* 国内风收口（走查 A3）：zoom 驱动的边标签联动移除——renderEdgeLabels 由
     showAllEdgeLabels 开关（卡头行2 弹层内）作唯一事实源；hover/钉住单边
     显示走 edgeChipView 浮层（相机变动时 camTick 触发重算） */
  sigma.getCamera().on("updated", () => {
    camTick.value++;
  });
  // 世界坐标网格：相机变动/容器尺寸变动时重绘
  const renderGrid = () => {
    if (gridRef.value) drawWorldGrid(gridRef.value, sigma);
  };
  sigma.getCamera().on("updated", renderGrid);
  sigma.on("resize", renderGrid);
  renderGrid();

  // 节点拖拽 + 活的力导反馈。按下只记候选：视口位移 >4px 才升格为拖拽
  //（attachDrag 的阈值/包围盒冻结那一套）；被拖节点由 fa2 的 outputReducer
  // 钉在光标上，松手钉到松手位（userPlaced）再稳定 ~1.2s 停机
  attachDrag(sigma, {
    onStart: node => {
      dragged = node;
      if (settleTimer) clearTimeout(settleTimer);
      // 静态布局（circular/pack）下拖拽不唤醒力模拟——否则一碰就散架
      if (layoutMode.value === "force" && fa2Ref && !fa2Ref.isRunning())
        fa2Ref.start();
    },
    onMove: (_node, pos) => {
      dragPos = pos;
    },
    onEnd: node => {
      /* 拖哪钉哪（走查微调 5）：松手位记进 userPlaced——此刻图属性里就是
         松手位（拖拽的每一步都写进了图），outputReducer 从钉光标无缝换到
         钉这里，FA2 剩下的模拟里它不再被弹回 */
      userPlaced.set(node, {
        x: g.getNodeAttribute(node, "x") as number,
        y: g.getNodeAttribute(node, "y") as number
      });
      dragged = null;
      dragPos = null;
      settleTimer = setTimeout(() => fa2Ref?.stop(), 1200);
    }
  });

  sigmaRef.value = sigma;
  refreshWhenFontsReady(sigma);
  if (onPath) {
    // 路径就几个节点，排满画框会贴到四边的面板底下：退一步看
    sigma.getCamera().setState({ x: 0.5, y: 0.5, ratio: 1.35 });
  }
  if (import.meta.env.DEV) {
    // 调试句柄（仅 dev）：无头环境检查 reducer 输出 / 驱动 hover 态截图
    (window as unknown as Record<string, unknown>).__g = g;
    (window as unknown as Record<string, unknown>).__sigma = sigma;
    (window as unknown as Record<string, unknown>).__graphHover = (
      id: string | null
    ) => {
      hoverNode.value = id && g.hasNode(id) ? id : null;
      kickFocus();
      sigma.refresh();
    };
  }
  recomputeActive(timeT.value);
}

/* ---------- 面板 ↔ 画布联动 ---------- */

/** 面板指着一条事实：画布上那条边亮起来。不在画布上的（时间轴滤掉、邻域外）
 *  什么也不亮，**不拿同一对节点之间的另一条边顶替** */
function pointFact(factId: string | null) {
  const sigma = sigmaRef.value;
  if (!sigma) return;
  const next = factId && sigma.getGraph().hasEdge(factId) ? factId : null;
  if (panelEdge.value === next) return;
  panelEdge.value = next;
  kickFocus();
  sigma.refresh();
}

/** 面板指着一个实体（宾语那个词）：画布上它按「指到」画 */
function pointEntity(entityId: string | null) {
  const sigma = sigmaRef.value;
  if (!sigma) return;
  hoverNode.value =
    entityId && sigma.getGraph().hasNode(entityId) ? entityId : null;
  kickFocus();
  sigma.refresh();
}

/** 点了一条事实：钉住那条边，镜头移到两端之间、缩到两端都在画面里。
 *  边不在画布上就退回去跳到宾语——至少把人带到它连着的那个东西 */
function focusFact(factId: string, otherId: string | null) {
  const sigma = sigmaRef.value;
  const g = sigma?.getGraph();
  const entity = selected.value;
  if (!sigma || !g || !entity || !g.hasEdge(factId)) {
    if (otherId) {
      focusEntity.value = otherId;
      selected.value = otherId;
      syncUrl();
    }
    return;
  }
  // 再点一次同一行：放开
  const current = pin.value;
  if (current && current.entity === entity && current.fact === factId) {
    pin.value = null;
    kickFocus();
    sigma.refresh();
    return;
  }
  pin.value = { entity, fact: factId };
  kickFocus();
  const [s, t] = g.extremities(factId);
  const a = sigma.getNodeDisplayData(s);
  const b = sigma.getNodeDisplayData(t);
  if (a && b) {
    // 相机坐标与节点显示坐标同在归一化的画框里：两端相距 span，1.3 倍留边距。
    // 上限 0.6 是为了越过「放大到 0.7 以下才写边标签」那道线
    const span = Math.hypot(a.x - b.x, a.y - b.y);
    sigma.getCamera().animate(
      {
        x: (a.x + b.x) / 2,
        y: (a.y + b.y) / 2,
        ratio: Math.min(0.6, Math.max(0.12, span * 1.3))
      },
      { duration: 400 }
    );
  }
  sigma.refresh();
}

// 选中一换：面板指着的那条边作数（它是上一个面板指的），聚焦渐变跟进
watch(selected, () => {
  panelEdge.value = null;
  kickFocus();
  sigmaRef.value?.refresh();
});

/* ---------- 顶栏统计 ---------- */

/* 画布此刻画的东西的规模。路径视图下就是途经的那几个节点 */
const empty = computed(
  () =>
    !pathMode.value &&
    data.isSuccess.value &&
    (data.data.value?.nodes.length ?? 0) === 0
);
const nodeCount = computed(() => scene.value?.nodes.length ?? 0);
const edgeCount = computed(() => scene.value?.edges.length ?? 0);
const totalNodes = computed(
  () => scene.value?.total_nodes ?? nodeCount.value
);
const totalEdges = computed(
  () => scene.value?.total_edges ?? edgeCount.value
);
const capped = computed(() => totalNodes.value > nodeCount.value);
const statsText = computed(() => {
  if (data.isPending.value) return null;
  if (capped.value)
    return S.graph.statsCapped(
      nodeCount.value,
      totalNodes.value,
      edgeCount.value,
      totalEdges.value,
      timeT.value === null ? null : activeCount.value
    );
  return S.graph.stats(
    nodeCount.value,
    edgeCount.value,
    timeT.value === null ? null : activeCount.value
  );
});
</script>

<template>
  <kb-scope-status
    v-if="scope.noAccess.value"
    :status="scope.noAccess.value.status"
  />
  <div v-else class="knowledge-page flex h-full gap-[15px]">
    <!-- 工作区左右两栏 + 左栏 gvdata 同款面板语言（2026-11-26 用户拍板）：
         面板头(border-b) → 灰底搜索 → 竖条分组（实体/关系）→ 沉底统计条(border-t)；
         贴缘折叠小胶囊（left-pane-toggle 同款，收起后栏宽 16px、画布吃满）。
         控件语义零变化（点击显隐/搜索/档位原样），边图例回归规格本意常显不藏弹层 -->
    <div
      class="relative flex-none transition-[width] duration-200 ease-out"
      :class="panelCollapsed ? 'w-4' : 'w-[280px]'"
    >
      <div
        class="card flex h-full flex-col overflow-hidden"
        :class="panelCollapsed ? 'pointer-events-none opacity-0' : ''"
      >
        <!-- 面板头：标题（prop-pane__header 同款 border-b）。库名 chip 已撤——
             左下角库切换器常驻显示当前库名，页头再说一遍是重复（用户走查） -->
        <div
          class="flex flex-wrap items-center gap-2 border-b border-line px-3.5 pb-2.5 pt-3"
        >
          <h1 class="text-page leading-[1.3] font-extrabold text-ink">{{ S.nav.graph }}</h1>
        </div>
        <!-- 搜索区（op-search 同款：灰底填充式输入，focus 白底+主色描边）。
             建议框 absolute 以本区为参照 -->
        <div class="flex-none px-3.5 pb-1 pt-3">
          <div class="relative">
            <div class="relative">
              <SearchIcon
                class="pointer-events-none absolute left-3 top-1/2 z-10 -translate-y-1/2 text-ink-2"
                width="12"
                height="12"
              />
              <el-input
                v-model="searchInput"
                class="graph-search w-full"
                :placeholder="
                  localSearch ? S.graph.searchInSubgraph : S.graph.searchEntity
                "
              />
            </div>
            <!-- 搜索建议框（reskin-b3：max-height 防极短视口溢出 + 实体名命中词
                 <mark> 高亮——形态与检索结果卡统一，见 scoped .graph-suggest） -->
            <div
              v-if="searchQ && searchHits.length > 0"
              class="graph-suggest absolute mt-1 w-full overflow-hidden rounded-card border border-line bg-card shadow-pop"
            >
              <URow
                v-for="c in searchHits"
                :key="c.id"
                density="menu"
                @click="
                  () => {
                    rememberNodes([c]);
                    if (pathMode) {
                      pickPathEnd(c.id);
                      if (selected) deselect();
                    } else {
                      if (!inSubgraph) focusEntity = c.id;
                      selected = c.id;
                    }
                    searchInput = '';
                    searchQ = '';
                    syncUrl();
                  }
                "
              >
                <span class="flex min-w-0 items-center gap-2">
                  <span
                    class="h-2.5 w-2.5 shrink-0 rounded-full"
                    :style="{ background: c.color }"
                  />
                  <span class="truncate">
                    <template
                      v-for="(seg, i) in highlightSegments(c.name, [searchQ.trim()])"
                      :key="i"
                    >
                      <mark v-if="seg.hit">{{ seg.text }}</mark>
                      <template v-else>{{ seg.text }}</template>
                    </template>
                  </span>
                  <span
                    v-if="c.disambiguator && c.disambiguator !== c.type_label"
                    class="min-w-0 max-w-[40%] truncate text-sub text-ink-2"
                  >
                    · {{ c.disambiguator }}
                  </span>
                </span>
                <template #trailing>{{ c.type_label }}</template>
              </URow>
              <!-- 还有更多没显示。说清剩多少 -->
              <el-button
                v-if="
                  !localSearch &&
                  (candidates.data.value?.total ?? 0) > searchHits.length
                "
                class="w-full justify-start rounded-none border-t border-line"
                size="small"
                text
                @click="searchLimit += 20"
              >
                {{
                  S.graph.searchMore(
                    candidates.data.value!.total - searchHits.length
                  )
                }}
              </el-button>
            </div>
          </div>
            <el-button
              v-if="focusEntity"
              class="graph-shadow mt-2 w-full"
              @click="
                () => {
                  focusEntity = null;
                  syncUrl();
                }
              "
            >
              {{ S.graph.backToOverview }}
            </el-button>
          </div>

          <!-- 分组滚动区（op-list 同款）：竖条分组头 + 计数徽章 + 折叠箭头 -->
          <div class="min-h-0 flex-1 overflow-y-auto px-2 pb-1">
            <!-- 实体类型组：点击行=显隐切换（隐藏项 35% 透明+删除线，语义同前）。
                 全类直列、组内滚动（原 +N 弹层撤除） -->
            <button
              type="button"
              class="flex w-full items-center gap-1.5 px-1.5 pb-1.5 pt-2"
              @click="entityGroupOpen = !entityGroupOpen"
            >
              <span class="h-3 w-[3px] shrink-0 rounded-sm bg-primary" />
              <span class="text-[12px] font-semibold tracking-wide text-ink-2">
                {{ S.graph.entityGroup }}
              </span>
              <span
                class="ml-auto shrink-0 rounded-full bg-fill px-1.5 text-[11px] leading-4 tabular-nums text-ink-2"
              >
                {{ types.length }}
              </span>
              <ChevronDownIcon
                width="12"
                height="12"
                class="shrink-0 text-ink-2 transition-transform duration-150"
                :class="!entityGroupOpen && '-rotate-90'"
              />
            </button>
            <div v-show="entityGroupOpen" class="flex flex-col pb-1">
              <button
                v-for="[key, t] in types"
                :key="key"
                type="button"
                class="flex items-center gap-2 rounded-ctl px-1.5 py-1.5 hover:bg-primary-soft"
                @click="toggleHidden(key)"
              >
                <span
                  :class="[
                    'h-3 w-3 shrink-0',
                    t.shape === 'square' ? 'scale-90' : 'rounded-full'
                  ]"
                  :style="{
                    background: t.color,
                    opacity: hiddenTypes.has(key) ? 0.35 : 1
                  }"
                />
                <span
                  :class="[
                    'min-w-0 flex-1 truncate text-left text-sub',
                    hiddenTypes.has(key) ? 'text-ink-2 line-through' : 'text-ink'
                  ]"
                >
                  {{ t.label }}
                </span>
                <span
                  class="shrink-0 rounded-full bg-fill px-1.5 text-[11px] leading-4 tabular-nums text-ink-2"
                >
                  {{ t.count }}
                </span>
              </button>
            </div>

            <!-- 关系组：五类边线可点选显隐（图例即过滤器，与实体类型组同交互：
                 隐藏行 35% 透明+删除线）+ 行内计数（按数据边归类）。组头不放
                 无上下文的总数徽章——总数在底部统计条 -->
            <button
              type="button"
              class="flex w-full items-center gap-1.5 px-1.5 pb-1.5 pt-2"
              @click="edgeGroupOpen = !edgeGroupOpen"
            >
              <span
                class="h-3 w-[3px] shrink-0 rounded-sm"
                style="background: #7c3aed"
              />
              <span class="text-[12px] font-semibold tracking-wide text-ink-2">
                {{ S.graph.edgeGroup }}
              </span>
              <ChevronDownIcon
                width="12"
                height="12"
                class="ml-auto shrink-0 text-ink-2 transition-transform duration-150"
                :class="!edgeGroupOpen && '-rotate-90'"
              />
            </button>
            <div v-show="edgeGroupOpen" class="flex flex-col pb-1 pt-0.5">
              <button
                v-for="ek in EDGE_KIND_ROWS"
                :key="ek.key"
                type="button"
                class="flex items-center gap-2 rounded-ctl px-1.5 py-1.5 hover:bg-primary-soft"
                @click="
                  toggleEdgeKind(ek.key);
                  sigmaRef?.refresh();
                "
              >
                <span
                  class="inline-block w-4 shrink-0 rounded-full"
                  :style="{
                    height: ek.size + 'px',
                    background: ek.sample,
                    opacity: hiddenEdgeKinds.has(ek.key) ? 0.35 : 1
                  }"
                />
                <span
                  :class="[
                    'min-w-0 flex-1 truncate text-left text-sub',
                    hiddenEdgeKinds.has(ek.key)
                      ? 'text-ink-2 line-through'
                      : 'text-ink'
                  ]"
                >
                  {{ ek.warn ? "⚠ " : "" }}{{ ek.label }}
                </span>
                <span
                  class="shrink-0 rounded-full bg-fill px-1.5 text-[11px] leading-4 tabular-nums text-ink-2"
                >
                  {{ edgeKindCounts.get(ek.key) ?? 0 }}
                </span>
              </button>
              <!-- 边标签开关（行+开关形态；renderEdgeLabels 唯一事实源不变） -->
              <div class="flex items-center gap-2 px-1.5 py-1.5">
                <span class="min-w-0 flex-1 truncate text-left text-sub text-ink">
                  {{ S.graph.showAllEdgeLabels }}
                </span>
                <el-switch v-model="showAllEdgeLabels" size="small" />
              </div>
            </div>

            <!-- 视图组：节点档位（画布内容量档位，非缩放；小库未超最低档时
                 "+" 停用）。原在沉底统计条里——它是画布视图控制，与统计混在
                 一根钉底条里不合理（用户走查②），移入滚动区独立成组 -->
            <button
              type="button"
              class="flex w-full items-center gap-1.5 px-1.5 pb-1.5 pt-2"
              @click="viewGroupOpen = !viewGroupOpen"
            >
              <span
                class="h-3 w-[3px] shrink-0 rounded-sm"
                style="background: #0ea5e9"
              />
              <span class="text-[12px] font-semibold tracking-wide text-ink-2">
                {{ S.graph.viewGroup }}
              </span>
              <ChevronDownIcon
                width="12"
                height="12"
                class="ml-auto shrink-0 text-ink-2 transition-transform duration-150"
                :class="!viewGroupOpen && '-rotate-90'"
              />
            </button>
            <div v-show="viewGroupOpen" class="flex flex-col pb-1 pt-0.5">
              <div
                class="flex items-center gap-2 px-1.5 py-1.5"
                :title="S.graph.nodeBudget"
              >
                <span class="min-w-0 flex-1 truncate text-left text-sub text-ink">
                  {{ S.graph.nodeBudgetLabel }}
                </span>
                <div
                  class="flex items-center overflow-hidden rounded-ctl border border-line"
                >
                  <button
                    type="button"
                    class="px-2 py-1.5 text-ink-2 hover:bg-fill disabled:opacity-40"
                    :title="S.graph.nodeBudgetLess"
                    :disabled="nodeBudget <= NODE_BUDGETS[0]"
                    @click="
                      nodeBudget =
                        NODE_BUDGETS[Math.max(0, NODE_BUDGETS.indexOf(nodeBudget) - 1)]
                    "
                  >
                    −
                  </button>
                  <span
                    class="min-w-[40px] border-x border-line px-1 text-center text-[11px] tabular-nums text-ink-2"
                  >
                    {{ nodeBudget }}
                  </span>
                  <button
                    type="button"
                    class="px-2 py-1.5 text-ink-2 hover:bg-fill disabled:opacity-40"
                    :title="S.graph.nodeBudgetMore"
                    :disabled="
                      !(capped || data.data.value?.truncated) ||
                      nodeBudget >= NODE_BUDGETS[NODE_BUDGETS.length - 1]
                    "
                    @click="
                      nodeBudget =
                        NODE_BUDGETS[
                          Math.min(
                            NODE_BUDGETS.length - 1,
                            NODE_BUDGETS.indexOf(nodeBudget) + 1
                          )
                        ]
                    "
                  >
                    +
                  </button>
                </div>
              </div>
              <!-- 档位解释行（走查"点加减没反应"）：超档时截取数要在眼前；没超档没有话要说 -->
              <p v-if="capped" class="px-1.5 text-[11px] leading-4 text-ink-3">
                {{ S.graph.budgetCapped(nodeCount, totalNodes) }}
              </p>
              <!-- 跳数：进了某个实体的邻域才有。节点上限还是上面那个档位 -->
              <div
                v-if="focusEntity"
                class="flex items-center gap-2 px-1.5 py-1.5"
                data-testid="graph-hops"
              >
                <span class="min-w-0 flex-1 truncate text-left text-sub text-ink">
                  {{ S.graph.hopsLabel }}
                </span>
                <div
                  class="flex items-center overflow-hidden rounded-ctl border border-line"
                >
                  <button
                    type="button"
                    class="px-2 py-1.5 text-ink-2 hover:bg-fill disabled:opacity-40"
                    :title="S.graph.hopsLess"
                    data-testid="graph-hops-less"
                    :disabled="hops <= 1"
                    @click="hops -= 1"
                  >
                    −
                  </button>
                  <span
                    class="min-w-[40px] border-x border-line px-1 text-center text-[11px] tabular-nums text-ink-2"
                    >{{ hops }}</span
                  >
                  <button
                    type="button"
                    class="px-2 py-1.5 text-ink-2 hover:bg-fill disabled:opacity-40"
                    :title="S.graph.hopsMore"
                    data-testid="graph-hops-more"
                    :disabled="hops >= MAX_HOPS"
                    @click="hops += 1"
                  >
                    +
                  </button>
                </div>
              </div>
              <p
                v-if="inSubgraph && data.data.value?.truncated"
                class="px-1.5 text-[11px] leading-4 text-ink-3"
                data-testid="graph-hood-truncated"
              >
                {{ S.graph.hoodTruncated }}
              </p>
            </div>
          </div>

          <!-- 沉底统计条（border-t 钉底）：纯统计信息（节点档位属画布视图控制，
               已移入滚动区"视图"组——用户走查：档位放统计条里不合理） -->
          <div
            class="flex flex-none flex-col gap-2 border-t border-line px-3.5 py-2.5"
          >
            <span
              v-if="stabilizing"
              class="flex items-center gap-1 rounded-full bg-primary-soft px-2 py-0.5 text-aux text-link"
            >
              <Loader2Icon width="11" height="11" class="animate-spin" />
              {{ S.graph.stabilizing }}
            </span>
            <span class="shrink-0 tabular-nums text-aux text-ink-2">
              {{ statsText }}
            </span>
          </div>
        </div>
        <!-- 贴缘折叠钮（left-pane-toggle 同款 18×38 圆角胶囊，贴缘垂直居中） -->
        <button
          type="button"
          class="absolute -right-[9px] top-1/2 z-20 flex h-[38px] w-[18px] -translate-y-1/2 items-center justify-center rounded-[9px] border border-line bg-card text-ink-2 shadow-pop hover:text-link"
          :title="panelCollapsed ? S.graph.panelExpand : S.graph.panelCollapse"
          @click="panelCollapsed = !panelCollapsed"
        >
          <ChevronRightIcon v-if="panelCollapsed" width="12" height="12" />
          <ChevronLeftIcon v-else width="12" height="12" />
        </button>
      </div>

      <!-- 画布框（右栏）：世界坐标网格层垫在 sigma WebGL 层下；独立卡满铺
           整个内容高（flex-1 min-h-0）。错误行/Loading/空态也锚进本画布层
           （相对画布定位） -->
      <div class="card graph-canvas-card relative flex min-h-0 flex-1 flex-col">
        <div class="relative min-h-0 flex-1">
        <canvas ref="gridRef" class="absolute inset-0 h-full w-full" />
        <div ref="containerRef" class="absolute inset-0" />

        <!-- 取数失败给一行错误（与 Search 的错误行同构）：空画布会读成“库是空的”，
            那是另一回事（旧仓 KbScope 注释的同一条判断）；top-6 按画布参照 -->
        <p
          v-if="data.isError.value"
          class="pointer-events-none absolute left-1/2 top-6 z-10 -translate-x-1/2 text-body text-danger"
        >
          {{ String(data.error.value) }}
        </p>

        <CanvasLoading v-if="data.isPending.value" />

        <!-- 悬停/钉住边的中文标签浮层（国内风收口走查 A3）：开关关闭时在边
             中点显示该边中文标签；开关开着全量已显，浮层退场避免重复 -->
        <div
          v-if="edgeChip"
          class="pointer-events-none absolute z-20 max-w-40 -translate-x-1/2 -translate-y-1/2 truncate rounded-ctl border border-line bg-card px-2 py-0.5 text-aux text-ink shadow-pop"
          :style="{ left: edgeChip.x + 'px', top: edgeChip.y + 'px' }"
        >
          {{ edgeChip.label }}
        </div>

        <!-- 空状态：readiness 统一判定（#313），步骤话术 + 至多一个动作 -->
        <div
          v-if="empty"
          class="pointer-events-none absolute inset-0 grid place-items-center pb-20"
        >
          <div class="pointer-events-auto">
            <div class="max-w-xs text-center text-body text-ink-2">
              {{ step?.line ?? (S.steps.nothingExtracted as string) }}
              <RouterLink
                v-if="step?.action"
                class="link-inline mt-3 block"
                :to="step.action.to"
              >
                {{ step.action.label }}
              </RouterLink>
            </div>
          </div>
        </div>
      </div>

      <!-- 左下控件塔：推出来的边 + 布局切换 + 相机 -->
      <div class="absolute bottom-4 left-3 z-10 flex flex-col items-start gap-2">
        <ToolTower v-if="derivedCount > 0">
          <ToolButton
            :active="showDerived"
            :label="S.graph.viewDerived"
            :title="S.graph.derivedEdges(derivedCount)"
            @click="
              () => {
                showDerived = !showDerived;
                sigmaRef?.refresh();
              }
            "
          >
            <template #icon>
              <WaypointsIcon
                width="15"
                height="15"
                :style="showDerived ? { color: EDGE_FOCUS_DERIVED } : undefined"
              />
            </template>
          </ToolButton>
          <ToolDivider />
          <ToolButton
            :active="layoutMode === 'force'"
            :label="S.graph.layoutForce"
            @click="
              () => {
                layoutMode = 'force';
                layoutCtlRef?.apply('force');
              }
            "
          >
            <template #icon>
              <OrbitIcon width="15" height="15" />
            </template>
          </ToolButton>
          <ToolButton
            :active="layoutMode === 'circular'"
            :label="S.graph.layoutCircular"
            @click="
              () => {
                layoutMode = 'circular';
                layoutCtlRef?.apply('circular');
              }
            "
          >
            <template #icon>
              <CircleDashedIcon width="15" height="15" />
            </template>
          </ToolButton>
          <ToolButton
            :active="layoutMode === 'pack'"
            :label="S.graph.layoutPack"
            @click="
              () => {
                layoutMode = 'pack';
                layoutCtlRef?.apply('pack');
              }
            "
          >
            <template #icon>
              <GrapeIcon width="15" height="15" />
            </template>
          </ToolButton>
          <ToolDivider />
          <ToolButton
            :label="S.graph.zoomIn"
            @click="sigmaRef?.getCamera().animatedZoom({ duration: 220 })"
          >
            <template #icon>
              <ZoomInIcon width="15" height="15" />
            </template>
          </ToolButton>
          <ToolButton
            :label="S.graph.zoomOut"
            @click="sigmaRef?.getCamera().animatedUnzoom({ duration: 220 })"
          >
            <template #icon>
              <ZoomOutIcon width="15" height="15" />
            </template>
          </ToolButton>
          <ToolDivider />
          <ToolButton
            :label="S.graph.fitView"
            @click="sigmaRef?.getCamera().animatedReset({ duration: 300 })"
          >
            <template #icon>
              <Maximize2Icon width="15" height="15" />
            </template>
          </ToolButton>
        </ToolTower>
        <!-- 图算法（原系统没有）：最短路径 / 中心度。库里得有事实才有的算 -->
        <ToolTower v-if="(data.data.value?.edges.length ?? 0) > 0">
          <ToolButton
            :active="pathMode"
            :label="S.graph.pathTool"
            data-testid="graph-tool-path"
            @click="() => (pathMode ? closePath() : openPath())"
          >
            <template #icon>
              <RouteIcon width="15" height="15" />
            </template>
          </ToolButton>
          <ToolButton
            :active="centralityOpen"
            :label="S.graph.centralityTool"
            data-testid="graph-tool-centrality"
            @click="
              () => {
                centralityOpen = !centralityOpen;
                if (centralityOpen) closePath();
              }
            "
          >
            <template #icon>
              <ChartColumnIcon width="15" height="15" />
            </template>
          </ToolButton>
        </ToolTower>
      </div>

      <!-- 路径面板：两端在这里选（或直接点画布上的节点），结果列出每一跳 -->
      <PathPanel
        v-if="pathMode"
        :from="pathFrom ? (known[pathFrom] ?? null) : null"
        :to="pathTo ? (known[pathTo] ?? null) : null"
        :paths="pathQuery.data.value?.paths ?? []"
        :label-of="labelOf"
        :name-of="nameOf"
        :done="!!pathQuery.data.value"
        :reachable="pathQuery.data.value?.reachable ?? false"
        :hops="pathQuery.data.value?.hops ?? 0"
        :truncated="pathQuery.data.value?.truncated ?? false"
        :pending="pathQuery.isFetching.value && !pathQuery.data.value"
        :error="pathError"
        @pick="clearPathEnd"
        @swap="swapPathEnds"
        @clear="clearPath"
        @close="closePath"
      />

      <!-- 中心度面板：度 / PageRank / 介数的排行，点一行定位 -->
      <CentralityPanel
        v-if="centralityOpen"
        :kind="centralityKind"
        :scope="centralityScope"
        :hops="SCOPE_HOPS"
        :has-selection="!!selected"
        :data="centralityQuery.data.value"
        :pending="centralityQuery.isFetching.value && !centralityQuery.data.value"
        :error="centralityError"
        @close="centralityOpen = false"
        @change-kind="(v: string) => (centralityKind = v as CentralityKind)"
        @change-scope="changeCentralityScope"
        @pick="pickCentrality"
      />

      <!-- 底部居中悬浮时间岛（双时间轴过滤） -->
      <TimeScrubber
        v-if="edgeCount > 0 && scene"
        :edges="scene.edges"
        :value="timeT"
        :playing="playing"
        @change="
          (v: number | null) => {
            timeT = v;
            syncUrl();
          }
        "
        @playing-change="(v: boolean) => (playing = v)"
      />

      <!-- 实体侧栏。取消选中之后还要多留 170ms：那段时间它在演退场 -->
      <EntityPanel
        v-if="(selected || exiting) && kbId"
        :key="(selected ?? exiting)!"
        :kb-id="kbId"
        :entity-id="(selected ?? exiting)!"
        :exiting="!selected"
        :pinned-fact="pinnedFact"
        :intent="panelIntentHolder"
        @close="deselect"
        @navigate="
          (id: string) => {
            focusEntity = id;
            selected = id;
            syncUrl();
          }
        "
        @point-fact="pointFact"
        @focus-fact="focusFact"
        @point-entity="pointEntity"
      />
    </div>
  </div>
</template>

<style scoped>
/* 重造层（reskin-b2）：只引令牌（--color-* / --radius-* / --shadow-*），
   禁硬编码色值；卡容器形态来自全局 .card（theme.scss） */

/* 画布框（工作区左右两栏 2026-11-26）：sigma 画布全幅无内距（.card 内距归零），
   圆角由 overflow 收口（WebGL 层随容器矩形，超出圆角部分由卡裁掉）。
   画布底与卡面同白（--color-canvas，回归纯白）——左右两栏下画布框就是
   右侧那个大框，左工具栏卡独立在其左侧 */
.graph-canvas-card {
  padding: 0;
  overflow: hidden;
}

/* 左栏搜索（op-search 同款，gvdata OperatorTree 2026-11-26）：灰底填充式、
   无描边、圆角 8px；focus 白底 + 主色描边（描边由全局主题层提供：
   theme.scss .el-input__wrapper.is-focus → primary ring + glow） */
.graph-search :deep(.el-input__wrapper),
.graph-search :deep(.el-input__wrapper:hover) {
  padding-left: 30px;
  border-radius: 8px;
  background-color: var(--color-fill, #f1f5f9);
  box-shadow: none;
}
.graph-search :deep(.el-input__wrapper.is-focus) {
  background-color: var(--color-card);
}

/* 顶部「全图」返回钮：与搜索卡同一浮层海拔（原硬编码 rgb() 阴影令牌化） */
.graph-shadow {
  box-shadow: var(--shadow-pop);
}

/* 搜索建议框（reskin-b3 清扫）：极短视口下建议列表不再顶出屏外（16rem 内滚，
   x 向仍由模板的 overflow-hidden 收口圆角）；命中词 <mark> 与检索结果卡
   .result-quote mark 同一形态——主色 glow 底 + 主色深档字（两消费点同改） */
.graph-suggest {
  max-height: 16rem;
  overflow-y: auto;
}
.graph-suggest mark {
  padding: 0 2px;
  font-weight: 600;
  color: var(--color-primary-text);
  background: var(--color-primary-glow);
  border-radius: 4px;
}
</style>
