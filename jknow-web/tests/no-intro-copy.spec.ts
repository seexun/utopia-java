/* 说明文案闸（2026-12-14 全站去除副标题 / 说明段之后立的约定；决定记录见
   docs/superpowers/specs/2026-12-14-no-intro-copy-design.md）：
   页面不写副标题、标题下的说明段、字段下的提示——界面一眼能操作，解释性的话进文档。
   文案只能经词典上屏，所以钉三处，各一道检查：
   ① 词典里不许有以 Hint / Note / Intro / Subtitle / Tip / Tips / Body 结尾的键——这类文案没处住；
   ② 任何组件都不许声明或传递 subtitle——页头件（PageHeader / ConfigPage）已经没有这个 prop；
   ③ 标题正下方不紧跟一段「灰色小字的纯词典文案」（走查截图红框那一种）。
   第 ③ 条是绊线不是证明：只认最典型的写法（2026-12-14 回放：改动前的 11 处里认出 9 处，
   现有代码零误报；放宽到「标题附近」会误报正常的小字标签，不取）。第 4 个用例是它自己的
   自检——正则悄悄失效比没有闸更糟。确有必要保留的，登记进 ALLOW 并写明理由。
   约定之外、用户点名要的两处（不在闸的识别范围内，记在这里免得被下一次清扫带走）：
   · 重建知识图谱的确认框——一句后果说明（会清掉什么）；
   · 「导入 RDF」对话框的空态（库设置 → 数据导入）——一句收什么文件（2026-12-15：光一个「选择文件」看不出能导什么）。 */
import { describe, it, expect } from "vitest";
import { readFileSync, readdirSync, statSync } from "node:fs";
import { join, resolve, relative } from "node:path";
import { zh } from "@/i18n/dicts/zh";

const root = resolve(__dirname, "..");

function walk(dir: string, exts: string[], out: string[] = []): string[] {
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    const st = statSync(p);
    if (st.isDirectory()) walk(p, exts, out);
    else if (exts.some(e => name.endsWith(e))) out.push(p);
  }
  return out;
}
const rel = (f: string) => relative(root, f).split("\\").join("/");

/* ---------- 第 ③ 条的写法识别 ---------- */
// 「灰」= 带淡色令牌；「小」= 小字号令牌。两个都要：空态卡那种正文号的灰字（text-body text-ink-2）不算说明段
const GREY = /\b(text-ink-2|text-ink-3|text-aux|text-sub)\b/;
const SMALL = /\b(text-sub|text-aux|text-ink-3)\b/;
// 纯词典文案：{{ S.a.b }} / {{ S.a.b(x) }} / {S.a.b} / {S.a.b(x)}——不带捕获组，组号见下
const LOOKUP = String.raw`(?:\{\{\s*S\.[\w.]+(?:\([^{}]*\))?\s*\}\}|\{\s*S\.[\w.]+(?:\([^{}]*\))?\s*\})`;
// 组 1 = 标题标签（h1–h3，或带 text-card-title / text-page / text-title 的 div）；
// 组 2 = 紧跟的 p|span|div；组 3 = 它的属性
const THEN_NOTE = String.raw`\s*<(p|span|div)\b([^>]*)>\s*` + LOOKUP + String.raw`\s*<\/\2>`;
const PATTERNS = [
  new RegExp(String.raw`<(h1|h2|h3)\b[^>]*>(?:(?!<\/\1>)[\s\S])*<\/\1>` + THEN_NOTE, "g"),
  new RegExp(
    String.raw`<div\b([^>]*\b(?:text-card-title|text-page|text-title)\b[^>]*)>(?:(?!<\/div>)[\s\S])*<\/div>` + THEN_NOTE,
    "g"
  )
];
/** 源码片段里的「标题下说明段」：返回每处的简写 */
function notesUnderHeadings(text: string): string[] {
  const out: string[] = [];
  for (const re of PATTERNS) {
    for (const m of text.matchAll(re)) {
      if (GREY.test(m[3]) && SMALL.test(m[3])) out.push(m[0].replace(/\s+/g, " ").slice(0, 120));
    }
  }
  return out;
}

describe("页面不写副标题与说明性文字", () => {
  it("词典里没有以 Hint / Note / Intro / Subtitle / Tip / Body 结尾的键", () => {
    const bad: string[] = [];
    (function scan(obj: unknown, prefix: string) {
      for (const [k, v] of Object.entries(obj as Record<string, unknown>)) {
        const key = prefix ? `${prefix}.${k}` : k;
        if (v && typeof v === "object") scan(v, key);
        else if (/(Hint|Note|Intro|Subtitle|Tips?|Body)$/.test(k)) bad.push(key);
      }
    })(zh, "");
    expect(bad).toEqual([]);
  });

  it("没有组件声明或传递 subtitle", () => {
    const offenders = walk(join(root, "src"), [".vue", ".ts", ".tsx"])
      .filter(f => /\bsubtitle\b/.test(readFileSync(f, "utf-8")))
      .map(rel);
    expect(offenders).toEqual([]);
  });

  it("标题正下方不紧跟一段灰色小字的纯词典文案", () => {
    // 例外：[文件名片段, 理由]。目前没有
    const ALLOW: Array<[RegExp, string]> = [];
    const offenders: string[] = [];
    for (const f of walk(join(root, "src"), [".vue", ".tsx"])) {
      const file = rel(f);
      if (ALLOW.some(([frag]) => frag.test(file))) continue;
      for (const hit of notesUnderHeadings(readFileSync(f, "utf-8"))) offenders.push(`${file}: ${hit}`);
    }
    expect(offenders).toEqual([]);
  });

  it("第 ③ 条自己认得出说明段（自检）", () => {
    const is = [
      // 模板：节标题下一段
      '<h2 class="text-card-title font-semibold text-ink">\n  {{ S.kbset.activity }}\n</h2>\n<p class="mt-1 text-sub text-ink-2">{{ S.kbset.activityHint }}</p>',
      // 模板：卡片头的第二行
      '<div class="min-w-0">\n  <div class="text-card-title font-semibold text-ink">\n    {{ S.kbset.cardIdentity }}\n  </div>\n  <div class="mt-0.5 text-sub text-ink-2">\n    {{ S.kbset.cardIdentityNote }}\n  </div>\n</div>',
      // TSX：面板标题下一段
      '<h1 class="min-w-0 break-words text-page font-extrabold text-ink">\n  {S.ontology.rulesTitle}\n</h1>\n<p class="mt-1 text-sub text-ink-2">{S.ontology.rulesHint}</p>',
      // TSX：带函数参数的词典文案
      '<h3 class="text-title">{S.x.title}</h3>\n<span class="text-aux text-ink-2">{S.x.note(3)}</span>'
    ];
    const isNot = [
      // 标题下的灰字是运行期的错误信息，不是词典文案
      '<h2 class="text-card-title">{{ S.x.title }}</h2>\n<p class="text-sub text-ink-2">{{ errorMessage }}</p>',
      // 标题下是空态卡：正文号的灰字
      '<h2 class="text-card-title">{{ S.x.title }}</h2>\n<div class="rounded-card border border-line bg-card p-8 text-center text-body text-ink-2">\n  {{ S.x.categoryEmpty }}\n</div>',
      // 标题下是数据行（带变量）
      '<p class="mb-6 text-sub text-ink-2">\n  {{ chunks.length }} {{ S.doc.sections }} · {{ size }} KB\n</p>',
      // 标题与那段之间隔着别的元素（不在本闸的识别范围内）
      '<div class="flex items-center justify-between gap-4">\n  <h1 class="text-page">{S.ontology.cases}</h1>\n  <LinkButton onClick={x}>{S.nav.refresh}</LinkButton>\n</div>\n<p class="mt-1 text-sub text-ink-2">{S.ontology.casesHint}</p>',
      // 字段标题下的字段提示（不紧跟标题元素）——由第 ① 条管
      '<div class="text-body font-bold text-ink">{{ S.x.tokenScope }}</div>\n<el-radio-group v-model="scope" />\n<div class="text-aux text-ink-2">{{ S.x.scopeHint }}</div>',
      // 加载 / 空态的小字
      '{loading && <p class="p-2 text-sub text-ink-2">{S.nav.loading}</p>}',
      '<PageHeader :title="S.x.title" />'
    ];
    for (const [i, text] of is.entries()) expect(notesUnderHeadings(text), `应认出 ${i}`).toHaveLength(1);
    for (const [i, text] of isNot.entries()) expect(notesUnderHeadings(text), `不该认 ${i}`).toEqual([]);
  });
});
