// 图算法（图谱页）：三个接口的请求形状、拒绝原因内联（inlineFailure 不弹全局提示），
// 以及路径面板与中心度面板的渲染与事件。axios 走自定 adapter 桩，拦截器链真实在跑。
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { AxiosError as AxiosError_ } from "axios";
import { mount, flushPromises, type VueWrapper } from "@vue/test-utils";
import { PureHttp, navigation } from "@/api/knowledge/client";
import {
  graphPath,
  graphCentrality,
  graphNeighborhood
} from "@/api/knowledge/graph";
import { PathPanel } from "@/views/jknow/knowledge/graph/path-panel";
import { CentralityPanel } from "@/views/jknow/knowledge/graph/centrality-panel";
import type { Centrality, GraphNode, GraphPath } from "@/api/knowledge/types";
import { S } from "@/i18n";

const { toastMock } = vi.hoisted(() => ({ toastMock: vi.fn() }));
vi.mock("@/utils/message", () => ({ message: toastMock }));

const KB = "01a27934-f2c9-7000-8074-de350b6c911a";

type Seen = { url: string; params: Record<string, unknown> };
let seen: Seen[] = [];
let reply: { status: number; data: unknown } = { status: 200, data: {} };

/** 假 adapter：记下每个请求的地址与参数，回指定的状态与正文 */
function stubAdapter() {
  seen = [];
  PureHttp.axiosInstance.defaults.adapter = async config => {
    seen.push({
      url: String(config?.url ?? ""),
      params: (config?.params ?? {}) as Record<string, unknown>
    });
    if (reply.status >= 200 && reply.status < 300) {
      return {
        data: reply.data,
        status: reply.status,
        statusText: "OK",
        headers: {},
        config: config as never
      };
    }
    throw new AxiosError_(
      `Request failed with status code ${reply.status}`,
      "ERR_BAD_REQUEST",
      config as never,
      {},
      {
        data: reply.data,
        status: reply.status,
        statusText: "Error",
        headers: {},
        config: config as never
      } as never
    );
  };
}

describe("图算法接口", () => {
  beforeEach(() => {
    toastMock.mockClear();
    PureHttp.redirecting401 = false;
    stubAdapter();
  });
  afterEach(() => vi.restoreAllMocks());

  it("路径：两端必带，时刻只在给了的时候带", async () => {
    reply = {
      status: 200,
      data: { reachable: false, hops: 0, paths: [], nodes: [], edges: [], truncated: false, took_ms: 3 }
    };
    await graphPath(KB, "a", "b");
    await graphPath(KB, "a", "b", "2026-01-01");
    expect(seen[0]).toEqual({
      url: `/v1/kbs/${KB}/graph/path`,
      params: { from: "a", to: "b" }
    });
    expect(seen[1].params).toEqual({ from: "a", to: "b", at: "2026-01-01" });
  });

  it("中心度：kind 必带；范围（中心实体、跳数、时刻）只在给了的时候带", async () => {
    reply = {
      status: 200,
      data: { kind: "degree", scope: "graph", nodes: 0, edges: 0, rows: [], took_ms: 1 }
    };
    await graphCentrality(KB, "degree");
    await graphCentrality(KB, "betweenness", {
      focus: "f",
      hops: 3,
      at: "2026-01-01"
    });
    expect(seen[0]).toEqual({
      url: `/v1/kbs/${KB}/graph/centrality`,
      params: { kind: "degree" }
    });
    expect(seen[1].params).toEqual({
      kind: "betweenness",
      focus: "f",
      hops: 3,
      at: "2026-01-01"
    });
  });

  it("邻域：缺省两跳；节点上限只在给了的时候带，响应带跳数与截断标记", async () => {
    reply = {
      status: 200,
      data: { nodes: [], edges: [], hops: 5, truncated: true }
    };
    const scene = await graphNeighborhood(KB, "e", 5, 300);
    expect(seen[0].params).toEqual({ entity: "e", hops: 5, limit: 300 });
    expect(scene.hops).toBe(5);
    expect(scene.truncated).toBe(true);
    await graphNeighborhood(KB, "e");
    expect(seen[1].params).toEqual({ entity: "e", hops: 2 });
  });

  it("介数要范围：422 带稳定码，措辞查词表，内联展示不弹全局提示", async () => {
    reply = {
      status: 422,
      data: {
        error: "Betweenness needs `focus` on a graph this large; give the entity to centre on",
        code: "graph_scope_required"
      }
    };
    const failure = await graphCentrality(KB, "betweenness").catch(e => e);
    expect(failure.status).toBe(422);
    expect(failure.code).toBe("graph_scope_required");
    expect(failure.message).toBe(S.err.graph_scope_required);
    expect(toastMock).not.toHaveBeenCalled();
  });

  it("忙：429 的措辞同样查词表", async () => {
    reply = {
      status: 429,
      data: {
        error: "Too many concurrent graph computations, retry later",
        code: "graph_busy"
      }
    };
    const failure = await graphPath(KB, "a", "b").catch(e => e);
    expect(failure.status).toBe(429);
    expect(failure.message).toBe(S.err.graph_busy);
  });
});

/* ---------------- 面板 ---------------- */

const node = (id: string, name: string): GraphNode => ({
  id,
  name,
  type_key: "company",
  type_label: "公司",
  color: "#0ea5e9",
  shape: "circle",
  degree: 3,
  disambiguator: null
});
const A = node("a", "星辰智造");
const B = node("b", "宏远精密");
const C = node("c", "临港工厂");

const PATHS: GraphPath[] = [
  { nodes: ["a", "b", "c"], steps: [{ from: "a", to: "b", facts: ["f1"] }, { from: "b", to: "c", facts: ["f2", "f3"] }] },
  { nodes: ["a", "c"], steps: [{ from: "a", to: "c", facts: ["f9"] }] }
];
const labels: Record<string, string> = {
  f1: "供货",
  f2: "位于",
  f3: "供货",
  f9: "参股"
};
const nameOf = (id: string) => ({ a: A.name, b: B.name, c: C.name })[id] ?? id;
const labelOf = (id: string) => labels[id] ?? "";

function mountPath(props: Record<string, unknown> = {}) {
  return mount(PathPanel, {
    props: {
      from: A,
      to: C,
      paths: [],
      labelOf,
      nameOf,
      done: true,
      ...props
    }
  });
}

const text = (w: VueWrapper, selector: string) =>
  w.find(selector).exists() ? w.find(selector).text() : "";

describe("路径面板", () => {
  it("两端的名字、跳数、路径条数与截断标记", () => {
    const w = mountPath({
      paths: PATHS,
      reachable: true,
      hops: 2,
      truncated: true
    });
    expect(text(w, '[data-testid="graph-path-from"]')).toContain(A.name);
    expect(text(w, '[data-testid="graph-path-to"]')).toContain(C.name);
    const result = text(w, '[data-testid="graph-path-result"]');
    expect(result).toContain(S.graph.pathHops(2));
    expect(result).toContain(S.graph.pathsN(2));
    expect(result).toContain(S.graph.pathTruncated);
    w.unmount();
  });

  it("列出所选路径的每一跳；两条以上可以切换；一条事实的写说法，多条的并成一跳", async () => {
    const w = mountPath({ paths: PATHS, reachable: true, hops: 2 });
    const steps = () => w.findAll('[data-testid="graph-path-steps"] [data-row]');
    expect(steps()).toHaveLength(2);
    expect(steps()[0].text()).toContain("—供货→");
    // 第二跳有两条事实：写第一条的说法，其余报数
    expect(steps()[1].text()).toContain("—位于 +1→");
    expect(steps()[1].attributes("title")).toBe(S.graph.pathFacts(2));
    const tabs = w.findAll('[role="tab"]');
    expect(tabs).toHaveLength(2);
    await tabs[1].trigger("click");
    expect(steps()).toHaveLength(1);
    expect(steps()[0].text()).toContain("—参股→");
    w.unmount();
  });

  it("不通就说没有通路；没跑完、出过错的时候不说", () => {
    const unreachable = mountPath({ reachable: false });
    expect(unreachable.find('[data-testid="graph-path-unreachable"]').exists()).toBe(true);
    unreachable.unmount();
    const pending = mountPath({ reachable: false, pending: true });
    expect(pending.find('[data-testid="graph-path-unreachable"]').exists()).toBe(false);
    pending.unmount();
    const failed = mountPath({
      reachable: false,
      error: S.err.graph_timeout
    });
    expect(failed.find('[data-testid="graph-path-unreachable"]').exists()).toBe(false);
    expect(text(failed, '[data-testid="graph-path-error"]')).toBe(S.err.graph_timeout);
    failed.unmount();
  });

  it("还没选的那一头显示点选；点一头是重选它；两头齐了才能交换", async () => {
    const w = mountPath({ from: A, to: null, done: false });
    expect(text(w, '[data-testid="graph-path-to"]')).toContain(S.graph.pathPick);
    const swap = w.findAll("button").find(b => b.attributes("title") === S.graph.pathSwap)!;
    expect(swap.attributes("disabled")).toBeDefined();
    await w.find('[data-testid="graph-path-from"]').trigger("click");
    await w.find('[data-testid="graph-path-close"]').trigger("click");
    await w.findAll("button").find(b => b.attributes("title") === S.graph.pathClear)!.trigger("click");
    expect(w.emitted("pick")).toEqual([["from"]]);
    expect(w.emitted("clear")).toHaveLength(1);
    expect(w.emitted("close")).toHaveLength(1);
    w.unmount();
    const both = mountPath({ paths: PATHS, reachable: true, hops: 2 });
    const swapBoth = both.findAll("button").find(b => b.attributes("title") === S.graph.pathSwap)!;
    expect(swapBoth.attributes("disabled")).toBeUndefined();
    await swapBoth.trigger("click");
    expect(both.emitted("swap")).toHaveLength(1);
    both.unmount();
  });
});

const CENTRALITY: Centrality = {
  kind: "pagerank",
  scope: "graph",
  nodes: 12,
  edges: 11,
  rows: [
    { entity_id: "a", score: 0.123456, in_degree: 0, out_degree: 4, node: A },
    { entity_id: "b", score: 0.00001, in_degree: 2, out_degree: 1, node: B },
    { entity_id: "c", score: 0, in_degree: 3, out_degree: 0, node: null }
  ],
  took_ms: 2
};

function mountCentrality(props: Record<string, unknown> = {}) {
  return mount(CentralityPanel, {
    props: { kind: "pagerank", scope: "graph", data: CENTRALITY, ...props }
  });
}

describe("中心度面板", () => {
  it("排行：名次、名字、类型与分数；度是整数，比值留四位，太小的用科学计数", () => {
    const w = mountCentrality();
    const rows = w.findAll('[data-testid="graph-centrality-rows"] [data-row]');
    expect(rows).toHaveLength(3);
    expect(rows[0].text()).toContain("1");
    expect(rows[0].text()).toContain(A.name);
    expect(rows[0].text()).toContain("公司");
    expect(rows[0].text()).toContain("0.1235");
    expect(rows[1].text()).toContain("1.0e-5");
    // 没带节点行的退回 id
    expect(rows[2].text()).toContain("c");
    w.unmount();
    const degree = mountCentrality({ kind: "degree", data: { ...CENTRALITY, rows: [{ ...CENTRALITY.rows[0], score: 4 }] } });
    expect(degree.findAll('[data-testid="graph-centrality-rows"] [data-row]')[0].text()).toContain("4");
    degree.unmount();
  });

  it("点一行把那个实体交出去；切算法交出去；关闭交出去", async () => {
    const w = mountCentrality();
    await w.findAll('[data-testid="graph-centrality-rows"] button[data-row]')[1].trigger("click");
    expect(w.emitted("pick")).toEqual([["b"]]);
    const tabs = w.findAll('[role="tab"]');
    await tabs[2].trigger("click");
    expect(w.emitted("change-kind")).toEqual([["betweenness"]]);
    await w.find('[data-testid="graph-centrality-close"]').trigger("click");
    expect(w.emitted("close")).toHaveLength(1);
    w.unmount();
  });

  it("范围只对介数出现；子图上算的时候说明范围", async () => {
    const w = mountCentrality();
    expect(w.text()).not.toContain(S.graph.centralityScope);
    w.unmount();
    const between = mountCentrality({
      kind: "betweenness",
      scope: "focus",
      hops: 2,
      data: { ...CENTRALITY, kind: "betweenness", scope: "subgraph" }
    });
    expect(between.text()).toContain(S.graph.centralityScope);
    expect(between.text()).toContain(S.graph.scopeSubgraph(2));
    const scopeTabs = between.findAll('[role="tab"]').slice(3);
    expect(scopeTabs.map(t => t.text())).toEqual([S.graph.scopeGraph, S.graph.scopeFocus]);
    await scopeTabs[0].trigger("click");
    expect(between.emitted("change-scope")).toEqual([["graph"]]);
    between.unmount();
  });

  it("拒绝原因内联", () => {
    const w = mountCentrality({ data: null, error: S.err.graph_scope_required });
    expect(text(w, '[data-testid="graph-centrality-error"]')).toBe(S.err.graph_scope_required);
    w.unmount();
  });
});
