/* 页头的统计并进标题行（2026-12-15 用户走查：知识文库 / 知识审核两页的统计卡太占位置，
   表格被压到半屏以下）。钉住结构：统计是页头的元信息（meta 插槽），渲染在标题后面、
   与标题同在 .page-header-lead 里，不再单独占一行；不给 meta 的页面不多出空位。 */
import { describe, it, expect } from "vitest";
import { mount } from "@vue/test-utils";
import PageHeader from "@/components/PageHeader/index.vue";

describe("页头：统计是标题后的元信息，不单独占行", () => {
  it("meta 插槽渲染在标题后面，与标题同一个 lead；动作区照旧在右侧", () => {
    const w = mount(PageHeader, {
      props: { title: "文库" },
      slots: {
        meta:
          '<span class="page-stat"><span class="page-stat-value">51</span>文档</span>' +
          '<span class="page-stat"><span class="page-stat-value">10</span>文本块</span>',
        extra: '<button>上传文件</button>'
      }
    });
    expect(w.find(".page-header-lead > .page-title").text()).toBe("文库");
    const stats = w.findAll(".page-header-lead > .page-header-meta .page-stat");
    expect(stats.map(s => s.text())).toEqual(["51文档", "10文本块"]);
    expect(w.find(".page-header > .page-header-extra button").text()).toBe("上传文件");
  });

  it("不给 meta、不给 extra 的页面：两块都不渲染", () => {
    const w = mount(PageHeader, { props: { title: "设置" } });
    expect(w.find(".page-header-meta").exists()).toBe(false);
    expect(w.find(".page-header-extra").exists()).toBe(false);
    expect(w.find(".page-header-lead > .page-title").text()).toBe("设置");
  });
});
