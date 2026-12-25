/* 数据库来源向导（V0127）：三步的走法，与提交出去的配置。
   选数据源（名字跟着走）→ 勾表（表名对得上本体的类、主键与名称列读得出，就自动选上）→ 逐表映射
   （与导入表格共用一张表单，多出主键列、筛选条件、关系列的连法；配齐一张预演一张）。
   契约面是 createSource / updateSource 的请求体：界面上配成什么样，送出去的就是什么样。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises, type VueWrapper } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { DatabaseSourceWizard } from "@/views/jknow/knowledge/library/database-source-wizard";
import type { SourceView, TableSourceTable } from "@/api/knowledge/types";
import type {
  TableSourceOption,
  TableSourcePreview,
  TableSourceSchemaTable
} from "@/api/knowledge/tableSources";
import { S } from "@/i18n";

const m = vi.hoisted(() => ({
  options: vi.fn(),
  schema: vi.fn(),
  ontology: vi.fn(),
  preview: vi.fn(),
  create: vi.fn(),
  update: vi.fn()
}));
vi.mock("@/api/knowledge/tableSources", () => ({
  tableSourceOptions: m.options,
  tableSourceSchema: m.schema,
  tableSourceOntology: m.ontology,
  tableSourcePreview: m.preview,
  tableSourceEntities: vi.fn()
}));
vi.mock("@/api/knowledge/sources", () => ({
  createSource: m.create,
  updateSource: m.update,
  sources: vi.fn(),
  sourceToken: vi.fn(),
  rotateSourceToken: vi.fn()
}));

const OPTIONS: { datasources: TableSourceOption[] } = {
  datasources: [
    {
      id: "ds1",
      name: "ERP",
      engine: "postgresql",
      summary: "db.local:5432/erp",
      mounted: true
    },
    {
      id: "ds2",
      name: "数仓",
      engine: "mysql",
      summary: "dw.local:3306/dw",
      mounted: true
    }
  ]
};

type Column = TableSourceSchemaTable["columns"][number];
const col = (name: string, over: Partial<Column> = {}): Column => ({
  name,
  type: "text",
  comment: null,
  primary_key: false,
  references_table: null,
  ...over
});
const SUPPLIER: TableSourceSchemaTable = {
  table: "public.supplier",
  comment: null,
  columns: [
    col("id", { type: "integer", primary_key: true }),
    col("name"),
    col("phone"),
    col("group_id", { type: "integer", references_table: "public.supplier_group" })
  ]
};
const GROUP: TableSourceSchemaTable = {
  table: "public.supplier_group",
  comment: null,
  columns: [
    col("id", { type: "integer", primary_key: true }),
    col("title"),
    col("level")
  ]
};
const REGION: TableSourceSchemaTable = {
  table: "public.region",
  comment: null,
  columns: [
    col("code", { primary_key: true }),
    col("title"),
    col("name")
  ]
};
const AUDIT: TableSourceSchemaTable = {
  table: "public.audit_log",
  comment: null,
  columns: [col("id", { primary_key: true }), col("note")]
};
/** PostgreSQL：读得出主键与外键 */
const SCHEMA = { engine: "postgresql", tables: [SUPPLIER, GROUP, REGION, AUDIT] };
/** 读不出主键的引擎：主键列得自己选 */
const NO_KEY_SCHEMA = {
  engine: "clickhouse",
  tables: [{ ...SUPPLIER, columns: SUPPLIER.columns.map(c => ({ ...c, primary_key: false })) }]
};

const ENTITY_TYPES = [
  { key: "supplier", label: "Supplier" },
  { key: "supplier_group", label: "Supplier group" },
  { key: "region", label: "Region" }
];
type Target = { kind: "attribute" | "relation"; key: string; label: string | null };
const TARGETS: Record<string, Target[]> = {
  // 标签与列名一样（group_id）、key 与列名一样（phone）的自动对上
  supplier: [
    { kind: "attribute", key: "phone", label: null },
    { kind: "relation", key: "in_group", label: "group_id" }
  ],
  supplier_group: [{ kind: "attribute", key: "level", label: null }],
  region: [{ kind: "attribute", key: "title", label: null }]
};

const ROWS: Record<string, Record<string, unknown>[]> = {
  "public.supplier": [
    { id: 1, name: "Acme", phone: "13800000000", group_id: 10 },
    { id: 2, name: "BlueSea", phone: null, group_id: 10 }
  ],
  "public.supplier_group": [
    { id: 10, title: "Global", level: "A" },
    { id: 11, title: "Local", level: "B" }
  ],
  "public.region": [{ code: "EU", title: "Europe", name: "欧洲" }],
  "public.audit_log": [{ id: 1, note: "first" }]
};

/** 映射没配齐时服务端只回样例，账是 null */
const shape = (table: string): TableSourcePreview => ({
  table,
  scanned: 2,
  truncated: false,
  sample: ROWS[table] ?? [],
  counts: null,
  problems: [],
  problems_truncated: false
});
/** 供应商表的账：两行新建、一条关系连不上宾语、一格值对不上 */
const SUPPLIER_PREVIEW: TableSourcePreview = {
  table: "public.supplier",
  scanned: 2,
  truncated: false,
  sample: ROWS["public.supplier"],
  counts: {
    created: 2,
    updated: 1,
    relations: 2,
    objects_created: 0,
    object_not_found: 1,
    object_ambiguous: 0,
    value_mismatch: 1,
    row_without_name: 0
  },
  problems: [{ row: 3, column: "phone", reason: "value_mismatch" }],
  problems_truncated: false
};
const counted = (table: string): TableSourcePreview => ({
  ...shape(table),
  counts: {
    created: 2,
    updated: 0,
    relations: 0,
    objects_created: 0,
    object_not_found: 0,
    object_ambiguous: 0,
    value_mismatch: 0,
    row_without_name: 0
  }
});

const SUPPLIER_CONFIG: TableSourceTable = {
  table: "public.supplier",
  key_columns: ["id"],
  entity_type: "supplier",
  name_column: "name",
  columns: [
    { column: "phone", target: { kind: "attribute", key: "phone" } },
    {
      column: "group_id",
      target: { kind: "relation", key: "in_group", by: "key", table: "public.supplier_group", column: "id" }
    }
  ]
};
const GROUP_CONFIG: TableSourceTable = {
  table: "public.supplier_group",
  key_columns: ["id"],
  entity_type: "supplier_group",
  name_column: "title",
  columns: [{ column: "level", target: { kind: "attribute", key: "level" } }]
};
function databaseSource(tables: TableSourceTable[] = [SUPPLIER_CONFIG]): SourceView {
  return {
    id: "s1",
    kind: "database",
    name: "ERP",
    config: { data_source_id: "ds1", tables },
    icon: null,
    sync_interval_minutes: 60,
    sync_cron: null,
    last_sync_at: null,
    last_sync_status: "never",
    last_sync_error: null,
    last_sync_added: 0,
    doc_count: 0,
    missing_count: 0
  } as SourceView;
}

let mounted: VueWrapper | null = null;
let queryClient: QueryClient | null = null;

function mountWizard(props: Record<string, unknown> = {}) {
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  mounted = mount(DatabaseSourceWizard, {
    props: { kbId: "kb1", onDone: vi.fn(), ...props },
    global: { plugins: [ElementPlus, [VueQueryPlugin, { queryClient }]] }
  });
  return mounted;
}

const text = () => document.body.textContent ?? "";
const byId = (id: string) => document.body.querySelector(`[data-testid="${id}"]`);
const button = (id: string) => byId(id) as HTMLButtonElement;
async function click(target: Element | undefined | null) {
  expect(target, "要点的元素存在").toBeTruthy();
  target!.dispatchEvent(new MouseEvent("click", { bubbles: true }));
  await flushPromises();
}
/** 弹窗里的那一个下拉（UDialog Teleport 到 body，组件按树找） */
const select = (testid: string) =>
  mounted!.findAllComponents({ name: "ElSelect" }).find(
    c => c.attributes("data-testid") === testid
  );
/** ElInput 把透传属性挂在里面的 input 上，不在根元素 */
const input = (testid: string) =>
  mounted!.findAllComponents({ name: "ElInput" }).find(
    c => c.element.querySelector("input")?.getAttribute("data-testid") === testid
  );
/** 在下拉里选一个值 */
async function choose(testid: string, value: string | string[]) {
  const s = select(testid);
  expect(s, `下拉 ${testid} 在`).toBeTruthy();
  s!.vm.$emit("change", value);
  await flushPromises();
}
async function type(testid: string, value: string) {
  expect(input(testid), `输入框 ${testid} 在`).toBeTruthy();
  input(testid)!.vm.$emit("update:modelValue", value);
  await flushPromises();
}
async function pickDataSource(id: string) {
  const s = select("db-source-datasource");
  expect(s, "下拉 db-source-datasource 在").toBeTruthy();
  s!.vm.$emit("update:modelValue", id);
  await flushPromises();
}
/** 第二步里勾 / 取消勾一张表 */
async function check(table: string, on: boolean) {
  const box = mounted!.findAllComponents({ name: "ElCheckbox" }).find(c =>
    c.element.closest(`[data-testid="db-source-table-${table}"]`)
  );
  expect(box, `第二步里有表 ${table}`).toBeTruthy();
  box!.vm.$emit("change", on);
  await flushPromises();
}
const toTables = () => click(button("db-source-next"));
const toMapping = () => click(button("db-source-next"));
/** 第三步左侧那张表的那一枚状态（配齐 / 未完成） */
const chip = (table: string) => byId(`db-source-pick-${table}`)!.textContent ?? "";

type PreviewBody = {
  data_source_id: string;
  source_id?: string;
  table: TableSourceTable;
  tables?: { table: string }[];
};
const lastPreview = () => m.preview.mock.calls[m.preview.mock.calls.length - 1][1] as PreviewBody;

beforeEach(() => {
  localStorage.clear();
  localStorage.setItem("utopia.lang", "en");
  vi.clearAllMocks();
  m.options.mockResolvedValue(OPTIONS);
  m.schema.mockResolvedValue(SCHEMA);
  m.ontology.mockImplementation(async (_kb: string, entityType?: string) =>
    entityType ? { entity_types: ENTITY_TYPES, targets: TARGETS[entityType] } : { entity_types: ENTITY_TYPES }
  );
  // 没带映射的只回样例；带了映射按表回一份账（供应商表那份带问题）
  m.preview.mockImplementation(async (_kb: string, body: PreviewBody) =>
    body.table.key_columns.length ? (body.table.table === "public.supplier" ? SUPPLIER_PREVIEW : counted(body.table.table)) : shape(body.table.table)
  );
});
afterEach(() => {
  mounted?.unmount();
  mounted = null;
  queryClient?.clear();
  document.body.innerHTML = "";
});

describe("数据库来源向导：第一步选数据源", () => {
  it("名字跟着数据源走；自己改过的，换数据源时不动；名字空着点不动「下一步」", async () => {
    mountWizard();
    await flushPromises();
    expect(m.options).toHaveBeenCalledWith("kb1");
    expect(button("db-source-next").disabled).toBe(true);
    expect(m.schema).not.toHaveBeenCalled();

    await pickDataSource("ds1");
    expect(m.schema).toHaveBeenCalledWith("kb1", "ds1");
    expect(m.ontology).toHaveBeenCalledWith("kb1");
    expect(input("db-source-name")!.props("modelValue")).toBe("ERP");
    expect(button("db-source-next").disabled).toBe(false);

    await type("db-source-name", "供应商主数据");
    await pickDataSource("ds2");
    expect(m.schema).toHaveBeenLastCalledWith("kb1", "ds2");
    expect(input("db-source-name")!.props("modelValue")).toBe("供应商主数据");

    await type("db-source-name", "");
    expect(button("db-source-next").disabled).toBe(true);
    // 名字空着：换了数据源还是跟着来
    await pickDataSource("ds1");
    expect(input("db-source-name")!.props("modelValue")).toBe("ERP");
  });

  it("一个数据源都没有：说没有，点不动「下一步」", async () => {
    m.options.mockResolvedValue({ datasources: [] });
    mountWizard();
    await flushPromises();
    expect(text()).toContain(S.dbSource.noDataSources);
    expect(button("db-source-next").disabled).toBe(true);
  });

  it("表结构读不出来（连不上、没权限）：第二步说原因，不说「没有匹配的表」；「刷新结构」再读一次", async () => {
    m.schema.mockRejectedValueOnce(new Error("schema_sync_failed"));
    mountWizard();
    await flushPromises();
    await pickDataSource("ds1");
    await toTables();

    expect(byId("db-source-schema-error")!.textContent).toContain("schema_sync_failed");
    expect(text()).not.toContain(S.dbSource.noTables);
    expect(button("db-source-next").disabled).toBe(true);

    await click(
      mounted!.findAllComponents({ name: "ElButton" }).find(b => b.text() === S.dbSource.refreshSchema)!
        .element
    );
    expect(m.schema).toHaveBeenCalledTimes(2);
    expect(byId("db-source-schema-error")).toBeNull();
    expect(byId("db-source-table-public.supplier")).not.toBeNull();
  });
});

describe("数据库来源向导：三步配下来，提交的就是配出来的那份", () => {
  it("勾表 → 自动对上的映射 → 改筛选与一列的去向 → 建来源", async () => {
    m.create.mockResolvedValue({ source: { id: "s9" } });
    const onDone = vi.fn();
    mountWizard({ onDone });
    await flushPromises();
    await pickDataSource("ds1");
    await toTables();

    // 第二步：表都列出来；搜索不分大小写；一张没勾时点不动「下一步」
    expect(byId("db-source-table-public.supplier")).not.toBeNull();
    expect(byId("db-source-table-public.audit_log")).not.toBeNull();
    expect(button("db-source-next").disabled).toBe(true);
    await type("db-source-table-search", "SUPPLIER");
    expect(byId("db-source-table-public.supplier_group")).not.toBeNull();
    expect(byId("db-source-table-public.audit_log")).toBeNull();
    expect(byId("db-source-table-public.region")).toBeNull();
    await type("db-source-table-search", "");

    // 勾「供应商组」：表名对得上类的 key，类自动选上；没有叫 name 的列，名称列留空
    await check("public.supplier_group", true);
    expect(m.ontology).toHaveBeenLastCalledWith("kb1", "supplier_group");
    expect(button("db-source-next").disabled).toBe(false);
    // 勾「供应商」：主键、名称列带出来，同名列自动对上
    await check("public.supplier", true);
    expect(m.ontology).toHaveBeenLastCalledWith("kb1", "supplier");
    await toMapping();

    // 第三步：左侧是勾过的表；先停在第一张（供应商组），它还缺名称列
    expect(chip("public.supplier_group")).toContain(S.dbSource.incomplete);
    expect(chip("public.supplier")).toContain(S.dbSource.complete);
    expect(button("db-source-submit").disabled).toBe(true);
    // 没配齐：只读样例给用户看长什么样，不出账
    expect(lastPreview()).toEqual({
      data_source_id: "ds1",
      table: { table: "public.supplier_group", key_columns: [], entity_type: "", name_column: "", columns: [] }
    });
    expect(byId("table-import-sample")!.textContent).toContain("Global");
    expect(byId("db-source-preview")).toBeNull();

    await choose("table-import-name-column", "title");
    // 预演请求带着本来源里其余的表（按主键连的关系要对着它们校验）
    expect(lastPreview()).toEqual({
      data_source_id: "ds1",
      table: {
        table: "public.supplier_group",
        key_columns: ["id"],
        entity_type: "supplier_group",
        name_column: "title",
        columns: [{ column: "level", target: { kind: "attribute", key: "level" } }]
      },
      tables: [{ table: "public.supplier", key_columns: ["id"], entity_type: "supplier", name_column: "name" }]
    });
    expect(chip("public.supplier_group")).toContain(S.dbSource.complete);

    // 切到「供应商」：主键列、同名列的去向、外键列按主键连到「供应商组」
    await click(byId("db-source-pick-public.supplier"));
    expect(select("db-source-key-columns")!.props("modelValue")).toEqual(["id"]);
    expect(select("table-import-target-phone")!.props("modelValue")).toBe("attribute:phone");
    expect(select("table-import-target-group_id")!.props("modelValue")).toBe("relation:in_group");
    expect(select("db-source-link-group_id")!.props("modelValue")).toBe("key");
    expect(select("db-source-link-table-group_id")!.props("modelValue")).toBe("public.supplier_group");
    // 目标表下拉后面跟着它的主键列名
    expect(byId("db-source-link-table-group_id")!.nextElementSibling!.textContent).toBe("id");
    // 样例的表头标出主键列（只标主键那几列）
    const heads = [...byId("table-import-sample")!.querySelectorAll("th")].map(h => h.textContent ?? "");
    expect(heads[0]).toContain(S.dbSource.key);
    expect(heads.slice(1).join()).not.toContain(S.dbSource.key);
    // 预演的账与有问题的格子
    const previewText = byId("db-source-preview")!.textContent ?? "";
    expect(previewText).toContain(S.dbSource.createdN(2));
    expect(previewText).toContain(S.dbSource.updatedN(1));
    expect(previewText).toContain(S.tableImport.relationsN(2));
    expect(previewText).not.toContain(S.tableImport.objectsN(0));
    expect(byId("db-source-problem")!.textContent).toContain(
      S.tableImport.cell("phone", (S.tableImport.reasons as Record<string, string>).value_mismatch, 3)
    );

    // 筛选条件：去掉首尾空白后送
    await type("db-source-filter", "  active = true ");
    expect(lastPreview().table.filter).toBe("active = true");
    // 一列改成不导：这一列不进映射
    await choose("table-import-target-phone", "-");
    expect(lastPreview().table.columns).toEqual([
      {
        column: "group_id",
        target: { kind: "relation", key: "in_group", by: "key", table: "public.supplier_group", column: "id" }
      }
    ]);

    await click(button("db-source-submit"));
    expect(m.create).toHaveBeenCalledWith("kb1", {
      kind: "database",
      name: "ERP",
      config: {
        data_source_id: "ds1",
        tables: [
          {
            table: "public.supplier_group",
            key_columns: ["id"],
            entity_type: "supplier_group",
            name_column: "title",
            columns: [{ column: "level", target: { kind: "attribute", key: "level" } }]
          },
          {
            table: "public.supplier",
            key_columns: ["id"],
            entity_type: "supplier",
            name_column: "name",
            filter: "active = true",
            columns: [
              {
                column: "group_id",
                target: { kind: "relation", key: "in_group", by: "key", table: "public.supplier_group", column: "id" }
              }
            ]
          }
        ]
      },
      icon: null,
      sync_interval_minutes: null,
      sync_cron: null
    });
    expect(onDone).toHaveBeenCalledWith("s9");
  });

  it("「上一步」回去减一张表，再进来左侧就少了它", async () => {
    mountWizard();
    await flushPromises();
    await pickDataSource("ds1");
    await toTables();
    await check("public.supplier", true);
    await check("public.region", true);
    await toMapping();
    expect(byId("db-source-pick-public.supplier")).not.toBeNull();
    expect(byId("db-source-pick-public.region")).not.toBeNull();

    await click(button("db-source-prev"));
    expect(byId("db-source-table-public.supplier")).not.toBeNull();
    await check("public.region", false);
    await toMapping();
    expect(byId("db-source-pick-public.supplier")).not.toBeNull();
    expect(byId("db-source-pick-public.region")).toBeNull();
    expect(m.create).not.toHaveBeenCalled();
  });
});

describe("数据库来源向导：主键必选", () => {
  it("读不出主键的表：主键列得自己选，没选之前不算配齐、不能提交", async () => {
    m.schema.mockResolvedValue(NO_KEY_SCHEMA);
    mountWizard();
    await flushPromises();
    await pickDataSource("ds1");
    await toTables();
    await check("public.supplier", true);
    await toMapping();

    expect(select("db-source-key-columns")!.props("modelValue")).toEqual([]);
    expect(chip("public.supplier")).toContain(S.dbSource.incomplete);
    expect(button("db-source-submit").disabled).toBe(true);

    await choose("db-source-key-columns", ["id"]);
    expect(lastPreview().table.key_columns).toEqual(["id"]);
    expect(chip("public.supplier")).toContain(S.dbSource.complete);
    expect(button("db-source-submit").disabled).toBe(false);
  });

  it("表名对不上本体的类：类要自己选；一列都没映射也不算配齐", async () => {
    mountWizard();
    await flushPromises();
    await pickDataSource("ds1");
    await toTables();
    await check("public.audit_log", true);
    await toMapping();
    expect(select("table-import-entity-type")!.props("modelValue")).toBeNull();
    expect(select("table-import-name-column")!.props("disabled")).toBe(true);

    await choose("table-import-entity-type", "supplier");
    expect(m.ontology).toHaveBeenLastCalledWith("kb1", "supplier");
    await choose("table-import-name-column", "note");
    // 名称列之外一列都没映射：表单里没有可下的去向
    expect(chip("public.audit_log")).toContain(S.dbSource.incomplete);
    expect(button("db-source-submit").disabled).toBe(true);
    expect(lastPreview().table).toEqual({
      table: "public.audit_log",
      key_columns: [],
      entity_type: "",
      name_column: "",
      columns: []
    });
  });
});

describe("数据库来源向导：关系列怎么连", () => {
  const byKeyOption = () =>
    select("db-source-link-group_id")!.findAllComponents({ name: "ElOption" }).find(
      o => o.props("value") === "key"
    )!;

  it("默认按名字连；本来源里没有别的单列主键表时选不了「按主键」", async () => {
    mountWizard();
    await flushPromises();
    await pickDataSource("ds1");
    await toTables();
    await check("public.supplier", true);
    await toMapping();

    expect(select("db-source-link-group_id")!.props("modelValue")).toBe("name");
    expect(select("db-source-link-table-group_id")).toBeUndefined();
    expect(lastPreview().table.columns).toContainEqual({
      column: "group_id",
      target: { kind: "relation", key: "in_group" }
    });
    expect(byKeyOption().props("disabled")).toBe(true);
    // 选了也不变
    await choose("db-source-link-group_id", "key");
    expect(select("db-source-link-group_id")!.props("modelValue")).toBe("name");
  });

  it("勾了另一张单列主键的表：能按主键连，目标列是它的主键；换目标表，目标列跟着换", async () => {
    mountWizard();
    await flushPromises();
    await pickDataSource("ds1");
    await toTables();
    await check("public.supplier", true);
    await toMapping();
    expect(byKeyOption().props("disabled")).toBe(true);

    await click(button("db-source-prev"));
    await check("public.supplier_group", true);
    await toMapping();
    expect(byKeyOption().props("disabled")).toBe(false);
    await choose("db-source-link-group_id", "key");
    expect(select("db-source-link-table-group_id")!.props("modelValue")).toBe("public.supplier_group");
    // 目标表现在的样子一并带去：类还没选的带上 null，由服务端判
    expect(lastPreview().tables).toEqual([
      { table: "public.supplier_group", key_columns: ["id"], entity_type: "supplier_group", name_column: null }
    ]);
    expect(lastPreview().table.columns).toContainEqual({
      column: "group_id",
      target: { kind: "relation", key: "in_group", by: "key", table: "public.supplier_group", column: "id" }
    });

    // 再勾一张单列主键的表：可以换目标表
    await click(button("db-source-prev"));
    await check("public.region", true);
    await toMapping();
    await choose("db-source-link-table-group_id", "public.region");
    expect(lastPreview().table.columns).toContainEqual({
      column: "group_id",
      target: { kind: "relation", key: "in_group", by: "key", table: "public.region", column: "code" }
    });

    // 换回按名字连：目标表与目标列都不送
    await choose("db-source-link-group_id", "name");
    expect(select("db-source-link-table-group_id")).toBeUndefined();
    expect(lastPreview().table.columns).toContainEqual({
      column: "group_id",
      target: { kind: "relation", key: "in_group" }
    });
  });

  it("目标表被去掉，或它的主键在向导里改了：指着它的那张表算没配齐，不能提交", async () => {
    mountWizard();
    await flushPromises();
    await pickDataSource("ds1");
    await toTables();
    await check("public.supplier_group", true);
    await check("public.supplier", true);
    await toMapping();
    expect(chip("public.supplier")).toContain(S.dbSource.complete);

    // 去掉目标表：供应商的关系按主键指着它
    await click(button("db-source-prev"));
    await check("public.supplier_group", false);
    await toMapping();
    expect(byId("db-source-pick-public.supplier_group")).toBeNull();
    expect(chip("public.supplier")).toContain(S.dbSource.incomplete);
    expect(button("db-source-submit").disabled).toBe(true);

    // 勾回来又好了；把它的主键换成 level，关系指的 id 就对不上了
    await click(button("db-source-prev"));
    await check("public.supplier_group", true);
    await toMapping();
    expect(chip("public.supplier")).toContain(S.dbSource.complete);
    await click(byId("db-source-pick-public.supplier_group"));
    await choose("db-source-key-columns", ["level"]);
    await click(byId("db-source-pick-public.supplier"));
    expect(chip("public.supplier")).toContain(S.dbSource.incomplete);
    expect(button("db-source-submit").disabled).toBe(true);
  });

  it("表清单里带出建表时写的注释；没写注释的表只有表名", async () => {
    m.schema.mockResolvedValue({
      engine: "mysql",
      tables: [{ ...GROUP, comment: "供应商分组" }, SUPPLIER]
    });
    mountWizard();
    await flushPromises();
    await pickDataSource("ds1");
    await toTables();
    expect(
      byId("db-source-table-public.supplier_group")!.querySelector(
        '[data-testid="db-source-table-comment"]'
      )!.textContent
    ).toBe("供应商分组");
    expect(
      byId("db-source-table-public.supplier")!.querySelector('[data-testid="db-source-table-comment"]')
    ).toBeNull();
  });

  it("按主键连接默认指到关系值域对应的表：这一列外键指向的那张优先，值域里对不上才退到第一张", async () => {
    // 先勾地区、后勾分组：只看「来源里的第一张」会指到地区
    const supplier: TableSourceSchemaTable = {
      ...SUPPLIER,
      columns: [...SUPPLIER.columns, col("backup_group"), col("any_link")]
    };
    m.schema.mockResolvedValue({ engine: "postgresql", tables: [supplier, GROUP, REGION] });
    m.ontology.mockImplementation(async (_kb: string, entityType?: string) => {
      if (entityType !== "supplier") {
        return entityType
          ? { entity_types: ENTITY_TYPES, targets: TARGETS[entityType] }
          : { entity_types: ENTITY_TYPES };
      }
      return {
        entity_types: ENTITY_TYPES,
        targets: [
          { kind: "relation", key: "in_group", label: "group_id", ranges: ["supplier_group", "region"] },
          { kind: "relation", key: "fallback_group", label: null, ranges: ["supplier_group"] },
          { kind: "relation", key: "any_link", label: null, ranges: ["nowhere"] }
        ]
      };
    });
    mountWizard();
    await flushPromises();
    await pickDataSource("ds1");
    await toTables();
    await check("public.supplier", true);
    await check("public.region", true);
    await check("public.supplier_group", true);
    await toMapping();

    // group_id 的外键指着分组表：值域里地区也行，还是指到外键指的那张
    await choose("db-source-link-group_id", "key");
    expect(select("db-source-link-table-group_id")!.props("modelValue")).toBe("public.supplier_group");

    // 没有外键的列：按值域挑，不指到排在前面的地区
    await choose("table-import-target-backup_group", "relation:fallback_group");
    await choose("db-source-link-backup_group", "key");
    expect(select("db-source-link-table-backup_group")!.props("modelValue")).toBe(
      "public.supplier_group"
    );

    // 值域里一张都对不上：才退到来源里的第一张
    await choose("table-import-target-any_link", "relation:any_link");
    await choose("db-source-link-any_link", "key");
    expect(select("db-source-link-table-any_link")!.props("modelValue")).toBe("public.region");
  });

  it("读不出主键的引擎：按主键连用的是目标表在向导里选定的那一列", async () => {
    m.schema.mockResolvedValue({
      engine: "clickhouse",
      tables: [SUPPLIER, GROUP].map(t => ({
        ...t,
        columns: t.columns.map(c => ({ ...c, primary_key: false }))
      }))
    });
    mountWizard();
    await flushPromises();
    await pickDataSource("ds1");
    await toTables();
    await check("public.supplier_group", true);
    await check("public.supplier", true);
    await toMapping();
    // 两张表的主键都得自己选；目标表选的不是数据库里那一列
    await choose("db-source-key-columns", ["level"]);
    await choose("table-import-name-column", "title");
    await click(byId("db-source-pick-public.supplier"));
    await choose("db-source-key-columns", ["id"]);
    await choose("db-source-link-group_id", "key");
    expect(lastPreview().table.columns).toContainEqual({
      column: "group_id",
      target: { kind: "relation", key: "in_group", by: "key", table: "public.supplier_group", column: "level" }
    });
    expect(chip("public.supplier")).toContain(S.dbSource.complete);
  });

  it("手动给外键列选关系：外键指向本来源里勾了的另一张表，就默认按主键连（原先一律按名字）", async () => {
    mountWizard();
    await flushPromises();
    await pickDataSource("ds1");
    await toTables();
    // 先勾分组表再勾供应商表：自动映射是在勾上供应商表那一刻跑的，那时分组表已经在了
    await check("public.supplier_group", true);
    await check("public.supplier", true);
    await toMapping();
    // 先勾的那张排在左边第一位：切到供应商表
    await click(byId("db-source-pick-public.supplier"));
    // 自动映射已经按主键连上了
    expect(select("db-source-link-group_id")!.props("modelValue")).toBe("key");

    // 这一列先改成不导入，再手动把关系选回来：还是按主键连到外键指的那张表。
    // 按名字连的话，预演会把主键值（10、11…）当名字各建一个新实体
    await choose("table-import-target-group_id", "-");
    expect(select("db-source-link-group_id")).toBeUndefined();
    await choose("table-import-target-group_id", "relation:in_group");
    expect(select("db-source-link-group_id")!.props("modelValue")).toBe("key");
    expect(select("db-source-link-table-group_id")!.props("modelValue")).toBe("public.supplier_group");
    expect(lastPreview().table.columns).toContainEqual({
      column: "group_id",
      target: { kind: "relation", key: "in_group", by: "key", table: "public.supplier_group", column: "id" }
    });

    // 换成属性再换回关系：同一条规矩
    await choose("table-import-target-group_id", "attribute:phone");
    await choose("table-import-target-group_id", "relation:in_group");
    expect(select("db-source-link-group_id")!.props("modelValue")).toBe("key");
  });

  it("手动选关系的那一列没有外键可依（外键指的表没勾）：仍默认按名字", async () => {
    mountWizard();
    await flushPromises();
    await pickDataSource("ds1");
    await toTables();
    await check("public.supplier", true);
    await toMapping();
    // 只勾了供应商表：group_id 的外键指向的分组表不在来源里，自动映射按名字连
    expect(select("db-source-link-group_id")!.props("modelValue")).toBe("name");

    await choose("table-import-target-group_id", "-");
    await choose("table-import-target-group_id", "relation:in_group");
    expect(select("db-source-link-group_id")!.props("modelValue")).toBe("name");
    expect(select("db-source-link-table-group_id")).toBeUndefined();
    expect(lastPreview().table.columns).toContainEqual({
      column: "group_id",
      target: { kind: "relation", key: "in_group" }
    });
  });
});

describe("数据库来源向导：弹窗在矮屏上", () => {
  it("面板限高、正文自己滚：底栏在正文外面，不会被挤出屏幕；别的对话框不受影响", async () => {
    mountWizard();
    await flushPromises();
    const panel = document.body.querySelector('[role="dialog"]') as HTMLElement;
    expect(panel.className).toContain("max-h-[calc(100vh-2rem)]");
    expect(panel.className).toContain("flex-col");
    const body = panel.querySelector(".dialog-body") as HTMLElement;
    expect(body.className).toContain("min-h-0");
    expect(body.className).toContain("overflow-y-auto");
    // 步骤条与表单在正文里；上一页 / 下一页在底栏
    expect(body.querySelector('[data-testid="db-source-step-1"]')).not.toBeNull();
    expect(body.querySelector('[data-testid="db-source-next"]')).toBeNull();
    expect(panel.querySelector('[data-testid="db-source-next"]')).not.toBeNull();
  });
});

describe("数据库来源向导：预演出错", () => {
  it("主键重复：错亮在表单下面，不出账", async () => {
    m.preview.mockImplementation(async (_kb: string, body: PreviewBody) =>
      body.table.key_columns.length ? Promise.reject(new Error("duplicate_key")) : shape(body.table.table)
    );
    mountWizard();
    await flushPromises();
    await pickDataSource("ds1");
    await toTables();
    await check("public.supplier", true);
    await toMapping();

    expect(byId("db-source-preview-error")!.textContent).toContain("duplicate_key");
    expect(byId("db-source-preview")).toBeNull();
  });

  it("建的时候服务端拒了：错亮在脚注上面，窗不关", async () => {
    m.create.mockRejectedValue(new Error("source_syncing"));
    const onDone = vi.fn();
    mountWizard({ onDone });
    await flushPromises();
    await pickDataSource("ds1");
    await toTables();
    await check("public.supplier", true);
    await toMapping();
    await click(button("db-source-submit"));

    expect(m.create).toHaveBeenCalledTimes(1);
    expect(text()).toContain("source_syncing");
    expect(onDone).not.toHaveBeenCalled();
  });
});

describe("数据库来源向导：改映射", () => {
  it("从映射那一步起（数据源那一步回不去），映射从存着的那份来；只提交映射", async () => {
    const onDone = vi.fn();
    m.update.mockResolvedValue({ source: {} });
    mountWizard({ source: databaseSource([SUPPLIER_CONFIG, GROUP_CONFIG]), onDone });
    await flushPromises();

    expect(text()).toContain(S.dbSource.mappingTitle);
    expect(button("db-source-step-1").disabled).toBe(true);
    expect(input("db-source-name")).toBeUndefined();
    expect(select("db-source-key-columns")!.props("modelValue")).toEqual(["id"]);
    expect(select("table-import-target-phone")!.props("modelValue")).toBe("attribute:phone");
    expect(select("db-source-link-group_id")!.props("modelValue")).toBe("key");
    expect(m.preview).toHaveBeenCalledWith("kb1", expect.objectContaining({ source_id: "s1" }));

    // 退回第二步还能加减表
    await click(button("db-source-step-2"));
    expect(byId("db-source-table-public.supplier")).not.toBeNull();
    await click(button("db-source-step-3"));

    await choose("table-import-target-phone", "-");
    await click(button("db-source-submit"));
    expect(m.update).toHaveBeenCalledWith("kb1", "s1", {
      config: {
        data_source_id: "ds1",
        tables: [
          {
            table: "public.supplier",
            key_columns: ["id"],
            entity_type: "supplier",
            name_column: "name",
            columns: [
              {
                column: "group_id",
                target: { kind: "relation", key: "in_group", by: "key", table: "public.supplier_group", column: "id" }
              }
            ]
          },
          GROUP_CONFIG
        ]
      }
    });
    expect(m.create).not.toHaveBeenCalled();
    expect(onDone).toHaveBeenCalledWith(undefined);
  });

  it("左侧换表：表单跟着换，选中的那张高亮，预演的是现在这张", async () => {
    m.update.mockResolvedValue({ source: {} });
    mountWizard({ source: databaseSource([SUPPLIER_CONFIG, GROUP_CONFIG]) });
    await flushPromises();
    const active = (table: string) =>
      byId(`db-source-pick-${table}`)!.classList.contains("bg-fill");
    expect(select("table-import-target-phone")!.props("modelValue")).toBe("attribute:phone");
    expect(active("public.supplier")).toBe(true);
    expect(active("public.supplier_group")).toBe(false);

    await click(byId("db-source-pick-public.supplier_group"));
    expect(select("table-import-target-phone")).toBeUndefined();
    expect(select("table-import-target-level")!.props("modelValue")).toBe("attribute:level");
    expect(lastPreview()).toEqual({
      data_source_id: "ds1",
      source_id: "s1",
      table: GROUP_CONFIG,
      tables: [{ table: "public.supplier", key_columns: ["id"], entity_type: "supplier", name_column: "name" }]
    });
    expect(active("public.supplier_group")).toBe(true);
    expect(active("public.supplier")).toBe(false);
  });

  it("改映射时在第二步换了数据源：原先勾的表清空", async () => {
    mountWizard({ source: databaseSource() });
    await flushPromises();
    await click(button("db-source-step-2"));
    expect(select("db-source-datasource")).toBeTruthy();
    await pickDataSource("ds2");
    expect(m.schema).toHaveBeenLastCalledWith("kb1", "ds2");
    expect(text()).toContain(S.dbSource.selectedN(0));
    expect(button("db-source-next").disabled).toBe(true);
  });
});
