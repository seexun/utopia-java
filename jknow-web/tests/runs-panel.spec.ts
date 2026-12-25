/* 同步历史面板：一行是一次同步的账。文档类来源列新增 / 更新的文档数；数据库来源（V0127）同步的
   是实体，列新增 / 更新 / 失效的实体数——它的文档计数装的也是实体数，同一笔账不列两遍。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises, type VueWrapper } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { RunsPanel } from "@/views/jknow/knowledge/library/runs-panel";
import type { SyncRun } from "@/api/knowledge/types";
import { localDateTime } from "@/domain/ui";
import { S } from "@/i18n";

const { runsMock } = vi.hoisted(() => ({ runsMock: vi.fn() }));
vi.mock("@/api/knowledge/sources", () => ({
  sourceRuns: runsMock,
  sources: vi.fn(),
  syncSource: vi.fn(),
  sourceToken: vi.fn(),
  rotateSourceToken: vi.fn()
}));

const run = (over: Partial<SyncRun> = {}): SyncRun => ({
  id: "r1",
  started_at: "2026-12-24T06:04:15Z",
  finished_at: "2026-12-24T06:04:18Z",
  status: "ok",
  created_docs: 0,
  updated_docs: 0,
  created_entities: 0,
  updated_entities: 0,
  removed_entities: 0,
  detail: null,
  error: null,
  ...over
});
const TABLE_DETAIL = {
  tables: [
    {
      table: "public.supplier",
      created: 3,
      updated: 2,
      removed: 5,
      relations: 0,
      objects_created: 0,
      object_not_found: 0,
      object_ambiguous: 0,
      value_mismatch: 0,
      row_without_name: 0
    }
  ]
};

let mounted: VueWrapper | null = null;
let queryClient: QueryClient | null = null;

function mountPanel(runs: SyncRun[]) {
  runsMock.mockResolvedValue({ runs });
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const el = document.createElement("div");
  document.body.appendChild(el);
  mounted = mount(RunsPanel, {
    props: { kbId: "kb1", sourceId: "s1" },
    global: { plugins: [ElementPlus, [VueQueryPlugin, { queryClient }]] },
    attachTo: el
  });
  return mounted;
}

beforeEach(() => {
  localStorage.clear();
  localStorage.setItem("utopia.lang", "en");
  vi.clearAllMocks();
});
afterEach(() => {
  mounted?.unmount();
  mounted = null;
  queryClient?.clear();
  document.body.innerHTML = "";
});

/** 一次同步的那一行：时间 + 账（各段用「·」隔开） */
const lineOf = (i = 0) =>
  document.body.querySelectorAll(".px-4 > div")[i]?.textContent ?? "";

describe("同步历史面板", () => {
  it("还没有同步过：说没有记录", async () => {
    mountPanel([]);
    await flushPromises();
    expect(document.body.textContent).toContain(S.library.noRuns);
  });

  it("文档类来源：列新增 / 更新的文档数", async () => {
    mountPanel([run({ created_docs: 4, updated_docs: 2 })]);
    await flushPromises();
    expect(lineOf()).toBe(
      localDateTime(run().started_at) + S.library.runNew(4) + " · " + S.library.runUpdated(2)
    );
  });

  it("数据库来源：列新增 / 更新 / 失效的实体数，同一笔账不按文档再列一遍", async () => {
    // 它的文档计数与实体计数是同一组数：只列一遍
    mountPanel([
      run({
        created_docs: 3,
        updated_docs: 2,
        created_entities: 3,
        updated_entities: 2,
        removed_entities: 5,
        detail: TABLE_DETAIL
      })
    ]);
    await flushPromises();
    expect(lineOf()).toBe(
      localDateTime(run().started_at) +
        S.dbSource.createdN(3) +
        " · " +
        S.dbSource.updatedN(2) +
        " · " +
        S.library.runRemoved(5)
    );
  });

  it("什么都没变：说无变化；失败的带着错因", async () => {
    mountPanel([
      run({ detail: TABLE_DETAIL }),
      run({ id: "r0", started_at: "2026-12-24T05:00:00Z", status: "failed", error: "null_key" })
    ]);
    await flushPromises();
    const text = document.body.textContent ?? "";
    expect(text).toContain(S.library.runNothing);
    expect(text).toContain("null_key");
  });
});
