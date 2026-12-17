/* 本体版本面板（本体页左栏「本体版本」）：版本表（序号、说明、类 / 关系 / 属性、发布人、时间、
   下载 / 对比 / 恢复）、发布对话框、对比对话框（两版之间新增 / 删除 / 改动逐项列出）、
   恢复对话框（先出预览，确认后落库）。对话框传送（Teleport）到 body 下，断言去 body 里找。
   本体页的接线（左栏入口、主区渲染）用源码文本钉住。 */
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount, flushPromises, type VueWrapper } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { VersionsPanel } from "@/views/jknow/knowledge/ontology/versions-panel";
import type {
  OntologyCompare,
  OntologyRestorePreview,
  OntologyVersion,
  PlannedItem
} from "@/api/knowledge/types";
import { S } from "@/i18n";

const m = vi.hoisted(() => ({
  list: vi.fn(),
  publish: vi.fn(),
  compare: vi.fn(),
  preview: vi.fn(),
  restore: vi.fn(),
  download: vi.fn(),
  toastSuccess: vi.fn(),
  toastError: vi.fn()
}));
vi.mock("@/api/knowledge/versions", () => ({
  ontologyVersions: m.list,
  publishOntologyVersion: m.publish,
  compareOntologyVersions: m.compare,
  ontologyRestorePreview: m.preview,
  restoreOntologyVersion: m.restore,
  downloadOntologyVersion: m.download
}));
vi.mock("@/domain/toast", () => ({
  toast: { success: m.toastSuccess, error: m.toastError }
}));

const AT = "2026-12-17T01:00:00Z";

const version = (over: Partial<OntologyVersion> = {}): OntologyVersion => ({
  id: "ver-1",
  seq: 1,
  ref: "v1",
  note: "初版",
  sha256: "abc",
  created_by: "u-1",
  created_by_name: "张三",
  created_at: AT,
  counts: { classes: 3, relations: 2, attributes: 2 },
  ...over
});
const V2 = version({ id: "ver-2", seq: 2, ref: "v2", note: "" });

const item = (key: string, disposition: PlannedItem["disposition"]): PlannedItem => ({
  iri: `http://ex/v#${key}`,
  key,
  label: key,
  has_description: false,
  disposition
});

let mounted: VueWrapper | null = null;
let queryClient: QueryClient | null = null;

function mountPanel(props: Record<string, unknown> = {}) {
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  mounted = mount(VersionsPanel, {
    props: { kbId: "kb1", canEdit: true, ...props },
    global: {
      plugins: [ElementPlus, [VueQueryPlugin, { queryClient }]]
    }
  });
  return mounted;
}

const byId = (id: string) => mounted!.find(`[data-testid="${id}"]`);
const all = (id: string) => mounted!.findAll(`[data-testid="${id}"]`);
const text = () => mounted!.text();
const rowButton = (seq: number, id: string) =>
  mounted!.find(`[data-testid="version-row"][data-seq="${seq}"] [data-testid="${id}"]`);
/** 传送到 body 下的那扇对话框 */
const dialog = () => document.body.querySelector('[role="dialog"]') as HTMLElement | null;
const dialogButton = (label: string) =>
  [...(dialog()?.querySelectorAll("button") ?? [])].find(
    b => (b.textContent ?? "").trim() === label
  ) as HTMLButtonElement | undefined;
async function click(target: unknown) {
  expect(target, "要点的元素存在").toBeTruthy();
  await (target as { trigger(e: string): Promise<void> }).trigger("click");
}
async function clickNative(target: unknown) {
  expect(target, "要点的元素存在").toBeTruthy();
  (target as HTMLElement).dispatchEvent(new Event("click"));
  await flushPromises();
}

beforeEach(() => {
  localStorage.clear();
  localStorage.setItem("utopia.lang", "zh");
  vi.clearAllMocks();
  m.list.mockResolvedValue([V2, version()]);
});
afterEach(() => {
  mounted?.unmount();
  mounted = null;
  queryClient?.clear();
  document.body.innerHTML = "";
});

describe("本体版本面板", () => {
  it("版本表：新的在前，一行是一版（序号、说明、规模、发布人、时间）", async () => {
    mountPanel();
    await flushPromises();
    const rows = all("version-row");
    expect(rows).toHaveLength(2);
    expect(rows[0].attributes("data-seq")).toBe("2");
    expect(rows[0].text()).toContain("v2");
    expect(rows[0].text()).toContain("3 · 2 · 2");
    expect(rows[0].text()).toContain("张三");
    expect(rows[1].text()).toContain("初版");
    expect(byId("versions-empty").exists()).toBe(false);
    expect(m.list).toHaveBeenCalledWith("kb1");
  });

  it("还没有版本：说一句；发布照给", async () => {
    m.list.mockResolvedValue([]);
    mountPanel();
    await flushPromises();
    expect(text()).toContain(S.ontology.versionsEmpty);
    expect(byId("versions-table").exists()).toBe(false);
    expect((byId("versions-publish").element as HTMLButtonElement).disabled).toBe(false);
  });

  it("只读成员：发布按钮禁用，行里没有「恢复」", async () => {
    mountPanel({ canEdit: false });
    await flushPromises();
    expect((byId("versions-publish").element as HTMLButtonElement).disabled).toBe(true);
    expect(all("version-restore")).toHaveLength(0);
    expect(all("version-download")).toHaveLength(2);
    expect(all("version-compare")).toHaveLength(2);
  });

  it("发布：对话框里填一句说明，确认后发布并重取列表", async () => {
    mountPanel();
    await flushPromises();
    await click(byId("versions-publish"));
    await flushPromises();
    expect(dialog()).not.toBeNull();
    const textarea = dialog()!.querySelector("textarea") as HTMLTextAreaElement;
    const setter = Object.getOwnPropertyDescriptor(
      HTMLTextAreaElement.prototype,
      "value"
    )!.set!;
    setter.call(textarea, "  改了名字  ");
    textarea.dispatchEvent(new Event("input"));
    await flushPromises();
    m.publish.mockImplementation(async (_kb: string, note: string) => {
      m.list.mockResolvedValue([version({ id: "ver-3", seq: 3, ref: "v3", note }), V2, version()]);
      return version({ id: "ver-3", seq: 3, ref: "v3", note });
    });
    await clickNative(dialogButton(S.ontology.versionPublish));
    await flushPromises();
    expect(m.publish).toHaveBeenCalledWith("kb1", "改了名字");
    expect(dialog()).toBeNull();
    expect(all("version-row")).toHaveLength(3);
    expect(all("version-row")[0].text()).toContain("改了名字");
  });

  it("发布失败：措辞交给 toast，对话框留在原地", async () => {
    m.publish.mockRejectedValue(new Error("库正忙"));
    mountPanel();
    await flushPromises();
    await click(byId("versions-publish"));
    await flushPromises();
    await clickNative(dialogButton(S.ontology.versionPublish));
    await flushPromises();
    expect(m.toastError).toHaveBeenCalledWith("库正忙");
    expect(dialog()).not.toBeNull();
  });

  it("下载：按选的格式取那一版", async () => {
    m.download.mockResolvedValue(undefined);
    mountPanel();
    await flushPromises();
    await click(rowButton(1, "version-download"));
    await flushPromises();
    expect(m.download).toHaveBeenCalledWith("kb1", "ver-1", "ttl");
  });

  it("对比：默认拿这一版与当前比；新增 / 删除 / 改动逐项列出，改动写明从什么改成什么", async () => {
    const diff: OntologyCompare = {
      a: { ref: "v1" },
      b: { ref: "current" },
      added: [{ id: "relation:code", iri: "urn:x:relation:code", key: "code", kind: "attribute", label: "code" }],
      removed: [],
      changed: [
        {
          id: "http://ex/v#ceo",
          iri: "http://ex/v#ceo",
          key: "ceo",
          kind: "relation",
          label: "ceo",
          changes: [
            { field: "functional", from: "true", to: "false" },
            { field: "temporal", from: "state", to: "event" }
          ]
        }
      ],
      counts: { added: 1, removed: 0, changed: 1 }
    };
    m.compare.mockResolvedValue(diff);
    mountPanel();
    await flushPromises();
    await click(rowButton(1, "version-compare"));
    await flushPromises();
    expect(m.compare).toHaveBeenCalledWith("kb1", "ver-1", "current");
    const body = dialog()!.textContent ?? "";
    expect(body).toContain(S.ontology.versionCompareTitle);
    expect(body).toContain(S.ontology.versionAdded(1));
    expect(body).toContain(S.ontology.versionChanged(1));
    expect(body).not.toContain(S.ontology.versionRemoved(0));
    expect(body).toContain(S.ontology.versionKind.attribute);
    expect(body).toContain(S.ontology.versionField.functional);
    expect(body).toContain("true → false");
    expect(body).toContain(S.ontology.versionField.temporal);
    expect(body).toContain("state → event");
    expect(dialog()!.querySelectorAll('[data-testid="version-term-added"]')).toHaveLength(1);
    expect(dialog()!.querySelectorAll('[data-testid="version-change"]')).toHaveLength(2);
  });

  it("对比：两版没有差别时只说一句", async () => {
    m.compare.mockResolvedValue({
      a: { ref: "v1" },
      b: { ref: "current" },
      added: [],
      removed: [],
      changed: [],
      counts: { added: 0, removed: 0, changed: 0 }
    });
    mountPanel();
    await flushPromises();
    await click(rowButton(2, "version-compare"));
    await flushPromises();
    expect(m.compare).toHaveBeenCalledWith("kb1", "ver-2", "current");
    expect(dialog()!.textContent).toContain(S.ontology.versionNoDiff);
  });

  it("恢复：先出预览（新建几条、更新几条、各是哪些项），确认后落库并重取", async () => {
    const preview: OntologyRestorePreview = {
      format: "turtle",
      triples: 12,
      classes: [item("company", "update")],
      relations: [item("ceo", "update"), item("made_by", "create")],
      // 内建属性在快照里，计划写成「已对齐」：恢复不动它，对话框不列也不数
      attributes: [item("founded", "update"), item("known_as", "aligned")],
      unprojected: [],
      classes_without_description: 0,
      functional_relations: 0,
      version: version()
    };
    m.preview.mockResolvedValue(preview);
    m.restore.mockResolvedValue({
      import_id: "imp-9",
      version: version(),
      status: "done",
      summary: {}
    });
    mountPanel();
    await flushPromises();
    await click(rowButton(1, "version-restore"));
    await flushPromises();
    expect(m.preview).toHaveBeenCalledWith("kb1", "ver-1");
    const counts = dialog()!.querySelector('[data-testid="version-restore-counts"]');
    expect(counts?.textContent).toContain(`${S.ontology.versionToCreate} 1`);
    expect(counts?.textContent).toContain(`${S.ontology.versionToUpdate} 3`);
    expect(
      dialog()!.querySelectorAll('[data-testid="version-restore-item"][data-disposition="create"]')
    ).toHaveLength(1);
    expect(
      dialog()!.querySelectorAll('[data-testid="version-restore-item"][data-disposition="update"]')
    ).toHaveLength(3);
    expect(
      dialog()!.querySelectorAll('[data-testid="version-restore-item"][data-disposition="aligned"]')
    ).toHaveLength(0);
    expect((dialogButton(S.ontology.versionRestore) as HTMLButtonElement).disabled).toBe(false);
    await clickNative(dialogButton(S.ontology.versionRestore));
    await flushPromises();
    expect(m.restore).toHaveBeenCalledWith("kb1", "ver-1");
    expect(m.toastSuccess).toHaveBeenCalledWith(S.ontology.versionRestoreDone);
    expect(dialog()).toBeNull();
    expect(m.list).toHaveBeenCalledTimes(2);
  });

  it("恢复：预览里一条都没有时确认按钮禁用", async () => {
    m.preview.mockResolvedValue({
      format: "turtle",
      triples: 3,
      classes: [item("company", "key_taken")],
      relations: [],
      attributes: [],
      unprojected: [],
      classes_without_description: 0,
      functional_relations: 0,
      version: version()
    });
    mountPanel();
    await flushPromises();
    await click(rowButton(1, "version-restore"));
    await flushPromises();
    expect((dialogButton(S.ontology.versionRestore) as HTMLButtonElement).disabled).toBe(true);
  });

  it("本体页接上了：左栏入口、主区渲染、接管主区的那一组", () => {
    const source = readFileSync(
      join(__dirname, "../src/views/jknow/knowledge/ontology/index.vue"),
      "utf-8"
    );
    expect(source).toContain('import { VersionsPanel } from "./versions-panel"');
    expect(source).toContain(`sel = { kind: 'versions' }`);
    expect(source).toContain("S.ontology.versionsShort");
    expect(source).toContain(`sel?.kind === 'versions'`);
    expect(source).toContain("<VersionsPanel");
    expect(source).toContain(`sel.value?.kind === "versions"`);
  });
});
