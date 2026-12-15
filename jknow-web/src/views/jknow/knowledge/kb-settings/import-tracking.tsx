/* 导入记录的进度：RDF 与表格两个对话框共用——盯着一条记录跑到收场，收场时作废读面的缓存、
   弹提示。记录表的状态色、跑完的那句话也在这里：两类导入只有「报什么数」不同。 */
import { computed, defineComponent, ref, watch, type PropType } from "vue";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { rdfImport } from "@/api/knowledge/imports";
import type { RdfImportStatus, RdfImportView } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { toast } from "@/domain/toast";
import { UChip, type ChipTone } from "@/components/knowledge/kit";

/** 记录表的状态芯片色 */
export function importStatusTone(status: RdfImportStatus): ChipTone {
  switch (status) {
    case "done":
      return "success";
    case "failed":
      return "danger";
    case "running":
      return "info";
    case "cleared":
      return "warn";
    default:
      return "neutral";
  }
}

/** 跑完的那条怎么报：RDF 报类与实体，表格只报实体与事实 */
export function importDoneText(row: RdfImportView): string {
  const v = row.summary ?? {};
  const e = v.entities;
  const entities = e ? e.entities_created + e.entities_updated : 0;
  const facts = e ? e.facts_new + e.facts_existing : 0;
  return row.kind === "table"
    ? S.tableImport.done(entities, facts)
    : S.rdfImport.done(v.classes_created ?? 0, v.classes_updated ?? 0, entities, facts);
}

/**
 * 盯着一条记录（{@code trackId}）跑到收场：跑完为止每 1.5 秒看一眼；收场那一下作废读面的
 * 缓存、通知外面（{@code onChanged}）、弹提示。
 */
export function useImportTracking(
  kbId: () => string,
  trackId: () => string | null,
  onChanged: () => void
) {
  const queryClient = useQueryClient();
  // 间隔写成函数——它拿得到上一次的结果，不必在查询自己的参数里引用这个查询
  const tracked = useQuery({
    queryKey: computed(() => ["import-record", kbId(), trackId()]),
    queryFn: () => rdfImport(kbId(), trackId() as string),
    enabled: computed(() => !!trackId()),
    refetchInterval: query => {
      const s = query.state.data?.status;
      return s === "done" || s === "failed" || s === "cleared" ? false : 1500;
    }
  });
  const percent = computed(() => {
    const r = tracked.data.value;
    if (!r || r.progress_total === 0) return 0;
    return Math.round((100 * r.progress_done) / r.progress_total);
  });
  /** 已经弹过收尾提示的那条：进度条收到它为止 */
  const announced = ref<string | null>(null);
  watch(tracked.data, row => {
    if (!row || announced.value === row.id) return;
    if (row.status !== "done" && row.status !== "failed") return;
    announced.value = row.id;
    // 导入改的是本体与图：读面的键全部作废（SSE 也会推，这里不等它）
    queryClient.invalidateQueries({ queryKey: ["rdf-imports", kbId()] });
    queryClient.invalidateQueries({ queryKey: ["ontology", kbId()] });
    queryClient.invalidateQueries({ queryKey: ["graph"] });
    onChanged();
    if (row.status === "failed") {
      toast.error(row.error ?? S.rdfImport.status.failed);
      return;
    }
    toast.success(importDoneText(row));
  });
  const running = computed(() => {
    const row = tracked.data.value;
    return !!row && announced.value !== row.id;
  });
  return { tracked, percent, running };
}

/** 进度卡：状态、文件名、进度条 */
export const ImportProgress = defineComponent({
  name: "ImportProgress",
  props: {
    row: { type: Object as PropType<RdfImportView>, required: true },
    percent: { type: Number, required: true }
  },
  setup(props) {
    return () => (
      <div class="mt-4 rounded-card border border-line bg-card px-4 py-3" data-testid="import-progress">
        <div class="flex items-center gap-3 text-sub">
          <UChip tone={importStatusTone(props.row.status)}>{S.rdfImport.status[props.row.status]}</UChip>
          <span class="truncate font-mono text-ink-2" title={props.row.filename}>
            {props.row.filename}
          </span>
          {/* 分母要等本体落完、实体开始落才有：那之前不写「0 / 0」 */}
          {props.row.progress_total > 0 && (
            <span class="ml-auto tabular-nums text-ink-2">
              {S.rdfImport.progress(props.row.progress_done, props.row.progress_total)}
            </span>
          )}
        </div>
        <el-progress class="mt-2" percentage={props.percent} />
      </div>
    );
  }
});
