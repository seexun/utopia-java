// 本体页左栏底部的「导入」是写动作（W2 写面板：预览→确认→落库）：与新建 / 编辑
// 同一道闸，editor+ 才给入口；只读账号（viewer）点了也只会在提交时被拒，不如
// 不给入口。界面走查发现只读账号仍看得到可点的「导入」，补闸并用本文件钉住。
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises } from "@vue/test-utils";
import { createRouter, createMemoryHistory, type Router } from "vue-router";
import { VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { queryClient } from "@/store/knowledge/query";
import { store as globalPinia } from "@/store/knowledge";
import Ontology from "@/views/jknow/knowledge/ontology/index.vue";
import { S } from "@/i18n";

// jsdom 里没有的两样东西，先补空桩：本体页的常量模块（./schema）经
// @/domain/pages/graphCanvas 把 sigma 拉进来，sigma 一加载就读两个 WebGL 上下文类；
// 左栏按清单区高度算每页行数要用 ResizeObserver
vi.hoisted(() => {
  vi.stubGlobal("WebGL2RenderingContext", class {});
  vi.stubGlobal("WebGLRenderingContext", class {});
  vi.stubGlobal(
    "ResizeObserver",
    class {
      observe() {}
      unobserve() {}
      disconnect() {}
    }
  );
});

const m = vi.hoisted(() => ({
  ontology: vi.fn(),
  uniqueness: vi.fn(),
  rules: vi.fn(),
  kbDetail: vi.fn(),
  // 画布（sigma / webgl）不是本文件的对象：换成空壳，只留左栏入口可测
  SchemaGraphCanvas: { name: "SchemaGraphCanvas", setup: () => () => null }
}));
vi.mock("@/api/knowledge/ontology", () => ({
  ontology: m.ontology,
  uniquenessCandidates: m.uniqueness,
  rules: m.rules
}));
vi.mock("@/views/jknow/knowledge/ontology/schema-graph", () => ({
  SchemaGraphCanvas: m.SchemaGraphCanvas
}));
vi.mock("@/api/knowledge/kbs", () => ({ kbDetail: m.kbDetail }));

let mounted: ReturnType<typeof mount> | null = null;
let el: HTMLElement | null = null;
let router: Router | null = null;

async function mountOntologyAs(myRole: "viewer" | "editor" | "owner") {
  m.kbDetail.mockResolvedValue({ id: "kb1", my_role: myRole, workspace_id: "ws1" });
  // pinia 全局单例跨用例残留（utopia-kb）：按这一例的角色铺底
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  (globalPinia.state.value as any)["utopia-kb"] = {
    kbId: "kb1",
    workspaceId: "ws1",
    kbDetail: { id: "kb1", my_role: myRole },
    loading: false
  };
  router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/kb/:kbId/ontology", name: "ontology", component: Ontology as never },
      { path: "/:pathMatch(.*)*", component: { template: "<div/>" } }
    ]
  });
  el = document.createElement("div");
  document.body.appendChild(el);
  await router.push("/kb/kb1/ontology");
  await router.isReady();
  mounted = mount(Ontology, {
    global: {
      plugins: [ElementPlus, globalPinia, router, [VueQueryPlugin, { queryClient }]]
    },
    attachTo: el!
  });
  await flushPromises();
  return mounted!;
}

/** 左栏底部那一排入口按标签找（标签独占一个按钮，整词相等，不牵连别的按钮） */
function railEntry(w: ReturnType<typeof mount>, label: string) {
  return w.findAll("button").filter(b => b.text().trim() === label);
}

beforeEach(() => {
  localStorage.clear();
  localStorage.setItem("utopia.lang", "en");
  queryClient.clear();
  for (const f of [m.ontology, m.uniqueness, m.rules, m.kbDetail]) f.mockReset();
  m.ontology.mockResolvedValue({ entity_types: [], relation_types: [] });
  m.uniqueness.mockResolvedValue({ items: [], total: 0 });
  m.rules.mockResolvedValue({ items: [], total: 0 });
});

afterEach(() => {
  mounted?.unmount();
  el?.remove();
  mounted = null;
  el = null;
  router = null;
  document.body.innerHTML = "";
});

describe("本体页权限闸：左栏「导入」是写动作", () => {
  it("editor：左栏给「导入」", async () => {
    const w = await mountOntologyAs("editor");
    expect(railEntry(w, S.ontology.importShort).length).toBe(1);
  });

  it("viewer：左栏不给「导入」，读面的入口照常", async () => {
    const w = await mountOntologyAs("viewer");
    // 只读账号点「导入」只会在提交时被拒——写入口不露出来
    expect(railEntry(w, S.ontology.importShort).length).toBe(0);
    expect(railEntry(w, S.ontology.rulesShort).length).toBe(1);
  });
});
