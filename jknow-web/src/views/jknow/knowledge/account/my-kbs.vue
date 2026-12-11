<!-- 我的知识库页（对照旧仓 pages/MyKbs.tsx 全量）：可访问的库 + 我的角色 +
     加入信息 + 概览统计 + 新建知识库弹窗（缺省 restricted，不污染全员库列表；
     建库不是系统管理员专属——工作区 Admin 起就能建）。?create=true 落地即开表单
     （「新建」深链指到这里）。
     reskin-b4 模板层重造（script 逻辑零动，仅 import 换装）：h1 行升 PageHeader
     （新建知识库主行动入 extra，权限闸原样），表格/弹窗结构与接线原样。 -->
<script setup lang="ts">
import { ref, computed, watch } from "vue";
import { useRouter, useRoute } from "vue-router";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import SearchIcon from "~icons/lucide/search";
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
import { USkeleton } from "@/components/knowledge/kit";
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

/* 表体的几种状态。取数中 = 工作区还没解析出来（也还没落定为「没有」），或者
   名单还在路上；不在任何工作区里时给引导卡（与菜单入口 kb-entry 同一副）——
   否则是一副转不完的骨架 */
const loading = computed(
  () => (!workspace.value && !settled.value) || mine.isLoading.value
);
const noWorkspace = computed(() => settled.value && !workspace.value);
const reload = () => window.location.reload();
const SKELETON_WIDTHS = ["62%", "48%", "55%"];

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
  <div class="flex min-h-full flex-col px-8 py-6">
    <div class="flex w-full flex-1 flex-col">
      <!-- 页头（reskin-b4）：唯一主行动=新建知识库，建库权限闸原样
           （建库不是系统管理员专属——工作区 Admin 起就能建，api/kbs.rs 的 create） -->
      <PageHeader :title="S.account.kbsTitle">
        <template #extra>
          <el-button
            v-if="me.data.value?.is_admin || ['admin', 'owner'].includes(wsRole.data.value?.role ?? '')"
            type="primary"
            @click="creating = true"
          >
            <PlusIcon width="12" height="12" class="mr-1" />
            {{ S.settings.kbs.newKb }}
          </el-button>
        </template>
      </PageHeader>

      <!-- 筛这份名单的东西在面板外面（DESIGN.md 6） -->
      <div class="relative mb-4">
        <SearchIcon
          class="pointer-events-none absolute left-3 top-1/2 z-10 -translate-y-1/2 text-ink-2"
          width="13"
          height="13"
        />
        <el-input
          v-model="filter"
          class="mykbs-filter"
          style="width: 16rem"
          clearable
          :placeholder="S.account.kbsFilter"
        />
      </div>

      <!-- 一张表，不是一列卡片：每个库的字段都一样，人来这儿是横着比。
           table-fixed + 定宽列：余下的宽度全给库名（唯一会长的一列），库名超长走
           省略号（全名在 title 里），不再把别的列挤到折行 -->
      <div
        class="flex-1 overflow-hidden rounded-card border border-line bg-card"
      >
        <table class="w-full table-fixed text-body">
          <thead>
            <tr class="bg-fill text-left text-sub text-ink">
              <th class="px-4 py-3 font-semibold">
                {{ S.account.kbNameLabel }}
              </th>
              <th class="w-24 px-4 py-3 font-semibold">
                {{ S.account.kbRoleLabel }}
              </th>
              <th class="w-18 px-4 py-3 text-right font-semibold">
                {{ S.account.kbDocsLabel }}
              </th>
              <th class="w-18 px-4 py-3 text-right font-semibold">
                {{ S.account.kbMembersLabel }}
              </th>
              <th class="w-44 px-4 py-3 font-semibold">
                {{ S.account.kbAccessLabel }}
              </th>
              <th class="w-20 px-4 py-3" />
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="row in rows"
              :key="row.kb.id"
              class="cursor-pointer border-t border-line transition-colors hover:bg-fill"
              @click="openKb(row.kb.id)"
            >
              <td class="px-4 py-3">
                <div class="flex min-w-0 items-center gap-2">
                  <span class="min-w-0 truncate text-body text-ink" :title="row.kb.name">
                    {{ row.kb.name }}
                  </span>
                  <!-- 这两个是库自己的性质，不是一列数据：贴在名字旁边 -->
                  <span v-if="row.kb.is_default" class="badge-soft badge-soft-info shrink-0">
                    {{ S.settings.kbs.defaultChip }}
                  </span>
                  <span
                    v-if="row.kb.visibility === 'restricted'"
                    class="flex shrink-0 items-center gap-1 text-aux text-ink-2"
                    :title="S.account.kbRestricted"
                  >
                    <LockIcon width="10" height="10" />
                    {{ S.account.kbRestricted }}
                  </span>
                </div>
              </td>
              <td class="px-4 py-3 text-ink-2">
                {{
                  row.my_role
                    ? (S.account.roleNames[
                        row.my_role as keyof typeof S.account.roleNames
                      ] ?? row.my_role)
                    : "—"
                }}
              </td>
              <td class="px-4 py-3 text-right tabular-nums text-ink-2">
                {{ row.doc_count }}
              </td>
              <td class="px-4 py-3 text-right tabular-nums text-ink-2">
                {{ row.member_count }}
              </td>
              <td
                class="truncate px-4 py-3 text-sub text-ink-2"
                :title="joinInfo(row)"
              >
                {{ joinInfo(row) }}
              </td>
              <!-- 「打开」：点击区比两个字大一圈（上下左右各垫一点，占位不变）；
                   整行也能点（见 tr 的 @click） -->
              <td class="whitespace-nowrap px-4 py-3 text-right">
                <button
                  type="button"
                  class="link-inline -my-1 -mr-2 px-2 py-1 text-sub"
                  @click.stop="openKb(row.kb.id)"
                >
                  {{ S.account.openKb }}
                </button>
              </td>
            </tr>
          </tbody>
        </table>
        <!-- 表体四态：取数中 / 不在任何工作区 / 名单取不到 / 没有库或没有匹配 -->
        <div v-if="loading" class="space-y-4 px-4 py-5" aria-busy="true">
          <USkeleton
            v-for="i in SKELETON_WIDTHS.length"
            :key="i"
            class="h-4"
            :style="{ width: SKELETON_WIDTHS[i - 1] }"
          />
        </div>
        <div
          v-else-if="noWorkspace"
          class="flex flex-col items-center gap-3 px-4 py-10 text-center"
        >
          <p class="text-body text-ink">{{ S.kbEntry.guideTitle }}</p>
          <p class="text-sub text-ink-2">{{ S.kbEntry.guideBody }}</p>
          <el-button @click="reload">{{ S.kbEntry.retry }}</el-button>
        </div>
        <div
          v-else-if="mine.isError.value"
          class="flex items-center justify-between gap-4 px-4 py-6"
        >
          <p class="text-body text-ink">
            {{ S.account.kbsLoadFailed }}
            <span v-if="mine.error.value?.message" class="ml-2 text-sub text-ink-2">
              {{ mine.error.value.message }}
            </span>
          </p>
          <el-button @click="mine.refetch()">{{ S.ui.retry }}</el-button>
        </div>
        <p v-else-if="allKbs.length === 0" class="px-4 py-6 text-body text-ink-2">
          {{ S.graph.settings.kbs.empty }}
        </p>
        <div
          v-else-if="rows.length === 0"
          class="flex items-center gap-3 px-4 py-6 text-body text-ink-2"
        >
          <span>{{ S.ui.noMatches }}</span>
          <button type="button" class="link-inline text-sub" @click="filter = ''">
            {{ S.account.clearFilter }}
          </button>
        </div>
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

<style scoped>
.mykbs-filter :deep(.el-input__wrapper) {
  padding-left: 32px;
}
</style>
