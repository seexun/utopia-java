/* 同步历史面板（对照旧仓 Library.tsx 的 RunsPanel 读面）。 */
import { computed, defineComponent } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { sourceRuns } from "@/api/knowledge/sources";
import { localDateTime } from "@/domain/ui";
import { S } from "@/i18n";

export const RunsPanel = defineComponent({
  name: "RunsPanel",
  props: {
    kbId: { type: String, required: true },
    sourceId: { type: String, required: true }
  },
  setup(props) {
    const runs = useQuery({
      queryKey: computed(() => ["sourceRuns", props.kbId, props.sourceId]),
      queryFn: () => sourceRuns(props.kbId, props.sourceId),
      // 旧仓这条查询没有 staleTime（每次挂面板都重取）：全局默认的 15 秒会让
      // 刚结束的同步在重新打开面板时还显示成 running
      staleTime: 0
    });
    return () => {
      const list = runs.data.value?.runs ?? [];
      return (
        <div class="rounded-card border border-line bg-card">
          {runs.isLoading.value ? (
            <div class="py-20 text-center text-body text-ink-2">
              {S.nav.loading}
            </div>
          ) : list.length === 0 ? (
            <div class="py-20 text-center text-body text-ink-2">
              {S.library.noRuns}
            </div>
          ) : (
            <div class="px-4 py-2">
              {list.map(r => (
                <div
                  key={r.id}
                  class="flex items-center gap-3 border-b border-line py-2 text-sub last:border-0"
                >
                  <span
                    class={
                      "h-1.5 w-1.5 shrink-0 rounded-full" +
                      // running 补呼吸动画（对照旧仓 RunsPanel 的
                      // "bg-warning animate-pulse"）：同步还在跑，点该动
                      (r.status === "running" ? " animate-pulse" : "")
                    }
                    style={{
                      background:
                        r.status === "ok"
                          ? "var(--color-success)"
                          : r.status === "failed"
                            ? "var(--color-danger)"
                            : "var(--color-warning)"
                    }}
                  />
                  <span class="shrink-0 whitespace-nowrap tabular-nums text-ink-2">
                    {/* 本地时区：与实体列表的更新时间同一个写法（原先直接截 UTC 原文，差着时区） */}
                    {localDateTime(r.started_at)}
                  </span>
                  <span class="shrink-0 whitespace-nowrap text-ink-2">
                    {/* 数据库来源（带逐表明细的）同步的是实体：列新增 / 更新 / 失效三笔。
                        它的文档计数装的也是实体数，不再按文档列一遍 */}
                    {r.detail === null && r.created_docs > 0 && S.library.runNew(r.created_docs)}
                    {r.detail === null &&
                      r.created_docs > 0 &&
                      r.updated_docs > 0 &&
                      " · "}
                    {r.detail === null && r.updated_docs > 0 && S.library.runUpdated(r.updated_docs)}
                    {r.created_entities > 0 && S.dbSource.createdN(r.created_entities)}
                    {r.created_entities > 0 &&
                      (r.updated_entities > 0 || r.removed_entities > 0) &&
                      " · "}
                    {r.updated_entities > 0 && S.dbSource.updatedN(r.updated_entities)}
                    {r.updated_entities > 0 && r.removed_entities > 0 && " · "}
                    {r.removed_entities > 0 && S.library.runRemoved(r.removed_entities)}
                    {r.status === "ok" &&
                      r.created_docs === 0 &&
                      r.updated_docs === 0 &&
                      r.created_entities === 0 &&
                      r.updated_entities === 0 &&
                      r.removed_entities === 0 && (
                        <span class="text-ink-2">{S.library.runNothing}</span>
                      )}
                  </span>
                  {r.error && (
                    <span class="min-w-0 truncate text-danger" title={r.error}>
                      {r.error}
                    </span>
                  )}
                </div>
              ))}
            </div>
          )}
        </div>
      );
    };
  }
});
