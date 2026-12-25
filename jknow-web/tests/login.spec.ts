/* 登录页（views/login）：品牌区来自站点品牌（系统名称与 logo 存库，V0128），其余文案来自词典；
   必填校验、记住密码的 cookie、登录后的去向、cookie 回填、登录中 / 失败时按钮的状态；以及图谱纹样数据的不变量。
   登录接口与 RSA 加解密打桩（这里测的是页面怎么用它们，不是它们自己）。
   表单校验也打桩：vitest 外置加载 element-plus，async-validator 的默认导入在 Node 里不是构造函数，
   Element Plus 的校验在 jsdom 下会静默失效（真机走查钉着真实行为：空表单出两条必填提示、不发请求）。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { mount, flushPromises, type VueWrapper } from "@vue/test-utils";
import { createRouter, createMemoryHistory, type Router } from "vue-router";
import ElementPlus from "element-plus";
import Cookies from "js-cookie";
import LoginPage from "@/views/login/index.vue";
import { S } from "@/i18n";
import { useBrandingStoreHook } from "@/store/knowledge/modules/branding";
import {
  GRAPH_EDGES,
  GRAPH_HEIGHT,
  GRAPH_NODES,
  GRAPH_WIDTH
} from "@/views/login/login-graph-data";

const m = vi.hoisted(() => ({ login: vi.fn() }));

vi.mock("@/store/modules/user", () => ({ default: () => ({ login: m.login }) }));
vi.mock("@/utils/jsencrypt", () => ({
  encrypt: (s: string) => `enc[${s}]`,
  decrypt: (s: string) => s.replace(/^enc\[(.*)\]$/, "$1")
}));

const COOKIES = ["username", "password", "rememberMe"];
const byId = (id: string) => mounted!.find(`[data-testid="${id}"]`);
/** el-input 把透传属性落在原生 input 上，所以 testid 选到的就是 input 本身 */
const input = (id: string) => byId(id);
const value = (id: string) => (input(id).element as HTMLInputElement).value;
/** 复选框的原生 input：testid 落在 el-checkbox 的根上时往里找一层 */
const checkbox = () => {
  const w = byId("login-remember");
  return w.element.tagName === "INPUT" ? w : w.find("input[type='checkbox']");
};
const checked = () => (checkbox().element as HTMLInputElement).checked;

let mounted: VueWrapper | null = null;
let router: Router;

async function mountLogin(url = "/login") {
  router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/login", component: LoginPage },
      { path: "/", component: { render: () => null } },
      { path: "/kb/x/graph", component: { render: () => null } }
    ]
  });
  await router.push(url);
  await router.isReady();
  mounted = mount(LoginPage, { global: { plugins: [router, ElementPlus] } });
  await flushPromises();
  return mounted;
}

/** 把表单的 validate 换成桩：页面只认回调给的「通过 / 不通过」 */
function stubValidate(valid: boolean) {
  const form = (mounted!.vm.$ as unknown as { refs: Record<string, { validate: unknown }> }).refs.loginRef;
  form.validate = vi.fn((cb: (ok: boolean) => void) => cb(valid));
  return form.validate as ReturnType<typeof vi.fn>;
}

async function fill(username: string, password: string) {
  await input("login-username").setValue(username);
  await input("login-password").setValue(password);
}

async function submit() {
  await byId("login-submit").trigger("click");
  await flushPromises();
}

beforeEach(() => {
  COOKIES.forEach(k => Cookies.remove(k));
  vi.clearAllMocks();
  m.login.mockResolvedValue(undefined);
});

afterEach(() => {
  mounted?.unmount();
  mounted = null;
  COOKIES.forEach(k => Cookies.remove(k));
});

describe("登录页", () => {
  it("组件里没有写死的文案：去掉注释后一个汉字都不剩（文案一律经词典上屏）", () => {
    const file = resolve(__dirname, "../src/views/login/index.vue");
    const code = readFileSync(file, "utf-8")
      .replace(/<!--[\s\S]*?-->/g, "")
      .replace(/\/\*[\s\S]*?\*\//g, "")
      .replace(/^\s*\/\/.*$/gm, "");
    expect(code).not.toMatch(/[\u4e00-\u9fff]/);
  });

  it("卡片：标题、占位符、记住密码、按钮都取自词典；没有副标题、没有页脚", async () => {
    await mountLogin();
    const card = byId("login-card");
    expect(card.find("h1").text()).toBe(S.login.signIn);
    expect(card.findAll("h1, h2, h3")).toHaveLength(1);
    expect(input("login-username").attributes("placeholder")).toBe(S.login.username);
    expect(input("login-password").attributes("placeholder")).toBe(S.login.password);
    expect(input("login-password").attributes("type")).toBe("password");
    expect(byId("login-remember").text()).toBe(S.login.remember);
    expect(byId("login-submit").text()).toBe(S.login.signIn);
    expect(mounted!.text()).not.toMatch(/RuoYi|Copyright/);
  });

  it("品牌区：图标与系统名称取自站点品牌；标语两行、要点行、英文小字行；右上三组要点", async () => {
    useBrandingStoreHook().set({ name: "智造知识库", logo: "/api/v1/branding/logo?v=7" });
    await mountLogin();
    const brand = byId("login-brand");
    expect(brand.find("img").attributes("src")).toBe("/api/v1/branding/logo?v=7");
    expect(brand.find(".brand-name").text()).toBe("智造知识库");
    const slogan = byId("login-slogan");
    expect(slogan.findAll(".line").map(l => l.text())).toEqual([S.login.sloganLine1, S.login.sloganLine2]);
    expect(slogan.find(".tags").text()).toBe(S.login.sloganTags);
    expect(slogan.find(".caps").text()).toBe(S.login.sloganCaps);
    expect(byId("login-values").findAll(".v-word").map(w => w.text())).toEqual(S.login.valueWords.split("|"));
  });

  it("校验不通过：不发登录请求，按钮不进加载态", async () => {
    await mountLogin();
    const validate = stubValidate(false);
    await submit();
    expect(validate).toHaveBeenCalledTimes(1);
    expect(m.login).not.toHaveBeenCalled();
    expect(byId("login-submit").classes()).not.toContain("is-loading");
  });

  it("校验通过才发登录请求", async () => {
    await mountLogin();
    stubValidate(true);
    await fill("alice", "secret");
    await submit();
    expect(m.login).toHaveBeenCalledTimes(1);
    expect(m.login).toHaveBeenCalledWith({ username: "alice", password: "secret", rememberMe: false });
  });

  it("登录成功：跳 redirect 指向的地址，并带上其余的查询参数", async () => {
    await mountLogin("/login?redirect=/kb/x/graph&kb=abc");
    await fill("alice", "secret");
    await submit();
    expect(router.currentRoute.value.fullPath).toBe("/kb/x/graph?kb=abc");
  });

  it("没有 redirect 时跳首页", async () => {
    await mountLogin();
    await fill("alice", "secret");
    await submit();
    expect(router.currentRoute.value.path).toBe("/");
  });

  it("登录中：按钮显示登录中并进入加载态；失败后恢复", async () => {
    let reject: (e: Error) => void = () => {};
    m.login.mockReturnValue(
      new Promise<void>((_, r) => {
        reject = r;
      })
    );
    await mountLogin();
    await fill("alice", "secret");
    await submit();
    expect(byId("login-submit").text()).toBe(S.login.signingIn);
    expect(byId("login-submit").classes()).toContain("is-loading");
    reject(new Error("bad credentials"));
    await flushPromises();
    expect(byId("login-submit").text()).toBe(S.login.signIn);
    expect(byId("login-submit").classes()).not.toContain("is-loading");
  });

  it("记住密码：写三个 30 天的 cookie，密码是加密后的；取消勾选后把旧的清掉", async () => {
    // 登录成功后真实应用里页面会被导航卸载；这里组件还挂着、按钮停在加载态，所以每段都重新挂载
    Cookies.set("username", "old");
    Cookies.set("password", "enc[old]");
    Cookies.set("rememberMe", "true");
    await mountLogin();
    expect(value("login-username")).toBe("old");
    await fill("alice", "secret");
    await checkbox().setValue(true);
    await submit();
    expect(Cookies.get("username")).toBe("alice");
    expect(Cookies.get("password")).toBe("enc[secret]");
    expect(Cookies.get("rememberMe")).toBe("true");

    // 再次进入：回填的是刚记住的 alice，「记住密码」仍是勾上的，所以继续记住
    mounted!.unmount();
    await mountLogin();
    expect(value("login-username")).toBe("alice");
    expect(checked()).toBe(true);
    await fill("carol", "pw2");
    await submit();
    expect(Cookies.get("username")).toBe("carol");

    // 取消勾选再登录：三个 cookie 都清掉
    mounted!.unmount();
    await mountLogin();
    expect(value("login-username")).toBe("carol");
    await checkbox().setValue(false);
    await submit();
    COOKIES.forEach(k => expect(Cookies.get(k)).toBeUndefined());
  });

  it("进入页面时回填 cookie 里的账号、密码，并勾上记住密码", async () => {
    Cookies.set("username", "bob");
    Cookies.set("password", "enc[pw]");
    Cookies.set("rememberMe", "true");
    await mountLogin();
    expect(value("login-username")).toBe("bob");
    expect(value("login-password")).toBe("pw");
    expect(checked()).toBe(true);
  });

  it("没有 cookie 时表单是空的（不预填任何出厂账号）", async () => {
    await mountLogin();
    expect(value("login-username")).toBe("");
    expect(value("login-password")).toBe("");
    expect(checked()).toBe(false);
  });

  it("纹样：画出来的节点、连线、脉冲环与数据一一对应", async () => {
    await mountLogin();
    const hubs = GRAPH_NODES.filter(n => n[3] === "hub").length;
    expect(mounted!.findAll(".login-graph-node")).toHaveLength(GRAPH_NODES.length);
    expect(mounted!.findAll(".login-graph-edge")).toHaveLength(GRAPH_EDGES.length);
    expect(mounted!.findAll(".login-graph-pulse")).toHaveLength(hubs);
    expect(mounted!.findAll(".login-graph-core")).toHaveLength(hubs);
    expect(byId("login-graph").attributes("viewBox")).toBe(`0 0 ${GRAPH_WIDTH} ${GRAPH_HEIGHT}`);
  });
});

/* 纹样的数据是脚本一次生成后写死的；这些不变量原来靠眼睛看，现在靠算 */
describe("登录页图谱纹样的数据", () => {
  const dist = (i: number, j: number) =>
    Math.hypot(GRAPH_NODES[i][0] - GRAPH_NODES[j][0], GRAPH_NODES[i][1] - GRAPH_NODES[j][1]);
  /** 节点 p 到连线 ab 的最短距离 */
  const segDist = (p: number, a: number, b: number) => {
    const [ax, ay] = GRAPH_NODES[a];
    const [bx, by] = GRAPH_NODES[b];
    const [px, py] = GRAPH_NODES[p];
    const dx = bx - ax;
    const dy = by - ay;
    const t = Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)));
    return Math.hypot(px - (ax + t * dx), py - (ay + t * dy));
  };
  /** 枢纽之间的三条连线是骨架，长度上限另算 */
  const isSkeleton = (e: readonly number[]) => e[0] < 4 && e[1] < 4;

  it("节点：38–44 个，4 个枢纽在前，绿点至多 3 个，互不挨着，都在画布内", () => {
    const tones = GRAPH_NODES.map(n => n[3]);
    expect(GRAPH_NODES.length).toBeGreaterThanOrEqual(38);
    expect(GRAPH_NODES.length).toBeLessThanOrEqual(44);
    expect(tones.filter(t => t === "hub")).toHaveLength(4);
    expect(tones.filter(t => t === "g").length).toBeLessThanOrEqual(3);
    // 前 4 个是枢纽（连线那道测试按这个下标认骨架）
    expect(GRAPH_NODES.slice(0, 4).every(n => n[3] === "hub")).toBe(true);
    expect(GRAPH_NODES.slice(4).some(n => n[3] === "hub")).toBe(false);
    GRAPH_NODES.forEach(([x, y, r], i) => {
      expect(x - r, `节点 ${i} 左边出界`).toBeGreaterThanOrEqual(20);
      expect(x + r, `节点 ${i} 右边出界`).toBeLessThanOrEqual(GRAPH_WIDTH - 20);
      expect(y - r, `节点 ${i} 上边出界`).toBeGreaterThanOrEqual(8);
      expect(y + r, `节点 ${i} 下边出界`).toBeLessThanOrEqual(GRAPH_HEIGHT - 6);
    });
    for (let i = 0; i < GRAPH_NODES.length; i++) {
      for (let j = i + 1; j < GRAPH_NODES.length; j++) {
        expect(dist(i, j), `节点 ${i} 与 ${j} 挨得太近`).toBeGreaterThanOrEqual(
          GRAPH_NODES[i][2] + GRAPH_NODES[j][2] + 12
        );
      }
    }
  });

  it("连线：没有孤立节点，每个节点至多 6 条，不穿过别的节点，长度有上限，流动线 4–7 条", () => {
    const degree = GRAPH_NODES.map(() => 0);
    const seen = new Set<string>();
    GRAPH_EDGES.forEach(e => {
      expect(e[0]).not.toBe(e[1]);
      const key = [e[0], e[1]].sort((a, b) => a - b).join("-");
      expect(seen.has(key), `连线 ${key} 重复`).toBe(false);
      seen.add(key);
      degree[e[0]]++;
      degree[e[1]]++;
      expect(dist(e[0], e[1]), `连线 ${key} 太长`).toBeLessThanOrEqual(isSkeleton(e) ? 320 : 150);
      if (!isSkeleton(e)) {
        GRAPH_NODES.forEach((n, p) => {
          if (p !== e[0] && p !== e[1]) {
            expect(segDist(p, e[0], e[1]), `连线 ${key} 穿过节点 ${p}`).toBeGreaterThanOrEqual(n[2] + 3);
          }
        });
      }
    });
    degree.forEach((d, i) => {
      expect(d, `节点 ${i} 孤立`).toBeGreaterThanOrEqual(1);
      expect(d, `节点 ${i} 连线太多`).toBeLessThanOrEqual(6);
    });
    const flows = GRAPH_EDGES.filter(e => e[2] === 3).length;
    expect(flows).toBeGreaterThanOrEqual(4);
    expect(flows).toBeLessThanOrEqual(7);
  });
});
