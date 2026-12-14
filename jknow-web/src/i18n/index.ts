// 界面语言：**看的人自己定**，不经过后端（旧仓 docs/decisions/0004 的同款决定）。
// 和暗色模式同类——并发上限那种设置描述的是部署，界面语言描述的是读者。
//
// 词典真源在 `./dicts/`（旧仓 web/src/i18n/ 原样搬运：en 定结构，zh 补中文）。
// 本文件只做三件事：解析语言、给出当前语言包 `S`、提供切换。
//
// **函数值条目**（如 `S.library.deletedWithFacts(n)`）保留为函数——旧词典里的
// 三元组/复数逻辑只有函数表达得了。所以取词一律走 `S`（与旧仓 React 页面逐行
// 同构，搬运零改写）：页面词典只有 `S` 这一个出口，没有翻译实例，也不投影出第二份键。
import { en, type Strings } from "./dicts/en";
import { zh } from "./dicts/zh";

export type { Strings };

export const LANGS = ["en", "zh"] as const;
export type Lang = (typeof LANGS)[number];

/** 语言自己的名字，永远不翻译——在切换器里，"中文"对看不懂英文的人才是路标 */
export const LANG_NAMES: Record<Lang, string> = { en: "English", zh: "中文" };

const BUNDLES: Record<Lang, Strings> = { en, zh };
const KEY = "utopia.lang";

function detect(): Lang {
  try {
    const saved = localStorage.getItem(KEY);
    if (saved && (LANGS as readonly string[]).includes(saved))
      return saved as Lang;
  } catch {
    // 隐私模式下 localStorage 会抛——回落到默认语言，别让首屏挂掉
  }
  // **不跟随浏览器语言**，默认中文（2026-11-09 产品决策：中文包已追平，
  // 主要用户为中文团队）。人自己选过的仍然作数（上面那段）
  return "zh";
}

export const lang: Lang = detect();

/** 当前语言包。模块加载时定一次——所以模块级常量（`const X = S.a.b`）也是对的 */
export const S: Strings = BUNDLES[lang];

/**
 * 切语言走整页重载，不是重挂载（与旧仓同一决定）。
 *
 * 页面里已经有一处在模块顶层求值（如规则编辑器的选项表），
 * 重挂载会让它们停在旧语言且**不报错**；重载让整个模块图重新求值，
 * 代价只是一次刷新——切语言一年也没几次。
 */
export function setLang(next: Lang) {
  if (next === lang) return;
  try {
    localStorage.setItem(KEY, next);
  } catch {
    // 存不下就只对本次会话生效，好过什么都不发生
  }
  location.reload();
}
