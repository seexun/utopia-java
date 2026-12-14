<!-- 模型配置页本体（对照旧仓 Settings.tsx 的 models 页签）：对话 / 向量 / 文档识别（OCR）/
     录音转写四套端点。2026-12-14 交互重做（用户走查：交互不太好），布局与「知识库设置」
     页同款的两栏——左栏四套各一项、带状态；右栏只有选中那一套的表单，底部一条操作栏。
     - 测试连接测**屏幕上**的值，不用先保存（POST /settings/{kind}/test）；密钥留空 = 用已保存的
     - 「有没有改动」按表单与已保存值的差别算（differs），不靠输入事件；换一套再回来，没存的
       修改还在
     - 保存后重新拉取设置时只回填没改动的套——不再冲掉别的套没存的修改
     - 主卡 PUT 仍是整体替换：底子取服务端那份、只把这一套的字段盖上去
     - 密钥配过后只显示末 4 位，点「更换」才出现输入框
     - 服务商下拉 = 预设，只填自己这一套的接口地址与模型；地址对得上显示哪家，否则「自定义」
     - OCR / 转写的读取执行器 Java 版尚未迁移：配置可存，但文档处理流程不使用——左栏标
       「未接通」、表单上方如实说明；转写没有可测的东西，不给测试入口（后端恒回 unsupported）
     - 离开页面时有没保存的修改，先确认 -->
<script setup lang="ts">
import { ref, reactive, computed, watch, onBeforeUnmount } from "vue";
import { onBeforeRouteLeave } from "vue-router";
import { ElMessageBox } from "element-plus";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import ChatIcon from "~icons/lucide/message-square-text";
import EmbedIcon from "~icons/lucide/boxes";
import OcrIcon from "~icons/lucide/scan-text";
import TranscribeIcon from "~icons/lucide/audio-lines";
import WarnIcon from "~icons/lucide/triangle-alert";
import ChevronDownIcon from "~icons/lucide/chevron-down";
import {
  settings as settingsApi,
  saveSettings,
  saveOcrSettings,
  saveTranscribeSettings,
  testSettings,
  testSetting,
  type SettingKind,
  type SettingTestResult
} from "@/api/knowledge/workspaces";
import type { LlmSettingsView } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { toast } from "@/domain/toast";
import { useKbContext } from "@/composables/useKbContext";

type Kind = SettingKind;
const KINDS: Kind[] = ["chat", "embed", "ocr", "transcribe"];
const EFFORTS = ["", "none", "minimal", "low", "medium", "high"];
/** 服务商下拉里「哪家的地址都对不上」的那一项：只用来显示当前状态，选不了 */
const CUSTOM = "custom";

/** 服务商预设（对照旧仓 Settings.tsx 的 PRESETS 逐值同源）：[接口地址, 模型]。
 *  选中只填**自己这一套**的两项；没有向量档的（DeepSeek）不出现在向量那套的下拉里 */
const PRESETS: Record<string, Partial<Record<Kind, [string, string]>>> = {
  DeepSeek: { chat: ["https://api.deepseek.com/v1", "deepseek-chat"] },
  SiliconFlow: {
    chat: ["https://api.siliconflow.cn/v1", "deepseek-ai/DeepSeek-V3"],
    embed: ["https://api.siliconflow.cn/v1", "BAAI/bge-m3"]
  },
  "Qwen (DashScope)": {
    chat: ["https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus"],
    embed: ["https://dashscope.aliyuncs.com/compatible-mode/v1", "text-embedding-v3"]
  },
  Ollama: {
    chat: ["http://localhost:11434/v1", "qwen2.5:7b"],
    embed: ["http://localhost:11434/v1", "bge-m3"]
  },
  OpenAI: {
    chat: ["https://api.openai.com/v1", "gpt-4o-mini"],
    embed: ["https://api.openai.com/v1", "text-embedding-3-small"]
  }
};
const PLACEHOLDER: Record<Kind, [string, string]> = {
  chat: ["https://api.deepseek.com/v1", "deepseek-chat"],
  embed: ["https://api.siliconflow.cn/v1", "BAAI/bge-m3"],
  ocr: ["", ""],
  transcribe: ["", ""]
};

/** 一套的表单。四套共用一个形状——用不到的项留空、不提交 */
type Form = {
  base_url: string;
  model: string;
  /** 只在「更换密钥」时有值；留空 = 保留已保存的密钥 */
  api_key: string;
  /** 仅对话 */
  reasoning_effort: string;
  /** 仅 OCR：mineru | ark */
  provider: string;
  /** 仅 OCR */
  backend: string;
};
const emptyForm = (): Form => ({
  base_url: "",
  model: "",
  api_key: "",
  reasoning_effort: "",
  provider: "mineru",
  backend: ""
});

/** 服务端视图里密钥的两项：是否已配、末 4 位 */
const KEY_FIELD = {
  chat: { has: "has_chat_key", hint: "chat_api_key_hint" },
  embed: { has: "has_embed_key", hint: "embed_api_key_hint" },
  ocr: { has: "has_ocr_key", hint: "ocr_api_key_hint" },
  transcribe: { has: "has_transcribe_key", hint: "transcribe_api_key_hint" }
} as const;

function fromView(kind: Kind, d: LlmSettingsView): Form {
  switch (kind) {
    case "chat":
      return {
        ...emptyForm(),
        base_url: d.chat_base_url ?? "",
        model: d.chat_model ?? "",
        reasoning_effort: d.chat_reasoning_effort ?? ""
      };
    case "embed":
      return { ...emptyForm(), base_url: d.embed_base_url ?? "", model: d.embed_model ?? "" };
    case "ocr":
      return {
        ...emptyForm(),
        provider: d.ocr_provider ?? "mineru",
        base_url: d.ocr_base_url ?? "",
        backend: d.ocr_backend ?? "",
        model: d.ocr_model ?? ""
      };
    case "transcribe":
      return {
        ...emptyForm(),
        base_url: d.transcribe_base_url ?? "",
        model: d.transcribe_model ?? ""
      };
  }
}

// 工作区经 useKbContext 解析（记忆优先，否则列表第一个）：刷新、新标签页直开也取得到
const { workspace } = useKbContext();
const workspaceId = computed(() => workspace.value?.id);
const queryClient = useQueryClient();

const settings = useQuery({
  queryKey: computed(() => ["settings", workspaceId.value]),
  queryFn: () => settingsApi(workspaceId.value!),
  enabled: computed(() => !!workspaceId.value)
});
const view = computed(() => settings.data.value);

// 下面几个容器都显式标类型：global.d.ts 对 vue 是替换式声明，reactive/ref 的返回是 any
const forms: Record<Kind, Form> = reactive({
  chat: emptyForm(),
  embed: emptyForm(),
  ocr: emptyForm(),
  transcribe: emptyForm()
});
/** 每一套的表单最后一次回填时服务端给的值——「有没有改动」跟它比 */
const baseline: Record<Kind, Form | null> = reactive({
  chat: null,
  embed: null,
  ocr: null,
  transcribe: null
});
/** 正在更换密钥的套：已配密钥时输入框不出现，点「更换」才出来 */
const rekeying: Record<Kind, boolean> = reactive({
  chat: false,
  embed: false,
  ocr: false,
  transcribe: false
});

/** 这一套的表单与回填时那份已保存的值有没有差别（密钥：输入了新的才算改） */
function differs(kind: Kind, f: Form, base: Form): boolean {
  return (
    f.base_url.trim() !== base.base_url ||
    f.model.trim() !== base.model ||
    f.backend.trim() !== base.backend ||
    f.provider !== base.provider ||
    (kind === "chat" && f.reasoning_effort !== base.reasoning_effort) ||
    f.api_key.trim() !== ""
  );
}
const dirty = computed(() => {
  const out: Record<Kind, boolean> = { chat: false, embed: false, ocr: false, transcribe: false };
  for (const k of KINDS) {
    const base = baseline[k];
    out[k] = !!base && differs(k, forms[k], base);
  }
  return out;
});

/** 刚保存完的那一套：重新拉取后照服务端值回填（输入过的密钥随之清掉） */
let syncing: Kind | null = null;
watch(
  () => settings.data.value,
  d => {
    if (!d) return;
    for (const k of KINDS) {
      // 有没存的修改的套不动——保存别的套会重新拉取，不能把这里的修改冲掉
      if (baseline[k] && differs(k, forms[k], baseline[k]) && syncing !== k) continue;
      Object.assign(forms[k], fromView(k, d));
      rekeying[k] = false;
      baseline[k] = fromView(k, d);
    }
    syncing = null;
  },
  { immediate: true }
);

const hasKey = (kind: Kind) => !!view.value?.[KEY_FIELD[kind].has];
const keyHint = (kind: Kind) => view.value?.[KEY_FIELD[kind].hint] ?? "";

/* ---------- 左栏：选哪一套、各自的状态 ---------- */
const selected = ref<Kind>("chat");
const form = computed(() => forms[selected.value]);

const ICON = { chat: ChatIcon, embed: EmbedIcon, ocr: OcrIcon, transcribe: TranscribeIcon };
const label = (kind: Kind) =>
  ({ chat: S.models.chat, embed: S.models.embed, ocr: S.models.ocr, transcribe: S.models.transcribe })[
    kind
  ];
const note = (kind: Kind) =>
  ({
    chat: S.models.chatNote,
    embed: S.models.embedNote,
    ocr: S.models.ocrNote,
    transcribe: S.models.transcribeNote
  })[kind];
/** 读取执行器尚未迁移的两套：表单上方如实说明 */
const notWiredNote = (kind: Kind) =>
  kind === "ocr"
    ? S.models.ocrNotWired
    : kind === "transcribe"
      ? S.models.transcribeNotWired
      : "";

type Status = "ok" | "fail" | "configured" | "none" | "unsaved";
const STATUS_TEXT: Record<Status, () => string> = {
  ok: () => S.models.statusOk,
  fail: () => S.models.statusFail,
  configured: () => S.models.statusConfigured,
  none: () => S.models.statusNone,
  unsaved: () => S.models.statusUnsaved
};
const STATUS_DOT: Record<Status, string> = {
  ok: "bg-success",
  fail: "bg-danger",
  configured: "bg-ink-3",
  none: "bg-line",
  unsaved: "bg-warning"
};
/** 地址、模型都在才算配了（OCR 只看地址——MinerU 有地址就够） */
function configured(kind: Kind, f: Form): boolean {
  return !!f.base_url.trim() && (kind === "ocr" || !!f.model.trim());
}
function statusOf(kind: Kind): Status {
  if (dirty.value[kind]) return "unsaved";
  const state = resultOf(kind)?.state;
  if (state === "ok" || state === "fail") return state;
  return baseline[kind] && configured(kind, baseline[kind]) ? "configured" : "none";
}

/* ---------- 测试连接：结果记着「在哪份配置上测的」，配置一变结果自然作废 ---------- */
/** state = skipped：没配地址或模型，没东西可测——不算连接失败，操作栏里也不留话 */
type Result = { fp: string; state: "ok" | "fail" | "skipped"; text: string };
const results: Record<Kind, Result | null> = reactive({
  chat: null,
  embed: null,
  ocr: null,
  transcribe: null
});

function fingerprint(kind: Kind, f: Form, key: string): string {
  return JSON.stringify([
    f.base_url.trim(),
    f.model.trim(),
    f.backend.trim(),
    f.provider,
    f.reasoning_effort,
    key
  ]);
}
/** 屏幕上这份配置的指纹：正在更换的密钥就是输入的那一把，否则看有没有已保存的 */
function screenFingerprint(kind: Kind): string {
  const f = forms[kind];
  const typed = f.api_key.trim();
  return fingerprint(kind, f, typed || (hasKey(kind) ? "saved" : "none"));
}
/** 已保存那份配置的指纹（「全部测试」测的是它） */
function savedFingerprint(kind: Kind): string {
  const d = view.value;
  return fingerprint(
    kind,
    d ? fromView(kind, d) : emptyForm(),
    d?.[KEY_FIELD[kind].has] ? "saved" : "none"
  );
}
function resultOf(kind: Kind): Result | null {
  const r = results[kind];
  return r && r.fp === screenFingerprint(kind) ? r : null;
}

/** 后端结果 → 操作栏里的一行字。seconds 为空是不知耗时的那次（「全部测试」） */
function describe(
  kind: Kind,
  r: SettingTestResult,
  seconds: string
): Pick<Result, "state" | "text"> {
  if (r.code === "not_configured") return { state: "skipped", text: "" };
  if (!r.ok) return { state: "fail", text: S.models.testFailed(r.error ?? "") };
  if (kind === "chat") return { state: "ok", text: S.models.okReply(r.reply ?? "", seconds) };
  if (kind === "embed") return { state: "ok", text: S.models.okDim(r.dim ?? 0, seconds) };
  return r.version
    ? { state: "ok", text: S.models.okVersion(r.version, seconds) }
    : { state: "ok", text: S.models.okReachable(seconds) };
}

const secondsSince = (started: number) => ((performance.now() - started) / 1000).toFixed(1);
const message = (e: unknown) => (e instanceof Error ? e.message : String(e));

/** 测选中这一套**屏幕上**的值：还没保存也能测；密钥留空 = 用已保存的 */
const testing = ref<Kind | "all" | null>(null);
async function runTest(kind: Kind) {
  const f = forms[kind];
  const fp = screenFingerprint(kind);
  testing.value = kind;
  const started = performance.now();
  try {
    const r = await testSetting(workspaceId.value!, kind, {
      base_url: f.base_url.trim(),
      model: f.model.trim(),
      api_key: f.api_key.trim(),
      reasoning_effort: kind === "chat" ? f.reasoning_effort : undefined
    });
    results[kind] = { fp, ...describe(kind, r, secondsSince(started)) };
  } catch (e) {
    toast.error(message(e));
  } finally {
    testing.value = null;
  }
}
const canTest = computed(() => configured(selected.value, form.value));
const result = computed(() => resultOf(selected.value));

/** 页头「全部测试」：测**已保存**的四套。转写没有可测的东西（后端回 unsupported），不计入；
    没配置的也不算失败，汇总里单列 */
async function runTestAll() {
  testing.value = "all";
  try {
    const all = await testSettings(workspaceId.value!);
    let ok = 0;
    let failed = 0;
    let skipped = 0;
    for (const k of KINDS) {
      const r = all[k];
      if (r.unsupported) continue;
      const d = describe(k, r, "");
      results[k] = { fp: savedFingerprint(k), ...d };
      if (d.state === "skipped") skipped++;
      else if (d.state === "ok") ok++;
      else failed++;
    }
    toast.info(S.models.testAllDone(ok, failed, skipped));
  } catch (e) {
    toast.error(message(e));
  } finally {
    testing.value = null;
  }
}
const testingAll = computed(() => testing.value === "all");

/* ---------- 保存 / 还原 ---------- */
/** 主卡 PUT 是整体替换：底子取服务端那份、再把这一套的字段盖上——既不清空邻居，
    也不把邻居那套还没保存的编辑一起交上去 */
function withSaved(over: Record<string, string>): Record<string, unknown> {
  const d = view.value ?? {};
  return {
    chat_base_url: d.chat_base_url ?? "",
    chat_model: d.chat_model ?? "",
    chat_reasoning_effort: d.chat_reasoning_effort ?? "",
    embed_base_url: d.embed_base_url ?? "",
    embed_model: d.embed_model ?? "",
    ...over
  };
}
/** 每套一个保存，只送自己这几项——存它们不碰别的套那几列。密钥留空 = 保留已保存的 */
function put(kind: Kind, f: Form): Promise<unknown> {
  const id = workspaceId.value!;
  const base_url = f.base_url.trim();
  const model = f.model.trim();
  const api_key = f.api_key.trim();
  switch (kind) {
    case "chat":
      return saveSettings(id, withSaved({
        chat_base_url: base_url,
        chat_model: model,
        chat_api_key: api_key,
        chat_reasoning_effort: f.reasoning_effort
      }));
    case "embed":
      return saveSettings(id, withSaved({
        embed_base_url: base_url,
        embed_model: model,
        embed_api_key: api_key
      }));
    case "ocr":
      return saveOcrSettings(id, {
        provider: f.provider,
        base_url,
        api_key,
        backend: f.backend.trim(),
        model
      });
    case "transcribe":
      return saveTranscribeSettings(id, { base_url, api_key, model });
  }
}

const saving = ref<Kind | null>(null);
async function save(kind: Kind) {
  const testedFp = screenFingerprint(kind);
  saving.value = kind;
  try {
    await put(kind, forms[kind]);
    syncing = kind;
    await queryClient.invalidateQueries({ queryKey: ["settings", workspaceId.value] });
    // 刚才测的就是这份配置：结论留给存好的它（指纹里密钥那一项从「输入的」变成「已保存的」）
    const r = results[kind];
    if (r && r.fp === testedFp) r.fp = savedFingerprint(kind);
    toast.success(S.toast.saved);
  } catch (e) {
    toast.error(message(e));
  } finally {
    saving.value = null;
  }
}

/** 放弃这一套没保存的修改，回到已保存的值 */
function revert(kind: Kind) {
  const base = baseline[kind];
  if (!base) return;
  Object.assign(forms[kind], base);
  rekeying[kind] = false;
}
function cancelRekey(kind: Kind) {
  rekeying[kind] = false;
  forms[kind].api_key = "";
}

/* ---------- 高级设置（推理强度 / OCR 后端）折着，不占主表单 ---------- */
const showAdvanced = ref(false);
watch(selected, () => (showAdvanced.value = false));
const hasAdvanced = computed(() => selected.value === "chat" || selected.value === "ocr");
/** 折着的时候，已经设了值的推理强度写在标题上——不展开也看得见 */
const advancedLabel = computed(() => {
  if (showAdvanced.value) return S.models.advancedHide;
  const effort = form.value.reasoning_effort;
  if (selected.value === "chat" && effort)
    return `${S.models.advanced}（${S.settings.reasoningEffort}：${effort}）`;
  return S.models.advanced;
});

/* ---------- 服务商下拉：按地址认是哪家；选一家 = 只填自己这一套的地址与模型 ---------- */
function presetsFor(kind: Kind): { name: string; url: string; model: string }[] {
  return Object.entries(PRESETS).flatMap(([name, p]) => {
    const v = p[kind];
    return v ? [{ name, url: v[0], model: v[1] }] : [];
  });
}
const provider = computed(() => {
  const url = form.value.base_url.trim();
  return presetsFor(selected.value).find(p => p.url === url)?.name ?? CUSTOM;
});
function applyProvider(name: string) {
  const p = presetsFor(selected.value).find(x => x.name === name);
  // 「自定义」只是当前状态的显示，选不了
  if (!p) return;
  form.value.base_url = p.url;
  form.value.model = p.model;
}

/* ---------- 离开确认：有没保存的修改先问一声 ---------- */
const anyDirty = computed(() => KINDS.some(k => dirty.value[k]));
function warnBeforeUnload(e: BeforeUnloadEvent) {
  if (!anyDirty.value) return;
  e.preventDefault();
  // Chromium 要 returnValue 被设过才弹
  e.returnValue = "";
}
window.addEventListener("beforeunload", warnBeforeUnload);
onBeforeUnmount(() => window.removeEventListener("beforeunload", warnBeforeUnload));
onBeforeRouteLeave(async () => {
  if (!anyDirty.value) return true;
  try {
    // 不自动聚焦「离开」：回车不该等于丢掉修改
    await ElMessageBox.confirm(S.models.leaveHint, S.models.leaveTitle, {
      confirmButtonText: S.models.leave,
      cancelButtonText: S.models.stay,
      type: "warning",
      autofocus: false
    });
  } catch {
    return false;
  }
  // 说了「会丢失」就真的丢掉：这一页在页签里留着缓存，不清的话回来时修改还在
  for (const k of KINDS) {
    if (dirty.value[k]) revert(k);
  }
  return true;
});

defineExpose({ testAll: runTestAll, testingAll });
</script>

<template>
  <div class="flex items-start gap-[15px]">
    <!-- 左：四套。选中行浅底 + 主色字（知识库设置页左栏同款）；每套第二行是状态。
         OCR / 转写的读取执行器尚未迁移：名字旁挂「未接通」，不给人「存了就生效」的错觉 -->
    <div class="card sticky top-0 w-[250px] shrink-0 self-start">
      <nav class="py-1">
        <button
          v-for="k in KINDS"
          :key="k"
          type="button"
          class="flex w-full items-start gap-2 rounded-ctl px-2.5 py-2 text-left text-sub hover:bg-primary-soft"
          :class="selected === k && 'bg-primary-soft text-link'"
          @click="selected = k"
        >
          <component
            :is="ICON[k]"
            width="14"
            height="14"
            class="mt-0.5 shrink-0"
            :class="selected === k ? 'text-link' : 'text-ink-3'"
          />
          <span class="min-w-0 flex-1">
            <span class="flex items-center gap-1.5">
              <span class="truncate" :class="selected === k && 'font-medium'">{{ label(k) }}</span>
              <span
                v-if="k === 'ocr' || k === 'transcribe'"
                class="shrink-0 rounded-ctl border border-line px-1.5 text-aux text-ink-2"
              >
                {{ S.models.statusUnwired }}
              </span>
            </span>
            <span
              v-if="k === 'transcribe'"
              class="mt-0.5 block text-aux text-ink-3"
            >
              {{ S.models.notWiredShort }}
            </span>
            <span
              v-else
              class="mt-0.5 flex items-center gap-1.5 text-aux"
              :class="statusOf(k) === 'fail' ? 'text-danger' : 'text-ink-2'"
            >
              <i class="size-1.5 shrink-0 rounded-full" :class="STATUS_DOT[statusOf(k)]" />
              {{ STATUS_TEXT[statusOf(k)]() }}
            </span>
          </span>
        </button>
      </nav>
    </div>

    <!-- 右：只有选中那一套。节标题 + 说明；卡内是表单，卡底一条操作栏 -->
    <div class="min-w-0 flex-1">
      <div class="mb-4">
        <h2 class="text-card-title font-semibold text-ink">{{ label(selected) }}</h2>
        <p class="mt-1 text-sub text-ink-2">{{ note(selected) }}</p>
        <p
          v-if="notWiredNote(selected)"
          class="mt-2 flex items-start gap-1.5 text-sub text-warning"
        >
          <WarnIcon width="14" height="14" class="mt-0.5 shrink-0" />
          <span>{{ notWiredNote(selected) }}</span>
        </p>
      </div>

      <div class="rounded-card border border-line bg-card">
        <div class="max-w-3xl space-y-3 px-5 py-4">
          <!-- 服务商：对话 / 向量是预设下拉（选哪家填哪家的地址与模型）；OCR 是它自己的两家 -->
          <div v-if="selected === 'ocr'" class="form-row">
            <label class="text-body font-bold text-ink">{{ S.models.provider }}</label>
            <el-select v-model="form.provider">
              <el-option value="mineru" :label="S.models.mineruProvider" />
              <el-option value="ark" :label="S.settings.arkProvider" />
            </el-select>
          </div>
          <div v-else-if="presetsFor(selected).length" class="form-row">
            <label class="text-body font-bold text-ink">{{ S.models.provider }}</label>
            <el-select :model-value="provider" @update:model-value="applyProvider">
              <el-option
                v-for="p in presetsFor(selected)"
                :key="p.name"
                :value="p.name"
                :label="p.name"
              />
              <el-option :value="CUSTOM" :label="S.models.providerCustom" disabled />
            </el-select>
          </div>

          <div class="form-row">
            <label class="text-body font-bold text-ink">{{ S.settings.baseUrl }}</label>
            <el-input v-model="form.base_url" :placeholder="PLACEHOLDER[selected][0]" />
          </div>
          <div class="form-row">
            <label class="text-body font-bold text-ink">{{ S.settings.model }}</label>
            <el-input v-model="form.model" :placeholder="PLACEHOLDER[selected][1]" />
          </div>

          <!-- API 密钥：配过就只露末 4 位，点「更换」才出输入框；留空 = 保留已保存的 -->
          <div class="form-row">
            <label class="text-body font-bold text-ink">{{ S.settings.apiKey }}</label>
            <template v-if="hasKey(selected) && !rekeying[selected]">
              <div class="flex items-center gap-3">
                <span
                  class="inline-flex h-8 items-center rounded-ctl border border-line bg-fill px-3 font-mono text-body text-ink-2"
                  data-testid="key-mask"
                >
                  ••••••••{{ keyHint(selected) }}
                </span>
                <el-button link type="primary" @click="rekeying[selected] = true">
                  {{ S.models.changeKey }}
                </el-button>
              </div>
            </template>
            <template v-else>
              <el-input
                v-model="form.api_key"
                type="password"
                show-password
                autocomplete="new-password"
                :placeholder="S.models.keyPlaceholder"
              />
              <div v-if="hasKey(selected)" class="flex items-center gap-3">
                <span class="text-aux text-ink-2">{{ S.models.keyKeepHint }}</span>
                <el-button link @click="cancelRekey(selected)">
                  {{ S.models.cancelChange }}
                </el-button>
              </div>
            </template>
          </div>

          <!-- 高级设置折着：不常改的项不占主表单 -->
          <div v-if="hasAdvanced">
            <button
              type="button"
              class="flex items-center gap-1 text-body text-link"
              @click="showAdvanced = !showAdvanced"
            >
              <ChevronDownIcon
                width="14"
                height="14"
                class="transition-transform"
                :class="showAdvanced ? undefined : '-rotate-90'"
              />
              {{ advancedLabel }}
            </button>
            <div v-if="showAdvanced" class="mt-3">
              <div v-if="selected === 'chat'" class="form-row">
                <label class="text-body font-bold text-ink">{{ S.settings.reasoningEffort }}</label>
                <el-select v-model="form.reasoning_effort">
                  <el-option
                    v-for="e in EFFORTS"
                    :key="e || '_default'"
                    :value="e"
                    :label="e === '' ? S.settings.reasoningDefault : e"
                  />
                </el-select>
                <div class="text-sub text-ink-2">{{ S.settings.reasoningHint }}</div>
              </div>
              <div v-else class="form-row">
                <label class="text-body font-bold text-ink">{{ S.settings.backend }}</label>
                <el-input v-model="form.backend" />
              </div>
            </div>
          </div>
        </div>

        <!-- 操作栏：测屏幕上的值（不用先保存）；没改动时保存不亮；结果就在按钮旁边 -->
        <div
          class="flex flex-wrap items-center gap-3 border-t border-line px-5 py-3"
          data-testid="action-bar"
        >
          <el-button
            v-if="selected !== 'transcribe'"
            :disabled="!canTest || testing !== null"
            :loading="testing === selected"
            @click="runTest(selected)"
          >
            {{ S.settings.test }}
          </el-button>
          <el-button
            type="primary"
            :disabled="!dirty[selected] || saving !== null"
            :loading="saving === selected"
            @click="save(selected)"
          >
            {{ S.settings.save }}
          </el-button>
          <el-button
            v-if="dirty[selected]"
            link
            :disabled="saving !== null"
            @click="revert(selected)"
          >
            {{ S.models.revert }}
          </el-button>
          <span
            v-if="result?.text"
            class="text-sub"
            :class="result.state === 'ok' ? 'text-success' : 'text-danger'"
            data-testid="bar-note"
          >
            {{ result.text }}
          </span>
        </div>
      </div>
    </div>
  </div>
</template>
