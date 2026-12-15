/* 知识文库页头的写入口（W2 写面板）：与上传同一道闸——非 viewer 才给入口；只读账号点了
   也只会在提交时被拒，不如不给。
   - RDF「导入」不在这一页（2026-12-15 从页头挪去知识库设置的「数据导入」节，见
     tests/kb-settings-imports.spec.ts）：文库页的一行是一篇文档，导进来的本体与实体在
     文档表里看不见——入口在、结果不在；挨着「上传文件」还容易被当成传文档。这里只钉
     「它不在」。
   - 「更多」菜单里的「重建图谱」：库管理员、且只在全部文档视图给。它原与「重试失败」同在
     表格卡的工具行，没有失败文档时孤零零占一行（2026-12-15 用户走查）。
   重建知识图谱会把导入进来的实体与事实一并清掉，确认框要写明数量。 */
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
/** 页头「更多」菜单的入口：三点图标按钮，没有文字，靠无障碍名称找 */
const moreTrigger = () =>
  Array.from(document.body.querySelectorAll("button")).find(
    b => b.getAttribute("aria-label") === S.library.moreActions
  );
/** 点开「更多」菜单、点其中一项（Element Plus 的弹层传送到 body 下） */
async function pickFromMore(label: string) {
  const trigger = moreTrigger();
  expect(trigger, "页头有「更多」菜单入口").toBeTruthy();
  trigger!.dispatchEvent(new MouseEvent("click", { bubbles: true }));
  await flushPromises();
  await new Promise(r => setTimeout(r, 30));
  const item = Array.from(document.body.querySelectorAll(".el-dropdown-menu__item")).find(
    i => (i.textContent ?? "").trim() === label
  );
  expect(item, `「更多」菜单里有「${label}」`).toBeTruthy();
  item!.dispatchEvent(new MouseEvent("click", { bubbles: true }));
  await flushPromises();
}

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

describe("RDF 导入的入口不在文库页（在知识库设置的「数据导入」节）", () => {
  it.each(["editor", "owner"] as const)(
    "%s：页头有「上传」，没有「导入 RDF」",
    async role => {
      await mountLibraryAs(role);
      expect(named(S.rdfImport.title)).toHaveLength(0);
      expect(named(S.library.upload)).toHaveLength(1);
    }
  );

  it("viewer：页头不给「上传」，更没有「更多」", async () => {
    await mountLibraryAs("viewer");
    expect(named(S.rdfImport.title)).toHaveLength(0);
    expect(named(S.library.upload)).toHaveLength(0);
    expect(moreTrigger()).toBeUndefined();
  });
});

describe("「重建图谱」在页头的「更多」菜单里，表格上方不再为它单起一行", () => {
  it("库管理员在全部文档视图：「更多」里是重建图谱；重建不再是直接摆在页面上的按钮", async () => {
    await mountLibraryAs("owner");
    expect(named(S.library.rebuild)).toHaveLength(0);
    // 没有失败文档就没有「重试」，表格上方的那一行整行不出
    expect(named(S.library.retryFailed(3))).toHaveLength(0);
    moreTrigger()!.dispatchEvent(new MouseEvent("click", { bubbles: true }));
    await flushPromises();
    await new Promise(r => setTimeout(r, 30));
    const items = Array.from(document.body.querySelectorAll(".el-dropdown-menu__item")).map(
      i => (i.textContent ?? "").trim()
    );
    expect(items).toEqual([S.library.rebuild]);
  });

  it("换到已删除视图：「更多」收起——它装的动作只在全部文档视图给", async () => {
    await mountLibraryAs("owner");
    expect(moreTrigger()).toBeTruthy();
    await router!.push("/kb/kb1/library?src=deleted");
    await flushPromises();
    expect(moreTrigger()).toBeUndefined();
  });

  it("editor（不是库管理员）：没有「更多」", async () => {
    await mountLibraryAs("editor");
    expect(moreTrigger()).toBeUndefined();
  });
});

describe("重建知识图谱的确认框写明会清掉的导入数据", () => {
  it("库里有导入进来的实体与事实：后果说明后面跟上数量", async () => {
    m.importedCounts.mockResolvedValue({ entities: 4, facts: 9 });
    await mountLibraryAs("owner");
    await pickFromMore(S.library.rebuild);
    expect(m.importedCounts).toHaveBeenCalledWith("kb1");
    const text = document.body.textContent ?? "";
    expect(text).toContain(S.library.rebuildWarning);
    expect(text).toContain(S.library.rebuildClearsImports(4, 9));
  });

  it("没有导入数据：只有原来的那一句，不多提导入", async () => {
    m.importedCounts.mockResolvedValue({ entities: 0, facts: 0 });
    await mountLibraryAs("owner");
    expect(m.importedCounts).not.toHaveBeenCalled();
    await pickFromMore(S.library.rebuild);
    const text = document.body.textContent ?? "";
    expect(text).toContain(S.library.rebuildWarning);
    expect(text).not.toContain("RDF");
  });
});
