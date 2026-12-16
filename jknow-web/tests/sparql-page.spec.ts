// 图谱查询页（SPARQL）：页面只认两种结果格式（SELECT / ASK 回结果 JSON、CONSTRUCT / DESCRIBE
// 回 N-Triples），这里钉住——请求形状（直接 POST application/sparql-query、Accept 两格式）、
// 三种结果形态的渲染、IRI 单元格与「图」下拉（派生图 / 来源图 / 导入图）往编辑器里插、拒绝原因内联、截断标记、
// 内联展示不弹全局提示（inlineFailure）。axios 走自定 adapter 桩，拦截器链真实在跑。
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { AxiosError as AxiosError_ } from "axios";
import { mount, flushPromises, type VueWrapper } from "@vue/test-utils";
import { createRouter, createMemoryHistory } from "vue-router";
import { VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { PureHttp, navigation } from "@/api/knowledge/client";
import { parseNTriples, parseResultsJson } from "@/api/knowledge/sparql";
import { queryClient } from "@/store/knowledge/query";
import { store as globalPinia } from "@/store/knowledge";
import Sparql from "@/views/jknow/knowledge/sparql/index.vue";
import { S } from "@/i18n";

const { toastMock } = vi.hoisted(() => ({ toastMock: vi.fn() }));
vi.mock("@/utils/message", () => ({ message: toastMock }));

const m = vi.hoisted(() => ({ kbDetail: vi.fn() }));
vi.mock("@/api/knowledge/kbs", () => ({
  kbDetail: m.kbDetail,
  kbs: async () => [{ id: "01a27934-f2c9-7000-8074-de350b6c911a" }],
  createKb: vi.fn()
}));
vi.mock("@/api/knowledge/workspaces", () => ({
  workspaces: async () => [{ id: "ws1", name: "WS" }]
}));

type Answer = { status?: number; contentType: string; body: string; truncated?: boolean };

/** 图列表的空回答（下拉点不动）：只关心查询的用例里，图列表一律回空 */
const noGraphs = (config: never) => ({
  data: '{"graphs":[]}',
  status: 200,
  statusText: "OK",
  headers: { "content-type": "application/json" },
  config
});

/** 假 adapter：回指定的结果（拦截器链真实在跑）；图列表那个端点不归它答 */
function stubAdapter(responder: () => Answer) {
  PureHttp.axiosInstance.defaults.adapter = async config => {
    if (config.url === GRAPHS_URL) return noGraphs(config);
    const res = responder();
    const headers = {
      "content-type": res.contentType,
      ...(res.truncated ? { "x-result-truncated": "1" } : {})
    };
    if ((res.status ?? 200) < 300) {
      return { data: res.body, status: 200, statusText: "OK", headers, config };
    }
    throw new AxiosError_(
      `Request failed with status code ${res.status}`,
      "ERR_BAD_REQUEST",
      config as never,
      {},
      { data: res.body, status: res.status, statusText: "Error", headers, config } as never
    );
  };
}

/** 请求头的大小写由 axios 定，按名不区分大小写取 */
function header(headers: unknown, name: string): string {
  const map = (headers ?? {}) as Record<string, string>;
  const key = Object.keys(map).find(k => k.toLowerCase() === name.toLowerCase());
  return key ? String(map[key]) : "";
}

const KB = "01a27934-f2c9-7000-8074-de350b6c911a";
const DERIVED = `urn:utopia:kb:${KB}:graph:derived`;
/** 图列表端点（查询页的「图」下拉）；下拉要不要有内容由各用例自己答 */
const GRAPHS_URL = `/v1/kbs/${KB}/sparql/graphs`;
/** 打开页面时编辑器里的默认查询 */
const DEFAULT_QUERY = "SELECT * WHERE {\n  ?s ?p ?o\n}\nLIMIT 20";

function selectJson(rows: Record<string, unknown>[], vars: string[]) {
  return JSON.stringify({ head: { vars }, results: { bindings: rows } });
}

const URI = (value: string) => ({ type: "uri", value });
const LIT = (value: string, extra: Record<string, string> = {}) => ({
  type: "literal",
  value,
  ...extra
});

let wrapper: VueWrapper | null = null;

async function mountPage() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/kb/:kbId/sparql", component: Sparql as never },
      { path: "/:pathMatch(.*)*", component: { template: "<div/>" } }
    ]
  });
  await router.push(`/kb/${KB}/sparql`);
  await router.isReady();
  wrapper = mount(Sparql, {
    global: {
      plugins: [ElementPlus, globalPinia, router, [VueQueryPlugin, { queryClient }]]
    },
    attachTo: document.body
  });
  await flushPromises();
  return wrapper;
}

const q = <T extends Element>(selector: string) => document.body.querySelector(selector) as T | null;
const text = (selector: string) =>
  [...document.body.querySelectorAll(selector)].map(el => el.textContent?.trim());

async function clickRun() {
  q<HTMLButtonElement>('[data-testid="sparql-run"]')!.click();
  await flushPromises();
}

/** 改编辑器内容（走 input，让 v-model 跟上）并把光标放到 start..end */
async function typeInEditor(value: string, start: number, end: number) {
  const editor = q<HTMLTextAreaElement>('[data-testid="sparql-editor"]')!;
  editor.value = value;
  editor.dispatchEvent(new Event("input"));
  await flushPromises();
  editor.setSelectionRange(start, end);
  return editor;
}

beforeEach(() => {
  localStorage.clear();
  localStorage.setItem("utopia.lang", "zh");
  queryClient.clear();
  toastMock.mockClear();
  PureHttp.redirecting401 = false;
  vi.spyOn(navigation, "to").mockImplementation(() => {});
  m.kbDetail.mockResolvedValue({ id: KB, my_role: "viewer" });
});

afterEach(() => {
  wrapper?.unmount();
  wrapper = null;
  vi.restoreAllMocks();
});

describe("SPARQL 页：请求形状", () => {
  it("查询正文直接 POST（application/sparql-query），Accept 同时要结果 JSON 与 N-Triples", async () => {
    let seen: Record<string, unknown> = {};
    PureHttp.axiosInstance.defaults.adapter = async config => {
      if (config.url === GRAPHS_URL) return noGraphs(config);
      seen = { ...config };
      return {
        data: '{"head":{"vars":[]},"results":{"bindings":[]}}',
        status: 200,
        statusText: "OK",
        headers: { "content-type": "application/sparql-results+json; charset=utf-8" },
        config
      };
    };
    await mountPage();
    await clickRun();
    expect(seen.url).toBe(`/v1/kbs/${KB}/sparql`);
    expect(seen.method).toBe("post");
    expect(String(seen.data)).toBe(DEFAULT_QUERY.trim());
    expect(header(seen.headers, "Content-Type")).toBe("application/sparql-query");
    expect(header(seen.headers, "Accept")).toBe(
      "application/sparql-results+json, application/n-triples"
    );
  });
});

describe("SPARQL 页：结果形态", () => {
  it("SELECT：变量为列，IRI 是可点的链接，字面量带语言 / 数据类型尾巴，表头写行数与耗时", async () => {
    stubAdapter(() => ({
      contentType: "application/sparql-results+json; charset=utf-8",
      body: selectJson(
        [
          {
            s: URI(`${DERIVED}`),
            name: LIT("星辰智造", { "xml:lang": "zh" }),
            founded: LIT("2019", { datatype: "http://www.w3.org/2001/XMLSchema#gYear" })
          },
          { s: URI("http://example.org/x") }
        ],
        ["s", "name", "founded"]
      )
    }));
    await mountPage();
    await clickRun();
    expect(text('[data-testid="sparql-result"] th')).toEqual(["s", "name", "founded"]);
    expect(text('[data-testid="sparql-count"]')).toEqual(["2 行"]);
    expect(text('[data-testid="sparql-took"]')[0]).toMatch(/^\d+ ms$/);
    expect(text('[data-testid="sparql-result"] td button')).toEqual([DERIVED, "http://example.org/x"]);
    expect(text('[data-testid="sparql-result"] td .term-suffix')).toEqual(["@zh", "^^gYear"]);
    // 第二行没绑定 name / founded：空格子
    const secondRow = q<HTMLTableRowElement>('[data-testid="sparql-result"] tbody tr:nth-child(2)')!;
    expect([...secondRow.querySelectorAll("td")].map(td => td.textContent?.trim())).toEqual([
      "http://example.org/x",
      "",
      ""
    ]);
    // 页头标题就是 SPARQL；页头下面直接是编辑卡（不写副标题与提示文字）
    expect(text(".page-title")).toEqual(["SPARQL"]);
    expect(q(".page-header")!.nextElementSibling!.querySelector('[data-testid="sparql-editor"]')).not.toBeNull();
  });

  it("CONSTRUCT：N-Triples 读成主谓宾三列", async () => {
    stubAdapter(() => ({
      contentType: "application/n-triples; charset=utf-8",
      body:
        `<urn:utopia:kb:${KB}:entity:11111111-1111-7111-8111-111111111111> ` +
        `<http://www.w3.org/2000/01/rdf-schema#label> "\u661f\u8fb0\u667a\u9020"@zh .\n` +
        `_:b0 <http://example.org/p> "1"^^<http://www.w3.org/2001/XMLSchema#integer> .\n`
    }));
    await mountPage();
    await clickRun();
    expect(text('[data-testid="sparql-result"] th')).toEqual(["主语", "谓词", "宾语"]);
    expect(text('[data-testid="sparql-count"]')).toEqual(["2 条"]);
    expect(text('[data-testid="sparql-result"] td')).toEqual([
      `urn:utopia:kb:${KB}:entity:11111111-1111-7111-8111-111111111111`,
      "http://www.w3.org/2000/01/rdf-schema#label",
      "星辰智造@zh",
      "_:b0",
      "http://example.org/p",
      "1^^integer"
    ]);
    // 只有 IRI 可点（两条里共 3 个）：空白节点的标签只在它自己那条查询里有效，点了也没处用
    expect(text('[data-testid="sparql-result"] td button')).toHaveLength(3);
  });

  it("ASK：只显示一个布尔，没有行数", async () => {
    stubAdapter(() => ({
      contentType: "application/sparql-results+json; charset=utf-8",
      body: '{"head":{},"boolean":true}'
    }));
    await mountPage();
    await clickRun();
    expect(text('[data-testid="sparql-ask"]')).toEqual(["true"]);
    expect(q('[data-testid="sparql-count"]')).toBeNull();
    expect(q('[data-testid="sparql-result"] table')).toBeNull();
  });

  it("截断：响应头 X-Result-Truncated → 结果区带「已截断」", async () => {
    stubAdapter(() => ({
      contentType: "application/sparql-results+json; charset=utf-8",
      body: selectJson([{ s: URI("http://example.org/a") }], ["s"]),
      truncated: true
    }));
    await mountPage();
    await clickRun();
    expect(text('[data-testid="sparql-truncated"]')).toEqual(["已截断"]);
  });

  it("结果过一页（200 行）时分页，不一次画完", async () => {
    stubAdapter(() => ({
      contentType: "application/sparql-results+json; charset=utf-8",
      body: selectJson(
        Array.from({ length: 450 }, (_, i) => ({ n: LIT(String(i)) })),
        ["n"]
      )
    }));
    await mountPage();
    await clickRun();
    expect(text('[data-testid="sparql-count"]')).toEqual(["450 行"]);
    expect(document.body.querySelectorAll('[data-testid="sparql-result"] tbody tr')).toHaveLength(200);
  });
});

describe("SPARQL 页：往编辑器里插", () => {
  const SOURCE = `urn:utopia:kb:${KB}:graph:source:01a2aaaa-0000-7000-8000-000000000001`;
  const IMPORT = `urn:utopia:kb:${KB}:graph:import:01a2aaaa-0000-7000-8000-000000000002`;
  /** 图列表按地址答（GET …/sparql/graphs）；别的请求（查询）照旧回空结果 */
  function stubGraphs(responder: () => Answer, onGraphs?: (config: Record<string, unknown>) => void) {
    PureHttp.axiosInstance.defaults.adapter = async config => {
      if (config.url !== GRAPHS_URL) return noGraphs(config);
      onGraphs?.({ ...config });
      const res = responder();
      const headers = { "content-type": res.contentType };
      if ((res.status ?? 200) < 300) {
        return { data: res.body, status: 200, statusText: "OK", headers, config };
      }
      throw new AxiosError_(
        `Request failed with status code ${res.status}`,
        "ERR_BAD_REQUEST",
        config as never,
        {},
        { data: res.body, status: res.status, statusText: "Error", headers, config } as never
      );
    };
  }
  const graphsJson = (graphs: unknown[]) =>
    JSON.stringify({ graphs });

  it("「图」下拉：派生图、来源图、导入图都在；选一张插入 GRAPH 子句，光标落在花括号里", async () => {
    let seen: Record<string, unknown> = {};
    stubGraphs(
      () => ({
        contentType: "application/json",
        body: graphsJson([
          { kind: "derived", iri: DERIVED, label: null },
          { kind: "import", iri: IMPORT, label: "kb.ttl" },
          { kind: "source", iri: SOURCE, label: "2019 年报" }
        ])
      }),
      config => (seen = config)
    );
    await mountPage();
    // 图列表是另一个端点：GET …/sparql/graphs
    expect(seen.url).toBe(GRAPHS_URL);
    expect(seen.method).toBe("get");
    const select = wrapper!.findComponent({ name: "ElSelect" });
    expect(select.attributes("data-testid")).toBe("sparql-graphs");
    expect(select.props("disabled")).toBe(false);
    expect(
      select.findAllComponents({ name: "ElOption" }).map(o => o.props("label"))
    ).toEqual(["派生图", "导入 · kb.ttl", "来源 · 2019 年报"]);

    const editor = await typeInEditor(DEFAULT_QUERY, DEFAULT_QUERY.length, DEFAULT_QUERY.length);
    select.vm.$emit("update:modelValue", SOURCE);
    await flushPromises();
    const open = `GRAPH <${SOURCE}> {\n  `;
    expect(editor.value).toBe(`${DEFAULT_QUERY}${open}\n}`);
    expect(editor.value.slice(editor.selectionStart - open.length, editor.selectionStart)).toBe(open);
    // 插完不记选中项：回到占位文字，同一张图可以再插
    expect(select.props("modelValue")).toBe("");
  });

  it("图列表取不到：下拉点不动，占位文字换成失败", async () => {
    stubGraphs(() => ({ status: 404, contentType: "application/json", body: '{"error":"Not found"}' }));
    await mountPage();
    const select = wrapper!.findComponent({ name: "ElSelect" });
    expect(select.props("disabled")).toBe(true);
    expect(select.props("placeholder")).toBe("图列表加载失败");
  });

  it("结果里的 IRI：点一下插到光标处，替换选中的那段", async () => {
    stubAdapter(() => ({
      contentType: "application/sparql-results+json; charset=utf-8",
      body: selectJson([{ s: URI("http://example.org/Acme") }], ["s"])
    }));
    await mountPage();
    // 选中的「?s 」三个字符被换成 <IRI>
    const editor = await typeInEditor("?s ?p ?o", 0, 3);
    await clickRun();
    expect(q('[data-testid="sparql-result"] td button')).not.toBeNull();
    q<HTMLButtonElement>('[data-testid="sparql-result"] td button')!.click();
    await flushPromises();
    expect(editor.value).toBe("<http://example.org/Acme>?p ?o");
  });
});

describe("SPARQL 页：拒绝与失败", () => {
  it("语法错误内联显示，带解析器原话；不弹全局提示", async () => {
    stubAdapter(() => ({
      status: 400,
      contentType: "application/json",
      body: JSON.stringify({
        error: "query has a syntax error",
        code: "sparql_syntax",
        detail: "Encountered at line 1, column 1"
      })
    }));
    await mountPage();
    await clickRun();
    expect(text('[data-testid="sparql-error"]')).toEqual([
      "这条查询有语法错误。（Encountered at line 1, column 1）"
    ]);
    expect(q('[data-testid="sparql-result"]')).toBeNull();
    expect(toastMock).not.toHaveBeenCalled();
  });

  it("超时（504）：按错误码说「查询超时」，不说服务器坏了，也不弹「服务不可达」", async () => {
    stubAdapter(() => ({
      status: 504,
      contentType: "application/json",
      body: JSON.stringify({ error: "query timed out", code: "sparql_timeout" })
    }));
    await mountPage();
    await clickRun();
    expect(text('[data-testid="sparql-error"]')).toEqual([S.err.sparql_timeout]);
    expect(S.err.sparql_timeout).toContain("30 秒");
    expect(toastMock).not.toHaveBeenCalled();
  });

  it("忙（429）：照错误码说", async () => {
    stubAdapter(() => ({
      status: 429,
      contentType: "application/json",
      body: JSON.stringify({ error: "busy", code: "sparql_busy" })
    }));
    await mountPage();
    await clickRun();
    expect(text('[data-testid="sparql-error"]')).toEqual([S.err.sparql_busy]);
    expect(toastMock).not.toHaveBeenCalled();
  });

  it("会话过期（401）照旧走全局处置：跳登录页", async () => {
    const redirect = vi.fn();
    vi.mocked(navigation.to).mockImplementation(redirect);
    stubAdapter(() => ({
      status: 401,
      contentType: "application/json",
      body: JSON.stringify({ error: "Not signed in" })
    }));
    await mountPage();
    await clickRun();
    expect(redirect).toHaveBeenCalledTimes(1);
    expect(String(redirect.mock.calls[0][0])).toContain("/login?redirect=");
  });

  it("上一次的结果在下一次失败时撤掉", async () => {
    let fail = false;
    stubAdapter(() =>
      fail
        ? {
            status: 400,
            contentType: "application/json",
            body: JSON.stringify({ error: "no", code: "sparql_dataset_clause" })
          }
        : {
            contentType: "application/sparql-results+json; charset=utf-8",
            body: '{"head":{},"boolean":true}'
          }
    );
    await mountPage();
    await clickRun();
    expect(q('[data-testid="sparql-ask"]')).not.toBeNull();
    fail = true;
    await clickRun();
    expect(q('[data-testid="sparql-ask"]')).toBeNull();
    expect(text('[data-testid="sparql-error"]')).toEqual([S.err.sparql_dataset_clause]);
  });

  it("查询是空的：运行按钮不可点", async () => {
    await mountPage();
    const editor = await typeInEditor("  ", 0, 0);
    expect(q<HTMLButtonElement>('[data-testid="sparql-run"]')!.disabled).toBe(true);
    expect(q('[data-testid="sparql-error"]')).toBeNull();
    expect(editor.value).toBe("  ");
  });

  it("Ctrl+Enter 运行；普通回车换行", async () => {
    stubAdapter(() => ({
      contentType: "application/sparql-results+json; charset=utf-8",
      body: '{"head":{},"boolean":false}'
    }));
    await mountPage();
    const editor = q<HTMLTextAreaElement>('[data-testid="sparql-editor"]')!;
    const plain = editor.dispatchEvent(
      new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true })
    );
    await flushPromises();
    expect(plain).toBe(true);
    expect(q('[data-testid="sparql-ask"]')).toBeNull();
    const withCtrl = editor.dispatchEvent(
      new KeyboardEvent("keydown", { key: "Enter", ctrlKey: true, bubbles: true, cancelable: true })
    );
    await flushPromises();
    expect(withCtrl).toBe(false);
    expect(text('[data-testid="sparql-ask"]')).toEqual(["false"]);
  });
});

describe("SPARQL 页：入口", () => {
  it("侧栏菜单 /workbench/sparql 与不带库的 /sparql 都解析到当前库的图谱查询页", async () => {
    const { resolveLegacyKbPath, resolveKnowledgeMenuPath } = await import(
      "@/composables/useKbContext"
    );
    expect(await resolveKnowledgeMenuPath("/workbench/sparql")).toBe(`/kb/${KB}/sparql`);
    expect(await resolveLegacyKbPath("/sparql")).toBe(`/kb/${KB}/sparql`);
  });
});

describe("SPARQL 结果解析", () => {
  it("N-Triples：转义、语言、数据类型、空白节点、注释行", () => {
    const triples = parseNTriples(
      [
        "# comment",
        '<http://e/s> <http://e/p> "line\\nbreak \\u4e2d \\ud83d\\ude00" .',
        '<http://e/s> <http://e/p> "say \\"hi\\""@en-US .',
        '_:b1 <http://e/p> "3"^^<http://www.w3.org/2001/XMLSchema#integer> .',
        ""
      ].join("\n")
    );
    expect(triples[0].o).toEqual({ type: "literal", value: "line\nbreak 中 😀" });
    expect(triples[1].o).toEqual({ type: "literal", value: 'say "hi"', lang: "en-US" });
    expect(triples[2]).toEqual({
      s: { type: "bnode", value: "b1" },
      p: { type: "uri", value: "http://e/p" },
      o: {
        type: "literal",
        value: "3",
        datatype: "http://www.w3.org/2001/XMLSchema#integer"
      }
    });
  });

  it("N-Triples：读不成一条的行明说", () => {
    expect(() => parseNTriples("not a triple")).toThrow(/not an N-Triples line/);
    expect(() => parseNTriples("<http://e/s> <http://e/p> .")).toThrow(/not an N-Triples line/);
  });

  it("结果 JSON：ASK 与 SELECT（没绑定的变量是 null）", () => {
    expect(parseResultsJson('{"head":{},"boolean":true}')).toEqual({
      kind: "ask",
      value: true
    });
    expect(
      parseResultsJson(
        selectJson(
          [{ s: URI("http://e/a") }, { s: URI("http://e/b"), o: LIT("x") }],
          ["s", "o"]
        )
      )
    ).toEqual({
      kind: "select",
      vars: ["s", "o"],
      rows: [
        [{ type: "uri", value: "http://e/a" }, null],
        [{ type: "uri", value: "http://e/b" }, { type: "literal", value: "x" }]
      ],
      truncated: false
    });
  });
});
