/* 数据库来源的右侧主区：这个来源同步进来的实体。选中一个数据库来源时顶替文档表，
   沿用同一副列表骨架（搜索卡 + 表格卡 + 分页条）。按名称搜、按类与按表筛；
   点名称去图谱里看它（文档查看页里事实行上的名字是同一个走法）。 */
import { computed, defineComponent, ref, type PropType } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { RouterLink } from "vue-router";
import Pagination from "@/components/Pagination/index.vue";
import { tableSourceEntities, tableSourceOntology } from "@/api/knowledge/tableSources";
import type { TableSourceEntity } from "@/api/knowledge/tableSources";
import type { SourceView } from "@/api/knowledge/types";
import { localDateTime } from "@/domain/ui";
import { S } from "@/i18n";

export const DatabaseSourceEntities = defineComponent({
  name: "UDataBaseSourceEntities",
  props: {
    kbId: { type: String, required: true },
    source: { type: Object as PropType<SourceView>, required: true }
  },
  setup(props) {
    const q = ref("");
    const type = ref("");
    const table = ref("");
    const page = ref(1);
    const size = ref(20);
    const filters = { q, type, table };

    const list = useQuery({
      // 来源的 last_sync_at 进查询键：每同步一次实体就变一批，同步一结束（它一变）列表跟着重取
      queryKey: computed(() => [
        "tableSourceEntities",
        props.kbId,
        props.source.id,
        props.source.last_sync_at,
        q.value.trim(),
        type.value,
        table.value,
        page.value,
        size.value
      ]),
      queryFn: () =>
        tableSourceEntities(props.kbId, props.source.id, {
          q: q.value.trim() || undefined,
          type: type.value || undefined,
          table: table.value || undefined,
          page: page.value,
          size: size.value
        }),
      // 翻页时别把上一页闪成空白（文库的文档表同款）
      placeholderData: (prev: unknown) => prev as never
    });
    /** 类的标签与可选的表都从映射里来：这个来源同步了哪几个类、哪几张表 */
    const ontology = useQuery({
      queryKey: computed(() => ["tableSourceOntology", props.kbId]),
      queryFn: () => tableSourceOntology(props.kbId)
    });
    const types = computed(() => {
      const keys = new Set((props.source.config?.tables ?? []).map(t => t.entity_type));
      return (ontology.data.value?.entity_types ?? []).filter(t => keys.has(t.key));
    });
    const tables = computed(() => (props.source.config?.tables ?? []).map(t => t.table));

    function reset() {
      q.value = "";
      type.value = "";
      table.value = "";
      page.value = 1;
    }

    /** 带着筛子：查空了要说「暂无数据」，不能说「还没有实体」（那会让人以为没同步进来） */
    const filtered = computed(() => Boolean(q.value.trim() || type.value || table.value));
    /** 首次同步还没跑完：列表是空的，但这不是「还没有」——大表要同步好几分钟，这期间说「同步中」 */
    const syncing = computed(() =>
      ["queued", "running"].includes(props.source.last_sync_status)
    );
    const emptyText = computed(() =>
      filtered.value ? undefined : syncing.value ? S.dbSource.syncing : S.dbSource.noEntities
    );

    /** 改筛子回第 1 页：停在后几页再搜，结果可能没那么多页。和筛子同一步改，列表只重取一次 */
    function setFilter(which: "q" | "type" | "table", value: string | null) {
      filters[which].value = value ?? "";
      page.value = 1;
    }

    return () => {
      const rows = list.data.value?.entities ?? [];
      const total = list.data.value?.total ?? 0;
      return (
        <div class="flex min-h-[260px] flex-1 flex-col">
          <div class="list-page">
            <div class="pagecont-top">
              <el-form inline={true} label-width="68px" onSubmit={(e: Event) => e.preventDefault()}>
                <el-form-item label={S.dbSource.colName}>
                  <el-input
                    style="width: 240px"
                    clearable
                    modelValue={q.value}
                    placeholder={S.library.filterPlaceholder}
                    data-testid="db-entities-q"
                    {...{ "onUpdate:modelValue": (v: string) => setFilter("q", v) }}
                  />
                </el-form-item>
                <el-form-item label={S.dbSource.colClass}>
                  <el-select
                    style="width: 240px"
                    clearable
                    modelValue={type.value}
                    data-testid="db-entities-type"
                    {...{ "onUpdate:modelValue": (v: string) => setFilter("type", v) }}
                  >
                    {types.value.map(t => (
                      <el-option key={t.key} value={t.key} label={`${t.label} ${t.key}`} />
                    ))}
                  </el-select>
                </el-form-item>
                <el-form-item label={S.dbSource.colTable}>
                  <el-select
                    style="width: 240px"
                    clearable
                    modelValue={table.value}
                    data-testid="db-entities-table"
                    {...{ "onUpdate:modelValue": (v: string) => setFilter("table", v) }}
                  >
                    {tables.value.map(t => (
                      <el-option key={t} value={t} label={t} />
                    ))}
                  </el-select>
                </el-form-item>
                <el-form-item>
                  <el-button type="primary" onClick={() => (page.value = 1)}>
                    {S.ui.search}
                  </el-button>
                  <el-button onClick={reset}>{S.ui.reset}</el-button>
                </el-form-item>
              </el-form>
            </div>

            <div class="pagecont-bottom lib-table-card" data-testid="db-entities">
              {list.isLoading.value ? (
                <div class="py-20 text-center text-body text-ink-2">{S.nav.loading}</div>
              ) : (
                  <el-table data={rows} rowKey="id" emptyText={emptyText.value}>
                  <el-table-column
                    label={S.dbSource.colName}
                    minWidth={280}
                    showOverflowTooltip={true}
                    v-slots={{
                      default: ({ row }: { row: TableSourceEntity }) => (
                        <RouterLink
                          class="link-inline text-ink"
                          to={{
                            path: `/kb/${props.kbId}/graph`,
                            query: { entity: row.id }
                          }}
                        >
                          {row.name}
                        </RouterLink>
                      )
                    }}
                  />
                  <el-table-column
                    label={S.dbSource.colClass}
                    width={160}
                    showOverflowTooltip={true}
                    v-slots={{
                      default: ({ row }: { row: TableSourceEntity }) =>
                        row.type_label ?? row.type_key ?? ""
                    }}
                  />
                  <el-table-column
                    prop="table"
                    label={S.dbSource.colTable}
                    minWidth={220}
                    showOverflowTooltip={true}
                  />
                  <el-table-column
                    label={S.dbSource.colUpdated}
                    width={170}
                    v-slots={{
                      default: ({ row }: { row: TableSourceEntity }) =>
                        localDateTime(row.updated_at)
                    }}
                  />
                </el-table>
              )}

              <Pagination
                total={total}
                page={page.value}
                limit={size.value}
                {...{
                  "onUpdate:page": (p: number) => (page.value = p),
                  "onUpdate:limit": (l: number) => {
                    size.value = l;
                    page.value = 1;
                  }
                }}
              />
            </div>
          </div>
        </div>
      );
    };
  }
});
