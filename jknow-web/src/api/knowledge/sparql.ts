/* SPARQL 查询（SPARQL 1.1 协议端点 POST /v1/kbs/{id}/sparql）：查询正文直接 POST
   （application/sparql-query），结果按 Accept 协商。页面只认两种结果格式——
   SELECT / ASK 回 SPARQL 结果 JSON，CONSTRUCT / DESCRIBE 回 N-Triples——两种一起写进
   Accept，服务端按查询类型挑第一个可用的（图查询的结果不能是结果 JSON）。
   正文按原始文本读（responseType text）：是哪一种由响应的内容类型定，在这里读成结构；
   截断标记在响应头 X-Result-Truncated。失败由页面内联展示（inlineFailure），
   拒绝措辞仍走 client 的 code → err 表那一条。 */
import { http } from "./client";

/** SPARQL 术语。字面量的 lang / datatype 至多一个有（W3C sparql-results-json） */
export type SparqlTerm =
  | { type: "uri"; value: string }
  | { type: "bnode"; value: string }
  | { type: "literal"; value: string; lang?: string; datatype?: string };

export type SparqlTriple = { s: SparqlTerm; p: SparqlTerm; o: SparqlTerm };

/** SELECT 的行按 vars 对齐：没绑定的变量（OPTIONAL 没命中）是 null */
export type SparqlSelect = {
  kind: "select";
  vars: string[];
  rows: (SparqlTerm | null)[][];
  truncated: boolean;
};
export type SparqlAsk = { kind: "ask"; value: boolean };
export type SparqlTriples = { kind: "triples"; triples: SparqlTriple[]; truncated: boolean };
export type SparqlResult = SparqlSelect | SparqlAsk | SparqlTriples;

const RESULTS_JSON = "application/sparql-results+json";
const N_TRIPLES = "application/n-triples";

/** 结果 JSON 里的一个词条 */
type RawTerm = { type: string; value: string; "xml:lang"?: string; datatype?: string };

function readTerm(raw: RawTerm): SparqlTerm {
  if (raw.type === "uri") return { type: "uri", value: raw.value };
  if (raw.type === "bnode") return { type: "bnode", value: raw.value };
  const literal: SparqlTerm = { type: "literal", value: raw.value };
  if (raw["xml:lang"]) literal.lang = raw["xml:lang"];
  if (raw.datatype) literal.datatype = raw.datatype;
  return literal;
}

/** W3C sparql-results-json：ASK 是 {"head":{},"boolean":…}，SELECT 的行在 results.bindings */
export function parseResultsJson(text: string): SparqlSelect | SparqlAsk {
  const root = JSON.parse(text) as {
    head: { vars?: string[] };
    results?: { bindings?: Record<string, RawTerm>[] };
    boolean?: boolean;
  };
  if (typeof root.boolean === "boolean") return { kind: "ask", value: root.boolean };
  const vars = root.head.vars ?? [];
  const rows = (root.results?.bindings ?? []).map(binding =>
    vars.map(name => (binding[name] ? readTerm(binding[name]) : null))
  );
  return { kind: "select", vars, rows, truncated: false };
}

/* N-Triples 一行的语法（W3C n-triples §2）：主语 IRI 或空白节点、谓词 IRI、宾语三者皆可，
   行尾一个点。捕获组：1 主语 IRI、2 主语空白节点、3 谓词、4 宾语 IRI、5 宾语空白节点、
   6 字面量正文（转义原样）、7 语言、8 数据类型 */
const NT_LINE = /^(?:<([^>]*)>|_:(\S+))\s+<([^>]*)>\s+(?:<([^>]*)>|_:(\S+)|"((?:[^"\\]|\\.)*)"(?:@([A-Za-z0-9-]+)|\^\^<([^>]*)>)?)\s*\.\s*$/;

/** N-Triples 字符串转义（ECHAR / UCHAR） */
function unescape(text: string): string {
  return text.replace(/\\(u[0-9A-Fa-f]{4}|U[0-9A-Fa-f]{8}|.)/g, (seq, body: string) => {
    const esc = body[0];
    if (esc === "u" || esc === "U") return String.fromCodePoint(parseInt(body.slice(1), 16));
    const simple: Record<string, string> = {
      t: "\t",
      b: "\b",
      n: "\n",
      r: "\r",
      f: "\f",
      '"': '"',
      "'": "'",
      "\\": "\\"
    };
    return simple[esc] ?? esc;
  });
}

/** N-Triples 一行一条，空行与 # 注释行跳过；读不成一条的行明说 */
export function parseNTriples(text: string): SparqlTriple[] {
  const out: SparqlTriple[] = [];
  for (const raw of text.split("\n")) {
    const line = raw.trim();
    if (!line || line.startsWith("#")) continue;
    const m = NT_LINE.exec(line);
    if (!m) throw new Error(`not an N-Triples line: ${line}`);
    const s: SparqlTerm = m[1]
      ? { type: "uri", value: m[1] }
      : { type: "bnode", value: m[2] };
    const p: SparqlTerm = { type: "uri", value: m[3] };
    let o: SparqlTerm;
    if (m[4]) o = { type: "uri", value: m[4] };
    else if (m[5]) o = { type: "bnode", value: m[5] };
    else {
      o = { type: "literal", value: unescape(m[6]) };
      if (m[7]) o.lang = m[7];
      if (m[8]) o.datatype = m[8];
    }
    out.push({ s, p, o });
  }
  return out;
}

function header(headers: unknown, name: string): string {
  const map = (headers ?? {}) as Record<string, string>;
  const key = Object.keys(map).find(k => k.toLowerCase() === name);
  return key ? String(map[key]) : "";
}

export async function runSparql(kbId: string, query: string): Promise<SparqlResult> {
  let truncated = false;
  let contentType = "";
  const text = await http.request<string>(`/v1/kbs/${kbId}/sparql`, {
    method: "post",
    data: query,
    headers: { "Content-Type": "application/sparql-query", Accept: `${RESULTS_JSON}, ${N_TRIPLES}` },
    responseType: "text",
    inlineFailure: true,
    beforeResponseCallback: response => {
      truncated = header(response.headers, "x-result-truncated") === "1";
      contentType = header(response.headers, "content-type");
    }
  });
  if (contentType.startsWith(RESULTS_JSON)) {
    const parsed = parseResultsJson(text);
    return parsed.kind === "select" ? { ...parsed, truncated } : parsed;
  }
  if (contentType.startsWith(N_TRIPLES))
    return { kind: "triples", triples: parseNTriples(text), truncated };
  throw new Error(`unexpected SPARQL result content type: ${contentType}`);
}

/** 快照里的一张命名图：派生图没有标签；来源图的标签是来源名，导入图的是导入的文件名 */
export type SparqlGraph =
  | { kind: "derived"; iri: string; label: null }
  | { kind: "source" | "import"; iri: string; label: string };

/** 快照里有哪些命名图（查询页的「图」下拉）：只查库，不装快照 */
export const sparqlGraphs = (kbId: string) =>
  http.request<{ graphs: SparqlGraph[] }>(`/v1/kbs/${kbId}/sparql/graphs`);
