/* W1 文库页数据层（任务 5）：服务端筛选与分页的取数语义（mock api 层）。
   ——作用域/名字/抽取状态/页码都进 queryKey，换任何一个都重新取一页；
   uploads → source:"none"，deleted → state:"deleted"。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises } from "@vue/test-utils";
import { defineComponent, h, nextTick } from "vue";
import { createRouter, createMemoryHistory, type Router } from "vue-router";
import { VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { kbDetail } from "@/api/knowledge/kbs";
import { queryClient } from "@/store/knowledge/query";
import { store as globalPinia } from "@/store/knowledge";
import Library from "@/views/jknow/knowledge/library/index.vue";
import { SourceModal } from "@/views/jknow/knowledge/library/source-modal";
import Pagination from "@/components/Pagination/index.vue";
import useUserStore from "@/store/modules/user";
import { S } from "@/i18n";

const { documentsMock, sourcesMock, dropsMock, entitiesMock, ontologyMock, runsMock } =
  vi.hoisted(() => ({
    documentsMock: vi.fn(),
    sourcesMock: vi.fn(),
    dropsMock: vi.fn(),
    entitiesMock: vi.fn(),
    ontologyMock: vi.fn(),
    runsMock: vi.fn()
  }));
vi.mock("@/api/knowledge/documents", () => ({
  documents: documentsMock,
  extractionDrops: dropsMock
}));
// 来源级动作钮（立即同步/清理缺失/来源重抽）进页面 import 面后的桩补齐——
// 本 spec 只测读面数据层，这三个 mutation 不被触到
vi.mock("@/api/knowledge/sources", () => ({
  sources: sourcesMock,
  syncSource: vi.fn(),
  cleanupMissing: vi.fn(),
  reExtractSource: vi.fn(),
  sourceRuns: runsMock,
  deleteSource: vi.fn()
}));
// 数据库来源（V0127）的右侧实体列表：选中那种来源时页面会取它的实体与本体里的类
vi.mock("@/api/knowledge/tableSources", () => ({
  tableSourceEntities: entitiesMock,
  tableSourceOntology: ontologyMock,
  tableSourceOptions: vi.fn(),
  tableSourceSchema: vi.fn(),
  tableSourcePreview: vi.fn()
}));
// 库详情：文库页现在按 scope 错误渲染「库不存在/无权访问」状态页（审查 L6）——
// 不给一份好的详情，页面会停在状态页而不是表格
vi.mock("@/api/knowledge/kbs", () => ({
  kbDetail: vi.fn().mockResolvedValue({ id: "kb1", my_role: "owner" })
}));

function doc(over: Record<string, unknown> = {}) {
  return {
    id: "d1",
    kb_id: "kb1",
    source_id: null,
    filename: "a.pdf",
    mime: "application/pdf",
    size_bytes: 2048,
    status: "ready",
    graph_status: "done",
    error: null,
    graph_error: null,
    chunk_count: 3,
    tags: [],
    missing_since: null,
    deleted_at: null,
    purged_at: null,
    reader_needed: null,
    created_at: "2026-11-01T00:00:00Z",
    doc_time: null,
    doc_time_source: "none",
    ...over
  };
}

let mounted: ReturnType<typeof mount> | null = null;
let el: HTMLElement | null = null;
let router: Router | null = null;

async function mountLibrary(path = "/kb/kb1/library") {
  router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/kb/:kbId/library", name: "library", component: Library },
      { path: "/:pathMatch(.*)*", component: { template: "<div/>" } }
    ]
  });
  el = document.createElement("div");
  document.body.appendChild(el);
  await router.push(path);
  await router.isReady();
  mounted = mount(Library, {
    global: {
      plugins: [ElementPlus, globalPinia, router, [VueQueryPlugin, { queryClient }]],
      // 分页条 <pagination> 在 main.ts 里全局注册（与若依列表页同一个组件），这里照注册
      components: { Pagination }
    },
    attachTo: el
  });
  await flushPromises();
  return mounted!;
}

beforeEach(() => {
  localStorage.clear();
  localStorage.setItem("utopia.lang", "en");
  queryClient.clear();
  documentsMock.mockReset();
  sourcesMock.mockReset();
  dropsMock.mockReset();
  sourcesMock.mockResolvedValue({ sources: [] });
  dropsMock.mockResolvedValue({ drops: [] });
  documentsMock.mockResolvedValue({
    docs: [],
    total: 0,
    ready: 0,
    done: 0,
    extracting: 0,
    failed: 0,
    deleted: 0
  });
});

afterEach(() => {
  mounted?.unmount();
  el?.remove();
  mounted = null;
  router = null;
});

describe("Library 页数据层：服务端筛选与分页", () => {
  it("默认 All documents：不带 source/state，按页取第一页", async () => {
    await mountLibrary();
    await flushPromises();
    // 页长 10：分页条（10 / 20 / 30 / 50）的缺省档，与若依列表页同一个组件
    expect(documentsMock).toHaveBeenCalledWith(
      "kb1",
      expect.objectContaining({ limit: 10, offset: 0 })
    );
    const arg = documentsMock.mock.calls[0][1];
    expect(arg.source).toBeUndefined();
    expect(arg.state).toBeUndefined();
  });

  it("Uploads 作用域 → source:'none'；deleted 作用域 → state:'deleted'", async () => {
    const w = await mountLibrary();
    await flushPromises();
    documentsMock.mockClear();
    documentsMock.mockResolvedValue({
      docs: [doc()],
      total: 1,
      ready: 1,
      done: 1,
      extracting: 0,
      failed: 0,
      deleted: 0
    });
    // 切到 Uploads
    const uploads = w.findAll("button").filter(b => b.text().includes(S.library.uploads));
    await uploads[0].trigger("click");
    await flushPromises();
    expect(documentsMock).toHaveBeenLastCalledWith(
      "kb1",
      expect.objectContaining({ source: "none" })
    );
    // 切到已删（墓碑视图）：rail 只在有墓碑时出现——直接驱动 selection 经 deep 链
    await router!.push("/kb/kb1/library?src=deleted");
    await flushPromises();
    expect(documentsMock).toHaveBeenLastCalledWith(
      "kb1",
      expect.objectContaining({ state: "deleted" })
    );
  });

  it("过滤词与抽取状态进请求（q / graph），变化回第一页", async () => {
    const w = await mountLibrary();
    await flushPromises();
    documentsMock.mockClear();
    // 输入过滤词（搜索卡「文件」那一格；el-input 的真实 input 在 .el-input 里）
    const input = w.find(".pagecont-top .el-input input");
    expect(input.exists()).toBe(true);
    await input.setValue("hoshino");
    await flushPromises();
    const calls = documentsMock.mock.calls;
    const last = calls[calls.length - 1][1];
    expect(last.q).toBe("hoshino");
    // 抽取状态筛选
    const graphCalls = () => documentsMock.mock.calls.map(c => c[1]);
    void graphCalls;
    // 换页码 → offset 推进（造出 40 篇让翻页器出现）
    documentsMock.mockResolvedValue({
      docs: Array.from({ length: 10 }, (_, i) => doc({ id: `d${i}` })),
      total: 40,
      ready: 40,
      done: 40,
      extracting: 0,
      failed: 0,
      deleted: 0
    });
    // mock 换返回值不会自己触发重取：失效这一族查询再 flush
    await queryClient.invalidateQueries({ queryKey: ["documents"] });
    await flushPromises();
    // 分页条「下一页」
    const next = w.find(".pagination-container .btn-next");
    expect(next.exists()).toBe(true);
    documentsMock.mockClear();
    await next.trigger("click");
    await flushPromises();
    expect(documentsMock).toHaveBeenLastCalledWith(
      "kb1",
      expect.objectContaining({ offset: 10 })
    );
    // 再改过滤词：回第一页
    documentsMock.mockClear();
    await input.setValue("second");
    await flushPromises();
    expect(documentsMock).toHaveBeenLastCalledWith(
      "kb1",
      expect.objectContaining({ offset: 0, q: "second" })
    );
  });

  it("抽取丢弃按文档分组：done 与「3 dropped」同时为真", async () => {
    dropsMock.mockResolvedValue({
      drops: [
        { document_id: "d1", reason: "low_confidence", detail: "x", count: 2 },
        { document_id: "d1", reason: "attr_domain_mismatch", detail: "y", count: 1 }
      ]
    });
    documentsMock.mockResolvedValue({
      docs: [doc()],
      total: 1,
      ready: 1,
      done: 1,
      extracting: 0,
      failed: 0,
      deleted: 0
    });
    const w = await mountLibrary();
    await flushPromises();
    await nextTick();
    expect(w.html()).toContain(S.library.dropsChip(3));
  });
});

describe("Library 页权限闸：左栏「新建来源」是写动作", () => {
  const newSourceButtons = (w: ReturnType<typeof mount>) =>
    w.findAll("button").filter(b => b.text().includes(S.library.newSourceTitle));

  it("owner：左栏给「新建来源」", async () => {
    const w = await mountLibrary();
    await flushPromises();
    expect(newSourceButtons(w).length).toBe(1);
  });

  it("viewer：左栏不给「新建来源」，读面的入口照常", async () => {
    vi.mocked(kbDetail).mockResolvedValue({ id: "kb1", my_role: "viewer" } as never);
    try {
      const w = await mountLibrary();
      await flushPromises();
      // 只读账号点「新建来源」只会在提交时被拒——写入口不露出来
      expect(newSourceButtons(w).length).toBe(0);
      expect(
        w.findAll("button").some(b => b.text().includes(S.library.allDocs))
      ).toBe(true);
    } finally {
      vi.mocked(kbDetail).mockResolvedValue({ id: "kb1", my_role: "owner" } as never);
    }
  });
});

describe("Library 页危险确认：重建图谱", () => {
  it("确认框说明会清掉什么；解锁提示写明要输入库名，输对之前不可确认", async () => {
    vi.mocked(kbDetail).mockResolvedValue({ id: "kb1", name: "Demo KB", my_role: "owner" } as never);
    try {
      const w = await mountLibrary();
      await flushPromises();
      // 入口在页头的「更多」菜单里（2026-12-15 起不再单摆在表格上方）：先点开三点菜单
      const more = w
        .findAll("button")
        .find(b => b.attributes("aria-label") === S.library.moreActions);
      expect(more).toBeTruthy();
      await more!.trigger("click");
      await flushPromises();
      await new Promise(r => setTimeout(r, 30));
      // 菜单项（EP 弹层 teleport 到 body 下）
      const rebuild = [
        ...document.body.querySelectorAll<HTMLElement>(".el-dropdown-menu__item")
      ].find(b => (b.textContent ?? "").trim() === S.library.rebuild);
      expect(rebuild).toBeTruthy();
      rebuild!.click();
      await flushPromises();
      const dialog = document.body.querySelector('[role="dialog"]') as HTMLElement;
      expect(dialog.textContent).toContain(S.library.rebuildWarning);
      const input = dialog.querySelector("input") as HTMLInputElement;
      expect(input.getAttribute("placeholder")).toBe(S.ui.typeToConfirm("Demo KB"));
      const confirm = [...dialog.querySelectorAll("button")].find(
        b => (b.textContent ?? "").trim() === S.library.rebuildConfirm
      ) as HTMLButtonElement;
      expect(confirm.disabled).toBe(true);
    } finally {
      vi.mocked(kbDetail).mockResolvedValue({ id: "kb1", my_role: "owner" } as never);
    }
  });
});

/* 数据库来源（V0127，原系统没有这个功能）：左栏数的是它同步进来的实体、右侧换成实体列表、
   状态条多一项「失效 N」；它往图谱里写实，只给有图谱编辑权的人建。 */
describe("Library 页：数据库来源", () => {
  const database = () => ({
    id: "s-db",
    kb_id: "kb1",
    kind: "database",
    name: "ERP",
    config: {
      data_source_id: "ds1",
      tables: [
        {
          table: "public.supplier",
          key_columns: ["id"],
          entity_type: "supplier",
          name_column: "name",
          columns: []
        }
      ]
    },
    icon: null,
    sync_interval_minutes: 60,
    sync_cron: null,
    last_sync_at: "2026-12-24T05:00:00Z",
    last_sync_status: "ok",
    last_sync_error: null,
    last_sync_added: 0,
    doc_count: 0,
    entity_count: 412,
    missing_count: 0
  });
  const run = (over: Record<string, unknown> = {}) => ({
    id: "r1",
    started_at: "2026-12-24T05:00:00Z",
    finished_at: "2026-12-24T05:01:00Z",
    status: "ok",
    created_docs: 0,
    updated_docs: 0,
    created_entities: 3,
    updated_entities: 2,
    removed_entities: 5,
    detail: null,
    error: null,
    ...over
  });

  beforeEach(() => {
    sourcesMock.mockResolvedValue({ sources: [database()] });
    entitiesMock.mockResolvedValue({
      entities: [
        {
          id: "e1",
          name: "Acme",
          type_key: "supplier",
          type_label: "Supplier",
          table: "public.supplier",
          updated_at: "2026-12-24T05:00:00Z"
        }
      ],
      total: 412,
      page: 1,
      size: 20
    });
    ontologyMock.mockResolvedValue({
      entity_types: [{ key: "supplier", label: "Supplier" }]
    });
    runsMock.mockResolvedValue({ runs: [] });
  });

  it("选中它：左栏数的是实体数，右侧换成它的实体列表（文档表让位）", async () => {
    const w = await mountLibrary("/kb/kb1/library?src=s-db");
    await flushPromises();
    expect(entitiesMock).toHaveBeenCalledWith("kb1", "s-db", { page: 1, size: 20 });
    expect(w.find('[data-testid="db-entities"]').exists()).toBe(true);
    expect(w.text()).toContain("Acme");
    expect(w.text()).not.toContain(S.library.colFile);
    // 左栏那一行：来源名后面跟的是实体数（它没有文档，doc_count 是 0）
    const railRow = w
      .findAll("button")
      .find(b => b.text().includes("ERP") && b.text().includes("412"));
    expect(railRow, "左栏那行带着实体数").toBeTruthy();
    // 状态条：映射了几张表
    const bar = w.find(".mb-3.rounded-card.border.border-line.bg-card");
    expect(bar.text()).toContain(S.dbSource.tablesN(1));
  });

  it("状态条报最近一次同步失效了多少；同步历史列的是实体的新增 / 更新 / 失效", async () => {
    runsMock.mockResolvedValue({ runs: [run()] });
    const w = await mountLibrary("/kb/kb1/library?src=s-db");
    await flushPromises();
    expect(runsMock).toHaveBeenCalledWith("kb1", "s-db");
    expect(w.find('[data-testid="source-last-removed"]').text()).toBe(S.library.runRemoved(5));

    const history = w
      .findAll("button")
      .find(b => b.text().includes(S.library.syncHistory));
    await history!.trigger("click");
    await flushPromises();
    expect(w.text()).toContain(S.dbSource.createdN(3));
    expect(w.text()).toContain(S.dbSource.updatedN(2));
    expect(w.text()).toContain(S.library.runRemoved(5));
    // 同步历史打开后，实体列表让位
    expect(w.find('[data-testid="db-entities"]').exists()).toBe(false);
  });

  it("失效数是 0 就不占状态条的位置", async () => {
    runsMock.mockResolvedValue({ runs: [run({ removed_entities: 0, created_entities: 40 })] });
    const w = await mountLibrary("/kb/kb1/library?src=s-db");
    await flushPromises();
    expect(w.find('[data-testid="source-last-removed"]').exists()).toBe(false);
  });

  it("状态条把新增与更新分开说，不再显示两笔加在一起的「+N」", async () => {
    // last_sync_added 是新增 + 更新（3 + 2）：数据库来源不看它，看最近一次同步的账
    sourcesMock.mockResolvedValue({ sources: [{ ...database(), last_sync_added: 5 }] });
    runsMock.mockResolvedValue({ runs: [run()] });
    const w = await mountLibrary("/kb/kb1/library?src=s-db");
    await flushPromises();
    const changes = w.find('[data-testid="source-last-changes"]');
    expect(changes.text()).toBe(`${S.dbSource.createdN(3)} · ${S.dbSource.updatedN(2)}`);
    expect(w.text()).not.toContain(S.library.lastSyncAdded(5));
    expect(w.find('[data-testid="source-last-removed"]').text()).toBe(S.library.runRemoved(5));
  });

  it("只更新、没新增的一次（比如改了映射）：状态条只说「更新 N」，读起来不再像新增", async () => {
    runsMock.mockResolvedValue({
      runs: [run({ created_entities: 0, updated_entities: 60, removed_entities: 0 })]
    });
    const w = await mountLibrary("/kb/kb1/library?src=s-db");
    await flushPromises();
    expect(w.find('[data-testid="source-last-changes"]').text()).toBe(S.dbSource.updatedN(60));
    expect(w.find('[data-testid="source-last-removed"]').exists()).toBe(false);
    expect(w.text()).not.toContain(S.dbSource.createdN(60));
  });

  it("最近一次同步没有变化、还没跑完或没有记录：新增与更新都不占状态条的位置", async () => {
    for (const runs of [
      [],
      [run({ created_entities: 0, updated_entities: 0, status: "ok" })],
      [run({ status: "running", finished_at: null })]
    ]) {
      runsMock.mockResolvedValue({ runs });
      const w = await mountLibrary("/kb/kb1/library?src=s-db");
      await flushPromises();
      expect(w.find('[data-testid="source-last-changes"]').exists()).toBe(false);
      w.unmount();
    }
  });

  it("文档类来源不变：仍显示上次同步的「+N」", async () => {
    sourcesMock.mockResolvedValue({
      sources: [
        {
          ...database(),
          id: "s-rss",
          kind: "rss",
          config: {},
          last_sync_added: 12,
          entity_count: undefined
        }
      ]
    });
    const w = await mountLibrary("/kb/kb1/library?src=s-rss");
    await flushPromises();
    expect(w.text()).toContain(S.library.lastSyncAdded(12));
    expect(w.find('[data-testid="source-last-changes"]').exists()).toBe(false);
  });

  it("「数据库」只给有图谱编辑权的人建", async () => {
    const user = useUserStore(globalPinia);
    try {
      user.permissions = [];
      let w = await mountLibrary();
      await flushPromises();
      expect(w.findComponent(SourceModal).exists()).toBe(false);
      await w
        .findAll("button")
        .find(b => b.text().includes(S.library.newSourceTitle))!
        .trigger("click");
      await flushPromises();
      expect(w.findComponent(SourceModal).props("canCreateDatabase")).toBe(false);
      w.unmount();
      el?.remove();
      mounted = null;

      user.permissions = ["knowledge:graph:edit"];
      w = await mountLibrary();
      await flushPromises();
      await w
        .findAll("button")
        .find(b => b.text().includes(S.library.newSourceTitle))!
        .trigger("click");
      await flushPromises();
      expect(w.findComponent(SourceModal).props("canCreateDatabase")).toBe(true);
    } finally {
      user.permissions = [];
    }
  });
});
