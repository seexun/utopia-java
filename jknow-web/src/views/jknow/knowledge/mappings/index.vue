<!-- 数据映射（对照旧仓 pages/Mappings.tsx 全量）：定义/数据源两档（页头 segmented）。
     定义：状态筛选（计数在徽章里）+ 搜索 + 全选批量拍板 + 最近一轮探索的账；
     未表态的给确认/拒绝，已表态的给编辑（留痕 revisions）与改版史。
     数据源：挂载/同步表结构/卸载 + 探索触发（#503）。Viewer 能看——
     问数的答案直接由口径决定，看得见答案却看不见口径等于要人信一个不给看的算法；
     写动作（拍板/编辑/挂载/探索）canManage 显隐，403 兜底在 client 层。
     2026-12-12 列表骨架对齐示例系统（与若依原生列表页、个人中心五页同款）：页头
     （说明句作副题，口径 / 数据源两档在动作区）+ 搜索卡（.pagecont-top）+ 表格卡
     （.pagecont-bottom：el-table + 分页条），定高撑满、表体在卡内滚（.list-page，见
     theme.scss）。原先是整页收进一张卡、搜索行与表格同卡、没有分页条；那时「已拒绝」
     档因模板 v-if 链接错，表格整个不渲染，这次一并改正。列集不增删——选择列 / 概念 /
     数据源 / 怎么算 / 状态 / 操作；行内展开的编辑表单与改版史仍落「怎么算」列。 -->
<script setup lang="ts">
import { ref, computed, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { Icon } from "@iconify/vue/dist/offline";
import {
  mappings as mappingsApi,
  reviseMapping,
  mappingRevisions,
  createMapping,
  kbDataSources,
  kbDataSourcesAvailable,
  mountDataSource,
  unmountDataSource,
  syncDataSourceSchema,
  exploreMappings
} from "@/api/knowledge/mappings";
import { decideMapping } from "@/api/knowledge/review";
import type { ConceptMapping } from "@/api/knowledge/types";
import { me as meApi } from "@/api/knowledge/auth";
import { S, lang } from "@/i18n";
import { toast } from "@/domain/toast";
import { useKbScope } from "@/composables/useKbScope";
/* 库不存在/无权访问的共用状态页（审查 L6） */
import KbScopeStatus from "@/components/knowledge/kb-scope-status/index.vue";
import { useKbRole } from "@/composables/useKbRole";
import { USegmented } from "@/components/knowledge/kit";
/* 新增口径的弹窗容器（与数据源登记/成员弹窗同一副） */
import { UDialog } from "@/components/knowledge/dialog";
/* PageHeader（reskin-b1 自 gvdata 零改写迁入）：22/800 标题 + 副题 + extra 动作区 */
import PageHeader from "@/components/PageHeader/index.vue";

/* 状态列 / 操作列的宽度随界面语言走：英文词条更长（Confirmed 徽标；Confirm / Reject /
   Edit / Revision history 四个链接），按中文定的列宽放不下会折行。切语言是整页重载
   （i18n 的 setLang），所以读模块常量就够 */
const IS_EN = lang === "en";

type Tab = "definitions" | "sources";
type StatusFilter = "all" | "proposed" | "confirmed" | "rejected";
type MappingDecision = "confirmed" | "rejected";

const route = useRoute();
const router = useRouter();
const queryClient = useQueryClient();
// KbScope 对等物（每个 kb 页面 setup 调一次）
const scope = useKbScope();
const kbId = scope.kbId;
const { canManage } = useKbRole();
// 注册新连接是部署级动作：管理员给直达入口（["me"] 会话内不变）
const me = useQuery({ queryKey: ["me"], queryFn: meApi });

const tab = ref<Tab>("definitions");
const status = ref<StatusFilter>("all");
const q = ref("");
const page = ref(0);
const picked = ref(new Set<string>());
const deciding = ref(new Set<string>());
watch([tab, status, q, () => kbId.value], () => (picked.value = new Set()));
/** 搜索栏「重置」（若依列表页同款）：状态回「全部」、清关键词、回第一页 */
function resetSearch() {
  status.value = "all";
  q.value = "";
  page.value = 0;
}
/* 分页条是列表页骨架自带的那一条：服务端分页，页长跟着分页条走（10 / 20 / 30 / 50）。
   page 仍是 0 基（算 offset 用），pageNo 是给分页条的 1 基页码 */
const pageSize = ref(10);
const pageNo = computed({
  get: () => page.value + 1,
  set: (v: number) => (page.value = v - 1)
});

const data = useQuery({
  queryKey: computed(() => [
    "mappings",
    kbId.value,
    status.value,
    q.value,
    page.value,
    pageSize.value
  ]),
  queryFn: () =>
    mappingsApi(kbId.value, {
      status: status.value === "all" ? undefined : status.value,
      q: q.value || undefined,
      limit: pageSize.value,
      offset: page.value * pageSize.value
    }),
  enabled: computed(() => !!kbId.value),
  // 翻页 / 改筛选时先留着上一份结果（文库 / 活动台账同款）。不只是为了不闪空白：
  // 分页条的总数取自这一份结果，换成 undefined 的一瞬总数是 0，分页条会把页码拽回
  // 第 1 页——实测翻到第 2 页立刻弹回
  placeholderData: (prev: unknown) => prev as never
});

const refresh = () =>
  queryClient.invalidateQueries({ queryKey: ["mappings", kbId.value] });

/** 逐条拍板、逐条记账：一条失败整批报错，成了的清选中 */
async function decideBatch(ids: string[], decision: MappingDecision) {
  const outcomes = await Promise.allSettled(
    ids.map(id => decideMapping(kbId.value, id, decision))
  );
  const failure = outcomes.find(o => o.status === "rejected");
  if (failure?.status === "rejected")
    toast.error(
      failure.reason instanceof Error
        ? failure.reason.message
        : String(failure.reason)
    );
  picked.value = new Set();
  refresh();
}

const counts = computed(() => data.data.value?.counts);
/** 最近一轮探索的账（#503）：单看列表答不了「漏了多少」——十二条提议对着八十列的
 *  宽表与刚好覆盖完一个小库长得一样。表格卡工具行右侧的一行小字 */
const runNote = computed(() => {
  const run = data.data.value?.last_run;
  return run
    ? S.mapping.lastRun({
        tables: run.tables_scanned,
        columns: run.columns_scanned,
        returned: run.returned,
        accepted: run.accepted,
        truncated: run.schema_truncated
      })
    : null;
});
const selectable = computed(
  () =>
    data.data.value?.items.filter(
      m => m.status === "proposed" && !deciding.value.has(m.id)
    ) ?? []
);
const selectedIds = computed(
  () =>
    data.data.value?.items
      .filter(
        m =>
          m.status === "proposed" &&
          picked.value.has(m.id) &&
          !deciding.value.has(m.id)
      )
      .map(m => m.id) ?? []
);
const FILTERS = computed(() => [
  {
    key: "all" as StatusFilter,
    label: S.mapping.filterAll,
    n: undefined as number | undefined
  },
  {
    key: "proposed" as StatusFilter,
    label: S.mapping.filterProposed,
    n: counts.value?.proposed
  },
  {
    key: "confirmed" as StatusFilter,
    label: S.mapping.filterConfirmed,
    n: counts.value?.confirmed
  },
  {
    key: "rejected" as StatusFilter,
    label: S.mapping.filterRejected,
    n: counts.value?.rejected
  }
]);

/** 「这个数怎么算」。SQL / 表达式 / 表名按这个优先级取一个 */
function howComputed(m: ConceptMapping): string | null {
  return m.sql ?? m.expr ?? m.table_name ?? null;
}
const statusLabel = (s: string) =>
  s === "proposed"
    ? S.mapping.filterProposed
    : s === "confirmed"
      ? S.mapping.filterConfirmed
      : S.mapping.filterRejected;

/* ---------- 新增口径（#562：人从零写一条，口径档工具行的入口） ---------- */
const creating = ref(false);
const nuForm = ref({
  concept: "",
  kind: "metric" as "metric" | "dimension",
  source: "",
  table: "",
  expr: "",
  sql: "",
  unit: "",
  summary: "",
  derived: false
});
const nuErr = ref<string | null>(null);
const nuSaving = ref(false);
// 概念必填、源必选、表名/表达式/SQL 三选一——校验口径与行内编辑表单一致
const nuValid = computed(
  () =>
    nuForm.value.concept.trim() !== "" &&
    nuForm.value.source !== "" &&
    (nuForm.value.table.trim() ||
      nuForm.value.expr.trim() ||
      nuForm.value.sql.trim()) !== ""
);
function openCreate() {
  nuForm.value = {
    concept: "",
    kind: "metric",
    source: "",
    table: "",
    expr: "",
    sql: "",
    unit: "",
    summary: "",
    derived: false
  };
  nuErr.value = null;
  creating.value = true;
}
async function saveCreate() {
  nuSaving.value = true;
  nuErr.value = null;
  try {
    await createMapping(kbId.value, {
      concept: nuForm.value.concept.trim(),
      kind: nuForm.value.kind,
      source: nuForm.value.source,
      table_name: nuForm.value.table.trim(),
      expr: nuForm.value.expr.trim(),
      sql: nuForm.value.sql.trim(),
      unit: nuForm.value.unit.trim(),
      summary: nuForm.value.summary.trim(),
      derived: nuForm.value.derived
    });
    creating.value = false;
    toast.success(S.toast.created);
    refresh();
  } catch (e) {
    nuErr.value = e instanceof Error ? e.message : String(e);
  }
  nuSaving.value = false;
}

/* ---------- 编辑表单（revise：改之前那一版自动进 revisions） ---------- */
const editingId = ref<string | null>(null);
const form = ref({
  table: "",
  expr: "",
  sql: "",
  unit: "",
  summary: "",
  derived: false
});
const saving = ref(false);
function openEdit(m: ConceptMapping) {
  editingId.value = m.id;
  form.value = {
    table: m.table_name ?? "",
    expr: m.expr ?? "",
    sql: m.sql ?? "",
    unit: m.unit ?? "",
    summary: m.summary ?? "",
    derived: m.derived
  };
}
async function saveEdit(m: ConceptMapping) {
  saving.value = true;
  try {
    await reviseMapping(kbId.value, m.id, {
      table_name: form.value.table,
      expr: form.value.expr,
      sql: form.value.sql,
      unit: form.value.unit,
      summary: form.value.summary,
      derived: form.value.derived
    });
    editingId.value = null;
    toast.success(S.toast.saved);
    refresh();
  } catch (e) {
    toast.error(e instanceof Error ? e.message : String(e));
  }
  saving.value = false;
}

/* ---------- 改版史：整版快照而不是差异（0006） ---------- */
const historyId = ref<string | null>(null);
const revs = useQuery({
  queryKey: computed(() => ["mappingRevisions", kbId.value, historyId.value]),
  queryFn: () => mappingRevisions(kbId.value, historyId.value!),
  enabled: computed(() => !!historyId.value)
});

async function decideOne(m: ConceptMapping, decision: MappingDecision) {
  deciding.value = new Set([...deciding.value, m.id]);
  try {
    await decideMapping(kbId.value, m.id, decision);
    refresh();
  } catch (e) {
    toast.error(e instanceof Error ? e.message : String(e));
  }
  const next = new Set(deciding.value);
  next.delete(m.id);
  deciding.value = next;
}

/* ---------- 数据源（挂载/同步/卸载/探索） ---------- */
const mounted = useQuery({
  queryKey: computed(() => ["kbDataSources", kbId.value]),
  queryFn: () => kbDataSources(kbId.value),
  // 新增口径弹窗的源下拉也吃这份名单（源必须是本库已挂载的）
  enabled: computed(
    () => !!kbId.value && (tab.value === "sources" || creating.value)
  )
});
const available = useQuery({
  queryKey: computed(() => ["kbDataSourcesAvail", kbId.value]),
  queryFn: () => kbDataSourcesAvailable(kbId.value),
  enabled: computed(() => !!kbId.value && tab.value === "sources")
});
const mountPick = ref("");
const notice = ref<string | null>(null);
// 与 notice 分开：一个是「成了」，一个是「成了一半」，配色也不同
const warning = ref<string | null>(null);
const invalidDs = () =>
  queryClient.invalidateQueries({ queryKey: ["kbDataSources", kbId.value] });

async function mount(dsId: string) {
  try {
    const r = await mountDataSource(kbId.value, dsId);
    mountPick.value = "";
    notice.value = null;
    // 挂载成了、schema 没成，是两件事。服务端此时回的是 ok（源确实挂上了）
    warning.value = r.schema_error ? S.mapping.schemaFailed : null;
    if (!r.schema_error) notice.value = S.mapping.schemaSynced(r.schema_tables);
    invalidDs();
  } catch (e) {
    toast.error(e instanceof Error ? e.message : String(e));
  }
}
async function unmount(dsId: string) {
  try {
    await unmountDataSource(kbId.value, dsId);
    invalidDs();
  } catch (e) {
    toast.error(e instanceof Error ? e.message : String(e));
  }
}
async function sync(dsId: string) {
  try {
    const r = await syncDataSourceSchema(kbId.value, dsId);
    notice.value = S.mapping.schemaSynced(r.schema_tables);
  } catch (e) {
    toast.error(e instanceof Error ? e.message : String(e));
  }
}
const exploring = ref(false);
async function explore() {
  exploring.value = true;
  try {
    await exploreMappings(kbId.value);
    notice.value = S.mapping.exploreQueued;
    refresh();
  } catch (e) {
    toast.error(e instanceof Error ? e.message : String(e));
  }
  exploring.value = false;
}
const mountedList = computed(() => mounted.data.value?.data_sources ?? []);
const mountedIds = computed(() => new Set(mountedList.value.map(d => d.id)));
const mountable = computed(() =>
  (available.data.value?.data_sources ?? []).filter(
    d => !mountedIds.value.has(d.id)
  )
);
const hasMounted = computed(() => mountedList.value.length > 0);
</script>

<template>
  <kb-scope-status
    v-if="scope.noAccess.value"
    :status="scope.noAccess.value.status"
  />
  <div v-else class="knowledge-page h-full overflow-y-auto overscroll-contain">
    <!-- 整页单列滚动根（检索 / 审查同款）；kb 页在若依 Layout 的 AppMain 内渲染（h-full 即
         内容窗口高）。注意：本注释必须留在根 div 内——dev 模式根级注释是真实节点，会让
         组件根变 Fragment，AppMain 的 <Transition mode="out-in"> 离场卡死后吞掉 enter，
         渲染空白主区。 -->
    <div class="flex h-full min-h-0 flex-col">
      <!-- 页头：说明句作副题（随所选档换），口径 / 数据源两档在动作区。库名不在页头
           重复——左下角库切换器常驻显示当前库名 -->
      <PageHeader
        :title="S.mapping.title"
        :subtitle="tab === 'definitions' ? S.mapping.hint : S.mapping.sourcesHint"
      >
        <template #extra>
          <USegmented
            :value="tab"
            :options="[
              { value: 'definitions', label: S.mapping.tabDefinitions },
              { value: 'sources', label: S.mapping.tabSources }
            ]"
            @change="(v: string) => (tab = v as Tab)"
          />
        </template>
      </PageHeader>

      <!-- ======== 口径：搜索卡 + 表格卡 ======== -->
      <div v-if="tab === 'definitions'" class="list-page">
        <!-- 搜索卡：状态 + 关键词。筛选即时生效（都进查询键），「搜索」点了等于再查一次，
             「重置」回到全部 / 无关键词 / 第一页 -->
        <div class="pagecont-top">
          <el-form :inline="true" label-width="68px" @submit.prevent>
            <el-form-item :label="S.mapping.colStatus">
              <el-select v-model="status" style="width: 240px" @change="page = 0">
                <el-option
                  v-for="f in FILTERS"
                  :key="f.key"
                  :label="f.n != null && f.n > 0 ? f.label + ' (' + f.n + ')' : f.label"
                  :value="f.key"
                />
              </el-select>
            </el-form-item>
            <el-form-item :label="S.mapping.keyword">
              <el-input
                v-model="q"
                :placeholder="S.mapping.searchPlaceholder"
                clearable
                style="width: 240px"
                @input="page = 0"
              />
            </el-form-item>
            <el-form-item>
              <el-button type="primary" icon="Search" @click="page = 0">
                {{ S.ui.search }}
              </el-button>
              <el-button icon="Refresh" @click="resetSearch">
                {{ S.ui.reset }}
              </el-button>
            </el-form-item>
          </el-form>
        </div>

        <!-- 表格卡。工具行放四样东西：新增口径（#562）、勾选后的批量动作、最近一轮
             探索的账（#503）、「已拒绝」档的说明——一样都没有时整行不出现，表格紧贴卡顶 -->
        <div class="pagecont-bottom">
          <div
            v-if="canManage || runNote || status === 'rejected'"
            class="mb8 flex flex-wrap items-center gap-2"
          >
            <el-button v-if="canManage" type="primary" @click="openCreate">
              <Icon icon="lucide:plus" width="14" height="14" class="mr-1" />
              {{ S.mapping.newMapping }}
            </el-button>
            <template v-if="selectedIds.length > 0 && canManage">
              <span class="text-sub text-ink-2">
                {{ S.mapping.selected(selectedIds.length) }}
              </span>
              <el-button @click="decideBatch(selectedIds, 'confirmed')">
                {{ S.mapping.approve }}
              </el-button>
              <el-button
                type="danger"
                plain
                @click="decideBatch(selectedIds, 'rejected')"
              >
                {{ S.mapping.reject }}
              </el-button>
            </template>
            <span
              v-if="runNote || status === 'rejected'"
              class="ml-auto flex min-w-0 flex-col items-end text-sub text-ink-2"
            >
              <span v-if="runNote">{{ runNote }}</span>
              <span v-if="status === 'rejected'">{{ S.mapping.rejectedHint }}</span>
            </span>
          </div>

          <el-table
            v-loading="data.isLoading.value"
            :data="data.data.value?.items ?? []"
            row-key="id"
          >
            <!-- 选择列（若依同款首列）：表头全选/半选，仅待审批行可勾。
                 el-table-column--selection 是 Element Plus 给内置选择列的类名——它只认这个
                 类名把勾选框高度压回行高；不带的话勾选框是 32px，表头被撑到 49、带勾的行
                 也比别的行高一截（若依选择列是 40 / 等高） -->
            <el-table-column
              width="48"
              align="center"
              class-name="el-table-column--selection"
              label-class-name="el-table-column--selection"
            >
              <template #header>
                <el-checkbox
                  v-if="selectable.length > 0 && canManage"
                  :model-value="selectable.every(m => picked.has(m.id))"
                  :indeterminate="
                    selectable.some(m => picked.has(m.id)) &&
                    !selectable.every(m => picked.has(m.id))
                  "
                  @change="
                    (v: unknown) =>
                      (picked = v ? new Set(selectable.map(m => m.id)) : new Set())
                  "
                />
              </template>
              <template #default="{ row: m }">
                <el-checkbox
                  v-if="m.status === 'proposed' && canManage"
                  :model-value="picked.has(m.id)"
                  :disabled="deciding.has(m.id)"
                  :aria-label="S.mapping.selectMapping(m.concept_name, m.source)"
                  @change="
                    (v: unknown) => {
                      const next = new Set(picked);
                      v ? next.add(m.id) : next.delete(m.id);
                      picked = next;
                    }
                  "
                />
              </template>
            </el-table-column>
            <el-table-column :label="S.mapping.colConcept" min-width="180">
              <template #default="{ row: m }">
                <!-- 概念名=蓝色可点（若依列表「名称即入口」惯例）：点开行内编辑 -->
                <span class="map-link" @click="openEdit(m)">{{
                  m.concept_name
                }}</span>
                <span v-if="m.unit" class="ml-1 text-ink-2">[{{ m.unit }}]</span>
                <span v-if="m.derived" class="map-tag">{{
                  S.mapping.derivedBadge
                }}</span>
              </template>
            </el-table-column>
            <el-table-column
              :label="S.mapping.colSource"
              min-width="100"
              prop="source"
            />
            <el-table-column :label="S.mapping.colDefinition" min-width="240">
              <template #default="{ row: m }">
                <!-- SQL 是普通一列：等宽、单行省略、悬停看全文（title）——
                     不做代码块底色，行与行之间才齐 -->
                <div class="map-sql" :title="howComputed(m) ?? ''">
                  {{ howComputed(m) ?? S.mapping.noDefinition }}
                </div>
                <div v-if="m.summary" class="map-summary">{{ m.summary }}</div>

                <!-- 编辑表单（revise）：行内展开，改之前那一版自动进 revisions -->
                <div
                  v-if="editingId === m.id"
                  class="mt-3 space-y-2 border-t border-line pt-3"
                >
                  <p class="text-aux text-ink-2">{{ S.mapping.editTitle }}</p>
                  <div class="grid grid-cols-2 gap-2">
                    <div>
                      <div class="text-aux text-ink-2">
                        {{ S.mapping.fieldTable }}
                      </div>
                      <el-input
                        v-model="form.table"
                        size="small"
                        class="mt-1 tabular-nums"
                      />
                    </div>
                    <div>
                      <div class="text-aux text-ink-2">
                        {{ S.mapping.fieldUnit }}
                      </div>
                      <el-input v-model="form.unit" size="small" class="mt-1" />
                    </div>
                  </div>
                  <div>
                    <div class="text-aux text-ink-2">{{ S.mapping.fieldExpr }}</div>
                    <el-input
                      v-model="form.expr"
                      size="small"
                      class="mt-1 tabular-nums"
                    />
                  </div>
                  <div>
                    <div class="text-aux text-ink-2">{{ S.mapping.fieldSql }}</div>
                    <el-input
                      v-model="form.sql"
                      size="small"
                      class="mt-1 tabular-nums"
                    />
                  </div>
                  <div>
                    <div class="text-aux text-ink-2">
                      {{ S.mapping.fieldSummary }}
                    </div>
                    <el-input v-model="form.summary" size="small" class="mt-1" />
                  </div>
                  <el-checkbox
                    v-model="form.derived"
                    :label="S.mapping.fieldDerived"
                  />
                  <p
                    v-if="
                      !form.table.trim() && !form.expr.trim() && !form.sql.trim()
                    "
                    class="text-sub text-danger"
                  >
                    {{ S.mapping.needOne }}
                  </p>
                  <div class="flex gap-2">
                    <el-button size="small" @click="editingId = null">
                      {{ S.mapping.cancel }}
                    </el-button>
                    <el-button
                      type="primary"
                      size="small"
                      :disabled="
                        (!form.table.trim() &&
                          !form.expr.trim() &&
                          !form.sql.trim()) ||
                        saving
                      "
                      @click="saveEdit(m)"
                    >
                      {{ S.mapping.save }}
                    </el-button>
                  </div>
                </div>

                <!-- 改版史：留痕表是「上季度这个数怎么算的」的兑现处 -->
                <div
                  v-if="historyId === m.id"
                  class="mt-3 space-y-2 border-t border-line pt-3"
                >
                  <p class="text-aux text-ink-2">{{ S.mapping.historyHint }}</p>
                  <p v-if="revs.isLoading.value" class="text-sub text-ink-2">
                    {{ S.nav.loading }}
                  </p>
                  <p v-else-if="revs.isError.value" class="text-body text-danger">
                    {{ String(revs.error.value) }}
                  </p>
                  <p
                    v-else-if="(revs.data.value?.revisions ?? []).length === 0"
                    class="text-sub text-ink-2"
                  >
                    {{ S.mapping.historyEmpty }}
                  </p>
                  <div
                    v-for="r in revs.data.value?.revisions ?? []"
                    v-else
                    :key="r.id"
                    class="text-sub"
                  >
                    <div class="text-ink-2">
                      {{
                        S.mapping.historyBy(
                          r.changed_by_name ?? S.mapping.historyUnknown
                        )
                      }}
                      <span class="ml-2 tabular-nums text-ink-2">
                        {{ r.changed_at.slice(0, 16).replace("T", " ") }}
                      </span>
                    </div>
                    <div class="break-all tabular-nums text-ink-2">
                      {{
                        r.before.sql ??
                        r.before.expr ??
                        r.before.table_name ??
                        S.mapping.noDefinition
                      }}
                    </div>
                  </div>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              :label="S.mapping.colStatus"
              :width="IS_EN ? 120 : 100"
              align="center"
            >
              <template #default="{ row: m }">
                <span
                  class="badge-soft"
                  :class="
                    m.status === 'confirmed'
                      ? 'badge-soft-success'
                      : m.status === 'proposed'
                        ? 'badge-soft-warning'
                        : ''
                  "
                >
                  {{ statusLabel(m.status) }}
                </span>
              </template>
            </el-table-column>
            <!-- 操作列（若依同款）：文字链接一排横排、带「操作」表头、居中——国内的列表页
                 惯例是操作一眼看全，不藏。待审批行：确认 / 拒绝 / 编辑 / 改版历史
                 （四个链接一行放得下：中文 260、英文 320）。
                 固定在右端（若依宽表同款）：再窄的屏上中间几列横向滚，「操作」始终在眼前。
                 其余几列的最小宽度按 1366 宽（表格可用 1062px）收过：中文合计 928、英文 1008 -->
            <el-table-column
              :label="S.mapping.colActions"
              :width="IS_EN ? 320 : 260"
              align="center"
              fixed="right"
            >
              <template #default="{ row: m }">
                <template v-if="canManage">
                  <template v-if="m.status === 'proposed'">
                    <el-button
                      link
                      type="primary"
                      :disabled="deciding.has(m.id) || picked.has(m.id)"
                      @click="decideOne(m, 'confirmed')"
                    >
                      {{ S.mapping.approve }}
                    </el-button>
                    <el-button
                      link
                      type="danger"
                      :disabled="deciding.has(m.id) || picked.has(m.id)"
                      @click="decideOne(m, 'rejected')"
                    >
                      {{ S.mapping.reject }}
                    </el-button>
                  </template>
                  <el-button
                    link
                    type="primary"
                    :disabled="editingId === m.id"
                    @click="openEdit(m)"
                  >
                    {{ S.mapping.edit }}
                  </el-button>
                  <el-button
                    link
                    type="primary"
                    @click="historyId = historyId === m.id ? null : m.id"
                  >
                    {{ S.mapping.history }}
                  </el-button>
                </template>
              </template>
            </el-table-column>
            <template #empty>
              <div class="py-8 text-body text-ink-2">
                {{
                  q || status !== "all" ? S.mapping.emptyFiltered : S.mapping.empty
                }}
              </div>
            </template>
          </el-table>
          <pagination
            :total="data.data.value?.total ?? 0"
            v-model:page="pageNo"
            v-model:limit="pageSize"
          />
        </div>
      </div>

      <!-- ======== 数据源：挂载 / 刷新结构 / 卸载 / 探查 ======== -->
      <div v-else class="list-page gap-4">
        <!-- 探查映射：挂了数据源才有的事，说明与动作在一起 -->
        <div
          v-if="hasMounted && canManage"
          class="flex items-center gap-3 rounded-card border border-line bg-card px-4 py-3"
        >
          <p class="flex-1 text-sub text-ink-2">{{ S.mapping.exploreHint }}</p>
          <el-button :disabled="exploring" @click="explore()">
            {{ S.mapping.explore }}
          </el-button>
        </div>
        <!-- 挂载 / 刷新结构 / 探查的回执（成了一件事报一件，见 script 的 notice / warning） -->
        <p v-if="notice || warning" class="text-sub leading-normal">
          <span v-if="notice" class="text-success">{{ notice }}</span>
          <span v-if="warning" class="text-warning">{{ warning }}</span>
        </p>

        <!-- 表格卡（没有筛选条件，所以没有搜索卡）。工具行：挂载（挑一个已登记的连接）
             + 登记新连接（部署级动作，管理员直达） -->
        <div class="pagecont-bottom">
          <div
            v-if="(canManage && mountable.length > 0) || me.data.value?.is_admin"
            class="mb8 flex flex-wrap items-center gap-2"
          >
            <template v-if="canManage && mountable.length > 0">
              <el-select
                v-model="mountPick"
                filterable
                style="width: 240px"
                :placeholder="S.mapping.mount + '…'"
              >
                <el-option
                  v-for="d in mountable"
                  :key="d.id"
                  :value="d.id"
                  :label="d.name"
                >
                  <span class="flex flex-col">
                    <span>{{ d.name }}</span>
                    <span class="text-aux text-ink-2">{{ d.summary }}</span>
                  </span>
                </el-option>
              </el-select>
              <el-button
                type="primary"
                :disabled="!mountPick"
                @click="mount(mountPick)"
              >
                {{ S.mapping.mount }}
              </el-button>
            </template>
            <el-button
              v-if="me.data.value?.is_admin"
              @click="router.push('/config/datasources')"
            >
              <Icon icon="lucide:plus" width="14" height="14" class="mr-1" />
              {{ S.mapping.newConn }}
            </el-button>
          </div>
          <el-table
            v-loading="mounted.isLoading.value"
            :data="mountedList"
            row-key="id"
          >
            <el-table-column
              :label="S.settings.datasources.name"
              prop="name"
              min-width="220"
              show-overflow-tooltip
            />
            <el-table-column
              :label="S.settings.datasources.engine"
              prop="engine"
              width="140"
            >
              <template #default="{ row }">
                <span class="text-sub text-ink-2">{{ row.engine }}</span>
              </template>
            </el-table-column>
            <el-table-column
              :label="S.settings.datasources.colConn"
              prop="summary"
              min-width="320"
              show-overflow-tooltip
            >
              <template #default="{ row }">
                <span class="font-mono text-sub text-ink-2">{{ row.summary }}</span>
              </template>
            </el-table-column>
            <el-table-column
              v-if="canManage"
              :label="S.ui.actions"
              align="center"
              width="180"
            >
              <template #default="{ row }">
                <el-button link type="primary" @click="sync(row.id)">
                  {{ S.mapping.syncSchema }}
                </el-button>
                <el-button link type="danger" @click="unmount(row.id)">
                  {{ S.mapping.unmount }}
                </el-button>
              </template>
            </el-table-column>
            <!-- 一条都没登记时告诉读者为什么是空的、该找谁（登记连接是部署级动作） -->
            <template #empty>
              {{
                mountable.length === 0 &&
                available.data.value &&
                !me.data.value?.is_admin
                  ? S.mapping.sourcesNoneAvailable
                  : S.mapping.sourcesEmpty
              }}
            </template>
          </el-table>
        </div>
      </div>

      <!-- 新增口径弹窗（#562）：概念落成实体走同名归并，源必须是本库已挂载的。
           字段与校验和行内编辑表单同一套（表名/表达式/SQL 三选一），九个键全发 -->
      <UDialog
        :open="creating"
        :close-label="S.ui.close"
        width="md"
        @update:open="(o: boolean) => !o && (creating = false)"
      >
        <template #title>
          <span>{{ S.mapping.newMappingTitle }}</span>
        </template>
        <template #default>
          <div class="space-y-3">
            <div class="grid grid-cols-2 gap-3">
              <div class="form-row">
                <div class="text-body font-bold text-ink">
                  {{ S.mapping.fieldConcept }}
                </div>
                <el-input v-model="nuForm.concept" class="mt-1 w-full" />
              </div>
              <div class="form-row">
                <div class="text-body font-bold text-ink">
                  {{ S.mapping.fieldKind }}
                </div>
                <el-select v-model="nuForm.kind" class="mt-1 w-full">
                  <el-option value="metric" :label="S.mapping.kindMetric" />
                  <el-option value="dimension" :label="S.mapping.kindDimension" />
                </el-select>
              </div>
            </div>
            <div class="form-row">
              <div class="text-body font-bold text-ink">
                {{ S.mapping.fieldSource }}
              </div>
              <el-select
                v-model="nuForm.source"
                filterable
                class="mt-1 w-full"
                :placeholder="S.mapping.sourcePlaceholder"
              >
                <el-option
                  v-for="d in mountedList"
                  :key="d.id"
                  :value="d.name"
                  :label="d.name"
                >
                  <span class="flex flex-col">
                    <span>{{ d.name }}</span>
                    <span class="text-aux text-ink-2">{{ d.summary }}</span>
                  </span>
                </el-option>
              </el-select>
            </div>
            <div class="grid grid-cols-2 gap-3">
              <div class="form-row">
                <div class="text-body font-bold text-ink">
                  {{ S.mapping.fieldTable }}
                </div>
                <el-input
                  v-model="nuForm.table"
                  class="mt-1 tabular-nums"
                />
              </div>
              <div class="form-row">
                <div class="text-body font-bold text-ink">
                  {{ S.mapping.fieldUnit }}
                </div>
                <el-input v-model="nuForm.unit" class="mt-1" />
              </div>
            </div>
            <div class="form-row">
              <div class="text-body font-bold text-ink">
                {{ S.mapping.fieldExpr }}
              </div>
              <el-input v-model="nuForm.expr" class="tabular-nums" />
            </div>
            <div class="form-row">
              <div class="text-body font-bold text-ink">
                {{ S.mapping.fieldSql }}
              </div>
              <el-input v-model="nuForm.sql" class="tabular-nums" />
            </div>
            <div class="form-row">
              <div class="text-body font-bold text-ink">
                {{ S.mapping.fieldSummary }}
              </div>
              <el-input v-model="nuForm.summary" />
            </div>
            <el-checkbox v-model="nuForm.derived" :label="S.mapping.fieldDerived" />
            <p v-if="!nuValid" class="text-sub text-danger">
              {{ S.mapping.needOne }}
            </p>
            <p v-if="nuErr" class="text-sub text-danger">{{ nuErr }}</p>
          </div>
        </template>
        <template #footer>
          <el-button @click="creating = false">{{ S.mapping.cancel }}</el-button>
          <el-button
            type="primary"
            :disabled="!nuValid || nuSaving"
            @click="saveCreate"
          >
            {{ S.mapping.save }}
          </el-button>
        </template>
      </UDialog>
    </div>
  </div>
</template>

<style scoped lang="scss">
/* 表格本身的皮（表头、行高、分隔线）走全局 .el-table 规则，与若依列表页、个人中心五页
   同一副；这里只管这一页表格里独有的几种文字 */

/* 概念名=蓝色可点（若依列表「名称即入口」惯例） */
.map-link {
  color: var(--color-link);
  cursor: pointer;
}
.map-link:hover {
  text-decoration: underline;
}

/* 派生标记：浅灰小标签，不抢概念名 */
.map-tag {
  display: inline-block;
  margin-left: 6px;
  padding: 0 6px;
  border-radius: 4px;
  background: var(--color-fill);
  color: var(--color-ink-2);
  font-size: 12px;
  line-height: 18px;
}

/* SQL：普通一列——等宽、单行省略，悬停看全文（title）。不做代码块底色，
   行与行之间才齐 */
.map-sql {
  overflow: hidden;
  color: var(--color-ink);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, "Liberation Mono", monospace;
  font-size: 12px;
  line-height: 20px;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.map-summary {
  margin-top: 2px;
  color: var(--color-ink-2);
  font-size: 12px;
  line-height: 18px;
}
</style>
