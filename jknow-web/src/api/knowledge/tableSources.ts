/* 数据库表来源（V0127，原系统没有这个功能）：把挂载的数据源里的表按映射持续同步进图谱。
   向导三步各要一个读接口——可选的数据源、表结构、（选了实体类之后）能映射的属性与关系；
   外加单表预演与右侧的实体列表。来源本身的建 / 改 / 删走 sources.ts 那三个函数
   （kind = database，config 是 { data_source_id, tables }）。
   每个端点都直接写 http.request：tests/api-snapshot-drift-gate 按调用文本认端点。 */
import { http } from "./client";
import type { TableSourceTable } from "./types";

/** 向导第一步的下拉：已挂载的数据源；能挂载的人（库管理员）还看得到授了权、没挂载的 */
export const tableSourceOptions = (kbId: string) =>
  http.request<{ datasources: TableSourceOption[] }>(
    `/v1/kbs/${kbId}/database-sources/options`
  );

export interface TableSourceOption {
  id: string;
  name: string;
  engine: string;
  /** 无凭据的连接摘要（host:port/db） */
  summary: string | null;
  mounted: boolean;
}

/** 一个数据源的表与列。表名是 schema.table；只有 PostgreSQL、MySQL 带得出主键、外键与表注释 */
export const tableSourceSchema = (kbId: string, dataSourceId: string) =>
  http.request<{ engine: string; tables: TableSourceSchemaTable[] }>(
    `/v1/kbs/${kbId}/database-sources/schema`,
    { params: { data_source_id: dataSourceId } }
  );

export interface TableSourceSchemaTable {
  table: string;
  /** 建表时写的注释；没写、或引擎读不出（PostgreSQL、MySQL 之外）是 null */
  comment: string | null;
  columns: {
    name: string;
    type: string;
    comment: string | null;
    primary_key: boolean;
    references_table: string | null;
  }[];
}

/** 映射一步的下拉：能选的实体类；带了实体类再给这个类能映射的属性与关系（与导入表格同一份口径） */
export const tableSourceOntology = (kbId: string, entityType?: string) =>
  http.request<{
    entity_types: { key: string; label: string }[];
    /** 关系带值域（类的 key，含下级）：按主键连接时默认指到映射成这些类的表上 */
    targets?: {
      kind: "attribute" | "relation";
      key: string;
      label: string | null;
      ranges?: string[];
    }[];
  }>(`/v1/kbs/${kbId}/database-sources/ontology`, {
    params: entityType ? { entity_type: entityType } : {}
  });

/** 预演请求里「本来源里其余几张表」现在的样子：按主键连的关系指着它们，服务端要对着它们校验。
 *  新建时来源还不存在，只能从请求里知道；类、名称列还没选的是 null */
export interface TableSourceSibling {
  table: string;
  key_columns: string[];
  entity_type: string | null;
  name_column: string | null;
}

/** 单表预演：读最前面的一页，算会建多少、哪些格子有问题。只读不写。
 *  映射没配齐（没有主键列 / 类 / 名称列，或一列都没映射）时只回样例，账是 null */
export const tableSourcePreview = (
  kbId: string,
  body: {
    data_source_id: string;
    source_id?: string;
    table: TableSourceTable;
    tables?: TableSourceSibling[];
  }
) =>
  http.request<TableSourcePreview>(`/v1/kbs/${kbId}/database-sources/preview`, {
    method: "post",
    data: body
  });

export interface TableSourcePreview {
  table: string;
  scanned: number;
  truncated: boolean;
  /** 最前面几行的样例：每行一个 { 列名: 值 } */
  sample: Record<string, unknown>[];
  counts: {
    created: number;
    updated: number;
    relations: number;
    objects_created: number;
    object_not_found: number;
    object_ambiguous: number;
    value_mismatch: number;
    row_without_name: number;
  } | null;
  problems: { row: number; column: string; reason: string }[];
  problems_truncated: boolean;
}

/** 这个来源同步进来的实体：q 名称模糊、type 类的 key、table 表、分页 */
export const tableSourceEntities = (
  kbId: string,
  sourceId: string,
  query: { q?: string; type?: string; table?: string; page: number; size: number }
) =>
  http.request<{ entities: TableSourceEntity[]; total: number; page: number; size: number }>(
    `/v1/kbs/${kbId}/database-sources/${sourceId}/entities`,
    {
      params: {
        ...(query.q ? { q: query.q } : {}),
        ...(query.type ? { type: query.type } : {}),
        ...(query.table ? { table: query.table } : {}),
        page: query.page,
        size: query.size
      }
    }
  );

export interface TableSourceEntity {
  id: string;
  name: string;
  type_key: string | null;
  type_label: string | null;
  table: string;
  updated_at: string;
}
