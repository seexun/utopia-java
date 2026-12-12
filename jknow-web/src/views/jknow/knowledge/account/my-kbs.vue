<!-- 我的知识库页（对照旧仓 pages/MyKbs.tsx 全量）：可访问的库 + 我的角色 +
     加入信息 + 概览统计 + 新建知识库弹窗（缺省 restricted，不污染全员库列表；
     建库不是系统管理员专属——工作区 Admin 起就能建）。?create=true 落地即开表单
     （「新建」深链指到这里）。
     reskin-b4 模板层重造（script 逻辑零动，仅 import 换装）：h1 行升 PageHeader
     （新建知识库主行动入 extra，权限闸原样）。
     2026-12-12 列表骨架对齐示例系统（与若依原生列表页同款）：搜索卡（.pagecont-top）
     + 表格卡（.pagecont-bottom：el-table + 分页条）。原先是筛选框裸在灰底上 + 手写
     table——同一个系统里第三种列表长相。 -->
<script setup lang="ts">
import { ref, computed, watch } from "vue";
import { useRouter, useRoute } from "vue-router";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import LockIcon from "~icons/lucide/lock";
import PlusIcon from "~icons/lucide/plus";
import { myKbs, workspaceRole } from "@/api/knowledge/workspaces";
import { createKb, ontologyPacks } from "@/api/knowledge/kbs";
import { me as meApi } from "@/api/knowledge/auth";
import type { MyKb } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { toast } from "@/domain/toast";
import { useKbContextHook } from "@/store/knowledge/modules/kb";
import { useKbContext } from "@/composables/useKbContext";
import { UDialog } from "@/components/knowledge/dialog";
/* PageHeader（reskin-b1 自 gvdata 零改写迁入）：22/800 标题 + 副题 + extra 动作区 */
import PageHeader from "@/components/PageHeader/index.vue";

defineOptions({ name: "AccountMyKbs" });

const router = useRouter();
const route = useRoute();
const queryClient = useQueryClient();
const kbStore = useKbContextHook();
/* 当前工作区走 useKbContext 解析（记忆里的还在就用它，否则列表第一个）——与库
   切换器同一口径。原先读 store 里的记忆值：它只在进过库页面之后才有（在内存里），
   在本页刷新、新标签页直开时是空的，名单永远取不到 */
const { workspace, settled } = useKbContext();
const workspaceId = computed(() => workspace.value?.id);
const filter = ref("");

const mine = useQuery({
  queryKey: computed(() => ["myKbs", workspaceId.value]),
  queryFn: () => myKbs(workspaceId.value!),
  enabled: computed(() => !!workspaceId.value)
});
const me = useQuery({ queryKey: ["me"], queryFn: meApi });
// 能不能建库：系统管理员，或者在这个工作区里是 Admin+
const wsRole = useQuery({
  queryKey: computed(() => ["workspaceRole", workspaceId.value]),
  queryFn: () => workspaceRole(workspaceId.value!),
  enabled: computed(() => !!workspaceId.value)
});
// 建库的入口在别处（「新建」深链），带着 ?create=true 落地就直接开表单
const creating = ref(String(route.query.create ?? "") === "true");
/* I-1（W3 审查收口）：「新建知识库」是站内 push（path 不变、
   只改 query）——组件不重挂（lay-content 按 path 定 key），onMounted 那次
   消费接不住第二回。改 watch query：来了就开表单并清掉地址栏参数；
   前进/后退到带参地址同样生效 */
watch(
  () => route.query.create,
  v => {
    if (String(v ?? "") !== "true") return;
    creating.value = true;
    router.replace({ path: "/account/kbs" });
  },
  // 首挂带参（刷新/分享的深链）同样消费并清地址栏——原 onMounted 形态有此语义
  { immediate: true }
);

const ymd = (iso: string) => iso.slice(0, 10);
/* 「权限来源」：所有者没有「被谁拉进来」这回事（身份列已经写了所有者），留「—」。
   旧仓这里写「部署管理员」——那是旧产品给所有者的叫法；如今工作区管理员也能建库，
   所有者身份还能授予别人，这个词既不准，又和身份列对不上 */
function joinInfo(row: MyKb): string {
  if (row.my_role === "owner") return "—";
  if (row.joined_at) {
    return row.added_by_name
      ? S.account.addedBy(row.added_by_name, ymd(row.joined_at))
      : S.account.joinedOn(ymd(row.joined_at));
  }
  return S.account.openToEveryone as string;
}

const q = computed(() => filter.value.trim().toLowerCase());
const allKbs = computed(() => mine.data.value?.kbs ?? []);
const rows = computed(() =>
  allKbs.value.filter(
    r =>
      !q.value ||
      r.kb.name.toLowerCase().includes(q.value) ||
      (r.kb.description ?? "").toLowerCase().includes(q.value)
  )
);
/* 分页条是列表页骨架自带的那一条：名单在客户端，按页切片。筛选词一变回第一页 */
const page = ref(1);
const pageSize = ref(10);
const paged = computed(() =>
  rows.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value)
);
watch(q, () => {
  page.value = 1;
});

/* 表体的几种状态。取数中 = 工作区还没解析出来（也还没落定为「没有」），或者
   名单还在路上；不在任何工作区里时给引导卡（与菜单入口 kb-entry 同一副）——
   否则是一副转不完的骨架 */
const loading = computed(
  () => (!workspace.value && !settled.value) || mine.isLoading.value
);
const noWorkspace = computed(() => settled.value && !workspace.value);
const reload = () => window.location.reload();

function openKb(id: string) {
  kbStore.remember(id);
  router.push(`/kb/${id}/graph`);
}

/* ---- 新建知识库弹窗（NewKbModal 对等） ---- */
const name = ref("");
const desc = ref("");
const restricted = ref(true);
// 默认一个包都不勾（#580）：量过之后本体从文档里长出来的是库自己的十几个类，
// 915 个类的包让每块抽取提示词从 2k 涨到 18k tokens。要包的人在这里勾
const packs = ref<string[]>([]);
const packsQ = useQuery({ queryKey: ["ontologyPacks"], queryFn: ontologyPacks });
const creatingBusy = ref(false);
const createErr = ref<string | null>(null);
// 勾选顺序即安装顺序：第一个包的类会认领同名的种子类。取消再勾会排到末尾——这是对的
function togglePack(id: string) {
  packs.value = packs.value.includes(id)
    ? packs.value.filter(p => p !== id)
    : [...packs.value, id];
}
async function create() {
  creatingBusy.value = true;
  createErr.value = null;
  try {
    const kb = await createKb(workspaceId.value!, {
      name: name.value.trim(),
      description: desc.value.trim() || null,
      visibility: restricted.value ? "restricted" : "open",
      ontology_packs: packs.value
    });
    toast.success(S.toast.created);
    queryClient.invalidateQueries({ queryKey: ["myKbs", workspaceId.value] });
    queryClient.invalidateQueries({ queryKey: ["kbs", workspaceId.value] });
    creating.value = false;
    // 建完直达库设置：下一步几乎总是邀人/配置（旧仓 onDone 原话）
    kbStore.remember(kb.id);
    router.push(`/kb/${kb.id}/settings`);
  } catch (e) {
    createErr.value = e instanceof Error ? e.message : String(e);
  }
  creatingBusy.value = false;
}
</script>

<template>
  <!-- 页根定高（h-full）：表格卡吃掉余下高度、一页放不下时表体在卡内滚、分页条钉在
       卡底（.list-page，见 theme.scss）。用「至少占满」的话表格卡会跟着内容长高，变成整页滚动 -->
  <div class="flex h-full min-h-0 flex-col px-4 py-4">
    <div class="list-page">
      <!-- 页头（reskin-b4）：唯一主行动=新建知识库，建库权限闸原样
           （建库不是系统管理员专属——工作区 Admin 起就能建，api/kbs.rs 的 create） -->
      <PageHeader :title="S.account.kbsTitle">
        <template #extra>
          <el-button
            v-if="me.data.value?.is_admin || ['admin', 'owner'].includes(wsRole.data.value?.role ?? '')"
            type="primary"
            @click="creating = true"
          >
            <PlusIcon width="14" height="14" class="mr-1" />
            {{ S.settings.kbs.newKb }}
          </el-button>
        </template>
      </PageHeader>

      <!-- 搜索卡：筛这份名单的东西住在这里（页头与表格卡之间，不进表格卡）。筛选
           仍然边输边筛——「搜索」点了等于再筛一次，「重置」清空 -->
      <div class="pagecont-top">
        <el-form :inline="true" label-width="68px" @submit.prevent>
          <el-form-item :label="S.account.kbNameLabel">
            <el-input
              v-model="filter"
              :placeholder="S.account.kbsFilter"
              clearable
              style="width: 240px"
            />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" icon="Search" @click="filter = filter.trim()">
              {{ S.ui.search }}
            </el-button>
            <el-button icon="Refresh" @click="filter = ''">{{ S.ui.reset }}</el-button>
          </el-form-item>
        </el-form>
      </div>

      <!-- 表格卡：一张表，不是一列卡片——每个库的字段都一样，人来这儿是横着比。
           余下的宽度全给库名（唯一会长的一列），超长走省略号（悬停看全名） -->
      <div class="pagecont-bottom">
        <el-table
          v-loading="loading"
          :data="paged"
          row-key="kb.id"
          :row-class-name="() => 'cursor-pointer'"
          @row-click="(row: MyKb) => openKb(row.kb.id)"
        >
          <el-table-column
            :label="S.account.kbNameLabel"
            min-width="280"
            show-overflow-tooltip
          >
            <template #default="{ row }">
              {{ row.kb.name }}
              <!-- 这两个是库自己的性质，不是一列数据：贴在名字旁边 -->
              <span
                v-if="row.kb.is_default"
                class="badge-soft badge-soft-info ml-2 align-middle"
              >
                {{ S.settings.kbs.defaultChip }}
              </span>
              <span
                v-if="row.kb.visibility === 'restricted'"
                class="ml-2 text-aux text-ink-2"
                :title="S.account.kbRestricted"
              >
                <LockIcon width="10" height="10" class="align-[-1px]" />
                {{ S.account.kbRestricted }}
              </span>
            </template>
          </el-table-column>
          <el-table-column :label="S.account.kbRoleLabel" align="center" width="120">
            <template #default="{ row }">
              {{
                row.my_role
                  ? (S.account.roleNames[
                      row.my_role as keyof typeof S.account.roleNames
                    ] ?? row.my_role)
                  : "—"
              }}
            </template>
          </el-table-column>
          <el-table-column
            :label="S.account.kbDocsLabel"
            prop="doc_count"
            align="center"
            width="100"
          />
          <el-table-column
            :label="S.account.kbMembersLabel"
            prop="member_count"
            align="center"
            width="100"
          />
          <el-table-column
            :label="S.account.kbAccessLabel"
            width="280"
            show-overflow-tooltip
          >
            <template #default="{ row }">{{ joinInfo(row) }}</template>
          </el-table-column>
          <!-- 整行也能点（见 el-table 的 @row-click） -->
          <el-table-column :label="S.ui.actions" align="center" width="100">
            <template #default="{ row }">
              <el-button link type="primary" @click.stop="openKb(row.kb.id)">
                {{ S.account.openKb }}
              </el-button>
            </template>
          </el-table-column>
          <!-- 表体四态：不在任何工作区 / 名单取不到 / 没有库 / 没有匹配
               （取数中走 v-loading） -->
          <template #empty>
            <div v-if="loading" />
            <div
              v-else-if="noWorkspace"
              class="flex flex-col items-center gap-3 py-4 text-center leading-normal"
            >
              <p class="text-body text-ink">{{ S.kbEntry.guideTitle }}</p>
              <p class="text-sub text-ink-2">{{ S.kbEntry.guideBody }}</p>
              <el-button @click="reload">{{ S.kbEntry.retry }}</el-button>
            </div>
            <div
              v-else-if="mine.isError.value"
              class="flex items-center justify-center gap-4 py-4 leading-normal"
            >
              <p class="text-body text-ink">
                {{ S.account.kbsLoadFailed }}
                <span v-if="mine.error.value?.message" class="ml-2 text-sub text-ink-2">
                  {{ mine.error.value.message }}
                </span>
              </p>
              <el-button @click="mine.refetch()">{{ S.ui.retry }}</el-button>
            </div>
            <p v-else-if="allKbs.length === 0">{{ S.graph.settings.kbs.empty }}</p>
            <div v-else-if="rows.length === 0" class="flex items-center gap-3">
              <span>{{ S.ui.noMatches }}</span>
              <el-button link type="primary" @click="filter = ''">
                {{ S.account.clearFilter }}
              </el-button>
            </div>
          </template>
        </el-table>
        <pagination
          v-show="rows.length > 0"
          :total="rows.length"
          v-model:page="page"
          v-model:limit="pageSize"
        />
      </div>
    </div>

    <!-- 新建知识库弹窗：缺省 restricted，不污染全员切换器 -->
    <UDialog
      :open="creating"
      :close-label="S.ui.close"
      width="sm"
      @update:open="(o: boolean) => !o && (creating = false)"
    >
      <template #title>
        <span>{{ S.settings.kbs.newKb }}</span>
      </template>
      <template #default>
        <div class="space-y-3">
          <!-- 每格带标签（标签在左）：只靠占位符的话，一开始输入就分不清哪格是名称、
               哪格是描述 -->
          <div class="form-row">
            <div class="text-body font-bold text-ink">
              {{ S.settings.kbs.name }}
            </div>
            <el-input v-model="name" />
          </div>
          <div class="form-row">
            <div class="text-body font-bold text-ink">
              {{ S.settings.kbs.description }}
            </div>
            <el-input v-model="desc" type="textarea" :rows="3" />
            <div class="text-aux text-ink-2">{{ S.settings.kbs.descriptionHint }}</div>
            <el-checkbox
              v-model="restricted"
              class="mt-1"
              :label="S.settings.kbs.visRestricted"
            />
          </div>
          <!-- 包是可选的，而且**多半只装一个**：换成搜着选 -->
          <div class="form-row">
            <div class="text-body font-bold text-ink">
              {{ S.settings.kbs.packsLabel }}
            </div>
            <el-select
              multiple
              filterable
              class="w-full"
              :model-value="packs"
              :placeholder="S.settings.kbs.packsPick"
              :no-data-text="S.settings.kbs.packsNone"
              @update:model-value="(v: string[]) => (packs = v)"
            >
              <el-option
                v-for="p in packsQ.data.value?.packs ?? []"
                :key="p.id"
                :value="p.id"
                :label="p.name"
              >
                <span class="flex flex-col">
                  <span>{{ p.name }}</span>
                  <span class="text-aux text-ink-2">
                    {{ S.settings.kbs.packsCount(p.classes, p.properties) }}
                  </span>
                </span>
              </el-option>
            </el-select>
            <div class="text-aux text-ink-2">{{ S.settings.kbs.packsHint }}</div>
          </div>
          <p v-if="createErr" class="mt-2 text-sub text-danger">{{ createErr }}</p>
        </div>
      </template>
      <template #footer>
        <el-button @click="creating = false">{{ S.library.cancel }}</el-button>
        <el-button
          type="primary"
          :disabled="!name.trim() || creatingBusy"
          @click="create"
        >
          {{ S.settings.kbs.create }}
        </el-button>
      </template>
    </UDialog>
  </div>
</template>
