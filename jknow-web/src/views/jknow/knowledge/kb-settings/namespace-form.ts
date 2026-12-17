/* 库设置「常规」里的命名空间卡：前缀表的行 ↔ 提交对象，与「改没改」的判定。
   前缀表按行编辑（前缀名、IRI），保存时并成对象；比较时两边都按「前缀=IRI」排序后再比，
   行序不同不算改过。 */
export interface PrefixRow {
  prefix: string;
  iri: string;
}

/** 库行上的前缀对象 → 行（按键排序，读回来稳定） */
export function rowsOf(prefixes: Record<string, string> | null | undefined): PrefixRow[] {
  return Object.entries(prefixes ?? {})
    .sort(([a], [b]) => a.localeCompare(b))
    .map(([prefix, iri]) => ({ prefix, iri }));
}

/** 前缀表的提交形状：没填前缀名的行不算 */
export function prefixesPayload(rows: PrefixRow[]): Record<string, string> {
  const out: Record<string, string> = {};
  for (const row of rows) {
    const prefix = row.prefix.trim();
    if (prefix) out[prefix] = row.iri.trim();
  }
  return out;
}

/** 前缀表的比较形状：键值对排序后连成一段 */
export function prefixText(prefixes: Record<string, string> | null | undefined): string {
  return Object.entries(prefixes ?? {})
    .map(([p, i]) => `${p}=${i}`)
    .sort()
    .join("\n");
}

/** 地址或前缀表有一样与库里存的不一样，就是改过 */
export function namespaceChanged(
  base: string,
  rows: PrefixRow[],
  saved: { base_iri?: string | null; prefixes?: Record<string, string> | null }
): boolean {
  return (
    base.trim() !== (saved.base_iri ?? "") ||
    prefixText(prefixesPayload(rows)) !== prefixText(saved.prefixes)
  );
}
