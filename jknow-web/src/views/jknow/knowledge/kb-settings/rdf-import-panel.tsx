/* RDF 导入（知识库级）：一个文件可以同时带本体与实例数据——系统自己的导出就是。
   上传只算出计划（预览分「本体」「实体数据」两块），一个字节都不写库；人看过再去导。
   导入在后台任务里跑，先落本体再落实体，进度与结果看记录。
   入口在知识库设置的「数据导入」节：带两层的文件既不是「本体」也不是「实体」，是整个
   知识库的内容，所以不归本体页。2026-12-15 从文库页头挪来（用户走查）——文库页的一行
   是一篇文档，导进来的本体与实体在文档表里看不见，入口在、结果不在；挨着「上传文件」
   还容易被当成传文档。 */
import { computed, defineComponent, ref, type PropType } from "vue";
import { useQueryClient } from "@tanstack/vue-query";
import { previewRdfImport, applyRdfImport } from "@/api/knowledge/imports";
import type {
  EntityImportPlan,
  PlannedItem,
  RdfImportPlan,
  RdfImportView,
  VocabularyPlan
} from "@/api/knowledge/types";
import { S } from "@/i18n";
import { localDateTime } from "@/domain/ui";
import { UDialog } from "@/components/knowledge/dialog";
import { LinkButton, UChip, type ChipTone } from "@/components/knowledge/kit";
import { ImportProgress, useImportTracking } from "./import-tracking";

/** 带图名的两种（.trig / .nq）只认扩展名：TriG 的开头与 Turtle 一模一样，内容看不出 GRAPH 块 */
const ACCEPT = ".ttl,.turtle,.n3,.nt,.rdf,.owl,.xml,.trig,.nq";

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

/** 一段计数：`+新建 / ~更新 / ×没导成`，有哪段写哪段；三段都没有是「—」 */
function countCell(created?: number, updated?: number, skipped?: number): string {
  const parts: string[] = [];
  if (created) parts.push(`+${created}`);
  if (updated) parts.push(`~${updated}`);
  if (skipped) parts.push(`×${skipped}`);
  return parts.join(" / ") || "—";
}

/** 记录表「类 / 关系 / 属性」一格：三段各一段计数。这次没动本体是「—」；带约束形状的
 *  文件在后面多两段——形状数，与导入收尾那遍校验新检出的违规数（形状是本体的约束，
 *  跟这一列走） */
export function importVocabularyCell(im: RdfImportView): string {
  const s = im.summary;
  const any =
    (s.classes_created ?? 0) +
    (s.classes_updated ?? 0) +
    (s.relations_created ?? 0) +
    (s.attributes_created ?? 0);
  const tail: string[] = [];
  if ((im.shapes ?? 0) > 0) tail.push(S.rdfImport.shapesN(im.shapes ?? 0));
  const found = s.shacl?.new ?? 0;
  if (found > 0) tail.push(S.rdfImport.violationsN(found));
  if (!any) return tail.join(" · ") || "—";
  return [
    countCell(s.classes_created, s.classes_updated, s.classes_key_taken),
    countCell(s.relations_created, s.relations_updated),
    countCell(s.attributes_created, undefined, sumCounts(s.attributes_skipped)),
    ...tail
  ].join(" · ");
}

/** 记录表「实体 / 事实」一格：各一个总数，合并过的带上对数。文件里没带实例数据是「—」 */
export function importEntitiesCell(im: RdfImportView): string {
  const e = im.summary.entities;
  if (!e) return "—";
  const parts = [
    `${S.rdfImport.entityCount} ${e.entities_created + e.entities_updated}`,
    `${S.rdfImport.factCount} ${e.facts_new + e.facts_existing}`
  ];
  if ((e.merged_pairs ?? 0) > 0) {
    parts.push(S.rdfImport.mergedPairsN(e.merged_pairs ?? 0));
  }
  return parts.join(" · ");
}

/** 跑完的、失败的、被重建清掉的能用原文再导一次；排队中、跑着的不能 */
export function canRetryImport(im: RdfImportView): boolean {
  return im.status === "done" || im.status === "failed" || im.status === "cleared";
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
    const chip = (i: PlannedItem) => {
      // 属性建不出来的，处置芯片不说「新建」——后端给了原因（attr），照原因说
      const wontBuild = i.attr
        ? S.rdfImport.attrOutcomes[i.attr.outcome as keyof typeof S.rdfImport.attrOutcomes]
        : undefined;
      if (wontBuild) {
        return { tone: "danger" as ChipTone, word: wontBuild };
      }
      const d = i.disposition;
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
              const c = chip(i);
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
    /** 文件里没有具体化语句（别家工具导出的 RDF 都是这样）就不出这张卡 */
    const hasStatements = computed(() => {
      const st = props.plan.statements;
      return (
        !!st &&
        (st.live + st.retracted + st.existing > 0 || (props.plan.evidence_not_restored ?? 0) > 0)
      );
    });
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
              {(props.plan.identity_groups ?? 0) > 0 && (
                <UChip tone="info">
                  {S.rdfImport.identityGroupsN(props.plan.identity_groups ?? 0)}
                </UChip>
              )}
              {props.plan.untyped > 0 && (
                <UChip tone="neutral">{S.rdfImport.untypedN(props.plan.untyped)}</UChip>
              )}
            </div>
          </div>
          {(props.plan.merges ?? []).length > 0 && (
            <div
              class="rounded-card border border-warning bg-card px-4 py-3"
              data-testid="rdf-import-merges"
            >
              <div class="text-sub font-medium text-warning">
                {S.rdfImport.warnMerges(props.plan.merges!.length)}
              </div>
              {/* 自动合并是重操作：导入前把是哪几个摆出来（被并方 → 留下的那个） */}
              <ul class="mt-2 space-y-1 text-sub">
                {props.plan.merges!.map(([merged, survivor], i) => (
                  <li key={i} class="flex items-baseline gap-2">
                    <span class="min-w-0 truncate text-ink">{merged}</span>
                    <span class="shrink-0 text-aux text-ink-3">→</span>
                    <span class="min-w-0 truncate text-ink">{survivor}</span>
                  </li>
                ))}
              </ul>
            </div>
          )}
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
        {hasStatements.value && (
          <div
            class="mt-3 rounded-card border border-line bg-card px-4 py-3"
            data-testid="rdf-import-statements"
          >
            <div class="flex flex-wrap items-baseline gap-x-4 gap-y-1 text-sub">
              <span class="font-medium text-ink">{S.rdfImport.statementCount}</span>
              <span class="tabular-nums text-ink-2">
                {props.plan.statements.live +
                  props.plan.statements.retracted +
                  props.plan.statements.existing}
              </span>
              <UChip tone="success">{S.rdfImport.liveN(props.plan.statements.live)}</UChip>
              {props.plan.statements.retracted > 0 && (
                <UChip tone="warn">{S.rdfImport.retractedN(props.plan.statements.retracted)}</UChip>
              )}
              {props.plan.statements.existing > 0 && (
                <UChip tone="info">{S.rdfImport.existingN(props.plan.statements.existing)}</UChip>
              )}
            </div>
            {(props.plan.evidence_not_restored ?? 0) > 0 && (
              <div class="mt-1 text-aux text-ink-2">
                {S.rdfImport.evidenceNotRestored(props.plan.evidence_not_restored ?? 0)}
              </div>
            )}
          </div>
        )}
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
    /** 选定的名字语言：多语言文件里主名字用哪种。单语言的文件不选（取文件里第一个标签） */
    const nameLang = ref<string | null>(null);
    /** 文件里出现过的语言（预览报出来的），两种以上才让人选 */
    const languages = computed(() => (plan.value?.entities?.label_languages ?? []).map(([c]) => c));

    async function preview(f: File, lang: string | null) {
      previewing.value = true;
      error.value = null;
      try {
        const p = await previewRdfImport(props.kbId, f, lang);
        plan.value = p;
        if (!lang && languages.value.length > 1) {
          // 多语言文件：默认中文，没有就取标签最多的一种。选定了名字会变，按选定的再预览一遍
          nameLang.value = languages.value.includes("zh") ? "zh" : languages.value[0];
          await preview(f, nameLang.value);
          return;
        }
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
      nameLang.value = null;
      preview(f, null);
    }

    function changeLang(lang: string) {
      nameLang.value = lang;
      if (file.value) preview(file.value, lang);
    }

    async function apply() {
      if (!file.value) return;
      applying.value = true;
      try {
        const res = await applyRdfImport(props.kbId, file.value, nameLang.value);
        file.value = null;
        plan.value = null;
        nameLang.value = null;
        queryClient.invalidateQueries({ queryKey: ["rdf-imports", props.kbId] });
        emit("track", res.id);
      } catch (e) {
        error.value = e instanceof Error ? e.message : String(e);
      }
      applying.value = false;
    }

    // 跟着的那条记录：跑到收场（与表格导入对话框同一份）
    const { tracked, percent, running } = useImportTracking(
      () => props.kbId,
      () => props.trackId,
      () => emit("changed")
    );

    /** 只带约束形状的文件也导得了：形状随记录进库，是这个库的约束文档 */
    const empty = computed(
      () =>
        plan.value &&
        !plan.value.ontology &&
        !plan.value.entities &&
        !(plan.value.shapes && plan.value.shapes > 0)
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
        {languages.value.length > 1 && plan.value?.entities && (
          <div class="mt-2 flex items-center gap-2 text-sub">
            <span class="shrink-0 whitespace-nowrap text-ink-2">{S.rdfImport.nameLang}</span>
            <el-select
              modelValue={nameLang.value}
              size="small"
              class="w-36!"
              disabled={previewing.value || applying.value}
              data-testid="rdf-import-name-lang"
              onChange={(v: string) => changeLang(v)}
            >
              {languages.value.map(code => (
                <el-option key={code} value={code} label={S.rdfImport.langName(code)} />
              ))}
            </el-select>
          </div>
        )}
        {/* 没选文件时说清能导什么（用户 2026-12-15 点名要求——全站「不加说明文字」约定在这里的
            显式例外：用户走查时入口还在文库页，只有一个「选择文件」，看不出收的是 RDF
            还是文档；挪进设置页、标题改成「导入 RDF」以后这一句照样留着）。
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
            <p class="tabular-nums text-aux text-ink-2" data-testid="rdf-import-parsed">
              {S.rdfImport.parsed(plan.value.format, plan.value.triples)}
              {plan.value.named_graphs ? (
                <>
                  {" · "}
                  {S.rdfImport.namedGraphsN(plan.value.named_graphs)}
                </>
              ) : null}
              {plan.value.shapes ? (
                <>
                  {" · "}
                  {S.rdfImport.shapesN(plan.value.shapes)}
                </>
              ) : null}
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
          <ImportProgress row={tracked.data.value} percent={percent.value} />
        )}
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
      // 表格导入：用的哪套映射、多少行、哪些没导（各带前几条名单）
      const t = s.table;
      const m = props.row.mapping;
      if (t && m) {
        out.push({
          label: S.tableImport.mapping,
          value: [m.entity_type, m.name_column, m.sheet].filter(Boolean).join(" · ")
        });
        out.push({ label: S.tableImport.rows, value: String(t.rows) });
        const lists: Record<string, [string, string, number][]> = {
          value_mismatch: t.value_mismatches,
          object_ambiguous: t.object_ambiguous_cells,
          object_not_found: t.object_not_found_cells
        };
        for (const [key, n] of Object.entries(t.skipped)) {
          const cells = (lists[key] ?? [])
            .slice(0, 3)
            .map(([column, cell, row]) => S.tableImport.cell(column, cell, row));
          out.push({
            label: S.tableImport.reasons[key as keyof typeof S.tableImport.reasons],
            value: `×${n}${cells.length ? ` ${cells.join("；")}` : ""}`
          });
        }
      }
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
        const st = e.statements;
        if (st && st.replayed_live + st.replayed_retracted > 0) {
          out.push({
            label: S.rdfImport.statementCount,
            value: `${S.rdfImport.liveN(st.replayed_live)} · ${S.rdfImport.retractedN(
              st.replayed_retracted
            )}`
          });
        }
        if ((e.supersedes_unresolved ?? 0) > 0) {
          out.push({
            label: S.rdfImport.statementCount,
            value: S.rdfImport.supersedesUnresolved(e.supersedes_unresolved ?? 0)
          });
        }
      }
      // 约束形状与导入收尾那遍校验：新检出几条、结案几条
      if ((props.row.shapes ?? 0) > 0) {
        out.push({ label: S.rdfImport.shapes, value: String(props.row.shapes) });
      }
      const c = s.shacl;
      if (c?.ran && !c.error) {
        out.push({
          label: S.rdfImport.shaclRun,
          value: [
            S.rdfImport.violationsN(c.new),
            c.resolved > 0 ? S.rdfImport.closedN(c.resolved) : ""
          ]
            .filter(Boolean)
            .join(" · ")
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

/** 一条记录的详情（记录表每行都有）：谁什么时候导的 + 两部分的账 + 出了问题的名单 */
export const RdfImportDetailDialog = defineComponent({
  name: "RdfImportDetailDialog",
  props: { row: { type: Object as PropType<RdfImportView>, default: null } },
  emits: ["close"],
  setup(props, { emit }) {
    return () => (
      <UDialog
        open={!!props.row}
        {...{ "onUpdate:open": (o: boolean) => !o && emit("close") }}
        width="lg"
        closeLabel={S.ui.close}
        v-slots={{
          title: () => <span>{props.row?.filename ?? ""}</span>,
          description: () =>
            props.row
              ? S.rdfImport.by(
                  props.row.imported_by_name ?? "—",
                  localDateTime(props.row.imported_at)
                )
              : undefined,
          default: () => props.row && <DetailDialog row={props.row} />
        }}
      />
    );
  }
});

/** 「导入 RDF」的对话框，只有导入流程：选文件 → 预览 → 导入 → 看着它跑完。
 *  记录在设置页「数据导入」节的表格里；从那里点「重新导入」排出的新任务由 trackId
 *  带进来，打开就盯着它的进度。 */
export const RdfImportDialog = defineComponent({
  name: "RdfImportDialog",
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
          title: () => <span>{S.rdfImport.title}</span>,
          default: () => (
            <div class="max-h-[65vh] overflow-y-auto pr-1">
              <RdfImportPanel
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
