/* 本体页「未匹配」页下半的「能力问题」面板（对照旧仓 Ontology.tsx 的 QuestionsPanel，0061 决定 1）：
   代理提的类与属性要服务已接受的能力问题——面板是这条路的入口：人写问题、接受代理提的问题。
   钉住：读面（非编辑者只有列表与状态）、写问题（回车或按钮）、接受 / 拒绝 / 退役 / 删除、
   「请代理提问题」排任务并等结果（条数多了就停，两分钟没动静也停）。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises, type VueWrapper } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { QuestionsPanel } from "@/views/jknow/knowledge/ontology/side-panels";
import { S } from "@/i18n";
import { toast } from "@/domain/toast";
import type { CompetencyQuestion, QuestionReport } from "@/api/knowledge/types";

const { listMock, createMock, updateMock, deleteMock, proposeMock, reportMock } = vi.hoisted(
  () => ({
    listMock: vi.fn(),
    createMock: vi.fn(),
    updateMock: vi.fn(),
    deleteMock: vi.fn(),
    proposeMock: vi.fn(),
    reportMock: vi.fn()
  })
);
vi.mock("@/api/knowledge/ontology", () => ({
  listQuestions: listMock,
  createQuestion: createMock,
  updateQuestion: updateMock,
  deleteQuestion: deleteMock,
  proposeQuestions: proposeMock,
  questionReport: reportMock
}));

function question(over: Partial<CompetencyQuestion>): CompetencyQuestion {
  return {
    id: "q0",
    kb_id: "kb1",
    question: "问题",
    expected_answer: null,
    needs: null,
    origin: "person",
    status: "accepted",
    created_at: "2026-12-14T00:00:00Z",
    updated_at: "2026-12-14T00:00:00Z",
    last_checked_at: null,
    last_result: null,
    ...over
  };
}

const PERSON_ACCEPTED = question({
  id: "q1",
  question: "每位创始人创办了哪些公司？",
  last_result: { answered: true, via: "graph" }
});
const AGENT_PROPOSED = question({
  id: "q2",
  question: "哪些公司结成了战略合作伙伴？",
  origin: "agent",
  status: "proposed"
});
const AGENT_RETIRED = question({
  id: "q3",
  question: "旧问题",
  origin: "agent",
  status: "retired",
  last_result: { answered: false, via: "text" }
});
const REJECTED = question({ id: "q4", question: "被拒的问题", status: "rejected" });

const REPORT: QuestionReport = {
  questions: {
    accepted: 1,
    proposed: 1,
    checked: 2,
    answered: 1,
    answered_with_graph: 1,
    answered_graph_only: 0
  },
  proposals: {
    open: 2,
    adopted: 1,
    adopted_edited: 0,
    rejected: 1,
    decided: 2,
    changed: 1,
    changed_share: 0.5
  },
  uncovered: { kind_words: 0, phrases: 0 }
};

let mounted: VueWrapper | null = null;
let queryClient: QueryClient | null = null;

function mountPanel(props: Record<string, unknown> = {}) {
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  mounted = mount(QuestionsPanel, {
    props: { kbId: "kb1", ...props },
    global: { plugins: [ElementPlus, [VueQueryPlugin, { queryClient }]] }
  });
  return mounted;
}
const buttonNamed = (w: VueWrapper, name: string) =>
  w.findAll("button").filter(b => b.text() === name);
/** 含这句问题的那一行里最深层、带按钮的元素（最外层的根也含全部文字，不能取它） */
const rowOf = (w: VueWrapper, text: string) => {
  const candidates = w
    .findAll("div")
    .filter(d => d.text().includes(text) && d.findAll("button").length > 0);
  const row = candidates.at(-1);
  if (!row) throw new Error("没找到这一行：" + text);
  return row;
};
const rowButton = (w: VueWrapper, text: string, name: string) => {
  const b = rowOf(w, text).findAll("button").find(x => x.text() === name);
  if (!b) throw new Error(`「${text}」这一行没有「${name}」按钮`);
  return b;
};

beforeEach(() => {
  vi.clearAllMocks();
  listMock.mockResolvedValue([PERSON_ACCEPTED, AGENT_PROPOSED, AGENT_RETIRED, REJECTED]);
  reportMock.mockResolvedValue(REPORT);
  createMock.mockResolvedValue({ id: "q9" });
  updateMock.mockResolvedValue({ ok: true });
  deleteMock.mockResolvedValue({ ok: true });
  proposeMock.mockResolvedValue({ queued: true });
});
afterEach(() => {
  mounted?.unmount();
  mounted = null;
  queryClient?.clear();
  vi.useRealTimers();
});

describe("本体「能力问题」面板", () => {
  it("读面：列出没被拒的问题，带状态标记；不是编辑者时没有输入框和任何按钮", async () => {
    const w = mountPanel({ canEdit: false });
    await flushPromises();
    const text = w.text();
    expect(text).toContain(S.ontology.questions);
    for (const q of [PERSON_ACCEPTED, AGENT_PROPOSED, AGENT_RETIRED]) expect(text).toContain(q.question);
    expect(text).not.toContain(REJECTED.question);
    expect(text).toContain(S.ontology.questionsScore(1, 2));
    expect(text).toContain(S.ontology.viaGraph(1, 0));
    expect(text).toContain(S.ontology.proposalsChanged(1, 2));
    // 代理提的带「代理」标记；查过的带答没答上与来源
    expect(w.findAll(".badge-soft").filter(c => c.text() === S.ontology.agentChip)).toHaveLength(2);
    expect(text).toContain(`${S.ontology.questionAnswered} · ${S.ontology.questionVia.graph}`);
    expect(text).toContain(`${S.ontology.questionUnanswered} · ${S.ontology.questionVia.text}`);
    expect(w.find("input").exists()).toBe(false);
    expect(w.findAll("button")).toHaveLength(0);
    // 退役的划掉
    const retired = w.findAll("span").find(s => s.text() === AGENT_RETIRED.question);
    expect(retired?.classes()).toContain("line-through");
  });

  it("读面：还没查过时不显示两个成绩标记", async () => {
    reportMock.mockResolvedValue({
      ...REPORT,
      questions: { ...REPORT.questions, checked: 0, answered: 0, answered_with_graph: 0, answered_graph_only: 0 },
      proposals: { ...REPORT.proposals, decided: 0 }
    });
    const w = mountPanel({ canEdit: false });
    await flushPromises();
    expect(w.text()).not.toContain(S.ontology.questionsScore(0, 0));
    // 三个成绩标记都不出；行上的「代理」与答没答上照旧
    const chips = w.findAll(".badge-soft").map(c => c.text());
    expect(chips).not.toContain(S.ontology.viaGraph(0, 0));
    expect(chips).not.toContain(S.ontology.proposalsChanged(0, 0));
    expect(chips).toHaveLength(4);
  });

  it("编辑者：输入问题按回车即添加——清空输入、提示、重新取列表", async () => {
    const success = vi.spyOn(toast, "success");
    const w = mountPanel({ canEdit: true });
    await flushPromises();
    listMock.mockClear();
    reportMock.mockClear();

    const input = w.findComponent({ name: "ElInput" });
    await input.vm.$emit("update:modelValue", "  每条产线上周产了多少？  ");
    await flushPromises();
    await w.find("input").trigger("keydown", { key: "Enter" });
    await flushPromises();

    expect(createMock).toHaveBeenCalledWith("kb1", { question: "每条产线上周产了多少？" });
    expect(success).toHaveBeenCalledWith(S.ontology.questionAdded);
    expect((w.find("input").element as HTMLInputElement).value).toBe("");
    expect(listMock).toHaveBeenCalledTimes(1);
    expect(reportMock).toHaveBeenCalledTimes(1);
    success.mockRestore();
  });

  it("编辑者：输入框空着时「添加」不可点；填了点按钮也能加", async () => {
    const w = mountPanel({ canEdit: true });
    await flushPromises();
    const add = () => buttonNamed(w, S.ontology.addQuestion as string)[0];
    expect(add().element.disabled).toBe(true);

    await w.findComponent({ name: "ElInput" }).vm.$emit("update:modelValue", "谁给谁供过货？");
    await flushPromises();
    expect(add().element.disabled).toBe(false);
    await add().trigger("click");
    await flushPromises();
    expect(createMock).toHaveBeenCalledWith("kb1", { question: "谁给谁供过货？" });
  });

  it("编辑者：代理提的问题可以接受、拒绝；已接受的可以退役；都能删除", async () => {
    const w = mountPanel({ canEdit: true });
    await flushPromises();

    await rowButton(w, AGENT_PROPOSED.question, S.ontology.acceptQuestion as string).trigger("click");
    await flushPromises();
    expect(updateMock).toHaveBeenLastCalledWith("kb1", "q2", { status: "accepted" });

    await rowButton(w, AGENT_PROPOSED.question, S.ontology.rejectProposal as string).trigger("click");
    await flushPromises();
    expect(updateMock).toHaveBeenLastCalledWith("kb1", "q2", { status: "rejected" });

    const success = vi.spyOn(toast, "success");
    await rowButton(w, PERSON_ACCEPTED.question, S.ontology.retireQuestion as string).trigger("click");
    await flushPromises();
    expect(updateMock).toHaveBeenLastCalledWith("kb1", "q1", { status: "retired" });
    expect(success).toHaveBeenCalledWith(S.ontology.questionRetired);
    success.mockRestore();

    // 已接受的那行没有「接受」「拒绝」；待表态的那行没有「退役」
    const acceptedRow = rowOf(w, PERSON_ACCEPTED.question);
    expect(acceptedRow.findAll("button").map(b => b.text())).not.toContain(S.ontology.acceptQuestion);
    const proposedRow = rowOf(w, AGENT_PROPOSED.question);
    expect(proposedRow.findAll("button").map(b => b.text())).not.toContain(S.ontology.retireQuestion);

    const del = rowOf(w, AGENT_RETIRED.question)
      .findAll("button")
      .find(b => b.attributes("aria-label") === S.ontology.deleteQuestion);
    expect(del).toBeTruthy();
    await del!.trigger("click");
    await flushPromises();
    expect(deleteMock).toHaveBeenCalledWith("kb1", "q3");
  });

  it("编辑者：请代理提问题排一份任务；等它时按钮变字并禁用，待表态的问题多出来后恢复", async () => {
    const info = vi.spyOn(toast, "info");
    const w = mountPanel({ canEdit: true });
    await flushPromises();
    const ask = buttonNamed(w, S.ontology.askQuestions as string)[0];
    expect(ask.element.disabled).toBe(false);

    await ask.trigger("click");
    await flushPromises();
    expect(proposeMock).toHaveBeenCalledTimes(1);
    expect(proposeMock).toHaveBeenCalledWith("kb1");
    expect(info).toHaveBeenCalledWith(S.ontology.questionsQueued);
    const waiting = buttonNamed(w, S.ontology.agentWaiting as string)[0];
    expect(waiting.element.disabled).toBe(true);

    // 代理写完了：库里待表态的多了一条——重新取回后按钮恢复
    listMock.mockResolvedValue([
      PERSON_ACCEPTED,
      AGENT_PROPOSED,
      AGENT_RETIRED,
      REJECTED,
      question({ id: "q5", question: "新写的问题", origin: "agent", status: "proposed" })
    ]);
    await queryClient!.invalidateQueries({ queryKey: ["questions", "kb1"] });
    await flushPromises();
    expect(w.text()).toContain("新写的问题");
    expect(buttonNamed(w, S.ontology.agentWaiting as string)).toHaveLength(0);
    expect(buttonNamed(w, S.ontology.askQuestions as string)[0].element.disabled).toBe(false);
    info.mockRestore();
  });

  it("等了两分钟待表态的没多出来：不再等，按钮恢复", async () => {
    listMock.mockImplementation(async () => [PERSON_ACCEPTED, AGENT_PROPOSED, AGENT_RETIRED, REJECTED]);
    const w = mountPanel({ canEdit: true });
    await flushPromises();
    // 轮询用的是 setInterval，放弃等待用的是 setTimeout，两个都要接管
    vi.useFakeTimers({
      toFake: ["setTimeout", "clearTimeout", "setInterval", "clearInterval"]
    });
    try {
      await buttonNamed(w, S.ontology.askQuestions as string)[0].trigger("click");
      await flushPromises();
      expect(buttonNamed(w, S.ontology.agentWaiting as string)).toHaveLength(1);

      await vi.advanceTimersByTimeAsync(120_001);
      await flushPromises();
      expect(listMock.mock.calls.length).toBeGreaterThan(1);
      expect(buttonNamed(w, S.ontology.agentWaiting as string)).toHaveLength(0);
      expect(buttonNamed(w, S.ontology.askQuestions as string)[0].element.disabled).toBe(false);
    } finally {
      vi.useRealTimers();
    }
  });

  it("动作被服务端拒了：报错提示，列表照旧", async () => {
    const error = vi.spyOn(toast, "error");
    const w = mountPanel({ canEdit: true });
    await flushPromises();
    updateMock.mockRejectedValueOnce(new Error("You don't have permission to do that"));

    await rowButton(w, AGENT_PROPOSED.question, S.ontology.acceptQuestion as string).trigger("click");
    await flushPromises();
    expect(error).toHaveBeenCalledWith("You don't have permission to do that");
    expect(w.text()).toContain(AGENT_PROPOSED.question);
    error.mockRestore();
  });
});
