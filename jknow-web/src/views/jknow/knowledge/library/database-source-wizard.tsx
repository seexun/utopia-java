/* 数据库来源向导（V0127，原系统没有这个功能）：选数据源 → 勾表 → 逐表映射，建好立即同步一次。
   改映射走同一个向导（带 source 进来，从映射那一步起）：只提交映射，名字与同步计划在
   「来源设置」里改。映射与「导入表格」共用一张表单（table-mapping-form），多出三样：主键列
   （默认带出表的主键）、可选的筛选条件、关系列的连法（按名字，或按本来源另一张表的主键）。
   每张表配齐了就预演一次（服务端读最前面一页、按同步的规则算），账与有问题的格子亮在表单下面。 */
import { computed, defineComponent, ref, type PropType } from "vue";
import { useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import { createSource, updateSource } from "@/api/knowledge/sources";
import {
  tableSourceOntology,
  tableSourceOptions,
  tableSourcePreview,
  tableSourceSchema
} from "@/api/knowledge/tableSources";
import type {
  SourceView,
  TableImportTarget,
  TableSourceColumn,
  TableSourceTable
} from "@/api/knowledge/types";
import type { TableSourceSibling } from "@/api/knowledge/tableSources";
import { UDialog } from "@/components/knowledge/dialog";
import { UChip } from "@/components/knowledge/kit";
import { TableMappingForm } from "@/components/knowledge/table-mapping-form";
import { SchedulePicker, type ScheduleValue } from "./schedule-picker";
import { S } from "@/i18n";

/** 注意用 div 而非 label：label 会把 :hover/click 转发给内部第一个可标记控件（source-modal 同款） */
const Field = defineComponent({
  name: "UDataBaseSourceField",
  props: { label: { type: String, required: true } },
  setup(props, { slots }) {
    return () => (
      <div class="mb-3">
        <div class="mb-1 text-aux font-medium text-ink-2">{props.label}</div>
        {slots.default?.()}
      </div>
    );
  }
});

/** 按主键连的关系列：目标表（本来源里另一张）与它的主键列 */
interface Link {
  by: "key";
  table: string;
  column: string;
}

/** 一张表配到哪了 */
interface Draft {
  key_columns: string[];
  entity_type: string | null;
  name_column: string | null;
  filter: string;
  /** 每一列落到哪（列名 → 属性 / 关系） */
  chosen: Record<string, TableImportTarget | null>;
  /** 关系列里按主键连的那些 */
  link: Record<string, Link | null>;
}

function draftOf(t: TableSourceTable): Draft {
  const chosen: Record<string, TableImportTarget | null> = {};
  const link: Record<string, Link | null> = {};
  for (const c of t.columns) {
    chosen[c.column] = { kind: c.target.kind, key: c.target.key };
    if (c.target.by === "key") {
      link[c.column] = { by: "key", table: c.target.table ?? "", column: c.target.column ?? "" };
    }
  }
  return {
    key_columns: [...t.key_columns],
    entity_type: t.entity_type,
    name_column: t.name_column,
    filter: t.filter ?? "",
    chosen,
    link
  };
}

/** 表名最后一段（schema.table → table），小写：拿它去对本体的类 */
function bareName(table: string): string {
  return table.slice(table.lastIndexOf(".") + 1).toLowerCase();
}

const valueText = (v: unknown): string => {
  if (v === null || v === undefined) return "";
  return typeof v === "object" ? JSON.stringify(v) : String(v);
};

export const DatabaseSourceWizard = defineComponent({
  name: "UDataBaseSourceWizard",
  props: {
    kbId: { type: String, required: true },
    /** 带上来就是改映射；不带是新建 */
    source: { type: Object as PropType<SourceView | null>, default: null },
    /** 关窗；新建成功时带上新来源的 id（父级选中它） */
    onDone: {
      type: Function as PropType<(createdId?: string) => void>,
      required: true
    }
  },
  setup(props) {
    const queryClient = useQueryClient();
    const source = props.source ?? null;
    const editing = source !== null;
    /** 新建从数据源起；改映射从映射那一步起，还能退回去加减表 */
    const firstStep = editing ? 2 : 1;
    const step = ref<1 | 2 | 3>(editing ? 3 : 1);
    const name = ref(source?.name ?? "");
    const schedule = ref<ScheduleValue>({
      sync_interval_minutes: source?.sync_interval_minutes ?? null,
      sync_cron: source?.sync_cron ?? null
    });
    const dataSourceId = ref<string | null>(source?.config?.data_source_id ?? null);
    const tableSearch = ref("");
    const current = ref<string | null>(source?.config?.tables?.[0]?.table ?? null);
    const drafts = ref<Record<string, Draft>>(
      Object.fromEntries((source?.config?.tables ?? []).map(t => [t.table, draftOf(t)]))
    );

    const options = useQuery({
      queryKey: computed(() => ["tableSourceOptions", props.kbId]),
      queryFn: () => tableSourceOptions(props.kbId)
    });
    const ontology = useQuery({
      queryKey: computed(() => ["tableSourceOntology", props.kbId]),
      queryFn: () => tableSourceOntology(props.kbId)
    });
    const schema = useQuery({
      queryKey: computed(() => ["tableSourceSchema", props.kbId, dataSourceId.value]),
      queryFn: () => tableSourceSchema(props.kbId, dataSourceId.value!),
      enabled: computed(() => !!dataSourceId.value)
    });
    const currentDraft = computed(() =>
      current.value ? (drafts.value[current.value] ?? null) : null
    );
    /** 当前表选了的类能映射的属性与关系（表单下拉的选项） */
    const targets = useQuery({
      queryKey: computed(() => [
        "tableSourceOntology",
        props.kbId,
        "targets",
        currentDraft.value?.entity_type
      ]),
      queryFn: () => tableSourceOntology(props.kbId, currentDraft.value!.entity_type!),
      enabled: computed(() => !!currentDraft.value?.entity_type)
    });

    // ---- 表与列 ----

    const selected = computed(() => Object.keys(drafts.value));
    const filteredTables = computed(() => {
      const q = tableSearch.value.trim().toLowerCase();
      return (schema.data.value?.tables ?? []).filter(t => !q || t.table.toLowerCase().includes(q));
    });
    const columnsOf = (table: string) =>
      schema.data.value?.tables.find(t => t.table === table)?.columns ?? [];
    /** 表的主键列：只有 PostgreSQL、MySQL 读得出，别的引擎是空表，得自己选 */
    const primaryKeyOf = (table: string) =>
      columnsOf(table)
        .filter(c => c.primary_key)
        .map(c => c.name);
    /** 一张表在向导里选定的主键列（没勾或还没选是空表） */
    const keyColumnsOf = (table: string) => drafts.value[table]?.key_columns ?? [];

    function patch(table: string, change: Partial<Draft>) {
      drafts.value = { ...drafts.value, [table]: { ...drafts.value[table], ...change } };
    }

    function toggleTable(table: string, on: boolean) {
      if (!on) {
        const { [table]: _dropped, ...rest } = drafts.value;
        drafts.value = rest;
        if (current.value === table) current.value = Object.keys(rest)[0] ?? null;
        return;
      }
      const nameColumn = columnsOf(table).find(c => c.name.toLowerCase() === "name")?.name ?? null;
      // 类只认表名与类的 key 一模一样的（不做单复数那类猜测）
      const entityType =
        ontology.data.value?.entity_types.find(t => t.key === bareName(table))?.key ?? null;
      const draft: Draft = {
        key_columns: primaryKeyOf(table),
        entity_type: entityType,
        name_column: nameColumn,
        filter: "",
        chosen: {},
        link: {}
      };
      drafts.value = { ...drafts.value, [table]: draft };
      if (!current.value) current.value = table;
      if (entityType) autoMap(table, entityType);
    }

    /**
     * 这一列按主键连的话，外键指的那条线：外键指向本来源里另一张已勾选的表、且它在向导里选定的
     * 主键只有一列，就按那一列连；其余情况（没有外键、指向自己、那张表没勾或主键是多列）是 null。
     * 自动映射与手动选关系走同一条规矩——原先只有自动映射看外键，手动选一律「按名字」，
     * 外键列按名字连会把主键值（1001、1002…）当名字各建一个新实体。
     */
    function keyLinkToReferenced(table: string, column: string): Link | null {
      const referenced = columnsOf(table).find(c => c.name === column)?.references_table;
      if (!referenced || referenced === table) return null;
      const key = keyColumnsOf(referenced);
      return key.length === 1 ? { by: "key", table: referenced, column: key[0] } : null;
    }

    /** 选了类：列名与属性 / 关系的标签或 key 一模一样的自动对上（与导入表格同一条规矩）；
     *  外键指向本来源里另一张已勾选的表的关系列，默认按主键连 */
    async function autoMap(table: string, entityType: string) {
      const res = await tableSourceOntology(props.kbId, entityType);
      if (drafts.value[table]?.entity_type !== entityType) return;
      const chosen: Record<string, TableImportTarget | null> = {};
      const link: Record<string, Link | null> = {};
      for (const c of columnsOf(table)) {
        const hit = res.targets?.find(t => t.label === c.name || t.key === c.name);
        if (!hit) continue;
        chosen[c.name] = { kind: hit.kind, key: hit.key };
        const byKey = hit.kind === "relation" ? keyLinkToReferenced(table, c.name) : null;
        if (byKey) link[c.name] = byKey;
      }
      patch(table, { chosen, link });
    }

    function changeEntityType(table: string, entityType: string) {
      patch(table, { entity_type: entityType, chosen: {}, link: {} });
      autoMap(table, entityType);
    }

    function changeTarget(table: string, column: string, target: TableImportTarget | null) {
      const chosen = { ...drafts.value[table].chosen, [column]: target };
      const link = { ...drafts.value[table].link };
      // 选了关系：外键指向本来源里另一张表就按主键连（与自动映射同一条规矩），否则按名字
      link[column] =
        target?.kind === "relation" ? keyLinkToReferenced(table, column) : null;
      patch(table, { chosen, link });
    }

    /** 按主键能连的目标：本来源里别的、主键只有一列的表——以它在向导里选定的主键为准
     *  （读不出主键的引擎是自己选的，数据库里的主键不一定是它） */
    const keyTargets = computed(() => {
      const table = current.value;
      return selected.value.filter(n => n !== table && keyColumnsOf(n).length === 1);
    });

    /**
     * 按主键连接时默认指到哪张表：映射成关系的值域里那几个类的表。其中优先这一列外键指向的那张
     * （同一个类有好几张表时它最准）；值域里一张都对不上（或接口没给值域）才退到来源里的第一张。
     */
    function defaultKeyTarget(table: string, column: string) {
      const relation = drafts.value[table].chosen[column];
      const ranges =
        relation?.kind === "relation"
          ? (targets.data.value?.targets?.find(
              t => t.kind === "relation" && t.key === relation.key
            )?.ranges ?? [])
          : [];
      const inRange = keyTargets.value.filter(n =>
        ranges.includes(drafts.value[n].entity_type ?? "")
      );
      const referenced = keyLinkToReferenced(table, column)?.table;
      return inRange.find(n => n === referenced) ?? inRange[0] ?? keyTargets.value[0];
    }

    function changeLink(table: string, column: string, byKey: boolean, targetTable?: string) {
      if (!byKey) {
        patch(table, { link: { ...drafts.value[table].link, [column]: null } });
        return;
      }
      const target = targetTable ?? defaultKeyTarget(table, column);
      if (!target) return;
      patch(table, {
        link: { ...drafts.value[table].link, [column]: { by: "key", table: target, column: keyColumnsOf(target)[0] } }
      });
    }

    // ---- 映射成型、预演、提交 ----

    /** 这张表落库的那一份映射；还配不齐是 null */
    function tableConfig(table: string): TableSourceTable | null {
      const d = drafts.value[table];
      if (!d || d.key_columns.length === 0 || !d.entity_type || !d.name_column) return null;
      const columns: TableSourceColumn[] = [];
      for (const c of columnsOf(table)) {
        if (c.name === d.name_column) continue;
        const t = d.chosen[c.name];
        if (!t) continue;
        const link = t.kind === "relation" ? d.link[c.name] : null;
        columns.push(
          link
            ? { column: c.name, target: { kind: "relation", key: t.key, by: "key", table: link.table, column: link.column } }
            : { column: c.name, target: { kind: t.kind, key: t.key } }
        );
      }
      return columns.length > 0
        ? {
            table,
            key_columns: d.key_columns,
            entity_type: d.entity_type,
            name_column: d.name_column,
            ...(d.filter.trim() ? { filter: d.filter.trim() } : {}),
            columns
          }
        : null;
    }

    /** 配齐了：映射成型，按主键连的都指得到目标——目标表还在这个来源里，它在向导里选定的主键
     *  也还是关系指着的那一列（去掉目标表、改它的主键，这边就配不齐） */
    function isReady(table: string) {
      const config = tableConfig(table);
      if (!config) return false;
      return config.columns.every(c => {
        if (c.target.by !== "key") return true;
        const keys = keyColumnsOf(c.target.table!);
        return keys.length === 1 && keys[0] === c.target.column;
      });
    }
    const allReady = computed(() => selected.value.length > 0 && selected.value.every(isReady));

    const currentConfig = computed(() => (current.value ? tableConfig(current.value) : null));
    /** 预演要对着本来源里其余的表校验按主键连的关系：把勾了的每张表现在的样子一并带去 */
    function siblings(except: string): TableSourceSibling[] {
      return selected.value
        .filter(n => n !== except)
        .map(n => ({
          table: n,
          key_columns: drafts.value[n].key_columns,
          entity_type: drafts.value[n].entity_type,
          name_column: drafts.value[n].name_column
        }));
    }
    /** 预演：映射一变就重算 */
    const preview = useQuery({
      queryKey: computed(() => [
        "tableSourcePreview",
        props.kbId,
        source?.id ?? null,
        JSON.stringify(currentConfig.value)
      ]),
      queryFn: () =>
        tableSourcePreview(props.kbId, {
          data_source_id: dataSourceId.value!,
          ...(source ? { source_id: source.id } : {}),
          table: currentConfig.value!,
          tables: siblings(current.value!)
        }),
      enabled: computed(() => !!currentConfig.value && !!dataSourceId.value),
      retry: false
    });
    /** 映射还没配齐：只读最前面几行看样子 */
    const shape = useQuery({
      queryKey: computed(() => ["tableSourcePreview", "shape", props.kbId, current.value]),
      queryFn: () =>
        tableSourcePreview(props.kbId, {
          data_source_id: dataSourceId.value!,
          table: { table: current.value!, key_columns: [], entity_type: "", name_column: "", columns: [] }
        }),
      enabled: computed(() => !!current.value && !currentConfig.value && !!dataSourceId.value),
      retry: false
    });
    const sampleRows = computed(() => {
      const rows = preview.data.value?.sample ?? shape.data.value?.sample ?? [];
      const header = current.value ? columnsOf(current.value).map(c => c.name) : [];
      return rows.map(row => header.map(column => valueText(row[column])));
    });
    const message = (e: unknown): string => String((e as Error)?.message ?? "");
    /** 预演的错：配齐了走预演那条查询，没配齐走只读样例那条——哪条报了都亮在表单下面 */
    const previewError = computed(() => message(preview.error.value) || message(shape.error.value));
    const reasons = S.tableImport.reasons as Record<string, string>;

    const save = useMutation({
      mutationFn: () => {
        const config = {
          data_source_id: dataSourceId.value,
          tables: selected.value.map(tableConfig) as TableSourceTable[]
        };
        return source
          ? updateSource(props.kbId, source.id, { config })
          : createSource(props.kbId, {
              kind: "database",
              name: name.value.trim(),
              config,
              icon: null,
              ...schedule.value
            });
      },
      onSuccess: data => {
        queryClient.invalidateQueries({ queryKey: ["sources", props.kbId] });
        queryClient.invalidateQueries({ queryKey: ["docCount", props.kbId] });
        props.onDone(source ? undefined : data.source.id);
      }
    });

    function pickDataSource(id: string) {
      if (id === dataSourceId.value) return;
      const list = options.data.value?.datasources ?? [];
      // 名字还是空的、或还是上一个数据源的名（没自己改过）才跟着换
      const follows =
        name.value === "" || name.value === list.find(d => d.id === dataSourceId.value)?.name;
      dataSourceId.value = id;
      // 换了数据源，原先勾的表就不是它的了
      drafts.value = {};
      current.value = null;
      if (!editing && follows) {
        name.value = list.find(d => d.id === id)?.name ?? name.value;
      }
    }

    const canNext = computed(() => {
      if (step.value === 1) return !!dataSourceId.value && name.value.trim().length > 0;
      if (step.value === 2) return selected.value.length > 0;
      return true;
    });

    const stepLabels = [S.dbSource.stepDataSource, S.dbSource.stepTables, S.dbSource.stepMapping];
    /** 当前在做映射的那张表——勾表、点左侧换表都会改它，所以按渲染取，不能在 setup 里取一次 */
    const table = computed(() => current.value);

    const dataSourceSelect = (
      <Field label={S.dbSource.dataSource}>
        <el-select
          class="w-full"
          filterable
          modelValue={dataSourceId.value}
          data-testid="db-source-datasource"
          {...{
            "onUpdate:modelValue": (v: string) => pickDataSource(v)
          }}
        >
          {options.data.value?.datasources.map(d => (
            <el-option key={d.id} value={d.id} label={d.name}>
              <span class="flex items-center justify-between gap-3">
                <span class="truncate">{d.name}</span>
                <span class="shrink-0 text-aux text-ink-2">
                  {d.mounted ? d.engine : S.dbSource.notMounted}
                </span>
              </span>
            </el-option>
          ))}
        </el-select>
        {options.data.value?.datasources.length === 0 && (
          <p class="mt-1 text-sub text-ink-2">{S.dbSource.noDataSources}</p>
        )}
      </Field>
    );

    return () => (
      <UDialog
        open
        {...{ "onUpdate:open": (o: boolean) => !o && props.onDone() }}
        closeLabel={S.library.close}
        width="xl"
        // 映射那一步（左边清单、右边表单加预演）比常见的笔记本屏幕高：正文自己滚，底栏常驻
        scrollBody={true}
        v-slots={{
          title: () => (editing ? S.dbSource.mappingTitle : S.dbSource.wizardTitle),
          default: () => (
            <div>
              <div class="mb-4 flex items-center gap-2 text-sub">
                {stepLabels.map((label, i) => {
                  const n = (i + 1) as 1 | 2 | 3;
                  return (
                    <span key={n} class="flex items-center gap-2">
                      {i > 0 && <span class="text-ink-3">/</span>}
                      <button
                        type="button"
                        data-testid={`db-source-step-${n}`}
                        class={[
                          "rounded-ctl px-2 py-0.5",
                          step.value === n
                            ? "bg-fill font-medium text-ink"
                            : n >= firstStep
                              ? "text-ink-2 hover:bg-fill hover:text-ink"
                              : "cursor-default text-ink-3"
                        ]}
                        disabled={n < firstStep}
                        onClick={() => (step.value = n)}
                      >
                        {n}. {label}
                      </button>
                    </span>
                  );
                })}
              </div>

              {step.value === 1 && (
                <div>
                  {dataSourceSelect}
                  <Field label={S.library.sourceName}>
                    <el-input
                      class="w-full"
                      modelValue={name.value}
                      data-testid="db-source-name"
                      {...{ "onUpdate:modelValue": (v: string) => (name.value = v) }}
                    />
                  </Field>
                  <Field label={S.library.interval}>
                    <SchedulePicker onChange={(v: ScheduleValue) => (schedule.value = v)} />
                  </Field>
                </div>
              )}

              {step.value === 2 && (
                <div>
                  {editing && dataSourceSelect}
                  <div class="flex items-center gap-2">
                    <el-input
                      class="w-64"
                      clearable
                      modelValue={tableSearch.value}
                      placeholder={S.dbSource.searchTables}
                      data-testid="db-source-table-search"
                      {...{ "onUpdate:modelValue": (v: string) => (tableSearch.value = v ?? "") }}
                    />
                    <span class="text-sub text-ink-2">
                      {S.dbSource.selectedN(selected.value.length)}
                    </span>
                    <el-button
                      class="ml-auto"
                      loading={schema.isFetching.value}
                      disabled={!dataSourceId.value}
                      onClick={() => schema.refetch()}
                    >
                      {S.dbSource.refreshSchema}
                    </el-button>
                  </div>
                  <div
                    class="mt-3 max-h-[46vh] overflow-y-auto rounded-card border border-line bg-card"
                    data-testid="db-source-tables"
                  >
                    {schema.isLoading.value ? (
                      <div class="py-16 text-center text-body text-ink-2">{S.nav.loading}</div>
                    ) : schema.isError.value ? (
                      // 表结构读不出来（连不上、没权限）：说原因，不说「没有匹配的表」
                      <div
                        class="px-4 py-16 text-center text-body text-danger"
                        data-testid="db-source-schema-error"
                      >
                        {message(schema.error.value)}
                      </div>
                    ) : filteredTables.value.length === 0 ? (
                      <div class="py-16 text-center text-body text-ink-2">{S.dbSource.noTables}</div>
                    ) : (
                      filteredTables.value.map(t => (
                        <div
                          key={t.table}
                          class="flex items-center gap-3 border-b border-line px-4 py-2 text-sub last:border-0 hover:bg-fill"
                          data-testid={`db-source-table-${t.table}`}
                        >
                          <el-checkbox
                            modelValue={t.table in drafts.value}
                            onChange={(v: boolean) => toggleTable(t.table, v)}
                          />
                          <span class="min-w-0 max-w-[62%] shrink-0 truncate font-mono text-ink">
                            {t.table}
                          </span>
                          {/* 建表时写的注释（PostgreSQL、MySQL 读得出）：认表靠它 */}
                          {t.comment && (
                            <span class="min-w-0 truncate text-ink-2" data-testid="db-source-table-comment">
                              {t.comment}
                            </span>
                          )}
                          <span class="ml-auto shrink-0 text-ink-2">
                            {S.dbSource.columnsN(t.columns.length)}
                          </span>
                        </div>
                      ))
                    )}
                  </div>
                </div>
              )}

              {step.value === 3 && (
                <div class="flex gap-4">
                  <aside
                    class="max-h-[60vh] w-56 shrink-0 overflow-y-auto rounded-card border border-line bg-card"
                    data-testid="db-source-selected"
                  >
                    {selected.value.map(n => {
                      const ready = isReady(n);
                      return (
                        <button
                          key={n}
                          type="button"
                          data-testid={`db-source-pick-${n}`}
                          class={[
                            "flex w-full items-center gap-2 border-b border-line px-3 py-2 text-left text-sub last:border-0 hover:bg-fill",
                            n === table.value && "bg-fill"
                          ]}
                          onClick={() => (current.value = n)}
                        >
                          <span class="min-w-0 flex-1 truncate font-mono text-ink">{n}</span>
                          <UChip tone={ready ? "success" : "warn"}>
                            {ready ? S.dbSource.complete : S.dbSource.incomplete}
                          </UChip>
                        </button>
                      );
                    })}
                  </aside>
                  <div class="min-w-0 flex-1">
                    {table.value && currentDraft.value ? (
                      <div>
                        <TableMappingForm
                          key={table.value}
                          header={columnsOf(table.value).map(c => c.name)}
                          entityTypes={ontology.data.value?.entity_types ?? []}
                          targets={targets.data.value?.targets ?? []}
                          entityType={currentDraft.value.entity_type}
                          nameColumn={currentDraft.value.name_column}
                          chosen={currentDraft.value.chosen}
                          sample={sampleRows.value}
                          columnNote={column =>
                            currentDraft.value!.key_columns.includes(column)
                              ? `· ${S.dbSource.key}`
                              : null
                          }
                          onEntityType={(entityType: string) => changeEntityType(table.value!, entityType)}
                          onNameColumn={(column: string) => patch(table.value!, { name_column: column })}
                          onTarget={(column: string, target: TableImportTarget | null) =>
                            changeTarget(table.value!, column, target)
                          }
                          v-slots={{
                            leading: () => (
                              <>
                                <div class="flex items-center gap-2 text-sub">
                                  <span class="shrink-0 whitespace-nowrap text-ink-2">
                                    {S.dbSource.keyColumns}
                                  </span>
                                  <el-select
                                    multiple
                                    size="small"
                                    class="w-full"
                                    modelValue={currentDraft.value!.key_columns}
                                    data-testid="db-source-key-columns"
                                    onChange={(v: string[]) => patch(table.value!, { key_columns: v })}
                                  >
                                    {columnsOf(table.value!).map(c => (
                                      <el-option key={c.name} value={c.name} label={c.name} />
                                    ))}
                                  </el-select>
                                </div>
                                <div class="flex items-center gap-2 text-sub">
                                  <span class="shrink-0 whitespace-nowrap text-ink-2">
                                    {S.dbSource.filter}
                                  </span>
                                  <el-input
                                    size="small"
                                    class="w-full font-mono"
                                    modelValue={currentDraft.value!.filter}
                                    placeholder={S.dbSource.filterPlaceholder}
                                    data-testid="db-source-filter"
                                    {...{
                                      "onUpdate:modelValue": (v: string) =>
                                        patch(table.value!, { filter: v })
                                    }}
                                  />
                                </div>
                              </>
                            ),
                            extra: ({ column }: { column: string }) => {
                              const d = currentDraft.value!;
                              const target = d.chosen[column];
                              if (!target || target.kind !== "relation" || column === d.name_column)
                                return null;
                              const link = d.link[column];
                              return (
                                <div class="flex flex-wrap items-center gap-2">
                                  <el-select
                                    size="small"
                                    class="w-28"
                                    modelValue={link ? "key" : "name"}
                                    data-testid={`db-source-link-${column}`}
                                    onChange={(v: string) =>
                                      changeLink(table.value!, column, v === "key")
                                    }
                                  >
                                    <el-option value="name" label={S.dbSource.linkByName} />
                                    <el-option
                                      value="key"
                                      label={S.dbSource.linkByKey}
                                      disabled={keyTargets.value.length === 0}
                                    />
                                  </el-select>
                                  {link && (
                                    <>
                                      <el-select
                                        size="small"
                                        class="w-44"
                                        modelValue={link.table}
                                        data-testid={`db-source-link-table-${column}`}
                                        onChange={(v: string) =>
                                          changeLink(table.value!, column, true, v)
                                        }
                                      >
                                        {keyTargets.value.map(n => (
                                          <el-option key={n} value={n} label={n} />
                                        ))}
                                      </el-select>
                                      <span class="text-ink-2">{link.column}</span>
                                    </>
                                  )}
                                </div>
                              );
                            }
                          }}
                        />

                        {/* 预演读不出来（主键重复、筛选条件写错、类对不上）就在表单下面说；
                            账与有问题的格子 */}
                        {previewError.value && (
                          <p class="mt-3 text-sub text-danger" data-testid="db-source-preview-error">
                            {previewError.value}
                          </p>
                        )}
                        {preview.data.value?.counts && (
                          <div
                            class="mt-3 rounded-card border border-line bg-card px-4 py-3"
                            data-testid="db-source-preview"
                          >
                            <div class="flex flex-wrap items-baseline gap-x-4 gap-y-1 text-sub">
                              <UChip tone="success">
                                {S.dbSource.createdN(preview.data.value.counts.created)}
                              </UChip>
                              {preview.data.value.counts.updated > 0 && (
                                <UChip tone="info">
                                  {S.dbSource.updatedN(preview.data.value.counts.updated)}
                                </UChip>
                              )}
                              {preview.data.value.counts.relations > 0 && (
                                <span class="text-ink-2">
                                  {S.tableImport.relationsN(preview.data.value.counts.relations)}
                                </span>
                              )}
                              {preview.data.value.counts.objects_created > 0 && (
                                <UChip tone="success">
                                  {S.tableImport.objectsN(preview.data.value.counts.objects_created)}
                                </UChip>
                              )}
                              {preview.data.value.truncated && (
                                <span class="text-ink-2">{S.dbSource.sampleTruncated}</span>
                              )}
                            </div>
                            {preview.data.value.problems.length > 0 && (
                              <ul class="mt-2 space-y-1 text-aux text-ink-2">
                                {preview.data.value.problems.map((p, i) => (
                                  <li key={i} data-testid="db-source-problem">
                                    {S.tableImport.cell(p.column, reasons[p.reason] ?? p.reason, p.row)}
                                  </li>
                                ))}
                                {preview.data.value.problems_truncated && (
                                  <li>{S.dbSource.problemsTruncated}</li>
                                )}
                              </ul>
                            )}
                          </div>
                        )}
                      </div>
                    ) : (
                      <p class="py-16 text-center text-body text-ink-2">{S.dbSource.incomplete}</p>
                    )}
                  </div>
                </div>
              )}

              {save.isError.value && (
                <p class="mb-2 text-sub text-danger">{message(save.error.value)}</p>
              )}
            </div>
          ),
          footer: () => (
            <>
              <el-button onClick={() => props.onDone()}>{S.library.cancel}</el-button>
              {step.value > firstStep && (
                <el-button data-testid="db-source-prev" onClick={() => (step.value = (step.value - 1) as 1 | 2)}>
                  {S.dbSource.prev}
                </el-button>
              )}
              {step.value < 3 ? (
                <el-button
                  type="primary"
                  disabled={!canNext.value}
                  data-testid="db-source-next"
                  onClick={() => (step.value = (step.value + 1) as 2 | 3)}
                >
                  {S.dbSource.next}
                </el-button>
              ) : (
                <el-button
                  type="primary"
                  disabled={!allReady.value || save.isPending.value}
                  loading={save.isPending.value}
                  data-testid="db-source-submit"
                  onClick={() => save.mutate()}
                >
                  {editing ? S.dbSource.save : S.dbSource.create}
                </el-button>
              )}
            </>
          )
        }}
      />
    );
  }
});
