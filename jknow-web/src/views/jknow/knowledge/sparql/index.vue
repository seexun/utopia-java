<!-- 图谱查询（SPARQL）：对库的内存快照跑只读查询——端点、图的内容与上限在后端
     SparqlController / SparqlService（原系统把 SPARQL 端点列为计划项、没做，这一页是新增）。
     编辑区是原生 textarea（等宽、Ctrl / Cmd+Enter 运行），不引代码编辑器库。结果三种形态：
     SELECT 变量为列、CONSTRUCT / DESCRIBE 是主谓宾三列、ASK 是一个布尔。
     IRI 单元格可点：点一下把 <IRI> 插到编辑器光标处，照着结果接着写查询；编辑区上沿的
     「图」下拉同理，选一张插的是 GRAPH 子句（派生图、各来源图、各导入图）。
     查询与结果只活在内存里，换库即清。
     不写副标题与提示文字（全站约定，见 tests/no-intro-copy.spec.ts）。 -->
<script setup lang="ts">
import { computed, nextTick, ref, watch } from "vue";
import { useQuery } from "@tanstack/vue-query";
import CircleAlertIcon from "~icons/lucide/circle-alert";
import { toApiError } from "@/api/knowledge/client";
import {
  runSparql,
  sparqlGraphs,
  type SparqlGraph,
  type SparqlResult,
  type SparqlTerm
} from "@/api/knowledge/sparql";
import { S } from "@/i18n";
/* 库不存在/无权访问的共用状态页 */
import KbScopeStatus from "@/components/knowledge/kb-scope-status/index.vue";
import { UChip, UPager } from "@/components/knowledge/kit";
import PageHeader from "@/components/PageHeader/index.vue";
import { useKbScope } from "@/composables/useKbScope";

/** 一页渲染的行数：服务端最多回一万行 / 五万条，全画出来浏览器吃不消 */
const ROWS_PER_PAGE = 200;
/** 打开页面就能点运行：全图抽样 */
const DEFAULT_QUERY = "SELECT * WHERE {\n  ?s ?p ?o\n}\nLIMIT 20";

const scope = useKbScope();
const kbId = scope.kbId;

/** 快照里有哪些命名图（派生图、各来源图、各导入图）：只查库，不装快照 */
const graphs = useQuery({
  queryKey: computed(() => ["sparql-graphs", kbId.value]),
  queryFn: () => sparqlGraphs(kbId.value),
  retry: false
});

/** 下拉里一行：派生图没有标签；来源图、导入图带上来源名 / 文件名 */
function graphLabel(graph: SparqlGraph): string {
  if (graph.kind === "derived") return S.sparql.graphDerived;
  return graph.kind === "source"
    ? S.sparql.graphSource(graph.label)
    : S.sparql.graphImport(graph.label);
}

const editor = ref<HTMLTextAreaElement | null>(null);
const query = ref(DEFAULT_QUERY);
const running = ref(false);
const result = ref<{ data: SparqlResult; tookMs: number } | null>(null);
const failure = ref<string | null>(null);
const page = ref(0);

const canRun = computed(() => query.value.trim().length > 0);

async function run() {
  const text = query.value.trim();
  if (!text || running.value) return;
  const id = kbId.value;
  running.value = true;
  failure.value = null;
  const started = performance.now();
  try {
    const data = await runSparql(id, text);
    // 跑的中途换了库：这批结果属于原来那个库，不留
    if (id !== kbId.value) return;
    result.value = { data, tookMs: Math.round(performance.now() - started) };
    page.value = 0;
  } catch (e) {
    if (id !== kbId.value) return;
    result.value = null;
    failure.value = toApiError(e).message;
  } finally {
    running.value = false;
  }
}

function onKeydown(event: KeyboardEvent) {
  if (event.key === "Enter" && (event.ctrlKey || event.metaKey)) {
    event.preventDefault();
    void run();
  }
}

/** 把一段文本插到编辑器光标处（替换选区），光标落在插入段之后 offset 处 */
async function insert(text: string, offset = text.length) {
  const el = editor.value;
  if (!el) return;
  const start = el.selectionStart;
  const end = el.selectionEnd;
  query.value = query.value.slice(0, start) + text + query.value.slice(end);
  await nextTick();
  el.focus();
  el.setSelectionRange(start + offset, start + offset);
}

function insertTerm(term: SparqlTerm) {
  if (term.type === "uri") void insert(`<${term.value}>`);
}

/**
 * 选中一张图：往编辑器光标处插 GRAPH 子句，光标落在花括号里第一行。下拉不记选中项——
 * 插完回到占位文字，同一张图可以再插一次
 */
function insertGraph(iri: string) {
  const open = `GRAPH <${iri}> {\n  `;
  void insert(`${open}\n}`, open.length);
}

watch(kbId, () => {
  result.value = null;
  failure.value = null;
  page.value = 0;
});

/* ---------- 结果表：三种结果并成「表头 + 行」一种形状 ---------- */
type Cell = { term: SparqlTerm | null };

const table = computed<{ head: string[]; rows: Cell[][] } | null>(() => {
  const data = result.value?.data;
  if (!data || data.kind === "ask") return null;
  if (data.kind === "select") {
    return {
      head: data.vars,
      rows: data.rows.map(row => row.map(term => ({ term })))
    };
  }
  return {
    head: [S.sparql.subject, S.sparql.predicate, S.sparql.object],
    rows: data.triples.map(t => [{ term: t.s }, { term: t.p }, { term: t.o }])
  };
});
const head = computed(() => table.value?.head ?? []);
const total = computed(() => table.value?.rows.length ?? 0);
const rows = computed(() =>
  (table.value?.rows ?? []).slice(page.value * ROWS_PER_PAGE, (page.value + 1) * ROWS_PER_PAGE)
);

const countText = computed(() => {
  const data = result.value?.data;
  if (!data) return "";
  if (data.kind === "select") return S.sparql.rowsN(data.rows.length);
  if (data.kind === "triples") return S.sparql.triplesN(data.triples.length);
  return "";
});

const truncated = computed(() => {
  const data = result.value?.data;
  return data?.kind === "select" || data?.kind === "triples" ? data.truncated : false;
});

/** 单元格里照 N-Triples 的写法显示：空白节点带 _: 前缀 */
function termText(term: SparqlTerm): string {
  return term.type === "bnode" ? `_:${term.value}` : term.value;
}

/** 字面量的尾巴：@语言 或 ^^数据类型（取本地名） */
function suffix(term: SparqlTerm): string {
  if (term.type !== "literal") return "";
  if (term.lang) return `@${term.lang}`;
  if (term.datatype) return `^^${term.datatype.split(/[#/]/).pop() ?? term.datatype}`;
  return "";
}
</script>

<template>
  <kb-scope-status
    v-if="scope.noAccess.value"
    :status="scope.noAccess.value.status"
  />
  <div v-else class="knowledge-page h-full overflow-y-auto overscroll-contain">
    <PageHeader :title="S.nav.sparql">
      <template #extra>
        <el-button
          type="primary"
          data-testid="sparql-run"
          :loading="running"
          :disabled="!canRun"
          @click="run"
        >
          {{ S.sparql.run }}
        </el-button>
      </template>
    </PageHeader>

    <div class="flex flex-col gap-4">
      <div class="card sparql-editor-card">
        <div class="editor-bar">
          <span class="editor-bar-label">{{ S.sparql.graphs }}</span>
          <el-select
            class="editor-bar-select"
            :model-value="''"
            :placeholder="
              graphs.isError.value ? S.sparql.graphsFailed : S.sparql.graphsPick
            "
            :loading="graphs.isLoading.value"
            :disabled="
              graphs.isError.value || !graphs.data.value?.graphs.length
            "
            data-testid="sparql-graphs"
            @update:model-value="insertGraph"
          >
            <el-option
              v-for="graph in graphs.data.value?.graphs ?? []"
              :key="graph.iri"
              :value="graph.iri"
              :label="graphLabel(graph)"
            >
              <span class="graph-option">{{ graphLabel(graph) }}</span>
              <span class="graph-option-iri font-mono" :title="graph.iri">{{ graph.iri }}</span>
            </el-option>
          </el-select>
        </div>
        <textarea
          ref="editor"
          v-model="query"
          class="sparql-editor font-mono"
          data-testid="sparql-editor"
          spellcheck="false"
          autocapitalize="off"
          autocomplete="off"
          @keydown="onKeydown"
        />
      </div>

      <div v-if="failure" class="card failure-card" data-testid="sparql-error">
        <CircleAlertIcon class="failure-icon" />
        <div class="failure-text">{{ failure }}</div>
      </div>

      <div v-if="result" class="card result-card" data-testid="sparql-result">
        <div class="result-bar">
          <span v-if="countText" data-testid="sparql-count">{{ countText }}</span>
          <span v-if="countText" class="result-sep">·</span>
          <span data-testid="sparql-took">{{ S.sparql.tookMs(result.tookMs) }}</span>
          <UChip
            v-if="truncated"
            tone="warn"
            data-testid="sparql-truncated"
          >
            {{ S.sparql.truncated }}
          </UChip>
        </div>
        <div v-if="result.data.kind === 'ask'" class="ask-value font-mono" data-testid="sparql-ask">
          {{ result.data.value }}
        </div>
        <div v-else class="table-scroll">
          <table class="result-table font-mono">
            <thead>
              <tr>
                <th v-for="name in head" :key="name">{{ name }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(row, i) in rows" :key="page * ROWS_PER_PAGE + i">
                <td v-for="(cell, j) in row" :key="j">
                  <button
                    v-if="cell.term?.type === 'uri'"
                    type="button"
                    class="link-inline term"
                    :title="cell.term.value"
                    @click="insertTerm(cell.term)"
                  >
                    {{ cell.term.value }}
                  </button>
                  <span v-else-if="cell.term" class="term" :title="cell.term.value">
                    {{ termText(cell.term) }}<span v-if="suffix(cell.term)" class="term-suffix">{{ suffix(cell.term) }}</span>
                  </span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <UPager
          :total="total"
          :page-size="ROWS_PER_PAGE"
          :page="page"
          @page="p => (page = p)"
        />
      </div>
    </div>
  </div>
</template>

<style scoped lang="scss">
/* 只引令牌（--color-* / --text-*），不写死色值。编辑卡与结果卡内容贴边，去掉 .card 的内边距 */
.sparql-editor-card,
.result-card {
  padding: 0;
}

.editor-bar {
  display: flex;
  gap: 8px;
  align-items: center;
  padding: 8px 12px;
  font-size: var(--text-sub);
  color: var(--color-ink-3);
  border-bottom: 1px solid var(--color-line);
}

.editor-bar-label {
  flex-shrink: 0;
}

.editor-bar-select {
  width: min(480px, 100%);
  min-width: 0;
}

/* 下拉里一行：名字在前，图名在后（超长截断，全文在 title 里） */
.graph-option-iri {
  float: right;
  max-width: 60%;
  margin-left: 16px;
  overflow: hidden;
  color: var(--color-ink-3);
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 聚焦态与 el-input 同一语言（主题层 .is-focus → --color-primary-glow） */
.sparql-editor-card:focus-within {
  border-color: var(--color-primary);
  box-shadow: 0 0 0 3px var(--color-primary-glow);
}

.sparql-editor {
  display: block;
  width: 100%;
  min-height: 180px;
  padding: 12px;
  resize: vertical;
  color: var(--color-ink);
  background: transparent;
  border: 0;
  outline: none;
  font-size: var(--text-sub);
  line-height: 1.6;
  tab-size: 2;
}

.failure-card {
  display: flex;
  gap: 10px;
  align-items: flex-start;
  color: var(--color-danger-text);
  border-color: var(--color-danger);
}

.failure-icon {
  flex-shrink: 0;
  width: 18px;
  height: 18px;
  margin-top: 2px;
}

.failure-text {
  min-width: 0;
  font-size: var(--text-sub);
  line-height: 1.6;
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}

.result-bar {
  display: flex;
  gap: 8px;
  align-items: center;
  padding: 10px 15px;
  font-size: var(--text-sub);
  color: var(--color-ink-2);
  border-bottom: 1px solid var(--color-line);
}

.result-sep {
  color: var(--color-ink-3);
}

.ask-value {
  padding: 14px 15px;
  font-size: var(--text-title);
  color: var(--color-ink);
}

.table-scroll {
  overflow-x: auto;
}

.result-table {
  width: 100%;
  border-collapse: collapse;

  th {
    padding: 8px 15px;
    font-weight: 600;
    text-align: left;
    white-space: nowrap;
    color: var(--color-ink);
    background: var(--color-neutral-soft);
  }

  td {
    padding: 6px 15px;
    border-top: 1px solid var(--color-border);
    color: var(--color-ink);
  }

  tbody tr:hover td {
    background: var(--el-fill-color-lighter);
  }
}

/* 术语单元格：超长截断，全文在 title 里 */
.term {
  display: inline-block;
  max-width: 28rem;
  overflow: hidden;
  text-align: left;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: bottom;
}

.term-suffix {
  margin-left: 2px;
  color: var(--color-ink-3);
}
</style>
