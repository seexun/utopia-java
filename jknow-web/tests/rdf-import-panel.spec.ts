/* 知识文库页「导入」对话框（RDF：一个文件可以同时带本体与实例数据）：
   选文件 → 预览分「本体」「实体数据」两块（只算不写）→ 点一次「导入」→ 后台任务
   跑完才报数；「导入记录」一行一次导入，可从记录里「重新导入」。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises, type VueWrapper } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { RdfImportDialog } from "@/views/jknow/knowledge/library/rdf-import-panel";
import type { RdfImportPlan, RdfImportView } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { toast } from "@/domain/toast";
import { localDateTime } from "@/domain/ui";

const m = vi.hoisted(() => ({
  preview: vi.fn(),
  apply: vi.fn(),
  list: vi.fn(),
  get: vi.fn(),
  retry: vi.fn()
}));
vi.mock("@/api/knowledge/imports", () => ({
  previewRdfImport: m.preview,
  applyRdfImport: m.apply,
  rdfImports: m.list,
  rdfImport: m.get,
  retryRdfImport: m.retry,
  importedCounts: vi.fn()
}));

const PLAN: RdfImportPlan = {
  filename: "kb.ttl",
  format: "turtle",
  triples: 42,
  ontology: {
    format: "turtle",
    triples: 42,
    classes: [
      {
        iri: "http://ex/Company",
        key: "company",
        label: "Company",
        has_description: true,
        disposition: "create"
      },
      {
        iri: "http://ex/Partner",
        key: "partner",
        label: "Partner",
        has_description: false,
        disposition: "update"
      }
    ],
    relations: [
      {
        iri: "http://ex/employs",
        key: "employs",
        label: "employs",
        has_description: true,
        disposition: "create",
        functional: true
      }
    ],
    attributes: [
      {
        iri: "http://ex/Revenue",
        key: "revenue",
        label: "Revenue",
        has_description: true,
        disposition: "key_taken",
        conflict_with: "http://ex/RevenueOld"
      }
    ],
    unprojected: [["http://ex/someAxiom", 3]],
    classes_without_description: 1,
    functional_relations: 1
  },
  entities: {
    entities: 6,
    entities_created: 4,
    entities_updated: 2,
    same_name: 1,
    untyped: 1,
    names_from_iri: 2,
    facts: 12,
    signature_breaks: 2,
    extra_types: 0,
    skipped: { unknown_predicate: 2, datatype_mismatch: 1 },
    unknown_classes: [["http://ex/Startup", 1]],
    unknown_predicates: [["http://ex/ceo", 2]],
    datatype_mismatches: [["http://ex/revenue", 1]]
  }
};

const row = (over: Partial<RdfImportView>): RdfImportView => ({
  id: "imp-1",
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
    entities: {
      entities_created: 4,
      entities_updated: 2,
      facts_new: 8,
      facts_existing: 1
    }
  }
});

let mounted: VueWrapper | null = null;
let queryClient: QueryClient | null = null;

function mountDialog() {
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  mounted = mount(RdfImportDialog, {
    props: { kbId: "kb1", open: true },
    global: { plugins: [ElementPlus, [VueQueryPlugin, { queryClient }]] }
  });
  return mounted;
}

// 对话框传送到 body 下：按钮、进度条都去 body 里找
const text = () => document.body.textContent ?? "";
const labelOf = (el: Element) => (el.textContent ?? "").trim();
const byId = (id: string) => document.body.querySelector(`[data-testid="${id}"]`);
/** Element Plus 的按钮（分段页签也是 button，但不带 .el-button，这样不混） */
const elButtons = (name: string) =>
  Array.from(document.body.querySelectorAll("button.el-button")).filter(
    b => labelOf(b) === name
  );
const tabs = (name: string) =>
  Array.from(document.body.querySelectorAll('[role="tab"]')).filter(
    b => labelOf(b) === name
  );
/** 警告行末尾的「(n)」：点开列名单。按出现顺序 = 本体的三条警告、实体的那一条 */
const toggles = () =>
  Array.from(document.body.querySelectorAll("button")).filter(b => labelOf(b) === "(1)");
async function click(target: Element | undefined | null) {
  expect(target, "要点的元素存在").toBeTruthy();
  target!.dispatchEvent(new MouseEvent("click", { bubbles: true }));
  await flushPromises();
}
/** 在选文件的输入框上放一个文件（不走系统文件框） */
async function pick(file: File) {
  const input = document.body.querySelector('input[type="file"]') as HTMLInputElement;
  Object.defineProperty(input, "files", { value: [file], configurable: true });
  input.dispatchEvent(new Event("change"));
  await flushPromises();
}

beforeEach(() => {
  localStorage.clear();
  localStorage.setItem("utopia.lang", "en");
  vi.clearAllMocks();
});
afterEach(() => {
  vi.useRealTimers();
  mounted?.unmount();
  mounted = null;
  queryClient?.clear();
  document.body.innerHTML = "";
});

describe("RDF 导入对话框：预览两块、导入、进度", () => {
  it("没选文件时说清能导什么；有预览看以后这句话让位，文件被清空了再回来", async () => {
    mountDialog();
    await flushPromises();
    // 标题只写「导入」：空态靠这两行说清收的是 RDF（格式一行，内容与上限一行）
    expect(text()).toContain(S.rdfImport.formats);
    expect(text()).toContain(S.rdfImport.scope);

    m.preview.mockResolvedValue(PLAN);
    await pick(new File(["x"], "kb.ttl"));
    expect(text()).not.toContain(S.rdfImport.formats);
    expect(text()).not.toContain(S.rdfImport.scope);

    // 读不了的文件被清空：错处亮出来，这两行跟着回来
    m.preview.mockRejectedValue(new Error("bad_rdf_file"));
    await pick(new File(["x"], "broken.ttl"));
    expect(text()).toContain("bad_rdf_file");
    expect(text()).toContain(S.rdfImport.formats);
    expect(text()).toContain(S.rdfImport.scope);
  });

  it("选文件即预览：本体与实体数据各一块，数字、警告、导不进的原因都在", async () => {
    m.preview.mockResolvedValue(PLAN);
    mountDialog();
    await flushPromises();
    const file = new File(["<http://ex/a> <http://ex/b> <http://ex/c> ."], "kb.ttl");
    await pick(file);
    expect(m.preview).toHaveBeenCalledWith("kb1", file);

    expect(text()).toContain(S.rdfImport.parsed("turtle", 42));
    expect(text()).toContain("kb.ttl");

    // 本体那一块
    expect(byId("rdf-import-ontology")).not.toBeNull();
    for (const key of ["company", "partner", "employs", "revenue"]) {
      expect(text()).toContain(key);
    }
    expect(text()).toContain(S.ontology.warnFunctional(1));
    expect(text()).toContain(S.ontology.warnNoDescription(1));
    expect(text()).toContain(S.ontology.warnKeyTaken(1));
    // 名单默认收着（计数在前，人想看再点开）：点开才知道键被谁占了
    expect(text()).not.toContain("RevenueOld");
    await click(toggles()[2]);
    expect(text()).toContain(S.rdfImport.takenBy("http://ex/RevenueOld"));
    expect(text()).toContain(S.rdfImport.disp.create);
    expect(text()).toContain(S.rdfImport.disp.update);
    expect(text()).toContain(S.rdfImport.disp.key_taken);
    expect(text()).toContain("http://ex/someAxiom");

    // 实体数据那一块
    expect(byId("rdf-import-entities")).not.toBeNull();
    expect(text()).toContain(S.rdfImport.createdN(4));
    expect(text()).toContain(S.rdfImport.updatedN(2));
    expect(text()).toContain(S.rdfImport.sameNameN(1));
    expect(text()).toContain(S.rdfImport.untypedN(1));
    expect(text()).toContain(S.rdfImport.skippedN(3));
    expect(text()).toContain(S.rdfImport.warnUnknownClass(1));
    expect(text()).toContain(S.rdfImport.warnSignature(2));
    expect(text()).toContain(S.rdfImport.warnSameName(1));
    expect(text()).toContain(S.rdfImport.reasons.unknown_predicate);
    expect(text()).toContain(S.rdfImport.reasons.datatype_mismatch);
    expect(text()).toContain("http://ex/ceo");
    // 点开过的那条变成了「收起」，所以这里取剩下的最后一条
    await click(toggles().at(-1));
    expect(text()).toContain("http://ex/Startup");
    expect(elButtons(S.rdfImport.apply)).toHaveLength(1);
  });

  it("文件里只有哪一层就只出哪一块", async () => {
    m.preview.mockResolvedValue({ ...PLAN, ontology: undefined });
    mountDialog();
    await flushPromises();
    await pick(new File(["x"], "kb.ttl"));
    expect(byId("rdf-import-ontology")).toBeNull();
    expect(byId("rdf-import-entities")).not.toBeNull();

    m.preview.mockResolvedValue({ ...PLAN, entities: undefined });
    await pick(new File(["x"], "only-ontology.ttl"));
    expect(byId("rdf-import-ontology")).not.toBeNull();
    expect(byId("rdf-import-entities")).toBeNull();
  });

  it("两层都没有：说没有可导入的内容，不给「导入」", async () => {
    m.preview.mockResolvedValue({ filename: "empty.ttl", format: "turtle", triples: 0 });
    mountDialog();
    await flushPromises();
    await pick(new File(["x"], "empty.ttl"));
    expect(text()).toContain(S.rdfImport.nothing);
    expect(byId("rdf-import-ontology")).toBeNull();
    expect(byId("rdf-import-entities")).toBeNull();
    expect(elButtons(S.rdfImport.apply)).toHaveLength(0);
  });

  it("解析不了：把错处亮出来，文件清空，没有「导入」", async () => {
    m.preview.mockRejectedValue(new Error("bad_rdf_file"));
    mountDialog();
    await flushPromises();
    await pick(new File(["x"], "kb.ttl"));
    expect(text()).toContain("bad_rdf_file");
    expect(text()).not.toContain("kb.ttl");
    expect(elButtons(S.rdfImport.apply)).toHaveLength(0);
    expect(elButtons(S.rdfImport.pick)).toHaveLength(1);
  });

  it("点一次「导入」：排后台任务，盯着进度跑到完成才报数", async () => {
    vi.useFakeTimers({
      toFake: ["setTimeout", "clearTimeout", "setInterval", "clearInterval"]
    });
    m.preview.mockResolvedValue(PLAN);
    m.apply.mockResolvedValue({ id: "imp-1" });
    m.get.mockResolvedValueOnce(
      row({ status: "running", progress_done: 1, progress_total: 2 })
    );
    m.get.mockResolvedValue(DONE);
    const success = vi.spyOn(toast, "success");
    const w = mountDialog();
    await flushPromises();
    await pick(new File(["x"], "kb.ttl"));
    await click(elButtons(S.rdfImport.apply)[0]);

    // 预览用的是同一个文件：落库前服务端会把它再算一遍
    expect(m.apply).toHaveBeenCalledWith("kb1", expect.any(File));
    expect(m.get).toHaveBeenCalledWith("kb1", "imp-1");
    // 没跑完：只有进度，不报数
    expect(byId("rdf-import-progress")).not.toBeNull();
    expect(text()).toContain(S.rdfImport.status.running);
    expect(text()).toContain(S.rdfImport.progress(1, 2));
    expect(success).not.toHaveBeenCalled();

    await vi.advanceTimersByTimeAsync(1500);
    await flushPromises();
    expect(m.get).toHaveBeenCalledTimes(2);
    expect(success).toHaveBeenCalledWith(S.rdfImport.done(3, 1, 6, 9));
    // 跑完进度条收走，预览也不在了
    expect(byId("rdf-import-progress")).toBeNull();
    expect(elButtons(S.rdfImport.apply)).toHaveLength(0);
    expect(w.emitted("changed")).toHaveLength(1);
  });

  it("导入失败：报错处，不报成功", async () => {
    m.preview.mockResolvedValue(PLAN);
    m.apply.mockResolvedValue({ id: "imp-1" });
    m.get.mockResolvedValue(row({ status: "failed", error: "disk full" }));
    const success = vi.spyOn(toast, "success");
    const error = vi.spyOn(toast, "error");
    const w = mountDialog();
    await flushPromises();
    await pick(new File(["x"], "kb.ttl"));
    await click(elButtons(S.rdfImport.apply)[0]);
    expect(error).toHaveBeenCalledWith("disk full");
    expect(success).not.toHaveBeenCalled();
    expect(byId("rdf-import-progress")).toBeNull();
    expect(w.emitted("changed")).toHaveLength(1);
  });
});

describe("RDF 导入对话框：导入记录", () => {
  const rows = {
    imports: [
      DONE,
      row({ id: "imp-2", filename: "other.nt", format: "turtle", status: "failed", error: "boom" }),
      row({ id: "imp-3", filename: "third.ttl", format: "turtle", status: "queued" })
    ]
  };

  it("一行一次导入；跑完的、失败的能「重新导入」，排队中的不能", async () => {
    m.list.mockResolvedValue(rows);
    mountDialog();
    await flushPromises();
    await click(tabs(S.rdfImport.tabHistory)[0]);
    expect(m.list).toHaveBeenCalledWith("kb1");
    expect(document.body.querySelectorAll("tbody tr")).toHaveLength(3);
    for (const part of [
      "kb.ttl",
      "other.nt",
      "third.ttl",
      S.rdfImport.status.done,
      S.rdfImport.status.failed,
      S.rdfImport.status.queued,
      S.rdfImport.by("admin", localDateTime(DONE.imported_at).slice(0, 16))
    ]) {
      expect(text()).toContain(part);
    }
    expect(elButtons(S.rdfImport.retry)).toHaveLength(2);
  });

  it("「重新导入」：用那条记录的原文再排一次，回到导入页盯着新任务", async () => {
    m.list.mockResolvedValue(rows);
    m.retry.mockResolvedValue({ id: "imp-4" });
    m.get.mockResolvedValue(row({ id: "imp-4", status: "queued" }));
    mountDialog();
    await flushPromises();
    await click(tabs(S.rdfImport.tabHistory)[0]);
    await click(elButtons(S.rdfImport.retry)[0]);
    expect(m.retry).toHaveBeenCalledWith("kb1", "imp-1");
    expect(m.get).toHaveBeenCalledWith("kb1", "imp-4");
    // 回到了导入页，进度条跟着新任务
    expect(tabs(S.rdfImport.tabImport)[0]!.getAttribute("aria-selected")).toBe("true");
    expect(byId("rdf-import-progress")).not.toBeNull();
    expect(text()).toContain(S.rdfImport.status.queued);
  });

  it("详情：失败的那条把错处亮出来", async () => {
    m.list.mockResolvedValue(rows);
    mountDialog();
    await flushPromises();
    await click(tabs(S.rdfImport.tabHistory)[0]);
    // 「详情」是链接样式的按钮，不是 el-button
    const details = Array.from(document.body.querySelectorAll("button")).filter(
      b => labelOf(b) === S.rdfImport.detail
    );
    await click(details[1]);
    expect(text()).toContain("boom");
  });

  it("还没导入过：说还没有，表格不出", async () => {
    m.list.mockResolvedValue({ imports: [] });
    mountDialog();
    await flushPromises();
    await click(tabs(S.rdfImport.tabHistory)[0]);
    expect(text()).toContain(S.rdfImport.noHistory);
    expect(document.body.querySelectorAll("tbody tr")).toHaveLength(0);
  });
});
