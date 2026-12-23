// 丢弃原因码的词条覆盖：文库页的丢弃弹窗按后端的原因码查文案，词典里没有的就直接显示
// 英文码。13 个原因码里曾有 4 个一直没配中文（value_not_in_quote、name_not_in_text、
// name_claimed_by_another、object_undeclared），正是这样漏掉的。
//
// 这里不冻结一份名单，直接读后端 ExtractionDropsService.Reason 的字面量：那个类头注写着
// 「前端按这个查文案，所以是稳定契约」，两边本该一一对应。后端加一个原因码，这里就红。
import { describe, expect, it } from "vitest";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { zh } from "@/i18n/dicts/zh";

const SERVICE = resolve(
  __dirname,
  "../../jknow-store/src/main/java/tech/seexun/jknow/store/ExtractionDropsService.java"
);

/** Reason 里每个原因码的字面量（public static final String X = "..."） */
function backendReasons(): string[] {
  const source = readFileSync(SERVICE, "utf-8");
  return [...source.matchAll(/public static final String [A-Z_]+ = "([a-z_]+)";/g)].map(
    m => m[1]
  );
}

describe("丢弃原因码的词条", () => {
  it("后端的每个原因码在词典里都有文案，词典里也没有后端已经不发的原因码", () => {
    const reasons = backendReasons();
    // 读的是一份真源：文件挪了或格式变了，先在这里炸，别让它悄悄变成空名单全绿
    expect(reasons.length).toBeGreaterThanOrEqual(14);
    const labels = zh.library.dropReason;
    for (const reason of reasons) {
      expect(labels[reason as keyof typeof labels], reason).toBeTruthy();
    }
    expect(Object.keys(labels).sort()).toEqual([...reasons].sort());
  });

  it("文案是给人看的话，不是原因码本身", () => {
    const labels = zh.library.dropReason;
    for (const label of Object.values(labels)) {
      expect(/^[a-z_]+$/.test(label), label).toBe(false);
    }
  });
});
