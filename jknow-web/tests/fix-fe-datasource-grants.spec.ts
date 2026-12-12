// 数据源页「可用于」一格的逐行授权查询（审查 C4）：
// 原先 grantedIds 取的是「当前打开面板那一条」的查询——没开过面板时整列全显示
// 「未授权」，已授权的源被说成谁也挂不上。改后每行按自己的
// GET /v1/admin/data-sources/{id}/grants 显示：未授权 →「未授权」；
// 已授权 → N 个工作区（悬停看名字）；点格子仍展开授权面板，
// 面板里授权/收回后格子跟着刷（同一 queryKey 前缀的失效）。
// 列表里「测试」按钮的失败提示（MP1 的界面半）也在本文件：连不上不是请求失败，
// 后端回 200 + {ok:false, error}——原因要弹出来，不能只让状态变成「失败」。
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises } from "@vue/test-utils";
import { VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { queryClient } from "@/store/knowledge/query";
import DatasourcesTab from "@/views/jknow/knowledge/admin/datasources-tab.vue";
import Pagination from "@/components/Pagination/index.vue";
import { S } from "@/i18n";
import { subscribe } from "@/domain/toast";

const m = vi.hoisted(() => ({
  adminDataSources: vi.fn(),
  adminCreateDataSource: vi.fn(),
  adminDeleteDataSource: vi.fn(),
  adminTestDataSource: vi.fn(),
  adminTestConnString: vi.fn(),
  dataSourceGrants: vi.fn(),
  grantDataSource: vi.fn(),
  revokeDataSource: vi.fn(),
  workspaces: vi.fn()
}));
vi.mock("@/api/knowledge/admin", () => ({
  adminDataSources: m.adminDataSources,
  adminCreateDataSource: m.adminCreateDataSource,
  adminDeleteDataSource: m.adminDeleteDataSource,
  adminTestDataSource: m.adminTestDataSource,
  adminTestConnString: m.adminTestConnString,
  dataSourceGrants: m.dataSourceGrants,
  grantDataSource: m.grantDataSource,
  revokeDataSource: m.revokeDataSource
}));
vi.mock("@/api/knowledge/workspaces", () => ({
  workspaces: m.workspaces
}));

const rows = [
  {
    id: "ds1",
    name: "产线质量直推通道",
    engine: "postgres",
    summary: "plc-pg:5432/quality",
    created_at: "2026-11-12T00:00:00Z",
    last_test_at: null,
    last_test_ok: true as const
  },
  {
    id: "ds2",
    name: "演示·制造执行库",
    engine: "mysql",
    summary: "mes:3306/mes",
    created_at: "2026-11-12T00:00:00Z",
    last_test_at: null,
    last_test_ok: null
  }
];

/** ds1 授权给了 ws1；ds2 谁也没授权（C4 里它被冤枉成「未授权」的反例是反向的：
 *  这里让「授权过的」与「没授权的」同屏，各说各的） */
const grantsByWs = new Map<string, { id: string; name: string }[]>([
  ["ds1", [{ id: "ws1", name: "演示工作区" }]],
  ["ds2", []]
]);

let mounted: ReturnType<typeof mount> | null = null;
let el: HTMLElement | null = null;

async function mountTab() {
  el = document.createElement("div");
  document.body.appendChild(el);
  mounted = mount(DatasourcesTab, {
    global: {
      plugins: [ElementPlus, [VueQueryPlugin, { queryClient }]],
      // 分页条 <pagination> 在 main.ts 里全局注册（与若依列表页同一个组件），这里照注册
      components: { Pagination }
    },
    attachTo: el!
  });
  await flushPromises();
  return mounted!;
}

/** 表格列里的按钮会在 el-table 的 .hidden-columns 里多渲染一份（不可见）——跳过 */
function visibleButtons(w: ReturnType<typeof mount>, text: string) {
  return w
    .findAll("button")
    .filter(
      b =>
        b.text().trim() === text && !b.element.closest(".hidden-columns")
    );
}

beforeEach(() => {
  localStorage.clear();
  localStorage.setItem("utopia.lang", "en");
  queryClient.clear();
  for (const f of Object.values(m)) f.mockReset();
  m.adminDataSources.mockResolvedValue({ data_sources: rows });
  m.dataSourceGrants.mockImplementation(async (id: string) => ({
    workspaces: grantsByWs.get(id) ?? []
  }));
  m.workspaces.mockResolvedValue([
    { id: "ws1", name: "演示工作区" },
    { id: "ws2", name: "第二个工作区" }
  ]);
  m.grantDataSource.mockResolvedValue({ ok: true });
});

afterEach(() => {
  mounted?.unmount();
  el?.remove();
  mounted = null;
  el = null;
});

describe("数据源「可用于」列（审查 C4：逐行自己的 grants）", () => {
  it("已授权的行显示工作区数，未授权的行显示「未授权」——互不串", async () => {
    const w = await mountTab();
    // 每一行都发起了自己的 grants 查询（原先只有开面板的那一条才查）
    expect(m.dataSourceGrants).toHaveBeenCalledWith("ds1");
    expect(m.dataSourceGrants).toHaveBeenCalledWith("ds2");
    expect(visibleButtons(w, S.settings.datasources.grantsCount(1))).toHaveLength(1);
    expect(visibleButtons(w, S.settings.datasources.grantsNoneShort)).toHaveLength(1);
  });

  it("点格子仍展开授权面板；面板里收回授权后，格子跟着刷回「未授权」", async () => {
    const w = await mountTab();
    await visibleButtons(w, S.settings.datasources.grantsCount(1))[0].trigger("click");
    await flushPromises();
    // 面板列出已授权的工作区（UDialog teleport 到 body，容器是 .dialog-panel；
    // teleport 的内容不在 wrapper 的 DOM 子树里，走 document 驱动）
    const dialog = document.querySelector(".dialog-panel");
    expect(dialog?.textContent).toContain("演示工作区");

    // 收回 ws1：芯片上的 × 是原生按钮（面板 mutate 成功后失效同一 queryKey 前缀）
    grantsByWs.set("ds1", []);
    m.revokeDataSource.mockResolvedValue({ ok: true, unmounted: 1 });
    const revoke = dialog!.querySelector(
      'button[aria-label="' + S.settings.datasources.grantRevoke + '"]'
    ) as HTMLElement;
    expect(revoke).toBeTruthy();
    revoke.click();
    await flushPromises();
    expect(m.revokeDataSource).toHaveBeenCalledWith("ds1", "ws1");
    // 格子从「1 个工作区」刷回「未授权」（此时两行都是未授权）
    expect(
      visibleButtons(w, S.settings.datasources.grantsNoneShort)
    ).toHaveLength(2);
    expect(
      visibleButtons(w, S.settings.datasources.grantsCount(1))
    ).toHaveLength(0);
  });
});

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

describe("数据源列表的「测试」：连不上的原因要弹出来（MP1 的界面半）", () => {
  it("后端回 {ok:false, error} → 把原因弹出来；连得上 → 不弹", async () => {
    const { seen, unsubscribe } = collectToasts();
    try {
      const reason =
        "这条密文是用别的密钥封的，无法开封；请重新录入凭据或轮换令牌后重试";
      m.adminTestDataSource.mockResolvedValue({ ok: false, error: reason });
      const w = await mountTab();
      await visibleButtons(w, S.settings.datasources.test)[0].trigger("click");
      await flushPromises();
      expect(m.adminTestDataSource).toHaveBeenCalledWith("ds1");
      expect(seen).toEqual([{ kind: "error", text: reason }]);

      // 连得上：只有状态列刷新，不弹东西
      seen.length = 0;
      m.adminTestDataSource.mockResolvedValue({ ok: true });
      await visibleButtons(w, S.settings.datasources.test)[1].trigger("click");
      await flushPromises();
      expect(m.adminTestDataSource).toHaveBeenLastCalledWith("ds2");
      expect(seen).toEqual([]);
    } finally {
      unsubscribe();
    }
  });
});
