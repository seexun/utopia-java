/* 模型配置页（2026-12-14 交互重做）：两栏、按一套测屏幕上的值、密钥只露末 4 位、
   「有没有改动」按差别算、服务商下拉只填自己这一套、全部测试、离开确认。
   整页经 <router-view> 挂载（models.vue 页头 + models-tab.vue 本体）——离开确认是路由
   守卫，组件得真的在路由里才登记得上；页头「全部测试」到本体的接线也一并走到。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises, type VueWrapper } from "@vue/test-utils";
import { h, defineComponent, KeepAlive } from "vue";
import { createRouter, createMemoryHistory, RouterView, type Router } from "vue-router";
import { VueQueryPlugin } from "@tanstack/vue-query";
import { queryClient } from "@/store/knowledge/query";
import { store as globalPinia } from "@/store/knowledge";
import ElementPlus from "element-plus";
import ModelsPage from "@/views/jknow/knowledge/admin/models.vue";
import { S } from "@/i18n";
import { subscribe } from "@/domain/toast";

const m = vi.hoisted(() => ({
  workspaces: vi.fn(),
  settings: vi.fn(),
  saveSettings: vi.fn(),
  saveOcrSettings: vi.fn(),
  saveTranscribeSettings: vi.fn(),
  testSettings: vi.fn(),
  testSetting: vi.fn(),
  confirm: vi.fn()
}));
vi.mock("@/api/knowledge/workspaces", () => ({
  workspaces: m.workspaces,
  settings: m.settings,
  saveSettings: m.saveSettings,
  saveOcrSettings: m.saveOcrSettings,
  saveTranscribeSettings: m.saveTranscribeSettings,
  testSettings: m.testSettings,
  testSetting: m.testSetting
}));
/* 离开确认走 ElMessageBox.confirm——换成替身，好断言「问没问」和控制去留 */
vi.mock("element-plus", async importOriginal => {
  const actual = await importOriginal<typeof import("element-plus")>();
  return { ...actual, ElMessageBox: { confirm: m.confirm } };
});

/** 服务端那份已保存的设置：只配了对话（密钥末 4 位 1234），其余三套没配 */
const SAVED = {
  chat_base_url: "https://old.example.com/v1",
  chat_model: "old-model",
  chat_reasoning_effort: "",
  has_chat_key: true,
  chat_api_key_hint: "1234",
  embed_base_url: "",
  embed_model: "",
  has_embed_key: false,
  embed_api_key_hint: null,
  ocr_provider: "mineru",
  ocr_base_url: "",
  ocr_backend: "",
  ocr_model: "",
  has_ocr_key: false,
  ocr_api_key_hint: null,
  transcribe_base_url: "",
  transcribe_model: "",
  has_transcribe_key: false,
  transcribe_api_key_hint: null
};

type W = VueWrapper;
let router: Router;
let mounted: W | null = null;
/** 服务端那份设置的替身：保存改它，重新拉取读它 */
let server: Record<string, unknown>;

async function mountPage() {
  router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/config/models", component: ModelsPage as never },
      {
        path: "/elsewhere",
        component: defineComponent({ render: () => h("div", "elsewhere") })
      }
    ]
  });
  await router.push("/config/models");
  await router.isReady();
  const el = document.createElement("div");
  document.body.appendChild(el);
  // 跟应用里一样把页面缓存在页签里：离开再回来是同一个实例（「确认离开 = 放弃修改」靠这个才
  // 测得真）。写法也得同款——页面组件经 RouterView 的插槽交给 KeepAlive；把 RouterView
  // 直接放在 KeepAlive 下面，被缓存的是 RouterView 自己，页面每次都会重建
  mounted = mount(
    defineComponent({
      render: () =>
        h(RouterView, null, { default: ({ Component }) => h(KeepAlive, null, () => Component) })
    }), {
    attachTo: el,
    global: {
      plugins: [ElementPlus, globalPinia, router, [VueQueryPlugin, { queryClient }]]
    }
  });
  await flushPromises();
  await flushPromises();
  return mounted;
}

/** 服务端替身按保存的内容变——主卡 PUT 是整体替换，密钥留空 = 保留 */
function installServer() {
  server = { ...SAVED };
  m.settings.mockImplementation(async () => ({ ...server }));
  m.saveSettings.mockImplementation(async (_id: string, body: Record<string, unknown>) => {
    server = {
      ...server,
      chat_base_url: body.chat_base_url,
      chat_model: body.chat_model,
      chat_reasoning_effort: body.chat_reasoning_effort || null,
      embed_base_url: body.embed_base_url,
      embed_model: body.embed_model
    };
    for (const k of ["chat", "embed"]) {
      const key = body[`${k}_api_key`] as string;
      if (key) {
        server[`has_${k}_key`] = true;
        server[`${k}_api_key_hint`] = key.slice(-4);
      }
    }
    return { ok: true };
  });
}

beforeEach(() => {
  queryClient.clear();
  localStorage.clear();
  // kb store 的 workspaceId 从 localStorage 起步——先种再挂
  localStorage.setItem("utopia.ws", "ws-1");
  for (const fn of Object.values(m)) fn.mockReset();
  m.workspaces.mockResolvedValue([{ id: "ws-1", name: "ws" }]);
  m.settings.mockResolvedValue({ ...SAVED });
  m.saveSettings.mockResolvedValue({ ok: true });
  m.saveOcrSettings.mockResolvedValue({ ok: true, requeued: 0 });
  m.saveTranscribeSettings.mockResolvedValue({ ok: true, requeued: 0 });
  m.confirm.mockResolvedValue("confirm");
});

afterEach(() => {
  mounted?.unmount();
  mounted = null;
  document.body.innerHTML = "";
});

/* ---------- 取元素 ---------- */

const navButtons = (w: W) => w.findAll("nav button");
/** 左栏一项的全文（名字 + 状态），空白去掉好比对 */
const navText = (w: W, i: number) => navButtons(w)[i].text().replace(/\s+/g, "");
/** 按文案找按钮（看得到的那些；不匹配返回 undefined 让 toBe 定义/未定义的断言去说） */
const button = (w: W, text: string) =>
  w.findAll("button").find(b => b.text().replace(/\s+/g, "") === text);
const inputs = (w: W) => w.findAllComponents({ name: "ElInput" });
const inputValues = (w: W) => inputs(w).map(c => String(c.props("modelValue") ?? ""));
async function type(w: W, index: number, value: string) {
  inputs(w)[index].vm.$emit("update:modelValue", value);
  await flushPromises();
}
const selects = (w: W) => w.findAllComponents({ name: "ElSelect" });
const optionLabels = (w: W, index: number) =>
  selects(w)[index]
    .findAllComponents({ name: "ElOption" })
    .map(o => String(o.props("label")));
async function pick(w: W, index: number, value: string) {
  selects(w)[index].vm.$emit("update:modelValue", value);
  await flushPromises();
}
/** 操作栏里按钮旁那一行（测试结论） */
const barNote = (w: W) => w.find("[data-testid=bar-note]").text();
const keyMask = (w: W) => w.find("[data-testid=key-mask]").text();

/** 这次用例里弹过的提示（订阅回调拿到的是「还在的」列表，按 id 去重收集） */
function collectToasts() {
  const seen: { kind: string; text: string }[] = [];
  const ids = new Set<number>();
  const unsubscribe = subscribe(items => {
    for (const t of items) {
      if (!ids.has(t.id)) {
        ids.add(t.id);
        seen.push({ kind: t.kind, text: t.text });
      }
    }
  });
  return { seen, unsubscribe };
}

/* ---------- 两栏 ---------- */

describe("模型配置页：两栏", () => {
  it("左栏四套各带状态；右栏只有选中那一套的表单", async () => {
    const w = await mountPage();
    expect(navButtons(w).map((_, i) => navText(w, i))).toEqual([
      "对话模型已配置",
      "向量模型未配置",
      "文档识别（OCR）未接通未配置",
      "录音转写未接通保存后暂不生效"
    ]);
    expect(w.findAll("h2").map(h => h.text())).toEqual(["对话模型"]);
    // 对话配过密钥：没有密钥输入框，只有地址、模型两格
    expect(inputs(w)).toHaveLength(2);

    await navButtons(w)[1].trigger("click");
    expect(w.findAll("h2").map(h => h.text())).toEqual(["向量模型"]);
    // 向量没配过密钥：多一个密钥输入框
    expect(inputs(w)).toHaveLength(3);
  });

  it("改过的格换一套再回来还在；没改动的套不算「未保存」", async () => {
    const w = await mountPage();
    expect(navText(w, 0)).toContain(S.models.statusConfigured);
    await type(w, 1, "edited-model");
    expect(navText(w, 0)).toBe("对话模型未保存");
    await navButtons(w)[1].trigger("click");
    await navButtons(w)[0].trigger("click");
    expect(inputValues(w)[1]).toBe("edited-model");
    expect(navText(w, 1)).toContain(S.models.statusNone);
  });
});

/* ---------- 服务商下拉 = 预设 ---------- */

describe("模型配置页：服务商下拉", () => {
  it("对话五家、向量四家（DeepSeek 没有向量档）；地址对不上显示「自定义」", async () => {
    const w = await mountPage();
    expect(optionLabels(w, 0)).toEqual([
      "DeepSeek",
      "SiliconFlow",
      "Qwen (DashScope)",
      "Ollama",
      "OpenAI",
      "自定义"
    ]);
    // 已保存的地址哪家的都不是
    expect(selects(w)[0].props("modelValue")).toBe("custom");

    await pick(w, 0, "SiliconFlow");
    expect(inputValues(w).slice(0, 2)).toEqual([
      "https://api.siliconflow.cn/v1",
      "deepseek-ai/DeepSeek-V3"
    ]);
    expect(selects(w)[0].props("modelValue")).toBe("SiliconFlow");
    // 手改成别的地址：回到「自定义」
    await type(w, 0, "https://mine.example.com/v1");
    expect(selects(w)[0].props("modelValue")).toBe("custom");

    await navButtons(w)[1].trigger("click");
    expect(optionLabels(w, 0)).toEqual([
      "SiliconFlow",
      "Qwen (DashScope)",
      "Ollama",
      "OpenAI",
      "自定义"
    ]);
  });

  it("选服务商只填自己这一套——另一套的格子不动、也不存盘", async () => {
    const w = await mountPage();
    await pick(w, 0, "OpenAI");
    await navButtons(w)[1].trigger("click");
    // 向量那套还是已保存的空值（从前一按预设会把这边清空或一起填上）
    expect(inputValues(w).slice(0, 2)).toEqual(["", ""]);
    expect(navText(w, 1)).toContain(S.models.statusNone);
    expect(m.saveSettings).not.toHaveBeenCalled();

    // 在向量这一套选同一家：只填向量的两格
    await pick(w, 0, "OpenAI");
    expect(inputValues(w).slice(0, 2)).toEqual([
      "https://api.openai.com/v1",
      "text-embedding-3-small"
    ]);
    await navButtons(w)[0].trigger("click");
    expect(inputValues(w).slice(0, 2)).toEqual([
      "https://api.openai.com/v1",
      "gpt-4o-mini"
    ]);
  });
});

/* ---------- 密钥只露末 4 位 ---------- */

describe("模型配置页：密钥", () => {
  it("配过的密钥只露末 4 位；点「更换」才出输入框，「取消」收起", async () => {
    const w = await mountPage();
    expect(keyMask(w)).toBe("••••••••1234");
    expect(inputs(w)).toHaveLength(2);

    await button(w, S.models.changeKey)!.trigger("click");
    await flushPromises();
    expect(w.find("[data-testid=key-mask]").exists()).toBe(false);
    expect(inputs(w)).toHaveLength(3);
    // 光点「更换」不算改动
    expect(button(w, S.settings.save)!.attributes("disabled")).toBeDefined();

    await type(w, 2, "sk-new-5678");
    expect(button(w, S.settings.save)!.attributes("disabled")).toBeUndefined();

    await button(w, S.models.cancelChange)!.trigger("click");
    expect(keyMask(w)).toBe("••••••••1234");
    expect(inputs(w)).toHaveLength(2);
  });

  it("换了密钥存掉：输入过的密钥清掉，显示新的末 4 位", async () => {
    installServer();
    const w = await mountPage();
    await button(w, S.models.changeKey)!.trigger("click");
    await type(w, 2, "sk-rotated-9999");
    await button(w, S.settings.save)!.trigger("click");
    await flushPromises();
    await flushPromises();
    expect(m.saveSettings.mock.calls[0][1].chat_api_key).toBe("sk-rotated-9999");
    expect(keyMask(w)).toBe("••••••••9999");
    expect(inputs(w)).toHaveLength(2);
    expect(navText(w, 0)).toBe("对话模型已配置");
  });
});

/* ---------- 测试连接 ---------- */

describe("模型配置页：测试连接", () => {
  it("测的是屏幕上的值（没保存也能测），结论写在按钮旁", async () => {
    m.testSetting.mockResolvedValue({ ok: true, reply: "OK" });
    const w = await mountPage();
    await type(w, 0, "https://screen.example.com/v1");
    await button(w, S.settings.test)!.trigger("click");
    await flushPromises();
    // 地址是刚输入的那个；密钥留空 = 后端用已保存的
    expect(m.testSetting).toHaveBeenCalledWith("ws-1", "chat", {
      base_url: "https://screen.example.com/v1",
      model: "old-model",
      api_key: "",
      reasoning_effort: ""
    });
    expect(barNote(w)).toMatch(/已连通，模型回复「OK」，用时 \d+\.\d 秒/);
    // 测过不等于存过
    expect(navText(w, 0)).toBe("对话模型未保存");
  });

  it("连不上：原因写在按钮旁、左栏「连接失败」；改了配置旧结论不再显示", async () => {
    m.testSetting.mockResolvedValue({ ok: false, error: "HTTP 401 Unauthorized" });
    const w = await mountPage();
    await button(w, S.settings.test)!.trigger("click");
    await flushPromises();
    expect(barNote(w)).toBe(S.models.testFailed("HTTP 401 Unauthorized"));
    expect(navText(w, 0)).toBe("对话模型连接失败");

    await type(w, 1, "another-model");
    expect(w.find("[data-testid=bar-note]").exists()).toBe(false);
    expect(navText(w, 0)).toBe("对话模型未保存");
  });

  it("屏幕上地址或模型没填全时没有可测的东西：按钮不亮", async () => {
    const w = await mountPage();
    expect(button(w, S.settings.test)!.attributes("disabled")).toBeUndefined();
    await type(w, 1, "");
    expect(button(w, S.settings.test)!.attributes("disabled")).toBeDefined();
  });

  it("页头「全部测试」测已保存的四套：没配置的不算失败，转写不计入", async () => {
    m.testSettings.mockResolvedValue({
      chat: { ok: true, reply: "OK" },
      embed: { ok: false, code: "not_configured", error: "Not configured" },
      ocr: { ok: false, error: "the OCR service is unreachable" },
      transcribe: { ok: false, unsupported: true, error: "transcription executor not migrated (D4)" }
    });
    const { seen, unsubscribe } = collectToasts();
    try {
      const w = await mountPage();
      await button(w, S.models.testAll)!.trigger("click");
      await flushPromises();
      expect(m.testSettings).toHaveBeenCalledWith("ws-1");
      expect(navText(w, 0)).toBe("对话模型已连接");
      expect(navText(w, 1)).toBe("向量模型未配置");
      expect(navText(w, 2)).toContain(S.models.statusFail);
      // 提示队列是全局单例，前一个用例的「已保存」可能还没到时——只看这一页会弹的 info 提示
      expect(seen.filter(t => t.kind === "info")).toEqual([
        { kind: "info", text: S.models.testAllDone(1, 1, 1) }
      ]);

      // 屏幕上的就是已保存的那份：结论也在各自的按钮旁
      expect(barNote(w)).toMatch(/已连通，模型回复「OK」$/);
      await navButtons(w)[2].trigger("click");
      expect(barNote(w)).toBe(S.models.testFailed("the OCR service is unreachable"));
    } finally {
      unsubscribe();
    }
  });
});

/* ---------- 保存 / 还原 ---------- */

describe("模型配置页：保存与还原", () => {
  it("保存只送自己这一套，底子取服务端——别的套没存的修改不混进去", async () => {
    installServer();
    const w = await mountPage();
    // 向量那套先改一个没存的值
    await navButtons(w)[1].trigger("click");
    await type(w, 1, "unsaved-embed");
    // 回对话改模型存掉
    await navButtons(w)[0].trigger("click");
    await type(w, 1, "new-model");
    await button(w, S.settings.save)!.trigger("click");
    await flushPromises();
    await flushPromises();
    expect(m.saveSettings).toHaveBeenCalledTimes(1);
    expect(m.saveSettings.mock.calls[0][1]).toEqual({
      chat_base_url: "https://old.example.com/v1",
      chat_model: "new-model",
      chat_api_key: "",
      chat_reasoning_effort: "",
      embed_base_url: "",
      embed_model: ""
    });
  });

  it("保存一套后重新拉取设置：别的套没存的修改还在，存过的那套不算有改动", async () => {
    installServer();
    const w = await mountPage();
    await navButtons(w)[1].trigger("click");
    await type(w, 1, "unsaved-embed");
    await navButtons(w)[0].trigger("click");
    await type(w, 1, "new-model");
    await button(w, S.settings.save)!.trigger("click");
    await flushPromises();
    await flushPromises();
    // 从前：保存会重新拉取并回填全部表单，向量那格的修改被冲掉
    expect(inputValues(w)).toEqual(["https://old.example.com/v1", "new-model"]);
    expect(navText(w, 0)).toBe("对话模型已配置");
    expect(button(w, S.settings.save)!.attributes("disabled")).toBeDefined();
    await navButtons(w)[1].trigger("click");
    expect(inputValues(w)[1]).toBe("unsaved-embed");
    expect(navText(w, 1)).toBe("向量模型未保存");
  });

  it("测过再存：结论留给存好的配置（左栏仍「已连接」）", async () => {
    installServer();
    m.testSetting.mockResolvedValue({ ok: true, reply: "OK" });
    const w = await mountPage();
    await type(w, 1, "new-model");
    await button(w, S.settings.test)!.trigger("click");
    await flushPromises();
    expect(navText(w, 0)).toBe("对话模型未保存");
    await button(w, S.settings.save)!.trigger("click");
    await flushPromises();
    await flushPromises();
    expect(navText(w, 0)).toBe("对话模型已连接");
    expect(barNote(w)).toMatch(/已连通，模型回复「OK」/);
  });

  it("「还原」把没存的修改退回已保存的值；没改动时没有这个按钮", async () => {
    const w = await mountPage();
    expect(button(w, S.models.revert)).toBeUndefined();
    await type(w, 1, "scratch");
    await button(w, S.models.revert)!.trigger("click");
    expect(inputValues(w)[1]).toBe("old-model");
    expect(navText(w, 0)).toBe("对话模型已配置");
    expect(button(w, S.models.revert)).toBeUndefined();
  });

  it("文档识别那套走自己的保存接口，只送它那几项", async () => {
    const w = await mountPage();
    await navButtons(w)[2].trigger("click");
    await type(w, 0, "http://mineru.internal:8000");
    await button(w, S.settings.save)!.trigger("click");
    await flushPromises();
    expect(m.saveOcrSettings).toHaveBeenCalledWith("ws-1", {
      provider: "mineru",
      base_url: "http://mineru.internal:8000",
      api_key: "",
      backend: "",
      model: ""
    });
    expect(m.saveSettings).not.toHaveBeenCalled();
  });
});

/* ---------- 高级设置 ---------- */

describe("模型配置页：高级设置", () => {
  it("推理强度折在「高级设置」里：折着时标题带上已设的值，展开才能改", async () => {
    m.settings.mockResolvedValue({ ...SAVED, chat_reasoning_effort: "high" });
    const w = await mountPage();
    expect(selects(w)).toHaveLength(1);
    expect(w.text()).toContain(`${S.models.advanced}（${S.settings.reasoningEffort}：high）`);
    await button(w, `${S.models.advanced}（${S.settings.reasoningEffort}：high）`)!.trigger("click");
    await flushPromises();
    expect(selects(w)).toHaveLength(2);
    expect(w.text()).toContain(S.models.advancedHide);
    await pick(w, 1, "low");
    expect(navText(w, 0)).toBe("对话模型未保存");
  });

  it("向量和转写没有高级项", async () => {
    const w = await mountPage();
    await navButtons(w)[1].trigger("click");
    expect(w.text()).not.toContain(S.models.advanced);
    await navButtons(w)[3].trigger("click");
    expect(w.text()).not.toContain(S.models.advanced);
  });
});

/* ---------- OCR / 转写：读取执行器尚未迁移，左栏标「未接通」 ---------- */

describe("模型配置页：未接通的两套", () => {
  it("文档识别与录音转写标「未接通」；转写没有可测的东西，不给测试按钮", async () => {
    const w = await mountPage();
    await navButtons(w)[3].trigger("click");
    expect(w.text()).toContain(S.models.statusUnwired);
    expect(button(w, S.settings.test)).toBeUndefined();
    // 配置照常能存
    expect(button(w, S.settings.save)).toBeTruthy();

    await navButtons(w)[2].trigger("click");
    expect(w.text()).toContain(S.models.statusUnwired);
    // OCR 只问一声 health，连通性照常能测
    expect(button(w, S.settings.test)!.attributes("disabled")).toBeDefined();
    await type(w, 0, "http://mineru.internal:8000");
    expect(button(w, S.settings.test)!.attributes("disabled")).toBeUndefined();
  });
});

/* ---------- 离开确认 ---------- */

describe("模型配置页：离开确认", () => {
  it("有没保存的修改时离开先问：留下就不走，确认了才走；没修改不问", async () => {
    const w = await mountPage();
    await router.push("/elsewhere");
    expect(m.confirm).not.toHaveBeenCalled();
    expect(router.currentRoute.value.path).toBe("/elsewhere");

    await router.push("/config/models");
    await flushPromises();
    await type(w, 1, "scratch");
    m.confirm.mockRejectedValueOnce("cancel");
    await router.push("/elsewhere");
    expect(m.confirm).toHaveBeenCalledTimes(1);
    expect(m.confirm.mock.calls[0][0]).toBe(S.models.leaveConfirm);
    expect(router.currentRoute.value.path).toBe("/config/models");

    await router.push("/elsewhere");
    expect(m.confirm).toHaveBeenCalledTimes(2);
    expect(router.currentRoute.value.path).toBe("/elsewhere");
  });

  it("确认离开 = 放弃修改：说了会丢失就真的丢掉（页签缓存着这一页）", async () => {
    const w = await mountPage();
    await type(w, 1, "scratch");
    await router.push("/elsewhere");
    await router.push("/config/models");
    await flushPromises();
    expect(inputValues(w)[1]).toBe("old-model");
    expect(navText(w, 0)).toBe("对话模型已配置");
  });

  it("确认框不把焦点放在「离开」上：回车不该等于丢掉修改", async () => {
    const w = await mountPage();
    await type(w, 1, "scratch");
    await router.push("/elsewhere");
    // 确认框只有一句话（没有标题）：参数是（正文, 选项）
    expect(m.confirm.mock.calls[0][0]).toBe(S.models.leaveConfirm);
    expect(m.confirm.mock.calls[0][1]).toMatchObject({ autofocus: false });
  });

  it("有没保存的修改时关页面 / 刷新也会被拦一下", async () => {
    const w = await mountPage();
    const fire = () => window.dispatchEvent(new Event("beforeunload", { cancelable: true }));
    expect(fire()).toBe(true);
    await type(w, 1, "scratch");
    expect(fire()).toBe(false);
  });
});
