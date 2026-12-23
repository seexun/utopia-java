<!-- 知识库设置（对照旧仓 pages/KbSettings.tsx 全量）：分节（General /
     Members / Activity / Danger）。**每张卡一个保存**——PATCH 本来是部分更新，
     改名字那一下不该把下面的开关一起送上去（九字段分四卡：name/description /
     visibility / materialize_inferences+auto_type_resolution+governance+
     inference_interval_minutes / ontology_lang）。Members 是成员管理写面
     （加人/改角色/移出——open 库没有 viewer 可授）；Activity 是审计台账
     （筛选 + 分页）；Danger 是删库（打字级确认，默认库无此节）。
     2026-12-11 布局重排（用户走查：与整体风格不搭）：reskin-b4 的「居中限宽单列 +
     页头下 el-tabs」改成审查页同构的两栏——左栏分节导航卡、右栏选中节；成员 /
     活动两节照数据映射页的标准列表（搜索栏一行 + 通栏表格 + 文字链接操作列）。
     script 只动 import 与一个纯展示 helper（actorName），四节接线不变。
     2026-12-12 成员 / 活动两节改成示例系统的列表骨架：搜索卡 + 表格卡（el-table +
     分页条），定高撑满、表体在卡内滚——与若依原生列表页、个人中心五页、数据映射页
     同一副。
     2026-12-15 加 Data import（数据导入）一节：RDF 导入的入口从文库页头挪来（用户走查：
     文库页的一行是一篇文档，导进来的本体与实体在文档表里看不见——入口在、结果不在；
     这是库级、低频的一次性动作，与成员、删库同类）。节标题行的主按钮 + 记录表，
     没有筛选所以不给搜索卡；细账与导入流程在 rdf-import-panel.tsx。
     2026-12-23 加「抽取范围」一卡（V0125）：库主人用类别清单（硬闸——清单外的东西不进图）
     与范围说明（软约束——进抽取提示词由模型判断）划定这个库抽什么，两项一个保存，排在
     「本体的语言」之后（两者都是「模型读什么」的设定）。没有说明文字（全站规矩）。 -->
<script setup lang="ts">
import { ref, computed, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { useQuery, useMutation, useQueryClient } from "@tanstack/vue-query";
import { Icon } from "@iconify/vue/dist/offline";
import {
  kbDetail as kbDetailApi,
  updateKb,
  deleteKb,
  kbMembers,
  setKbMember,
  removeKbMember,
  kbAudit
} from "@/api/knowledge/kbs";
import { orgUsers } from "@/api/knowledge/workspaces";
import { failedJobs, requeueJobs } from "@/api/knowledge/alerts";
import { rdfImports, retryRdfImport } from "@/api/knowledge/imports";
import type { AuditEvent, KbMember, RdfImportView } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { LANG_NAMES } from "@/i18n";
import { toast } from "@/domain/toast";
import { localDateTime } from "@/domain/ui";
import { useKbScope } from "@/composables/useKbScope";
/* 库不存在/无权访问的共用状态页（审查 L6） */
import KbScopeStatus from "@/components/knowledge/kb-scope-status/index.vue";
import { useKbRole } from "@/composables/useKbRole";
import { DangerConfirm } from "@/components/knowledge/dialog";
import { UChip } from "@/components/knowledge/kit";
import {
  RdfImportDialog,
  RdfImportDetailDialog,
  canRetryImport,
  importEntitiesCell,
  importVocabularyCell
} from "./rdf-import-panel";
import { importStatusTone } from "./import-tracking";
import { namespaceChanged, prefixesPayload, rowsOf } from "./namespace-form";
import { TableImportDialog } from "./table-import-dialog";

type Section = "general" | "members" | "imports" | "activity" | "danger";

const route = useRoute();
const router = useRouter();
const queryClient = useQueryClient();
// KbScope 对等物（每个 kb 页面 setup 调一次）
const scope = useKbScope();
const kbId = scope.kbId;
const { canWrite } = useKbRole();

const kb = useQuery({
  queryKey: computed(() => ["kbOne", kbId.value]),
  queryFn: () => kbDetailApi(kbId.value),
  enabled: computed(() => !!kbId.value)
});

// 失败任务数与重排（#216）。查询键带库 id，重排后失效重取
const jobs = useQuery({
  queryKey: computed(() => ["jobs", "failed", kbId.value]),
  queryFn: () => failedJobs(kbId.value),
  enabled: computed(() => !!kbId.value)
});
const requeue = useMutation({
  mutationFn: () => requeueJobs(kbId.value),
  onSuccess: r => {
    toast.success(S.kbset.requeued(r.requeued));
    queryClient.invalidateQueries({ queryKey: ["jobs", "failed", kbId.value] });
  },
  onError: (e: Error) => toast.error(e.message)
});

const section = ref<Section>("general");

/* ---------- 常规的六张卡，六个保存（各卡只送自己那几项） ---------- */
const name = ref("");
const desc = ref("");
const visibility = ref<"open" | "restricted">("open");
// **默认关**：推理往账本里写事实，而声明可能是错的
const materialize = ref(false);
// 类型消解自动跑（0016 C2）：只自动落地子树内精化的那一档
const autoResolve = ref(false);
// 治理（0025）：**缺省关**——它会合并实体；打开就开始，关掉就停
const governance = ref(false);
const inferMins = ref(60);
// 缺省中文（V0126 起）：库详情没到之前的瞬时值，到了就被 watch 覆盖
const ontoLang = ref<"en" | "zh">("zh");
/* 命名空间：导出、SPARQL、本体版本快照里给自己铸的 IRI 用的地址，与 Turtle 头 / SPARQL 里的前缀。
   前缀表按行编辑，保存时并成对象 */
const baseIri = ref("");
const prefixRows = ref<{ prefix: string; iri: string }[]>([]);
/* 抽取范围（V0125）：类别清单（空 = 不限类别）与范围说明（空 = 没有）。两样都空 = 不限制。
   清单拷一份出来编辑：el-select 就地改数组，不能动查询缓存里的那份 */
const scopeKinds = ref<string[]>([]);
const scopeText = ref("");
const confirmDelete = ref(false);
const error = ref<string | null>(null);

watch(
  () => kb.data.value,
  k => {
    if (!k) return;
    name.value = k.name;
    desc.value = k.description ?? "";
    visibility.value = k.visibility;
    materialize.value = k.materialize_inferences;
    autoResolve.value = k.auto_type_resolution;
    governance.value = k.governance;
    inferMins.value = k.inference_interval_minutes;
    ontoLang.value = k.ontology_lang;
    baseIri.value = k.base_iri ?? "";
    prefixRows.value = rowsOf(k.prefixes);
    scopeKinds.value = [...k.extraction_kinds];
    scopeText.value = k.extraction_scope ?? "";
  },
  { immediate: true }
);

/** 一张卡的保存：**只送自己那几项**。把整张表一起送过去，等于用改名字的
 *  那一下覆盖别人刚改的开关。 */
function patch(fields: Record<string, unknown>) {
  error.value = null;
  return updateKb(kbId.value, fields)
    .then(() => {
      // 设置页的 mutation 自己失效（kbOne 会话键 + 库列表）
      queryClient.invalidateQueries({ queryKey: ["kbOne", kbId.value] });
      queryClient.invalidateQueries({ queryKey: ["kbs"] });
    })
    .catch((e: Error) => {
      error.value = e.message;
      toast.error(e.message);
    });
}

const saving = ref(false);
const identityDirty = computed(
  () =>
    !!kb.data.value &&
    (name.value.trim() !== kb.data.value.name ||
      desc.value.trim() !== (kb.data.value.description ?? ""))
);
const visibilityDirty = computed(
  () => !!kb.data.value && visibility.value !== kb.data.value.visibility
);
const automationDirty = computed(
  () =>
    !!kb.data.value &&
    (materialize.value !== kb.data.value.materialize_inferences ||
      autoResolve.value !== kb.data.value.auto_type_resolution ||
      governance.value !== kb.data.value.governance ||
      inferMins.value !== kb.data.value.inference_interval_minutes)
);
const langDirty = computed(
  () => !!kb.data.value && ontoLang.value !== kb.data.value.ontology_lang
);
/** 地址或前缀表有一样与库里存的不一样，就是改过（比较形状见 namespace-form） */
const namespaceDirty = computed(() =>
  namespaceChanged(baseIri.value, prefixRows.value, kb.data.value ?? {})
);
const scopeDirty = computed(
  () =>
    !!kb.data.value &&
    (JSON.stringify(scopeKinds.value.map(k => k.trim())) !==
      JSON.stringify(kb.data.value.extraction_kinds) ||
      scopeText.value.trim() !== (kb.data.value.extraction_scope ?? ""))
);
const justSaved = ref("");
async function save(card: string, fields: Record<string, unknown>) {
  saving.value = true;
  await patch(fields);
  saving.value = false;
  justSaved.value = card;
  window.setTimeout(() => (justSaved.value = ""), 2500);
}

const removeKb = useMutation({
  mutationFn: () => deleteKb(kbId.value),
  onSuccess: () => {
    queryClient.invalidateQueries({ queryKey: ["kbs"] });
    toast.success(S.toast.deleted);
    router.push(`/kb/${kbId.value}/library`);
  },
  onError: (e: Error) => toast.error(e.message)
});

const isDefault = computed(() => kb.data.value?.is_default ?? false);
const sections = computed(() => {
  const out: { key: Section; label: string; icon: string; warn?: boolean }[] = [
    { key: "general", label: S.kbset.general, icon: "lucide:settings-2" },
    { key: "members", label: S.kbset.members, icon: "lucide:users" },
    { key: "imports", label: S.kbset.imports, icon: "lucide:database" },
    { key: "activity", label: S.kbset.activity, icon: "lucide:history" }
  ];
  // 默认库不可删除：danger 节整个不出现
  if (!isDefault.value)
    out.push({
      key: "danger",
      label: S.kbset.danger,
      icon: "lucide:triangle-alert",
      warn: true
    });
  return out;
});

function auditDetailName(e: AuditEvent): string {
  const d = e.detail;
  const cand = [d.label, d.name, d.filename, d.key, d.role];
  const hit = cand.find(v => typeof v === "string" && v);
  return typeof hit === "string" ? hit : "";
}

/** 操作人名：有名字用名字；没有名字按 actor_id 分两种——有 id 是账号已移除，
 *  没有 id 是引擎动作（裁决器的算裁决器，其余算引擎） */
function actorName(e: AuditEvent): string {
  return (
    e.actor_name ??
    (e.actor_id
      ? S.kbset.deletedUser
      : e.action.startsWith("review.")
        ? S.kbset.adjudicator
        : S.kbset.engine)
  );
}

/* ---------- 成员（写面）：open 库没有 viewer 可授 ---------- */
const KB_ROLES = [
  { value: "viewer", label: S.kbset.roles.viewer },
  { value: "editor", label: S.kbset.roles.editor },
  { value: "admin", label: S.kbset.roles.admin }
];
function rolesFor(isOpen: boolean) {
  return isOpen ? KB_ROLES.filter(r => r.value !== "viewer") : KB_ROLES;
}
const members = useQuery({
  queryKey: computed(() => ["kbMembers", kbId.value]),
  queryFn: () => kbMembers(kbId.value),
  enabled: computed(() => !!kbId.value && section.value === "members")
});
const users = useQuery({
  queryKey: ["orgUsers"],
  queryFn: orgUsers,
  enabled: computed(() => section.value === "members")
});
const memberFilter = ref("");
const memberRoleFilter = ref("all");
const adding = ref(false);
const addUserId = ref("");
const addRole = ref("editor");
const editingRole = ref<string | null>(null);

const isOpenKb = computed(() => kb.data.value?.visibility === "open");
watch(isOpenKb, open => (addRole.value = open ? "editor" : "viewer"), {
  immediate: true
});

/** open 库里 role=viewer 的一行等价于没有这一行；不算进 memberIds 是配套的一半 */
const listed = computed(() =>
  (members.data.value?.members ?? []).filter(
    m => !isOpenKb.value || m.role !== "viewer"
  )
);
const memberIds = computed(() => new Set(listed.value.map(m => m.user_id)));
const addable = computed(() =>
  (users.data.value ?? []).filter(u => !memberIds.value.has(u.id))
);
const memberQ = computed(() => memberFilter.value.trim().toLowerCase());
const shownMembers = computed(() =>
  listed.value
    .filter(
      m => memberRoleFilter.value === "all" || m.role === memberRoleFilter.value
    )
    .filter(
      m =>
        !memberQ.value ||
        m.display_name.toLowerCase().includes(memberQ.value) ||
        m.email.toLowerCase().includes(memberQ.value)
    )
);
/* 分页条是列表页骨架自带的那一条：名单在客户端，按页切片。筛选一变回第一页 */
const memberPage = ref(1);
const memberPageSize = ref(10);
const pagedMembers = computed(() =>
  shownMembers.value.slice(
    (memberPage.value - 1) * memberPageSize.value,
    memberPage.value * memberPageSize.value
  )
);
function resetMemberQuery() {
  memberFilter.value = "";
  memberRoleFilter.value = "all";
  memberPage.value = 1;
}

async function setMember(userId: string, role: string) {
  try {
    await setKbMember(kbId.value, userId, role);
    addUserId.value = "";
    queryClient.invalidateQueries({ queryKey: ["kbMembers", kbId.value] });
    toast.success(S.toast.saved);
  } catch (e) {
    toast.error(e instanceof Error ? e.message : String(e));
  }
}
async function removeMember(userId: string) {
  try {
    await removeKbMember(kbId.value, userId);
    queryClient.invalidateQueries({ queryKey: ["kbMembers", kbId.value] });
    toast.success(S.toast.deleted);
  } catch (e) {
    toast.error(e instanceof Error ? e.message : String(e));
  }
}

/* ---------- 活动台账（筛选按真实查法来） ---------- */
const auditAction = ref("");
const auditSince = ref("");
const auditUntil = ref("");
const auditPage = ref(0);
/* 分页条是列表页骨架自带的那一条：服务端分页，页长跟着分页条走（10 / 20 / 30 / 50）。
   auditPage 仍是 0 基（算 offset 用），auditPageNo 是给分页条的 1 基页码 */
const auditPageSize = ref(10);
const auditPageNo = computed({
  get: () => auditPage.value + 1,
  set: (v: number) => (auditPage.value = v - 1)
});
/** 起止日期给日期范围选择器（[起, 止]，YYYY-MM-DD；清空是 null） */
const auditRange = computed({
  get: () =>
    auditSince.value && auditUntil.value
      ? [auditSince.value, auditUntil.value]
      : [],
  set: (v: string[] | null) => {
    auditSince.value = v?.[0] ?? "";
    auditUntil.value = v?.[1] ?? "";
  }
});
const audit = useQuery({
  queryKey: computed(() => [
    "kbAudit",
    kbId.value,
    auditAction.value,
    auditSince.value,
    auditUntil.value,
    auditPage.value,
    auditPageSize.value
  ]),
  queryFn: () =>
    kbAudit(kbId.value, {
      action: auditAction.value || undefined,
      since: auditSince.value || undefined,
      until: auditUntil.value || undefined,
      limit: auditPageSize.value,
      offset: auditPage.value * auditPageSize.value
    }),
  enabled: computed(() => !!kbId.value && section.value === "activity"),
  placeholderData: (prev: unknown) => prev as never
});
const auditEvents = computed(() => audit.data.value?.events ?? []);
const auditTotal = computed(() => audit.data.value?.total ?? 0);
function resetAudit(fn: () => void) {
  fn();
  auditPage.value = 0;
}
/** 搜索栏「重置」（若依列表页同款）：动作回全部、清起止日期 */
function resetAuditQuery() {
  auditAction.value = "";
  auditSince.value = "";
  auditUntil.value = "";
}

/* ---------- 数据导入（RDF：一个文件可以同时带本体与实例数据；表格：一张表按映射落成实体与事实）----------
   记录表 + 三个写入口（节标题行的「导入 RDF」「导入表格」、行里的「重新导入」）。两类导入
   各有自己的对话框，「重新导入」按那条记录是哪一类打开对应的那个、盯着新任务。
   对话框跑完任务失效的是同一个键 ["rdf-imports", kbId]——这张表自己跟上 */
const imports = useQuery({
  queryKey: computed(() => ["rdf-imports", kbId.value]),
  queryFn: () => rdfImports(kbId.value),
  enabled: computed(() => !!kbId.value && section.value === "imports"),
  // 有排队 / 跑着的记录时每 1.5 秒看一眼（与对话框里盯进度同一个节奏），都停了就不轮询。
  // 对话框关着的时候进度条不在了，这张表就是唯一的进度面
  refetchInterval: query => {
    const rows = query.state.data?.imports ?? [];
    return rows.some(im => im.status === "queued" || im.status === "running") ? 1500 : false;
  }
});
const importRows = computed(() => imports.data.value?.imports ?? []);
/* 分页条是列表页骨架自带的那一条：记录在客户端，按页切片 */
const importPage = ref(1);
const importPageSize = ref(10);
const pagedImports = computed(() =>
  importRows.value.slice(
    (importPage.value - 1) * importPageSize.value,
    importPage.value * importPageSize.value
  )
);
const importing = ref(false);
const tableImporting = ref(false);
/** 对话框打开后要盯的那条：「重新导入」排出来的新任务；全新导入是 null */
const importTrackId = ref<string | null>(null);
const retryingImport = ref<string | null>(null);
const importDetail = ref<RdfImportView | null>(null);
function openImport() {
  importTrackId.value = null;
  importing.value = true;
}
function openTableImport() {
  importTrackId.value = null;
  tableImporting.value = true;
}
async function retryImport(im: RdfImportView) {
  retryingImport.value = im.id;
  try {
    const res = await retryRdfImport(kbId.value, im.id);
    queryClient.invalidateQueries({ queryKey: ["rdf-imports", kbId.value] });
    importTrackId.value = res.id;
    if (im.kind === "table") {
      tableImporting.value = true;
    } else {
      importing.value = true;
    }
  } catch (e) {
    toast.error(e instanceof Error ? e.message : String(e));
  }
  retryingImport.value = null;
}
</script>

<template>
  <kb-scope-status
    v-if="scope.noAccess.value"
    :status="scope.noAccess.value.status"
  />
  <div v-else class="knowledge-page h-full overflow-y-auto overscroll-contain">
    <!-- 2026-12-11 布局重排（用户走查：与整体风格不搭）：两栏——左=分节导航卡，
         右=选中节（审查页同构）；整页单列滚动（检索/文库/审查同款根）。section ref
         仍是分节的唯一事实源——四节内容、成员/台账查询的 enabled 闸、弹窗接线
         原样（每张卡一个保存的语义不变）。注意：本注释必须留在根 div 内——dev
         模式根级注释是真实节点，会让组件根变 Fragment，AppMain 的
         <Transition mode="out-in"> 离场卡死后吞掉 enter，渲染空白主区。
         2026-12-12 成员 / 活动两节改成示例系统的列表骨架（与若依原生列表页、个人中心
         五页同款）：搜索卡（.pagecont-top）+ 表格卡（.pagecont-bottom：el-table + 分页条）。
         右栏因此定高（h-full）：表格卡吃掉余下高度、表体在卡内滚（.list-page，见
         theme.scss）；常规 / 危险操作两节内容超长时照旧整页滚动。 -->
    <div class="h-full">
      <div class="flex h-full items-start gap-[15px]">
        <!-- 左：分节导航卡（审查页队列导航同款：选中行浅底 + 主色字）。库名不在
             这里重复——左下角库切换器常驻显示当前库名（审查/映射页同口径）。
             danger 节默认库不出现（sections computed 原样） -->
        <div
          class="card sticky top-0 max-h-[calc(100vh-140px)] w-[250px] shrink-0 self-start overflow-y-auto"
        >
          <h1
            class="border-b border-line pb-2.5 text-page leading-[1.3] font-extrabold text-ink"
          >
            {{ S.kbset.title }}
          </h1>
          <nav class="pt-2">
            <button
              v-for="s in sections"
              :key="s.key"
              type="button"
              class="flex w-full items-center gap-2 rounded-ctl px-2.5 py-[7px] text-left text-sub hover:bg-primary-soft"
              :class="section === s.key && 'bg-primary-soft font-medium text-link'"
              @click="section = s.key"
            >
              <Icon
                :icon="s.icon"
                width="14"
                height="14"
                class="shrink-0"
                :class="s.warn ? 'text-warning' : undefined"
              />
              <span class="truncate">{{ s.label }}</span>
            </button>
          </nav>
        </div>

        <!-- 右：选中节 = 节标题行（+ 说明 / 本节唯一主行动）+ 卡，审查页右栏同位。
             定高的纵向弹性层：成员 / 活动两节的 .list-page 吃掉余下高度 -->
        <div class="flex h-full min-h-0 min-w-0 flex-1 flex-col">
          <!-- ======== General：一张卡是一个保存单位 ======== -->
          <template v-if="section === 'general'">
            <div class="mb-4">
              <h2 class="text-card-title font-semibold text-ink">
                {{ S.kbset.general }}
              </h2>
            </div>
            <div class="space-y-4">
              <!-- 身份：名字 + 描述 -->
              <div class="rounded-card border border-line bg-card">
                <div class="flex-bc gap-3 border-b border-line px-5 py-4">
                  <div class="min-w-0 text-card-title font-semibold text-ink">
                    {{ S.kbset.cardIdentity }}
                  </div>
                  <div class="flex shrink-0 items-center gap-2">
                    <span
                      v-if="justSaved === 'identity' && !identityDirty"
                      class="text-sub text-ink-2"
                      >{{ S.kbset.saved }}</span
                    >
                    <el-button
                      type="primary"
                      :disabled="!name.trim() || !identityDirty || saving"
                      @click="
                        save('identity', {
                          name: name.trim(),
                          // 空串才是「清空描述」：null 在服务端是 COALESCE 的「这项不改」
                          description: desc.trim()
                        })
                      "
                    >
                      {{ S.kbset.save }}
                    </el-button>
                  </div>
                </div>
                <div class="space-y-3 px-5 py-4">
                  <!-- 名字最长 64 个字符：收在 max-w-xl，与个人资料的「显示名称」同宽 -->
                  <div class="form-row max-w-xl">
                    <label class="text-body font-bold text-ink">{{
                      S.settings.kbs.name
                    }}</label>
                    <el-input v-model="name" class="w-full" />
                  </div>
                  <!-- 描述不限长，但输入框与名字同宽：右栏整幅通栏，拉满一行不成样子 -->
                  <div class="form-row max-w-xl">
                    <label class="text-body font-bold text-ink">{{
                      S.settings.kbs.description
                    }}</label>
                    <el-input v-model="desc" class="w-full" />
                  </div>
                </div>
              </div>

              <!-- 可见性：默认库锁死（卡还在，但没有保存——没有可改的东西就不摆按钮） -->
              <div class="rounded-card border border-line bg-card">
                <div class="flex-bc gap-3 border-b border-line px-5 py-4">
                  <div class="min-w-0 text-card-title font-semibold text-ink">
                    {{ S.settings.kbs.visibility }}
                  </div>
                  <div v-if="!isDefault" class="flex shrink-0 items-center gap-2">
                    <span
                      v-if="justSaved === 'visibility' && !visibilityDirty"
                      class="text-sub text-ink-2"
                      >{{ S.kbset.saved }}</span
                    >
                    <el-button
                      type="primary"
                      :disabled="!visibilityDirty || saving"
                      @click="save('visibility', { visibility })"
                    >
                      {{ S.kbset.save }}
                    </el-button>
                  </div>
                </div>
                <div class="px-5 py-4">
                  <div
                    v-if="isDefault"
                    class="flex w-fit items-center gap-2 rounded-ctl border border-line px-3 py-2 text-aux text-ink-2"
                  >
                    <Icon
                      icon="lucide:lock"
                      width="11"
                      height="11"
                      class="shrink-0 text-ink-2"
                    />
                    {{ S.kbset.defaultOpenLabel }}
                  </div>
                  <div v-else class="flex w-fit gap-1 rounded-ctl bg-fill p-1">
                    <button
                      v-for="v in [
                        { k: 'open', label: S.account.kbOpen },
                        { k: 'restricted', label: S.settings.kbs.visRestricted }
                      ] as const"
                      :key="v.k"
                      type="button"
                      class="rounded-ctl px-3 py-1 text-sub font-medium transition-colors"
                      :class="
                        visibility === v.k
                          ? 'bg-card text-link shadow-card'
                          : 'text-ink-2 hover:text-ink'
                      "
                      @click="visibility = v.k"
                    >
                      {{ v.label }}
                    </button>
                  </div>
                </div>
              </div>

              <!-- 自动化：推理 / 类型消解 / 治理（0025）。四字段一次保存 -->
              <div class="rounded-card border border-line bg-card">
                <div class="flex-bc gap-3 border-b border-line px-5 py-4">
                  <div class="min-w-0 text-card-title font-semibold text-ink">
                    {{ S.kbset.cardAutomation }}
                  </div>
                  <div class="flex shrink-0 items-center gap-2">
                    <span
                      v-if="justSaved === 'automation' && !automationDirty"
                      class="text-sub text-ink-2"
                      >{{ S.kbset.saved }}</span
                    >
                    <el-button
                      type="primary"
                      :disabled="!automationDirty || saving"
                      @click="
                        save('automation', {
                          materialize_inferences: materialize,
                          auto_type_resolution: autoResolve,
                          governance,
                          inference_interval_minutes: inferMins
                        })
                      "
                    >
                      {{ S.kbset.save }}
                    </el-button>
                  </div>
                </div>
                <div class="space-y-3 px-5 py-4">
                  <!-- 物化推理：**默认关**。它动的是账本——按公理往图里写事实 -->
                  <div>
                    <el-checkbox
                      v-model="materialize"
                      :label="S.kbset.materialize"
                    />
                  </div>
                  <!-- 重推间隔。**只在开着的时候露出来**——关着时它不影响任何事 -->
                  <div
                    v-if="materialize"
                    class="flex flex-wrap items-center gap-2 pl-6"
                  >
                    <label class="text-sub font-medium text-ink-2">{{
                      S.kbset.inferEvery
                    }}</label>
                    <el-input
                      v-model.number="inferMins"
                      type="number"
                      :min="5"
                      :max="10080"
                      class="tabular-nums"
                      style="width: 6rem"
                      size="small"
                    />
                    <span class="text-sub text-ink-2">{{ S.kbset.minutes }}</span>
                    <span
                      v-if="kb.data.value?.last_inference_at"
                      class="text-aux text-ink-2"
                    >
                      {{
                        S.kbset.lastInference(
                          localDateTime(kb.data.value.last_inference_at)
                        )
                      }}
                    </span>
                  </div>
                  <!-- 类型消解自动跑：只自动改子树内精化的那一档，跨轴的仍留给人 -->
                  <div>
                    <el-checkbox
                      v-model="autoResolve"
                      :label="S.kbset.autoResolveTypes"
                    />
                  </div>
                  <!-- 治理（0025）：agent 按先进先出过等人的重复对，先读台账里人的先例再裁 -->
                  <div>
                    <el-checkbox v-model="governance" :label="S.kbset.governance" />
                  </div>
                </div>
              </div>

              <!-- 语料语言。**不是界面语言**——类描述逐字进抽取提示词，跟文档走不跟读者走 -->
              <div class="rounded-card border border-line bg-card">
                <div class="flex-bc gap-3 border-b border-line px-5 py-4">
                  <div class="min-w-0 text-card-title font-semibold text-ink">
                    {{ S.kbset.ontologyLang }}
                  </div>
                  <div class="flex shrink-0 items-center gap-2">
                    <span
                      v-if="justSaved === 'lang' && !langDirty"
                      class="text-sub text-ink-2"
                      >{{ S.kbset.saved }}</span
                    >
                    <el-button
                      type="primary"
                      :disabled="!langDirty || saving"
                      @click="save('lang', { ontology_lang: ontoLang })"
                    >
                      {{ S.kbset.save }}
                    </el-button>
                  </div>
                </div>
                <div class="px-5 py-4">
                  <div class="flex w-fit gap-1 rounded-ctl bg-fill p-1">
                    <button
                      v-for="l in ['en', 'zh'] as const"
                      :key="l"
                      type="button"
                      class="rounded-ctl px-3 py-1 text-sub font-medium transition-colors"
                      :class="
                        ontoLang === l
                          ? 'bg-card text-link shadow-card'
                          : 'text-ink-2 hover:text-ink'
                      "
                      @click="ontoLang = l"
                    >
                      {{ LANG_NAMES[l] }}
                    </button>
                  </div>
                </div>
              </div>

              <!-- 抽取范围（V0125）：类别清单是硬闸（清单外的东西不进图），范围说明进提示词由模型
                   判断。两项一个保存。类别用可新建的多选——回车成词，省掉一套分隔符规则 -->
              <div
                class="rounded-card border border-line bg-card"
                data-testid="kb-scope-card"
              >
                <div class="flex-bc gap-3 border-b border-line px-5 py-4">
                  <div class="min-w-0 text-card-title font-semibold text-ink">
                    {{ S.kbset.cardScope }}
                  </div>
                  <div class="flex shrink-0 items-center gap-2">
                    <span
                      v-if="justSaved === 'scope' && !scopeDirty"
                      class="text-sub text-ink-2"
                      >{{ S.kbset.saved }}</span
                    >
                    <el-button
                      type="primary"
                      :disabled="!scopeDirty || saving"
                      data-testid="kb-scope-save"
                      @click="
                        save('scope', {
                          extraction_kinds: scopeKinds.map(k => k.trim()),
                          extraction_scope: scopeText.trim()
                        })
                      "
                    >
                      {{ S.kbset.save }}
                    </el-button>
                  </div>
                </div>
                <div class="space-y-3 px-5 py-4">
                  <div class="form-row max-w-xl">
                    <label class="text-body font-bold text-ink">{{
                      S.kbset.scopeKinds
                    }}</label>
                    <el-select
                      v-model="scopeKinds"
                      multiple
                      filterable
                      allow-create
                      default-first-option
                      :reserve-keyword="false"
                      :placeholder="S.kbset.scopeKindsPlaceholder"
                      class="w-full"
                      data-testid="kb-scope-kinds"
                    />
                  </div>
                  <div class="form-row max-w-xl">
                    <label class="text-body font-bold text-ink">{{
                      S.kbset.scopeText
                    }}</label>
                    <el-input
                      v-model="scopeText"
                      type="textarea"
                      :rows="4"
                      class="w-full"
                      data-testid="kb-scope-text"
                    />
                  </div>
                </div>
              </div>

              <!-- 命名空间：导出、SPARQL、本体版本快照里给自己铸的 IRI 用的地址，与带出去的前缀 -->
              <div
                class="rounded-card border border-line bg-card"
                data-testid="kb-namespace-card"
              >
                <div class="flex-bc gap-3 border-b border-line px-5 py-4">
                  <div class="min-w-0 text-card-title font-semibold text-ink">
                    {{ S.kbset.cardNamespace }}
                  </div>
                  <div class="flex shrink-0 items-center gap-2">
                    <span
                      v-if="justSaved === 'namespace' && !namespaceDirty"
                      class="text-sub text-ink-2"
                      >{{ S.kbset.saved }}</span
                    >
                    <el-button
                      type="primary"
                      :disabled="!namespaceDirty || saving"
                      data-testid="kb-namespace-save"
                      @click="
                        save('namespace', {
                          base_iri: baseIri.trim(),
                          prefixes: prefixesPayload(prefixRows)
                        })
                      "
                    >
                      {{ S.kbset.save }}
                    </el-button>
                  </div>
                </div>
                <div class="space-y-3 px-5 py-4">
                  <div class="form-row max-w-xl">
                    <label class="text-body font-bold text-ink">{{ S.kbset.nsBaseLabel }}</label>
                    <el-input v-model="baseIri" class="w-full" data-testid="kb-base-iri" />
                  </div>
                  <div class="form-row max-w-xl">
                    <label class="text-body font-bold text-ink">{{
                      S.kbset.nsPrefixesLabel
                    }}</label>
                    <div class="w-full space-y-2" data-testid="kb-prefixes">
                      <div
                        v-for="(row, i) in prefixRows"
                        :key="i"
                        class="flex gap-2"
                        data-testid="kb-prefix-row"
                      >
                        <!-- 宽度类带 !：el-input 根上的 width 走未分层的 --el-input-width，恒压过普通的宽度类 -->
                        <el-input
                          v-model="row.prefix"
                          class="w-32! shrink-0"
                          data-testid="kb-prefix-name"
                        />
                        <el-input v-model="row.iri" class="flex-1" data-testid="kb-prefix-iri" />
                        <el-button
                          link
                          type="danger"
                          data-testid="kb-prefix-remove"
                          @click="prefixRows.splice(i, 1)"
                        >
                          {{ S.kbset.remove }}
                        </el-button>
                      </div>
                    </div>
                  </div>
                  <el-button
                    link
                    type="primary"
                    data-testid="kb-prefix-add"
                    @click="prefixRows.push({ prefix: '', iri: '' })"
                  >
                    {{ S.kbset.nsAddPrefix }}
                  </el-button>
                </div>
              </div>

              <!-- 失败的任务（#216）：有才露出来。不是设置，是一个动作 -->
              <div
                v-if="(jobs.data.value?.failed ?? 0) > 0"
                class="flex-bc gap-3 rounded-card border border-line bg-card px-5 py-4"
              >
                <div class="text-card-title font-semibold text-ink">
                  {{ S.kbset.cardJobs }}
                  <span class="ml-2 font-normal text-ink-2">
                    {{ S.kbset.failedJobs(jobs.data.value!.failed) }}
                  </span>
                </div>
                <el-button
                  :disabled="requeue.isPending.value"
                  @click="requeue.mutate()"
                >
                  {{ S.kbset.requeue }}
                </el-button>
              </div>
            </div>
          </template>

          <!-- ======== Members（写面）：搜索卡 + 表格卡 ======== -->
          <template v-if="section === 'members'">
            <!-- 节标题；右侧动作区是本节唯一的主行动（页头同位） -->
            <div class="mb-4 flex shrink-0 items-start justify-between gap-4">
              <h2 class="min-w-0 text-card-title font-semibold text-ink">
                {{ S.kbset.members }}
              </h2>
              <el-button type="primary" class="shrink-0" @click="adding = true">
                <Icon icon="lucide:plus" width="14" height="14" class="mr-1" />
                {{ S.kbset.addMemberTitle }}
              </el-button>
            </div>

            <div class="list-page">
              <!-- 搜索卡：用户 / 角色。筛选即时生效，「搜索」点了等于再筛一次，「重置」
                   回到全部角色、无关键词、第一页 -->
              <div class="pagecont-top">
                <el-form :inline="true" label-width="68px" @submit.prevent>
                  <el-form-item :label="S.members.userLabel">
                    <el-input
                      v-model="memberFilter"
                      :placeholder="S.settings.searchUsers"
                      clearable
                      style="width: 240px"
                      @input="memberPage = 1"
                    />
                  </el-form-item>
                  <el-form-item :label="S.members.roleLabel">
                    <el-select
                      v-model="memberRoleFilter"
                      style="width: 240px"
                      @change="memberPage = 1"
                    >
                      <el-option value="all" :label="S.members.filterAllRoles" />
                      <el-option
                        v-for="r in rolesFor(isOpenKb)"
                        :key="r.value"
                        :value="r.value"
                        :label="r.label"
                      />
                    </el-select>
                  </el-form-item>
                  <el-form-item>
                    <el-button
                      type="primary"
                      icon="Search"
                      @click="memberPage = 1"
                    >
                      {{ S.ui.search }}
                    </el-button>
                    <el-button icon="Refresh" @click="resetMemberQuery">
                      {{ S.ui.reset }}
                    </el-button>
                  </el-form-item>
                </el-form>
              </div>

              <!-- 表格卡。角色与操作定宽收在右端：名单按「左边是谁、右边是什么角色 +
                   动作」扫读，通栏的余量全给身份列 -->
              <div class="pagecont-bottom">
                <el-table
                  v-loading="members.isLoading.value"
                  :data="pagedMembers"
                  row-key="user_id"
                >
                  <el-table-column :label="S.members.userLabel" min-width="280">
                    <template #default="{ row: m }">
                      <div class="text-ink">{{ m.display_name }}</div>
                      <div class="text-sub text-ink-2">{{ m.email }}</div>
                    </template>
                  </el-table-column>
                  <el-table-column :label="S.members.roleLabel" width="200">
                    <template #default="{ row: m }">
                      <!-- 静态文字，点一下才变成下拉：一列下拉框会把只读名单看成待填的表 -->
                      <el-select
                        v-if="editingRole === m.user_id"
                        size="small"
                        style="width: 7rem"
                        :model-value="m.role"
                        @change="
                          (r: string) => {
                            editingRole = null;
                            if (r !== m.role) setMember(m.user_id, r);
                          }
                        "
                      >
                        <el-option
                          v-for="r in rolesFor(isOpenKb)"
                          :key="r.value"
                          :value="r.value"
                          :label="r.label"
                        />
                      </el-select>
                      <el-button
                        v-else
                        link
                        type="primary"
                        @click="editingRole = m.user_id"
                      >
                        {{
                          S.kbset.roles[
                            m.role as keyof typeof S.kbset.roles
                          ] ?? m.role
                        }}
                      </el-button>
                    </template>
                  </el-table-column>
                  <!-- 操作列：文字链接；移除走危险字色 -->
                  <el-table-column :label="S.ui.actions" width="120" align="center">
                    <template #default="{ row: m }">
                      <el-button
                        link
                        type="danger"
                        @click="removeMember(m.user_id)"
                      >
                        {{ S.kbset.remove }}
                      </el-button>
                    </template>
                  </el-table-column>
                  <!-- 一个人都没有，与「筛没了」是两回事 -->
                  <template #empty>
                    <div class="py-8 text-body text-ink-2">
                      {{
                        listed.length === 0
                          ? isOpenKb
                            ? S.kbset.noWriters
                            : S.kbset.noMembers
                          : S.ui.noMatches
                      }}
                    </div>
                  </template>
                </el-table>
                <pagination
                  v-show="shownMembers.length > 0"
                  :total="shownMembers.length"
                  v-model:page="memberPage"
                  v-model:limit="memberPageSize"
                />
              </div>
            </div>
          </template>

          <!-- ======== 数据导入（RDF：本体与实体数据；表格：按映射落实体与事实）：节标题行 + 表格卡。
               没有筛选，不给搜索卡 ======== -->
          <template v-if="section === 'imports'">
            <!-- 节标题；右侧动作区是两个导入入口（成员节同位）。导入是写动作：只读成员不给入口
                 （原在文库页时与「上传」同一道闸，点了也只会在提交时被拒） -->
            <div class="mb-4 flex shrink-0 items-start justify-between gap-4">
              <h2 class="min-w-0 text-card-title font-semibold text-ink">
                {{ S.kbset.imports }}
              </h2>
              <div v-if="canWrite" class="flex shrink-0 items-center gap-2">
                <el-button type="primary" @click="openImport">
                  <Icon icon="lucide:upload" width="14" height="14" class="mr-1" />
                  {{ S.rdfImport.title }}
                </el-button>
                <el-button @click="openTableImport">
                  <Icon icon="lucide:table" width="14" height="14" class="mr-1" />
                  {{ S.tableImport.title }}
                </el-button>
              </div>
            </div>

            <!-- 表格卡：一行一次导入（两部分的计数、状态），细账在「详情」里 -->
            <div class="list-page">
              <div class="pagecont-bottom">
                <el-table
                  v-loading="imports.isLoading.value"
                  :data="pagedImports"
                  row-key="id"
                >
                  <!-- 两行：文件名（前面是类型标签）+ 谁什么时候导的（成员表「名字 + 邮箱」同一个写法）。
                       1366 宽下内容区只有 829px：「导入人 · 时间」单摆一列，各列宽度加起来
                       会把最右的「操作」列挤出可视区（2026-12-15 走查）。
                       「操作」列定宽 176：英文的「Import again」「Detail」并排要这么多，
                       窄了会摞成两行；其余弹性列在 1366 下刚好铺满 -->
                  <el-table-column :label="S.rdfImport.colFile" min-width="200">
                    <template #default="{ row: im }">
                      <div class="flex items-center gap-2">
                        <UChip tone="neutral">{{ im.kind === "table" ? S.tableImport.tag : "RDF" }}</UChip>
                        <span class="truncate font-mono text-ink" :title="im.filename">
                          {{ im.filename }}
                        </span>
                      </div>
                      <div class="truncate text-sub text-ink-2">
                        {{
                          S.rdfImport.by(
                            im.imported_by_name ?? "—",
                            localDateTime(im.imported_at).slice(0, 16)
                          )
                        }}
                      </div>
                    </template>
                  </el-table-column>
                  <el-table-column :label="S.rdfImport.colStatus" width="104" align="center">
                    <template #default="{ row: im }">
                      <UChip :tone="importStatusTone(im.status)">
                        {{ S.rdfImport.status[im.status] }}
                      </UChip>
                    </template>
                  </el-table-column>
                  <el-table-column :label="S.rdfImport.colVocabulary" min-width="150" align="center">
                    <template #default="{ row: im }">
                      <span class="tabular-nums">{{ importVocabularyCell(im) }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column :label="S.rdfImport.colEntities" min-width="160" align="center">
                    <template #default="{ row: im }">
                      <span class="tabular-nums">{{ importEntitiesCell(im) }}</span>
                    </template>
                  </el-table-column>
                  <!-- 操作列：文字链接。「重新导入」是写动作，只读成员只留「详情」 -->
                  <el-table-column :label="S.ui.actions" width="176" align="center">
                    <template #default="{ row: im }">
                      <el-button
                        v-if="canWrite && canRetryImport(im)"
                        link
                        type="primary"
                        :loading="retryingImport === im.id"
                        @click="retryImport(im)"
                      >
                        {{ S.rdfImport.retry }}
                      </el-button>
                      <el-button link type="primary" @click="importDetail = im">
                        {{ S.rdfImport.detail }}
                      </el-button>
                    </template>
                  </el-table-column>
                  <template #empty>
                    <div class="py-8 text-body text-ink-2">
                      {{ S.rdfImport.noHistory }}
                    </div>
                  </template>
                </el-table>
                <pagination
                  v-show="importRows.length > 0"
                  :total="importRows.length"
                  v-model:page="importPage"
                  v-model:limit="importPageSize"
                />
              </div>
            </div>
          </template>

          <!-- ======== Activity（审计台账）：搜索卡 + 表格卡（时间 / 操作人 / 动作 / 对象） ======== -->
          <template v-if="section === 'activity'">
            <h2 class="mb-4 shrink-0 text-card-title font-semibold text-ink">
              {{ S.kbset.activity }}
            </h2>
            <div class="list-page">
              <!-- 搜索卡：筛选按真实查法来——动作 + 起止日期（范围选择器，若依列表页同款） -->
              <div class="pagecont-top">
                <el-form :inline="true" label-width="68px" @submit.prevent>
                  <!-- 空值 = 全部动作。空串在 el-select 里不显示选项文案，所以把「全部
                       动作」同时当占位符 -->
                  <el-form-item :label="S.kbset.auditColAction">
                    <el-select
                      v-model="auditAction"
                      style="width: 240px"
                      :placeholder="S.kbset.auditAllActions"
                      @change="resetAudit(() => {})"
                    >
                      <el-option value="" :label="S.kbset.auditAllActions" />
                      <el-option
                        v-for="a in audit.data.value?.actions ?? []"
                        :key="a"
                        :value="a"
                        :label="a"
                      />
                    </el-select>
                  </el-form-item>
                  <el-form-item :label="S.kbset.auditColTime">
                    <el-date-picker
                      v-model="auditRange"
                      type="daterange"
                      value-format="YYYY-MM-DD"
                      range-separator="-"
                      :start-placeholder="S.kbset.auditSince"
                      :end-placeholder="S.kbset.auditUntil"
                      style="width: 240px"
                      @change="resetAudit(() => {})"
                    />
                  </el-form-item>
                  <el-form-item>
                    <el-button
                      type="primary"
                      icon="Search"
                      @click="resetAudit(() => {})"
                    >
                      {{ S.ui.search }}
                    </el-button>
                    <el-button icon="Refresh" @click="resetAudit(resetAuditQuery)">
                      {{ S.ui.reset }}
                    </el-button>
                  </el-form-item>
                </el-form>
              </div>

              <!-- 表格卡 -->
              <div class="pagecont-bottom">
                <el-table
                  v-loading="audit.isLoading.value"
                  :data="auditEvents"
                  row-key="id"
                >
                  <el-table-column :label="S.kbset.auditColTime" width="180" align="center">
                    <template #default="{ row: e }">
                      <span class="tabular-nums">
                        {{ localDateTime(e.created_at) }}
                      </span>
                    </template>
                  </el-table-column>
                  <el-table-column :label="S.kbset.auditColActor" min-width="140">
                    <template #default="{ row: e }">{{ actorName(e) }}</template>
                  </el-table-column>
                  <el-table-column :label="S.kbset.auditColAction" min-width="200">
                    <template #default="{ row: e }">
                      {{
                        S.kbset.auditActions[
                          e.action as keyof typeof S.kbset.auditActions
                        ] ?? e.action
                      }}
                    </template>
                  </el-table-column>
                  <el-table-column
                    :label="S.kbset.auditColTarget"
                    min-width="240"
                    show-overflow-tooltip
                  >
                    <template #default="{ row: e }">
                      {{ auditDetailName(e) }}
                    </template>
                  </el-table-column>
                  <template #empty>
                    <div class="py-8 text-body text-ink-2">
                      {{ S.kbset.activityEmpty }}
                    </div>
                  </template>
                </el-table>
                <pagination
                  :total="auditTotal"
                  v-model:page="auditPageNo"
                  v-model:limit="auditPageSize"
                />
              </div>
            </div>
          </template>

          <!-- ======== Danger（删库：打字级确认） ======== -->
          <template v-if="section === 'danger'">
            <div class="mb-4">
              <h2 class="text-card-title font-semibold text-ink">
                {{ S.kbset.danger }}
              </h2>
            </div>
            <div
              class="flex-bc gap-4 rounded-card border border-line bg-card px-6 py-4"
            >
              <div class="min-w-0 text-body font-medium text-ink">
                {{ S.kbset.deleteRowTitle }}
              </div>
              <!-- 这里只打开确认框，红色在确认框里 -->
              <el-button
                class="shrink-0"
                @click="confirmDelete = true"
              >
                {{ S.kbset.deleteRowBtn }}
              </el-button>
            </div>
          </template>

          <p v-if="error" class="mt-3 text-body text-danger">{{ error }}</p>
        </div>
      </div>
    </div>


    <!-- 把一个已有账号加进这个库。picker 在弹窗里也仍然常驻：没人可加时它自己会说 -->
    <el-dialog
      v-model="adding"
      :title="S.kbset.addMemberTitle"
      width="30rem"
      append-to-body
    >
      <div class="space-y-3">
        <div class="form-row">
          <div class="text-body font-bold text-ink">
            {{ S.members.userLabel }}
          </div>
          <el-select
            v-model="addUserId"
            filterable
            class="w-full"
            :placeholder="S.kbset.addMember"
            :no-data-text="S.ui.noMatches"
          >
            <el-option
              v-for="u in addable"
              :key="u.id"
              :value="u.id"
              :label="u.display_name"
            >
              <span class="flex flex-col">
                <span>{{ u.display_name }}</span>
                <span class="text-aux text-ink-2">{{ u.email }}</span>
              </span>
            </el-option>
          </el-select>
        </div>
        <div class="form-row">
          <div class="text-body font-bold text-ink">
            {{ S.members.roleLabel }}
          </div>
          <el-select v-model="addRole" class="w-full">
            <el-option
              v-for="r in rolesFor(isOpenKb)"
              :key="r.value"
              :value="r.value"
              :label="r.label"
            />
          </el-select>
        </div>
      </div>
      <template #footer>
        <el-button @click="adding = false">{{
          S.members.cancel
        }}</el-button>
        <el-button
          type="primary"
          :disabled="!addUserId"
          @click="
            () => {
              setMember(addUserId, addRole);
              adding = false;
            }
          "
        >
          {{ S.members.add }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 删库：打字级确认（要库自己的名字解锁；默认库没有这一节） -->
    <DangerConfirm
      v-if="confirmDelete && kb.data.value"
      :title="S.kbset.deleteKb"
      :require-text="kb.data.value.name"
      :confirm-label="S.kbset.deleteBtn"
      :cancel-label="S.library.cancel"
      :busy="removeKb.isPending.value"
      @confirm="removeKb.mutate()"
      @cancel="confirmDelete = false"
    />

    <!-- 导入 RDF（「数据导入」节的两个入口共用一个对话框）：全新导入不带要盯的记录；
         「重新导入」带着新排的那条，打开就盯着进度 -->
    <RdfImportDialog
      v-model:open="importing"
      :kb-id="kbId"
      :track-id="importTrackId"
    />
    <!-- 导入表格：同一个道理，另一个对话框 -->
    <TableImportDialog
      v-model:open="tableImporting"
      :kb-id="kbId"
      :track-id="importTrackId"
    />
    <RdfImportDetailDialog :row="importDetail" @close="importDetail = null" />
  </div>
</template>
