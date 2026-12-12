<!-- 系统层数据源（对照旧仓 DataSourcesAdmin + NewDataSourceDialog + SourceGrants）：
     凭据只进不出，列表只显示 host:port/db 摘要；注册按引擎填几格拼连接串
     （dsSpecs——domain/pages/Settings.ts 随迁件），试连**不落库**；
     授权给工作区（0014：授权与挂载是两层），收回时连已挂上的一起卸掉。
     2026-12-12 列表骨架对齐示例系统（与若依原生列表页同款）：表格卡
     （.pagecont-bottom：el-table + 分页条），原先是手写 table；说明句升页头副题、
     「添加数据源」进页头动作区（都在 datasources.vue）。 -->
<script setup lang="ts">
import { ref, computed } from "vue";
import { useQuery, useQueries, useMutation, useQueryClient } from "@tanstack/vue-query";
import { Icon } from "@iconify/vue/dist/offline";
import {
  adminDataSources,
  adminCreateDataSource,
  adminDeleteDataSource,
  adminTestDataSource,
  adminTestConnString,
  dataSourceGrants,
  grantDataSource,
  revokeDataSource
} from "@/api/knowledge/admin";
import { workspaces as workspacesApi } from "@/api/knowledge/workspaces";
import { dsSpecs } from "@/domain/pages/Settings";
import type { DataSourceView } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { toast } from "@/domain/toast";
import { UDialog } from "@/components/knowledge/dialog";

const queryClient = useQueryClient();
const list = useQuery({ queryKey: ["dataSources"], queryFn: adminDataSources });
const wss = useQuery({ queryKey: ["workspaces"], queryFn: workspacesApi });

const creating = ref(false);
// 授权是按工作区的，单租户部署里那一个工作区谁也没见过——所以它不占表里一列，
// 点「可用于」那一格才展开
const grantsFor = ref<DataSourceView | null>(null);
const invalidate = () =>
  queryClient.invalidateQueries({ queryKey: ["dataSources"] });
const onErr = (e: unknown) =>
  toast.error(e instanceof Error ? e.message : String(e));

const remove = useMutation({
  mutationFn: (id: string) => adminDeleteDataSource(id),
  onSettled: invalidate
});
const test = useMutation({
  mutationFn: (id: string) => adminTestDataSource(id),
  // 连不上不是请求失败：后端回 200 + {ok:false, error}。原因要弹出来——只看状态
  // 变成「失败」，分不清是口令错了、端口不通，还是密文打不开要重新录入
  onSuccess: (r: { ok: boolean; error?: string }) => {
    if (!r.ok) toast.error(r.error ?? S.settings.datasources.testFail);
  },
  onSettled: invalidate,
  onError: onErr
});

const rows = computed(() => list.data.value?.data_sources ?? []);
/* 分页条是列表页骨架自带的那一条：名单在客户端，按页切片 */
const page = ref(1);
const pageSize = ref(10);
const paged = computed(() =>
  rows.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value)
);
/** 页头的「添加数据源」在 datasources.vue 里，经这里打开登记弹窗 */
defineExpose({ openCreate: () => (creating.value = true) });

/* ---- 注册弹窗：引擎 → 名称 → 字段 → 连接串自动拼 → 试连 → 存 ---- */
const specs = dsSpecs();
const dsName = ref("");
const engineId = ref(specs[0]?.id ?? "postgres");
const values = ref<Record<string, string>>({});
const spec = computed(
  () => specs.find(s => s.id === engineId.value) ?? specs[0]
);
const conn = computed(() => {
  try {
    return spec.value.build(values.value);
  } catch {
    // build 对缺席的键容忍（#573）；这里再兜一层
    return "";
  }
});
const filled = computed(() =>
  spec.value.fields.every(f => f.optional || (values.value[f.key] ?? "").trim())
);
const ready = computed(() => !!dsName.value.trim() && filled.value);
// 对话框上一次只说一个结果：试连和新增各有自己的错误，两个都留着就是
// 同一句话出现两次（#921）。改字段、换动作，前一个结果就不作数了
const probe = ref<{ ok: boolean; error?: string } | null>(null);
const probeErr = ref<string | null>(null);
const probing = ref(false);
const createErr = ref<string | null>(null);
const creatingBusy = ref(false);
function resetResults() {
  probe.value = null;
  probeErr.value = null;
  createErr.value = null;
}
function setField(key: string, v: string) {
  resetResults();
  values.value = { ...values.value, [key]: v };
}
async function probeConn() {
  probing.value = true;
  createErr.value = null;
  try {
    probe.value = await adminTestConnString(conn.value);
  } catch (e) {
    probeErr.value = e instanceof Error ? e.message : String(e);
  }
  probing.value = false;
}
async function create() {
  creatingBusy.value = true;
  try {
    await adminCreateDataSource({
      name: dsName.value.trim(),
      conn_string: conn.value
    });
    dsName.value = "";
    values.value = {};
    resetResults();
    creating.value = false;
    invalidate();
    toast.success(S.toast.created);
  } catch (e) {
    createErr.value = e instanceof Error ? e.message : String(e);
  }
  creatingBusy.value = false;
}
/** 回显时把密码位打码：`postgres://user:••••@host/db` */
const maskedConn = computed(() =>
  conn.value.replace(
    /(\/\/[^:@/]+:)([^@/]+)(@)/,
    (_m, head: string, _pw: string, tail: string) => `${head}••••${tail}`
  )
);

/* ---- 授权面板（SourceGrants 对等） ---- */
const grants = useQuery({
  queryKey: computed(() => ["dataSourceGrants", grantsFor.value?.id]),
  queryFn: () => dataSourceGrants(grantsFor.value!.id),
  enabled: computed(() => !!grantsFor.value)
});
const grantPick = ref("");
const grantNotice = ref<string | null>(null);
const grant = useMutation({
  mutationFn: (wsId: string) => grantDataSource(grantsFor.value!.id, wsId),
  onSuccess: () => {
    grantPick.value = "";
    grantNotice.value = null;
    queryClient.invalidateQueries({
      queryKey: ["dataSourceGrants", grantsFor.value?.id]
    });
  },
  onError: onErr
});
const revokeM = useMutation({
  mutationFn: (wsId: string) => revokeDataSource(grantsFor.value!.id, wsId),
  // 卸了几个要说出来：收回授权会顺带断掉正在用的挂载，悄悄断比断本身更糟
  onSuccess: r => {
    grantNotice.value = S.settings.datasources.grantRevoked(r.unmounted);
    queryClient.invalidateQueries({
      queryKey: ["dataSourceGrants", grantsFor.value?.id]
    });
  },
  onError: onErr
});
const granted = computed(() => grants.data.value?.workspaces ?? []);
const grantedIds = computed(() => new Set(granted.value.map(w => w.id)));
const grantable = computed(() =>
  (wss.data.value ?? []).filter(w => !grantedIds.value.has(w.id))
);

/* ---- 表里「可用于」那一格（审查 C4：原先取的是当前打开面板那一条的查询，
        其它行全显示「未授权」）——逐行查自己的 grants：未授权显示「未授权」，
        已授权显示工作区数、悬停看名字；授权/收回后面板查询失效，格子跟着刷 ---- */
const grantsByDs = useQueries({
  queries: computed(() =>
    rows.value.map(ds => ({
      queryKey: ["dataSourceGrants", ds.id],
      queryFn: () => dataSourceGrants(ds.id)
    }))
  ),
  combine: results => {
    // useQueries 对 computed 的 queries 数组推不出元素类型，按 queryFn 的返回形状收窄
    const rs = results as {
      isSuccess?: boolean;
      data?: { workspaces?: { name: string }[] };
    }[];
    const map = new Map<string, { ready: boolean; names: string[] }>();
    rows.value.forEach((ds, i) => {
      map.set(ds.id, {
        ready: !!rs[i]?.isSuccess,
        names: (rs[i]?.data?.workspaces ?? []).map(w => w.name)
      });
    });
    return map;
  }
});
/** 那一格的字：查询没回来先放省略号（不把「还没查到」说成「未授权」） */
function grantsCell(id: string): string {
  const g = grantsByDs.value.get(id);
  if (!g?.ready) return "…";
  return g.names.length > 0
    ? S.settings.datasources.grantsCount(g.names.length)
    : S.settings.datasources.grantsNoneShort;
}
</script>

<template>
  <div class="list-page">
    <!-- 表格卡（没有筛选条件，所以这一页没有搜索卡）。页头与「添加数据源」在
        datasources.vue 里，经 openCreate() 开这一层的登记弹窗 -->
    <div class="pagecont-bottom">
      <el-table v-loading="list.isLoading.value" :data="paged" row-key="id">
        <!-- 列宽按 1366 宽（表格可用 1062px）收：六列最小宽度合计 950，不出横向滚动条、
             「操作」列不被裁；更宽的屏上余量给名称与连接两列 -->
        <el-table-column
          :label="S.settings.datasources.name"
          min-width="200"
          show-overflow-tooltip
        >
          <template #default="{ row }">{{ row.name }}</template>
        </el-table-column>
        <el-table-column :label="S.settings.datasources.engine" width="110">
          <template #default="{ row }">
            <span class="text-sub text-ink-2">{{ row.engine }}</span>
          </template>
        </el-table-column>
        <el-table-column
          :label="S.settings.datasources.colConn"
          min-width="240"
          show-overflow-tooltip
        >
          <template #default="{ row }">
            <span class="font-mono text-sub text-ink-2">{{ row.summary }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="S.settings.datasources.grants" width="120">
          <template #default="{ row }">
            <!-- 表里那一格：授权给了谁（这一行自己的 grants 查询）。点它展开授权
                面板——**没授权要看得见**，那条源谁也挂不上，而这是它唯一说得
                出口的地方；已授权的悬停看工作区名字 -->
            <el-tooltip
              :disabled="(grantsByDs.get(row.id)?.names.length ?? 0) === 0"
              :content="grantsByDs.get(row.id)?.names.join('、')"
              placement="top"
            >
              <el-button link type="primary" @click="grantsFor = row">
                {{ grantsCell(row.id) }}
              </el-button>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column
          :label="S.settings.datasources.colStatus"
          align="center"
          width="110"
        >
          <template #default="{ row }">
            <span
              class="badge-soft"
              :class="
                row.last_test_ok === true
                  ? 'badge-soft-success'
                  : row.last_test_ok === false
                    ? 'badge-soft-danger'
                    : ''
              "
            >
              {{
                row.last_test_ok === true
                  ? S.settings.datasources.testOk
                  : row.last_test_ok === false
                    ? S.settings.datasources.testFail
                    : S.settings.datasources.neverTested
              }}
            </span>
          </template>
        </el-table-column>
        <el-table-column :label="S.ui.actions" align="center" width="170">
          <template #default="{ row }">
            <el-button
              link
              type="primary"
              :disabled="test.isPending.value"
              @click="test.mutate(row.id)"
            >
              {{ S.settings.datasources.test }}
            </el-button>
            <el-button
              link
              type="danger"
              :disabled="remove.isPending.value"
              @click="remove.mutate(row.id)"
            >
              {{ S.settings.datasources.remove }}
            </el-button>
          </template>
        </el-table-column>
        <template #empty>{{ S.settings.datasources.empty }}</template>
      </el-table>
      <pagination
        v-show="rows.length > 0"
        :total="rows.length"
        v-model:page="page"
        v-model:limit="pageSize"
      />
    </div>

    <!-- 注册弹窗：试连在左边——它不是「完成」，是完成之前的那一步 -->
    <UDialog
      :open="creating"
      :close-label="S.ui.close"
      width="lg"
      @update:open="(o: boolean) => !o && (creating = false)"
    >
      <template #title>
        <span>{{ S.settings.datasources.newTitle }}</span>
      </template>
      <template #default>
        <!-- 可选字段的标签带「（可不填）」后缀，比别处的长：标签列放宽一档 -->
        <div class="form-labels-wide space-y-3">
          <div class="grid grid-cols-2 gap-3">
            <div class="form-row">
              <div class="text-body font-bold text-ink">
                {{ S.settings.datasources.name }}
              </div>
              <el-input v-model="dsName" class="w-full" />
            </div>
            <div class="form-row">
              <div class="text-body font-bold text-ink">
                {{ S.settings.datasources.engine }}
              </div>
              <el-select
                :model-value="engineId"
                class="w-full"
                @update:model-value="
                  (v: string) => {
                    engineId = v;
                    values = {};
                    resetResults();
                  }
                "
              >
                <el-option
                  v-for="s in specs"
                  :key="s.id"
                  :value="s.id"
                  :label="s.label"
                />
              </el-select>
            </div>
          </div>
          <div class="grid grid-cols-2 gap-3">
            <div
              v-for="f in spec.fields"
              :key="f.key"
              :class="f.key === 'conn' ? 'col-span-2' : ''"
              class="form-row"
            >
              <div class="text-body font-bold text-ink">
                {{
                  f.optional
                    ? `${f.label} ${S.settings.datasources.optional}`
                    : f.label
                }}
              </div>
              <el-input
                :model-value="values[f.key] ?? ''"
                :type="f.secret ? 'password' : 'text'"
                :show-password="f.secret"
                :autocomplete="f.secret ? 'new-password' : 'off'"
                :placeholder="f.placeholder"
                class="w-full"
                @update:model-value="(v: string) => setField(f.key, v)"
              />
            </div>
          </div>
          <!-- 拼出来的那条串给人看一眼——密码位打码。填错端口、库名多一个斜杠，
              在这里一眼就看得出来，不必等到试连 -->
          <p
            v-if="engineId !== 'raw' && filled"
            class="truncate font-mono text-aux text-ink-2"
            :title="maskedConn"
          >
            {{ maskedConn }}
          </p>
          <p
            v-if="probe"
            class="text-sub"
            :class="probe.ok ? 'text-success' : 'text-danger'"
          >
            {{
              probe.ok
                ? S.settings.datasources.testOk
                : (probe.error ?? S.settings.datasources.testFail)
            }}
          </p>
          <p v-if="probeErr" class="text-sub text-danger">{{ probeErr }}</p>
          <p v-if="createErr" class="text-sub text-danger">{{ createErr }}</p>
        </div>
      </template>
      <template #footer>
        <div class="foot-danger">
          <el-button
            :disabled="!filled || probing"
            @click="probeConn"
          >
            {{
              probing
                ? S.settings.datasources.testing
                : S.settings.datasources.testConn
            }}
          </el-button>
        </div>
        <el-button @click="creating = false">{{
          S.members.cancel
        }}</el-button>
        <el-button
          type="primary"
          :disabled="!ready || creatingBusy"
          @click="create"
        >
          {{ S.settings.datasources.add }}
        </el-button>
      </template>
    </UDialog>

    <!-- 授权弹窗：给谁用；收回连已挂上的一起卸（说卸了几个） -->
    <UDialog
      :open="!!grantsFor"
      :close-label="S.ui.close"
      width="md"
      @update:open="(o: boolean) => !o && (grantsFor = null)"
    >
      <template #title>
        <span>{{ grantsFor?.name ?? "" }}</span>
      </template>
      <template #description>
        <span>{{ S.settings.datasources.grantsHint }}</span>
      </template>
      <template #default>
        <div class="space-y-2">
          <div class="flex flex-wrap items-center gap-2">
            <span class="text-aux text-ink-2">{{
              S.settings.datasources.grants
            }}</span>
            <span v-if="granted.length === 0" class="text-aux text-ink-2">
              {{ S.settings.datasources.grantsNone }}
            </span>
            <span v-else class="tabular-nums text-aux text-ink-2">
              {{ S.settings.datasources.grantsCount(granted.length) }}
            </span>
          </div>
          <div v-if="granted.length > 0" class="flex flex-wrap gap-2">
            <span
              v-for="w in granted"
              :key="w.id"
              class="badge-soft badge-soft-info flex items-center gap-1"
            >
              {{ w.name }}
              <button
                type="button"
                class="text-ink-2 hover:text-ink"
                :disabled="revokeM.isPending.value"
                :aria-label="S.settings.datasources.grantRevoke"
                @click="revokeM.mutate(w.id)"
              >
                <Icon icon="lucide:x" width="10" height="10" />
              </button>
            </span>
          </div>
          <el-select
            v-if="grantable.length > 0"
            v-model="grantPick"
            filterable
            class="w-full"
            :placeholder="S.settings.datasources.grantAdd"
            @change="(v: string) => v && grant.mutate(v)"
          >
            <el-option
              v-for="w in grantable"
              :key="w.id"
              :value="w.id"
              :label="w.name"
            />
          </el-select>
          <p v-if="grantNotice" class="text-aux text-ink-2">
            {{ grantNotice }}
          </p>
        </div>
      </template>
      <template #footer>
        <el-button type="primary" @click="grantsFor = null">
          {{ S.ui.close }}
        </el-button>
      </template>
    </UDialog>
  </div>
</template>
