/* 打字解锁的确认框（DangerConfirm）：解锁输入框的占位写明要输入什么，输对了红色按钮才可按；
   不要求打字的确认框没有输入框。占位做在组件里——要打字就得说清打什么，不逐页写文案。
   确认框传送（Teleport）到 body 下渲染，所以每例卸载干净，断言去 body 里找。 */
import { describe, it, expect, afterEach } from "vitest";
import { mount, type VueWrapper } from "@vue/test-utils";
import { nextTick } from "vue";
import ElementPlus from "element-plus";
import { DangerConfirm } from "@/components/knowledge/dialog";
import { S } from "@/i18n";

let mounted: VueWrapper | null = null;

function mountConfirm(props: Record<string, unknown>) {
  mounted = mount(DangerConfirm, {
    props: { title: "T", confirmLabel: "OK", cancelLabel: "Cancel", ...props },
    global: { plugins: [ElementPlus] }
  });
  return mounted;
}
afterEach(() => {
  mounted?.unmount();
  mounted = null;
});
const dialog = () => document.body.querySelector('[role="dialog"]') as HTMLElement;
const buttonNamed = (name: string) =>
  [...dialog().querySelectorAll("button")].find(b => (b.textContent ?? "").trim() === name) as HTMLButtonElement;

describe("DangerConfirm：打字解锁", () => {
  it("占位写明要输入的文本；输对之前确认键不可按，输对才可按并发出 confirm", async () => {
    const w = mountConfirm({ requireText: "acme" });
    await nextTick();
    const input = dialog().querySelector("input") as HTMLInputElement;
    expect(input.getAttribute("placeholder")).toBe(S.ui.typeToConfirm("acme"));
    expect(input.getAttribute("placeholder")).toContain("acme");
    expect(buttonNamed("OK").disabled).toBe(true);
    const box = w.findComponent({ name: "ElInput" });
    await box.setValue("wrong");
    expect(buttonNamed("OK").disabled).toBe(true);
    await box.setValue("acme");
    expect(buttonNamed("OK").disabled).toBe(false);
    await buttonNamed("OK").click();
    expect(w.emitted("confirm")).toHaveLength(1);
  });

  it("不要求打字：没有输入框，确认键直接可按", async () => {
    mountConfirm({});
    await nextTick();
    expect(dialog().querySelector("input")).toBeNull();
    expect(buttonNamed("OK").disabled).toBe(false);
  });

  it("给了 hint：标题下显示那一句；不给就只有标题", async () => {
    mountConfirm({ hint: "One sentence." });
    await nextTick();
    expect(dialog().textContent).toContain("One sentence.");
    mounted!.unmount();
    mountConfirm({});
    await nextTick();
    expect(dialog().textContent).toContain("T");
    expect(dialog().textContent).not.toContain("One sentence.");
  });
});
