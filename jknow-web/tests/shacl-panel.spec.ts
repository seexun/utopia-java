/* 约束校验面板（本体页左栏「约束校验」）：标题行（校验按钮 + 上次校验 + 两份可下载的 RDF）、
   形状文档表、结果表（按状态与严重度筛、接受一处）。本体页的接线（左栏入口、主区渲染）
   用源码文本钉住——整页挂载要桩的接口太多，这里只挂面板。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises, RouterLinkStub, type VueWrapper } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { ShaclPanel } from "@/views/jknow/knowledge/ontology/shacl-panel";
import type { ShaclResult, ShaclSummary } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { localDateTime } from "@/domain/ui";

const m = vi.hoisted(() => ({
  request: vi.fn(),
  summary: vi.fn(),
  validate: vi.fn(),
  results: vi.fn(),
  accept: vi.fn(),
  shapesDoc: vi.fn(),
  reportDoc: vi.fn(),
  saveAs: vi.fn()
}));
vi.mock("@/api/knowledge/client", () => ({ http: { request: m.request } }));
vi.mock("@/api/knowledge/shacl", () => ({
  shaclSummary: m.summary,
  shaclValidate: m.validate,
  shaclResults: m.results,
  shaclAccept: m.accept,
  shaclShapesDoc: m.shapesDoc,
  shaclReportDoc: m.reportDoc
}));
vi.mock("file-saver", () => ({ saveAs: m.saveAs }));

const AT = "2026-12-17T01:00:00Z";

const summary = (over: Partial<ShaclSummary> = {}): ShaclSummary => ({
  state: {
    attempted_at: AT,
    validated_at: AT,
    conforms: false,
    took_ms: 12,
    new_detected: 2,
    resolved: 0,
    error: null
  },
  shapes: [{ import_id: "imp-1", filename: "shapes.ttl", count: 5 }],
  open: { violation: 1, warning: 1, info: 0 },
  ...over
});

const result = (over: Partial<ShaclResult>): ShaclResult => ({
  id: "v-1",
  severity: "violation",
  focus: "http://ex/data#acme",
  path: "http://ex/vocab#founded",
  source_shape: "_:imp-1-s1",
  value: null,
  value_kind: null,
  message: "公司必须有成立年份",
  component: "MinCountConstraintComponent",
  entity_id: "e-1",
  entity_name: "星辰智造",
  shape_import_id: "imp-1",
  status: "open",
  first_detected_at: AT,
  last_detected_at: AT,
  resolved_at: null,
  ...over
});

const OPEN_QUERY = { status: "open", severity: null, limit: 50, offset: 0 };

let mounted: VueWrapper | null = null;
let queryClient: QueryClient | null = null;

function mountPanel(props: Record<string, unknown> = {}) {
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  mounted = mount(ShaclPanel, {
    props: { kbId: "kb1", canEdit: true, ...props },
    global: {
      plugins: [ElementPlus, [VueQueryPlugin, { queryClient }]],
      stubs: { RouterLink: RouterLinkStub }
    }
  });
  return mounted;
}

const byId = (id: string) => mounted!.find(`[data-testid="${id}"]`);
const all = (id: string) => mounted!.findAll(`[data-testid="${id}"]`);
const rows = () => all("shacl-result");
const text = () => mounted!.text();
const buttons = (label: string) => mounted!.findAll("button").filter(b => b.text() === label);
/** 标题行右段的那两个按钮（形状文档 / 校验报告）：testid 落在 el-button 的根上 */
const downloadButton = (id: string) => byId(id);
/** 分段控件里文字是它的那一个 */
const tab = (label: string) =>
  mounted!.findAll('[role="tab"]').find(b => b.text() === label);
async function click(target: unknown) {
  expect(target, "要点的元素存在").toBeTruthy();
  await (target as { trigger(e: string): Promise<void> }).trigger("click");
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
});

describe("约束校验面板", () => {
  it("没导入过形状：说一句，没有「校验」；两份下载照给（形状文档里有本体写成的约束）", async () => {
    m.summary.mockResolvedValue(
      summary({ state: null, shapes: [], open: { violation: 0, warning: 0, info: 0 } })
    );
    m.results.mockResolvedValue({ total: 0, items: [] });
    mountPanel();
    await flushPromises();
    expect(text()).toContain(S.ontology.shaclNoShapes);
    expect(byId("shacl-validate").exists()).toBe(false);
    expect(byId("shacl-shapes").exists()).toBe(false);
    expect(downloadButton("shacl-download-shapes")).toBeTruthy();
    expect(downloadButton("shacl-download-report")).toBeTruthy();
    expect(text()).toContain(S.ontology.shaclNoResults);
  });

  it("导入过形状：「校验」、上次校验的时间与开着的数、形状文档表、结果表", async () => {
    m.summary.mockResolvedValue(summary());
    m.results.mockResolvedValue({
      total: 2,
      items: [
        result({}),
        // 焦点不是库里的实体（库外的 IRI）：没有链接；它已经接受过了，没有「接受」
        result({
          id: "v-2",
          severity: "warning",
          focus: "http://ex/elsewhere#thing",
          path: null,
          value: "abc",
          value_kind: "literal",
          entity_id: null,
          entity_name: null,
          status: "accepted"
        })
      ]
    });
    mountPanel();
    await flushPromises();
    expect(m.results).toHaveBeenCalledWith("kb1", OPEN_QUERY);

    // 标题行：时间 + 开着的按严重度各一枚（没有的不出）
    const state = byId("shacl-state")!.text();
    expect(state).toContain(S.ontology.shaclLastRun(localDateTime(AT)));
    expect(state).toContain(S.ontology.shaclOpenViolations(1));
    expect(state).toContain(S.ontology.shaclOpenWarnings(1));
    expect(state).not.toContain(S.ontology.shaclConforms);

    // 形状文档表：哪个文件、几个形状
    const shapes = byId("shacl-shapes")!;
    expect(shapes.text()).toContain("shapes.ttl");
    expect(shapes.text()).toContain(S.ontology.shaclColShapes);

    // 结果表：路径只放尾巴（整个 IRI 在 title 里）；焦点是实体的点得去图谱页
    expect(rows()).toHaveLength(2);
    const first = rows()[0];
    expect(first.text()).toContain(S.ontology.shaclSeverity.violation);
    expect(first.text()).toContain("星辰智造");
    expect(first.text()).toContain("founded");
    expect(first.text()).not.toContain("http://ex/vocab#founded");
    expect(first.findComponent({ name: "RouterLinkStub" }).props("to")).toEqual({
      path: "/kb/kb1/graph",
      query: { entity: "e-1" }
    });
    const second = rows()[1];
    expect(second.findComponent({ name: "RouterLinkStub" }).exists()).toBe(false);
    expect(second.text()).toContain("thing");
    expect(second.text()).toContain("abc");
    expect(second.attributes("data-status")).toBe("accepted");
    // 「接受」只对待处理的行有
    expect(buttons(S.ontology.shaclAccept)).toHaveLength(1);
  });

  it("开着的违规、警告、提示都没有：说合规", async () => {
    m.summary.mockResolvedValue(summary({ open: { violation: 0, warning: 0, info: 0 } }));
    m.results.mockResolvedValue({ total: 0, items: [] });
    mountPanel();
    await flushPromises();
    expect(byId("shacl-state")!.text()).toContain(S.ontology.shaclConforms);
  });

  it("上次没跑成：把原因亮出来；一遍都没跑过说尚未校验", async () => {
    m.results.mockResolvedValue({ total: 0, items: [] });
    const state = summary().state!;
    m.summary.mockResolvedValue(
      summary({
        state: { ...state, validated_at: null, conforms: null, error: "sh:targetClass unknown" }
      })
    );
    mountPanel();
    await flushPromises();
    expect(byId("shacl-state")!.text()).toBe(
      S.ontology.shaclFailed("sh:targetClass unknown")
    );

    queryClient!.clear();
    mounted!.unmount();
    m.summary.mockResolvedValue(summary({ state: null }));
    mountPanel();
    await flushPromises();
    expect(byId("shacl-state")!.text()).toBe(S.ontology.shaclNeverRun);
    expect(byId("shacl-validate")).toBeTruthy();
  });

  it("点「校验」：跑一遍，概要与结果一起重来", async () => {
    m.summary.mockResolvedValue(summary());
    m.results.mockResolvedValue({ total: 0, items: [] });
    m.validate.mockResolvedValue({ ran: true, new: 0, resolved: 0 });
    mountPanel();
    await flushPromises();
    expect(m.summary).toHaveBeenCalledTimes(1);
    await click(downloadButton("shacl-validate"));
    expect(m.validate).toHaveBeenCalledWith("kb1");
    await flushPromises();
    expect(m.summary).toHaveBeenCalledTimes(2);
    expect(m.results).toHaveBeenCalledTimes(2);
  });

  it("接受一处：收完概要与结果重来", async () => {
    m.summary.mockResolvedValue(summary());
    m.results.mockResolvedValue({ total: 1, items: [result({})] });
    m.accept.mockResolvedValue({ ok: true });
    mountPanel();
    await flushPromises();
    await click(buttons(S.ontology.shaclAccept)[0]);
    expect(m.accept).toHaveBeenCalledWith("kb1", "v-1");
    await flushPromises();
    expect(m.summary).toHaveBeenCalledTimes(2);
    expect(m.results).toHaveBeenCalledTimes(2);
  });

  it("只读成员：「校验」点不动，行里没有「接受」", async () => {
    m.summary.mockResolvedValue(summary());
    m.results.mockResolvedValue({ total: 1, items: [result({})] });
    mountPanel({ canEdit: false });
    await flushPromises();
    expect(downloadButton("shacl-validate").attributes("disabled")).toBeDefined();
    expect(buttons(S.ontology.shaclAccept)).toHaveLength(0);
  });

  it("换状态、换严重度：结果按它重取，页号回零", async () => {
    m.summary.mockResolvedValue(summary());
    m.results.mockResolvedValue({ total: 120, items: [result({})] });
    mountPanel();
    await flushPromises();
    // 两页多：翻到第二页（上一页禁用，能点的是下一页）
    const next = mounted!
      .findAll("button.btn-ghost")
      .find(b => b.attributes("disabled") === undefined);
    await click(next);
    expect(m.results).toHaveBeenLastCalledWith("kb1", { ...OPEN_QUERY, offset: 50 });

    await click(tab(S.ontology.shaclStatusAccepted));
    expect(m.results).toHaveBeenLastCalledWith("kb1", { ...OPEN_QUERY, status: "accepted" });

    const severity = mounted!.findAllComponents({ name: "ElSelect" })[1];
    severity.vm.$emit("change", "warning");
    await flushPromises();
    expect(m.results).toHaveBeenLastCalledWith("kb1", {
      ...OPEN_QUERY,
      status: "accepted",
      severity: "warning"
    });
  });

  it("点「形状文档」/「校验报告」：按选定的格式下载", async () => {
    m.summary.mockResolvedValue(summary({ state: null }));
    m.results.mockResolvedValue({ total: 0, items: [] });
    let finish: () => void = () => {};
    m.shapesDoc.mockReturnValue(
      new Promise<void>(resolve => {
        finish = resolve;
      })
    );
    m.reportDoc.mockResolvedValue(undefined);
    mountPanel();
    await flushPromises();
    await click(downloadButton("shacl-download-shapes"));
    expect(m.shapesDoc).toHaveBeenCalledWith("kb1", "ttl");
    // 存盘前两个按钮都点不动（同一个文件名不连下两次）
    expect(downloadButton("shacl-download-shapes").attributes("disabled")).toBeDefined();
    expect(downloadButton("shacl-download-report").attributes("disabled")).toBeDefined();
    finish();
    await flushPromises();
    expect(downloadButton("shacl-download-shapes").attributes("disabled")).toBeUndefined();

    await click(downloadButton("shacl-download-report"));
    expect(m.reportDoc).toHaveBeenCalledWith("kb1", "ttl");
  });
});

describe("下载形状文档与校验报告（接口模块）", () => {
  it("格式随选择；文件名听响应头的，响应头没有就用本地的名字", async () => {
    const real = await vi.importActual<typeof import("@/api/knowledge/shacl")>(
      "@/api/knowledge/shacl"
    );
    const blob = new Blob(["@prefix sh: <http://www.w3.org/ns/shacl#> ."]);
    m.request.mockImplementation(async (_url: string, config: never) => {
      (config as { beforeResponseCallback: (r: unknown) => void }).beforeResponseCallback({
        headers: { "content-disposition": 'attachment; filename="kb-kb1-shacl-shapes.ttl"' }
      });
      return blob;
    });
    await real.shaclShapesDoc("kb1", "ttl");
    expect(m.request).toHaveBeenCalledWith(
      "/v1/kbs/kb1/shacl/shapes",
      expect.objectContaining({ params: { format: "ttl" }, responseType: "blob" })
    );
    expect(m.saveAs).toHaveBeenCalledWith(blob, "kb-kb1-shacl-shapes.ttl");

    m.request.mockImplementation(async (_url: string, config: never) => {
      (config as { beforeResponseCallback: (r: unknown) => void }).beforeResponseCallback({
        headers: {}
      });
      return blob;
    });
    await real.shaclReportDoc("kb1", "rdfxml");
    expect(m.request).toHaveBeenCalledWith(
      "/v1/kbs/kb1/shacl/report",
      expect.objectContaining({ params: { format: "rdfxml" } })
    );
    expect(m.saveAs).toHaveBeenLastCalledWith(blob, "kb-kb1-shacl-report.rdfxml");
  });
});

describe("本体页的接线", () => {
  const page = readFileSync(
    join(__dirname, "../src/views/jknow/knowledge/ontology/index.vue"),
    "utf8"
  );

  it("左栏底部有「约束校验」入口：选中后主区由面板接管", () => {
    expect(page).toContain("sel?.kind === 'shacl'");
    expect(page).toContain("sel = { kind: 'shacl' }");
    expect(page).toContain('sel.value?.kind === "shacl"');
    expect(page).toContain("<ShaclPanel");
    expect(page).toContain("S.ontology.shaclShort");
  });
});
