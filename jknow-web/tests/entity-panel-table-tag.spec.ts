/* 实体面板（图谱页）上的「数据表」标记（V0127）：数据库表来源同步进来的实体带着它来自哪个来源的
   哪张表——标记写「数据表」，悬停见来源名与表名；别的实体没有这枚标记。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises, type VueWrapper } from "@vue/test-utils";
import { createRouter, createMemoryHistory, type Router } from "vue-router";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { EntityPanel } from "@/views/jknow/knowledge/graph/entity-panel";
import { S } from "@/i18n";

const m = vi.hoisted(() => ({
  detail: vi.fn(),
  history: vi.fn(),
  evidence: vi.fn()
}));
vi.mock("@/api/knowledge/graph", () => ({
  entityDetail: m.detail,
  entityHistory: m.history,
  factEvidence: m.evidence
}));

function detailOf(tableSource: object | null) {
  return {
    entity: { id: "e1", name: "Acme", type_key: "supplier", type_label: "Supplier", color: "#3b82f6" },
    facts: [],
    names: [],
    derived: [],
    blocked: [],
    same_name: [],
    table_source: tableSource
  };
}

let mounted: VueWrapper | null = null;
let queryClient: QueryClient | null = null;
let router: Router | null = null;
let el: HTMLElement | null = null;

async function mountPanel(tableSource: object | null) {
  router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: "/:pathMatch(.*)*", component: { template: "<div/>" } }]
  });
  await router.push("/kb/kb1/graph");
  await router.isReady();
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  // 面板不传送（直接画在原处）：要挂进文档才查得到
  el = document.createElement("div");
  document.body.appendChild(el);
  mounted = mount(EntityPanel, {
    props: { kbId: "kb1", entityId: "e1" },
    global: { plugins: [ElementPlus, router, [VueQueryPlugin, { queryClient }]] },
    attachTo: el
  });
  await flushPromises();
  return mounted;
}
const tag = () => document.body.querySelector('[data-testid="entity-from-table"]');

beforeEach(() => {
  localStorage.clear();
  localStorage.setItem("utopia.lang", "en");
  vi.clearAllMocks();
  m.history.mockResolvedValue({ events: [], total: 0 });
  m.evidence.mockResolvedValue({ evidence: [] });
});
afterEach(() => {
  mounted?.unmount();
  el?.remove();
  mounted = null;
  queryClient?.clear();
  document.body.innerHTML = "";
});

describe("实体面板：来自数据库表来源的实体", () => {
  it("带「数据表」标记：悬停见来源名与表名", async () => {
    m.detail.mockResolvedValue(
      detailOf({ source_id: "s1", source_name: "ERP", table: "public.supplier" })
    );
    await mountPanel(null);
    expect(m.detail).toHaveBeenCalledWith("kb1", "e1");
    // 面板画出来了（实体的名字在），标记跟着实体
    expect(document.body.textContent).toContain("Acme");
    expect(tag()).not.toBeNull();
    expect(tag()!.textContent).toBe(S.dbSource.entityTag);
    expect(tag()!.getAttribute("title")).toBe("ERP · public.supplier");
  });

  it("文档里抽出来的实体没有这枚标记", async () => {
    m.detail.mockResolvedValue(detailOf(null));
    await mountPanel(null);
    expect(document.body.textContent).toContain("Acme");
    expect(tag()).toBeNull();
    expect(document.body.textContent).not.toContain(S.dbSource.entityTag);
  });
});
