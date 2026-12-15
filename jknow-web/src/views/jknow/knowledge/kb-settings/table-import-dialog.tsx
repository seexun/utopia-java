/* 导入表格（知识库设置「数据导入」节的第二个入口，与「导入 RDF」并排）：一张表按映射落成
   实体与事实，不碰本体。两步——选文件（多张工作表时选一张）看表头与前几行，选实体类与
   名称列；再给其余列各选一个属性 / 关系（或都不导），看着计划点导入。
   预览、导入、重新导入算的是同一份计划：映射记进导入记录，「重新导入」拿原文件 + 原映射
   重跑。规则在服务端（TableImportPlanner）；进度与收场提示同 RDF 导入（import-tracking）。 */
import { computed, defineComponent, ref, watch, type PropType } from "vue";
import { useQueryClient } from "@tanstack/vue-query";
import { applyTableImport, previewTableImport } from "@/api/knowledge/imports";
import type {
  TableImportMapping,
  TableImportPlan,
  TableImportPreview,
  TableImportTarget
} from "@/api/knowledge/types";
import { S } from "@/i18n";
import { UDialog } from "@/components/knowledge/dialog";
import { UChip } from "@/components/knowledge/kit";
import { ImportProgress, useImportTracking } from "./import-tracking";

const ACCEPT = ".csv,.tsv,.xlsx,.xls";

/** 下拉里「不导入」那一项的值（其余项是 `kind:key`） */
const SKIP = "-";

const encode = (t: TableImportTarget | null | undefined) => (t ? `${t.kind}:${t.key}` : SKIP);

function decode(value: string): TableImportTarget | null {
  if (value === SKIP || !value) return null;
  const at = value.indexOf(":");
  return { kind: value.slice(0, at) as TableImportTarget["kind"], key: value.slice(at + 1) };
}

/** 计划：多少行、建多少、沿用多少、连多少，哪些导不了（名单只列前几条） */
const PlanCard = defineComponent({
  name: "TableImportPlanCard",
  props: { plan: { type: Object as PropType<TableImportPlan>, required: true } },
  setup(props) {
    /** 导不了的那几类，各带自己的名单 */
    const reasons = computed(() => {
      const p = props.plan;
      const lists: Record<string, [string, string, number][]> = {
        value_mismatch: p.value_mismatches,
        object_ambiguous: p.object_ambiguous_cells,
        object_not_found: p.object_not_found_cells
      };
      return (Object.keys(p.skipped) as (keyof typeof S.tableImport.reasons)[]).map(key => ({
        key,
        n: p.skipped[key],
        word: S.tableImport.reasons[key],
        cells: lists[key] ?? []
      }));
    });
    return () => (
      <div class="grid gap-2" data-testid="table-import-plan">
        <div class="rounded-card border border-line bg-card px-4 py-3">
          <div class="flex flex-wrap items-baseline gap-x-4 gap-y-1 text-sub">
            <span class="font-medium text-ink">{S.tableImport.rowsN(props.plan.rows)}</span>
            <span class="font-medium text-ink">{S.rdfImport.entityCount}</span>
            <span class="tabular-nums text-ink-2">{props.plan.entities}</span>
            <UChip tone="success">{S.rdfImport.createdN(props.plan.entities_created)}</UChip>
            {props.plan.entities_matched > 0 && (
              <UChip tone="info">{S.tableImport.matchedN(props.plan.entities_matched)}</UChip>
            )}
            {props.plan.entity_ambiguous > 0 && (
              <UChip tone="warn">{S.tableImport.ambiguousN(props.plan.entity_ambiguous)}</UChip>
            )}
            {props.plan.objects_created > 0 && (
              <UChip tone="success">{S.tableImport.objectsN(props.plan.objects_created)}</UChip>
            )}
          </div>
        </div>
        <div class="rounded-card border border-line bg-card px-4 py-3">
          <div class="flex flex-wrap items-baseline gap-x-4 gap-y-1 text-sub">
            <span class="font-medium text-ink">{S.rdfImport.factCount}</span>
            <span class="tabular-nums text-ink-2">{props.plan.facts}</span>
            <span class="text-ink-2">
              {S.tableImport.attributesN(props.plan.attributes)} ·{" "}
              {S.tableImport.relationsN(props.plan.relations)}
            </span>
          </div>
          {reasons.value.length > 0 && (
            <ul class="mt-2 space-y-1 text-aux text-ink-2">
              {reasons.value.map(r => (
                <li key={r.key} data-testid={`table-import-reason-${r.key}`}>
                  {r.word} <span class="tabular-nums">×{r.n}</span>
                  {r.cells.length > 0 && (
                    <span class="font-mono">
                      ：{r.cells
                        .slice(0, 5)
                        .map(([column, cell, row]) => S.tableImport.cell(column, cell, row))
                        .join("；")}
                    </span>
                  )}
                </li>
              ))}
            </ul>
          )}
        </div>
      </div>
    );
  }
});

const TableImportPanel = defineComponent({
  name: "TableImportPanel",
  props: {
    kbId: { type: String, required: true },
    trackId: { type: String, default: null }
  },
  emits: ["track", "changed"],
  setup(props, { emit }) {
    const queryClient = useQueryClient();
    const file = ref<File | null>(null);
    const pick = ref<HTMLInputElement | null>(null);
    const previewing = ref(false);
    const applying = ref(false);
    const error = ref<string | null>(null);
    /** 最近一次预览：表的形状；选了实体类带能映射的列，定了名称列带计划 */
    const shape = ref<TableImportPreview | null>(null);
    const sheet = ref<string | null>(null);
    const entityType = ref<string | null>(null);
    const nameColumn = ref<string | null>(null);
    /** 每一列落到哪（表头 → 目标）。换实体类、换工作表时清掉重来 */
    const chosen = ref<Record<string, TableImportTarget | null>>({});

    const header = computed(() => shape.value?.header ?? []);
    const plan = computed(() => shape.value?.plan ?? null);
    /** 能映射的属性与关系：选了实体类才有；下拉的选项在面板收起时也会渲染一帧，所以给空表不给断言 */
    const targets = computed(() => shape.value?.targets ?? []);
    /** 计划看过、且真有东西可导才点得动——服务端落库前把同一个文件再算一遍 */
    const canApply = computed(
      () =>
        !!file.value &&
        !!plan.value &&
        !previewing.value &&
        !applying.value &&
        (plan.value.facts > 0 || plan.value.entities_created > 0)
    );

    /** 发出去的映射：选了实体类才有；名称列没定就不带（那时服务端只回能映射的列） */
    function mapping(): TableImportMapping | null {
      if (!entityType.value) return null;
      return {
        entity_type: entityType.value,
        name_column: nameColumn.value,
        sheet: sheet.value,
        columns: header.value.map(column => ({ column, target: chosen.value[column] ?? null }))
      };
    }

    async function preview() {
      if (!file.value) return;
      previewing.value = true;
      error.value = null;
      try {
        const res = await previewTableImport(props.kbId, file.value, {
          sheet: sheet.value ?? undefined,
          mapping: mapping() ?? undefined
        });
        shape.value = res;
        sheet.value = res.sheet;
        if (res.targets && Object.keys(chosen.value).length === 0) {
          // 列名与属性 / 关系的标签或 key 一模一样就自动带出来；其余留给人选（只做精确匹配，不猜）
          const auto: Record<string, TableImportTarget | null> = {};
          for (const column of res.header) {
            const hit = res.targets.find(t => t.label === column || t.key === column);
            auto[column] = hit ? { kind: hit.kind, key: hit.key } : null;
          }
          chosen.value = auto;
        }
      } catch (e) {
        // 读不了的文件被清空：错处亮出来（与 RDF 导入同一个做法）
        file.value = null;
        shape.value = null;
        entityType.value = null;
        nameColumn.value = null;
        chosen.value = {};
        error.value = e instanceof Error ? e.message : String(e);
      }
      previewing.value = false;
    }

    function choose(f: File | undefined) {
      if (!f) return;
      file.value = f;
      shape.value = null;
      sheet.value = null;
      entityType.value = null;
      nameColumn.value = null;
      chosen.value = {};
      preview();
    }

    /** 换一张工作表：表头变了，名称列与各列的去向从头来 */
    function changeSheet(name: string) {
      sheet.value = name;
      nameColumn.value = null;
      chosen.value = {};
      preview();
    }

    /** 换实体类：能映射的属性 / 关系跟着变，各列的去向从头来 */
    function changeEntityType(key: string) {
      entityType.value = key;
      chosen.value = {};
      preview();
    }

    function changeNameColumn(column: string) {
      nameColumn.value = column;
      preview();
    }

    function changeTarget(column: string, value: string) {
      chosen.value = { ...chosen.value, [column]: decode(value) };
      preview();
    }

    async function apply() {
      const mappingToSend = mapping();
      if (!file.value || !mappingToSend) return;
      applying.value = true;
      try {
        const res = await applyTableImport(props.kbId, file.value, mappingToSend);
        file.value = null;
        shape.value = null;
        entityType.value = null;
        nameColumn.value = null;
        chosen.value = {};
        queryClient.invalidateQueries({ queryKey: ["rdf-imports", props.kbId] });
        emit("track", res.id);
      } catch (e) {
        error.value = e instanceof Error ? e.message : String(e);
      }
      applying.value = false;
    }

    const { tracked, percent, running } = useImportTracking(
      () => props.kbId,
      () => props.trackId,
      () => emit("changed")
    );

    return () => (
      <div>
        <input
          ref={pick}
          type="file"
          accept={ACCEPT}
          class="hidden"
          onChange={(e: Event) => {
            const el = e.target as HTMLInputElement;
            choose(el.files?.[0]);
            el.value = "";
          }}
        />
        <div class="flex items-center gap-2">
          <el-button
            disabled={previewing.value || applying.value}
            onClick={() => pick.value?.click()}
          >
            {file.value ? S.rdfImport.change : S.rdfImport.pick}
          </el-button>
          {file.value && (
            <span class="truncate text-sub text-ink-2">
              <span class="font-mono">{file.value.name}</span>
              <span class="text-ink-2"> · {S.rdfImport.size(file.value.size)}</span>
            </span>
          )}
          {previewing.value && (
            <span class="text-sub text-ink-2">{S.rdfImport.reading}</span>
          )}
        </div>
        {error.value && <p class="mt-2 text-body text-danger">{error.value}</p>}
        {/* 空态一行说清收的是哪几种表（导入对话框空态是全站「不加说明文字」约定的例外） */}
        {!file.value && <p class="mt-2 text-sub text-ink-2">{S.tableImport.formats}</p>}

        {shape.value && (
          <div class="mt-4 space-y-4">
            {/* 第一步：哪张工作表、行是哪个类、哪一列是名字 */}
            <div class="grid gap-3 sm:grid-cols-2">
              {shape.value.sheets.length > 1 && (
                <div class="flex items-center gap-2 text-sub">
                  <span class="shrink-0 whitespace-nowrap text-ink-2">{S.tableImport.sheet}</span>
                  <el-select
                    modelValue={sheet.value}
                    size="small"
                    class="w-full"
                    disabled={previewing.value || applying.value}
                    data-testid="table-import-sheet"
                    onChange={(v: string) => changeSheet(v)}
                  >
                    {shape.value.sheets.map(name => (
                      <el-option key={name} value={name} label={name} />
                    ))}
                  </el-select>
                </div>
              )}
              <div class="flex items-center gap-2 text-sub">
                <span class="shrink-0 whitespace-nowrap text-ink-2">{S.tableImport.entityType}</span>
                <el-select
                  modelValue={entityType.value}
                  size="small"
                  class="w-full"
                  filterable
                  disabled={previewing.value || applying.value}
                  data-testid="table-import-entity-type"
                  onChange={(v: string) => changeEntityType(v)}
                >
                  {shape.value.entity_types.map(t => (
                    <el-option key={t.key} value={t.key} label={`${t.label} ${t.key}`} />
                  ))}
                </el-select>
              </div>
              <div class="flex items-center gap-2 text-sub">
                <span class="shrink-0 whitespace-nowrap text-ink-2">{S.tableImport.nameColumn}</span>
                <el-select
                  modelValue={nameColumn.value}
                  size="small"
                  class="w-full"
                  filterable
                  disabled={!entityType.value || previewing.value || applying.value}
                  data-testid="table-import-name-column"
                  onChange={(v: string) => changeNameColumn(v)}
                >
                  {header.value.map(column => (
                    <el-option key={column} value={column} label={column} />
                  ))}
                </el-select>
              </div>
            </div>

            {/* 数据长什么样：表头 + 前 20 行（接口给多少显示多少）；列多时横向滚动 */}
            <div
              class="overflow-x-auto rounded-card border border-line bg-card"
              data-testid="table-import-sample"
            >
              <table class="w-full text-sub">
                <thead>
                  <tr class="text-left text-ink-2">
                    {header.value.map(column => (
                      <th key={column} class="whitespace-nowrap px-4 py-2 font-mono font-normal">
                        {column}
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {shape.value.sample_rows.map((cells, r) => (
                    <tr key={r} class="border-t border-line">
                      {header.value.map((column, i) => (
                        <td
                          key={column}
                          class="max-w-64 truncate whitespace-nowrap px-4 py-1.5"
                          title={cells[i]}
                        >
                          {cells[i]}
                        </td>
                      ))}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>

            {/* 第二步：其余每一列落到哪个属性 / 关系 */}
            {entityType.value && (
              <div class="rounded-card border border-line bg-card" data-testid="table-import-columns">
                <table class="w-full text-sub">
                  <thead>
                    <tr class="text-left text-ink-2">
                      <th class="px-4 py-2 font-normal">{S.tableImport.column}</th>
                      <th class="py-2 pr-4 font-normal">{S.tableImport.target}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {header.value.map(column => (
                      <tr key={column} class="border-t border-line">
                        <td class="max-w-40 truncate px-4 py-1.5 font-mono text-ink" title={column}>
                          {column}
                        </td>
                        <td class="py-1.5 pr-4">
                          {column === nameColumn.value ? (
                            <UChip tone="info">{S.tableImport.nameColumn}</UChip>
                          ) : (
                            <el-select
                              modelValue={encode(chosen.value[column])}
                              size="small"
                              class="w-full"
                              disabled={previewing.value || applying.value}
                              data-testid={`table-import-target-${column}`}
                              onChange={(v: string) => changeTarget(column, v)}
                            >
                              <el-option value={SKIP} label={S.tableImport.skipColumn} />
                              <el-option-group label={S.tableImport.attributes}>
                                {targets.value
                                  .filter(t => t.kind === "attribute")
                                  .map(t => (
                                    <el-option
                                      key={t.key}
                                      value={`attribute:${t.key}`}
                                      label={t.label ?? t.key}
                                    />
                                  ))}
                              </el-option-group>
                              <el-option-group label={S.tableImport.relations}>
                                {targets.value
                                  .filter(t => t.kind === "relation")
                                  .map(t => (
                                    <el-option
                                      key={t.key}
                                      value={`relation:${t.key}`}
                                      label={t.label ?? t.key}
                                    />
                                  ))}
                              </el-option-group>
                            </el-select>
                          )}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}

            {plan.value && <PlanCard plan={plan.value} />}

            <div class="flex items-center gap-2">
              <el-button
                type="primary"
                disabled={!canApply.value}
                loading={applying.value}
                onClick={apply}
              >
                {S.rdfImport.apply}
              </el-button>
              <el-button
                disabled={previewing.value || applying.value}
                onClick={() => {
                  file.value = null;
                  shape.value = null;
                  entityType.value = null;
                  nameColumn.value = null;
                  chosen.value = {};
                }}
              >
                {S.rdfImport.cancel}
              </el-button>
            </div>
          </div>
        )}

        {running.value && tracked.data.value && (
          <ImportProgress row={tracked.data.value} percent={percent.value} />
        )}
      </div>
    );
  }
});

/** 「导入表格」的对话框，只有导入流程。记录在设置页「数据导入」节的表格里；从那里点
 *  「重新导入」排出来的新任务由 trackId 带进来，打开就盯着它的进度。 */
export const TableImportDialog = defineComponent({
  name: "TableImportDialog",
  props: {
    kbId: { type: String, required: true },
    open: { type: Boolean, default: false },
    /** 打开时要盯的那条记录（「重新导入」排出来的）；全新导入不带 */
    trackId: { type: String, default: null }
  },
  emits: ["update:open", "changed"],
  setup(props, { emit }) {
    // 每次打开从外面给的那条盯起；自己刚排的（面板 onTrack）记在这里，关了再开不残留
    const tracked = ref<string | null>(null);
    watch(
      () => props.open,
      o => {
        if (o) tracked.value = props.trackId;
      },
      { immediate: true }
    );
    return () => (
      <UDialog
        open={props.open}
        {...{ "onUpdate:open": (o: boolean) => emit("update:open", o) }}
        width="lg"
        closeLabel={S.ui.close}
        v-slots={{
          title: () => <span>{S.tableImport.title}</span>,
          default: () => (
            <div class="max-h-[65vh] overflow-y-auto pr-1">
              <TableImportPanel
                kbId={props.kbId}
                trackId={tracked.value}
                onTrack={(id: string) => (tracked.value = id)}
                onChanged={() => emit("changed")}
              />
            </div>
          )
        }}
      />
    );
  }
});
