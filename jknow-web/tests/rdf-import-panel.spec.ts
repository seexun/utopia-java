/* 「导入 RDF」对话框（知识库设置「数据导入」节的入口；RDF：一个文件可以同时带本体与实例数据）：
   选文件 → 预览分「本体」「实体数据」两块（只算不写）→ 点一次「导入」→ 后台任务
   跑完才报数。记录表与「重新导入」的接线在 tests/kb-settings-imports.spec.ts。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises, type VueWrapper } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { RdfImportDialog } from "@/views/jknow/knowledge/kb-settings/rdf-import-panel";
import type { RdfImportPlan, RdfImportView } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { toast } from "@/domain/toast";

const m = vi.hoisted(() => ({
  preview: vi.fn(),
  apply: vi.fn(),
  get: vi.fn()
}));
vi.mock("@/api/knowledge/imports", () => ({
  previewRdfImport: m.preview,
  applyRdfImport: m.apply,
  rdfImport: m.get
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
      },
      {
        // 计划说「新建」，但没写定义域：建不出来，预览不能报「新建」
        iri: "http://ex/nickname",
        key: "nickname",
        label: "nickname",
        has_description: false,
        disposition: "create",
        attr: { outcome: "no_domain" }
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

function mountDialog(props: Record<string, unknown> = {}) {
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  mounted = mount(RdfImportDialog, {
    props: { kbId: "kb1", open: true, ...props },
    global: { plugins: [ElementPlus, [VueQueryPlugin, { queryClient }]] }
  });
  return mounted;
}

// 对话框传送到 body 下：按钮、进度条都去 body 里找
const text = () => document.body.textContent ?? "";
const labelOf = (el: Element) => (el.textContent ?? "").trim();
const byId = (id: string) => document.body.querySelector(`[data-testid="${id}"]`);
/** Element Plus 的按钮 */
const elButtons = (name: string) =>
  Array.from(document.body.querySelectorAll("button.el-button")).filter(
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
    // 第三个参数是选定的名字语言：单语言文件不选（null）
    expect(m.preview).toHaveBeenCalledWith("kb1", file, null);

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
    // 建不出来的属性按原因说，不说「新建」
    expect(text()).toContain(S.rdfImport.attrOutcomes.no_domain);
    const nicknameRow = Array.from(document.body.querySelectorAll("li")).find(li =>
      (li.textContent ?? "").includes("nickname")
    );
    expect(labelOf(nicknameRow!)).toContain(S.rdfImport.attrOutcomes.no_domain);
    expect(labelOf(nicknameRow!)).not.toContain(S.rdfImport.disp.create);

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

  it("owl:sameAs 并了组的报成「同一身份」；撞上库里两个实体的，导入前把将合并的对摆出来", async () => {
    m.preview.mockResolvedValue({
      ...PLAN,
      entities: {
        ...PLAN.entities!,
        identity_groups: 2,
        merges: [
          ["星辰智造", "蓝海能源"],
          ["Acme", "蓝海能源"]
        ]
      }
    });
    mountDialog();
    await flushPromises();
    await pick(new File(["x"], "same.ttl"));
    expect(text()).toContain(S.rdfImport.identityGroupsN(2));
    const merges = byId("rdf-import-merges");
    expect(merges).not.toBeNull();
    expect(labelOf(merges!)).toContain(S.rdfImport.warnMerges(2));
    expect(labelOf(merges!)).toContain("星辰智造→蓝海能源");
    expect(labelOf(merges!)).toContain("Acme→蓝海能源");

    // 没有要合并的：这块不出
    m.preview.mockResolvedValue(PLAN);
    await pick(new File(["x"], "plain.ttl"));
    expect(byId("rdf-import-merges")).toBeNull();
    expect(text()).not.toContain(S.rdfImport.identityGroupsN(1));
  });

  it("带图名的文件（TriG / N-Quads）：格式名与命名图个数报在预览上，派生图里的那几条算作导不进", async () => {
    // 选文件的输入框认 .trig / .nq（只认扩展名：TriG 的开头与 Turtle 一模一样）
    mountDialog();
    await flushPromises();
    const accept = document.body.querySelector('input[type="file"]')!.getAttribute("accept")!;
    expect(accept.split(",")).toEqual(
      expect.arrayContaining([".ttl", ".nt", ".rdf", ".owl", ".trig", ".nq"])
    );

    m.preview.mockResolvedValue({
      ...PLAN,
      filename: "kb.trig",
      format: "trig",
      named_graphs: 2,
      entities: { ...PLAN.entities!, skipped: { derived_graph: 1 } }
    });
    await pick(new File(["x"], "kb.trig"));
    const parsed = `${S.rdfImport.parsed("trig", 42)} · ${S.rdfImport.namedGraphsN(2)}`;
    expect(labelOf(byId("rdf-import-parsed")!)).toBe(parsed);
    expect(parsed).toContain("TriG");
    expect(S.rdfImport.parsed("nquads", 42)).toContain("N-Quads");
    expect(text()).toContain(S.rdfImport.skippedN(1));
    expect(text()).toContain(S.rdfImport.reasons.derived_graph);

    // 没有命名图的文件不带这一截
    m.preview.mockResolvedValue(PLAN);
    await pick(new File(["x"], "kb.ttl"));
    expect(labelOf(byId("rdf-import-parsed")!)).toBe(S.rdfImport.parsed("turtle", 42));
  });

  it("SKOS 词表：预览的「本体」块列出按需补的术语；导不进的原因认隐藏标签与集合", async () => {
    const skos = "http://www.w3.org/2004/02/skos/core#";
    m.preview.mockResolvedValue({
      filename: "thesaurus.ttl",
      format: "turtle",
      triples: 30,
      ontology: {
        format: "turtle",
        triples: 30,
        classes: [
          {
            iri: skos + "Concept",
            key: "concept",
            label: "Concept",
            has_description: true,
            disposition: "create"
          },
          {
            iri: skos + "ConceptScheme",
            key: "concept_scheme",
            label: "Concept scheme",
            has_description: true,
            disposition: "update"
          }
        ],
        relations: [
          {
            iri: skos + "broader",
            key: "broader",
            label: "Broader concept",
            has_description: true,
            disposition: "create"
          }
        ],
        attributes: [],
        unprojected: [],
        classes_without_description: 0,
        functional_relations: 0
      },
      entities: { ...PLAN.entities!, skipped: { hidden_label: 1, skos_collection: 3 } }
    });
    mountDialog();
    await flushPromises();
    await pick(new File(["x"], "thesaurus.ttl"));
    // 用到而没声明的 SKOS 术语补成类 / 关系，与文件自带的词表同一个块、同一个写法
    expect(text()).toContain("concept_scheme");
    expect(text()).toContain("Concept scheme");
    expect(text()).toContain("Broader concept");
    expect(text()).toContain(S.rdfImport.disp.update);
    expect(text()).toContain(S.rdfImport.reasons.hidden_label);
    expect(text()).toContain(S.rdfImport.reasons.skos_collection);
  });

  it("记录表的「实体 / 事实」一格：这次导入合并过的带上对数", async () => {
    const { importEntitiesCell } = await import("@/views/jknow/knowledge/kb-settings/rdf-import-panel");
    const base = { entities_created: 4, entities_updated: 2, facts_new: 8, facts_existing: 1 };
    expect(importEntitiesCell(row({ summary: { entities: base } }))).not.toContain(
      S.rdfImport.mergedPairsN(1)
    );
    expect(importEntitiesCell(row({ summary: { entities: { ...base, merged_pairs: 1 } } }))).toContain(
      S.rdfImport.mergedPairsN(1)
    );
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

  it("带约束形状（SHACL）的文件：形状数报在预览上，只有形状的文件也导得了；记录那一格带上形状数与收尾校验新检出的违规数", async () => {
    // 只带形状：本体与实例两块都没有，但不是「没有可导入的内容」——形状是这个库的约束文档
    m.preview.mockResolvedValue({
      filename: "shapes.ttl",
      format: "turtle",
      triples: 9,
      shapes: 5
    });
    mountDialog();
    await flushPromises();
    await pick(new File(["x"], "shapes.ttl"));
    expect(labelOf(byId("rdf-import-parsed")!)).toBe(
      `${S.rdfImport.parsed("turtle", 9)} · ${S.rdfImport.shapesN(5)}`
    );
    expect(text()).not.toContain(S.rdfImport.nothing);
    expect(byId("rdf-import-ontology")).toBeNull();
    expect(byId("rdf-import-entities")).toBeNull();
    expect(elButtons(S.rdfImport.apply)).toHaveLength(1);

    // 没带形状的文件这一截不出现
    m.preview.mockResolvedValue(PLAN);
    await pick(new File(["x"], "kb.ttl"));
    expect(labelOf(byId("rdf-import-parsed")!)).toBe(S.rdfImport.parsed("turtle", 42));

    const { importVocabularyCell } = await import(
      "@/views/jknow/knowledge/kb-settings/rdf-import-panel"
    );
    // 记录表：没动本体的导入那一格本来是「—」；带形状的写形状数，收尾校验有新检出的再接上
    expect(importVocabularyCell(row({ summary: {} }))).toBe("—");
    expect(importVocabularyCell(row({ summary: {}, shapes: 5 }))).toBe(S.rdfImport.shapesN(5));
    const ran = {
      ran: true,
      conforms: false,
      new: 2,
      resolved: 1,
      open: { violation: 2 },
      took_ms: 12
    };
    expect(
      importVocabularyCell(row({ summary: { shacl: ran }, shapes: 5 }))
    ).toBe(`${S.rdfImport.shapesN(5)} · ${S.rdfImport.violationsN(2)}`);
    // 动了本体的：形状接在原有的三段之后
    expect(
      importVocabularyCell(row({ summary: { classes_created: 1, shacl: ran }, shapes: 5 }))
    ).toBe(`+1 · — · — · ${S.rdfImport.shapesN(5)} · ${S.rdfImport.violationsN(2)}`);
  });

  it("多语言文件：出现名字语言，默认中文并按它再预览一遍；语句那块报数；导入带上选定的语言", async () => {
    const multi: RdfImportPlan = {
      ...PLAN,
      entities: {
        ...PLAN.entities!,
        label_languages: [
          ["zh", 2],
          ["en", 1]
        ],
        statements: { live: 9, retracted: 2, existing: 0 },
        evidence_not_restored: 3,
        skipped: { ...PLAN.entities!.skipped, derived_statement: 4, incomplete_statement: 1 }
      }
    };
    m.preview.mockResolvedValue(multi);
    m.apply.mockResolvedValue({ id: "imp-1" });
    m.get.mockResolvedValue(DONE);
    mountDialog();
    await flushPromises();
    const file = new File(["x"], "multi.ttl");
    await pick(file);
    // 第一次不带语言；报出两种语言后默认中文，带着它再预览一遍（主名字会变）
    expect(m.preview).toHaveBeenCalledTimes(2);
    expect(m.preview).toHaveBeenNthCalledWith(1, "kb1", file, null);
    expect(m.preview).toHaveBeenNthCalledWith(2, "kb1", file, "zh");
    expect(byId("rdf-import-name-lang")).not.toBeNull();
    expect(text()).toContain(S.rdfImport.nameLang);

    // 语句那一块：现行 / 已撤销 / 没恢复的出处；读不出的两条原因列在事实那块
    expect(byId("rdf-import-statements")).not.toBeNull();
    expect(text()).toContain(S.rdfImport.liveN(9));
    expect(text()).toContain(S.rdfImport.retractedN(2));
    expect(text()).toContain(S.rdfImport.evidenceNotRestored(3));
    expect(text()).toContain(S.rdfImport.reasons.derived_statement);
    expect(text()).toContain(S.rdfImport.reasons.incomplete_statement);

    await click(elButtons(S.rdfImport.apply)[0]);
    expect(m.apply).toHaveBeenCalledWith("kb1", file, "zh");
  });

  it("单语言文件：没有名字语言可选，预览只算一遍；文件里没有语句，也不出语句那一块", async () => {
    m.preview.mockResolvedValue({
      ...PLAN,
      entities: {
        ...PLAN.entities!,
        label_languages: [["en", 3]],
        statements: { live: 0, retracted: 0, existing: 0 },
        evidence_not_restored: 0
      }
    });
    mountDialog();
    await flushPromises();
    await pick(new File(["x"], "kb.ttl"));
    expect(m.preview).toHaveBeenCalledTimes(1);
    expect(byId("rdf-import-name-lang")).toBeNull();
    expect(byId("rdf-import-statements")).toBeNull();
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
    expect(m.apply).toHaveBeenCalledWith("kb1", expect.any(File), null);
    expect(m.get).toHaveBeenCalledWith("kb1", "imp-1");
    // 没跑完：只有进度，不报数
    expect(byId("import-progress")).not.toBeNull();
    expect(text()).toContain(S.rdfImport.status.running);
    expect(text()).toContain(S.rdfImport.progress(1, 2));
    expect(success).not.toHaveBeenCalled();

    await vi.advanceTimersByTimeAsync(1500);
    await flushPromises();
    expect(m.get).toHaveBeenCalledTimes(2);
    expect(success).toHaveBeenCalledWith(S.rdfImport.done(3, 1, 6, 9));
    // 跑完进度条收走，预览也不在了
    expect(byId("import-progress")).toBeNull();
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
    expect(byId("import-progress")).toBeNull();
    expect(w.emitted("changed")).toHaveLength(1);
  });
});

describe("RDF 导入对话框：盯着「重新导入」排出来的那条", () => {
  it("带着要盯的记录打开：不选文件，只盯那条的进度", async () => {
    m.get.mockResolvedValue(
      row({ id: "imp-4", status: "running", progress_done: 2, progress_total: 5 })
    );
    mountDialog({ trackId: "imp-4" });
    await flushPromises();
    expect(m.get).toHaveBeenCalledWith("kb1", "imp-4");
    expect(byId("import-progress")).not.toBeNull();
    expect(text()).toContain(S.rdfImport.progress(2, 5));
    // 「选择文件」照给：这条跑完（或关掉再开）就能接着导下一个
    expect(elButtons(S.rdfImport.pick)).toHaveLength(1);
  });

  it("关了再开是从头来：上一次盯的进度不残留", async () => {
    m.get.mockResolvedValue(
      row({ id: "imp-4", status: "running", progress_done: 1, progress_total: 2 })
    );
    const w = mountDialog({ trackId: "imp-4" });
    await flushPromises();
    expect(byId("import-progress")).not.toBeNull();
    await w.setProps({ open: false, trackId: null });
    await w.setProps({ open: true });
    await flushPromises();
    expect(byId("import-progress")).toBeNull();
  });
});
