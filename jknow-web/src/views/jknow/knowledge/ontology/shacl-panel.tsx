/* 约束校验面板（SHACL）：形状随 RDF 导入进库，这一页对着默认图的快照跑校验、看结果。
   标题行：「校验」按钮 + 上次校验的时间与开着的数；右段是两份可下载的 RDF（形状文档 /
   校验报告）。下面两张表：形状文档（哪个文件、几个形状）与结果（按状态与严重度筛）。
   结果的规矩同公理违规：新检出的开着、这一轮没再检出的结案、人接受过的不再翻出来——
   所以「接受」只对待处理的行有。原生公理检查仍在审核页的「公理」一档，这里不重复列。 */
import { computed, defineComponent, ref } from "vue";
import { RouterLink } from "vue-router";
import { useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import {
  shaclAccept,
  shaclReportDoc,
  shaclResults,
  shaclShapesDoc,
  shaclSummary,
  shaclValidate,
  type RdfDocFormat
} from "@/api/knowledge/shacl";
import type { ShaclResult, ShaclSeverity, ShaclStatus } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { localDateTime } from "@/domain/ui";
import {
  UChip,
  UPager,
  USegmented,
  Loading,
  type ChipTone
} from "@/components/knowledge/kit";

const PAGE = 50;
const SEVERITIES: ShaclSeverity[] = ["violation", "warning", "info"];
const FORMATS: { value: RdfDocFormat; label: string }[] = [
  { value: "ttl", label: "Turtle" },
  { value: "nt", label: "N-Triples" },
  { value: "rdfxml", label: "RDF/XML" },
  { value: "jsonld", label: "JSON-LD" }
];

function tone(severity: ShaclSeverity): ChipTone {
  return severity === "violation" ? "danger" : severity === "warning" ? "warn" : "info";
}

/** 一个 IRI 的尾巴（# 或最后一个斜杠之后）：表里放得下，整个 IRI 在 title 里 */
function localName(iri: string | null): string {
  if (!iri) return "—";
  return iri.split(/[#/]/).pop() || iri;
}

/** 表头：与业务规则面板同一副样子 */
const TH = "border-b border-line px-4 py-3 text-left font-medium";

export const ShaclPanel = defineComponent({
  name: "ShaclPanel",
  props: {
    kbId: { type: String, required: true },
    /** editor 起才有：跑校验、接受一处（服务端另查功能权限） */
    canEdit: { type: Boolean, default: false }
  },
  setup(props) {
    const queryClient = useQueryClient();
    const status = ref<ShaclStatus>("open");
    const severity = ref<ShaclSeverity | null>(null);
    /** 0 基页号 */
    const page = ref(0);
    const format = ref<RdfDocFormat>("ttl");
    /** 正在下载的那一份（形状文档 / 校验报告）：从按下到存盘前两个按钮都禁用 */
    const downloading = ref<"shapes" | "report" | null>(null);

    const summaryQ = useQuery({
      queryKey: computed(() => ["shacl", props.kbId, "summary"]),
      queryFn: () => shaclSummary(props.kbId)
    });
    const resultsQ = useQuery({
      queryKey: computed(() => [
        "shacl",
        props.kbId,
        "results",
        status.value,
        severity.value,
        page.value
      ]),
      queryFn: () =>
        shaclResults(props.kbId, {
          status: status.value,
          severity: severity.value,
          limit: PAGE,
          offset: page.value * PAGE
        })
    });

    // 跑一遍与接受一处改的是同一批数据：概要的计数与结果表一起重来
    const refetch = () =>
      queryClient.invalidateQueries({ queryKey: ["shacl", props.kbId] });
    const run = useMutation({
      mutationFn: () => shaclValidate(props.kbId),
      onSuccess: refetch
    });
    const accept = useMutation({
      mutationFn: (id: string) => shaclAccept(props.kbId, id),
      onSuccess: refetch
    });

    async function download(what: "shapes" | "report") {
      downloading.value = what;
      try {
        await (what === "shapes"
          ? shaclShapesDoc(props.kbId, format.value)
          : shaclReportDoc(props.kbId, format.value));
      } catch {
        // 拒绝措辞 client 已经弹过
      }
      downloading.value = null;
    }

    /** 换筛选回第一页：停在第几页对另一批结果没有意义 */
    function filter(next: ShaclStatus, sev: ShaclSeverity | null) {
      status.value = next;
      severity.value = sev;
      page.value = 0;
    }

    /** 标题行左段那句：一遍都没跑过 / 没跑成的原因 / 上次的时间 + 开着的各几条 */
    const stateLine = (open: Record<string, number> | undefined) => {
      const state = summaryQ.data.value?.state ?? null;
      if (!state) return <span>{S.ontology.shaclNeverRun}</span>;
      if (state.error) {
        return <span class="text-danger">{S.ontology.shaclFailed(state.error)}</span>;
      }
      const violations = open?.violation ?? 0;
      const warnings = open?.warning ?? 0;
      const infos = open?.info ?? 0;
      return (
        <>
          <span>{S.ontology.shaclLastRun(localDateTime(state.validated_at ?? ""))}</span>
          {violations === 0 && warnings === 0 && infos === 0 ? (
            <UChip tone="success">{S.ontology.shaclConforms}</UChip>
          ) : (
            <>
              {violations > 0 && (
                <UChip tone="danger">{S.ontology.shaclOpenViolations(violations)}</UChip>
              )}
              {warnings > 0 && (
                <UChip tone="warn">{S.ontology.shaclOpenWarnings(warnings)}</UChip>
              )}
              {infos > 0 && <UChip tone="info">{S.ontology.shaclOpenInfos(infos)}</UChip>}
            </>
          )}
        </>
      );
    };

    return () => {
      const shapes = summaryQ.data.value?.shapes ?? [];
      const hasShapes = shapes.length > 0;
      const total = resultsQ.data.value?.total ?? 0;
      const rows = resultsQ.data.value?.items ?? [];
      return (
        <div class="space-y-4">
          <h1 class="mb-2 min-w-0 break-words text-page font-extrabold text-ink">
            {S.ontology.shaclTitle}
          </h1>

          {/* 标题行：左段跑校验与它的结果，右段两份可下载的 RDF */}
          <div class="flex flex-wrap items-center gap-2">
            {hasShapes ? (
              <>
                <el-button
                  type="primary"
                  disabled={!props.canEdit || run.isPending.value}
                  loading={run.isPending.value}
                  data-testid="shacl-validate"
                  onClick={() => run.mutate()}
                >
                  {S.ontology.shaclValidate}
                </el-button>
                <div
                  class="flex flex-wrap items-center gap-2 text-sub text-ink-2"
                  data-testid="shacl-state"
                >
                  {stateLine(summaryQ.data.value?.open)}
                </div>
              </>
            ) : (
              <span class="text-sub text-ink-2">{S.ontology.shaclNoShapes}</span>
            )}
            <div class="ml-auto flex items-center gap-2">
              <el-select
                model-value={format.value}
                size="small"
                class="w-32!"
                data-testid="shacl-format"
                onChange={(v: string) => (format.value = v as RdfDocFormat)}
              >
                {FORMATS.map(f => (
                  <el-option key={f.value} value={f.value} label={f.label} />
                ))}
              </el-select>
              <el-button
                disabled={downloading.value !== null}
                data-testid="shacl-download-shapes"
                onClick={() => download("shapes")}
              >
                {S.ontology.shaclShapesDoc}
              </el-button>
              <el-button
                disabled={downloading.value !== null}
                data-testid="shacl-download-report"
                onClick={() => download("report")}
              >
                {S.ontology.shaclReport}
              </el-button>
            </div>
          </div>

          {/* 形状文档：带形状的那几次导入 */}
          {hasShapes && (
            <div
              class="overflow-hidden rounded-card border border-line bg-card"
              data-testid="shacl-shapes"
            >
              <table class="w-full text-body">
                <thead>
                  <tr class="text-sub text-ink-2">
                    <th class={TH}>{S.ontology.shaclColFile}</th>
                    <th class={`${TH} text-right`}>{S.ontology.shaclColShapes}</th>
                  </tr>
                </thead>
                <tbody>
                  {shapes.map(s => (
                    <tr key={s.import_id} class="border-b border-line last:border-0">
                      <td class="w-full max-w-0 truncate px-4 py-3 text-ink" title={s.filename}>
                        {s.filename}
                      </td>
                      <td class="whitespace-nowrap px-4 py-3 text-right tabular-nums text-ink-2">
                        {s.count}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}

          {/* 结果：按状态与严重度筛 */}
          <div class="flex flex-wrap items-center gap-2">
            <USegmented
              size="sm"
              value={status.value}
              options={[
                { value: "open", label: S.ontology.shaclStatusOpen },
                { value: "accepted", label: S.ontology.shaclStatusAccepted },
                { value: "resolved", label: S.ontology.shaclStatusResolved }
              ]}
              onChange={(v: string) => filter(v as ShaclStatus, severity.value)}
            />
            <el-select
              model-value={severity.value ?? ""}
              size="small"
              class="w-36!"
              data-testid="shacl-severity"
              onChange={(v: string) => filter(status.value, v ? (v as ShaclSeverity) : null)}
            >
              <el-option value="" label={S.ontology.shaclSeverityAll} />
              {SEVERITIES.map(s => (
                <el-option key={s} value={s} label={S.ontology.shaclSeverity[s]} />
              ))}
            </el-select>
            <span class="ml-auto tabular-nums text-sub text-ink-2">{total}</span>
          </div>
          {resultsQ.isLoading.value ? (
            <Loading />
          ) : rows.length === 0 ? (
            <p class="text-sub text-ink-2">{S.ontology.shaclNoResults}</p>
          ) : (
            <div class="overflow-hidden rounded-card border border-line bg-card">
              <table class="w-full text-body" data-testid="shacl-results">
                <thead>
                  <tr class="text-sub text-ink-2">
                    <th class={TH}>{S.ontology.shaclColSeverity}</th>
                    <th class={TH}>{S.ontology.shaclColEntity}</th>
                    <th class={TH}>{S.ontology.shaclColPath}</th>
                    <th class={TH}>{S.ontology.shaclColMessage}</th>
                    <th class={TH}>{S.ontology.shaclColValue}</th>
                    <th class={`${TH} text-right`} />
                  </tr>
                </thead>
                <tbody>
                  {rows.map(r => {
                    // 焦点是库里的实体就点得过去（图谱页选中它）；不是的（字面量、库外的 IRI）只能看
                    const name = r.entity_name ?? localName(r.focus);
                    return (
                      <tr
                        key={r.id}
                        class="border-b border-line last:border-0"
                        data-testid="shacl-result"
                        data-severity={r.severity}
                        data-status={r.status}
                      >
                        <td class="px-4 py-3">
                          <UChip tone={tone(r.severity)}>
                            {S.ontology.shaclSeverity[r.severity]}
                          </UChip>
                        </td>
                        <td class="max-w-64 px-4 py-3">
                          {r.entity_id ? (
                            <RouterLink
                              to={{
                                path: `/kb/${props.kbId}/graph`,
                                query: { entity: r.entity_id }
                              }}
                              class="break-all text-ink hover:underline"
                              title={r.focus}
                            >
                              {name}
                            </RouterLink>
                          ) : (
                            <span class="break-all font-mono text-ink-2" title={r.focus}>
                              {name}
                            </span>
                          )}
                        </td>
                        <td class="px-4 py-3">
                          <span class="break-all font-mono text-sub text-ink-2" title={r.path ?? ""}>
                            {localName(r.path)}
                          </span>
                        </td>
                        <td class="max-w-96 break-words px-4 py-3 text-sub text-ink">
                          {r.message ?? ""}
                        </td>
                        <td
                          class="max-w-64 break-all px-4 py-3 text-sub text-ink-2"
                          title={r.value ?? ""}
                        >
                          {r.value_kind === "iri" ? localName(r.value) : (r.value ?? "—")}
                        </td>
                        <td class="whitespace-nowrap px-4 py-3 text-right">
                          {props.canEdit && r.status === "open" && (
                            <el-button
                              link
                              type="primary"
                              disabled={accept.isPending.value}
                              onClick={() => accept.mutate(r.id)}
                            >
                              {S.ontology.shaclAccept}
                            </el-button>
                          )}
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}
          <UPager
            total={total}
            pageSize={PAGE}
            page={page.value}
            onPage={(p: number) => (page.value = p)}
          />
        </div>
      );
    };
  }
});
