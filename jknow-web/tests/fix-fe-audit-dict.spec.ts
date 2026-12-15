// 活动台账的动作名词条覆盖（审查 C8）：kbset.auditActions 只有 14 个键时，
// 台账里大量动作直接显示内部标识（fact.confirm、mapping.decided…）。
// 这里把后端产线实际会写的动作名单冻结成本表（audit.record/recordOpt 的字面量、
// switch 拼接的 conflict 三支、Temporalservice 一族与 jobs 侧），
// 断言中英两份词典全量接住——新动作后端落地时这里会红，提醒补词条。
import { describe, it, expect } from "vitest";
import { en, zh } from "@/i18n/dicts/en";
import { zh as zhDict } from "@/i18n/dicts/zh";

/** 后端产线会写的动作全集（grep audit.record/recordOpt + switch 拼接 + 开发库
 *  audit_events 实证；document.upload / review.decided 只在历史行里出现，
 *  产线不再写，不进表——兜底显示原文） */
const ACTIONS = [
  "alignment.kind_word_decided",
  "alignment.materialized",
  "alignment.phrase_decided",
  "alignment.rule_decided",
  "competency_question.created",
  "conflict.close_old",
  "conflict.keep_both",
  "conflict.reject_new",
  "consistency.checked",
  "data_source.granted",
  "data_source.revoked",
  "defect.decided",
  "document.deleted",
  "document.purged",
  "document.restored",
  "entity.renamed",
  "entity.retyped",
  "errata.decided",
  "errata.reviewed",
  "fact.close",
  "fact.confirm",
  "fact.nod_confirmed",
  "fact.nod_rejected",
  "fact.reject",
  "fact.time_corrected",
  "graph.rebuild",
  "inference.materialized",
  "jobs.requeued",
  "kb.deleted",
  "kb.exported",
  "kb.member_removed",
  "kb.member_set",
  "kb.sparql",
  "kb.updated",
  "mapping.decided",
  "mapping.revised",
  "mapping.written",
  "merge.manual",
  "merge.revert",
  "mcp.tool_called",
  "ontology.imported",
  "ontology.refinement_approved",
  "ontology.types_resolved",
  "ontology.types_resolution_reverted",
  "ontology_proposal.adopted",
  "relation_type.created",
  "relation_type.deleted",
  "relation_type.reconciled",
  "relation_type.updated",
  "review.keep",
  "review.merge",
  "rule.created",
  "rule.deleted",
  "rule.updated",
  "source.created",
  "source.deleted",
  "source.re_extract",
  "source.updated",
  "token.issued",
  "token.revoked",
  "violation.decided"
];

describe("kbset.auditActions：后端动作全集有词条（审查 C8）", () => {
  it("英文表接住全部动作（含审查点名的六类）", () => {
    const table = en.kbset.auditActions as Record<string, string>;
    for (const a of ACTIONS) expect(table[a], a).toBeTruthy();
    // 审查点名的一批（当时直接显示内部标识）
    for (const a of [
      "fact.confirm",
      "fact.reject",
      "fact.time_corrected",
      "inference.materialized",
      "mapping.decided",
      "review.merge"
    ]) {
      expect(table[a], a).toBeTruthy();
    }
  });

  it("中文表接住全部动作，且与英文表键数一致", () => {
    const table = zhDict.kbset.auditActions as Record<string, string>;
    const enTable = en.kbset.auditActions as Record<string, string>;
    for (const a of ACTIONS) expect(table[a], a).toBeTruthy();
    expect(Object.keys(table).sort()).toEqual(Object.keys(enTable).sort());
  });

  it("词条不是键名原样（真翻译了）", () => {
    const table = zhDict.kbset.auditActions as Record<string, string>;
    for (const [k, v] of Object.entries(table)) expect(v).not.toBe(k);
  });
});
