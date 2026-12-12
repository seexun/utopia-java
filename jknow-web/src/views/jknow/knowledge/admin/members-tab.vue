<!-- 工作区成员（对照旧仓 pages/Members.tsx 全量）：一张表 + 行尾「编辑」弹窗
     （改角色/移出）、管理员代开账号（注册关闭后的唯一入口）、停用与恢复
     （部署级，只有管理员看得到）。停用不是另一张表，是这份名单里的一种状态。
     2026-12-12 列表骨架对齐示例系统（与若依原生列表页同款）：页头 + 搜索卡
     （.pagecont-top）+ 表格卡（.pagecont-bottom：el-table + 分页条）。 -->
<script setup lang="ts">
import { ref, computed } from "vue";
import { useQuery, useMutation, useQueryClient } from "@tanstack/vue-query";
import { Icon } from "@iconify/vue/dist/offline";
import {
  members as membersApi,
  orgUsers,
  setMemberRole,
  removeMember
} from "@/api/knowledge/workspaces";
import {
  adminCreateUser,
  deactivatedUsers,
  adminDeactivateUser,
  adminReactivateUser
} from "@/api/knowledge/admin";
import { me as meApi } from "@/api/knowledge/auth";
import type { Member, OrgUser } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { toast } from "@/domain/toast";
import { useKbContext } from "@/composables/useKbContext";
import { DangerConfirm, UDialog } from "@/components/knowledge/dialog";
/* PageHeader（reskin-b1 自 gvdata 零改写迁入）：22/800 标题 + extra 动作区 */
import PageHeader from "@/components/PageHeader/index.vue";

const ROLES = ["owner", "admin", "editor", "viewer"] as const;
const ROLE_OPTIONS = ROLES.map(r => ({
  value: r,
  label: S.members.roles[r as keyof typeof S.members.roles]
}));
/* 每页几条：分页条上的「N 条/页」改得了 */
const memberPageSize = ref(10);

// 工作区经 useKbContext 解析（记忆优先，否则列表第一个）：刷新、新标签页直开
// 也取得到
const { workspace } = useKbContext();
const workspaceId = computed(() => workspace.value?.id);

const queryClient = useQueryClient();
const me = useQuery({ queryKey: ["me"], queryFn: meApi });
const membersQ = useQuery({
  queryKey: computed(() => ["members", workspaceId.value]),
  queryFn: () => membersApi(workspaceId.value!),
  enabled: computed(() => !!workspaceId.value)
});
const usersQ = useQuery({ queryKey: ["orgUsers"], queryFn: orgUsers });
/** 停用的账号是部署级的，成员表里查不到——另取一次并进同一份名单。
 *  **只有管理员看得到**：恢复也只有他能做 */
const deactQ = useQuery({
  queryKey: ["deactivatedUsers"],
  queryFn: deactivatedUsers,
  enabled: computed(() => !!me.data.value?.is_admin)
});

const filter = ref("");
const role = ref("all");
const status = ref<"all" | "active" | "deactivated">("active");
const memberPage = ref(0);
const adding = ref(false);
const creating = ref(false);
const addUserId = ref("");
const addRole = ref("viewer");
const editing = ref<Person | null>(null);
const deactivating = ref<{ id: string; name: string } | null>(null);
const editRole = ref("");

function refresh() {
  queryClient.invalidateQueries({ queryKey: ["members", workspaceId.value] });
}
function onErr(e: unknown) {
  toast.error(e instanceof Error ? e.message : String(e));
}

async function saveRole(userId: string, r: string) {
  try {
    await setMemberRole(workspaceId.value!, userId, r);
    toast.success(S.toast.saved);
    refresh();
  } catch (e) {
    onErr(e);
  }
}
async function doRemove(userId: string) {
  try {
    await removeMember(workspaceId.value!, userId);
    toast.success(S.toast.deleted);
    refresh();
  } catch (e) {
    onErr(e);
  }
}
async function doDeactivate(userId: string) {
  try {
    await adminDeactivateUser(userId);
    refresh();
    queryClient.invalidateQueries({ queryKey: ["deactivatedUsers"] });
    toast.success(S.toast.saved);
  } catch (e) {
    onErr(e);
  }
}
const revive = useMutation({
  mutationFn: (userId: string) => adminReactivateUser(userId),
  onSuccess: () => {
    refresh();
    queryClient.invalidateQueries({ queryKey: ["deactivatedUsers"] });
    queryClient.invalidateQueries({ queryKey: ["orgUsers"] });
    toast.success(S.toast.saved);
  },
  onError: onErr
});

/** 名单里的一行。停用的账号也是一行——它没有工作区角色，别的都一样 */
type Person = Member & { deactivated: boolean };
const people = computed<Person[]>(() => [
  ...(membersQ.data.value ?? []).map(m => ({ ...m, deactivated: false })),
  ...(deactQ.data.value ?? []).map((u: OrgUser): Person => ({
    user_id: u.id,
    display_name: u.display_name,
    email: u.email,
    role: "",
    is_admin: u.is_admin,
    deactivated: true
  }))
]);
const needle = computed(() => filter.value.trim().toLowerCase());
const memberList = computed(() =>
  people.value
    .filter(
      p =>
        status.value === "all" ||
        (status.value === "deactivated") === p.deactivated
    )
    .filter(p => role.value === "all" || p.role === role.value)
    .filter(
      p =>
        !needle.value ||
        p.display_name.toLowerCase().includes(needle.value) ||
        p.email.toLowerCase().includes(needle.value)
    )
    // 停用的沉底：他们仍然列着，但不该排在还在用的人前面
    .sort((a, b) => Number(a.deactivated) - Number(b.deactivated))
);
/** 分页切片（页码越界回落最后一页——筛完名单变短时不再空屏） */
const paged = computed(() => {
  const pageCount = Math.max(
    1,
    Math.ceil(memberList.value.length / memberPageSize.value)
  );
  const safe = Math.min(memberPage.value, pageCount - 1);
  return {
    rows: memberList.value.slice(
      safe * memberPageSize.value,
      (safe + 1) * memberPageSize.value
    ),
    safe
  };
});
const pagedMembers = computed(() => paged.value.rows);
/** 分页条（若依 / 示例系统列表页骨架自带的那一条）用的是 1 基页号 */
const memberPageNo = computed({
  get: () => memberPage.value + 1,
  set: (v: number) => (memberPage.value = v - 1)
});
/** 停用的那一行压暗：他们仍然列着，但一眼看得出不在用 */
const rowClass = ({ row }: { row: Person }) =>
  row.deactivated ? "opacity-55" : "";

const memberIds = computed(
  () => new Set((membersQ.data.value ?? []).map(m => m.user_id))
);
const addable = computed(() =>
  (usersQ.data.value ?? []).filter(u => !memberIds.value.has(u.id))
);

/* 代开账号弹窗的状态。长度口径与后端一致（审查 CH2 家族）：账号 ≤50、
 * 昵称 ≤30、口令 8–20（与个人中心密码卡同口径）。workspaceId 没解析出来
 * 之前不能建——请求体要带 workspace_id，后端缺它直接 422 */
const nuEmail = ref("");
const nuName = ref("");
const nuPassword = ref("");
const nuRole = ref("editor");
const nuError = ref<string | null>(null);
const nuValid = computed(
  () =>
    !!workspaceId.value &&
    nuEmail.value.includes("@") &&
    nuName.value.trim() &&
    nuPassword.value.length >= 8 &&
    nuPassword.value.length <= 20
);
const creatingBusy = ref(false);
async function createUser() {
  creatingBusy.value = true;
  nuError.value = null;
  try {
    await adminCreateUser({
      email: nuEmail.value.trim(),
      display_name: nuName.value.trim(),
      password: nuPassword.value,
      role: nuRole.value,
      workspace_id: workspaceId.value!
    });
    nuEmail.value = "";
    nuName.value = "";
    nuPassword.value = "";
    queryClient.invalidateQueries({ queryKey: ["orgUsers"] });
    creating.value = false;
    refresh();
    toast.success(S.toast.created);
  } catch (e) {
    nuError.value = e instanceof Error ? e.message : String(e);
  }
  creatingBusy.value = false;
}

function reset(fn: () => void) {
  fn();
  memberPage.value = 0;
}
/** 搜索卡的「重置」：三个筛子回到默认 */
function resetQuery() {
  filter.value = "";
  role.value = "all";
  status.value = "active";
  memberPage.value = 0;
}
</script>

<template>
  <div class="list-page">
    <!-- 页头：动作在右——添加已有账号是常规动作，创建用户是主行动（管理员才有） -->
    <PageHeader :title="S.settings.tabMembers">
      <template #extra>
        <el-button @click="adding = true">{{ S.members.addExisting }}</el-button>
        <el-button
          v-if="me.data.value?.is_admin"
          type="primary"
          :disabled="!workspaceId"
          @click="creating = true"
        >
          <Icon icon="lucide:plus" width="14" height="14" class="mr-1" />
          {{ S.settings.newUser }}
        </el-button>
      </template>
    </PageHeader>

    <!-- 搜索卡：三个筛子（状态只有管理员看得到——停用的名单也只给他看）。筛选即时
         生效，「搜索」点了等于再筛一次，「重置」回到默认（在用的 / 全部角色 / 无关键词） -->
    <div class="pagecont-top">
      <el-form :inline="true" label-width="68px" @submit.prevent>
        <el-form-item :label="S.members.userLabel">
          <el-input
            v-model="filter"
            :placeholder="S.settings.searchUsers"
            clearable
            style="width: 240px"
            @input="reset(() => {})"
          />
        </el-form-item>
        <el-form-item :label="S.members.roleLabel">
          <el-select v-model="role" style="width: 240px" @change="reset(() => {})">
            <el-option value="all" :label="S.members.filterAllRoles" />
            <el-option
              v-for="r in ROLE_OPTIONS"
              :key="r.value"
              :value="r.value"
              :label="r.label"
            />
          </el-select>
        </el-form-item>
        <el-form-item
          v-if="me.data.value?.is_admin"
          :label="S.members.statusLabel"
        >
          <el-select
            v-model="status"
            style="width: 240px"
            @change="reset(() => {})"
          >
            <el-option value="active" :label="S.members.filterActive" />
            <el-option value="deactivated" :label="S.members.filterDeactivated" />
            <el-option value="all" :label="S.members.filterAll" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" icon="Search" @click="reset(() => {})">
            {{ S.ui.search }}
          </el-button>
          <el-button icon="Refresh" @click="resetQuery">{{ S.ui.reset }}</el-button>
        </el-form-item>
      </el-form>
    </div>

    <!-- 表格卡。停用的账号这一行只有一件事可做（恢复）：直接摆出来，不藏进弹窗 -->
    <div class="pagecont-bottom">
      <el-table :data="pagedMembers" row-key="user_id" :row-class-name="rowClass">
        <el-table-column :label="S.members.userLabel" min-width="280">
          <template #default="{ row }">
            <div class="flex items-center gap-2">
              <span class="truncate text-body text-ink">{{ row.display_name }}</span>
              <span v-if="row.is_admin" class="badge-soft badge-soft-info shrink-0">
                {{ S.members.systemAdmin }}
              </span>
            </div>
            <div class="truncate text-sub text-ink-2">{{ row.email }}</div>
          </template>
        </el-table-column>
        <el-table-column :label="S.members.roleLabel" align="center" width="160">
          <template #default="{ row }">
            <span class="text-ink-2">
              {{
                row.deactivated
                  ? "—"
                  : (S.members.roles[row.role as keyof typeof S.members.roles] ??
                    row.role)
              }}
            </span>
          </template>
        </el-table-column>
        <el-table-column :label="S.members.statusLabel" align="center" width="140">
          <template #default="{ row }">
            <span v-if="row.deactivated" class="badge-soft badge-soft-danger">
              {{ S.members.filterDeactivated }}
            </span>
            <span v-else class="text-sub text-ink-2">
              {{ S.members.filterActive }}
            </span>
          </template>
        </el-table-column>
        <el-table-column :label="S.ui.actions" align="center" width="140">
          <template #default="{ row }">
            <el-button
              v-if="row.deactivated"
              type="primary"
              link
              :disabled="revive.isPending.value"
              @click="revive.mutate(row.user_id)"
            >
              {{ S.members.reactivate }}
            </el-button>
            <el-button
              v-else
              type="primary"
              link
              @click="
                editing = row;
                editRole = row.role;
              "
            >
              {{ S.ui.edit }}
            </el-button>
          </template>
        </el-table-column>
        <template #empty>{{ S.ui.noMatches }}</template>
      </el-table>
      <pagination
        v-show="memberList.length > 0"
        :total="memberList.length"
        v-model:page="memberPageNo"
        v-model:limit="memberPageSize"
      />
    </div>

    <!-- 把一个**已有账号**加进这个工作区：凭空造一个人是另一个动作 -->
    <el-dialog
      v-model="adding"
      :title="S.members.addExisting"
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
            :placeholder="S.members.pickUser"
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
              v-for="r in ROLE_OPTIONS"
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
              saveRole(addUserId, addRole);
              adding = false;
            }
          "
        >
          {{ S.members.add }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 管理员代开账号。这是**给别人开账号**，不是登录 -->
    <el-dialog
      v-model="creating"
      :title="S.settings.newUser"
      width="32rem"
      append-to-body
    >
      <div class="space-y-3">
        <div class="form-row">
          <div class="text-body font-bold text-ink">
            {{ S.login.email }}
          </div>
          <el-input v-model="nuEmail" autocomplete="off" :maxlength="50" />
        </div>
        <div class="form-row">
          <div class="text-body font-bold text-ink">
            {{ S.login.displayName }}
          </div>
          <el-input v-model="nuName" autocomplete="off" :maxlength="30" />
        </div>
        <div class="form-row">
          <div class="text-body font-bold text-ink">
            {{ S.settings.initialPassword }}
          </div>
          <el-input
            v-model="nuPassword"
            type="password"
            show-password
            maxlength="20"
            autocomplete="new-password"
          />
          <div class="text-sub text-ink-2">{{ S.settings.initialPasswordHint }}</div>
        </div>
        <div class="form-row">
          <div class="text-body font-bold text-ink">
            {{ S.members.roleLabel }}
          </div>
          <el-select v-model="nuRole" class="w-full">
            <el-option value="admin" :label="S.members.roles.admin" />
            <el-option value="editor" :label="S.members.roles.editor" />
            <el-option value="viewer" :label="S.members.roles.viewer" />
          </el-select>
        </div>
      </div>
      <p v-if="nuError" class="mt-3 text-sub text-danger">{{ nuError }}</p>
      <template #footer>
        <el-button @click="creating = false">{{
          S.members.cancel
        }}</el-button>
        <el-button
          type="primary"
          :disabled="!nuValid || creatingBusy"
          @click="createUser"
        >
          {{ S.settings.createUserBtn }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 一个成员的弹窗：改身份在正文，停用与移出在左下角。**停用和移出是两件事** -->
    <UDialog
      :open="!!editing"
      :close-label="S.members.close"
      width="sm"
      @update:open="(o: boolean) => !o && (editing = null)"
    >
      <template #title>
        <span>{{ editing?.display_name }}</span>
      </template>
      <template #description>
        <span>{{ editing?.email }}</span>
      </template>
      <template #default>
        <div class="form-row">
          <div class="text-body font-bold text-ink">
            {{ S.members.roleLabel }}
          </div>
          <el-select v-model="editRole" class="w-full">
            <el-option
              v-for="r in ROLE_OPTIONS"
              :key="r.value"
              :value="r.value"
              :label="r.label"
            />
          </el-select>
        </div>
      </template>
      <template #footer>
        <div class="foot-danger">
          <!-- T4：自列比较改 email——me() 的 User.id 是若依 userId 字符串（utopia uuid
               不在 getInfo 响应面，T3 遗留缺口），与成员行的 user_id(uuid) 恒不等；
               userName 与成员 email 同源（sys_user.user_name），自列判定由此闭合 -->
          <el-button
            v-if="
              me.data.value?.is_admin && me.data.value?.email !== editing?.email
            "
            :title="S.members.deactivateHint"
            @click="
              () => {
                deactivating = {
                  id: editing!.user_id,
                  name: editing!.display_name
                };
                editing = null;
              }
            "
          >
            {{ S.members.deactivate }}
          </el-button>
          <el-button
            @click="
              () => {
                doRemove(editing!.user_id);
                editing = null;
              }
            "
          >
            {{ S.members.remove }}
          </el-button>
        </div>
        <el-button @click="editing = null">{{
          S.members.cancel
        }}</el-button>
        <el-button
          type="primary"
          :disabled="editRole === editing?.role"
          @click="
            () => {
              if (editing && editRole !== editing.role)
                saveRole(editing.user_id, editRole);
              editing = null;
            }
          "
        >
          {{ S.members.save }}
        </el-button>
      </template>
    </UDialog>

    <!-- 停用先问一句——用全站的对话框而不是浏览器原生 confirm() -->
    <DangerConfirm
      v-if="deactivating"
      :title="S.members.deactivate"
      :hint="S.members.deactivateConfirm(deactivating.name)"
      :confirm-label="S.members.deactivate"
      :cancel-label="S.members.cancel"
      @confirm="
        () => {
          doDeactivate(deactivating!.id);
          deactivating = null;
        }
      "
      @cancel="deactivating = null"
    />
  </div>
</template>
