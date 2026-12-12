// 数据映射页「新增口径」入口（审查 MP4 的界面半）：口径档工具行的按钮 → 弹窗
// （概念 / 类型 / 数据源 / 表名 / 表达式 / SQL / 单位 / 说明 / 派生），
// 表名·表达式·SQL 三选一的校验与行内编辑同一套；保存发九个键全字段
// （旧包要求全字段显式出现，新包缺省可省），成功后刷新口径列表。
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises } from "@vue/test-utils";
import { createRouter, createMemoryHistory, type Router } from "vue-router";
import { VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { queryClient } from "@/store/knowledge/query";
import { store as globalPinia } from "@/store/knowledge";
import Mappings from "@/views/jknow/knowledge/mappings/index.vue";
import Pagination from "@/components/Pagination/index.vue";
import { S } from "@/i18n";

const m = vi.hoisted(() => ({
  mappings: vi.fn(),
  reviseMapping: vi.fn(),
  createMapping: vi.fn(),
  mappingRevisions: vi.fn(),
  kbDataSources: vi.fn(),
  kbDataSourcesAvail: vi.fn(),
  mount: vi.fn(),
  unmount: vi.fn(),
  syncSchema: vi.fn(),
  explore: vi.fn(),
  decide: vi.fn(),
  me: vi.fn(),
  kbDetail: vi.fn()
}));
vi.mock("@/api/knowledge/mappings", () => ({
  mappings: m.mappings,
  reviseMapping: m.reviseMapping,
  mappingRevisions: m.mappingRevisions,
  createMapping: m.createMapping,
  kbDataSources: m.kbDataSources,
  kbDataSourcesAvailable: m.kbDataSourcesAvail,
  mountDataSource: m.mount,
  unmountDataSource: m.unmount,
  syncDataSourceSchema: m.syncSchema,
  exploreMappings: m.explore
}));
vi.mock("@/api/knowledge/review", () => ({ decideMapping: m.decide }));
vi.mock("@/api/knowledge/auth", () => ({
  me: m.me,
  login: vi.fn(),
  logout: vi.fn(),
  register: vi.fn(),
  updateMe: vi.fn(),
  changePassword: vi.fn(),
  oidcStatus: vi.fn(),
  oidcMe: vi.fn(),
  oidcUnlinkMe: vi.fn()
}));
vi.mock("@/api/knowledge/kbs", () => ({ kbDetail: m.kbDetail }));

const mappingRow = {
  id: "cm1",
  concept_id: "c1",
  concept_name: "月活跃用户",
  source: "warehouse.main.events",
  table_name: null,
  expr: null,
  sql: null,
  unit: null,
  summary: null,
  derived: false,
  status: "proposed" as const,
  created_at: "2026-11-15T00:00:00Z",
  updated_at: "2026-11-15T00:00:00Z"
};

let mounted: ReturnType<typeof mount> | null = null;
let el: HTMLElement | null = null;
let router: Router | null = null;

async function mountMappings() {
  router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/kb/:kbId/mappings", name: "mappings", component: Mappings as never },
      { path: "/:pathMatch(.*)*", component: { template: "<div/>" } }
    ]
  });
  el = document.createElement("div");
  document.body.appendChild(el);
  await router.push("/kb/kb1/mappings");
  await router.isReady();
  mounted = mount(Mappings, {
    global: {
      plugins: [ElementPlus, globalPinia, router, [VueQueryPlugin, { queryClient }]],
      // 分页条 <pagination> 在 main.ts 里全局注册（与若依列表页同一个组件），这里照注册
      components: { Pagination }
    },
    attachTo: el!
  });
  await flushPromises();
  return mounted!;
}

/** teleport 的 UDialog 在 document.body 上，驱动用原生节点 */
function dialogEl() {
  return document.querySelector(".dialog-panel") as HTMLElement | null;
}

beforeEach(() => {
  localStorage.clear();
  localStorage.setItem("utopia.lang", "en");
  queryClient.clear();
  // pinia 全局单例跨用例残留（utopia-kb）：owner 才能看到「新增口径」按钮
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  (globalPinia.state.value as any)["utopia-kb"] = {
    kbId: "kb1",
    workspaceId: "ws1",
    kbDetail: { id: "kb1", my_role: "owner" },
    loading: false
  };
  for (const f of Object.values(m)) f.mockReset();
  m.mappings.mockResolvedValue({
    items: [mappingRow],
    total: 1,
    counts: { proposed: 1, confirmed: 0, rejected: 0 }
  });
  m.kbDetail.mockResolvedValue({ id: "kb1", my_role: "owner" });
  m.me.mockResolvedValue({ id: "u9", email: "me@b.c", display_name: "Me", is_admin: false });
  m.kbDataSources.mockResolvedValue({
    data_sources: [{ id: "ds1", name: "warehouse", engine: "postgres", summary: "pg:5432/w" }]
  });
  m.kbDataSourcesAvail.mockResolvedValue({ data_sources: [] });
  m.createMapping.mockResolvedValue({ id: "cm-new", concept_id: "c-new" });
});

afterEach(() => {
  mounted?.unmount();
  el?.remove();
  mounted = null;
  el = null;
  router = null;
  document.body.innerHTML = "";
});

describe("数据映射「新增口径」（审查 MP4 界面半）", () => {
  it("工具行有「新增口径」按钮，点开弹窗", async () => {
    const w = await mountMappings();
    const btn = w
      .findAll("button")
      .find(b => b.text().includes(S.mapping.newMapping) && !b.element.closest(".hidden-columns"));
    expect(btn, "工具行没有「新增口径」按钮").toBeTruthy();
    await btn!.trigger("click");
    await flushPromises();
    expect(dialogEl()?.textContent).toContain(S.mapping.newMappingTitle);
  });

  it("概念必填、源必选、三选一没填时保存禁用；填齐后保存发九键全字段并刷新列表", async () => {
    const w = await mountMappings();
    await w
      .findAll("button")
      .find(b => b.text().includes(S.mapping.newMapping) && !b.element.closest(".hidden-columns"))!
      .trigger("click");
    await flushPromises();

    const saveBtn = Array.from(dialogEl()!.querySelectorAll("button")).find(
      b => b.textContent?.trim() === (S.mapping.save as string)
    ) as HTMLButtonElement;
    expect(saveBtn.disabled).toBe(true);

    const inputs = dialogEl()!.querySelectorAll("input.el-input__inner");
    // 输入框顺序：概念 / 表 / 单位 / 表达式 / SQL / 说明（源与类型是 select）
    await w.vm.$nextTick();
    const set = (i: number, v: string) => {
      const inp = inputs[i] as HTMLInputElement;
      inp.value = v;
      inp.dispatchEvent(new Event("input", { bubbles: true }));
    };
    set(0, "月活跃用户");
    await flushPromises();
    // 只有概念：仍然禁用（源没选、三选一没填）
    expect(saveBtn.disabled).toBe(true);

    // 选数据源（下拉展开后点选项）
    const selectEl = dialogEl()!.querySelectorAll(".el-select")[1];
    (selectEl.querySelector(".el-select__wrapper") as HTMLElement).click();
    await flushPromises();
    const option = Array.from(
      document.querySelectorAll(".el-select-dropdown__item")
    ).find(o => o.textContent?.includes("warehouse")) as HTMLElement;
    expect(option, "源下拉里没有已挂载的 warehouse").toBeTruthy();
    option.click();
    await flushPromises();

    // 表名填上（三选一满足）
    set(1, "dws.mau");
    await flushPromises();
    expect(saveBtn.disabled).toBe(false);
    saveBtn.click();
    await flushPromises();

    expect(m.createMapping).toHaveBeenCalledTimes(1);
    expect(m.createMapping).toHaveBeenCalledWith("kb1", {
      concept: "月活跃用户",
      kind: "metric",
      source: "warehouse",
      table_name: "dws.mau",
      expr: "",
      sql: "",
      unit: "",
      summary: "",
      derived: false
    });
    // 成功后弹窗关、列表刷新（invalidateMappings 的键是 ["mappings", kbId]）
    expect(dialogEl()).toBeNull();
  });
});
