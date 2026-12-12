<!-- 单点登录管理（对照旧仓 pages/Sso.tsx 的 SsoAdmin）：三行配置只读 +
     身份表 + 解绑（打字前确认）。没有替人绑定的入口——那是一条冒充别人登录的路。
     解绑前先看 oidcStatus：没配的部署上整节是一句「未启用」。
     reskin-b4 模板层重造（script 零动）：三行只读配置入卡（与表格卡同款卡语言），
     身份表与解绑接线原样。
     2026-12-12 列表骨架对齐示例系统（与若依原生列表页同款）：表格卡
     （.pagecont-bottom：el-table + 分页条），原先是手写 table；说明句升页头副题（sso.vue）。 -->
<script setup lang="ts">
import { ref, computed } from "vue";
import { useQuery, useMutation, useQueryClient } from "@tanstack/vue-query";
import { oidcStatus } from "@/api/knowledge/auth";
import { oidcIdentities, oidcUnlink } from "@/api/knowledge/admin";
import type { OidcIdentity } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { toast } from "@/domain/toast";
import { DangerConfirm } from "@/components/knowledge/dialog";

const queryClient = useQueryClient();
const status = useQuery({ queryKey: ["oidc-status"], queryFn: oidcStatus });
const identities = useQuery({
  queryKey: ["oidc-identities"],
  queryFn: oidcIdentities,
  enabled: computed(() => !!status.data.value?.enabled)
});
const confirming = ref<{ userId: string; email: string } | null>(null);
const unlink = useMutation({
  mutationFn: (userId: string) => oidcUnlink(userId),
  onSuccess: () => {
    confirming.value = null;
    queryClient.invalidateQueries({ queryKey: ["oidc-identities"] });
    toast.success(S.toast.saved);
  },
  onError: (e: Error) => toast.error(e.message)
});

const rows = computed<OidcIdentity[]>(() => identities.data.value?.identities ?? []);
/* 分页条是列表页骨架自带的那一条：名单在客户端，按页切片 */
const page = ref(1);
const pageSize = ref(10);
const paged = computed(() =>
  rows.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value)
);
</script>

<template>
  <div class="list-page gap-4">
    <div
      v-if="status.data.value && !status.data.value.enabled"
      class="rounded-card border border-line bg-card p-8 text-center text-body text-ink-2"
    >
      {{ S.settings.sso.disabled }}
    </div>

    <template v-else>
      <!-- 三行信息展示，只读——issuer/client_id/redirect_uri 由环境变量定
           （reskin-b4：入卡，与下面的表格卡同一副卡语言） -->
      <div
        v-if="identities.data.value"
        class="rounded-card border border-line bg-card px-5 py-4"
      >
        <div
          class="grid grid-cols-[max-content_1fr] gap-x-6 gap-y-1 text-aux text-ink-2"
        >
          <span>{{ S.settings.sso.issuer }}</span>
          <span class="truncate font-mono" :title="identities.data.value.issuer">
            {{ identities.data.value.issuer }}
          </span>
          <span>{{ S.settings.sso.clientId }}</span>
          <span class="truncate font-mono" :title="identities.data.value.client_id">
            {{ identities.data.value.client_id }}
          </span>
          <span>{{ S.settings.sso.redirectUri }}</span>
          <span class="truncate font-mono" :title="identities.data.value.redirect_uri">
            {{ identities.data.value.redirect_uri }}
          </span>
        </div>
      </div>

      <!-- 表格卡（没有筛选条件，所以没有搜索卡）：谁的账号绑到了哪个身份 -->
      <div class="pagecont-bottom">
        <el-table
          v-loading="identities.isLoading.value"
          :data="paged"
          row-key="user_id"
        >
          <el-table-column
            :label="S.settings.sso.colUser"
            min-width="280"
            show-overflow-tooltip
          >
            <template #default="{ row }">{{ row.email }}</template>
          </el-table-column>
          <el-table-column
            :label="S.settings.sso.colSubject"
            min-width="320"
            show-overflow-tooltip
          >
            <template #default="{ row }">
              <span class="font-mono text-sub text-ink-2">{{ row.subject }}</span>
            </template>
          </el-table-column>
          <el-table-column :label="S.ui.actions" align="center" width="140">
            <template #default="{ row }">
              <el-button
                link
                type="danger"
                @click="confirming = { userId: row.user_id, email: row.email }"
              >
                {{ S.settings.sso.unlink }}
              </el-button>
            </template>
          </el-table-column>
          <template #empty>{{ S.settings.sso.empty }}</template>
        </el-table>
        <pagination
          v-show="rows.length > 0"
          :total="rows.length"
          v-model:page="page"
          v-model:limit="pageSize"
        />
      </div>
    </template>

    <DangerConfirm
      v-if="confirming"
      :title="S.settings.sso.unlinkTitle(confirming.email)"
      :hint="S.settings.sso.unlinkHint"
      :confirm-label="S.settings.sso.unlink"
      :cancel-label="S.members.cancel"
      :busy="unlink.isPending.value"
      @confirm="unlink.mutate(confirming!.userId)"
      @cancel="confirming = null"
    />
  </div>
</template>
