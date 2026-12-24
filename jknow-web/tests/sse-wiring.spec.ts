// W2 SSE 接线测试（任务 7）：六个读页正在用的 vue-query key 形态 × useKbEvents 的
// 事件→键映射，用**真实 QueryClient**（不 mock invalidateQueries）钉住「页面里
// 的 key 真被对应事件失效」。键形态逐字取自各页源码：
//   graph/index.vue   ["graph", kbId, focus, budget] / ["readiness", kbId] / ["me"]
//     entity-panel     ["entity", kbId, entityId] / ["evidence", factId]
//   search/index.vue  ["search", kbId, q]
//   ontology/index.vue ["ontology", kbId] / ["uniqueness", kbId] / ["rules", kbId]
//     side-panels      ["ontologyRegressions", kbId] / ["questionReport", kbId] / ["storedProposals", kbId]
//   review/index.vue  ["review", kbId, queueSel, page, types] / ["reviewHistory", kbId, page]
//     / ["reviewSummary", kbId] / ["kbOne", kbId] / ["ontology", kbId]
//   library/index.vue ["documents", kbId, selection, filter, graphFilter, page] / ["sources", kbId]
//     / ["extraction-drops", kbId]；sources-rail ["docCount", kbId]
//   mappings/index.vue ["mappings", kbId, status, q, page] / ["mappingRevisions", kbId, historyId]
//     / ["kbDataSources", kbId]
// 事件映射与旧仓 useKbEvents 同表：document→documents+graph；graph→graph+
// ontologyRegressions；review→review+mappings+ontologyRegressions；pending→pending+
// review；source→sources+documents+sourceRuns；alert→alerts。本仓自己加了两处：
// document 多带 extraction-drops（2026-12-23）——丢弃记录是抽取任务在后台一行一行写的，
// 点「抽取 / 重新抽取」那一刻的失效看不到后来写进去的行；不随事件刷，文库页的「丢弃 N 条」
// 要等下一次重取才出现。source 事件不带它（改来源不改丢弃记录）。
// source 多带 sourceRuns（2026-12-24，数据库来源上线）——同步结束发的就是 source，开着的
// 同步历史与状态条上的「失效 N」要跟着换。其余不在表上的键（me/search/
// readiness/docCount/entity/evidence/kbOne/reviewHistory/reviewSummary/questionReport/
// storedProposals/mappingRevisions/kbDataSources）不被事件失效——旧仓同口径（写路径的
// mutation 自带逐键 invalidate）。
//
// 收尾冲刺 T1（SSE fetch 化）：事件流改 fetch 流式读（EventSource 带不了
// Authorization 头），桩随嫁接——FakeEventSource 换 FakeEventStream（fetch 流桩）：
// emit 按 `event:<type>` 帧写入（后端同形）、drop 掉线（实现按退避自动重连，
// 重连成功即旧 emit("open")）、signal.aborted 即旧 source.closed。断言逐字保留。
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { mount } from "@vue/test-utils";
import { defineComponent, h, ref } from "vue";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { useKbEvents } from "@/composables/useKbEvents";
import { RECONNECT_MS } from "@/domain/eventStream";

const enc = new TextEncoder();

class FakeEventStream {
  static instances: FakeEventStream[] = [];
  /** 只在 fetch 桩开流时入册——一条 fetch 一条连接，恰好一次 */
  static open(
    url: string,
    signal: AbortSignal,
    controller: ReadableStreamDefaultController<Uint8Array>
  ) {
    FakeEventStream.instances.push(new FakeEventStream(url, signal, controller));
  }
  constructor(
    readonly url: string,
    readonly signal: AbortSignal,
    private readonly controller: ReadableStreamDefaultController<Uint8Array>
  ) {}
  /** 连接被实现关掉（让出/卸载）——旧 source.closed 的对等物 */
  get closed() {
    return this.signal.aborted;
  }
  /** 一个事件帧（后端线上同形：`event:` 冒号后无空格） */
  emit(type: string) {
    this.controller.enqueue(enc.encode(`event:${type}\ndata: {}\n\n`));
  }
  /** 掉线（=旧 emit("error")）：错误掉流，实现按退避自动重连 */
  drop() {
    this.controller.error(new Error("connection lost"));
  }
}

const sseFetch = vi.fn((input: unknown, init?: RequestInit) => {
  const body = new ReadableStream<Uint8Array>({
    // start 同步执行：mount 后立即可从 instances 取到这条连接（对等旧 new EventSource 的同步性）
    start: controller => FakeEventStream.open(String(input), init?.signal as AbortSignal, controller)
  });
  return Promise.resolve(
    new Response(body, {
      status: 200,
      headers: { "content-type": "text/event-stream" }
    })
  );
});

/** 页面键形态 → SSE 失效核对表（一个事件该失效哪些页键） */
const KB = "kb-a";

/** 六个读页正在用的键（形态逐字，kbId=kb-a） */
const PAGE_KEYS = {
  graphMain: ["graph", KB, null, 150] as const, // 图谱主数据（focus=null 档位 150）
  graphReady: ["readiness", KB] as const, // 图谱空状态（10s 自带 staleTime）
  search: ["search", KB, "热x"] as const, // 搜索结果
  ontology: ["ontology", KB] as const, // 本体页主数据（审核对齐卡共用）
  regressions: ["ontologyRegressions", KB] as const, // 本体回归面板
  questionReport: ["questionReport", KB] as const,
  storedProposals: ["storedProposals", KB] as const,
  reviewQueue: ["review", KB, "duplicates", 0, "any"] as const, // 审核队列（档+页+类型）
  reviewHistory: ["reviewHistory", KB, 0] as const,
  reviewSummary: ["reviewSummary", KB] as const,
  kbOne: ["kbOne", KB] as const, // 库详情（KbScope/各页共用）
  documents: ["documents", KB, "all", "", "", 0] as const, // 文库列表（作用域+名+态+页）
  sources: ["sources", KB] as const, // 来源栏
  sourceRuns: ["sourceRuns", KB, "s-1"] as const, // 同步历史（状态条上的「失效 N」是同一个键）
  docCount: ["docCount", KB] as const, // 来源栏计数
  drops: ["extraction-drops", KB] as const,
  entity: ["entity", KB, "e-1"] as const, // 实体侧栏
  evidence: ["evidence", "f-1"] as const, // 事实证据
  mappings: ["mappings", KB, "all", "", 0] as const, // 映射队列（档+词+页）
  mappingRevisions: ["mappingRevisions", KB, "m-1"] as const,
  kbDataSources: ["kbDataSources", KB] as const,
  pending: ["pending", KB] as const, // 对话确认卡
  me: ["me"] as const,
  alertsUnread: ["alerts", "unread"] as const,
  alertsList: ["alerts", "list", "", 0] as const
};

function setup() {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false, refetchOnWindowFocus: false } }
  });
  for (const key of Object.values(PAGE_KEYS)) client.setQueryData([...key], "seed");
  const Host = defineComponent({
    setup() {
      useKbEvents(ref(KB));
      return () => h("div");
    }
  });
  const wrapper = mount(Host, {
    global: { plugins: [[VueQueryPlugin, { queryClient: client }]] }
  });
  const source = FakeEventStream.instances.at(-1)!;
  const invalidated = (...keys: Array<readonly unknown[]>) =>
    keys.map(key => client.getQueryState([...key])?.isInvalidated === true);
  return {
    client,
    source,
    invalidated,
    unmount: () => wrapper.unmount()
  };
}

beforeEach(() => {
  vi.useFakeTimers();
  vi.stubGlobal("fetch", sseFetch);
  FakeEventStream.instances = [];
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("六个读页的键真被事件失效（接线核对表）", () => {
  it("document → 文库列表 + 图谱主数据 + 丢弃记录（readiness/me 不在事件表上）", async () => {
    const { source, invalidated, unmount } = setup();
    source.emit("document");
    await vi.advanceTimersByTimeAsync(300);
    expect(
      invalidated(PAGE_KEYS.documents, PAGE_KEYS.graphMain, PAGE_KEYS.drops)
    ).toEqual([true, true, true]);
    expect(invalidated(PAGE_KEYS.graphReady, PAGE_KEYS.me)).toEqual([false, false]);
    unmount();
  });

  it("graph → 图谱主数据 + 本体回归面板（search 不动）", async () => {
    const { source, invalidated, unmount } = setup();
    source.emit("graph");
    await vi.advanceTimersByTimeAsync(300);
    expect(invalidated(PAGE_KEYS.graphMain, PAGE_KEYS.regressions)).toEqual([true, true]);
    expect(invalidated(PAGE_KEYS.search, PAGE_KEYS.ontology)).toEqual([false, false]);
    unmount();
  });

  it("review → 审核队列 + 映射队列 + 本体回归（台账/总览/库详情不动）", async () => {
    const { source, invalidated, unmount } = setup();
    source.emit("review");
    await vi.advanceTimersByTimeAsync(300);
    expect(invalidated(PAGE_KEYS.reviewQueue, PAGE_KEYS.mappings, PAGE_KEYS.regressions)).toEqual([
      true,
      true,
      true
    ]);
    expect(
      invalidated(PAGE_KEYS.reviewHistory, PAGE_KEYS.reviewSummary, PAGE_KEYS.kbOne)
    ).toEqual([false, false, false]);
    unmount();
  });

  it("pending → 对话确认卡 + 审核队列", async () => {
    const { source, invalidated, unmount } = setup();
    source.emit("pending");
    await vi.advanceTimersByTimeAsync(300);
    expect(invalidated(PAGE_KEYS.pending, PAGE_KEYS.reviewQueue)).toEqual([true, true]);
    unmount();
  });

  it("source → 来源栏 + 文库列表 + 同步历史（docCount/drops 走写路径失效，不随 source 事件）", async () => {
    const { source, invalidated, unmount } = setup();
    source.emit("source");
    await vi.advanceTimersByTimeAsync(300);
    expect(invalidated(PAGE_KEYS.sources, PAGE_KEYS.documents, PAGE_KEYS.sourceRuns)).toEqual([
      true,
      true,
      true
    ]);
    expect(invalidated(PAGE_KEYS.docCount, PAGE_KEYS.drops)).toEqual([false, false]);
    unmount();
  });

  it("alert → 告警角标与列表（库事件流顺带送告警 #1028）", async () => {
    const { source, invalidated, unmount } = setup();
    source.emit("alert");
    await vi.advanceTimersByTimeAsync(300);
    expect(invalidated(PAGE_KEYS.alertsUnread, PAGE_KEYS.alertsList)).toEqual([true, true]);
    unmount();
  });

  it("重连补刷把六个页族的流覆盖键一次补齐（前缀去重，立即 flush）", async () => {
    const { client, source, invalidated, unmount } = setup();
    source.drop();
    // 退避到点自动重连，成功即旧 emit("open")——补刷不等普通事件的 300ms 合并窗口
    await vi.advanceTimersByTimeAsync(RECONNECT_MS);
    expect(
      invalidated(
        PAGE_KEYS.graphMain,
        PAGE_KEYS.documents,
        PAGE_KEYS.reviewQueue,
        PAGE_KEYS.mappings,
        PAGE_KEYS.regressions,
        PAGE_KEYS.pending,
        PAGE_KEYS.sources,
        PAGE_KEYS.drops,
        PAGE_KEYS.alertsUnread,
        PAGE_KEYS.alertsList
      )
    ).toEqual([true, true, true, true, true, true, true, true, true, true]);
    // 重连不等合并窗口（立即 flush）；非流键（me/ontology/questionReport/storedProposals/
    // reviewHistory/reviewSummary/kbOne/readiness/search/docCount/entity/evidence/
    // mappingRevisions/kbDataSources）仍不动
    expect(
      invalidated(
        PAGE_KEYS.me,
        PAGE_KEYS.ontology,
        PAGE_KEYS.questionReport,
        PAGE_KEYS.storedProposals,
        PAGE_KEYS.reviewHistory,
        PAGE_KEYS.reviewSummary,
        PAGE_KEYS.kbOne,
        PAGE_KEYS.graphReady,
        PAGE_KEYS.search,
        PAGE_KEYS.docCount,
        PAGE_KEYS.entity,
        PAGE_KEYS.evidence,
        PAGE_KEYS.mappingRevisions,
        PAGE_KEYS.kbDataSources
      )
    ).toEqual([false, false, false, false, false, false, false, false, false, false, false, false, false, false]);
    void client;
    unmount();
  });
});
