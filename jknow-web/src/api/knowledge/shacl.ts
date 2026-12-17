/* 约束校验（SHACL）：形状随 RDF 导入进库，校验跑在 SPARQL 端点那张默认图的快照上。
   概要（最近一遍 + 形状文档 + 开着的各几条）、跑一遍、结果分页、接受一处，加两份可下载的
   RDF——形状文档（导入的形状 + 本体的约束写成的 SHACL）与校验报告（sh:ValidationReport）。
   结果落库的规矩同公理违规：新检出的开着、这一轮没再检出的结案、人接受过的不再翻出来。
   每个端点都直接写 http.request（下载也是）：tests/api-snapshot-drift-gate 按调用文本认端点。 */
import { saveAs } from "file-saver";
import { http } from "./client";
import type {
  ShaclResults,
  ShaclSeverity,
  ShaclStatus,
  ShaclSummary,
  ShaclValidateResponse
} from "./types";

export const shaclSummary = (kbId: string) =>
  http.request<ShaclSummary>(`/v1/kbs/${kbId}/shacl`);

/** 跑一遍：同步返回这一轮的账与面板要的那一块。装快照再校验，大库按秒算，不限时 */
export const shaclValidate = (kbId: string) =>
  http.request<ShaclValidateResponse>(`/v1/kbs/${kbId}/shacl/validate`, {
    method: "post",
    timeout: 0
  });

/** 一页结果：按状态与严重度筛，服务端排序（违规 → 警告 → 提示，再按最近检出时间） */
export const shaclResults = (
  kbId: string,
  q: { status: ShaclStatus; severity: ShaclSeverity | null; limit: number; offset: number }
) =>
  http.request<ShaclResults>(`/v1/kbs/${kbId}/shacl/results`, {
    params: {
      status: q.status,
      severity: q.severity ?? undefined,
      limit: q.limit,
      offset: q.offset
    }
  });

/** 人认可这一处：接受过的以后再检出也不翻回待处理 */
export const shaclAccept = (kbId: string, violationId: string) =>
  http.request<{ ok: boolean }>(
    `/v1/kbs/${kbId}/shacl/results/${violationId}/accept`,
    { method: "post", data: "{}" }
  );

/** 形状文档 / 校验报告的下载格式（服务端认的键） */
export type RdfDocFormat = "ttl" | "nt" | "rdfxml" | "jsonld";

function header(headers: unknown, name: string): string {
  const map = (headers ?? {}) as Record<string, string>;
  const key = Object.keys(map).find(k => k.toLowerCase() === name);
  return key ? String(map[key]) : "";
}

/** 响应头 Content-Disposition 里的文件名（服务端写成 attachment; filename="…"） */
function dispositionFilename(value: string): string {
  const m = /filename="([^"]*)"/.exec(value);
  return m ? m[1] : "";
}

/** 接住服务端给的文件名：read 交给请求的 beforeResponseCallback，读完从 name 取。
 *  凭据在请求头里，下载拼不出一个能直接点的链接，只能这样取回来再存盘 */
function receivedName() {
  let name = "";
  return {
    read(response: { headers?: unknown }) {
      name = dispositionFilename(header(response.headers, "content-disposition"));
    },
    get name() {
      return name;
    }
  };
}

export async function shaclShapesDoc(kbId: string, format: RdfDocFormat) {
  const file = receivedName();
  const blob = await http.request<Blob>(`/v1/kbs/${kbId}/shacl/shapes`, {
    params: { format },
    responseType: "blob",
    beforeResponseCallback: file.read
  });
  saveAs(blob, file.name || `kb-${kbId}-shacl-shapes.${format}`);
}

export async function shaclReportDoc(kbId: string, format: RdfDocFormat) {
  const file = receivedName();
  const blob = await http.request<Blob>(`/v1/kbs/${kbId}/shacl/report`, {
    params: { format },
    responseType: "blob",
    beforeResponseCallback: file.read
  });
  saveAs(blob, file.name || `kb-${kbId}-shacl-report.${format}`);
}
