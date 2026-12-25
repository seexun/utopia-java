<!-- 文库页（对照旧仓 pages/Library.tsx，W2 写面全量迁入）：来源栏 + 文档表 +
     状态列 + 抽取进度 + 已删视图 + 来源状态条 + 同步历史。
     写动作（W2）：上传（multipart，选中 folder 来源时 ?source= 归入该夹；拖放区
     highlight）、一键重试失败、文档操作（重跑解析/重抽/墓碑删除——删除 toast 带
     「撤销」原路复活/恢复/真删 purge 打字级确认/失败原文与丢弃详情两张窗）、
     全库重建（清算语义，KB admin，打字级确认；入口在页头「更多」菜单）。RDF 导入的入口
     不在这一页——2026-12-15 挪去了知识库设置的「数据导入」节：文库页的一行是一篇文档，
     导进来的本体与实体在文档表里看不见，入口在、结果不在。重建会连导入的实体与事实
     一起清，所以确认框写明数量。
     reskin-b1 模板层重造（script 逻辑零动，仅 import + 纯展示 computed）：
     PageHeader（统计并进标题行，2026-12-15）+ 搜索行/表格一体卡（el-table，形态来自 theme.scss
     全局 .el-table 规则）+ 空库虚线拖放卡；行内容自旧壳 write.tsx 行组件逐格
     迁入模板，交互接线（mutation/弹窗）全部原样。
     2026-12-12 列表骨架对齐示例系统（与若依原生列表页、个人中心五页同款）：搜索卡
     （.pagecont-top：名称 / 抽取状态 + 搜索 / 重置）与表格卡（.pagecont-bottom：工具行
     + el-table + 分页条）分成两张卡，定高撑满、表体在卡内滚（.list-page，见 theme.scss）；
     已删除视图并入同一个表格卡（手写的 DeletedTable 退役）；行尾两个图标动作列并成一列
     文字链接「操作」。交互接线（mutation / 弹窗 / 拖放上传）不变。 -->
<script setup lang="ts">
import { ref, computed, watch, h, type Component } from "vue";
import { useRoute, RouterLink } from "vue-router";
import { useQuery, useMutation, useQueryClient } from "@tanstack/vue-query";
import HistoryIcon from "~icons/lucide/history";
import RefreshCwIcon from "~icons/lucide/refresh-cw";
import UploadIcon from "~icons/lucide/upload";
import SettingsIcon from "~icons/lucide/settings";
/* 来源状态条动作钮图标（对照旧仓 SourceBar 的 BookOpen/KeyRound/Waypoints） */
import BookOpenIcon from "~icons/lucide/book-open";
import KeyRoundIcon from "~icons/lucide/key-round";
import WaypointsIcon from "~icons/lucide/waypoints";
/* 页头「更多」菜单的入口图标（与对话页的三点菜单同一个图标） */
import MoreHorizontalIcon from "~icons/lucide/more-horizontal";
/* 重造新增 import（reskin-b1）：纯展示件——失败徽章图标（统计卡图标随统计并进标题行撤除） */
import CircleAlertIcon from "~icons/lucide/circle-alert";
import {
  documents,
  extractionDrops,
  upload as uploadApi,
  deleteDocument,
  restoreDocument,
  purgeDocument,
  extractDocument,
  reprocessDocument,
  retryFailedDocs
} from "@/api/knowledge/documents";
import {
  cleanupMissing as cleanupMissingApi,
  rebuildGraph,
  sources as sourcesApi,
  deleteSource,
  syncSource,
  sourceRuns,
  reExtractSource as reExtractSourceApi
} from "@/api/knowledge/sources";
import type { Doc, ExtractionDrop, SourceView } from "@/api/knowledge/types";
import { importedCounts } from "@/api/knowledge/imports";
import { S } from "@/i18n";
import { toast } from "@/domain/toast";
import { useKbScope } from "@/composables/useKbScope";
/* 库不存在/无权访问的共用状态页（审查 L6） */
import KbScopeStatus from "@/components/knowledge/kb-scope-status/index.vue";
import { useKbRole } from "@/composables/useKbRole";
import { DangerConfirm } from "@/components/knowledge/dialog";
import {
  SourcesRail,
  scheduleLabel,
  sourceIcon,
  SYNCING_KINDS,
  SYNC_DOT,
  formatSize,
  type LibrarySelection
} from "@/components/knowledge/sources-rail";
import { RunsPanel } from "./runs-panel";
/* reskin-b2 拆解收敛：write.tsx 已退役（reskin-b1 起行内容逐格迁入 el-table
   列模板，行组件死导出随之消亡）；仍在用的两张详情窗独立成文件。
   已删视图原是一张手写表格（DeletedTable.tsx）——2026-12-12 随列表骨架并进
   文档表同一个表格卡里的 el-table，那个文件随之退役 */
import { DropsModal, ErrorModal } from "./modals";
/* 新建来源弹窗（W3 走查收口补迁）：W1 曾记「新建来源弹窗族留任务 6」，
   任务 6 漏交——对照帧里旧栏的「新建来源」行在新栏缺席，十三种拉取/推送来源
   从此无处可建。弹窗 + 令牌窗都在 ./source-modal。 */
import { SourceModal, SourceTokenModal } from "./source-modal";
/* 来源设置弹窗（遗留 3 收口）：改名/图标（custom）/摄取配置/日程 + danger zone
   删除——已建来源不再需要走 API 手改。 */
import { SourceEditModal } from "./source-edit-modal";
/* 数据库来源（V0127，原系统没有这个功能）：向导（新建与改映射共用）与选中它时右侧的实体列表 */
import { DatabaseSourceWizard } from "./database-source-wizard";
import { DatabaseSourceEntities } from "./database-source-entities";
import { checkPermi } from "@/utils/permission";
import { LinkButton } from "@/components/knowledge/kit";
/* PageHeader（T1 自 gvdata 零改写迁入）：22/800 标题 + 副题 + extra 动作区 */
import PageHeader from "@/components/PageHeader/index.vue";
import { localDateTime } from "@/domain/ui";

/* 分页条是列表页骨架自带的那一条：服务端分页，页长跟着分页条走（10 / 20 / 30 / 50）。
   page 仍是 0 基（算 offset 用），pageNo 是给分页条的 1 基页码 */
const pageSize = ref(10);
/** 只有手动语义的目的地可上传：All/Uploads/folder。拉取型来源（url/rss/api/custom）
 *  由同步填充，手动塞文件会在下次同步时变成"来源里不存在"的孤儿 */
const ACCEPT =
  ".pdf,.docx,.xlsx,.xls,.ods,.pptx,.md,.txt,.html,.htm,.csv,.tsv,.json,.yaml,.yml,.xml,.log,.png,.jpg,.jpeg,.webp,.tif,.tiff,.bmp,.gif,.mp3,.wav,.m4a,.flac,.ogg,.opus,.aac,.amr";

const route = useRoute();
const queryClient = useQueryClient();
// KbScope 对等物（每个 kb 页面 setup 调一次）；库名给重建确认的打字解锁用
const scope = useKbScope();
const kbName = computed(() => scope.kb.value?.name ?? "");
// 权限闸（W2）：canWrite=非 viewer（上传/删除/重抽/重试），isKbAdmin（purge/重建）
const { canWrite, isKbAdmin } = useKbRole();
const kbId = computed(
  () => (route.params as { kbId?: string } | undefined)?.kbId ?? ""
);
// 从文档查看页的来源栏跳回时带 ?src= 定位到对应文件夹
const srcParam = computed(() =>
  typeof route.query.src === "string" ? route.query.src : ""
);
const selection = ref<LibrarySelection>(srcParam.value || "all");
// 新建来源：弹窗开关 + 建成的推送来源（api/statements）转令牌窗（0014）
const addingSource = ref(false);
const tokenTarget = ref<{ id: string; kind: string } | null>(null);
// 来源设置（遗留 3）：编辑弹窗开关 + 删除 mutation（文档保留落回 Uploads）
const editingSource = ref(false);
const removeSource = useMutation({
  mutationFn: (id: string) => deleteSource(kbId.value, id),
  onSuccess: () => {
    // 来源没了：落回 All documents（旧仓 setSelection("all") 同款）
    selection.value = "all";
    invalidate();
  },
  onError: (e: Error) => toast.error(e.message)
});
function closeEdit() {
  editingSource.value = false;
}
function deleteEditing() {
  const s = selectedSource.value;
  editingSource.value = false;
  if (s) removeSource.mutate(s.id);
}
function onSourceCreated(id?: string, pushKind?: string) {
  addingSource.value = false;
  queryClient.invalidateQueries({ queryKey: ["sources", kbId.value] });
  queryClient.invalidateQueries({ queryKey: ["docCount", kbId.value] });
  if (id && pushKind) tokenTarget.value = { id, kind: pushKind };
}
// 数据库来源向导（V0127）：不带 source 是新建，带 source 是改映射。从新建来源弹窗的类型下拉
// 或来源设置里的「修改映射」进来，那两个弹窗随之收起
const wizardOpen = ref(false);
const wizardSource = ref<SourceView | null>(null);
function openWizard(source: SourceView | null = null) {
  addingSource.value = false;
  editingSource.value = false;
  wizardSource.value = source;
  wizardOpen.value = true;
}
function onWizardDone(id?: string) {
  wizardOpen.value = false;
  wizardSource.value = null;
  queryClient.invalidateQueries({ queryKey: ["sources", kbId.value] });
  queryClient.invalidateQueries({ queryKey: ["docCount", kbId.value] });
  if (id) selection.value = id;
}
/** 「数据库」只给有图谱编辑权的人建：它往图谱里写实，与导入表格同一个门槛 */
const canCreateDatabase = computed(() => canWrite.value && checkPermi(["knowledge:graph:edit"]));
watch(srcParam, v => (selection.value = v || "all"));
const page = ref(0);
const filter = ref("");
// 按抽取状态筛。**空 = 不筛**——五篇失败混在二十七篇里，从前只能一页页看
const graphFilter = ref("");
const showHistory = ref(false);
// 拖放区 highlight + 上传入口
const dragging = ref(false);
const fileInput = ref<HTMLInputElement | null>(null);
// 失败详情弹窗：{文件名, 哪条管道, 原文}
const errorView = ref<{ file: string; kind: string; text: string } | null>(null);
// 丢弃详情弹窗：这篇文档抽出来却没落地的事实
const dropsView = ref<{ file: string; rows: ExtractionDrop[] } | null>(null);
// 真删（#268 下半）与全库重建：打字级确认
const purging = ref<Doc | null>(null);
const rebuilding = ref(false);

// 切换文件夹回到第一页、清空过滤、退出历史视图；过滤词变化回到第一页
watch(selection, () => {
  page.value = 0;
  filter.value = "";
  graphFilter.value = "";
  showHistory.value = false;
});
watch([filter, graphFilter], () => (page.value = 0));
const pageNo = computed({
  get: () => page.value + 1,
  set: (v: number) => (page.value = v - 1)
});
/** 搜索卡「重置」（若依列表页同款）：清两个筛子、回第一页 */
function resetQuery() {
  filter.value = "";
  graphFilter.value = "";
  page.value = 0;
}

const docs = useQuery({
  queryKey: computed(() => [
    "documents",
    kbId.value,
    selection.value,
    filter.value,
    graphFilter.value,
    page.value,
    pageSize.value
  ]),
  queryFn: () =>
    documents(kbId.value, {
      source:
        selection.value === "all" || selection.value === "deleted"
          ? undefined
          : selection.value === "uploads"
            ? "none"
            : selection.value,
      state: selection.value === "deleted" ? "deleted" : undefined,
      q: filter.value.trim() || undefined,
      graph: graphFilter.value || undefined,
      limit: pageSize.value,
      offset: page.value * pageSize.value
    }),
  // 翻页时别把上一页闪成空白（旧仓 placeholderData 同语义）
  placeholderData: (prev: unknown) => prev as never
});
const sources = useQuery({
  queryKey: computed(() => ["sources", kbId.value]),
  queryFn: () => sourcesApi(kbId.value)
});
// 整库一次取回后按文档分组：抽取丢弃的行数很小，好过每行发一个请求
const drops = useQuery({
  queryKey: computed(() => ["extraction-drops", kbId.value]),
  queryFn: () => extractionDrops(kbId.value)
});
const dropsByDoc = computed(() => {
  const m = new Map<string, ExtractionDrop[]>();
  for (const d of drops.data.value?.drops ?? []) {
    const list = m.get(d.document_id);
    if (list) list.push(d);
    else m.set(d.document_id, [d]);
  }
  return m;
});

/** 写动作的失效面（对照旧仓 Library.invalidate 逐键）：documents 走 SSE 事件流
 *  的键头，docCount 是来源栏的计数键 */
function invalidate() {
  for (const key of [
    ["documents", kbId.value],
    ["docCount", kbId.value],
    ["sources", kbId.value],
    ["extraction-drops", kbId.value]
  ])
    queryClient.invalidateQueries({ queryKey: key });
}

// 一键重试这个作用域里全部失败的。**逐篇入队在服务端做**——排队还带着
// 别的动作（解雇在跑的任务、清增量标记），绕过去会留下半截状态
const retryFailed = useMutation({
  mutationFn: () =>
    retryFailedDocs(
      kbId.value,
      selection.value === "all"
        ? undefined
        : selection.value === "uploads"
          ? "none"
          : selection.value
    ),
  onSuccess: r => {
    toast.success(S.library.retryQueued(r.queued));
    invalidate();
  },
  onError: (e: Error) => toast.error(e.message)
});

const upload = useMutation({
  // 选中 folder 来源时，上传直接归入该文件夹（?source=）
  mutationFn: (files: FileList | File[]) => {
    const folder = sources.data.value?.sources.find(
      s => s.id === selection.value && s.kind === "folder"
    );
    return uploadApi(kbId.value, Array.from(files), folder?.id);
  },
  onSuccess: invalidate
});
// 删除是墓碑（#268）：提示里给一个「撤销」，点了原路复活
const restore = useMutation({
  mutationFn: (id: string) => restoreDocument(id),
  onSuccess: () => {
    toast.success(S.library.restored);
    invalidate();
  },
  onError: (e: unknown) => toast.error(String(e))
});
const remove = useMutation({
  mutationFn: (id: string) => deleteDocument(id),
  onSuccess: (r, id) => {
    toast.info(S.library.deletedWithFacts(r.invalidated_facts), {
      label: S.library.undo,
      onClick: () => restore.mutate(id)
    });
    invalidate();
  }
});
// 真删（#268 下半）：打字级确认，库管理员，回不来
const purge = useMutation({
  mutationFn: (id: string) => purgeDocument(id),
  onSuccess: () => {
    purging.value = null;
    toast.success(S.library.purged);
    invalidate();
  },
  onError: (e: unknown) => toast.error(String(e))
});
const extract = useMutation({
  mutationFn: (id: string) => extractDocument(id),
  onSuccess: invalidate
});
const reprocess = useMutation({
  mutationFn: (id: string) => reprocessDocument(id),
  onSuccess: invalidate
});
// 全库重建：清算语义，仅 KB admin
const rebuild = useMutation({
  mutationFn: () => rebuildGraph(kbId.value),
  onSuccess: r => {
    rebuilding.value = false;
    toast.success(
      S.library.rebuildDone(r.entities_removed, r.facts_removed, r.queued)
    );
    invalidate();
  },
  onError: (e: Error) => toast.error(e.message)
});
// 重建连导入进来的实体与事实一起清：确认框里报个数。只在打开确认框时取
const imported = useQuery({
  queryKey: computed(() => ["imported-counts", kbId.value]),
  queryFn: () => importedCounts(kbId.value),
  enabled: rebuilding
});
const rebuildHint = computed(() => {
  const c = imported.data.value;
  if (!c || (c.entities === 0 && c.facts === 0)) return S.library.rebuildWarning;
  return `${S.library.rebuildWarning}${S.library.rebuildClearsImports(c.entities, c.facts)}`;
});
/** 页头「更多」菜单的指令。现在只有重建图谱——它只打开确认框（打字级解锁），
 *  危险色留给确认框里那个真正动手的按钮 */
function onMoreCommand(cmd: string) {
  if (cmd === "rebuild") rebuilding.value = true;
}

/* ---------- 来源级动作（对照旧仓 Library.tsx 的四个来源 mutation；api 函数
   syncSource / cleanupMissing / reExtractSource 此前已随迁但无 UI 调用） ---------- */

// 清理缺失文档确认框（missing_count > 0 时状态条出现按钮）
const cleaning = ref(false);
// 来源级重抽确认框（轻确认，不毁数据）
const reExtracting = ref(false);

// 立即同步（对照旧仓 syncNow L482-485）：拉取型来源手动重新同步——建好时的首次
// 同步是自动的（SourcesController.create 的 IMMEDIATELY_SYNCED），这里管的是之后
const syncNow = useMutation({
  mutationFn: (id: string) => syncSource(kbId.value, id),
  onSuccess: invalidate,
  onError: (e: Error) => toast.error(e.message)
});
// 清理缺失（对照旧仓 cleanupMissing L493-499）：墓碑移出知识库
const cleanupMissing = useMutation({
  mutationFn: (id: string) => cleanupMissingApi(kbId.value, id),
  onSuccess: () => {
    cleaning.value = false;
    invalidate();
  },
  onError: (e: Error) => toast.error(e.message)
});
// 来源级重抽（对照旧仓 reExtractSource L464-472）：增量语义，成功报排队篇数
const reExtractSource = useMutation({
  mutationFn: (id: string) => reExtractSourceApi(kbId.value, id),
  onSuccess: r => {
    toast.success(S.library.queuedDocs(r.queued));
    reExtracting.value = false;
    invalidate();
  },
  onError: (e: Error) => toast.error(e.message)
});

function onPickFiles(e: Event) {
  const files = (e.target as HTMLInputElement).files;
  // **先快照再清空**：`value = ""` 会把 FileList 掏空——mutation 真正发请求时
  // 拿到的是空表，服务端回 no_files（走查实测）。File 引用不随输入框清空失效
  if (files?.length) upload.mutate(Array.from(files));
  (e.target as HTMLInputElement).value = "";
}
function onDrop(e: DragEvent) {
  e.preventDefault();
  dragging.value = false;
  if (!canUpload.value) return;
  // 同上：DataTransfer 在事件处理外不可靠，快照成普通数组
  if (e.dataTransfer?.files.length) upload.mutate(Array.from(e.dataTransfer.files));
}

const pagedDocs = computed(() => docs.data.value?.docs ?? []);
const totalDocs = computed(() => docs.data.value?.total ?? 0);
const sourceList = computed(() => sources.data.value?.sources ?? []);
const selectedSource = computed(() =>
  sourceList.value.find(s => s.id === selection.value)
);
const headerTitle = computed(() => {
  const sel = selection.value;
  return (
    selectedSource.value?.name ??
    (sel === "uploads"
      ? S.library.uploads
      : sel === "deleted"
        ? S.library.deleted
        : S.library.title)
  );
});
const hasQuery = computed(
  () => filter.value.trim().length > 0 || graphFilter.value.length > 0
);
const canUpload = computed(
  () =>
    canWrite.value &&
    (selection.value === "all" ||
      selection.value === "uploads" ||
      selectedSource.value?.kind === "folder")
);
const hasDocs = computed(() => pagedDocs.value.length > 0);
/** 表格卡工具行的动作：重试**只在真有失败时出现**——没有失败的库不该看到一个点了什么
 *  都不会发生的按钮，没有失败时整行不出。重建是清算语义、仅库管理员、只在全部文档视图给，
 *  入口在页头的「更多」菜单（2026-12-15 用户走查：原与重试同在工具行，没有失败时孤零零
 *  占一行，把表格往下压） */
const showRetry = computed(
  () => (docs.data.value?.failed ?? 0) > 0 && canUpload.value
);
const showRebuild = computed(
  () => selection.value === "all" && isKbAdmin.value
);
/** 已删除视图里「恢复 / 清除」的联动禁用 */
const tombBusy = computed(
  () => restore.isPending.value || purge.isPending.value
);

/** 同一语汇：拉取型与推送型都是「同步」状态行 */
function isSyncingSource(s: SourceView): boolean {
  return SYNCING_KINDS.has(s.kind) || s.kind === "api" || s.kind === "statements";
}
/** 推送类来源：api 推文档，statements 推陈述（0054）——令牌与指南同一套 */
function isPushSource(s: SourceView): boolean {
  return s.kind === "api" || s.kind === "statements";
}
/** 立即同步的联动禁用（对照旧仓 SourceBar busy prop）：来源已在跑/排队时按钮不动 */
const sourceBusy = computed(
  () =>
    selectedSource.value?.last_sync_status === "running" ||
    selectedSource.value?.last_sync_status === "queued"
);
/** 数据库来源状态条上的「失效 N」：最近一次同步的账（与同步历史面板同一个查询键，共用缓存） */
const latestRun = useQuery({
  queryKey: computed(() => ["sourceRuns", kbId.value, selectedSource.value?.id]),
  queryFn: () => sourceRuns(kbId.value, selectedSource.value!.id),
  enabled: computed(() => selectedSource.value?.kind === "database")
});
const lastRun = computed(() => latestRun.data.value?.runs?.[0]);
const lastRemoved = computed(() => lastRun.value?.removed_entities ?? 0);
/** 数据库来源状态条上的「新增 N · 更新 N」：最近一次同步成功且确有变化才有，否则是空串（不占位） */
const lastCounts = computed(() => {
  const run = lastRun.value;
  if (selectedSource.value?.kind !== "database" || !run || run.status !== "ok") return "";
  return [
    run.created_entities > 0 ? S.dbSource.createdN(run.created_entities) : null,
    run.updated_entities > 0 ? S.dbSource.updatedN(run.updated_entities) : null
  ]
    .filter(Boolean)
    .join(" · ");
});
/** RSS 内容模式徽标（对照旧仓 SourceBar rssMode）：config 缺省按 feed 档 */
const rssMode = computed<"feed" | "full_new_items">(() =>
  selectedSource.value?.config?.content_mode === "full_new_items"
    ? "full_new_items"
    : "feed"
);
/** RSS 全文补全进度（对照旧仓 SourceBar hydration）：state=disabled 的来源
 *  没有补全队列，那五个 0 不是「队列空着」，是「这里没有队列」，不该显示 */
const rssHydration = computed(() =>
  selectedSource.value?.rss_full_content?.state === "disabled"
    ? null
    : (selectedSource.value?.rss_full_content ?? null)
);
function sourceConfigSummary(s: SourceView): string {
  const cfg = s.config ?? {};
  const urls = cfg.urls;
  // 数据库来源报的是它映射了几张表
  if (s.kind === "database") {
    return S.dbSource.tablesN(cfg.tables?.length ?? 0);
  }
  return (
    cfg.feed_url ??
    cfg.endpoint ??
    cfg.repo ??
    (Array.isArray(urls) ? `${urls.length} URLs` : "")
  );
}
function sourceIconData(s: SourceDoc | SourceView): Component {
  return sourceIcon(s as SourceView);
}
/** 行内来源图标：Vue 的 keyed patch 下 VNode 必须每帧新造（同 SourcesRail） */
function rowIcon(d: SourceDoc): Component | null {
  const s = docSource(d);
  return s ? h(sourceIconData(s), { width: 12, height: 12, class: "shrink-0 text-ink-2" }) : null;
}
function dropTotal(docId: string): number {
  return (dropsByDoc.value.get(docId) ?? []).reduce((n, d) => n + d.count, 0);
}
function docSource(doc: SourceDoc): SourceView | null {
  return sourceList.value.find(s => s.id === doc.source_id) ?? null;
}
/** 墓碑行的来源列名（null = Uploads） */
function deletedSourceName(d: Doc): string {
  return docSource(d)?.name ?? S.library.uploads;
}
type SourceDoc = { source_id: string | null };

/* ---------- 重造新增的纯展示辅助（reskin-b1）：只读上面已有的展示态
   （docs/sources 查询、mutation pending），不碰 useQuery/mutation/watch、
   权限闸与任何写语义。统计口径：文档数 = documents page 的 total（随
   所选作用域——all 视图即全库）；文本块 = 当前页文档行 chunk_count 之和
   （列表侧聚合，无全库分块端点）；来源数 = sources 列表长度。 ---------- */

/** 表格行内动作的联动禁用（原 write.tsx 行组件 busy prop 等值，纯展示） */
const rowBusy = computed(
  () =>
    remove.isPending.value ||
    extract.isPending.value ||
    reprocess.isPending.value
);
/** 标题行统计「文本块」：当前页各行分块数之和（口径见页头注释） */
const chunkSum = computed(() =>
  pagedDocs.value.reduce((n, d) => n + (d.chunk_count ?? 0), 0)
);
/** 状态/图谱列文案查表（原 write.tsx 行组件内同款，纯展示） */
function statusText(d: { status: string }): string {
  return S.library.status[d.status as keyof typeof S.library.status] ?? d.status;
}
function graphText(d: { graph_status: string }): string {
  return (
    S.library.graphStatus[
      d.graph_status as keyof typeof S.library.graphStatus
    ] ?? d.graph_status
  );
}
/** 来源列图标（纯展示）：返回组件交 <component :is> 渲染（VNode 不能进 :is，
    rowIcon 的 h() 形态留给旧壳行组件的 prop 工厂） */
function rowSourceIcon(row: SourceDoc): Component | null {
  const s = docSource(row);
  return s ? sourceIconData(s) : null;
}
</script>

<template>
  <kb-scope-status
    v-if="scope.noAccess.value"
    :status="scope.noAccess.value.status"
  />
  <div v-else class="knowledge-page flex h-full">
    <!-- 左栏的「新建来源」是写动作：与页头的上传按钮同一道闸（非 viewer 才给）——
         只读账号（演示访客）点了只会在提交时被拒，不如不给入口 -->
    <SourcesRail
      :kb-id="kbId"
      :active="selection"
      :show-add="canWrite"
      @select="(sel: LibrarySelection) => (selection = sel)"
      @add="addingSource = true"
    />

    <!-- 文档区：只留左缘 16px 与来源栏隔开，上 / 右 / 下贴内容区——页头顶边、两张卡的
         右缘与底边和其它列表页同一条线（原先四周各多留 16px，还给滚动条预留了 6px
         gutter，表格卡比别的页短一截、窄一截）。列表在卡内滚，这一层常态下不出滚动条，
         所以不再需要 gutter（只有上面的状态条把高度吃紧时才整页滚）。
         它同时是拖放区——真反馈是 dragging 时的 highlight，常态下指针经过亮一下边框 -->
    <div
      class="min-w-0 flex-1 overflow-y-auto overscroll-contain pl-4"
      @dragover.prevent="canUpload && (dragging = true)"
      @dragleave="dragging = false"
      @drop="onDrop"
    >
      <div class="flex h-full flex-col">
        <!-- 页头（reskin-b1 六要素之一）：PageHeader 范式。标题语义原样
             （headerTitle 随所选作用域：all=文库/选中来源=来源名/…）；库名副题
             已撤（左下角库切换器常驻显示，用户走查）；
             唯一主行动=上传按钮，canUpload 闸原样（canWrite 且手动语义目的地）；
             「导入」（RDF）是知识库级的写动作，只走 canWrite，不随所选来源变。
             统计并进标题行（2026-12-15 用户走查）：原为页头下的三张统计卡，占一整行，
             表格被压到半屏以下。口径不变——文档数=当前作用域 total、文本块=当前页行和、
             来源数=来源列表长度，不新增后端端点 -->
        <PageHeader :title="headerTitle">
          <template #meta>
            <span class="page-stat">
              <span class="page-stat-value">{{ totalDocs }}</span>{{ S.nav.docs }}
            </span>
            <span class="page-stat">
              <span class="page-stat-value">{{ chunkSum }}</span>{{ S.library.colChunks }}
            </span>
            <span class="page-stat">
              <span class="page-stat-value">{{ sourceList.length }}</span>{{ S.library.sources }}
            </span>
          </template>
            <template #extra>
              <el-button
                v-if="canUpload"
              type="primary"
              @click="fileInput?.click()"
            >
              <UploadIcon width="14" height="14" class="mr-1" />
              {{ S.library.upload }}
            </el-button>
            <!-- 「更多」：装不常用、也不该一眼看见就点的库级动作（与对话页的三点菜单同一种
                 做法）。重建图谱只对库管理员、且只在全部文档视图给——没有可装的东西时入口不出 -->
            <el-dropdown
              v-if="showRebuild"
              trigger="click"
              placement="bottom-end"
              @command="onMoreCommand"
            >
              <el-button :aria-label="S.library.moreActions">
                <MoreHorizontalIcon width="14" height="14" />
              </el-button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item command="rebuild" class="text-danger!">
                    {{ S.library.rebuild }}
                  </el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </template>
        </PageHeader>

        <input
          ref="fileInput"
          type="file"
          multiple
          hidden
          :accept="ACCEPT"
          @change="onPickFiles"
        />

        <!-- 选中来源的状态条：同步状态 / 上次同步 / History 切换（读面） -->
        <div
          v-if="selectedSource"
          class="mb-3 rounded-card border border-line bg-card"
        >
          <div class="flex items-center gap-3 px-4 py-3 text-sub">
            <template v-if="isSyncingSource(selectedSource)">
              <!-- 状态点五档映射（G1，对照旧仓 SYNC_DOT 表）：never 灰 / queued 黄 /
                   running 黄+呼吸 / ok 绿 / failed 红——表与来源栏同一份（sources-rail） -->
              <span
                class="h-1.5 w-1.5 shrink-0 rounded-full"
                :class="SYNC_DOT[selectedSource.last_sync_status]"
              />
              <span class="shrink-0 whitespace-nowrap text-ink-2">
                {{
                  (selectedSource.kind === "api" ||
                  selectedSource.kind === "statements"
                    ? S.library.pushStatus
                    : S.library.syncStatus)[selectedSource.last_sync_status]
                }}
              </span>
              <span
                v-if="selectedSource.last_sync_at"
                class="shrink-0 whitespace-nowrap tabular-nums text-ink-2"
              >
                <!-- 本地时区：原先直接截 UTC 原文，与文档列表的时间差着时区 -->
                {{ localDateTime(selectedSource.last_sync_at) }}
              </span>
              <!-- 文档类来源：上次同步拉到的条数 -->
              <span
                v-if="
                  selectedSource.kind !== 'database' &&
                  selectedSource.last_sync_status === 'ok' &&
                  selectedSource.last_sync_added > 0
                "
                class="text-success"
              >
                {{ S.library.lastSyncAdded(selectedSource.last_sync_added) }}
              </span>
              <!-- 数据库来源：新增与更新分开说。「+N」把两笔加在一起，改映射后 60 行更新读起来像
                   新增 60。数字取最近一次同步的账（与同步历史面板同一个查询） -->
              <span
                v-if="lastCounts"
                class="shrink-0 whitespace-nowrap tabular-nums text-success"
                data-testid="source-last-changes"
              >
                {{ lastCounts }}
              </span>
              <!-- 数据库来源：行从表里消失、这个来源写给它的事实随之作废的那些 -->
              <span
                v-if="selectedSource.kind === 'database' && lastRemoved > 0"
                class="shrink-0 whitespace-nowrap tabular-nums text-ink-2"
                data-testid="source-last-removed"
              >
                {{ S.library.runRemoved(lastRemoved) }}
              </span>
              <span
                v-if="selectedSource.last_sync_error"
                class="min-w-0 truncate text-danger"
                :title="selectedSource.last_sync_error"
              >
                {{ selectedSource.last_sync_error }}
              </span>
              <span
                v-if="SYNCING_KINDS.has(selectedSource.kind)"
                class="min-w-0 truncate text-ink-2"
              >
                {{ sourceConfigSummary(selectedSource) }}
              </span>
              <span
                v-if="SYNCING_KINDS.has(selectedSource.kind)"
                class="shrink-0 tabular-nums text-ink-2"
              >
                {{ scheduleLabel(selectedSource) }}
              </span>
              <!-- RSS 内容模式徽标（M1，对照旧仓 Library.tsx:981-987）：模式一眼可辨 -->
              <span
                v-if="selectedSource.kind === 'rss'"
                class="shrink-0 text-ink-2"
              >
                {{
                  rssMode === "full_new_items"
                    ? S.library.rssModeFullShort
                    : S.library.rssModeFeedShort
                }}
              </span>
              <!-- RSS 全文补全进度五计数（M2，对照旧仓 Library.tsx:994-998）：
                   只在这一档开着（服务端 state ≠ disabled）时有话可说 -->
              <span
                v-if="rssHydration"
                class="shrink-0 tabular-nums text-ink-2"
              >
                {{ S.library.rssHydrationCounts(rssHydration) }}
              </span>
            </template>
            <div class="ml-auto flex shrink-0 items-center gap-2">
              <!-- 摄入接口指南（M3，对照旧仓 Library.tsx:1011-1022）：custom 拉取 /
                  api·statements 推送的集成文档随手可达（新标签打开 /docs/ingest）；
                  图标钮与同一行里的按钮同高（32px） -->
              <RouterLink
                v-if="selectedSource.kind === 'custom' || isPushSource(selectedSource)"
                to="/docs/ingest"
                target="_blank"
                class="inline-flex h-8 w-8 items-center justify-center rounded-ctl text-ink-2 transition-colors hover:bg-fill hover:text-ink"
                :title="S.library.ingestGuideTitle"
              >
                <BookOpenIcon width="14" height="14" />
              </RouterLink>
              <!-- 清理缺失（M4，对照旧仓 Library.tsx:1023-1029）：同步后源里消失的
                  文档在这里批量移出。写动作：随本文件权限闸纪律只给非 viewer -->
              <el-button
                v-if="canWrite && selectedSource.missing_count > 0"
                @click="cleaning = true"
              >
                {{ S.library.cleanupMissing(selectedSource.missing_count) }}
              </el-button>
              <el-button
                v-if="isSyncingSource(selectedSource)"
                :type="showHistory ? 'primary' : 'default'"
                @click="showHistory = !showHistory"
              >
                <HistoryIcon width="14" height="14" class="mr-1" />
                {{ S.library.syncHistory }}
              </el-button>
              <!-- 立即同步（M5，对照旧仓 Library.tsx:1041-1049）：拉取型手动触发；
                  来源已在跑/排队（busy）或请求在途时禁用，busy 时图标旋转。
                  写动作：随本文件权限闸纪律只给非 viewer -->
              <el-button
                v-if="canWrite && SYNCING_KINDS.has(selectedSource.kind)"
                :disabled="sourceBusy || syncNow.isPending.value"
                @click="syncNow.mutate(selectedSource.id)"
              >
                <RefreshCwIcon
                  width="14"
                  height="14"
                  class="mr-1"
                  :class="sourceBusy ? 'animate-spin' : ''"
                />
                {{ S.library.syncNow }}
              </el-button>
              <!-- 令牌（M6，对照旧仓 Library.tsx:1050-1057）：api/statements 的常驻
                  密钥入口——查看/轮换不再只在新建后那一拍可达。写动作（弹窗内含
                  轮换）：随本文件权限闸纪律只给非 viewer -->
              <el-button
                v-if="canWrite && isPushSource(selectedSource)"
                @click="
                  tokenTarget = {
                    id: selectedSource.id,
                    kind: selectedSource.kind
                  }
                "
              >
                <KeyRoundIcon width="14" height="14" class="mr-1" />
                {{ S.library.viewToken }}
              </el-button>
              <!-- 来源级重新抽取（M7，对照旧仓 Library.tsx:1058-1067）：有文档且
                  没说「不抽取」（schema 文档，后端会拒）才出现；确认框在下面，
                  轻确认——写动作随本文件权限闸纪律只给非 viewer（原版 editor+） -->
              <el-button
                v-if="
                  canWrite &&
                    selectedSource.doc_count > 0 &&
                    selectedSource.config?.extract !== false
                "
                @click="reExtracting = true"
              >
                <WaypointsIcon width="14" height="14" class="mr-1" />
                {{ S.library.reExtractSource }}
              </el-button>
              <!-- 来源设置（遗留 3 收口，对照旧仓状态条的 Settings 图标钮）：
                  编辑是写动作，随新壳 W2 权限闸纪律只给非 viewer -->
              <el-button
                v-if="canWrite"
                :title="S.library.sourceSettings"
                @click="editingSource = true"
              >
                <SettingsIcon width="14" height="14" />
              </el-button>
            </div>
          </div>
        </div>

        <!-- 抽取进度。数来自服务端，按来源作用域算——翻一页进度条不会跳 -->
        <div
          v-if="(docs.data.value?.extracting ?? 0) > 0"
          class="mb-3 rounded-card border border-line bg-card px-4 py-3"
        >
          <div class="mb-2 flex items-center justify-between text-sub text-ink-2">
            <span>{{
              S.library.extractProgress(
                docs.data.value!.done,
                docs.data.value!.done + docs.data.value!.extracting
              )
            }}</span>
            <span class="tabular-nums text-ink-2">{{
              Math.round(
                (docs.data.value!.done /
                  Math.max(
                    docs.data.value!.done + docs.data.value!.extracting,
                    1
                  )) *
                  100
              )
            }}%</span>
          </div>
          <div class="h-1 overflow-hidden rounded-full bg-fill">
            <div
              class="progress-fill h-full bg-warning"
              :style="{
                width: `${
                  (docs.data.value!.done /
                    Math.max(
                      docs.data.value!.done + docs.data.value!.extracting,
                      1
                    )) *
                  100
                }%`
              }"
            />
          </div>
        </div>

        <!-- 上传中/失败两行：进度反馈在列表上方，不抢正文的位 -->
        <div
          v-if="upload.isPending.value"
          class="mb-3 text-body text-warning"
        >
          {{ S.library.uploading }}
        </div>
        <div
          v-if="upload.isError.value"
          class="mb-3 text-body text-danger"
        >
          {{ S.library.uploadFailed }}: {{ String(upload.error.value) }}
        </div>

        <RunsPanel
          v-if="showHistory && selectedSource"
          :kb-id="kbId"
          :source-id="selectedSource.id"
        />
        <!-- 数据库来源里没有文档：右侧换成它同步进来的实体 -->
        <DatabaseSourceEntities
          v-else-if="selectedSource?.kind === 'database'"
          :key="selectedSource.id"
          :kb-id="kbId"
          :source="selectedSource"
        />
        <template v-else>
          <!-- 搜索卡 + 表格卡（示例系统的列表骨架，与若依列表页 / 个人中心五页同款）。
               外面再包一层带下限的弹性层：上面的状态条 / 进度条把高度吃紧时，
               列表区至少留 260px，再多就整页滚（.list-page 自己是 min-height:0） -->
          <div class="flex min-h-[260px] flex-1 flex-col">
            <div class="list-page">
              <!-- 搜索卡：名称 / 抽取状态。筛选即时生效（都进查询键），「搜索」点了等于
                   再筛一次，「重置」清两个筛子 -->
              <div class="pagecont-top">
                <el-form :inline="true" label-width="68px" @submit.prevent>
                  <el-form-item :label="S.library.colFile">
                    <el-input
                      v-model="filter"
                      :placeholder="S.library.filterPlaceholder"
                      clearable
                      style="width: 240px"
                    />
                  </el-form-item>
                  <!-- 按抽取状态筛。**空 = 不筛**——五篇失败混在二十七篇里，从前只能
                       一页页看。选项写死成那五个：一组固定的管道状态 -->
                  <el-form-item
                    v-if="selection !== 'deleted'"
                    :label="S.library.extractStatus"
                  >
                    <el-select
                      v-model="graphFilter"
                      style="width: 240px"
                      :placeholder="S.library.anyStatus"
                    >
                      <el-option value="" :label="S.library.anyStatus" />
                      <el-option value="failed" :label="S.library.statusFailed" />
                      <el-option value="done" :label="S.library.statusDone" />
                      <el-option value="queued" :label="S.library.statusQueued" />
                      <el-option
                        value="extracting"
                        :label="S.library.statusExtracting"
                      />
                      <el-option value="none" :label="S.library.statusNone" />
                    </el-select>
                  </el-form-item>
                  <el-form-item>
                    <el-button type="primary" icon="Search" @click="page = 0">
                      {{ S.ui.search }}
                    </el-button>
                    <el-button icon="Refresh" @click="resetQuery">
                      {{ S.ui.reset }}
                    </el-button>
                  </el-form-item>
                </el-form>
              </div>

              <!-- 表格卡：它同时是拖放落点的视觉反馈——dragging 时主色描边+光晕，拖放
                   事件仍挂在外层文档区容器上（上传交互零动） -->
              <div
                class="pagecont-bottom lib-table-card"
                :class="dragging ? 'is-dragging' : ''"
              >
                <!-- 工具行：一键重试。**只在真有失败时出现**——没有失败的库不该看到一个点了
                     什么都不会发生的按钮，数字写在按钮上，点之前就知道会动几篇；没有失败时
                     整行不出现。（全库重建原也在这里，2026-12-15 挪进页头的「更多」菜单） -->
                <div v-if="showRetry" class="mb8 flex flex-wrap items-center gap-2">
                  <el-button
                    :disabled="retryFailed.isPending.value"
                    @click="retryFailed.mutate()"
                  >
                    <RefreshCwIcon width="14" height="14" class="mr-1" />
                    {{ S.library.retryFailed(docs.data.value!.failed) }}
                  </el-button>
                </div>

                <!-- 已删除视图（#268）：墓碑在这里等着被恢复或清除。清除只有库管理员能按 -->
                <el-table
                  v-if="selection === 'deleted'"
                  :data="pagedDocs"
                  row-key="id"
                >
                  <el-table-column
                    :label="S.library.colFile"
                    min-width="280"
                    show-overflow-tooltip
                  >
                    <template #default="{ row }">
                      <span class="text-ink-2">{{ row.filename }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column
                    :label="S.library.colSource"
                    min-width="160"
                    show-overflow-tooltip
                  >
                    <template #default="{ row }">
                      <span class="text-ink-2">{{ deletedSourceName(row) }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column
                    :label="S.library.colDeleted"
                    width="180"
                    align="center"
                  >
                    <template #default="{ row }">
                      <span class="tabular-nums text-ink-2">
                        {{ row.deleted_at ? localDateTime(row.deleted_at) : "" }}
                      </span>
                    </template>
                  </el-table-column>
                  <el-table-column :label="S.ui.actions" align="center" width="160">
                    <template #default="{ row }">
                      <el-button
                        link
                        type="primary"
                        :disabled="tombBusy"
                        @click="restore.mutate(row.id)"
                      >
                        {{ S.library.restore }}
                      </el-button>
                      <el-button
                        v-if="isKbAdmin"
                        link
                        type="danger"
                        :disabled="tombBusy"
                        @click="purging = row"
                      >
                        {{ S.library.purge }}
                      </el-button>
                    </template>
                  </el-table-column>
                  <template #empty>{{ S.library.deletedEmpty }}</template>
                </el-table>

                <!-- 文档表：列集与原表一一对应不增删：文件 / [来源] / 状态 / 图谱 / 文本块 /
                     大小 / 操作；行内容=旧壳 write.tsx 行组件逐格迁入模板，删除/重跑解析/
                     重抽/失败原文/丢弃详情的接线全部原样 -->
                <el-table v-else-if="hasDocs" :data="pagedDocs" row-key="id">
                  <!-- 左栏来源栏占掉 256px，1366 宽下表格只剩 822px，七列放不下一行：操作列
                       固定在右端（若依宽表同款），文件名等前面几列横向滚，「操作」始终在眼前 -->
                  <el-table-column
                    :label="S.library.colFile"
                    min-width="240"
                    show-overflow-tooltip
                  >
                    <template #default="{ row }">
                      <RouterLink
                        :to="`/kb/${row.kb_id}/doc/${row.id}`"
                        class="link-inline"
                      >
                        {{ row.filename }}
                      </RouterLink>
                    </template>
                  </el-table-column>
                  <el-table-column
                    v-if="selection === 'all'"
                    :label="S.library.colSource"
                    width="140"
                    show-overflow-tooltip
                  >
                    <template #default="{ row }">
                      <span class="flex items-center gap-2 text-sub text-ink-2">
                        <component
                          :is="rowSourceIcon(row)"
                          :width="12"
                          :height="12"
                          class="shrink-0"
                        />
                        <span class="truncate">
                          {{ docSource(row)?.name ?? S.library.uploads }}
                        </span>
                      </span>
                    </template>
                  </el-table-column>
                  <el-table-column :label="S.library.colStatus" width="140">
                    <template #default="{ row }">
                      <button
                        v-if="row.status === 'failed' && row.error"
                        type="button"
                        class="badge-soft badge-soft-danger"
                        @click="
                          errorView = {
                            file: row.filename,
                            kind: S.library.errorParse,
                            text: row.error
                          }
                        "
                      >
                        <CircleAlertIcon class="shrink-0" width="12" height="12" />
                        {{ statusText(row) }}
                      </button>
                      <span
                        v-else
                        class="badge-soft"
                        :class="
                          row.status === 'failed'
                            ? 'badge-soft-danger'
                            : 'badge-soft-info'
                        "
                      >{{ statusText(row) }}</span>
                      <span
                        v-if="row.missing_since"
                        class="ml-2 text-sub text-ink-2"
                        :title="row.missing_since.slice(0, 16).replace('T', ' ')"
                      >
                        {{ S.library.notInSource }}
                      </span>
                    </template>
                  </el-table-column>
                  <el-table-column :label="S.library.colGraph" width="180">
                    <template #default="{ row }">
                      <button
                        v-if="row.graph_status === 'failed' && row.graph_error"
                        type="button"
                        class="badge-soft badge-soft-danger"
                        @click="
                          errorView = {
                            file: row.filename,
                            kind: S.library.errorGraph,
                            text: row.graph_error
                          }
                        "
                      >
                        <CircleAlertIcon class="shrink-0" width="12" height="12" />
                        {{ graphText(row) }}
                      </button>
                      <span
                        v-else
                        class="badge-soft"
                        :class="
                          row.graph_status === 'failed'
                            ? 'badge-soft-danger'
                            : 'badge-soft-info'
                        "
                      >{{ graphText(row) }}</span>
                      <!-- 抽出来却没落地的事实。不给警示色：漏掉的事实不是故障，是窄本体
                           本来就会做的事。它只是个值得点开看看的数 -->
                      <LinkButton
                        v-if="dropTotal(row.id) > 0"
                        underline
                        class="ml-2 text-ink-2"
                        @click="
                          dropsByDoc.get(row.id) &&
                            (dropsView = {
                              file: row.filename,
                              rows: dropsByDoc.get(row.id)!
                            })
                        "
                      >
                        {{ S.library.dropsChip(dropTotal(row.id)) }}
                      </LinkButton>
                    </template>
                  </el-table-column>
                  <el-table-column
                    :label="S.library.colChunks"
                    width="90"
                    align="center"
                  >
                    <template #default="{ row }">
                      <span class="text-ink-2">{{ row.chunk_count || "—" }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column
                    :label="S.library.colSize"
                    width="90"
                    align="center"
                  >
                    <template #default="{ row }">
                      <span class="text-ink-2">{{ formatSize(row.size_bytes) }}</span>
                    </template>
                  </el-table-column>
                  <!-- 操作列（若依同款：文字链接 + 「操作」表头）。这一格至多一个「再来一次」：
                       重跑解析要 status=failed，重抽要 status=ready，两者互斥 -->
                  <el-table-column
                    :label="S.ui.actions"
                    align="center"
                    width="170"
                    fixed="right"
                  >
                    <template #default="{ row }">
                      <el-button
                        v-if="row.status === 'failed'"
                        link
                        type="primary"
                        :disabled="rowBusy"
                        @click="reprocess.mutate(row.id)"
                      >
                        {{ S.library.reprocess }}
                      </el-button>
                      <!-- done 也可重抽：本体（描述/新类）调整后强制全量重抽正是常规操作 -->
                      <el-button
                        v-else-if="
                          row.status === 'ready' &&
                            ['none', 'failed', 'done'].includes(row.graph_status)
                        "
                        link
                        type="primary"
                        :disabled="rowBusy"
                        @click="extract.mutate(row.id)"
                      >
                        {{ row.graph_status === 'done' ? S.library.reExtract : S.library.extract }}
                      </el-button>
                      <el-button
                        v-if="canWrite"
                        link
                        type="danger"
                        :disabled="rowBusy"
                        @click="remove.mutate(row.id)"
                      >
                        {{ S.library.delete }}
                      </el-button>
                    </template>
                  </el-table-column>
                </el-table>

                <!-- 空态：筛空与库空是两句话；可上传的空库升为虚线拖放卡
                     （--color-border 虚线、拖入态由表格卡的 is-dragging 主色光晕反馈） -->
                <div v-else-if="hasQuery" class="lib-empty lib-fill">
                  {{ S.library.filterNoMatch }}
                </div>
                <div v-else-if="canUpload" class="lib-dropzone lib-fill">
                  <UploadIcon width="22" height="22" class="lib-dropzone-icon" />
                  <p class="lib-dropzone-line">{{ S.library.dropLabel }}</p>
                  <p class="lib-dropzone-formats">{{ S.library.formats }}</p>
                </div>
                <div v-else class="lib-empty lib-fill">
                  {{ S.library.emptyPull }}
                </div>

                <pagination
                  v-show="totalDocs > 0"
                  :total="totalDocs"
                  v-model:page="pageNo"
                  v-model:limit="pageSize"
                />
              </div>
            </div>
          </div>
        </template>
      </div>
    </div>

    <!-- 失败详情 / 丢弃详情两张窗 -->
    <ErrorModal
      v-if="errorView"
      :file="errorView.file"
      :kind="errorView.kind"
      :text="errorView.text"
      @close="errorView = null"
    />
    <DropsModal
      v-if="dropsView"
      :file="dropsView.file"
      :rows="dropsView.rows"
      @close="dropsView = null"
    />
    <!-- 真删：打字级确认（内容没了，回不来） -->
    <DangerConfirm
      v-if="purging"
      :title="S.library.purgeTitle"
      :require-text="purging.filename"
      :confirm-label="S.library.purgeConfirm"
      :cancel-label="S.library.cancel"
      :busy="purge.isPending.value"
      @confirm="purge.mutate(purging.id)"
      @cancel="purging = null"
    />
    <!-- 全库重建：打字级确认（清空图层不可逆）。解锁文本是**库名**（旧仓 kb.name）——
        all 视图标题是静态词「文库」，用它等于没有解锁。
        全站唯一带后果说明的确认框：「重建」二字说不出会清掉待审核项与合并 -->
    <DangerConfirm
      v-if="rebuilding"
      :title="S.library.rebuildTitle"
      :hint="rebuildHint"
      :require-text="kbName"
      :confirm-label="S.library.rebuildConfirm"
      :cancel-label="S.library.cancel"
      :busy="rebuild.isPending.value"
      @confirm="rebuild.mutate()"
      @cancel="rebuilding = false"
    />
    <!-- 清理缺失文档（M4，对照旧仓 Library.tsx:831-841）：确认即执行，无需打字解锁 -->
    <DangerConfirm
      v-if="cleaning && selectedSource"
      :title="S.library.cleanupTitle"
      :confirm-label="S.library.cleanupConfirm"
      :cancel-label="S.library.cancel"
      :busy="cleanupMissing.isPending.value"
      @confirm="cleanupMissing.mutate(selectedSource.id)"
      @cancel="cleaning = false"
    />
    <!-- 来源重抽（M7，对照旧仓 Library.tsx:843-856）：轻确认（不毁数据，只是
         费时费钱），无需打字解锁 -->
    <DangerConfirm
      v-if="reExtracting && selectedSource"
      :title="S.library.reExtractTitle"
      :confirm-label="S.library.reExtractConfirm"
      :cancel-label="S.library.cancel"
      :busy="reExtractSource.isPending.value"
      @confirm="reExtractSource.mutate(selectedSource.id)"
      @cancel="reExtracting = false"
    />

    <!-- 新建来源（W3 补迁）：建成 api/statements 直接转令牌窗（0014 的一次性显形）。
         类型里选「数据库」不在这里建，转给下面的向导 -->
    <SourceModal
      v-if="addingSource"
      :kb-id="kbId"
      :on-done="onSourceCreated"
      :can-create-database="canCreateDatabase"
      :on-database="openWizard"
    />
    <!-- 数据库来源向导（V0127）：新建与改映射共用 -->
    <DatabaseSourceWizard
      v-if="wizardOpen"
      :kb-id="kbId"
      :source="wizardSource"
      :on-done="onWizardDone"
    />
    <!-- 来源设置（遗留 3 收口）：保存 → 关窗失效；删除 → 关窗再删（旧仓同分工）。
        选中来源随查询刷新，删除后 selection 落回 all（removeSource onSuccess） -->
    <SourceEditModal
      v-if="editingSource && selectedSource"
      :kb-id="kbId"
      :source="selectedSource"
      :on-done="closeEdit"
      :on-delete="deleteEditing"
      :on-edit-mapping="() => openWizard(selectedSource)"
    />
    <SourceTokenModal
      v-if="tokenTarget"
      :kb-id="kbId"
      :source-id="tokenTarget.id"
      :kind="tokenTarget.kind"
      :on-close="() => (tokenTarget = null)"
    />
  </div>
</template>

<style scoped lang="scss">
/* 重造层（reskin-b1）：只引令牌（--color-* / --radius-* / --shadow-* /
   --transition-base），禁硬编码色值；卡容器/徽章/表格基础形态来自全局
   .card / .badge-soft / .el-table（theme.scss）。搜索卡 / 表格卡的外观与撑满链在
   theme.scss 的 .list-page，这里不重复。
   统计原是页头下的三张卡（.lib-stats / .lib-stat*），2026-12-15 并进标题行——
   写法与外观住在 PageHeader 的 .page-stat，这里不再有 */

/* ===== 表格卡 ===== */
.lib-table-card {
  /* 拖放落点反馈：主色描边 + 光晕（旧 .highlight 硬编码 rgba 的令牌化替代，
     拖放事件与 dragging 态接线零动） */
  &.is-dragging {
    border-color: var(--color-primary);
    box-shadow:
      var(--shadow-card),
      0 0 0 3px var(--color-primary-glow);
  }
}

/* ===== 空态（筛空 / 拉取型来源空）===== */
.lib-empty {
  display: flex;
  flex-direction: column;
  padding: 48px 0;
  font-size: 14px;
  text-align: center;
  color: var(--color-ink-2);
}

/* 空态 / 拖放卡撑满表格区的剩余空间并把内容拢到中间（表格卡是弹性的） */
.lib-fill {
  flex: 1;
  align-items: center;
  justify-content: center;
  min-height: 160px;
}

/* ===== 拖放上传区（可上传的空库）：虚线卡 ===== */
.lib-dropzone {
  display: flex;
  flex-direction: column;
  gap: 8px;
  align-items: center;
  justify-content: center;
  padding: 24px;
  text-align: center;
  border: 1.5px dashed var(--color-border);
  border-radius: var(--radius-card);
}

.lib-dropzone-icon {
  color: var(--color-ink-3);
}

.lib-dropzone-line {
  margin: 0;
  font-size: 14px;
  color: var(--color-ink-2);
}

.lib-dropzone-formats {
  margin: 0;
  font-size: 13px;
  color: var(--color-ink-3);
}
</style>
