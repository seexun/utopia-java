/* 知识库设置「数据导入」节（RDF 与表格两个导入的入口；RDF 那个 2026-12-15 从文库页头挪来——文库页的一行是
   一篇文档，导进来的本体与实体在文档表里看不见，入口在、结果不在）：
   左栏一节；节标题行的「导入 RDF」是写动作（只读成员不给）；下面是导入记录表——一行一次
   导入，跑完 / 失败 / 被重建清掉的能「重新导入」（排一个新任务，打开对话框盯着它），每行
   都有「详情」。对话框自己的流程在 tests/rdf-import-panel.spec.ts。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises } from "@vue/test-utils";
import { createRouter, createMemoryHistory, type Router } from "vue-router";
import { VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { queryClient } from "@/store/knowledge/query";
import { store as globalPinia } from "@/store/knowledge";
import KbSettings from "@/views/jknow/knowledge/kb-settings/index.vue";
import Pagination from "@/components/Pagination/index.vue";
import type { RdfImportView } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { localDateTime } from "@/domain/ui";
import { importEntitiesCell, importVocabularyCell } from "@/views/jknow/knowledge/kb-settings/rdf-import-panel";

const m = vi.hoisted(() => ({
  kbDetail: vi.fn(),
  updateKb: vi.fn(),
  deleteKb: vi.fn(),
  kbMembers: vi.fn(),
  setKbMember: vi.fn(),
  removeKbMember: vi.fn(),
  kbAudit: vi.fn(),
  orgUsers: vi.fn(),
  failedJobs: vi.fn(),
  requeueJobs: vi.fn(),
  list: vi.fn(),
  get: vi.fn(),
  retry: vi.fn()
}));
// 与 w2-settings-writes.spec 同一套桩：本文件只看「数据导入」这一节
vi.mock("@/api/knowledge/kbs", () => ({
  kbDetail: m.kbDetail,
  updateKb: m.updateKb,
  deleteKb: m.deleteKb,
  kbMembers: m.kbMembers,
  setKbMember: m.setKbMember,
  removeKbMember: m.removeKbMember,
  kbAudit: m.kbAudit
}));
vi.mock("@/api/knowledge/workspaces", () => ({ orgUsers: m.orgUsers }));
vi.mock("@/api/knowledge/alerts", () => ({
  failedJobs: m.failedJobs,
  requeueJobs: m.requeueJobs
}));
vi.mock("@/api/knowledge/imports", () => ({
  previewRdfImport: vi.fn(),
  applyRdfImport: vi.fn(),
  rdfImports: m.list,
  rdfImport: m.get,
  previewTableImport: vi.fn(),
  applyTableImport: vi.fn(),
  retryRdfImport: m.retry,
  importedCounts: vi.fn()
}));

const kbRow = {
  id: "kb1",
  name: "General",
  description: "demo",
  visibility: "restricted" as const,
  is_default: false,
  materialize_inferences: false,
  auto_type_resolution: false,
  governance: false,
  governance_since: null,
  inference_interval_minutes: 60,
  last_inference_at: null,
  ontology_lang: "en" as const,
  extraction_kinds: [],
  extraction_scope: null,
  my_role: "owner" as const
};

const row = (over: Partial<RdfImportView>): RdfImportView => ({
  id: "imp-1",
  kind: "rdf",
  filename: "kb.ttl",
  format: "turtle",
  byte_size: 2048,
  status: "done",
  progress_done: 0,
  progress_total: 0,
  summary: {},
  imported_by_name: "admin",
  imported_at: "2026-12-15T08:00:00Z",
  ...over
});
const DONE = row({
  summary: {
    classes_created: 3,
    classes_updated: 1,
    entities: { entities_created: 4, entities_updated: 2, facts_new: 8, facts_existing: 1 }
  }
});
const ROWS = {
  imports: [
    DONE,
    row({ id: "imp-2", filename: "other.nt", status: "failed", error: "boom" }),
    row({ id: "imp-3", filename: "third.ttl", status: "queued" })
  ]
};

let mounted: ReturnType<typeof mount> | null = null;
let el: HTMLElement | null = null;
let router: Router | null = null;

async function mountSettingsAs(myRole: "viewer" | "editor" | "owner") {
  m.kbDetail.mockResolvedValue({ ...kbRow, my_role: myRole });
  // pinia 全局单例跨用例残留（utopia-kb）：按这一例的角色铺底——写入口的闸读的是这里的 my_role
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  (globalPinia.state.value as any)["utopia-kb"] = {
    kbId: "kb1",
    workspaceId: "ws1",
    kbDetail: { id: "kb1", my_role: myRole, name: "Demo KB" },
    loading: false
  };
  router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/kb/:kbId/settings", component: KbSettings },
      { path: "/:pathMatch(.*)*", component: { template: "<div/>" } }
    ]
  });
  el = document.createElement("div");
  document.body.appendChild(el);
  await router.push("/kb/kb1/settings");
  await router.isReady();
  mounted = mount(KbSettings, {
    global: {
      plugins: [ElementPlus, globalPinia, router, [VueQueryPlugin, { queryClient }]],
      components: { Pagination }
    },
    attachTo: el!
  });
  await flushPromises();
  // 左栏点进「数据导入」节
  const nav = mounted!.findAll("nav button").find(b => b.text().trim() === S.kbset.imports);
  expect(nav, "左栏有「数据导入」一节").toBeTruthy();
  await nav!.trigger("click");
  await flushPromises();
  return mounted!;
}

/** 整词等于这个标签的按钮（页面上叫这个名字的只有节标题行那一个） */
const named = (label: string) =>
  Array.from(document.body.querySelectorAll("button")).filter(
    b => (b.textContent ?? "").trim() === label
  );
/** 表体的行。el-table 会把列里的按钮另渲染一份到 .hidden-columns（不可见、拿不到行数据）——
 *  只认表体里的 */
const bodyRows = () => Array.from(document.querySelectorAll(".el-table__body tr.el-table__row"));
/** 表体每一行的按钮文字，按行 */
const rowActions = () =>
  bodyRows().map(tr =>
    Array.from(tr.querySelectorAll("button"))
      .map(b => (b.textContent ?? "").trim())
      .filter(Boolean)
  );
/** 表体里文字是这个的按钮（跳过 .hidden-columns 那一份） */
const rowButtons = (label: string) =>
  bodyRows()
    .map(tr => Array.from(tr.querySelectorAll("button")))
    .flat()
    .filter(b => (b.textContent ?? "").trim() === label);
/** 导入对话框自己的面板。页面上还有 Element Plus 的隐藏弹窗（「添加成员」）也带
 *  role="dialog" 且内容为空——按面板类名找，不认第一个 role=dialog */
const dialog = () =>
  document.body.querySelector('.dialog-panel[role="dialog"]') as HTMLElement | null;
async function click(target: Element | undefined | null) {
  expect(target, "要点的元素存在").toBeTruthy();
  target!.dispatchEvent(new MouseEvent("click", { bubbles: true }));
  await flushPromises();
}

beforeEach(() => {
  localStorage.clear();
  localStorage.setItem("utopia.lang", "en");
  queryClient.clear();
  vi.clearAllMocks();
  m.failedJobs.mockResolvedValue({ failed: 0 });
  m.list.mockResolvedValue({ imports: [] });
});

afterEach(() => {
  vi.useRealTimers();
  mounted?.unmount();
  el?.remove();
  mounted = null;
  el = null;
  router = null;
  document.body.innerHTML = "";
});

describe("设置页「数据导入」节：记录表", () => {
  it("左栏排在「成员」和「活动」之间", async () => {
    const w = await mountSettingsAs("owner");
    const labels = w.findAll("nav button").map(b => b.text().trim());
    expect(labels).toEqual([
      S.kbset.general,
      S.kbset.members,
      S.kbset.imports,
      S.kbset.activity,
      S.kbset.danger
    ]);
  });

  it("一行一次导入：文件、状态、两部分的计数、谁什么时候导的", async () => {
    m.list.mockResolvedValue(ROWS);
    await mountSettingsAs("owner");
    expect(m.list).toHaveBeenCalledWith("kb1");
    expect(bodyRows()).toHaveLength(3);
    const text = document.body.textContent ?? "";
    for (const part of [
      "kb.ttl",
      "other.nt",
      "third.ttl",
      S.rdfImport.status.done,
      S.rdfImport.status.failed,
      S.rdfImport.status.queued,
      // 本体一格的第一段：类 +3 新建 / ~1 更新
      "+3 / ~1",
      S.rdfImport.by("admin", localDateTime(DONE.imported_at).slice(0, 16))
    ]) {
      expect(text).toContain(part);
    }
  });

  it("「重新导入」：跑完的、失败的能给，排队中的不给；每行都有「详情」", async () => {
    m.list.mockResolvedValue(ROWS);
    await mountSettingsAs("owner");
    expect(rowActions()).toEqual([
      [S.rdfImport.retry, S.rdfImport.detail],
      [S.rdfImport.retry, S.rdfImport.detail],
      [S.rdfImport.detail]
    ]);
  });

  it("点「重新导入」：用那条记录的原文再排一次，对话框打开、盯着新任务的进度", async () => {
    m.list.mockResolvedValue(ROWS);
    m.retry.mockResolvedValue({ id: "imp-4" });
    m.get.mockResolvedValue(row({ id: "imp-4", status: "queued" }));
    await mountSettingsAs("owner");
    await click(rowButtons(S.rdfImport.retry)[0]);
    expect(m.retry).toHaveBeenCalledWith("kb1", "imp-1");
    expect(m.get).toHaveBeenCalledWith("kb1", "imp-4");
    expect(dialog()).not.toBeNull();
    expect(dialog()!.textContent).toContain(S.rdfImport.title);
    expect(dialog()!.querySelector('[data-testid="import-progress"]')).not.toBeNull();
  });

  it("详情：失败的那条把错处亮出来；关掉就收走", async () => {
    m.list.mockResolvedValue(ROWS);
    await mountSettingsAs("viewer");
    await click(rowButtons(S.rdfImport.detail)[1]);
    expect(dialog()!.textContent).toContain("boom");
    await click(dialog()!.querySelector(`button[aria-label="${S.ui.close}"]`));
    expect(dialog()).toBeNull();
  });

  it("表格导入的记录：文件名前是类型标签，本体一格是「—」；「重新导入」打开的是表格那个对话框", async () => {
    const TABLED = row({
      id: "imp-9",
      kind: "table",
      filename: "companies.csv",
      format: "csv",
      summary: {
        entities: { entities_created: 6, entities_updated: 0, facts_new: 9, facts_existing: 0 }
      },
      mapping: { entity_type: "company", name_column: "name", sheet: null, columns: [] }
    });
    m.list.mockResolvedValue({ imports: [TABLED] });
    m.retry.mockResolvedValue({ id: "imp-10" });
    m.get.mockResolvedValue(row({ id: "imp-10", status: "queued" }));
    await mountSettingsAs("owner");
    const body = document.body.querySelector(".el-table__body")!.textContent ?? "";
    expect(body).toContain(S.tableImport.tag);
    expect(body).toContain(S.rdfImport.status.done);
    expect(body).toContain("6");
    // 本体那一格：这次没动本体
    expect(importVocabularyCell(TABLED)).toBe("—");
    expect(importEntitiesCell(TABLED)).toBe(`${S.rdfImport.entityCount} 6 · ${S.rdfImport.factCount} 9`);

    await click(rowButtons(S.rdfImport.retry)[0]);
    expect(m.retry).toHaveBeenCalledWith("kb1", "imp-9");
    expect(dialog()).not.toBeNull();
    expect(dialog()!.textContent).toContain(S.tableImport.title);
    expect(dialog()!.textContent).not.toContain(S.rdfImport.title);
    expect(dialog()!.querySelector('[data-testid="import-progress"]')).not.toBeNull();
  });

  it("详情里的表格导入：映射（类 · 名称列 · 工作表）、行数、没导的原因与名单", async () => {
    m.list.mockResolvedValue({
      imports: [
        row({
          kind: "table",
          mapping: { entity_type: "company", name_column: "name", sheet: "公司", columns: [] },
          summary: {
            entities: { entities_created: 3, entities_updated: 0, facts_new: 4, facts_existing: 0 },
            table: {
              rows: 4,
              cells: 6,
              entities: 3,
              entities_created: 3,
              entities_matched: 0,
              entity_ambiguous: 0,
              objects_created: 0,
              facts: 4,
              attributes: 4,
              relations: 0,
              skipped: { row_without_name: 1, value_mismatch: 2 },
              value_mismatches: [["founded", "not-a-year", 4]],
              object_ambiguous_cells: [],
              object_not_found_cells: []
            }
          }
        })
      ]
    });
    await mountSettingsAs("viewer");
    await click(rowButtons(S.rdfImport.detail)[0]);
    const detail = dialog()!.textContent ?? "";
    expect(detail).toContain("company · name · 公司");
    expect(detail).toContain(S.tableImport.reasons.row_without_name);
    expect(detail).toContain(S.tableImport.cell("founded", "not-a-year", 4));
    expect(detail).not.toContain(S.rdfImport.statementCount);
  });

  it("还没导入过：表格说还没有，没有行，分页条不出", async () => {
    m.list.mockResolvedValue({ imports: [] });
    await mountSettingsAs("owner");
    expect(document.body.textContent).toContain(S.rdfImport.noHistory);
    expect(bodyRows()).toHaveLength(0);
    const pager = document.querySelector(".pagination-container") as HTMLElement | null;
    expect(pager).not.toBeNull();
    expect(pager!.style.display).toBe("none");
  });

  it("有排队或跑着的记录：表每 1.5 秒看一眼；都停了就不轮询", async () => {
    vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout", "setInterval", "clearInterval"] });
    m.list.mockResolvedValue(ROWS);
    await mountSettingsAs("owner");
    const first = m.list.mock.calls.length;
    await vi.advanceTimersByTimeAsync(1500);
    await flushPromises();
    expect(m.list.mock.calls.length).toBeGreaterThan(first);

    // 最后一条也跑完了：再刷进来一次全停的，之后不再轮询
    m.list.mockResolvedValue({ imports: [DONE] });
    await vi.advanceTimersByTimeAsync(1500);
    await flushPromises();
    await vi.advanceTimersByTimeAsync(1500);
    await flushPromises();
    const settled = m.list.mock.calls.length;
    await vi.advanceTimersByTimeAsync(6000);
    await flushPromises();
    expect(m.list.mock.calls.length).toBe(settled);
  });
});

describe("「导入 RDF」与「重新导入」是写动作", () => {
  it("点「导入 RDF」：对话框打开，是全新的一次——先选文件，没有进度条", async () => {
    m.list.mockResolvedValue({ imports: [] });
    await mountSettingsAs("owner");
    expect(named(S.rdfImport.title)).toHaveLength(1);
    await click(named(S.rdfImport.title)[0]);
    expect(dialog()).not.toBeNull();
    expect(dialog()!.textContent).toContain(S.rdfImport.title);
    expect(dialog()!.textContent).toContain(S.rdfImport.pick);
    expect(dialog()!.querySelector('[data-testid="import-progress"]')).toBeNull();
    expect(m.get).not.toHaveBeenCalled();
  });

  it("viewer：节标题行不给两个导入入口，行里只留「详情」", async () => {
    m.list.mockResolvedValue(ROWS);
    await mountSettingsAs("viewer");
    expect(named(S.rdfImport.title)).toHaveLength(0);
    expect(named(S.tableImport.title)).toHaveLength(0);
    expect(rowActions()).toEqual([[S.rdfImport.detail], [S.rdfImport.detail], [S.rdfImport.detail]]);
  });

  it("editor：两个入口都给", async () => {
    m.list.mockResolvedValue(ROWS);
    await mountSettingsAs("editor");
    expect(named(S.rdfImport.title)).toHaveLength(1);
    expect(named(S.tableImport.title)).toHaveLength(1);
    expect(rowButtons(S.rdfImport.retry)).toHaveLength(2);
  });

  it("点「导入表格」：打开的是表格那个对话框——先选文件，没有进度条", async () => {
    m.list.mockResolvedValue({ imports: [] });
    await mountSettingsAs("owner");
    await click(named(S.tableImport.title)[0]);
    expect(dialog()).not.toBeNull();
    expect(dialog()!.textContent).toContain(S.tableImport.title);
    expect(dialog()!.textContent).toContain(S.tableImport.formats);
    expect(dialog()!.querySelector('[data-testid="import-progress"]')).toBeNull();
    expect(m.get).not.toHaveBeenCalled();
  });
});
