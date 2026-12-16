/* 中心度面板（图谱页的图算法之一）：度 / PageRank / 介数三档排行，点一行定位到那个实体。
   介数是 O(节点数 × 边数)：全图算不动时后端拒绝并要求范围，这里给出「围绕选中实体」的选项。
   原系统没有这个功能。 */
import { computed, defineComponent, type PropType } from "vue";
import XIcon from "~icons/lucide/x";
import type { Centrality, CentralityKind, CentralityRow } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { USegmented } from "@/components/knowledge/kit";

/** 度是整数；两种比值保留四位小数，再小的用科学计数——否则一排 0.0000（零就是 0） */
function scoreText(kind: CentralityKind, score: number): string {
  if (kind === "degree") return String(score);
  if (score === 0) return "0";
  return score < 0.0001 ? score.toExponential(1) : score.toFixed(4);
}

export const CentralityPanel = defineComponent({
  name: "CentralityPanel",
  props: {
    kind: { type: String as PropType<CentralityKind>, required: true },
    /** graph 算全图；focus 围绕选中的实体算（只有介数会用到） */
    scope: { type: String as PropType<"graph" | "focus">, required: true },
    hops: { type: Number, default: 3 },
    hasSelection: { type: Boolean, default: false },
    data: { type: Object as PropType<Centrality | null>, default: null },
    pending: { type: Boolean, default: false },
    error: { type: String, default: null }
  },
  emits: ["close", "change-kind", "change-scope", "pick"],
  setup(props, { emit }) {
    const rows = computed(() => props.data?.rows ?? []);
    const kindOptions = (
      ["degree", "pagerank", "betweenness"] as CentralityKind[]
    ).map(k => ({ value: k, label: S.graph.centralityKind[k] }));
    const rowName = (row: CentralityRow) => row.node?.name ?? row.entity_id;

    return () => (
      <div
        data-testid="graph-centrality-panel"
        class="absolute left-3 top-3 z-10 flex max-h-[calc(100%-150px)] w-[320px] flex-col overflow-hidden rounded-card border border-line bg-card shadow-pop"
      >
        <div class="flex items-center justify-between border-b border-line px-3.5 py-2">
          <span class="text-body font-bold text-ink">{S.graph.centralityTool}</span>
          <button
            type="button"
            class="rounded-ctl p-1 text-ink-2 hover:bg-fill hover:text-ink"
            title={S.ui.close}
            data-testid="graph-centrality-close"
            onClick={() => emit("close")}
          >
            <XIcon width="14" height="14" />
          </button>
        </div>
        <div class="min-h-0 flex-1 space-y-2 px-3.5 py-3">
          <USegmented
            size="sm"
            fill
            value={props.kind}
            options={kindOptions}
            onChange={(v: string) => emit("change-kind", v)}
          />
          {props.kind === "betweenness" && (
            <div class="flex items-center gap-2">
              <span class="text-aux text-ink-2">{S.graph.centralityScope}</span>
              <USegmented
                size="sm"
                value={props.scope}
                options={[
                  { value: "graph", label: S.graph.scopeGraph },
                  { value: "focus", label: S.graph.scopeFocus }
                ]}
                onChange={(v: string) => emit("change-scope", v)}
              />
            </div>
          )}
          {props.pending && (
            <span class="block text-sub text-ink-2">{S.graph.computing}</span>
          )}
          {props.error && (
            <p class="text-sub text-danger" data-testid="graph-centrality-error">
              {props.error}
            </p>
          )}
          {props.data && props.data.scope === "subgraph" && (
            <p class="text-aux text-ink-2">
              {S.graph.scopeSubgraph(props.hops)} ·{" "}
              {S.graph.stats(props.data.nodes, props.data.edges, null)}
            </p>
          )}
          <div class="space-y-0.5" data-testid="graph-centrality-rows">
            {rows.value.map((row, i) => (
              <button
                key={row.entity_id}
                type="button"
                data-row
                class="flex w-full items-center gap-2 rounded-ctl px-2 py-1.5 text-left hover:bg-fill"
                onClick={() => emit("pick", row.entity_id)}
              >
                <span class="w-5 shrink-0 text-right tabular-nums text-aux text-ink-3">
                  {i + 1}
                </span>
                <span
                  class="size-2 shrink-0 rounded-full"
                  style={{ background: row.node?.color ?? "#94a3b8" }}
                />
                <span class="min-w-0 flex-1 truncate text-sub text-ink">
                  {rowName(row)}
                </span>
                <span class="shrink-0 text-aux text-ink-2">
                  {row.node?.type_label ?? S.graph.untyped}
                </span>
                <span class="w-16 shrink-0 text-right tabular-nums text-sub text-ink">
                  {scoreText(props.kind, row.score)}
                </span>
              </button>
            ))}
          </div>
        </div>
      </div>
    );
  }
});
