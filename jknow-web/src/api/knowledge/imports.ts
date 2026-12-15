/* RDF 导入（知识库级：一个文件可以同时带本体与实例数据，入口在库设置的「数据导入」节）。
   预览只算不写；导入排一个后台任务，进度与结果看记录。 */
import { http } from "./client";
import type { RdfImportPlan, RdfImportView } from "./types";

/** `nameLang`：实体的主名字用哪种语言（多语言文件里选定的）；没选不带这一项 */
const formOf = (file: File, nameLang?: string | null) => {
  const form = new FormData();
  form.append("file", file, file.name);
  if (nameLang) form.append("name_lang", nameLang);
  return form;
};

/** 上传文件只算出计划（本体 + 实例两块），一个字节都不写库 */
export const previewRdfImport = (kbId: string, file: File, nameLang?: string | null) =>
  http.request<RdfImportPlan>(`/v1/kbs/${kbId}/imports/preview`, {
    method: "post",
    data: formOf(file, nameLang),
    // RDF 文件上传解析不限时（同 client.ts 取舍注释）
    timeout: 0
  });

/** 导入：存原文、建记录、排任务——服务端重新算一遍计划再落库 */
export const applyRdfImport = (kbId: string, file: File, nameLang?: string | null) =>
  http.request<{ id: string }>(`/v1/kbs/${kbId}/imports`, {
    method: "post",
    data: formOf(file, nameLang),
    timeout: 0
  });

export const rdfImports = (kbId: string) =>
  http.request<{ imports: RdfImportView[] }>(`/v1/kbs/${kbId}/imports`);

/** 一条记录：进度轮询看它 */
export const rdfImport = (kbId: string, id: string) =>
  http.request<RdfImportView>(`/v1/kbs/${kbId}/imports/${id}`);

/** 重新导入：用那条记录的原文再排一次 */
export const retryRdfImport = (kbId: string, id: string) =>
  http.request<{ id: string }>(`/v1/kbs/${kbId}/imports/${id}/retry`, {
    method: "post",
    data: "{}"
  });

/** 库里现在有多少实体、事实是导进来的（重建知识图谱的确认框要写明） */
export const importedCounts = (kbId: string) =>
  http.request<{ entities: number; facts: number }>(`/v1/kbs/${kbId}/imports/summary`);
