// 库级页面的「打不开」状态页（审查 L6 / cfg P3-4）：
// - KbScopeStatus：404 → 「这个知识库不在了」，其它 → 无权限文案；列出自己的库，
//   点一个 = 同页换库（switchKb 的导航语义）；「回到首页」回到 /；
// - KbRedirect：解析落定但无库可去（不是任何工作区成员）时给引导卡，
//   不再永远「加载中」。
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises } from "@vue/test-utils";
import { createRouter, createMemoryHistory, type Router } from "vue-router";
import { computed } from "vue";
import ElementPlus from "element-plus";
import KbScopeStatus from "@/components/knowledge/kb-scope-status/index.vue";
import KbRedirect from "@/components/knowledge/kb-redirect/index.vue";
import { S } from "@/i18n";

const ctxMock = vi.hoisted(() => ({
  kb: { value: null as { id: string } | null },
  kbs: { value: [] as { id: string; name: string }[] },
  settled: { value: true },
  switchKb: vi.fn()
}));
// 工厂里用 computed 包成真 ref：组件模板/组合式对 plain {value} 不做自动解包
vi.mock("@/composables/useKbContext", () => ({
  useKbContext: () => ({
    kb: computed(() => ctxMock.kb.value),
    kbs: computed(() => ctxMock.kbs.value),
    workspace: computed(() => null),
    workspaces: computed(() => []),
    settled: computed(() => ctxMock.settled.value),
    switchKb: ctxMock.switchKb
  })
}));

let router: Router | null = null;
let el: HTMLElement | null = null;

async function mountAt(
  component: unknown,
  path: string,
  props: Record<string, unknown> = {}
) {
  router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/kb/:kbId/:page", component: { template: "<div/>" } },
      { path: "/:pathMatch(.*)*", component: { template: "<div/>" } }
    ]
  });
  el = document.createElement("div");
  document.body.appendChild(el);
  await router.push(path);
  await router.isReady();
  const w = mount(component as never, {
    props: props as never,
    global: { plugins: [ElementPlus, router] },
    attachTo: el!
  });
  await flushPromises();
  return w;
}

beforeEach(() => {
  ctxMock.kb.value = null;
  ctxMock.kbs.value = [];
  ctxMock.settled.value = true;
  ctxMock.switchKb.mockReset();
});

afterEach(() => {
  document.body.innerHTML = "";
  router = null;
  el = null;
});

describe("KbScopeStatus（审查 L6）", () => {
  it("404：显示「库不在了」的标题与说明，附「回到首页」", async () => {
    const w = await mountAt(KbScopeStatus, "/kb/kb-gone/library", { status: 404 });
    expect(w.text()).toContain(S.kbScope.missingTitle);
    expect(w.text()).toContain(S.kbScope.missingBody);
    expect(w.text()).toContain(S.nav.returnHome);
  });

  it("非 404：显示无权限文案", async () => {
    const w = await mountAt(KbScopeStatus, "/kb/kb-private/graph", { status: 403 });
    expect(w.text()).toContain(S.kbScope.deniedTitle);
    expect(w.text()).not.toContain(S.kbScope.missingTitle);
  });

  it("列出自己的库，点一个 = switchKb（同页换库的语义由 composable 承担）", async () => {
    ctxMock.kbs.value = [
      { id: "kb1", name: "演示库" },
      { id: "kb2", name: "另一个库" }
    ];
    const w = await mountAt(KbScopeStatus, "/kb/kb-gone/library", { status: 404 });
    expect(w.text()).toContain(S.kbScope.myKbs);
    const btn = w.findAll("button").find(b => b.text() === "另一个库");
    expect(btn).toBeTruthy();
    await btn!.trigger("click");
    expect(ctxMock.switchKb).toHaveBeenCalledWith("kb2");
  });

  it("「回到首页」回 /（库解析交给根路径的重定向链）", async () => {
    const w = await mountAt(KbScopeStatus, "/kb/kb-gone/library");
    const home = w
      .findAll("button")
      .find(b => b.text().includes(S.nav.returnHome));
    await home!.trigger("click");
    await flushPromises();
    expect(router!.currentRoute.value.path).toBe("/");
  });

  it("没有库时不摆库列表那一节", async () => {
    const w = await mountAt(KbScopeStatus, "/kb/kb-gone/library", { status: 404 });
    expect(w.text()).not.toContain(S.kbScope.myKbs);
  });
});

describe("KbRedirect：解析落定但无库可去（审查 L6 观察项）", () => {
  it("settled 且无库 → 引导卡（不再永远「加载中」）", async () => {
    const w = await mountAt(KbRedirect, "/graph");
    expect(w.text()).toContain(S.kbEntry.guideTitle);
    expect(w.text()).not.toContain(S.nav.loading);
  });

  it("还没落定 → 仍是「加载中」等待页", async () => {
    ctxMock.settled.value = false;
    const w = await mountAt(KbRedirect, "/graph");
    expect(w.text()).toContain(S.nav.loading);
  });
});
