/* 「导入表格」对话框（知识库设置「数据导入」节的第二个入口）：一张表按映射落成实体与事实。
   选文件看表头 → 选实体类（能映射的列带出来，列名一样的自动对上）→ 选名称列（计划出来）
   → 逐列改去向 → 导入 → 盯着后台任务跑完。进度与收场提示同 RDF 导入（import-tracking），
   记录表与「重新导入」的接线在 tests/kb-settings-imports.spec.ts。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises, type VueWrapper } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { TableImportDialog } from "@/views/jknow/knowledge/kb-settings/table-import-dialog";
import type { RdfImportView, TableImportPlan, TableImportPreview } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { toast } from "@/domain/toast";

const m = vi.hoisted(() => ({
  preview: vi.fn(),
  apply: vi.fn(),
  get: vi.fn()
}));
vi.mock("@/api/knowledge/imports", () => ({
  previewTableImport: m.preview,
  applyTableImport: m.apply,
  rdfImport: m.get
}));

/** 没带映射：只有表的形状 */
const SHAPE: TableImportPreview = {
  filename: "companies.csv",
  format: "csv",
  sheets: [],
  sheet: null,
  header: ["name", "成立日期", "headcount", "供货"],
  sample_rows: [
    ["Acme", "2019", "1200", "BlueSea"],
    ["蓝海能源", "2020", "300", "Acme"]
  ],
  entity_types: [
    { key: "company", label: "公司" },
    { key: "person", label: "人物" }
  ]
};
/** 选了实体类：多出能映射的列（标签与 key 两种写法都有，考自动对上） */
const TARGETS = [
  { kind: "attribute" as const, key: "founded", label: "成立日期" },
  { kind: "attribute" as const, key: "headcount", label: null },
  { kind: "relation" as const, key: "supplies", label: "供货" }
];
const WITH_TARGETS: TableImportPreview = { ...SHAPE, targets: TARGETS };
const PLAN: TableImportPlan = {
  rows: 2,
  cells: 6,
  entities: 2,
  entities_created: 2,
  entities_matched: 0,
  entity_ambiguous: 0,
  objects_created: 1,
  facts: 6,
  attributes: 4,
  relations: 2,
  skipped: { value_mismatch: 1 },
  value_mismatches: [["成立日期", "去年", 3]],
  object_ambiguous_cells: [],
  object_not_found_cells: []
};
const WITH_PLAN: TableImportPreview = { ...WITH_TARGETS, plan: PLAN };
/** 两张工作表的工作簿 */
const BOOK: TableImportPreview = {
  ...SHAPE,
  filename: "book.xlsx",
  format: "xlsx",
  sheets: ["说明", "公司"],
  sheet: "说明",
  header: ["一句话"],
  sample_rows: [["这是一份说明"]]
};

const row = (over: Partial<RdfImportView>): RdfImportView => ({
  id: "imp-7",
  kind: "table",
  filename: "companies.csv",
  format: "csv",
  byte_size: 2048,
  status: "done",
  progress_done: 0,
  progress_total: 0,
  summary: {},
  imported_by_name: "admin",
  imported_at: "2026-12-15T08:00:00Z",
  ...over
});

let mounted: VueWrapper | null = null;
let queryClient: QueryClient | null = null;

function mountDialog(props: Record<string, unknown> = {}) {
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  mounted = mount(TableImportDialog, {
    props: { kbId: "kb1", open: true, ...props },
    global: { plugins: [ElementPlus, [VueQueryPlugin, { queryClient }]] }
  });
  return mounted;
}

const text = () => document.body.textContent ?? "";
const byId = (id: string) => document.body.querySelector(`[data-testid="${id}"]`);
const labelOf = (el: Element) => (el.textContent ?? "").trim();
const elButtons = (name: string) =>
  Array.from(document.body.querySelectorAll("button.el-button")).filter(
    b => labelOf(b) === name
  );
async function click(target: Element | undefined | null) {
  expect(target, "要点的元素存在").toBeTruthy();
  target!.dispatchEvent(new MouseEvent("click", { bubbles: true }));
  await flushPromises();
}
async function pick(file: File) {
  const input = document.body.querySelector('input[type="file"]') as HTMLInputElement;
  Object.defineProperty(input, "files", { value: [file], configurable: true });
  input.dispatchEvent(new Event("change"));
  await flushPromises();
}
/** 页面上带这个 data-testid 的那一个下拉（Element Plus 的 el-select） */
const select = (testid: string) =>
  mounted!.findAllComponents({ name: "ElSelect" }).find(
    c => c.attributes("data-testid") === testid
  );
/** 在下拉里选一个值 */
async function choose(testid: string, value: string) {
  const s = select(testid);
  expect(s, `下拉 ${testid} 在`).toBeTruthy();
  s!.vm.$emit("change", value);
  await flushPromises();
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

describe("导入表格：两步映射、计划、导入", () => {
  it("没选文件时说清收哪几种表；选了文件这句让位；读不出来的报错并清空", async () => {
    mountDialog();
    await flushPromises();
    expect(text()).toContain(S.tableImport.formats);

    m.preview.mockResolvedValue(SHAPE);
    await pick(new File(["x"], "companies.csv"));
    expect(text()).not.toContain(S.tableImport.formats);
    expect(text()).toContain("companies.csv");
    expect(byId("table-import-entity-type")).not.toBeNull();

    m.preview.mockRejectedValue(new Error("bad_table_file"));
    await pick(new File(["x"], "broken.xlsx"));
    expect(text()).toContain("bad_table_file");
    expect(text()).toContain(S.tableImport.formats);
  });

  it("选文件 → 实体类（列名一样的自动对上）→ 名称列（计划出来）→ 改一列 → 导入带上同一份映射", async () => {
    m.preview.mockImplementation(async (_kb: string, _file: File, form: Record<string, unknown>) => {
      const mapping = form.mapping as { name_column?: string | null } | undefined;
      if (!mapping) return SHAPE;
      return mapping.name_column ? WITH_PLAN : WITH_TARGETS;
    });
    m.apply.mockResolvedValue({ id: "imp-1" });
    mountDialog();
    await flushPromises();
    const file = new File(["x"], "companies.csv");
    await pick(file);
    // 第一步：只看表的形状
    expect(m.preview).toHaveBeenLastCalledWith("kb1", file, { sheet: undefined, mapping: undefined });
    expect(byId("table-import-columns")).toBeNull();
    // 数据长什么样：表头与前几行都摆出来（不只是第一行）
    const sample = byId("table-import-sample")!.textContent ?? "";
    for (const part of ["name", "成立日期", "headcount", "供货", "Acme", "2019", "蓝海能源", "300"]) {
      expect(sample).toContain(part);
    }
    expect(elButtons(S.rdfImport.apply)[0].disabled).toBe(true);

    // 选了实体类：能映射的列带出来，列名与标签 / key 一模一样的自动对上，其余不导
    await choose("table-import-entity-type", "company");
    expect(m.preview).toHaveBeenLastCalledWith(
      "kb1",
      file,
      expect.objectContaining({
        mapping: expect.objectContaining({ entity_type: "company", name_column: null })
      })
    );
    expect(byId("table-import-columns")).not.toBeNull();
    expect(select("table-import-target-成立日期")!.props("modelValue")).toBe("attribute:founded");
    expect(select("table-import-target-headcount")!.props("modelValue")).toBe("attribute:headcount");
    expect(select("table-import-target-供货")!.props("modelValue")).toBe("relation:supplies");
    expect(select("table-import-target-name")!.props("modelValue")).toBe("-");
    expect(byId("table-import-plan")).toBeNull();

    // 选了名称列：计划出来——行数、实体（新建 / 沿用 / 歧义 / 宾语新建）、事实、导不了的原因与名单
    await choose("table-import-name-column", "name");
    expect(m.preview).toHaveBeenLastCalledWith(
      "kb1",
      file,
      expect.objectContaining({
        mapping: expect.objectContaining({ entity_type: "company", name_column: "name" })
      })
    );
    expect(byId("table-import-plan")).not.toBeNull();
    const planText = byId("table-import-plan")!.textContent ?? "";
    expect(planText).toContain(S.tableImport.rowsN(2));
    expect(planText).toContain(S.rdfImport.createdN(2));
    expect(planText).toContain(S.tableImport.objectsN(1));
    expect(planText).toContain(S.tableImport.attributesN(4));
    expect(planText).toContain(S.tableImport.relationsN(2));
    expect(byId("table-import-reason-value_mismatch")!.textContent).toContain("×1");
    expect(byId("table-import-reason-value_mismatch")!.textContent).toContain(
      S.tableImport.cell("成立日期", "去年", 3)
    );
    // 名称列不给选去向：它就是名字
    expect(select("table-import-target-name")).toBeUndefined();
    expect(elButtons(S.rdfImport.apply)[0].disabled).toBe(false);

    // 改一列不导：再预览一遍，这一列的 target 是 null
    await choose("table-import-target-headcount", "-");
    expect(m.preview).toHaveBeenLastCalledWith(
      "kb1",
      file,
      expect.objectContaining({
        mapping: expect.objectContaining({
          columns: [
            { column: "name", target: null },
            { column: "成立日期", target: { kind: "attribute", key: "founded" } },
            { column: "headcount", target: null },
            { column: "供货", target: { kind: "relation", key: "supplies" } }
          ]
        })
      })
    );

    // 导入：带着看过的那份映射（排完队就盯那条记录）
    m.get.mockResolvedValue(row({ id: "imp-1", status: "queued" }));
    await click(elButtons(S.rdfImport.apply)[0]);
    expect(m.apply).toHaveBeenCalledWith("kb1", file, {
      entity_type: "company",
      name_column: "name",
      sheet: null,
      columns: [
        { column: "name", target: null },
        { column: "成立日期", target: { kind: "attribute", key: "founded" } },
        { column: "headcount", target: null },
        { column: "供货", target: { kind: "relation", key: "supplies" } }
      ]
    });
    expect(byId("table-import-plan")).toBeNull();
  });

  it("有多张工作表：换一张就换表头，名称列与各列的去向从头来", async () => {
    const company: TableImportPreview = {
      ...SHAPE,
      filename: "book.xlsx",
      format: "xlsx",
      sheets: ["说明", "公司"],
      sheet: "公司"
    };
    m.preview.mockImplementation(async (_kb: string, _file: File, form: { sheet?: string }) =>
      form.sheet === "公司" ? company : BOOK
    );
    mountDialog();
    await flushPromises();
    await pick(new File(["x"], "book.xlsx"));
    expect(select("table-import-sheet")).toBeTruthy();
    expect(text()).toContain("一句话");
    expect(text()).not.toContain("成立日期");
    expect(byId("table-import-sample")!.textContent).toContain("这是一份说明");

    await choose("table-import-sheet", "公司");
    expect(m.preview).toHaveBeenLastCalledWith("kb1", expect.any(File), {
      sheet: "公司",
      mapping: undefined
    });
    expect(text()).toContain("成立日期");
    expect(text()).not.toContain("一句话");
    expect(byId("table-import-sample")!.textContent).toContain("Acme");
    expect(select("table-import-name-column")!.props("modelValue")).toBeNull();
  });

  it("计划里真有东西才点得动「导入」：一行都导不了就点不动", async () => {
    m.preview.mockImplementation(async (_kb: string, _file: File, form: Record<string, unknown>) => {
      const mapping = form.mapping as { name_column?: string | null } | undefined;
      if (!mapping) return SHAPE;
      if (!mapping.name_column) return WITH_TARGETS;
      return {
        ...WITH_PLAN,
        plan: { ...PLAN, entities_created: 0, objects_created: 0, facts: 0, attributes: 0, relations: 0 }
      };
    });
    mountDialog();
    await flushPromises();
    await pick(new File(["x"], "companies.csv"));
    await choose("table-import-entity-type", "company");
    await choose("table-import-name-column", "name");
    expect(byId("table-import-plan")).not.toBeNull();
    expect(elButtons(S.rdfImport.apply)[0].disabled).toBe(true);
  });

  it("点「取消」：文件与映射都收走，回到空态", async () => {
    m.preview.mockResolvedValue(SHAPE);
    mountDialog();
    await flushPromises();
    await pick(new File(["x"], "companies.csv"));
    await click(elButtons(S.rdfImport.cancel)[0]);
    expect(text()).not.toContain("companies.csv");
    expect(text()).toContain(S.tableImport.formats);
  });
});

describe("导入表格：盯着一条记录", () => {
  it("带着要盯的记录打开：进度到完成，报导入的数、通知外面", async () => {
    vi.useFakeTimers({
      toFake: ["setTimeout", "clearTimeout", "setInterval", "clearInterval"]
    });
    m.get.mockResolvedValueOnce(
      row({ status: "running", progress_done: 1, progress_total: 4 })
    );
    m.get.mockResolvedValue(
      row({
        summary: {
          entities: { entities_created: 6, entities_updated: 0, facts_new: 9, facts_existing: 0 }
        }
      })
    );
    const success = vi.spyOn(toast, "success");
    const w = mountDialog({ trackId: "imp-7" });
    await flushPromises();
    expect(m.get).toHaveBeenCalledWith("kb1", "imp-7");
    expect(byId("import-progress")).not.toBeNull();
    expect(text()).toContain(S.rdfImport.progress(1, 4));
    expect(success).not.toHaveBeenCalled();

    await vi.advanceTimersByTimeAsync(1500);
    await flushPromises();
    expect(success).toHaveBeenCalledWith(S.tableImport.done(6, 9));
    expect(w.emitted("changed")).toHaveLength(1);
    expect(byId("import-progress")).toBeNull();
    expect(text()).toContain(S.tableImport.formats);
  });

  it("跑挂了：报错处，不报成功", async () => {
    m.get.mockResolvedValue(
      row({
        status: "failed",
        error: "too_many_rows",
        summary: {}
      })
    );
    const success = vi.spyOn(toast, "success");
    const error = vi.spyOn(toast, "error");
    mountDialog({ trackId: "imp-7" });
    await flushPromises();
    expect(error).toHaveBeenCalledWith("too_many_rows");
    expect(success).not.toHaveBeenCalled();
  });
});
