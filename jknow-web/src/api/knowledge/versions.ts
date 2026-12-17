/* 本体版本：发布此刻的本体为一版（Turtle 在内容寻址的文件库里）、两版对比、恢复。
   恢复是导入式的——那一版走本体导入那条路，先出预览（新建 / 更新各几条），确认后落库，
   记成一条导入记录；导入只新建和更新，版本之后新增的项不删。
   每个端点都直接写 http.request（下载也是）：tests/api-snapshot-drift-gate 按调用文本认端点。 */
import { saveAs } from "file-saver";
import { http } from "./client";
import type { RdfDocFormat } from "./shacl";
import type {
  OntologyCompare,
  OntologyRestorePreview,
  OntologyRestoreResult,
  OntologyVersion
} from "./types";

export const ontologyVersions = (kbId: string) =>
  http.request<OntologyVersion[]>(`/v1/kbs/${kbId}/ontology/versions`);

/** 发布此刻的本体；note 是一句说明，可省。读一遍本体再写文件，不限时 */
export const publishOntologyVersion = (kbId: string, note: string) =>
  http.request<OntologyVersion>(`/v1/kbs/${kbId}/ontology/versions`, {
    method: "post",
    data: { note },
    timeout: 0
  });

/** a / b 是版本的 id，或 "current"（此刻的本体） */
export const compareOntologyVersions = (kbId: string, a: string, b: string) =>
  http.request<OntologyCompare>(`/v1/kbs/${kbId}/ontology/versions/compare`, {
    params: { a, b }
  });

export const ontologyRestorePreview = (kbId: string, versionId: string) =>
  http.request<OntologyRestorePreview>(
    `/v1/kbs/${kbId}/ontology/versions/${versionId}/restore`
  );

/** 恢复：走一遍本体导入（含收尾的推导），大库按秒算，不限时 */
export const restoreOntologyVersion = (kbId: string, versionId: string) =>
  http.request<OntologyRestoreResult>(
    `/v1/kbs/${kbId}/ontology/versions/${versionId}/restore`,
    { method: "post", data: "{}", timeout: 0 }
  );

/** 那一版的 Turtle（或别的 RDF 格式）。凭据在请求头里，下载拼不出一个能直接点的链接，
 *  只能这样取回来再存盘；文件名接服务端的 Content-Disposition */
export async function downloadOntologyVersion(
  kbId: string,
  versionId: string,
  format: RdfDocFormat
) {
  let name = "";
  const blob = await http.request<Blob>(`/v1/kbs/${kbId}/ontology/versions/${versionId}`, {
    params: { format },
    responseType: "blob",
    beforeResponseCallback(response: { headers?: unknown }) {
      const headers = (response.headers ?? {}) as Record<string, string>;
      const key = Object.keys(headers).find(k => k.toLowerCase() === "content-disposition");
      const m = /filename="([^"]*)"/.exec(key ? String(headers[key]) : "");
      name = m ? m[1] : "";
    }
  });
  saveAs(blob, name || `kb-${kbId}-ontology-${versionId}.${format}`);
}
