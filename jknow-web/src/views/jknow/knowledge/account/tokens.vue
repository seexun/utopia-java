<!-- 个人令牌页（对照旧仓 pages/Tokens.tsx 全量）：我发过的令牌表 + 发放弹窗 +
     撤销（两击确认）。明文只在发放那一次的响应里出现——所以发放的下一秒就是
     「把它抄走」：一个窗口两副内容，先是表单，发出来之后是明文 + MCP 配置片段，
     中间不关窗，关掉就再也看不到它了。撤销过的沉底但仍然列着。
     reskin-b4 模板层重造（script 逻辑零动，仅 import 换装）：h1 行升 PageHeader
     （hint 作副题、新令牌主行动入 extra），表格/发放弹窗结构与接线原样。
     2026-12-12 列表骨架对齐示例系统（与若依原生列表页同款）：表格卡
     （.pagecont-bottom：el-table + 分页条），原先是手写 table。 -->
<script setup lang="ts">
import { ref, computed } from "vue";
import { useQuery, useMutation, useQueryClient } from "@tanstack/vue-query";
import KeyRoundIcon from "~icons/lucide/key-round";
import CheckIcon from "~icons/lucide/check";
import CopyIcon from "~icons/lucide/copy";
import PlusIcon from "~icons/lucide/plus";
import { tokens as tokensApi, issueToken, revokeToken } from "@/api/knowledge/me";
import { kbs as kbsApi } from "@/api/knowledge/kbs";
import type { Kb, TokenView } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { toast } from "@/domain/toast";
import { copyAndSay } from "@/domain/clipboard";
import { useKbContext } from "@/composables/useKbContext";
import { UDialog } from "@/components/knowledge/dialog";
/* PageHeader（reskin-b1 自 gvdata 零改写迁入）：22/800 标题 + 副题 + extra 动作区 */
import PageHeader from "@/components/PageHeader/index.vue";

defineOptions({ name: "AccountTokens" });

const EXPIRY_CHOICES = [30, 90, 365, 0] as const;

const queryClient = useQueryClient();
const list = useQuery({ queryKey: ["tokens"], queryFn: tokensApi });
// 库范围选择与 MCP 片段要库的名字。工作区经 useKbContext 解析（记忆优先，否则
// 列表第一个）：刷新、新标签页直开也取得到
const { workspace } = useKbContext();
const kbsQ = useQuery({
  queryKey: computed(() => ["kbs", workspace.value?.id]),
  queryFn: () => kbsApi(workspace.value!.id),
  enabled: computed(() => !!workspace.value)
});
const kbList = computed<Kb[]>(() => kbsQ.data.value ?? []);

const ymd = (iso: string) => iso.slice(0, 10);

// 活的在前、按新到旧；撤销过的沉底但仍然列着
const rows = computed(() =>
  [...(list.data.value?.tokens ?? [])].sort((a, b) => {
    if (!!a.revoked_at !== !!b.revoked_at) return a.revoked_at ? 1 : -1;
    return b.created_at.localeCompare(a.created_at);
  })
);
/* 分页条是列表页骨架自带的那一条：名单在客户端，按页切片 */
const page = ref(1);
const pageSize = ref(10);
const paged = computed(() =>
  rows.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value)
);
/** 撤销过的那一行压暗 */
const rowClass = ({ row }: { row: TokenView }) =>
  row.revoked_at ? "opacity-55" : "";

/* ---- 发放：一个窗口两副内容 ---- */
const creating = ref(false);
const issued = ref<{ token: string; info: TokenView } | null>(null);
const name = ref("");
const scope = ref<"read" | "write">("read");
const picked = ref(new Set<string>());
const days = ref<number>(90);
const issueErr = ref<string | null>(null);
const issuing = ref(false);

const issue = useMutation({
  mutationFn: () =>
    issueToken({
      name: name.value.trim(),
      scope: scope.value,
      // 缺省 = 这个人能进的全部库
      kb_ids: picked.value.size ? Array.from(picked.value) : null,
      expires_in_days: days.value
    }),
  onSuccess: res => {
    // 同一个窗口换一副内容：发完立刻是"把它抄走"
    issued.value = res;
    name.value = "";
    picked.value = new Set();
    issueErr.value = null;
    queryClient.invalidateQueries({ queryKey: ["tokens"] });
  },
  onError: (e: Error) => (issueErr.value = e.message)
});
function close() {
  creating.value = false;
  issued.value = null;
}

/* ---- 撤销：不可撤回，但代价只是重发一枚——轻确认（二次点击） ---- */
const armed = ref<string | null>(null);
const revoke = useMutation({
  mutationFn: (id: string) => revokeToken(id),
  onSettled: () => queryClient.invalidateQueries({ queryKey: ["tokens"] }),
  onSuccess: () => toast.success(S.toast.saved),
  onError: (e: Error) => toast.error(e.message)
});
/** 撤销是两下的事：第一下把这一颗按钮换成「确认撤销」，第二下才真撤；待确认态跟着焦点
 *  走，按钮失焦即收回（模板里的 @blur）。两态必须是同一颗按钮换字换色，不能拆成两颗
 *  交替出现——拆开的话点第一下时旧按钮被替换、新按钮没有焦点，失焦事件永远不会来，
 *  待确认态就一直挂到点别行为止 */
function clickRevoke(row: TokenView) {
  if (armed.value === row.id) {
    armed.value = null;
    revoke.mutate(row.id);
    return;
  }
  armed.value = row.id;
}

const kbName = computed(() => {
  const m = new Map(kbList.value.map(k => [k.id, k.name]));
  return (id: string) => m.get(id) ?? id.slice(0, 8);
});

/* ---- 发出来的那枚：明文 + 配置片段（0014：每个库一个端点） ---- */
const copyDone = ref(false);
async function copy(text: string) {
  // 复制成了才换成「已复制」——先换字再复制，在 http 页面上什么也没复制
  if (!(await copyAndSay(text, S.account.copied))) return;
  copyDone.value = true;
  window.setTimeout(() => (copyDone.value = false), 1500);
}
function mcpSnippet(kbId: string, kbName: string, token: string): string {
  const slug =
    kbName
      .toLowerCase()
      .replace(/[^a-z0-9]+/g, "-")
      .replace(/^-+|-+$/g, "") || "kb";
  const cfg = {
    mcpServers: {
      [`utopia-${slug}`]: {
        type: "http",
        url: `${window.location.origin}/api/v1/kbs/${kbId}/mcp`,
        headers: { Authorization: `Bearer ${token}` }
      }
    }
  };
  return JSON.stringify(cfg, null, 2);
}
const snippetKbId = ref("");
const snippet = computed(() => {
  if (!issued.value) return "";
  // 片段默认指向令牌限定的第一个库；没限定就取列表第一个
  const ids = issued.value.info.kb_ids ?? [];
  const candidates = ids.length ? kbList.value.filter(k => ids.includes(k.id)) : kbList.value;
  const id = snippetKbId.value || candidates[0]?.id || kbList.value[0]?.id || "";
  const kb = kbList.value.find(k => k.id === id);
  return kb ? mcpSnippet(kb.id, kb.name, issued.value.token) : "";
});
const snippetCandidates = computed(() => {
  if (!issued.value) return [];
  const ids = issued.value.info.kb_ids ?? [];
  return ids.length ? kbList.value.filter(k => ids.includes(k.id)) : kbList.value;
});
</script>

<template>
  <!-- 页根定高（h-full）：表格卡吃掉余下高度、一页放不下时表体在卡内滚（.list-page，
       见 theme.scss）。用「至少占满」的话表格卡会跟着内容长高，变成整页滚动 -->
  <div class="flex h-full min-h-0 flex-col px-4 py-4">
    <div class="list-page">
      <!-- 页头（reskin-b4）：hint 升副题；唯一主行动=新令牌（发放是个动作，
           不是这一页的常驻内容：表单住在弹窗里） -->
      <PageHeader :title="S.account.tokensTitle" :subtitle="S.account.tokensHint">
        <template #extra>
          <el-button type="primary" @click="creating = true">
            <PlusIcon width="14" height="14" class="mr-1" />
            {{ S.account.newToken }}
          </el-button>
        </template>
      </PageHeader>

      <!-- 表格卡（没有筛选条件，所以这一页没有搜索卡）：我发过的令牌，活的在前 -->
      <div class="pagecont-bottom">
        <el-table
          v-loading="list.isLoading.value"
          :data="paged"
          row-key="id"
          :row-class-name="rowClass"
        >
          <!-- 列宽按 1366 宽（表格可用 1062px）收：七列最小宽度合计 940，不出横向滚动条、
               「操作」列不被裁；更宽的屏上余量给名字与知识库两列 -->
          <el-table-column
            :label="S.account.tokenName"
            min-width="200"
            show-overflow-tooltip
          >
            <template #default="{ row }">
              <KeyRoundIcon
                width="13"
                height="13"
                class="align-[-1px] text-ink-2"
              />
              <span class="ml-1.5 text-ink">{{ row.name }}</span>
              <code class="ml-2 font-mono text-aux text-ink-2">
                {{ row.token_prefix }}…
              </code>
            </template>
          </el-table-column>
          <el-table-column :label="S.account.tokenScope" align="center" width="90">
            <template #default="{ row }">
              <span
                class="badge-soft"
                :class="row.scope === 'write' ? 'badge-soft-warning' : 'badge-soft-info'"
              >
                {{ row.scope === "write" ? S.account.scopeWrite : S.account.scopeRead }}
              </span>
            </template>
          </el-table-column>
          <el-table-column :label="S.account.tokenKbs" min-width="150">
            <template #default="{ row }">
              <!-- 悬停看是哪几个库 -->
              <span
                :title="
                  row.kb_ids?.length ? row.kb_ids.map(kbName).join(' · ') : undefined
                "
              >
                {{
                  row.kb_ids?.length
                    ? S.account.nBases(row.kb_ids.length)
                    : S.account.allBases
                }}
              </span>
            </template>
          </el-table-column>
          <el-table-column :label="S.account.colLastUsed" align="center" width="110">
            <template #default="{ row }">
              {{ row.last_used_at ? ymd(row.last_used_at) : S.account.neverUsed }}
            </template>
          </el-table-column>
          <el-table-column :label="S.account.tokenExpires" align="center" width="110">
            <template #default="{ row }">
              {{ row.expires_at ? ymd(row.expires_at) : S.account.noExpiry }}
            </template>
          </el-table-column>
          <el-table-column :label="S.account.colCreated" align="center" width="110">
            <template #default="{ row }">{{ ymd(row.created_at) }}</template>
          </el-table-column>
          <el-table-column :label="S.ui.actions" align="center" width="170">
            <template #default="{ row }">
              <span v-if="row.revoked_at" class="badge-soft badge-soft-danger">
                {{ S.account.revokedOn(ymd(row.revoked_at)) }}
              </span>
              <!-- 撤销是两下的事：同一颗按钮在「撤销」与「确认撤销」两态之间换字换色，
                   焦点不丢，失焦即收回（见 script 的 clickRevoke） -->
              <el-button
                v-else
                link
                :type="armed === row.id ? 'danger' : 'primary'"
                :disabled="revoke.isPending.value"
                @click="clickRevoke(row)"
                @blur="armed = null"
              >
                {{ armed === row.id ? S.account.revokeConfirm : S.account.revoke }}
              </el-button>
            </template>
          </el-table-column>
          <template #empty>{{ S.account.noTokens }}</template>
        </el-table>
        <pagination
          v-show="rows.length > 0"
          :total="rows.length"
          v-model:page="page"
          v-model:limit="pageSize"
        />
      </div>
    </div>

    <!-- 一个窗口两副内容：先是表单，发出来之后是那一枚明文。中间不关窗 -->
    <UDialog
      :open="creating || !!issued"
      :close-label="S.ui.close"
      :width="issued ? 'lg' : 'md'"
      @update:open="(o: boolean) => !o && close()"
    >
      <template #title>
        <span>{{ issued ? S.account.issuedTitle : S.account.newToken }}</span>
      </template>
      <template #description>
        <span v-if="issued">{{ S.account.issuedHint }}</span>
      </template>
      <template #default>
        <!-- 发出来的那一枚：明文 + 配置片段，关掉就再也看不到 -->
        <div v-if="issued">
          <div class="flex items-center gap-2">
            <code
              class="min-w-0 flex-1 truncate rounded-ctl bg-fill px-3 py-2 font-mono text-sub text-ink"
            >
              {{ issued.token }}
            </code>
            <el-button @click="copy(issued.token)">
              <CheckIcon v-if="copyDone" width="14" height="14" class="mr-1" />
              <CopyIcon v-else width="14" height="14" class="mr-1" />
              {{ copyDone ? S.account.copied : S.account.copy }}
            </el-button>
          </div>
          <div class="mt-6 flex flex-wrap items-center justify-between gap-3">
            <!-- 复制挨着标题（文字链）：原先浮在代码块右上角，按钮回到默认尺寸后会盖住头两行 -->
            <div class="flex items-center gap-2">
              <span class="text-body font-medium text-ink">{{
                S.account.mcpTitle
              }}</span>
              <el-button link type="primary" @click="copy(snippet)">
                <CheckIcon v-if="copyDone" width="14" height="14" class="mr-1" />
                <CopyIcon v-else width="14" height="14" class="mr-1" />
                {{ copyDone ? S.account.copied : S.account.copy }}
              </el-button>
            </div>
            <span
              v-if="snippetCandidates.length > 1"
              class="flex items-center gap-2 text-sub text-ink-2"
            >
              {{ S.account.mcpBase }}
              <el-select
                v-model="snippetKbId"
                size="small"
                style="width: 10rem"
                :placeholder="snippetCandidates[0]?.name"
              >
                <el-option
                  v-for="k in snippetCandidates"
                  :key="k.id"
                  :value="k.id"
                  :label="k.name"
                />
              </el-select>
            </span>
          </div>
          <p class="mt-1 text-sub text-ink-2">{{ S.account.mcpHint }}</p>
          <pre
            class="mt-2 overflow-x-auto overscroll-contain rounded-card bg-fill px-3 py-2 font-mono text-sub text-ink-2"
            >{{ snippet }}</pre
          >
        </div>
        <!-- 表单：名字 / 范围 / 过期 / 库搜着选（标签在左，一行一个字段） -->
        <div v-else class="space-y-3">
          <div class="form-row">
            <div class="text-body font-bold text-ink">{{ S.account.tokenName }}</div>
            <el-input
              v-model="name"
              :placeholder="S.account.tokenNamePlaceholder"
              maxlength="64"
            />
          </div>
          <div class="form-row">
            <div class="text-body font-bold text-ink">{{ S.account.tokenScope }}</div>
            <el-radio-group v-model="scope">
              <el-radio-button value="read">{{ S.account.scopeRead }}</el-radio-button>
              <el-radio-button value="write">{{ S.account.scopeWrite }}</el-radio-button>
            </el-radio-group>
            <div class="text-aux text-ink-2">{{ S.account.scopeHint }}</div>
          </div>
          <div class="form-row">
            <div class="text-body font-bold text-ink">{{ S.account.tokenExpires }}</div>
            <el-select v-model="days" class="w-full">
              <el-option
                v-for="d in EXPIRY_CHOICES"
                :key="d"
                :value="d"
                :label="d === 0 ? S.account.expiresNever : S.account.expiresDays(d)"
              />
            </el-select>
          </div>
          <!-- 库可以很多：搜着选。**不选就是全部**——placeholder 自己写着 allBases -->
          <div class="form-row">
            <div class="text-body font-bold text-ink">{{ S.account.tokenKbs }}</div>
            <el-select
              multiple
              filterable
              class="w-full"
              :model-value="[...picked]"
              :placeholder="S.account.allBases"
              @update:model-value="(v: string[]) => (picked = new Set(v))"
            >
              <el-option v-for="k in kbList" :key="k.id" :value="k.id" :label="k.name" />
            </el-select>
          </div>
          <p v-if="issueErr" class="mt-2 text-sub text-danger">{{ issueErr }}</p>
        </div>
      </template>
      <template #footer>
        <template v-if="issued">
          <el-button type="primary" @click="close">
            {{ S.account.tokenDone }}
          </el-button>
        </template>
        <template v-else>
          <el-button @click="close">{{ S.account.cancel }}</el-button>
          <el-button
            type="primary"
            :disabled="!name.trim() || issuing"
            @click="issue.mutate()"
          >
            {{ S.account.issueToken }}
          </el-button>
        </template>
      </template>
    </UDialog>
  </div>
</template>
