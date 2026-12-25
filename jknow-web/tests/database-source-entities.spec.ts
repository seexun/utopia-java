/* 数据库来源的右侧主区（V0127）：这个来源同步进来的实体。
   按名称搜、按类与按表筛、翻页都进请求；改筛子回第 1 页；类的下拉只有这个来源映射了的几个类，
   表的下拉只有它映射了的几张表；点名称去图谱里看那个实体。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises, type VueWrapper } from "@vue/test-utils";
import { createRouter, createMemoryHistory, type Router } from "vue-router";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { DatabaseSourceEntities } from "@/views/jknow/knowledge/library/database-source-entities";
import Pagination from "@/components/Pagination/index.vue";
import type { SourceView } from "@/api/knowledge/types";
import type { TableSourceEntity } from "@/api/knowledge/tableSources";
import { S } from "@/i18n";

const m = vi.hoisted(() => ({ entities: vi.fn(), ontology: vi.fn() }));
vi.mock("@/api/knowledge/tableSources", () => ({
  tableSourceEntities: m.entities,
  tableSourceOntology: m.ontology,
  tableSourceOptions: vi.fn(),
  tableSourceSchema: vi.fn(),
  tableSourcePreview: vi.fn()
}));

const SOURCE = {
  id: "s1",
  kind: "database",
  name: "ERP",
  config: {
    data_source_id: "ds1",
    tables: [
      { table: "public.supplier", key_columns: ["id"], entity_type: "supplier", name_column: "name", columns: [] },
      {
        table: "public.supplier_group",
        key_columns: ["id"],
        entity_type: "supplier_group",
        name_column: "title",
        columns: []
      }
    ]
  },
  sync_interval_minutes: 60,
  sync_cron: null
} as unknown as SourceView;
/** 本体里有三个类；这个来源只映射了前两个 */
const ONTOLOGY = {
  entity_types: [
    { key: "supplier", label: "Supplier" },
    { key: "supplier_group", label: "Supplier group" },
    { key: "region", label: "Region" }
  ]
};

const entity = (i: number, over: Partial<TableSourceEntity> = {}): TableSourceEntity => ({
  id: `e${i}`,
  name: `Acme ${i}`,
  type_key: "supplier",
  type_label: "Supplier",
  table: "public.supplier",
  updated_at: "2026-12-24T05:00:00Z",
  ...over
});

let mounted: VueWrapper | null = null;
let queryClient: QueryClient | null = null;
let router: Router | null = null;

async function mountList() {
  router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/kb/:kbId/graph", component: { template: "<div/>" } },
      { path: "/:pathMatch(.*)*", component: { template: "<div/>" } }
    ]
  });
  await router.push("/kb/kb1/library");
  await router.isReady();
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const el = document.createElement("div");
  document.body.appendChild(el);
  // 分页条 <pagination> 在 main.ts 里全局注册，这里照注册
  mounted = mount(DatabaseSourceEntities, {
    props: { kbId: "kb1", source: SOURCE },
    global: {
      plugins: [ElementPlus, router, [VueQueryPlugin, { queryClient }]],
      components: { Pagination }
    },
    attachTo: el
  });
  await flushPromises();
  return mounted;
}

const byId = (id: string) => document.body.querySelector(`[data-testid="${id}"]`);
const select = (testid: string) =>
  mounted!.findAllComponents({ name: "ElSelect" }).find(
    c => c.attributes("data-testid") === testid
  )!;
const optionValues = (testid: string) =>
  select(testid)
    .findAllComponents({ name: "ElOption" })
    .map(o => o.props("value"));
const lastQuery = () => m.entities.mock.calls[m.entities.mock.calls.length - 1][2];
async function choose(testid: string, value: string) {
  select(testid).vm.$emit("update:modelValue", value);
  await flushPromises();
}
async function type(value: string) {
  const input = mounted!.findAllComponents({ name: "ElInput" }).find(
    c => c.element.querySelector("input")?.getAttribute("data-testid") === "db-entities-q"
  )!;
  input.vm.$emit("update:modelValue", value);
  await flushPromises();
}
async function clickButton(label: string) {
  const btn = mounted!
    .findAll("button")
    .find(b => b.text().trim() === label);
  expect(btn, `按钮「${label}」在`).toBeTruthy();
  await btn!.trigger("click");
  await flushPromises();
}
const rows = () =>
  [...document.body.querySelectorAll('[data-testid="db-entities"] .el-table__body tr')];

beforeEach(() => {
  localStorage.clear();
  localStorage.setItem("utopia.lang", "en");
  vi.clearAllMocks();
  m.ontology.mockResolvedValue(ONTOLOGY);
  m.entities.mockResolvedValue({
    entities: [
      entity(1),
      entity(2, {
        name: "Global",
        type_key: "supplier_group",
        type_label: "Supplier group",
        table: "public.supplier_group"
      })
    ],
    total: 2,
    page: 1,
    size: 20
  });
});
afterEach(() => {
  mounted?.unmount();
  mounted = null;
  queryClient?.clear();
  document.body.innerHTML = "";
});

describe("数据库来源的实体列表", () => {
  it("第一页不带筛子；一行是名称、类、表、更新时间，名称链到图谱里的那个实体", async () => {
    await mountList();
    expect(m.entities).toHaveBeenCalledWith("kb1", "s1", { page: 1, size: 20 });
    expect(rows().length).toBe(2);
    expect(rows()[0].textContent).toContain("Acme 1");
    expect(rows()[0].textContent).toContain("Supplier");
    expect(rows()[0].textContent).toContain("public.supplier");
    expect(rows()[1].textContent).toContain("Global");
    expect(rows()[1].textContent).toContain("Supplier group");
    expect(rows()[1].textContent).toContain("public.supplier_group");
    expect(rows()[0].querySelector("a")!.getAttribute("href")).toBe("/kb/kb1/graph?entity=e1");
  });

  it("类与表两个下拉：只有这个来源映射了的", async () => {
    await mountList();
    expect(optionValues("db-entities-type")).toEqual(["supplier", "supplier_group"]);
    expect(optionValues("db-entities-table")).toEqual(["public.supplier", "public.supplier_group"]);
  });

  it("搜索、按类与按表筛、翻页都进请求；「搜索」回第一页，「重置」清回去", async () => {
    m.entities.mockResolvedValue({ entities: [entity(1)], total: 45, page: 1, size: 20 });
    await mountList();

    await type("ac");
    expect(lastQuery()).toEqual({ q: "ac", page: 1, size: 20 });
    await choose("db-entities-type", "supplier");
    expect(lastQuery()).toEqual({ q: "ac", type: "supplier", page: 1, size: 20 });
    await choose("db-entities-table", "public.supplier");
    expect(lastQuery()).toEqual({
      q: "ac",
      type: "supplier",
      table: "public.supplier",
      page: 1,
      size: 20
    });

    // 翻页
    const next = mounted!.find(".pagination-container .btn-next");
    expect(next.exists()).toBe(true);
    await next.trigger("click");
    await flushPromises();
    expect(lastQuery()).toEqual({
      q: "ac",
      type: "supplier",
      table: "public.supplier",
      page: 2,
      size: 20
    });
    // 「搜索」回第一页（筛子留着）
    await clickButton(S.ui.search);
    expect(lastQuery()).toEqual({
      q: "ac",
      type: "supplier",
      table: "public.supplier",
      page: 1,
      size: 20
    });
    // 「重置」全清
    await clickButton(S.ui.reset);
    expect(lastQuery()).toEqual({ page: 1, size: 20 });
  });

  it("停在后几页时改筛子，回到第 1 页", async () => {
    m.entities.mockResolvedValue({ entities: [entity(1)], total: 45, page: 1, size: 20 });
    await mountList();
    const next = mounted!.find(".pagination-container .btn-next");
    await next.trigger("click");
    await flushPromises();
    expect(lastQuery()).toEqual({ page: 2, size: 20 });

    // 回第 1 页和换筛子是同一步：只重取一次，不先白拉一页第 2 页
    const before = m.entities.mock.calls.length;
    await type("ac");
    expect(m.entities.mock.calls.length).toBe(before + 1);
    expect(lastQuery()).toEqual({ q: "ac", page: 1, size: 20 });
    await next.trigger("click");
    await flushPromises();
    expect(lastQuery()).toEqual({ q: "ac", page: 2, size: 20 });
    await choose("db-entities-table", "public.supplier");
    expect(m.entities.mock.calls.length).toBe(before + 3);
    expect(lastQuery()).toEqual({ q: "ac", table: "public.supplier", page: 1, size: 20 });
  });

  it("带着筛子查空了说「暂无数据」，不说「还没有实体」", async () => {
    m.entities.mockResolvedValue({ entities: [], total: 0, page: 1, size: 20 });
    await mountList();
    expect(document.body.textContent).toContain(S.dbSource.noEntities);

    await type("nobody");
    expect(document.body.textContent).not.toContain(S.dbSource.noEntities);
    expect(document.body.querySelector('[data-testid="db-entities"] .el-table__empty-text'))
      .not.toBeNull();
  });

  it("一个都没同步进来：说还没有实体", async () => {
    m.entities.mockResolvedValue({ entities: [], total: 0, page: 1, size: 20 });
    await mountList();
    await flushPromises();
    expect(document.body.textContent).toContain(S.dbSource.noEntities);
    expect(rows().length).toBe(0);
  });

  it("首次同步还在跑、列表是空的：说「同步中」，不说「还没有实体」", async () => {
    m.entities.mockResolvedValue({ entities: [], total: 0, page: 1, size: 20 });
    await mountList();
    expect(document.body.textContent).toContain(S.dbSource.noEntities);

    // 刚建好、来源排上了同步（大表要跑好几分钟）
    await mounted!.setProps({
      source: { ...SOURCE, last_sync_status: "queued" } as unknown as SourceView
    });
    await flushPromises();
    expect(document.body.textContent).toContain(S.dbSource.syncing);
    expect(document.body.textContent).not.toContain(S.dbSource.noEntities);

    // 带着筛子查空：仍是筛子那一套（暂无数据），同步中不插嘴
    await type("nobody");
    expect(document.body.textContent).not.toContain(S.dbSource.syncing);

    // 同步失败了：不再说「同步中」
    await clickButton(S.ui.reset);
    await mounted!.setProps({
      source: { ...SOURCE, last_sync_status: "failed" } as unknown as SourceView
    });
    await flushPromises();
    expect(document.body.textContent).toContain(S.dbSource.noEntities);
    expect(document.body.textContent).not.toContain(S.dbSource.syncing);
  });

  it("同步一结束列表跟着重取：刚建好时实体还没落库，落完不能还写着「还没有」", async () => {
    m.entities.mockResolvedValue({ entities: [], total: 0, page: 1, size: 20 });
    await mountList();
    expect(m.entities).toHaveBeenCalledTimes(1);
    expect(document.body.textContent).toContain(S.dbSource.noEntities);

    // 首次同步落完：来源的 last_sync_at 从 null 变成时间，列表重取
    m.entities.mockResolvedValue({
      entities: [
        {
          id: "e1",
          name: "Acme",
          type_key: "supplier",
          type_label: "Supplier",
          table: "public.supplier",
          updated_at: "2026-12-24T06:04:15Z"
        }
      ],
      total: 1,
      page: 1,
      size: 20
    });
    await mounted!.setProps({
      source: { ...SOURCE, last_sync_at: "2026-12-24T06:04:18Z" } as unknown as SourceView
    });
    await flushPromises();
    expect(m.entities).toHaveBeenCalledTimes(2);
    expect(document.body.textContent).not.toContain(S.dbSource.noEntities);
    expect(rows()[0].textContent).toContain("Acme");
  });
});
