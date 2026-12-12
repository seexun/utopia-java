// 代开账号的请求体带上当前工作区（审查跟进）：建账号接口 POST /v1/admin/users
// 把新成员加进 workspace_id 指的工作区，而这张表显示的是**当前工作区**的名单——
// 请求体不带它时后端落进最早建的那个工作区，管理员在别的工作区里建完人看不到。
// 断言：记着的工作区（不是列表第一个）进请求体；解析不出工作区时入口按钮禁用。
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises } from "@vue/test-utils";
import { createRouter, createMemoryHistory, type Router } from "vue-router";
import { VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { queryClient } from "@/store/knowledge/query";
import { store as globalPinia } from "@/store/knowledge";
import MembersTab from "@/views/jknow/knowledge/admin/members-tab.vue";
import Pagination from "@/components/Pagination/index.vue";
import { S } from "@/i18n";

const m = vi.hoisted(() => ({
  workspaces: vi.fn(),
  members: vi.fn(),
  orgUsers: vi.fn(),
  setMemberRole: vi.fn(),
  removeMember: vi.fn(),
  adminCreateUser: vi.fn(),
  deactivatedUsers: vi.fn(),
  adminDeactivateUser: vi.fn(),
  adminReactivateUser: vi.fn(),
  me: vi.fn(),
  kbs: vi.fn(),
  createKb: vi.fn()
}));
vi.mock("@/api/knowledge/workspaces", () => ({
  workspaces: m.workspaces,
  members: m.members,
  orgUsers: m.orgUsers,
  setMemberRole: m.setMemberRole,
  removeMember: m.removeMember
}));
vi.mock("@/api/knowledge/admin", () => ({
  adminCreateUser: m.adminCreateUser,
  deactivatedUsers: m.deactivatedUsers,
  adminDeactivateUser: m.adminDeactivateUser,
  adminReactivateUser: m.adminReactivateUser
}));
vi.mock("@/api/knowledge/auth", () => ({
  me: m.me,
  login: vi.fn(),
  logout: vi.fn(),
  register: vi.fn(),
  updateMe: vi.fn(),
  changePassword: vi.fn(),
  oidcStatus: vi.fn(),
  oidcMe: vi.fn(),
  oidcUnlinkMe: vi.fn()
}));
vi.mock("@/api/knowledge/kbs", () => ({
  kbs: m.kbs,
  createKb: m.createKb
}));

let mounted: ReturnType<typeof mount> | null = null;
let el: HTMLElement | null = null;
let router: Router | null = null;

async function mountMembers() {
  router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/admin/members", component: MembersTab as never },
      { path: "/:pathMatch(.*)*", component: { template: "<div/>" } }
    ]
  });
  el = document.createElement("div");
  document.body.appendChild(el);
  await router.push("/admin/members");
  await router.isReady();
  mounted = mount(MembersTab, {
    global: {
      plugins: [ElementPlus, globalPinia, router, [VueQueryPlugin, { queryClient }]],
      // 分页条 <pagination> 在 main.ts 里全局注册（与若依列表页同一个组件），这里照注册
      components: { Pagination }
    },
    attachTo: el!
  });
  await flushPromises();
  return mounted!;
}

/** 代开账号弹窗是 el-dialog（append-to-body）。jsdom 没有布局（getClientRects
 *  恒空），可见性过滤不可用——append-to-body 的弹窗后开的插在后面，取最后一个 */
function dialogEl() {
  const dialogs = Array.from(
    document.querySelectorAll(".el-dialog")
  ) as HTMLElement[];
  return dialogs.length ? dialogs[dialogs.length - 1] : null;
}

/** 弹窗已关：el-dialog 关闭后 overlay display:none（DOM 可能保留） */
function dialogClosed() {
  const overlay = dialogEl()?.closest(".el-overlay") as HTMLElement | null;
  return overlay === null || overlay.style.display === "none";
}

function headerBtn(w: ReturnType<typeof mount>, label: string) {
  const btn = w
    .findAll("button")
    .find(b => b.text().includes(label) && !b.element.closest(".hidden-columns"));
  expect(btn, `按钮「${label}」不存在`).toBeTruthy();
  return btn!;
}

beforeEach(() => {
  localStorage.clear();
  localStorage.setItem("utopia.lang", "en");
  queryClient.clear();
  // pinia 全局单例（utopia-kb）：记着的工作区是 ws2——列表里还有更早建的 ws1，
  // 请求体必须带**当前**的 ws2 而不是最早的那个
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  (globalPinia.state.value as any)["utopia-kb"] = {
    kbId: "",
    workspaceId: "ws2",
    kbDetail: null,
    loading: false
  };
  for (const f of Object.values(m)) f.mockReset();
  m.workspaces.mockResolvedValue([
    { id: "ws1", name: "默认工作区" },
    { id: "ws2", name: "演示工作区" }
  ]);
  m.members.mockResolvedValue([
    { user_id: "u1", email: "a@b.c", display_name: "A", role: "editor" }
  ]);
  m.orgUsers.mockResolvedValue([]);
  m.deactivatedUsers.mockResolvedValue([]);
  m.me.mockResolvedValue({ id: "u9", email: "admin", display_name: "Admin", is_admin: true });
  m.kbs.mockResolvedValue([{ id: "kb1", name: "General" }]);
  m.adminCreateUser.mockResolvedValue({ user: { id: "u-new" } });
});

afterEach(() => {
  mounted?.unmount();
  el?.remove();
  mounted = null;
  el = null;
  router = null;
  document.body.innerHTML = "";
});

describe("代开账号：请求体带当前工作区", () => {
  it("表单填齐保存 → workspace_id 是记着的 ws2（不是最早建的 ws1），其余字段照旧", async () => {
    const w = await mountMembers();
    await headerBtn(w, S.settings.newUser).trigger("click");
    await flushPromises();
    expect(dialogEl()).toBeTruthy();

    // 弹窗里三个输入框：账号(email) / 显示名 / 初始密码（角色是 select，默认 editor）
    const inputs = dialogEl()!.querySelectorAll("input.el-input__inner");
    expect(inputs.length).toBe(3);
    const set = (i: number, v: string) => {
      const inp = inputs[i] as HTMLInputElement;
      inp.value = v;
      inp.dispatchEvent(new Event("input", { bubbles: true }));
    };
    set(0, "new.guy@b.c");
    set(1, "New Guy");
    set(2, "init-pass-123");
    await flushPromises();

    const saveBtn = Array.from(dialogEl()!.querySelectorAll("button")).find(
      b => b.textContent?.trim() === (S.settings.createUserBtn as string)
    ) as HTMLButtonElement;
    expect(saveBtn.disabled).toBe(false);
    saveBtn.click();
    await flushPromises();

    expect(m.adminCreateUser).toHaveBeenCalledTimes(1);
    expect(m.adminCreateUser).toHaveBeenCalledWith({
      email: "new.guy@b.c",
      display_name: "New Guy",
      password: "init-pass-123",
      role: "editor",
      workspace_id: "ws2"
    });
    // 成了：弹窗关、成员名单失效重取（显示的是当前工作区的表）
    expect(dialogClosed()).toBe(true);
    expect(m.members).toHaveBeenCalledTimes(2);
    expect(m.members).toHaveBeenCalledWith("ws2");
  });

  it("解析不出工作区：入口按钮禁用（弹窗打不开、nuValid 恒假）", async () => {
    m.workspaces.mockResolvedValue([]);
    const w = await mountMembers();
    const btn = headerBtn(w, S.settings.newUser);
    expect(btn.attributes("disabled")).toBeDefined();
    await btn.trigger("click");
    await flushPromises();
    expect(dialogEl()).toBeNull();
  });
});
