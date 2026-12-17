/* 本体版本面板：发布此刻的本体为一版、两版对比、恢复。
   一版 = 发布那一刻本体的 Turtle（类、关系、属性，含公理、定义域值域、时间语义、单位、
   数据类型），存在内容寻址的文件库里，面板上只有元数据。
   对比按身份对齐（导入来的按 IRI、本系统铸的按 key），逐项列出改了什么字段、从什么改成什么。
   恢复是导入式的：先出预览（新建 / 更新各几条），确认后走本体导入落库——只新建和更新，
   版本之后新增的项不删。发布与恢复要本体编辑权。 */
import { computed, defineComponent, ref } from "vue";
import { useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import {
  compareOntologyVersions,
  downloadOntologyVersion,
  ontologyRestorePreview,
  ontologyVersions,
  publishOntologyVersion,
  restoreOntologyVersion
} from "@/api/knowledge/versions";
import type { RdfDocFormat } from "@/api/knowledge/shacl";
import type { OntologyCompare, OntologyTermDiff, PlannedItem } from "@/api/knowledge/types";
import { S } from "@/i18n";
import { toast } from "@/domain/toast";
import { localDateTime } from "@/domain/ui";
import { UChip, Loading, type ChipTone } from "@/components/knowledge/kit";
import { UDialog, UFormDialog } from "@/components/knowledge/dialog";

const FORMATS: { value: RdfDocFormat; label: string }[] = [
  { value: "ttl", label: "Turtle" },
  { value: "nt", label: "N-Triples" },
  { value: "rdfxml", label: "RDF/XML" },
  { value: "jsonld", label: "JSON-LD" }
];
/** 对比里的「此刻的本体」 */
const CURRENT = "current";

/** 表头：与约束校验面板同一副样子 */
const TH = "border-b border-line px-4 py-3 text-left font-medium";
const TD = "px-4 py-3";
const ROW = "flex flex-wrap items-center gap-2 border-b border-line py-2 last:border-0";

function termTone(kind: string): ChipTone {
  return kind === "class" ? "info" : kind === "relation" ? "success" : "neutral";
}

export const VersionsPanel = defineComponent({
  name: "VersionsPanel",
  props: {
    kbId: { type: String, required: true },
    /** editor 起才有：发布、恢复（服务端另查功能权限） */
    canEdit: { type: Boolean, default: false }
  },
  setup(props) {
    const queryClient = useQueryClient();

    const versionsQ = useQuery({
      queryKey: computed(() => ["ontology-versions", props.kbId]),
      queryFn: () => ontologyVersions(props.kbId)
    });
    // 恢复改的是本体本身：本体页的类与关系、版本列表一起重来
    const refetch = () => {
      queryClient.invalidateQueries({ queryKey: ["ontology", props.kbId] });
      queryClient.invalidateQueries({ queryKey: ["ontology-versions", props.kbId] });
    };

    // ---- 发布 ----
    const publishOpen = ref(false);
    const note = ref("");
    const publish = useMutation({
      mutationFn: () => publishOntologyVersion(props.kbId, note.value.trim()),
      onSuccess: () => {
        publishOpen.value = false;
        refetch();
      },
      onError: (e: Error) => toast.error(e.message)
    });

    // ---- 下载 ----
    const format = ref<RdfDocFormat>("ttl");
    /** 正在下载的那一版：从按下到存盘前所有下载都禁用 */
    const downloading = ref<string | null>(null);
    async function download(id: string) {
      downloading.value = id;
      try {
        await downloadOntologyVersion(props.kbId, id, format.value);
      } catch {
        // 拒绝措辞 client 已经弹过
      }
      downloading.value = null;
    }

    // ---- 对比 ----
    const compareOpen = ref(false);
    const compareA = ref("");
    const compareB = ref(CURRENT);
    const compareQ = useQuery({
      queryKey: computed(() => [
        "ontology-versions",
        props.kbId,
        "compare",
        compareA.value,
        compareB.value
      ]),
      queryFn: () => compareOntologyVersions(props.kbId, compareA.value, compareB.value),
      enabled: computed(() => compareOpen.value && !!compareA.value && !!compareB.value)
    });
    function openCompare(v: { id: string }) {
      compareA.value = v.id;
      compareB.value = CURRENT;
      compareOpen.value = true;
    }

    // ---- 恢复 ----
    const restoreTarget = ref<{ id: string; ref: string } | null>(null);
    const previewQ = useQuery({
      queryKey: computed(() => [
        "ontology-versions",
        props.kbId,
        "restore",
        restoreTarget.value?.id ?? ""
      ]),
      queryFn: () => ontologyRestorePreview(props.kbId, restoreTarget.value!.id),
      enabled: computed(() => !!restoreTarget.value)
    });
    const restore = useMutation({
      mutationFn: (id: string) => restoreOntologyVersion(props.kbId, id),
      onSuccess: () => {
        restoreTarget.value = null;
        toast.success(S.ontology.versionRestoreDone);
        refetch();
      },
      onError: (e: Error) => toast.error(e.message)
    });
    /** 预览里的项：类、关系、属性并成一张名单。只列恢复会动的（新建、更新）——
        跳过的（内建属性「已对齐」）不列，也不进上面的数 */
    const planItems = computed<PlannedItem[]>(() => {
      const plan = previewQ.data.value;
      return plan
        ? [...plan.classes, ...plan.relations, ...plan.attributes].filter(
            i => i.disposition === "create" || i.disposition === "update"
          )
        : [];
    });
    const planCount = (disposition: string) =>
      planItems.value.filter(i => i.disposition === disposition).length;

    const kindName = (kind: string) =>
      S.ontology.versionKind[kind as keyof typeof S.ontology.versionKind];
    const fieldName = (f: string) =>
      S.ontology.versionField[f as keyof typeof S.ontology.versionField] ?? f;

    const renderTerm = (t: OntologyTermDiff, testid: string) => (
      <li class={ROW} data-testid={testid}>
        <UChip tone={termTone(t.kind)}>{kindName(t.kind)}</UChip>
        <span class="text-ink">{t.label || t.key}</span>
        <span class="font-mono text-sub text-ink-2">{t.key}</span>
      </li>
    );

    const renderDiff = (diff: OntologyCompare) => {
      if (diff.added.length + diff.removed.length + diff.changed.length === 0) {
        return <p class="text-sub text-ink-2">{S.ontology.versionNoDiff}</p>;
      }
      return (
        <div class="space-y-4" data-testid="version-diff">
          {diff.added.length > 0 && (
            <section data-testid="version-diff-added">
              <div class="mb-1 text-card-title font-semibold text-ink">
                {S.ontology.versionAdded(diff.added.length)}
              </div>
              <ul>{diff.added.map(t => renderTerm(t, "version-term-added"))}</ul>
            </section>
          )}
          {diff.removed.length > 0 && (
            <section data-testid="version-diff-removed">
              <div class="mb-1 text-card-title font-semibold text-ink">
                {S.ontology.versionRemoved(diff.removed.length)}
              </div>
              <ul>{diff.removed.map(t => renderTerm(t, "version-term-removed"))}</ul>
            </section>
          )}
          {diff.changed.length > 0 && (
            <section data-testid="version-diff-changed">
              <div class="mb-1 text-card-title font-semibold text-ink">
                {S.ontology.versionChanged(diff.changed.length)}
              </div>
              <ul>
                {diff.changed.map(t => (
                  <li class={ROW} data-testid="version-term-changed">
                    <div class="flex flex-wrap items-center gap-2">
                      <UChip tone={termTone(t.kind)}>{kindName(t.kind)}</UChip>
                      <span class="text-ink">{t.label || t.key}</span>
                      <span class="font-mono text-sub text-ink-2">{t.key}</span>
                    </div>
                    <ul class="mt-1 w-full space-y-0.5 text-sub">
                      {(t.changes ?? []).map(c => (
                        <li key={c.field} class="flex flex-wrap gap-1" data-testid="version-change">
                          <span class="text-ink-2">{fieldName(c.field)}</span>
                          <span class="text-ink-2">
                            {c.from || "—"} → {c.to || "—"}
                          </span>
                        </li>
                      ))}
                    </ul>
                  </li>
                ))}
              </ul>
            </section>
          )}
        </div>
      );
    };

    return () => {
      const rows = versionsQ.data.value ?? [];
      const options = [
        ...rows.map(v => ({ value: v.id, label: v.ref })),
        { value: CURRENT, label: S.ontology.versionCurrent }
      ];
      const created = planCount("create");
      const updated = planCount("update");
      return (
        <div class="space-y-4">
          <h1 class="mb-2 min-w-0 break-words text-page font-extrabold text-ink">
            {S.ontology.versionsTitle}
          </h1>

          {/* 标题行：左段发布一版，右段下载用的格式 */}
          <div class="flex flex-wrap items-center gap-2">
            <el-button
              type="primary"
              disabled={!props.canEdit || publish.isPending.value}
              loading={publish.isPending.value}
              data-testid="versions-publish"
              onClick={() => {
                note.value = "";
                publishOpen.value = true;
              }}
            >
              {S.ontology.versionPublish}
            </el-button>
            <el-select
              model-value={format.value}
              size="small"
              class="w-32!"
              data-testid="versions-format"
              onChange={(v: string) => (format.value = v as RdfDocFormat)}
            >
              {FORMATS.map(f => (
                <el-option key={f.value} value={f.value} label={f.label} />
              ))}
            </el-select>
          </div>

          {versionsQ.isLoading.value ? (
            <Loading />
          ) : rows.length === 0 ? (
            <p class="text-sub text-ink-2" data-testid="versions-empty">
              {S.ontology.versionsEmpty}
            </p>
          ) : (
            <div class="overflow-hidden rounded-card border border-line bg-card">
              <table class="w-full text-body" data-testid="versions-table">
                <thead>
                  <tr class="text-sub text-ink-2">
                    <th class={TH}>{S.ontology.versionColVersion}</th>
                    <th class={TH}>{S.ontology.versionColDesc}</th>
                    <th class={`${TH} text-right`}>{S.ontology.versionColScale}</th>
                    <th class={TH}>{S.ontology.versionColBy}</th>
                    <th class={TH}>{S.ontology.versionColAt}</th>
                    <th class={`${TH} text-right`} />
                  </tr>
                </thead>
                <tbody>
                  {rows.map(v => (
                    <tr
                      key={v.id}
                      class="border-b border-line last:border-0"
                      data-testid="version-row"
                      data-seq={v.seq}
                    >
                      <td class={`${TD} whitespace-nowrap font-medium text-ink`}>{v.ref}</td>
                      <td class={`${TD} max-w-72 truncate text-ink`} title={v.note}>
                        {v.note || "—"}
                      </td>
                      <td class={`${TD} whitespace-nowrap text-right tabular-nums text-ink-2`}>
                        {v.counts.classes} · {v.counts.relations} · {v.counts.attributes}
                      </td>
                      <td class={`${TD} whitespace-nowrap text-ink-2`}>{v.created_by_name ?? "—"}</td>
                      <td class={`${TD} whitespace-nowrap tabular-nums text-ink-2`}>
                        {localDateTime(v.created_at)}
                      </td>
                      <td class={`${TD} whitespace-nowrap text-right`}>
                        <el-button
                          link
                          type="primary"
                          disabled={downloading.value !== null}
                          data-testid="version-download"
                          onClick={() => download(v.id)}
                        >
                          {S.ontology.versionDownload}
                        </el-button>
                        <el-button
                          link
                          type="primary"
                          data-testid="version-compare"
                          onClick={() => openCompare(v)}
                        >
                          {S.ontology.versionCompare}
                        </el-button>
                        {props.canEdit && (
                          <el-button
                            link
                            type="primary"
                            disabled={restore.isPending.value}
                            data-testid="version-restore"
                            onClick={() => (restoreTarget.value = { id: v.id, ref: v.ref })}
                          >
                            {S.ontology.versionRestore}
                          </el-button>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}

          {publishOpen.value && (
            <UFormDialog
              title={S.ontology.versionPublish}
              closeLabel={S.ui.close}
              saveLabel={S.ontology.versionPublish}
              cancelLabel={S.ontology.cancel}
              width="sm"
              busy={publish.isPending.value}
              onSave={() => publish.mutate()}
              onCancel={() => (publishOpen.value = false)}
              v-slots={{
                default: () => (
                  <div class="form-row">
                    <div class="text-body font-bold text-ink">{S.ontology.versionDescLabel}</div>
                    <el-input
                      class="w-full"
                      type="textarea"
                      rows={3}
                      maxlength={500}
                      data-testid="versions-note"
                      modelValue={note.value}
                      {...{ "onUpdate:modelValue": (v: string) => (note.value = v) }}
                    />
                  </div>
                )
              }}
            />
          )}

          {compareOpen.value && (
            <UDialog
              open
              closeLabel={S.ui.close}
              width="lg"
              {...{ "onUpdate:open": (o: boolean) => !o && (compareOpen.value = false) }}
              v-slots={{
                title: () => <span>{S.ontology.versionCompareTitle}</span>,
                default: () => (
                  <div class="space-y-4">
                    <div class="flex flex-wrap items-center gap-2">
                      <span class="text-sub text-ink-2">{S.ontology.versionCompareFrom}</span>
                      <el-select
                        model-value={compareA.value}
                        size="small"
                        class="w-32!"
                        data-testid="version-compare-a"
                        onChange={(v: string) => (compareA.value = v)}
                      >
                        {options.map(o => (
                          <el-option key={o.value} value={o.value} label={o.label} />
                        ))}
                      </el-select>
                      <span class="text-sub text-ink-2">{S.ontology.versionCompareTo}</span>
                      <el-select
                        model-value={compareB.value}
                        size="small"
                        class="w-32!"
                        data-testid="version-compare-b"
                        onChange={(v: string) => (compareB.value = v)}
                      >
                        {options.map(o => (
                          <el-option key={o.value} value={o.value} label={o.label} />
                        ))}
                      </el-select>
                    </div>
                    {compareQ.isLoading.value ? <Loading /> : renderDiff(compareQ.data.value!)}
                  </div>
                ),
                footer: () => (
                  <el-button onClick={() => (compareOpen.value = false)}>{S.ui.close}</el-button>
                )
              }}
            />
          )}

          {restoreTarget.value && (
            <UFormDialog
              title={`${S.ontology.versionRestoreTitle} ${restoreTarget.value.ref}`}
              closeLabel={S.ui.close}
              saveLabel={S.ontology.versionRestore}
              cancelLabel={S.ontology.cancel}
              width="lg"
              canSave={created + updated > 0}
              busy={restore.isPending.value}
              onSave={() => restore.mutate(restoreTarget.value!.id)}
              onCancel={() => (restoreTarget.value = null)}
              v-slots={{
                default: () =>
                  previewQ.isLoading.value ? (
                    <Loading />
                  ) : (
                    <div data-testid="version-restore-plan">
                      <div class="mb-2 text-sub text-ink-2" data-testid="version-restore-counts">
                        {S.ontology.versionToCreate} {created} · {S.ontology.versionToUpdate} {updated}
                      </div>
                      <ul>
                        {planItems.value.map(i => (
                          <li
                            key={i.iri}
                            class={ROW}
                            data-testid="version-restore-item"
                            data-disposition={i.disposition}
                          >
                            <UChip tone={i.disposition === "create" ? "success" : "info"}>
                              {i.disposition === "create"
                                ? S.ontology.versionToCreate
                                : S.ontology.versionToUpdate}
                            </UChip>
                            <span class="font-mono text-ink">{i.key}</span>
                            <span class="text-sub text-ink-2">{i.label}</span>
                          </li>
                        ))}
                      </ul>
                    </div>
                  )
              }}
            />
          )}
        </div>
      );
    };
  }
});
