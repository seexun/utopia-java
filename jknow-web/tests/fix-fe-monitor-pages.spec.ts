// 数据监控 / 系统接口两页（审查 M9、M11 的前端半）：后端默认关掉 Druid 控制台
// 与 OpenAPI 文档（环境变量可开）——关着时探测 404，主区显示一句说明，
// 不再嵌一张白板 iframe；开着（探测非 404）照旧嵌。
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises } from "@vue/test-utils";
import Druid from "@/views/monitor/druid/index.vue";
import Swagger from "@/views/tool/swagger/index.vue";

function stubFetch(status: number) {
  return vi.fn(async () => ({ status }) as unknown as Response);
}

beforeEach(() => {
  // 组件读 VITE_APP_BASE_API 拼代理路径——测试环境没有 .env.development，桩一个
  vi.stubEnv("VITE_APP_BASE_API", "/dev-api");
  vi.stubGlobal("fetch", vi.fn());
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("监控/接口文档页：后端关掉时的表现（M9/M11）", () => {
  it("Druid：探测 404 → 显示「未开启」说明，不嵌 iframe", async () => {
    vi.stubGlobal("fetch", stubFetch(404));
    const w = mount(Druid);
    await flushPromises();
    expect(w.text()).toContain("数据监控未开启");
    // 环境变量名要在文案里
    expect(w.text()).toContain("JKNOW_DRUID_CONSOLE_ENABLED");
    expect(w.find("iframe").exists()).toBe(false);
    // 探测的是代理路径的登录页
    expect(vi.mocked(fetch).mock.calls[0]?.[0]).toBe("/dev-api/druid/login.html");
  });

  it("Druid：探测 200 → 照旧嵌 iframe", async () => {
    vi.stubGlobal("fetch", stubFetch(200));
    const w = mount(Druid);
    await flushPromises();
    expect(w.find("iframe").exists()).toBe(true);
    expect(w.find("iframe").attributes("src")).toBe("/dev-api/druid/login.html");
  });

  it("接口文档：探测 404 → 显示「未开启」说明（带 JKNOW_API_DOCS_ENABLED），200 → 嵌 swagger-ui", async () => {
    vi.stubGlobal("fetch", stubFetch(404));
    const w = mount(Swagger);
    await flushPromises();
    expect(w.text()).toContain("接口文档未开启");
    expect(w.text()).toContain("JKNOW_API_DOCS_ENABLED");
    expect(w.find("iframe").exists()).toBe(false);
    expect(vi.mocked(fetch).mock.calls[0]?.[0]).toBe("/dev-api/v3/api-docs");

    vi.stubGlobal("fetch", stubFetch(200));
    const w2 = mount(Swagger);
    await flushPromises();
    expect(w2.find("iframe").exists()).toBe(true);
    expect(w2.find("iframe").attributes("src")).toBe("/dev-api/swagger-ui/index.html");
  });
});
