/* 最短路径面板（图谱页的图算法之一）：选起点、选终点，列出最少跳数的路径。
   画布由页面切到路径视图（只画途经的节点与它们之间的边，路径上的边高亮）；
   这里只管两端的选择与结果的呈现。原系统没有这个功能。 */
import { computed, defineComponent, ref, watch, type PropType } from "vue";
import ArrowLeftRightIcon from "~icons/lucide/arrow-left-right";
import XIcon from "~icons/lucide/x";
import EraserIcon from "~icons/lucide/eraser";
import type { GraphNode, GraphPath } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { USegmented } from "@/components/knowledge/kit";

export const PathPanel = defineComponent({
  name: "PathPanel",
  props: {
    from: { type: Object as PropType<GraphNode | null>, default: null },
    to: { type: Object as PropType<GraphNode | null>, default: null },
    /** 最短路径（最多三条）。不通时为空 */
    paths: { type: Array as PropType<GraphPath[]>, default: () => [] },
    /** 事实 id → 边上的说法（已中文化） */
    labelOf: { type: Function as PropType<(factId: string) => string>, required: true },
    nameOf: { type: Function as PropType<(id: string) => string>, required: true },
    /** 两端都选了之后查询跑完了（无论通不通） */
    done: { type: Boolean, default: false },
    reachable: { type: Boolean, default: false },
    hops: { type: Number, default: 0 },
    truncated: { type: Boolean, default: false },
    pending: { type: Boolean, default: false },
    error: { type: String, default: null }
  },
  emits: ["pick", "clear-end", "swap", "clear", "close"],
  setup(props, { emit }) {
    /** 列出第几条路径的每一跳（画布上所有路径都高亮） */
    const which = ref(0);
    watch(
      () => props.paths,
      () => (which.value = 0)
    );
    const path = computed(() => props.paths[which.value] ?? null);

    const endRow = (key: "from" | "to", label: string, node: GraphNode | null) => (
      <button
        type="button"
        data-testid={`graph-path-${key}`}
        class="flex w-full items-center gap-2 rounded-ctl border border-line px-2.5 py-1.5 text-left hover:bg-fill"
        onClick={() => emit("pick", key)}
      >
        <span class="w-8 shrink-0 text-aux text-ink-2">{label}</span>
        {node ? (
          <>
            <span
              class="size-2 shrink-0 rounded-full"
              style={{ background: node.color }}
            />
            <span class="min-w-0 flex-1 truncate text-sub text-ink">
              {node.name}
            </span>
          </>
        ) : (
          <span class="text-sub text-ink-3">{S.graph.pathPick}</span>
        )}
      </button>
    );

    return () => (
      <div
        data-testid="graph-path-panel"
        class="absolute left-3 top-3 z-10 flex max-h-[calc(100%-150px)] w-[300px] flex-col overflow-hidden rounded-card border border-line bg-card shadow-pop"
      >
        <div class="flex items-center justify-between border-b border-line px-3.5 py-2">
          <span class="text-body font-bold text-ink">{S.graph.pathTool}</span>
          <div class="flex items-center gap-1">
            <button
              type="button"
              class="rounded-ctl p-1 text-ink-2 hover:bg-fill hover:text-ink disabled:opacity-40"
              title={S.graph.pathSwap}
              disabled={!props.from || !props.to}
              onClick={() => emit("swap")}
            >
              <ArrowLeftRightIcon width="14" height="14" />
            </button>
            <button
              type="button"
              class="rounded-ctl p-1 text-ink-2 hover:bg-fill hover:text-ink disabled:opacity-40"
              title={S.graph.pathClear}
              disabled={!props.from && !props.to}
              onClick={() => emit("clear")}
            >
              <EraserIcon width="14" height="14" />
            </button>
            <button
              type="button"
              class="rounded-ctl p-1 text-ink-2 hover:bg-fill hover:text-ink"
              title={S.graph.close}
              data-testid="graph-path-close"
              onClick={() => emit("close")}
            >
              <XIcon width="14" height="14" />
            </button>
          </div>
        </div>
        <div class="min-h-0 flex-1 space-y-2 overflow-y-auto px-3.5 py-3">
          {endRow("from", S.graph.pathStart, props.from)}
          {endRow("to", S.graph.pathEnd, props.to)}
          {props.pending && (
            <span class="block text-sub text-ink-2">{S.graph.pathLoading}</span>
          )}
          {props.error && (
            <p class="text-sub text-danger" data-testid="graph-path-error">
              {props.error}
            </p>
          )}
          {props.done && !props.pending && !props.error && !props.reachable && (
            <p class="text-sub text-ink-2" data-testid="graph-path-unreachable">
              {S.graph.pathUnreachable}
            </p>
          )}
          {props.reachable && path.value && (
            <div data-testid="graph-path-result">
              <div class="flex items-center gap-2 text-sub text-ink">
                <span class="font-semibold text-ink">
                  {S.graph.pathHops(props.hops)}
                </span>
                <span class="text-ink-2">{S.graph.pathsN(props.paths.length)}</span>
                {props.truncated && (
                  <span class="text-aux text-ink-3">{S.graph.pathTruncated}</span>
                )}
              </div>
              {props.paths.length > 1 && (
                <USegmented
                  class="mt-2"
                  size="sm"
                  value={String(which.value)}
                  options={props.paths.map((_, i) => ({
                    value: String(i),
                    label: String(i + 1)
                  }))}
                  onChange={(v: string) => (which.value = Number(v))}
                />
              )}
              <div class="mt-2 space-y-1" data-testid="graph-path-steps">
                {path.value.steps.map(step => {
                  const labels = step.facts.map(f => props.labelOf(f));
                  return (
                    <div
                      key={`${step.from}-${step.to}`}
                      data-row
                      class="flex items-center gap-1.5 text-sub"
                      title={
                        labels.length > 1
                          ? S.graph.pathFacts(labels.length)
                          : undefined
                      }
                    >
                      <span class="min-w-0 shrink-0 max-w-[38%] truncate text-ink">
                        {props.nameOf(step.from)}
                      </span>
                      <span class="min-w-0 flex-1 truncate text-aux text-ink-2">
                        —{labels[0]}
                        {labels.length > 1 ? ` +${labels.length - 1}` : ""}→
                      </span>
                      <span class="min-w-0 shrink-0 max-w-[38%] truncate text-ink">
                        {props.nameOf(step.to)}
                      </span>
                    </div>
                  );
                })}
              </div>
            </div>
          )}
        </div>
      </div>
    );
  }
});
