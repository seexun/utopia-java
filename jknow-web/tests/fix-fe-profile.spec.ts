// 个人资料页修复的挂载型测试（审查 CH1 + CH2 家族）：
// - CH1：「显示名」曾绑在只有 getter 的 computed 上——敲字回弹、保存恒禁用。
//   这里断言输入进得去、保存可点、保存成功后若依会话 store 的昵称同步（顶栏
//   头像昵称不用刷新就跟着变）；
// - CH2：新密码上限 20（后端口令域 5–20，界面提示 8–20 位）——超长时保存钮禁用；
// - 密码规则工具（用户管理 / 注册共用的 usePasswordRule）下限与后端一致（5–20）。
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises } from "@vue/test-utils";
import ElementPlus from "element-plus";
import { VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia, setActivePinia } from "pinia";
import Profile from "@/views/jknow/knowledge/account/profile.vue";
import { usePasswordRule } from "@/utils/passwordRule";
import useUserStore from "@/store/modules/user";
import { S } from "@/i18n";

const { meMock, updateMeMock, changePwMock } = vi.hoisted(() => ({
  meMock: vi.fn(),
  updateMeMock: vi.fn(),
  changePwMock: vi.fn()
}));
vi.mock("@/api/knowledge/auth", () => ({
  me: meMock,
  updateMe: updateMeMock,
  changePassword: changePwMock,
  oidcMe: vi.fn().mockResolvedValue({ enabled: false, linked: false }),
  oidcUnlinkMe: vi.fn(),
  login: vi.fn(),
  register: vi.fn(),
  logout: vi.fn(),
  oidcStatus: vi.fn()
}));
vi.mock("@/utils/message", () => ({ message: vi.fn() }));

let meState = { display_name: "旧名字", email: "admin", id: "1" };

function meUser() {
  return {
    id: meState.id,
    org_id: "",
    email: meState.email,
    display_name: meState.display_name,
    is_admin: false,
    created_at: ""
  };
}

async function mountProfile() {
  const wrapper = mount(Profile, {
    global: {
      plugins: [ElementPlus, createPinia(), [VueQueryPlugin, { queryClient: undefined as never }]]
    }
  });
  await flushPromises();
  return wrapper;
}

/** 三个输入框的顺序：显示名、当前密码、新密码 */
function inputs(wrapper: Awaited<ReturnType<typeof mountProfile>>) {
  return wrapper.findAll("input");
}

function buttonOf(wrapper: Awaited<ReturnType<typeof mountProfile>>, label: string) {
  const btn = wrapper.findAll("button").find(b => b.text().includes(label));
  expect(btn, `找不到按钮 ${label}`).toBeTruthy();
  return btn!;
}

beforeEach(() => {
  meState = { display_name: "旧名字", email: "admin", id: "1" };
  meMock.mockReset().mockImplementation(async () => meUser());
  updateMeMock.mockReset();
  changePwMock.mockReset();
  setActivePinia(createPinia());
});

afterEach(() => {
  document.body.innerHTML = "";
});

describe("个人资料：显示名可编辑（审查 CH1）", () => {
  it("敲字进得去（只读 computed 的回弹不再复现），保存钮随之解禁", async () => {
    const wrapper = await mountProfile();
    const nameInput = inputs(wrapper)[0];
    expect((nameInput.element as HTMLInputElement).value).toBe("旧名字");
    // 没改之前保存禁用
    expect(buttonOf(wrapper, S.account.save).attributes("disabled")).toBeDefined();

    await nameInput.setValue("新名字");
    expect((nameInput.element as HTMLInputElement).value).toBe("新名字");
    expect(buttonOf(wrapper, S.account.save).attributes("disabled")).toBeUndefined();
  });

  it("保存成功：updateMe 收到新名、草稿复位、顶栏昵称（userStore.nickName）同步", async () => {
    const wrapper = await mountProfile();
    await inputs(wrapper)[0].setValue("新名字");
    // 服务端收下并返回刷新后的 me
    updateMeMock.mockImplementation(async (n: string) => {
      meState = { ...meState, display_name: n };
      return meUser();
    });
    await buttonOf(wrapper, S.account.save).trigger("click");
    await flushPromises();

    expect(updateMeMock).toHaveBeenCalledWith("新名字");
    // userStore 面向顶栏：不用整页刷新，昵称就得是新值
    expect(useUserStore().nickName).toBe("新名字");
    // 草稿复位后显示的仍是服务端值
    expect((inputs(wrapper)[0].element as HTMLInputElement).value).toBe("新名字");
    expect(buttonOf(wrapper, S.account.save).attributes("disabled")).toBeDefined();
  });
});

describe("个人资料：新密码 8–20 位（审查 CH2）", () => {
  async function setPasswords(cur: string, next: string) {
    const wrapper = await mountProfile();
    const [curInput, nextInput] = inputs(wrapper).slice(1, 3);
    await curInput.setValue(cur);
    await nextInput.setValue(next);
    return buttonOf(wrapper, S.account.changePassword);
  }

  it("8 位解禁、21 位禁用（此前没有上限）", async () => {
    expect(
      (await setPasswords("old-pass", "12345678")).attributes("disabled")
    ).toBeUndefined();
    const long = (await setPasswords("old-pass", "x".repeat(21))).attributes(
      "disabled"
    );
    expect(long).toBeDefined();
  });
});

describe("usePasswordRule：长度口径与后端一致（5–20）", () => {
  it("三条校验器下限 5、上限 20", () => {
    const { pwdValidator, infoPwdValidator, registerPwdValidator } =
      usePasswordRule();
    for (const rules of [
      pwdValidator.value,
      infoPwdValidator.value,
      registerPwdValidator.value
    ]) {
      const len = rules.find(r => "min" in r) as { min: number; max: number };
      expect(len.min).toBe(5);
      expect(len.max).toBe(20);
    }
  });
});
