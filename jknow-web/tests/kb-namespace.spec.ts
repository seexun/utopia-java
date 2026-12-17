/* 库设置「常规」里的命名空间卡：地址 + 前缀表，一个保存只送自己那两项。
   整页挂载要桩的接口太多：前缀表的行 ↔ 提交对象、与「改没改」的判定是纯函数，直接测；
   卡的接线（字段、添加 / 移除、保存送什么）用源码文本钉住。 */
import { describe, it, expect } from "vitest";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import {
  namespaceChanged,
  prefixesPayload,
  rowsOf,
  type PrefixRow
} from "@/views/jknow/knowledge/kb-settings/namespace-form";

const row = (prefix: string, iri: string): PrefixRow => ({ prefix, iri });

describe("库设置的命名空间卡", () => {
  it("前缀表的行并成提交对象：没填前缀名的行不算，两头的空白去掉", () => {
    expect(
      prefixesPayload([row("  ex ", " http://ex# "), row("", "http://nowhere#"), row("corp", "urn:c:")])
    ).toEqual({ ex: "http://ex#", corp: "urn:c:" });
    expect(prefixesPayload([])).toEqual({});
  });

  it("库里的前缀对象读回来是按键排好序的行", () => {
    expect(rowsOf({ zeta: "urn:z:", ex: "http://ex#" })).toEqual([
      row("ex", "http://ex#"),
      row("zeta", "urn:z:")
    ]);
    expect(rowsOf(undefined)).toEqual([]);
  });

  it("行序不同不算改过；地址或前缀表有一样与库里存的不一样才算", () => {
    const saved = { base_iri: "https://kb.example.org", prefixes: { ex: "http://ex#", my: "urn:m:" } };
    expect(namespaceChanged("https://kb.example.org", [row("my", "urn:m:"), row("ex", "http://ex#")], saved)).toBe(false);
    expect(namespaceChanged("https://kb.example.org/", [row("my", "urn:m:"), row("ex", "http://ex#")], saved)).toBe(true);
    expect(namespaceChanged("https://kb.example.org", [row("ex", "http://ex#"), row("my", "urn:other:")], saved)).toBe(true);
    expect(namespaceChanged("https://kb.example.org", [row("ex", "http://ex#")], saved)).toBe(true);
    // 没填完的行不算：加了一行空行不算改过
    expect(namespaceChanged("https://kb.example.org", [row("my", "urn:m:"), row("ex", "http://ex#"), row("", "")], saved)).toBe(false);
    // 还没配过的库：两项都是空的
    expect(namespaceChanged("", [], {})).toBe(false);
  });

  it("卡接在常规一节：地址、前缀表、添加 / 移除，保存只送自己那两项", () => {
    const source = readFileSync(
      join(__dirname, "../src/views/jknow/knowledge/kb-settings/index.vue"),
      "utf-8"
    );
    expect(source).toContain('data-testid="kb-namespace-card"');
    expect(source).toContain('data-testid="kb-base-iri"');
    expect(source).toContain('data-testid="kb-prefix-add"');
    expect(source).toContain('data-testid="kb-prefix-remove"');
    expect(source).toContain("save('namespace', {");
    expect(source).toContain("base_iri: baseIri.trim()");
    expect(source).toContain("prefixes: prefixesPayload(prefixRows)");
    // 保存按钮看的是这一卡自己的「改没改」
    expect(source).toContain(':disabled="!namespaceDirty || saving"');
    expect(source).toContain("namespaceChanged(baseIri.value, prefixRows.value");
  });
});
