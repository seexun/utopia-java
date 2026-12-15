/* 知识文库页头的「导入」（RDF：带本体、带实例数据的文件都从这一个口进）是写动作：
   与上传同一道闸——非 viewer 才给入口；只读账号点了也只会在提交时被拒，不如不给。
   入口原先在本体页左栏（本体导入）；一个文件可以同时带本体与实例数据，分两处导两次
   不合适，「本体」这个位置也不该收实体——移到这里，闸跟着一起钉。
   另一件事：重建知识图谱会把导入进来的实体与事实一并清掉，确认框要写明数量。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises } from "@vue/test-utils";
import { createRouter, createMemoryHistory, type Router } from "vue-router";
import { VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { queryClient } from "@/store/knowledge/query";
import { store as globalPinia } from "@/store/knowledge";
import Library from "@/views/jknow/knowledge/library/index.vue";
import Pagination from "@/components/Pagination/index.vue";
import { S } from "@/i18n";

const m = vi.hoisted(() => ({
  documents: vi.fn(),
  drops: vi.fn(),
  sources: vi.fn(),
  kbDetail: vi.fn(),
  importedCounts: vi.fn()
}));
// 与 w1-library.spec 同一套桩：本文件只看页头的入口与重建确认框，读面的几个接口给空数据
vi.mock("@/api/knowledge/documents", () => ({
  documents: m.documents,
  extractionDrops: m.drops
}));
vi.mock("@/api/knowledge/sources", () => ({
  sources: m.sources,
  syncSource: vi.fn(),
  cleanupMissing: vi.fn(),
  reExtractSource: vi.fn()
}));
vi.mock("@/api/knowledge/kbs", () => ({ kbDetail: m.kbDetail }));
vi.mock("@/api/knowledge/imports", () => ({ importedCounts: m.importedCounts }));

let mounted: ReturnType<typeof mount> | null = null;
let el: HTMLElement | null = null;
let router: Router | null = null;

async function mountLibraryAs(myRole: "viewer" | "editor" | "owner") {
  m.kbDetail.mockResolvedValue({ id: "kb1", my_role: myRole, workspace_id: "ws1" });
  // pinia 全局单例跨用例残留（utopia-kb）：按这一例的角色铺底——角色闸读的是这里的 my_role
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  (globalPinia.state.value as any)["utopia-kb"] = {
    kbId: "kb1",
    workspaceId: "ws1",
    kbDetail: { id: "kb1", my_role: myRole, name: "Demo KB" },
    loading: false
  };
  router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/kb/:kbId/library", name: "library", component: Library },
      { path: "/:pathMatch(.*)*", component: { template: "<div/>" } }
    ]
  });
  el = document.createElement("div");
  document.body.appendChild(el);
  await router.push("/kb/kb1/library");
  await router.isReady();
  mounted = mount(Library, {
    global: {
      plugins: [ElementPlus, globalPinia, router, [VueQueryPlugin, { queryClient }]],
      components: { Pagination }
    },
    attachTo: el!
  });
  await flushPromises();
  return mounted!;
}

/** 按标签找按钮（标签独占一个按钮，整词相等，不牵连别的按钮） */
const named = (label: string) =>
  Array.from(document.body.querySelectorAll("button")).filter(
    b => (b.textContent ?? "").trim() === label
  );

beforeEach(() => {
  localStorage.clear();
  localStorage.setItem("utopia.lang", "en");
  queryClient.clear();
  for (const f of Object.values(m)) f.mockReset();
  m.sources.mockResolvedValue({ sources: [] });
  m.drops.mockResolvedValue({ drops: [] });
  m.documents.mockResolvedValue({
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
  el = null;
  router = null;
  document.body.innerHTML = "";
});

describe("文库页头「导入」是写动作", () => {
  it("editor：页头给「导入」；它是知识库级的，不随所选作用域变", async () => {
    await mountLibraryAs("editor");
    expect(named(S.library.import)).toHaveLength(1);
    expect(named(S.library.upload)).toHaveLength(1);
    // 上传只认手动语义的目的地（已删除视图收起），导入不认：换到已删除视图，导入还在。
    // 已删那一栏只在有墓碑时出现——直接走路由的 src 参数
    await router!.push("/kb/kb1/library?src=deleted");
    await flushPromises();
    expect(named(S.library.upload)).toHaveLength(0);
    expect(named(S.library.import)).toHaveLength(1);
  });

  it("viewer：页头不给「导入」，也不给「上传」", async () => {
    await mountLibraryAs("viewer");
    // 只读账号点「导入」只会在提交时被拒——写入口不露出来
    expect(named(S.library.import)).toHaveLength(0);
    expect(named(S.library.upload)).toHaveLength(0);
  });
});

describe("重建知识图谱的确认框写明会清掉的导入数据", () => {
  it("库里有导入进来的实体与事实：后果说明后面跟上数量", async () => {
    m.importedCounts.mockResolvedValue({ entities: 4, facts: 9 });
    await mountLibraryAs("owner");
    named(S.library.rebuild)[0]!.click();
    await flushPromises();
    expect(m.importedCounts).toHaveBeenCalledWith("kb1");
    const text = document.body.textContent ?? "";
    expect(text).toContain(S.library.rebuildWarning);
    expect(text).toContain(S.library.rebuildClearsImports(4, 9));
  });

  it("没有导入数据：只有原来的那一句，不多提导入", async () => {
    m.importedCounts.mockResolvedValue({ entities: 0, facts: 0 });
    await mountLibraryAs("owner");
    expect(m.importedCounts).not.toHaveBeenCalled();
    named(S.library.rebuild)[0]!.click();
    await flushPromises();
    const text = document.body.textContent ?? "";
    expect(text).toContain(S.library.rebuildWarning);
    expect(text).not.toContain("RDF");
  });
});
