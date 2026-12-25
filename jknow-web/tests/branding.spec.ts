/* 系统信息（V0128）：站点品牌 store（启动取一次、保存后写回、浏览器标签页的图标跟着换）、
   页面标题的两种写法、以及「系统管理 → 系统信息」页的两行（名称、logo）。
   接口打桩（这里测的是页面与 store 怎么用它，不是它自己；服务端那一面见 SiteBrandingTests）。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises, type VueWrapper } from "@vue/test-utils";
import { nextTick, reactive } from "vue";
import ElementPlus from "element-plus";
import { S } from "@/i18n";
import { appName, useBrandingStoreHook } from "@/store/knowledge/modules/branding";
import { usePageTitle } from "@/composables/usePageTitle";
import BrandingTab from "@/views/jknow/knowledge/admin/branding-tab.vue";
import { subscribe, type ToastItem } from "@/domain/toast";

const m = vi.hoisted(() => ({ fetchBranding: vi.fn(), saveBranding: vi.fn(), settings: null as unknown }));

vi.mock("@/api/knowledge/branding", () => ({
  fetchBranding: m.fetchBranding,
  saveBranding: m.saveBranding
}));
/* 若依的设置 store 靠自动导入的 defineStore，vitest 里拖不进来；标题逻辑只要它的两个字段 */
vi.mock("@/store/modules/settings", () => ({ default: () => m.settings }));

const SAVED = { name: "JKnow", logo: "/api/v1/branding/logo?v=1" };
const byId = (w: VueWrapper, id: string) => w.find(`[data-testid="${id}"]`);
const png = (name = "logo.png", size = 100) =>
  new File([new Uint8Array(size)], name, { type: "image/png" });

let mounted: VueWrapper | null = null;
let toasts: ToastItem[] = [];

beforeEach(() => {
  m.fetchBranding.mockReset();
  m.saveBranding.mockReset();
  m.settings = reactive({ dynamicTitle: false, title: "" });
  useBrandingStoreHook().set(SAVED);
  document.head.innerHTML = "";
  document.title = "";
  toasts = [];
  subscribe(items => (toasts = items));
  URL.createObjectURL = vi.fn(() => "blob:preview-1");
  URL.revokeObjectURL = vi.fn();
});

afterEach(() => {
  mounted?.unmount();
  mounted = null;
});

/** 在选文件的输入框上放一个文件（不走系统文件框）——与 RDF 导入面板的测试同一个写法 */
async function pick(w: VueWrapper, file: File) {
  const input = byId(w, "branding-logo-file").element as HTMLInputElement;
  Object.defineProperty(input, "files", { value: [file], configurable: true });
  input.dispatchEvent(new Event("change"));
  await flushPromises();
}

async function mountTab() {
  mounted = mount(BrandingTab, { global: { plugins: [ElementPlus] } });
  await flushPromises();
  return mounted;
}

describe("站点品牌 store", () => {
  it("load：取回名称与 logo，写进状态，并把 logo 挂成浏览器标签页的图标", async () => {
    m.fetchBranding.mockResolvedValue(SAVED);
    await useBrandingStoreHook().load();
    expect(useBrandingStoreHook().name).toBe("JKnow");
    expect(appName.value).toBe("JKnow");
    const icon = document.head.querySelector<HTMLLinkElement>('link[rel="icon"]');
    expect(icon?.getAttribute("href")).toBe("/api/v1/branding/logo?v=1");
    expect(icon?.getAttribute("type")).toBeNull();
  });

  it("set：换 logo 时改的是同一个 link，不会越加越多", async () => {
    useBrandingStoreHook().set({ name: "甲", logo: "/api/v1/branding/logo?v=2" });
    useBrandingStoreHook().set({ name: "乙", logo: "/api/v1/branding/logo?v=3" });
    const icons = document.head.querySelectorAll('link[rel="icon"]');
    expect(icons).toHaveLength(1);
    expect(icons[0].getAttribute("href")).toBe("/api/v1/branding/logo?v=3");
    expect(appName.value).toBe("乙");
  });
});

describe("标题跟着系统名称走", () => {
  it("路由标题：不带页面名时就是系统名称；带页面名时是「页面 - 名称」", async () => {
    const { useDynamicTitle } = await import("@/utils/dynamicTitle");
    useBrandingStoreHook().set(SAVED);
    useDynamicTitle();
    expect(document.title).toBe("JKnow");
    m.settings.dynamicTitle = true;
    m.settings.title = "用户管理";
    useDynamicTitle();
    expect(document.title).toBe("用户管理 - JKnow");
  });

  it("页面标题：「名称 | 页面」，名称换了标题跟着换", async () => {
    useBrandingStoreHook().set(SAVED);
    usePageTitle(appName, "部署");
    expect(document.title).toBe("JKnow | 部署");
    useBrandingStoreHook().set({ name: "智造知识库", logo: SAVED.logo });
    await nextTick();
    expect(document.title).toBe("智造知识库 | 部署");
  });

  it("名称还没取到时，标题里不留空的那一段", async () => {
    useBrandingStoreHook().$patch({ name: "", logo: "" });
    usePageTitle(appName, "部署");
    expect(document.title).toBe("部署");
  });
});

describe("系统信息页", () => {
  it("两行：显示现在的名称与 logo；没改动时保存不可点", async () => {
    const w = await mountTab();
    expect((byId(w, "branding-name-input").element as HTMLInputElement).value).toBe("JKnow");
    expect(byId(w, "branding-logo-preview").attributes("src")).toBe(SAVED.logo);
    expect((byId(w, "branding-name-save").element as HTMLButtonElement).disabled).toBe(true);
    expect((byId(w, "branding-logo-save").element as HTMLButtonElement).disabled).toBe(true);
    expect(w.findAll("h1, h2, h3, p")).toHaveLength(0);
  });

  it("改名称：只送名称，保存后全站的那一份跟着换", async () => {
    m.saveBranding.mockResolvedValue({ name: "智造知识库", logo: SAVED.logo });
    const before = toasts.length;
    const w = await mountTab();
    await byId(w, "branding-name-input").setValue("智造知识库");
    expect((byId(w, "branding-name-save").element as HTMLButtonElement).disabled).toBe(false);
    await byId(w, "branding-name-save").trigger("click");
    await flushPromises();
    expect(m.saveBranding).toHaveBeenCalledTimes(1);
    expect(m.saveBranding).toHaveBeenCalledWith("智造知识库");
    expect(useBrandingStoreHook().name).toBe("智造知识库");
    expect(appName.value).toBe("智造知识库");
    // 保存过就不算改动了：输入框回到显示库里那一份
    expect((byId(w, "branding-name-save").element as HTMLButtonElement).disabled).toBe(true);
    // toast 是跨用例的单例，前几个用例的还挂着——只看这一个用例新弹出来的
    expect(toasts.slice(before).map(t => t.kind)).toEqual(["success"]);
  });

  it("只改成空白的名称：保存不可点", async () => {
    const w = await mountTab();
    await byId(w, "branding-name-input").setValue("   ");
    expect((byId(w, "branding-name-save").element as HTMLButtonElement).disabled).toBe(true);
  });

  it("换 logo：选了图先预览，保存时带上文件，保存后全站的那一份跟着换", async () => {
    m.saveBranding.mockResolvedValue({ name: "JKnow", logo: "/api/v1/branding/logo?v=9" });
    const w = await mountTab();
    const file = png();
    await pick(w, file);
    await flushPromises();
    expect(URL.createObjectURL).toHaveBeenCalledWith(file);
    expect(byId(w, "branding-logo-preview").attributes("src")).toBe("blob:preview-1");
    expect((byId(w, "branding-logo-save").element as HTMLButtonElement).disabled).toBe(false);
    await byId(w, "branding-logo-save").trigger("click");
    await flushPromises();
    // 名称按现在的原样带上（接口要它必填）
    expect(m.saveBranding).toHaveBeenCalledWith("JKnow", file);
    expect(useBrandingStoreHook().logo).toBe("/api/v1/branding/logo?v=9");
    expect(byId(w, "branding-logo-preview").attributes("src")).toBe("/api/v1/branding/logo?v=9");
    expect((byId(w, "branding-logo-save").element as HTMLButtonElement).disabled).toBe(true);
  });

  it("选了不支持的格式或过大的图：那一行下面说一句，不上传", async () => {
    const w = await mountTab();
    await pick(w, new File([new Uint8Array(10)], "logo.gif", { type: "image/gif" }));
    await flushPromises();
    expect(byId(w, "branding-logo-error").text()).toBe(S.err.branding_logo_type);
    expect((byId(w, "branding-logo-save").element as HTMLButtonElement).disabled).toBe(true);

    await pick(w, png("big.png", 200 * 1024 + 1));
    await flushPromises();
    expect(byId(w, "branding-logo-error").text()).toBe(S.err.branding_logo_too_large);
    expect(m.saveBranding).not.toHaveBeenCalled();
    expect(URL.createObjectURL).not.toHaveBeenCalled();
  });

  it("服务端拒了（比如 SVG 里带脚本）：那句话显示在那一行下面，全站的那一份不变", async () => {
    m.saveBranding.mockRejectedValue(new Error(S.err.branding_logo_unsafe));
    const before = toasts.length;
    const w = await mountTab();
    await pick(w, png());
    await flushPromises();
    await byId(w, "branding-logo-save").trigger("click");
    await flushPromises();
    expect(byId(w, "branding-logo-error").text()).toBe(S.err.branding_logo_unsafe);
    expect(useBrandingStoreHook().logo).toBe(SAVED.logo);
    expect(toasts).toHaveLength(before);
  });

  it("改名称被服务端拒了：名称不变，那句话显示在名称那一行下面", async () => {
    m.saveBranding.mockRejectedValue(new Error(S.err.branding_name_invalid));
    const w = await mountTab();
    await byId(w, "branding-name-input").setValue("名".repeat(41));
    await byId(w, "branding-name-save").trigger("click");
    await flushPromises();
    expect(byId(w, "branding-name-error").text()).toBe(S.err.branding_name_invalid);
    expect(useBrandingStoreHook().name).toBe("JKnow");
  });
});
