/* 首页总览（views/jknow/knowledge/home）：横幅、四个带图标的统计卡、近 30 天累计（可切指标）、
   文档加工的环形与就绪率、治理的待处理与已处理、各库一览（点一行进那个库的图谱）、
   没有库时的空态、当前库没有可画的实体时不出图谱块。
   只画不算：数字全来自 GET /v1/overview（这里打桩）；ECharts 与 sigma 画布在 jsdom 里跑不了，
   两张图打桩成「收下数据」、图谱速览打桩成「一块能点开的占位」。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises, type VueWrapper } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createRouter, createMemoryHistory, type Router } from "vue-router";
import ElementPlus from "element-plus";
import Home from "@/views/jknow/knowledge/home/index.vue";
import type { Overview } from "@/api/knowledge/types";
import type { RingSlice, TrendPoint } from "@/views/jknow/knowledge/home/charts";
import { S, lang } from "@/i18n";

const m = vi.hoisted(() => ({
  overview: vi.fn(),
  trend: vi.fn(),
  ring: vi.fn(),
  /** 当前库（useKbContext 的桩读它）；null = 没有当前库 */
  kbId: null as string | null
}));

vi.mock("@/api/knowledge/overview", () => ({ overview: m.overview }));
vi.mock("@/views/jknow/knowledge/home/charts", () => ({
  useTrendChart: m.trend,
  useIngestRing: m.ring,
  // jsdom 里没有样式表：把变量名原样交回，图例的圆点写的就是它
  readColor: (name: string) => name
}));
vi.mock("@/composables/useKbContext", async () => {
  const { computed } = await import("vue");
  return {
    useKbContext: () => ({ kb: computed(() => (m.kbId ? { id: m.kbId } : null)) })
  };
});
vi.mock("@/views/jknow/knowledge/home/graph-preview", async () => {
  const { defineComponent, h } = await import("vue");
  return {
    GraphPreview: defineComponent({
      name: "GraphPreview",
      props: { kbId: { type: String, required: true }, title: String, openLabel: String },
      emits: ["open"],
      setup(props, { emit }) {
        return () =>
          h("section", { "data-testid": "home-graph-preview" }, [
            h("span", { "data-testid": "home-graph-kb" }, props.kbId),
            h(
              "button",
              { type: "button", "data-testid": "home-graph-open", onClick: () => emit("open") },
              props.openLabel
            )
          ]);
      }
    })
  };
});

const day = (d: number, documents: number, entities: number, facts: number) => ({
  day: `2026-11-${String(d).padStart(2, "0")}`,
  documents,
  entities,
  facts
});

const DATA: Overview = {
  totals: {
    kbs: 2,
    documents: 1240,
    ready: 1180,
    processing: 30,
    failed: 30,
    sources: 7,
    entities: 8642,
    facts: 301000,
    pending: 12,
    duplicates: 3,
    conflicts: 2,
    violations: 0,
    others: 5,
    decided_30d: 2210,
    decided_30d_automatic: 1500
  },
  last_30d: { documents: 12, entities: 120, facts: 1000 },
  // 30 天窗口之前的存量；存量 + 30 天之和 = 合计（后端 OverviewTests 钉的是同一条）
  base: { documents: 1228, entities: 8522, facts: 300000 },
  daily: [day(1, 0, 0, 0), day(2, 3, 30, 400), day(3, 9, 90, 600)],
  per_kb: [
    {
      id: "kbA",
      name: "智造产业链",
      documents: 1000,
      entities: 8000,
      facts: 300000,
      pending: 22,
      failed: 30,
      updated_at: "2026-12-17T01:00:00Z"
    },
    {
      id: "kbB",
      name: "测试库",
      documents: 240,
      entities: 642,
      facts: 1000,
      pending: 0,
      failed: 0,
      updated_at: "2026-12-16T01:00:00Z"
    }
  ]
};

const EMPTY: Overview = {
  totals: { ...DATA.totals, kbs: 0, documents: 0, ready: 0, processing: 0, failed: 0, sources: 0, entities: 0, facts: 0, pending: 0, duplicates: 0, conflicts: 0, others: 0, decided_30d: 0, decided_30d_automatic: 0 },
  last_30d: { documents: 0, entities: 0, facts: 0 },
  base: { documents: 0, entities: 0, facts: 0 },
  daily: [],
  per_kb: []
};

const n = (v: number) => v.toLocaleString();
const byId = (id: string) => mounted!.find(`[data-testid="${id}"]`);
const all = (id: string) => mounted!.findAll(`[data-testid="${id}"]`);
/** 模板里的换行与缩进会进 textContent：压成一个空格再比 */
const text = (id: string) => byId(id).text().replace(/\s+/g, " ").trim();
/** 一张统计卡：大数、近 30 天的增量、标签 */
const kpi = (key: string) => {
  const el = byId(`home-kpi-${key}`);
  return {
    value: el.find(".text-stat").text().trim(),
    delta: el.find('[data-testid="home-kpi-delta"]').exists()
      ? el.find('[data-testid="home-kpi-delta"]').text().trim()
      : "",
    label: el.find(".text-ink-3").text().trim()
  };
};

let mounted: VueWrapper | null = null;
let router: Router;
let queryClient: QueryClient;

async function mountHome() {
  router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/index", component: Home },
      { path: "/graph", component: { render: () => null } },
      { path: "/kb/:kbId/graph", component: { render: () => null } }
    ]
  });
  await router.push("/index");
  await router.isReady();
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  mounted = mount(Home, {
    global: { plugins: [router, ElementPlus, [VueQueryPlugin, { queryClient }]] }
  });
  await flushPromises();
  return mounted;
}

beforeEach(() => {
  localStorage.clear();
  localStorage.setItem("utopia.lang", "zh");
  vi.clearAllMocks();
  m.overview.mockResolvedValue(DATA);
  m.kbId = "kbA";
});

afterEach(() => {
  mounted?.unmount();
  mounted = null;
  queryClient?.clear();
});

describe("首页总览", () => {
  it("横幅：标题、今天的日期、进图谱的按钮", async () => {
    await mountHome();
    expect(byId("home-banner").find("h1").text()).toBe(S.home.title);
    const today = new Intl.DateTimeFormat(lang === "zh" ? "zh-CN" : "en-US", {
      month: "long",
      day: "numeric",
      weekday: "short"
    }).format(new Date());
    expect(text("home-date")).toBe(today);
    expect(text("home-enter-graph")).toBe(S.home.enterGraph);
    expect(m.overview).toHaveBeenCalledTimes(1);
  });

  it("四个统计卡：库、文档、实体、关系；后三个带近 30 天的增量，库不带", async () => {
    await mountHome();
    expect(kpi("kbs")).toEqual({ value: "2", delta: "", label: S.home.kbs });
    expect(kpi("documents")).toEqual({
      value: n(1240),
      delta: S.home.added30(n(12)),
      label: S.home.documents
    });
    expect(kpi("entities")).toEqual({
      value: n(8642),
      delta: S.home.added30(n(120)),
      label: S.home.entities
    });
    expect(kpi("facts")).toEqual({
      value: n(301000),
      delta: S.home.added30(n(1000)),
      label: S.home.facts
    });
  });

  it("近 30 天累计：从存量起步逐日往上加，最后一点等于顶部的大数；切指标换数据", async () => {
    await mountHome();
    expect(m.trend).toHaveBeenCalledTimes(1);
    const points = m.trend.mock.calls[0][1] as { value: TrendPoint[] };
    // 默认画实体：8522 → 8522+30 → 8522+30+90
    expect(points.value.map(p => p.count)).toEqual([8522, 8552, 8642]);
    expect(points.value[1].day).toBe("2026-11-02");
    const tabs = mounted!.findAll('[data-testid="home-trend-segmented"] [role="tab"]');
    expect(tabs.map(t => t.text())).toEqual([S.home.entities, S.home.facts, S.home.documents]);
    // 切到关系：300000 → 300000+400 → 300000+400+600（最后一点 = 顶部的关系数）
    await tabs[1].trigger("click");
    await flushPromises();
    expect(points.value.map(p => p.count)).toEqual([300000, 300400, 301000]);
    await tabs[2].trigger("click");
    await flushPromises();
    expect(points.value.map(p => p.count)).toEqual([1228, 1231, 1240]);
  });

  it("文档加工：环形三段（就绪 / 加工中 / 失败）、圆心的就绪率、带数量的图例、数据来源数", async () => {
    await mountHome();
    const slices = m.ring.mock.calls[0][1] as { value: RingSlice[] };
    expect(slices.value).toEqual([
      { value: 1180, color: "--color-success" },
      { value: 30, color: "--color-warning" },
      { value: 30, color: "--color-danger" }
    ]);
    expect(text("home-ingest-rate")).toBe("95%");
    // 图例的名字与数量是并排的两个 span，模板编译后中间不留空白
    expect(all("home-ingest-legend").map(l => l.text().replace(/\s+/g, " ").trim())).toEqual([
      `${S.home.ready}${n(1180)}`,
      `${S.home.processing}${n(30)}`,
      `${S.home.failed}${n(30)}`
    ]);
    expect(text("home-ingest")).toContain(`${S.home.sources} ${n(7)}`);
  });

  it("一份文档都没有：环是灰的空环，就绪率不写 100%", async () => {
    m.overview.mockResolvedValue({
      ...DATA,
      totals: { ...DATA.totals, documents: 0, ready: 0, processing: 0, failed: 0 }
    });
    await mountHome();
    const slices = m.ring.mock.calls[0][1] as { value: RingSlice[] };
    expect(slices.value).toEqual([{ value: 1, color: "--color-fill" }]);
    expect(text("home-ingest-rate")).toBe("—");
  });

  it("治理：待处理是五档之和，为 0 的档不列；近 30 天已处理与其中的自动数", async () => {
    await mountHome();
    expect(text("home-waiting")).toBe(n(22));
    const parts = all("home-waiting-part");
    expect(parts.map(p => p.attributes("data-part"))).toEqual(["pending", "duplicates", "conflicts", "others"]);
    expect(parts[0].text().replace(/\s+/g, " ").trim()).toBe(`${S.home.pending} ${n(12)}`);
    // 违规为 0 不列；一旦有，它是唯一见红的一档
    expect(parts.some(p => p.classes().includes("badge-soft-danger"))).toBe(false);
    expect(text("home-decided")).toBe(n(2210));
    expect(text("home-governance")).toContain(S.home.automaticOf(n(1500)));
  });

  it("各库一览：一行一个库（照后端的顺序），待处理 / 失败不为 0 是药丸、为 0 是「—」；点一行进那个库的图谱", async () => {
    await mountHome();
    expect(text("home-kb-count")).toBe(S.home.kbsCount("2"));
    const rows = all("home-kb-row");
    expect(rows.map(r => r.attributes("data-kb"))).toEqual(["kbA", "kbB"]);
    expect(rows[0].text()).toContain("智造产业链");
    expect(rows[0].text()).toContain(n(1000));
    // 第 5 列待处理、第 6 列失败
    expect(rows[0].findAll("td")[5].text()).toBe(n(22));
    expect(rows[0].findAll("td")[5].find(".badge-soft-warning").exists()).toBe(true);
    expect(rows[0].findAll("td")[6].find(".badge-soft-danger").exists()).toBe(true);
    expect(rows[1].findAll("td")[5].text()).toBe("—");
    expect(rows[1].findAll("td")[6].text()).toBe("—");
    expect(rows[1].find("[data-testid=\"home-kb-chip\"]").exists()).toBe(false);
    expect(rows[0].find("a").attributes("href")).toBe("/kb/kbA/graph");
    await rows[1].trigger("click");
    await flushPromises();
    expect(router.currentRoute.value.path).toBe("/kb/kbB/graph");
  });

  it("进图谱：横幅按钮与图谱速览都走 /graph 接管链；速览画的是当前库", async () => {
    await mountHome();
    expect(byId("home-graph-kb").text()).toBe("kbA");
    expect(byId("home-graph-preview").text()).toContain(S.home.graphOpen);
    await byId("home-graph-open").trigger("click");
    await flushPromises();
    expect(router.currentRoute.value.path).toBe("/graph");
    await router.push("/index");
    await flushPromises();
    await byId("home-enter-graph").trigger("click");
    await flushPromises();
    expect(router.currentRoute.value.path).toBe("/graph");
  });

  it("当前库没有可画的实体：不出图谱速览，趋势图占满一行；没有当前库时「进入图谱」也不给", async () => {
    m.kbId = "kbB";
    // 让 kbB 在总览里是零实体
    m.overview.mockResolvedValue({
      ...DATA,
      per_kb: DATA.per_kb.map(k => (k.id === "kbB" ? { ...k, entities: 0 } : k))
    });
    await mountHome();
    expect(byId("home-graph-preview").exists()).toBe(false);
    expect(byId("home-trend").classes()).toContain("xl:col-span-2");
    mounted!.unmount();
    mounted = null;
    queryClient.clear();
    m.kbId = null;
    m.overview.mockResolvedValue(DATA);
    await mountHome();
    expect(byId("home-enter-graph").exists()).toBe(false);
    expect(byId("home-graph-preview").exists()).toBe(false);
  });

  it("还在取数：横幅先出，下面是骨架，不出数字", async () => {
    m.overview.mockReturnValue(new Promise(() => {}));
    await mountHome();
    expect(byId("home-banner").exists()).toBe(true);
    expect(byId("home-loading").exists()).toBe(true);
    expect(byId("home-kpi").exists()).toBe(false);
  });

  it("没有看得见的库：空态，不出数字与表", async () => {
    m.overview.mockResolvedValue(EMPTY);
    await mountHome();
    expect(text("home-empty")).toBe(S.home.empty);
    expect(byId("home-kpi").exists()).toBe(false);
    expect(byId("home-kb-table").exists()).toBe(false);
    expect(byId("home-graph-preview").exists()).toBe(false);
  });
});
