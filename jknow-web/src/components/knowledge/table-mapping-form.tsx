/* 映射表单：行是哪个类的实体、哪一列是名字、其余每一列落到哪个属性 / 关系，外加数据样例。
   「导入表格」（库设置 → 数据导入）与「数据库」来源的向导共用：同一套 testid（table-import-*），
   下拉里的选项也来自服务端同一份口径（TableImportService.targets）。
   纯展示：值从 props 进、改动经事件出，不发请求——请求与状态归各自的面板。 */
import { defineComponent, type PropType } from "vue";
import type { TableImportTarget } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { UChip } from "@/components/knowledge/kit";

/** 下拉里「不导」那一项的值（其余项是 `kind:key`） */
export const SKIP_TARGET = "-";

export const encodeTarget = (t: TableImportTarget | null | undefined) =>
  t ? `${t.kind}:${t.key}` : SKIP_TARGET;

export function decodeTarget(value: string): TableImportTarget | null {
  if (value === SKIP_TARGET || !value) return null;
  const at = value.indexOf(":");
  return {
    kind: value.slice(0, at) as TableImportTarget["kind"],
    key: value.slice(at + 1)
  };
}

export interface MappingOption {
  kind: "attribute" | "relation";
  key: string;
  label: string | null;
}

export const TableMappingForm = defineComponent({
  name: "UTableMappingForm",
  props: {
    header: { type: Array as PropType<string[]>, required: true },
    entityTypes: { type: Array as PropType<{ key: string; label: string }[]>, required: true },
    /** 选了实体类才有：这个类能映射的属性与关系。下拉在面板收起时也会渲染一帧，所以给空表不给断言 */
    targets: { type: Array as PropType<MappingOption[]>, default: () => [] },
    entityType: { type: String as PropType<string | null>, default: null },
    nameColumn: { type: String as PropType<string | null>, default: null },
    /** 每一列落到哪（表头 → 目标） */
    chosen: {
      type: Object as PropType<Record<string, TableImportTarget | null>>,
      required: true
    },
    /** 数据长什么样：每行一格格的文字，与 header 对齐 */
    sample: { type: Array as PropType<string[][]>, default: () => [] },
    disabled: { type: Boolean, default: false },
    /** 列名后面的小字（向导用它标出主键列）；没有就什么都不标 */
    columnNote: {
      type: Function as PropType<(column: string) => string | null>,
      default: null
    }
  },
  emits: ["entity-type", "name-column", "target"],
  setup(props, { emit, slots }) {
    return () => (
      <div class="space-y-4">
        {/* 哪张表 / 行是哪个类 / 哪一列是名字。表那一路各不相同（工作表、主键列），从 leading 槽进来 */}
        <div class="grid gap-3 sm:grid-cols-2">
          {slots.leading?.()}
          <div class="flex items-center gap-2 text-sub">
            <span class="shrink-0 whitespace-nowrap text-ink-2">{S.tableImport.entityType}</span>
            <el-select
              modelValue={props.entityType}
              size="small"
              class="w-full"
              filterable
              disabled={props.disabled}
              data-testid="table-import-entity-type"
              onChange={(v: string) => emit("entity-type", v)}
            >
              {props.entityTypes.map(t => (
                <el-option key={t.key} value={t.key} label={`${t.label} ${t.key}`} />
              ))}
            </el-select>
          </div>
          <div class="flex items-center gap-2 text-sub">
            <span class="shrink-0 whitespace-nowrap text-ink-2">{S.tableImport.nameColumn}</span>
            <el-select
              modelValue={props.nameColumn}
              size="small"
              class="w-full"
              filterable
              disabled={!props.entityType || props.disabled}
              data-testid="table-import-name-column"
              onChange={(v: string) => emit("name-column", v)}
            >
              {props.header.map(column => (
                <el-option key={column} value={column} label={column} />
              ))}
            </el-select>
          </div>
        </div>

        {/* 数据长什么样：表头 + 样例行；列多时横向滚动 */}
        <div
          class="overflow-x-auto rounded-card border border-line bg-card"
          data-testid="table-import-sample"
        >
          <table class="w-full text-sub">
            <thead>
              <tr class="text-left text-ink-2">
                {props.header.map(column => (
                  <th key={column} class="whitespace-nowrap px-4 py-2 font-mono font-normal">
                    {column}
                    {props.columnNote?.(column) && (
                      <span class="ml-1 font-sans">{props.columnNote(column)}</span>
                    )}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {props.sample.map((cells, r) => (
                <tr key={r} class="border-t border-line">
                  {props.header.map((column, i) => (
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

        {/* 其余每一列落到哪个属性 / 关系。列后面还能再挂一格（向导放关系的连法）：extra 槽 */}
        {props.entityType && (
          <div class="rounded-card border border-line bg-card" data-testid="table-import-columns">
            <table class="w-full text-sub">
              <thead>
                <tr class="text-left text-ink-2">
                  <th class="px-4 py-2 font-normal">{S.tableImport.column}</th>
                  <th class="py-2 pr-4 font-normal">{S.tableImport.target}</th>
                  {slots.extra && <th class="py-2 pr-4 font-normal" />}
                </tr>
              </thead>
              <tbody>
                {props.header.map(column => (
                  <tr key={column} class="border-t border-line">
                    <td class="max-w-40 truncate px-4 py-1.5 font-mono text-ink" title={column}>
                      {column}
                      {props.columnNote?.(column) && (
                        <span class="ml-1 font-sans text-ink-2">{props.columnNote(column)}</span>
                      )}
                    </td>
                    <td class="py-1.5 pr-4">
                      {column === props.nameColumn ? (
                        <UChip tone="info">{S.tableImport.nameColumn}</UChip>
                      ) : (
                        <el-select
                          modelValue={encodeTarget(props.chosen[column])}
                          size="small"
                          class="w-full"
                          disabled={props.disabled}
                          data-testid={`table-import-target-${column}`}
                          onChange={(v: string) => emit("target", column, decodeTarget(v))}
                        >
                          <el-option value={SKIP_TARGET} label={S.tableImport.skipColumn} />
                          <el-option-group label={S.tableImport.attributes}>
                            {props.targets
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
                            {props.targets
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
                    {slots.extra && <td class="py-1.5 pr-4">{slots.extra({ column })}</td>}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    );
  }
});
