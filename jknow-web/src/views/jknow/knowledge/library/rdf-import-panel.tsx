/* RDF 导入（知识库级）：一个文件可以同时带本体与实例数据——系统自己的导出就是。
   上传只算出计划（预览分「本体」「实体数据」两块），一个字节都不写库；人看过再去导。
   导入在后台任务里跑，先落本体再落实例，进度与结果看记录。入口在知识文库页：带两层的
   文件既不是「本体」也不是「实体」，是整个知识库的内容。 */
import { computed, defineComponent, ref, watch, type PropType } from "vue";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import {
  previewRdfImport,
  applyRdfImport,
  rdfImports,
  rdfImport,
  retryRdfImport
} from "@/api/knowledge/imports";
import type {
  EntityImportPlan,
  PlannedItem,
  RdfImportPlan,
  RdfImportStatus,
  RdfImportView,
  VocabularyPlan
} from "@/api/knowledge/types";
import { S } from "@/i18n";
import { toast } from "@/domain/toast";
import { localDateTime } from "@/domain/ui";
import { UDialog } from "@/components/knowledge/dialog";
import { LinkButton, UChip, USegmented, type ChipTone } from "@/components/knowledge/kit";

type Tab = "import" | "history";

const ACCEPT = ".ttl,.turtle,.n3,.nt,.rdf,.owl,.xml";

/** `{no_domain: 3, unknown_domain: 1}` → 4。缺就是 0 */
function sumCounts(m: Record<string, number> | undefined): number {
  return Object.values(m ?? {}).reduce((a, b) => a + b, 0);
}

/** 键被占的计划项数（三段合计）。占了键的更新不了，只能先改名或先删 */
function takenCount(p: VocabularyPlan): number {
  return [...p.classes, ...p.relations, ...p.attributes].filter(
    i => i.disposition === "key_taken"
  ).length;
}

function statusTone(status: RdfImportStatus): ChipTone {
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

/** 一行警告：计数之前先说事。展开列名单 */
const Warning = defineComponent({
  name: "RdfImportWarning",
  props: {
    show: { type: Boolean, default: false },
    tone: { type: String as PropType<"warn" | "danger">, default: "warn" },
    title: { type: String, required: true },
    items: { type: Array as PropType<string[]>, default: () => [] }
  },
  setup(props) {
    const open = ref(false);
    return () => {
      if (!props.show) return null;
      return (
        <div
          class={[
            "mt-2 rounded-card border px-4 py-3",
            props.tone === "danger" ? "border-danger bg-card" : "border-warning bg-card"
          ]}
        >
          <div class="flex items-center gap-2">
            <span class={props.tone === "danger" ? "text-danger" : "text-warning"}>
              {props.title}
            </span>
            {props.items.length > 0 && (
              <LinkButton class="text-sub" onClick={() => (open.value = !open.value)}>
                {open.value ? S.ui.close : `(${props.items.length})`}
              </LinkButton>
            )}
          </div>
          {open.value && props.items.length > 0 && (
            <ul class="mt-2 space-y-1">
              {props.items.map(i => (
                <li key={i} class="break-all font-mono text-aux text-ink-2">
                  {i}
                </li>
              ))}
            </ul>
          )}
        </div>
      );
    };
  }
});

/** `[iri, n]` 名单：IRI + 次数 */
const CountList = defineComponent({
  name: "RdfImportCountList",
  props: { items: { type: Array as PropType<[string, number][]>, required: true } },
  setup(props) {
    return () => (
      <ul class="mt-2 space-y-1">
        {props.items.map(([iri, n]) => (
          <li key={iri} class="flex gap-2 text-aux">
            <span class="truncate font-mono text-ink-2" title={iri}>
              {iri}
            </span>
            <span class="shrink-0 tabular-nums text-ink-2">×{n}</span>
          </li>
        ))}
      </ul>
    );
  }
});

/** 计划一段：类 / 关系 / 属性。每行键 + 标签 + 处置芯片 */
const PlanRow = defineComponent({
  name: "RdfImportPlanRow",
  props: {
    label: { type: String, required: true },
    items: { type: Array as PropType<PlannedItem[]>, required: true }
  },
  setup(props) {
    const open = ref(true);
    const chip = (d: PlannedItem["disposition"]) => {
      const tone: ChipTone =
        d === "create"
          ? "success"
          : d === "update" || d === "aligned"
            ? "info"
            : d === "superseded"
              ? "neutral"
              : "danger";
      return { tone, word: S.rdfImport.disp[d] };
    };
    return () => (
      <div class="rounded-card border border-line bg-card px-4 py-3">
        <button
          type="button"
          class="flex w-full items-center gap-2 text-left"
          onClick={() => (open.value = !open.value)}
        >
          <span class="text-body font-medium text-ink">{props.label}</span>
          <span class="tabular-nums text-sub text-ink-2">{props.items.length}</span>
          <span class="ml-auto text-ink-2">{open.value ? "▾" : "▸"}</span>
        </button>
        {open.value && props.items.length > 0 && (
          <ul class="mt-2 space-y-1">
            {props.items.map(i => {
              const c = chip(i.disposition);
              return (
                <li key={i.key} class="flex flex-wrap items-baseline gap-2 text-sub">
                  <span class="break-all font-mono text-ink-2">{i.key}</span>
                  <span class="text-ink-2">{i.label}</span>
                  <UChip tone={c.tone}>{c.word}</UChip>
                </li>
              );
            })}
          </ul>
        )}
      </div>
    );
  }
});

/** 预览的「本体」那一块：三条警告在计数之前，人只会读第一屏 */
const VocabularyBlock = defineComponent({
  name: "RdfImportVocabularyBlock",
  props: { plan: { type: Object as PropType<VocabularyPlan>, required: true } },
  setup(props) {
    return () => (
      <section data-testid="rdf-import-ontology">
        <h4 class="mb-2 text-sub font-medium text-ink-2">{S.rdfImport.ontology}</h4>
        <Warning
          show={props.plan.functional_relations > 0}
          tone="warn"
          title={S.ontology.warnFunctional(props.plan.functional_relations)}
          items={props.plan.relations.filter(r => r.functional).map(r => r.key)}
        />
        <Warning
          show={props.plan.classes_without_description > 0}
          tone="warn"
          title={S.ontology.warnNoDescription(props.plan.classes_without_description)}
          items={props.plan.classes.filter(c => !c.has_description).map(c => c.key)}
        />
        <Warning
          show={takenCount(props.plan) > 0}
          tone="danger"
          title={S.ontology.warnKeyTaken(takenCount(props.plan))}
          items={[...props.plan.classes, ...props.plan.relations, ...props.plan.attributes]
            .filter(i => i.disposition === "key_taken")
            .map(i => `${i.key} — ${S.rdfImport.takenBy(i.conflict_with ?? null)}`)}
        />
        <div class="mt-3 grid gap-2">
          <PlanRow label={S.rdfImport.classes} items={props.plan.classes} />
          <PlanRow label={S.rdfImport.relations} items={props.plan.relations} />
          <PlanRow label={S.rdfImport.attributes} items={props.plan.attributes} />
        </div>
        {props.plan.unprojected.length > 0 && (
          <div class="mt-3 rounded-card border border-line bg-card px-4 py-3">
            <div class="text-sub font-medium text-ink-2">
              {S.rdfImport.unprojected} ({props.plan.unprojected.length})
            </div>
            <CountList items={props.plan.unprojected} />
          </div>
        )}
      </section>
    );
  }
});

/** 预览的「实体数据」那一块：实体与事实的去向、同名并存、导不进的原因 */
const EntityBlock = defineComponent({
  name: "RdfImportEntityBlock",
  props: { plan: { type: Object as PropType<EntityImportPlan>, required: true } },
  setup(props) {
    const skipped = computed(() => sumCounts(props.plan.skipped));
    /** 导不进的原因，按条数从多到少 */
    const reasons = computed(() =>
      (Object.entries(props.plan.skipped) as [string, number][])
        .map(([reason, n]) => ({
          reason,
          n,
          word: S.rdfImport.reasons[reason as keyof typeof S.rdfImport.reasons] ?? reason
        }))
        .sort((a, b) => b.n - a.n)
    );
    return () => (
      <section data-testid="rdf-import-entities">
        <h4 class="mb-2 text-sub font-medium text-ink-2">{S.rdfImport.entities}</h4>
        <div class="grid gap-2">
          <div class="rounded-card border border-line bg-card px-4 py-3">
            <div class="flex flex-wrap items-baseline gap-x-4 gap-y-1 text-sub">
              <span class="font-medium text-ink">{S.rdfImport.entityCount}</span>
              <span class="tabular-nums text-ink-2">{props.plan.entities}</span>
              <UChip tone="success">{S.rdfImport.createdN(props.plan.entities_created)}</UChip>
              <UChip tone="info">{S.rdfImport.updatedN(props.plan.entities_updated)}</UChip>
              {props.plan.same_name > 0 && (
                <UChip tone="warn">{S.rdfImport.sameNameN(props.plan.same_name)}</UChip>
              )}
              {props.plan.untyped > 0 && (
                <UChip tone="neutral">{S.rdfImport.untypedN(props.plan.untyped)}</UChip>
              )}
            </div>
          </div>
          <div class="rounded-card border border-line bg-card px-4 py-3">
            <div class="flex flex-wrap items-baseline gap-x-4 gap-y-1 text-sub">
              <span class="font-medium text-ink">{S.rdfImport.factCount}</span>
              <span class="tabular-nums text-ink-2">{props.plan.facts}</span>
              {skipped.value > 0 && (
                <UChip tone="danger">{S.rdfImport.skippedN(skipped.value)}</UChip>
              )}
            </div>
            {reasons.value.length > 0 && (
              <ul class="mt-2 flex flex-wrap gap-x-4 gap-y-1 text-aux text-ink-2">
                {reasons.value.map(r => (
                  <li key={r.reason}>
                    {r.word} <span class="tabular-nums">×{r.n}</span>
                  </li>
                ))}
              </ul>
            )}
          </div>
        </div>
        <Warning
          show={props.plan.unknown_classes.length > 0}
          tone="warn"
          title={S.rdfImport.warnUnknownClass(props.plan.untyped)}
          items={props.plan.unknown_classes.map(([iri]) => iri)}
        />
        <Warning
          show={props.plan.signature_breaks > 0}
          tone="warn"
          title={S.rdfImport.warnSignature(props.plan.signature_breaks)}
        />
        <Warning
          show={props.plan.same_name > 0}
          tone="warn"
          title={S.rdfImport.warnSameName(props.plan.same_name)}
        />
        {props.plan.unknown_predicates.length > 0 && (
          <div class="mt-3 rounded-card border border-line bg-card px-4 py-3">
            <div class="text-sub font-medium text-ink-2">
              {S.rdfImport.unknownPredicates} ({sumCounts(Object.fromEntries(props.plan.unknown_predicates))})
            </div>
            <CountList items={props.plan.unknown_predicates} />
          </div>
        )}
        {props.plan.datatype_mismatches.length > 0 && (
          <div class="mt-3 rounded-card border border-line bg-card px-4 py-3">
            <div class="text-sub font-medium text-ink-2">
              {S.rdfImport.datatypeMismatches} ({sumCounts(Object.fromEntries(props.plan.datatype_mismatches))})
            </div>
            <CountList items={props.plan.datatype_mismatches} />
          </div>
        )}
      </section>
    );
  }
});

/** 导入：选文件 → 预览两块 → 导入 → 看着它跑完。{@code trackId} 是正在跟的那条记录
 *  （自己刚排的，或从记录里点「重新导入」排的） */
export const RdfImportPanel = defineComponent({
  name: "RdfImportPanel",
  props: {
    kbId: { type: String, required: true },
    trackId: { type: String, default: null }
  },
  emits: ["track", "changed"],
  setup(props, { emit }) {
    const queryClient = useQueryClient();
    const file = ref<File | null>(null);
    const previewing = ref(false);
    const applying = ref(false);
    const plan = ref<RdfImportPlan | null>(null);
    const error = ref<string | null>(null);
    const pick = ref<HTMLInputElement | null>(null);

    async function preview(f: File) {
      previewing.value = true;
      error.value = null;
      try {
        plan.value = await previewRdfImport(props.kbId, f);
      } catch (e) {
        file.value = null;
        error.value = e instanceof Error ? e.message : String(e);
      }
      previewing.value = false;
    }

    function choose(f: File | undefined) {
      if (!f) return;
      file.value = f;
      plan.value = null;
      preview(f);
    }

    async function apply() {
      if (!file.value) return;
      applying.value = true;
      try {
        const res = await applyRdfImport(props.kbId, file.value);
        file.value = null;
        plan.value = null;
        queryClient.invalidateQueries({ queryKey: ["rdf-imports", props.kbId] });
        emit("track", res.id);
      } catch (e) {
        error.value = e instanceof Error ? e.message : String(e);
      }
      applying.value = false;
    }

    // 跟着的那条记录：跑完为止每 1.5 秒看一眼。间隔写成函数——它拿得到上一次的结果，
    // 不必在查询自己的参数里引用这个查询
    const tracked = useQuery({
      queryKey: computed(() => ["rdf-import", props.kbId, props.trackId]),
      queryFn: () => rdfImport(props.kbId, props.trackId as string),
      enabled: computed(() => !!props.trackId),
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
      queryClient.invalidateQueries({ queryKey: ["rdf-imports", props.kbId] });
      queryClient.invalidateQueries({ queryKey: ["ontology", props.kbId] });
      queryClient.invalidateQueries({ queryKey: ["graph"] });
      emit("changed");
      if (row.status === "failed") {
        toast.error(row.error ?? S.rdfImport.status.failed);
        return;
      }
      const v = row.summary ?? {};
      const e = v.entities;
      toast.success(
        S.rdfImport.done(
          v.classes_created ?? 0,
          v.classes_updated ?? 0,
          e ? e.entities_created + e.entities_updated : 0,
          e ? e.facts_new + e.facts_existing : 0
        )
      );
    });

    const empty = computed(
      () => plan.value && !plan.value.ontology && !plan.value.entities
    );
    const running = computed(() => {
      const row = tracked.data.value;
      return !!row && announced.value !== row.id;
    });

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
        {/* 没选文件时说清能导什么（用户 2026-12-15 点名要求——全站「不加说明文字」约定在这里的
            显式例外：标题只写「导入」，又摆在文库页，看不出它收的是 RDF 而不是文档）。
            两句各占一行，不靠自动折行（折出来断在「文件 / 里」）。
            选了文件、有预览看以后这句话让位；文件读不出来被清空了，它再回来 */}
        {!file.value && (
          <p class="mt-2 text-sub text-ink-2">
            {S.rdfImport.formats}
            <br />
            {S.rdfImport.scope}
          </p>
        )}

        {plan.value && (
          <div class="mt-4 space-y-4">
            <p class="tabular-nums text-aux text-ink-2">
              {S.rdfImport.parsed(plan.value.format, plan.value.triples)}
            </p>
            {empty.value ? (
              <p class="mt-2 text-body text-ink-2">{S.rdfImport.nothing}</p>
            ) : (
              <>
                {plan.value.ontology && <VocabularyBlock plan={plan.value.ontology} />}
                {plan.value.entities && <EntityBlock plan={plan.value.entities} />}
                <div class="flex items-center gap-2">
                  {/* 确认按钮：计划看过才点得动——服务端落库前把同一个文件再算一遍 */}
                  <el-button
                    type="primary"
                    disabled={previewing.value || applying.value}
                    loading={applying.value}
                    onClick={apply}
                  >
                    {S.rdfImport.apply}
                  </el-button>
                  <el-button
                    disabled={previewing.value || applying.value}
                    onClick={() => {
                      file.value = null;
                      plan.value = null;
                    }}
                  >
                    {S.rdfImport.cancel}
                  </el-button>
                </div>
              </>
            )}
          </div>
        )}

        {running.value && tracked.data.value && (
          <div class="mt-4 rounded-card border border-line bg-card px-4 py-3" data-testid="rdf-import-progress">
            <div class="flex items-center gap-3 text-sub">
              <UChip tone={statusTone(tracked.data.value.status)}>
                {S.rdfImport.status[tracked.data.value.status]}
              </UChip>
              <span class="truncate font-mono text-ink-2" title={tracked.data.value.filename}>
                {tracked.data.value.filename}
              </span>
              {/* 分母要等本体落完、实例开始落才有：那之前不写「0 / 0」 */}
              {tracked.data.value.progress_total > 0 && (
                <span class="ml-auto tabular-nums text-ink-2">
                  {S.rdfImport.progress(
                    tracked.data.value.progress_done,
                    tracked.data.value.progress_total
                  )}
                </span>
              )}
            </div>
            <el-progress class="mt-2" percentage={percent.value} />
          </div>
        )}
      </div>
    );
  }
});

/** 导入记录：一次导入一行（两部分的计数、状态），细账在详情里 */
const ImportHistory = defineComponent({
  name: "RdfImportHistory",
  props: { kbId: { type: String, required: true } },
  emits: ["retry", "changed"],
  setup(props, { emit }) {
    const history = useQuery({
      queryKey: computed(() => ["rdf-imports", props.kbId]),
      queryFn: () => rdfImports(props.kbId)
    });
    const detail = ref<RdfImportView | null>(null);
    const retrying = ref<string | null>(null);
    const rows = computed(() => history.data.value?.imports ?? []);
    const cell = (created?: number, updated?: number, extra?: number) => {
      const parts: string[] = [];
      if (created) parts.push(`+${created}`);
      if (updated) parts.push(`~${updated}`);
      if (extra) parts.push(`×${extra}`);
      return parts.join(" / ") || "—";
    };
    const vocabularyCell = (im: RdfImportView) => {
      const s = im.summary;
      const any =
        (s.classes_created ?? 0) +
        (s.classes_updated ?? 0) +
        (s.relations_created ?? 0) +
        (s.attributes_created ?? 0);
      if (!any) return "—";
      return [
        cell(s.classes_created, s.classes_updated, s.classes_key_taken),
        cell(s.relations_created, s.relations_updated),
        cell(s.attributes_created, undefined, sumCounts(s.attributes_skipped))
      ].join(" · ");
    };
    const entitiesCell = (im: RdfImportView) => {
      const e = im.summary.entities;
      if (!e) return "—";
      return `${S.rdfImport.entityCount} ${e.entities_created + e.entities_updated} · ${S.rdfImport.factCount} ${e.facts_new + e.facts_existing}`;
    };
    async function retry(im: RdfImportView) {
      retrying.value = im.id;
      try {
        const res = await retryRdfImport(props.kbId, im.id);
        emit("retry", res.id);
      } catch (e) {
        toast.error(e instanceof Error ? e.message : String(e));
      }
      retrying.value = null;
    }
    return () => (
      <div>
        {history.isLoading.value ? (
          <p class="text-sub text-ink-2">{S.nav.loading}</p>
        ) : rows.value.length === 0 ? (
          <p class="text-sub text-ink-2">{S.rdfImport.noHistory}</p>
        ) : (
          <div class="overflow-hidden rounded-card border border-line bg-card">
            <table class="w-full text-body">
              <thead>
                <tr class="border-b border-line text-left text-sub text-ink-2">
                  <th class="whitespace-nowrap px-3 py-3 font-medium">{S.rdfImport.colFile}</th>
                  <th class="whitespace-nowrap px-3 py-3 font-medium">{S.rdfImport.colStatus}</th>
                  <th class="whitespace-nowrap px-3 py-3 font-medium">{S.rdfImport.colVocabulary}</th>
                  <th class="whitespace-nowrap px-3 py-3 font-medium">{S.rdfImport.colEntities}</th>
                  <th class="whitespace-nowrap px-3 py-3 font-medium">{S.rdfImport.colWhen}</th>
                  <th class="px-3 py-3" />
                </tr>
              </thead>
              <tbody>
                {rows.value.map(im => (
                  <tr key={im.id} class="border-b border-line last:border-0">
                    <td class="px-3 py-3">
                      <div class="max-w-48 truncate text-sub text-ink" title={im.filename}>
                        {im.filename}
                      </div>
                    </td>
                    <td class="whitespace-nowrap px-3 py-3">
                      <UChip tone={statusTone(im.status)}>{S.rdfImport.status[im.status]}</UChip>
                    </td>
                    <td class="whitespace-nowrap px-3 py-3 tabular-nums text-sub text-ink-2">
                      {vocabularyCell(im)}
                    </td>
                    <td class="whitespace-nowrap px-3 py-3 text-sub text-ink-2">
                      {entitiesCell(im)}
                    </td>
                    <td class="whitespace-nowrap px-3 py-3 text-sub text-ink-2">
                      {S.rdfImport.by(
                        im.imported_by_name ?? "—",
                        localDateTime(im.imported_at).slice(0, 16)
                      )}
                    </td>
                    <td class="whitespace-nowrap px-3 py-3 text-right">
                      {(im.status === "done" || im.status === "failed" || im.status === "cleared") && (
                        <el-button
                          link
                          type="primary"
                          loading={retrying.value === im.id}
                          onClick={() => retry(im)}
                        >
                          {S.rdfImport.retry}
                        </el-button>
                      )}
                      <LinkButton class="ml-3" onClick={() => (detail.value = im)}>
                        {S.rdfImport.detail}
                      </LinkButton>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}

        <UDialog
          open={!!detail.value}
          {...{ "onUpdate:open": (o: boolean) => !o && (detail.value = null) }}
          width="lg"
          closeLabel={S.ui.close}
          v-slots={{
            title: () => <span>{detail.value?.filename ?? ""}</span>,
            description: () =>
              detail.value
                ? S.rdfImport.by(
                    detail.value.imported_by_name ?? "—",
                    localDateTime(detail.value.imported_at)
                  )
                : undefined,
            default: () => detail.value && <DetailDialog row={detail.value} />
          }}
        />
      </div>
    );
  }
});

/** 详情：两部分的账，出了问题的名单跟着 */
const DetailDialog = defineComponent({
  name: "RdfImportDetail",
  props: { row: { type: Object as PropType<RdfImportView>, required: true } },
  setup(props) {
    const lines = computed(() => {
      const s = props.row.summary;
      const out: { label: string; value: string }[] = [];
      const vocabulary = (label: string, created?: number, updated?: number, extra?: number) => {
        if (created || updated || extra) {
          out.push({
            label,
            value: `${S.rdfImport.newN(created ?? 0)} · ${S.rdfImport.updatedN(updated ?? 0)}${
              extra ? ` · ${S.rdfImport.skippedN(extra)}` : ""
            }`
          });
        }
      };
      vocabulary(S.rdfImport.classes, s.classes_created, s.classes_updated, s.classes_key_taken);
      vocabulary(S.rdfImport.relations, s.relations_created, s.relations_updated);
      vocabulary(
        S.rdfImport.attributes,
        s.attributes_created,
        undefined,
        sumCounts(s.attributes_skipped)
      );
      const e = s.entities;
      if (e) {
        out.push({
          label: S.rdfImport.entityCount,
          value: `${S.rdfImport.newN(e.entities_created)} · ${S.rdfImport.updatedN(e.entities_updated)}`
        });
        out.push({
          label: S.rdfImport.factCount,
          value: `${S.rdfImport.newN(e.facts_new)} · ${S.rdfImport.existingN(e.facts_existing)}`
        });
      }
      return out;
    });
    return () => (
      <div class="space-y-3">
        {props.row.error && <p class="text-body text-danger">{props.row.error}</p>}
        {lines.value.map(l => (
          <div key={l.label} class="flex items-baseline gap-3 text-sub">
            <span class="w-24 shrink-0 text-ink-2">{l.label}</span>
            <span class="tabular-nums text-ink">{l.value}</span>
          </div>
        ))}
        {(props.row.summary.unprojected ?? []).length > 0 && (
          <div>
            <div class="text-sub font-medium text-ink-2">
              {S.rdfImport.unprojected} ({(props.row.summary.unprojected ?? []).length})
            </div>
            <CountList items={props.row.summary.unprojected ?? []} />
          </div>
        )}
      </div>
    );
  }
});

/** 文库页「导入」的对话框：两页——导入、导入记录。 */
export const RdfImportDialog = defineComponent({
  name: "RdfImportDialog",
  props: {
    kbId: { type: String, required: true },
    open: { type: Boolean, default: false }
  },
  emits: ["update:open", "changed"],
  setup(props, { emit }) {
    const tab = ref<Tab>("import");
    const trackId = ref<string | null>(null);
    watch(
      () => props.open,
      o => {
        if (o) {
          tab.value = "import";
          trackId.value = null;
        }
      }
    );
    const tabs = computed(() => [
      { value: "import", label: S.rdfImport.tabImport },
      { value: "history", label: S.rdfImport.tabHistory }
    ]);
    return () => (
      <UDialog
        open={props.open}
        {...{ "onUpdate:open": (o: boolean) => emit("update:open", o) }}
        // 记录是多列的表，要宽一档；导入页（预览）原宽就够
        width={tab.value === "history" ? "xl" : "lg"}
        closeLabel={S.ui.close}
        v-slots={{
          title: () => <span>{S.rdfImport.title}</span>,
          default: () => (
            <div>
              <USegmented
                class="mb-4"
                value={tab.value}
                options={tabs.value}
                onChange={(v: string) => (tab.value = v as Tab)}
              />
              <div class="max-h-[65vh] overflow-y-auto pr-1">
                {tab.value === "import" ? (
                  <RdfImportPanel
                    kbId={props.kbId}
                    trackId={trackId.value}
                    onTrack={(id: string) => {
                      trackId.value = id;
                      tab.value = "import";
                    }}
                    onChanged={() => emit("changed")}
                  />
                ) : (
                  <ImportHistory
                    kbId={props.kbId}
                    onRetry={(id: string) => {
                      trackId.value = id;
                      tab.value = "import";
                    }}
                    onChanged={() => emit("changed")}
                  />
                )}
              </div>
            </div>
          )
        }}
      />
    );
  }
});
