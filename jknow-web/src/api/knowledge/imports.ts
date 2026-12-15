/* 数据导入（知识库级，入口在库设置的「数据导入」节）：两类导入共用一张记录表与一组接口——
   RDF（一个文件可以同时带本体与实例数据）与表格（一张表按映射落成实体与事实）。
   预览只算不写；导入排一个后台任务，进度与结果看记录。
   每个端点都直接写 http.request（不抽上传助手）：tests/api-snapshot-drift-gate 按调用文本认端点。 */
import { http } from "./client";
import type {
  RdfImportPlan,
  RdfImportView,
  TableImportMapping,
  TableImportPreview
} from "./types";

/** `nameLang`：实体的主名字用哪种语言（多语言文件里选定的）；没选不带这一项 */
const rdfForm = (file: File, nameLang?: string | null) => {
  const form = new FormData();
  form.append("file", file, file.name);
  if (nameLang) form.append("name_lang", nameLang);
  return form;
};

/** 表格导入的上传：文件 + 映射（必带）；预览时映射可缺，另可带工作表名 */
const tableForm = (file: File, mapping?: TableImportMapping, sheet?: string) => {
  const form = new FormData();
  form.append("file", file, file.name);
  if (sheet) form.append("sheet", sheet);
  if (mapping) form.append("mapping", JSON.stringify(mapping));
  return form;
};

/** 上传文件只算出计划（本体 + 实例两块），一个字节都不写库 */
export const previewRdfImport = (kbId: string, file: File, nameLang?: string | null) =>
  http.request<RdfImportPlan>(`/v1/kbs/${kbId}/imports/preview`, {
    method: "post",
    data: rdfForm(file, nameLang),
    // RDF 文件上传解析不限时（同 client.ts 取舍注释）
    timeout: 0
  });

/** 导入：存原文、建记录、排任务——服务端重新算一遍计划再落库 */
export const applyRdfImport = (kbId: string, file: File, nameLang?: string | null) =>
  http.request<{ id: string }>(`/v1/kbs/${kbId}/imports`, {
    method: "post",
    data: rdfForm(file, nameLang),
    timeout: 0
  });

/** 表格导入的预览：换工作表看表头带 `sheet`；带了映射再算能映射的列与计划 */
export const previewTableImport = (
  kbId: string,
  file: File,
  form: { sheet?: string; mapping?: TableImportMapping }
) =>
  http.request<TableImportPreview>(`/v1/kbs/${kbId}/imports/table/preview`, {
    method: "post",
    data: tableForm(file, form.mapping, form.sheet),
    // 大表读一遍是按秒算的
    timeout: 0
  });

/** 表格导入：存原文、记下映射、建记录、排任务 */
export const applyTableImport = (kbId: string, file: File, mapping: TableImportMapping) =>
  http.request<{ id: string }>(`/v1/kbs/${kbId}/imports/table`, {
    method: "post",
    data: tableForm(file, mapping),
    timeout: 0
  });

export const rdfImports = (kbId: string) =>
  http.request<{ imports: RdfImportView[] }>(`/v1/kbs/${kbId}/imports`);

/** 一条记录：进度轮询看它 */
export const rdfImport = (kbId: string, id: string) =>
  http.request<RdfImportView>(`/v1/kbs/${kbId}/imports/${id}`);

/** 重新导入：用那条记录的原文（和当时的选择）再排一次——按它是哪一类导入走 */
export const retryRdfImport = (kbId: string, id: string) =>
  http.request<{ id: string }>(`/v1/kbs/${kbId}/imports/${id}/retry`, {
    method: "post",
    data: "{}"
  });

/** 库里现在有多少实体、事实是导进来的（重建知识图谱的确认框要写明） */
export const importedCounts = (kbId: string) =>
  http.request<{ entities: number; facts: number }>(`/v1/kbs/${kbId}/imports/summary`);
