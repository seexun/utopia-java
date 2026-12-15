/* 本体页「未匹配」面板的三个动作（对照旧仓 MissesPanel）：请代理提案、采纳、拒绝。
   提案存在库里（storedProposals）；动作成功后重新取一遍——行还在不在由服务端状态决定。
   拒绝要先问理由，走 Element Plus 真实的输入弹窗（挂在 body 下，断言去 body 里找）。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises, type VueWrapper } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { MissesPanel } from "@/views/jknow/knowledge/ontology/side-panels";
import { S } from "@/i18n";
import { toast } from "@/domain/toast";

const { storedMock, reportMock, proposeMock, adoptMock, decideMock } = vi.hoisted(
  () => ({
    storedMock: vi.fn(),
    reportMock: vi.fn(),
    proposeMock: vi.fn(),
    adoptMock: vi.fn(),
    decideMock: vi.fn()
  })
);
vi.mock("@/api/knowledge/ontology", () => ({
  storedProposals: storedMock,
  questionReport: reportMock,
  proposeOntology: proposeMock,
  adoptProposal: adoptMock,
  decideProposal: decideMock,
  ontologyRegressions: vi.fn()
}));

const PROPOSALS = {
  map_to: [{ key: "hq", label: "总部位于", forms: ["坐落于"] }],
  entity_types: [{ key: "company", label: "公司" }],
  relation_types: [{ key: "founded_by", label: "创立", temporal: "state" }],
  attribute_types: [{ key: "founded_in", label: "成立年份", datatype: "number" }]
};

let mounted: VueWrapper | null = null;
let queryClient: QueryClient | null = null;

function mountPanel(props: Record<string, unknown> = {}) {
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  mounted = mount(MissesPanel, {
    props: { kbId: "kb1", ...props },
    global: { plugins: [ElementPlus, [VueQueryPlugin, { queryClient }]] }
  });
  return mounted;
}
const buttonNamed = (w: VueWrapper, name: string) =>
  w.findAll("button").filter(b => b.text() === name);
/** 某一档提案那一行里的按钮：含这个键的元素里取最深的一层（最外层的根也含全部文字，不能取它） */
const rowButton = (w: VueWrapper, key: string, name: string) => {
  const row = w
    .findAll("div")
    .filter(
      d => d.text().includes(key) && d.findAll("button").some(b => b.text() === name)
    )
    .at(-1);
  return row?.findAll("button").find(b => b.text() === name);
};

beforeEach(() => {
  vi.clearAllMocks();
  reportMock.mockResolvedValue({ uncovered: { kind_words: 2, phrases: 3 } });
  proposeMock.mockResolvedValue({ queued: true });
  adoptMock.mockResolvedValue({ id: "new-1" });
  decideMock.mockResolvedValue({ ok: true });
});
afterEach(() => {
  mounted?.unmount();
  mounted = null;
  queryClient?.clear();
  // 输入弹窗关掉后壳还留在 body 里，逐例清干净
  document.body.querySelectorAll(".el-overlay").forEach(el => el.remove());
});

describe("本体「未匹配」面板：提案的三个动作", () => {
  it("列出还没表态的提案；不是编辑者时只有读面，没有任何动作", async () => {
    storedMock.mockResolvedValue(PROPOSALS);
    const w = mountPanel({ canEdit: false });
    await flushPromises();
    const text = w.text();
    for (const key of ["hq", "company", "founded_by", "founded_in"]) expect(text).toContain(key);
    expect(text).toContain(S.ontology.proposals);
    expect(text).toContain(S.ontology.uncovered(2, 3));
    expect(buttonNamed(w, S.ontology.askAgent)).toHaveLength(0);
    expect(buttonNamed(w, S.ontology.approve)).toHaveLength(0);
    expect(buttonNamed(w, S.ontology.rejectProposal)).toHaveLength(0);
  });

  it("代理提的多带几格：谁提的、定义、会绑什么、服务哪个问题、离哪个已有元素最近；没带 proposed_by 的一份什么都不画", async () => {
    storedMock.mockResolvedValue({
      ...PROPOSALS,
      relation_types: [
        {
          key: "founded_by",
          label: "创立",
          temporal: "state",
          proposed_by: "agent",
          description: "谁创办了谁",
          serves: ["q-1", "q-2"],
          kind_words: ["公司", "人物"],
          closest: [{ key: "ceo_of", label: "执掌", distance: 0.21 }],
          signatures: {
            phrases: [{ phrase: "创办了", subject: "company", object: "person", value: false }]
          }
        }
      ]
    });
    const w = mountPanel({ canEdit: false });
    await flushPromises();
    const row = w.findAll("div").filter(d => d.text().includes("founded_by")).at(-1)!;
    expect(row.text()).toContain(S.ontology.agentChip);
    expect(row.text()).toContain("谁创办了谁");
    expect(row.text()).toContain(S.ontology.bindsShapes(1));
    expect(row.text()).toContain(S.ontology.bindsKindWords(2));
    expect(row.text()).toContain(S.ontology.servesQuestions(2));
    expect(row.text()).toContain(S.ontology.closestExisting("ceo_of", "执掌"));

    const plain = w.findAll("div").filter(d => d.text().includes("founded_in")).at(-1)!;
    expect(plain.text()).not.toContain(S.ontology.agentChip);
    expect(plain.text()).not.toContain(S.ontology.bindsShapes(0));
  });

  it("类提案按继承排：父类还只是提案的排在父类后面——从上往下点「加入」，父类总是先建出来", async () => {
    storedMock.mockResolvedValue({
      ...PROPOSALS,
      entity_types: [
        { key: "office", label: "Office", parents: ["location"] },
        { key: "location", label: "Location", parents: [] },
        { key: "person", label: "Person" },
        { key: "factory", label: "Factory", parents: ["location"] },
        { key: "headquarters", label: "Headquarters", parents: ["office"] },
        // 父类在库里已有、不在这一批里：不影响它的位置（仍是顶层）
        { key: "subsidiary", label: "Subsidiary", parents: ["company_existing"] }
      ]
    });
    const w = mountPanel({ canEdit: true });
    await flushPromises();
    const order = w
      .findAll("span.font-mono")
      .map(s => s.text())
      .filter(t => ["office", "location", "person", "factory", "headquarters", "subsidiary"].includes(t));
    expect(order).toEqual(["location", "person", "subsidiary", "office", "factory", "headquarters"]);
  });

  it("类提案的继承排到循环引用不卡死：互相指为父类的两条各按原顺序留在顶层", async () => {
    storedMock.mockResolvedValue({
      ...PROPOSALS,
      entity_types: [
        { key: "aaa", label: "A", parents: ["bbb"] },
        { key: "bbb", label: "B", parents: ["aaa"] },
        { key: "zzz", label: "Z", parents: ["bbb"] }
      ]
    });
    const w = mountPanel({ canEdit: false });
    await flushPromises();
    const order = w
      .findAll("span.font-mono")
      .map(s => s.text())
      .filter(t => ["aaa", "bbb", "zzz"].includes(t));
    expect(order).toEqual(["aaa", "bbb", "zzz"]);
  });

  it("编辑者：请代理提案排一份任务；等代理时按钮变字并禁用，提案多出来后恢复", async () => {
    storedMock.mockResolvedValue(PROPOSALS);
    const info = vi.spyOn(toast, "info");
    const w = mountPanel({ canEdit: true });
    await flushPromises();
    const ask = buttonNamed(w, S.ontology.askAgent)[0];
    expect(ask).toBeTruthy();
    expect(ask.element.disabled).toBe(false);

    await ask.trigger("click");
    await flushPromises();
    expect(proposeMock).toHaveBeenCalledTimes(1);
    expect(proposeMock).toHaveBeenCalledWith("kb1");
    expect(info).toHaveBeenCalledWith(S.ontology.agentQueued);
    const waiting = buttonNamed(w, S.ontology.agentWaiting)[0];
    expect(waiting).toBeTruthy();
    expect(waiting.element.disabled).toBe(true);

    // 代理答完：库里的提案多了一条——重新取回后按钮恢复
    storedMock.mockResolvedValue({
      ...PROPOSALS,
      relation_types: [...PROPOSALS.relation_types, { key: "employs", label: "雇用" }]
    });
    await queryClient!.invalidateQueries({ queryKey: ["storedProposals", "kb1"] });
    await flushPromises();
    expect(w.text()).toContain("employs");
    const back = buttonNamed(w, S.ontology.askAgent)[0];
    expect(back).toBeTruthy();
    expect(back.element.disabled).toBe(false);
    info.mockRestore();
  });

  it("等了两分钟提案没多出来：不再等，按钮恢复", async () => {
    // 每次取回都是一份新的但内容相同的数据——轮询期间的真实情形
    storedMock.mockImplementation(async () => structuredClone(PROPOSALS));
    const w = mountPanel({ canEdit: true });
    await flushPromises();
    // 轮询用的是 setInterval，放弃等待用的是 setTimeout，两个都要接管
    vi.useFakeTimers({
      toFake: ["setTimeout", "clearTimeout", "setInterval", "clearInterval"]
    });
    try {
      await buttonNamed(w, S.ontology.askAgent)[0].trigger("click");
      await flushPromises();
      expect(buttonNamed(w, S.ontology.agentWaiting)).toHaveLength(1);

      await vi.advanceTimersByTimeAsync(120_001);
      await flushPromises();
      expect(storedMock.mock.calls.length).toBeGreaterThan(1);
      expect(buttonNamed(w, S.ontology.agentWaiting)).toHaveLength(0);
      expect(buttonNamed(w, S.ontology.askAgent)[0].element.disabled).toBe(false);
    } finally {
      vi.useRealTimers();
    }
  });

  it("采纳：调采纳接口，成功后提示、重新取提案、通知外面刷新本体", async () => {
    storedMock.mockResolvedValue(PROPOSALS);
    const success = vi.spyOn(toast, "success");
    const onChanged = vi.fn();
    const w = mountPanel({ canEdit: true, onChanged });
    await flushPromises();
    storedMock.mockClear();

    await rowButton(w, "founded_by", S.ontology.approve)!.trigger("click");
    await flushPromises();
    expect(adoptMock).toHaveBeenCalledWith("kb1", "relation_types", "founded_by");
    expect(success).toHaveBeenCalledWith(S.toast.added);
    expect(onChanged).toHaveBeenCalledTimes(1);
    expect(storedMock).toHaveBeenCalledTimes(1);

    // 「本体里已经有了」那一档的按钮叫「用已有的」，提示也不说「加入」
    await rowButton(w, "hq", S.ontology.mapOver)!.trigger("click");
    await flushPromises();
    expect(adoptMock).toHaveBeenLastCalledWith("kb1", "map_to", "hq");
    expect(success).toHaveBeenLastCalledWith(S.toast.saved);
    success.mockRestore();
  });

  it("采纳被服务端拒了（比如引用了还不存在的类）：报错提示，提案不动", async () => {
    storedMock.mockResolvedValue(PROPOSALS);
    const error = vi.spyOn(toast, "error");
    const onChanged = vi.fn();
    const w = mountPanel({ canEdit: true, onChanged });
    await flushPromises();
    storedMock.mockClear();
    adoptMock.mockRejectedValueOnce(new Error("class `product` does not exist"));

    await rowButton(w, "company", S.ontology.approve)!.trigger("click");
    await flushPromises();
    expect(error).toHaveBeenCalledWith("class `product` does not exist");
    expect(onChanged).not.toHaveBeenCalled();
    expect(storedMock).not.toHaveBeenCalled();
    expect(w.text()).toContain("company");
    error.mockRestore();
  });

  it("拒绝：先问理由，确认后带着理由调接口", async () => {
    storedMock.mockResolvedValue(PROPOSALS);
    const w = mountPanel({ canEdit: true });
    await flushPromises();

    await rowButton(w, "company", S.ontology.rejectProposal)!.trigger("click");
    await flushPromises();
    const box = document.body.querySelector(".el-message-box") as HTMLElement;
    expect(box).toBeTruthy();
    expect(box.textContent).toContain(S.ontology.rejectReasonPrompt);
    const input = box.querySelector("input") as HTMLInputElement;
    input.value = "和已有的类重复了";
    input.dispatchEvent(new Event("input"));
    await flushPromises();
    (box.querySelector(".el-message-box__btns .el-button--primary") as HTMLElement).click();
    await flushPromises();
    expect(decideMock).toHaveBeenCalledWith(
      "kb1",
      "entity_types",
      "company",
      "rejected",
      "和已有的类重复了"
    );
  });

  it("拒绝时点了取消：什么都不发", async () => {
    storedMock.mockResolvedValue(PROPOSALS);
    const w = mountPanel({ canEdit: true });
    await flushPromises();

    await rowButton(w, "founded_in", S.ontology.rejectProposal)!.trigger("click");
    await flushPromises();
    const box = document.body.querySelector(".el-message-box") as HTMLElement;
    (
      box.querySelector(".el-message-box__btns button:not(.el-button--primary)") as HTMLElement
    ).click();
    await flushPromises();
    expect(decideMock).not.toHaveBeenCalled();
  });
});
