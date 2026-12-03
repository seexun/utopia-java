# 企业级主题收敛 实现计划

> **面向 AI 代理的工作者：** 必需子技能：使用 superpowers:subagent-driven-development（推荐）或 superpowers:executing-plans 逐任务实现此计划。步骤使用复选框（`- [ ]`）语法来跟踪进度。

**目标：** 按已批规格 `docs/superpowers/specs/2026-12-03-enterprise-theme-design.md` 落地四件套——语义三系换企业稳重基色、画布 #f0f2f5 分层（治白茫茫）、审核按钮主次归位、KPI 数字墨色+超限警示。

**架构：** 令牌双源（tokens.scss :root 运行时真源 + tailwind.css @theme 注册）**同批同值**改；Element Plus 经 `--el-color-*` 桥接自动联动零组件改动；组件层只动审核行卡按钮/tone、全局表头、滚动条。纯前端样式变更，后端零接触。

**技术栈：** Vue 3.5 + Element Plus 2.14 + Tailwind CSS 4（@theme 注册）+ SCSS tokens；vitest（`pnpm test` 基线 422）。

**前置状态：** dev 前端已在 24110（HMR 自动生效）、后端 19080、Docker 三容器——直接改文件即可验证。

---

## 文件结构（本计划全部改动面）

| 文件 | 职责 | 动作 |
|---|---|---|
| `jknow-web/src/style/tokens.scss` | 运行时令牌真源（:root + html.dark） | 改语义三系 12 值 + Element 桥接 20 值 + 暗态 6 值 + 画布/边框 2 值 |
| `jknow-web/src/style/tailwind.css` | Tailwind @theme 注册（双源副本） | 同步语义九值 + 画布/边框 2 值 |
| `jknow-web/src/layout/components/AppMain.vue` | 全局滚动条 | 轨道/滑块两值 |
| `jknow-web/src/views/jknow/knowledge/review/rows.tsx` | 审核行卡 | 确认升 primary ×3、驳回加 plain ×4、引用块加底 ×3 |
| `jknow-web/src/views/jknow/knowledge/review/overview.tsx` | KPI 条 | tone cls 三处 + 注释 |
| `jknow-web/src/assets/styles/ruoyi.scss` | 若依全局皮 | 表头硬编码 token 化 |
| `jknow-web/src/views/jknow/knowledge/mappings/index.vue` | 数据映射页 | 删页内表头重复定义 |

不改：主色全系、`--color-canvas`、墨色、`--cat-*`、侧栏/顶栏/tags、后端。

---

### 任务 1：语义三系换企业稳重基色（tokens.scss + tailwind.css 双源）

**文件：**
- 修改：`jknow-web/src/style/tokens.scss:18-26`（项目自有 9 值）
- 修改：`jknow-web/src/style/tokens.scss:63-92`（Element 桥接静态档 20 值）
- 修改：`jknow-web/src/style/tokens.scss:155-157,163-165`（html.dark 6 值）
- 修改：`jknow-web/src/style/tailwind.css:68-75`（@theme 九值同步）

- [ ] **步骤 1.1：tokens.scss 项目自有三系换值（L18-26）**

```scss
  --color-success: #2ba471;
  --color-success-soft: #eaf6f1;
  --color-success-text: #1d7a52;
  --color-warning: #e37318;
  --color-warning-soft: #fcf1e8;
  --color-warning-text: #a85410;
  --color-danger: #d54941;
  --color-danger-soft: #fbedec;
  --color-danger-text: #aa3a34;
```

- [ ] **步骤 1.2：tokens.scss Element 桥接静态档重算值替换（L63-92）**

light-N 按文件头公式（基色×(1-N/10)+白×N/10）、dark-2=基色×0.8，换入：

```scss
  --el-color-success: var(--color-success);
  --el-color-success-light-3: #6bbf9c;
  --el-color-success-light-5: #95d2b8;
  --el-color-success-light-7: #bfe4d4;
  --el-color-success-light-8: #d5ede3;
  --el-color-success-light-9: var(--color-success-soft);
  --el-color-success-dark-2: #22835a;

  --el-color-warning: var(--color-warning);
  --el-color-warning-light-3: #eb9d5d;
  --el-color-warning-light-5: #f1b98c;
  --el-color-warning-light-7: #f7d5ba;
  --el-color-warning-light-8: #f9e3d1;
  --el-color-warning-light-9: var(--color-warning-soft);
  --el-color-warning-dark-2: #b65c13;

  --el-color-danger: var(--color-danger);
  --el-color-error: var(--color-danger);
  --el-color-danger-light-3: #e2807a;
  --el-color-danger-light-5: #eaa4a0;
  --el-color-danger-light-7: #f2c8c6;
  --el-color-danger-light-8: #f7dbd9;
  --el-color-danger-light-9: var(--color-danger-soft);
  --el-color-danger-dark-2: #aa3a34;
  --el-color-error-light-3: #e2807a;
  --el-color-error-light-5: #eaa4a0;
  --el-color-error-light-7: #f2c8c6;
  --el-color-error-light-8: #f7dbd9;
  --el-color-error-light-9: var(--color-danger-soft);
  --el-color-error-dark-2: #aa3a34;
```

（var 引用行 L63/68/71/76/79/80/85/91 值不变，仅静态 hex 行替换。）

- [ ] **步骤 1.3：tokens.scss 暗态分支同基（L155-157 soft 三值 + L163-165 text 三值）**

```scss
  --color-success-soft: rgb(43 164 113 / 22%);
  --color-warning-soft: rgb(227 115 24 / 22%);
  --color-danger-soft: rgb(213 73 65 / 22%);
```

```scss
  --color-success-text: #6bbf9c;
  --color-warning-text: #eb9d5d;
  --color-danger-text: #e2807a;
```

（沿用既有规则「暗态 text 复用 light-3 档」；primary-text #93b4f5 不动。）

- [ ] **步骤 1.4：tailwind.css @theme 九值同步（L68-75，双源同批）**

```css
  --color-success: #2ba471;
  --color-success-soft: #eaf6f1;
  --color-success-text: #1d7a52;
  --color-warning: #e37318;
  --color-warning-soft: #fcf1e8;
  --color-warning-text: #a85410;
  --color-danger: #d54941;
  --color-danger-soft: #fbedec;
  --color-danger-text: #aa3a34;
```

- [ ] **步骤 1.5：双源一致性验证**

运行：
```bash
cd /d/workspace_com/jknow/jknow-web && LC_ALL=C grep -o "#d54941\|#e37318\|#2ba471\|#fbedec\|#fcf1e8\|#eaf6f1" src/style/tokens.scss src/style/tailwind.css | sort | uniq -c
```
预期：每个 hex 在两个文件各出现 ≥1 次（tokens.scss 里 danger 基色出现 2 次：自有 + 桥接 dark-2 是 #aa3a34 另算）；且 `grep -c "#ef4444\|#f59e0b\|#10b981" src/style/tokens.scss src/style/tailwind.css` 全部为 0。

- [ ] **步骤 1.6：测试基线**

运行：`cd /d/workspace_com/jknow/jknow-web && pnpm test`
预期：422 基线零退化（无样式断言 spec，全绿）。

- [ ] **步骤 1.7：Commit**

```bash
cd /d/workspace_com/jknow && git add jknow-web/src/style/tokens.scss jknow-web/src/style/tailwind.css && git commit -m "style(web): 语义三系换企业稳重基色——danger #ef4444→#d54941 / warning #f59e0b→#e37318 / success #10b981→#2ba471（含 soft/text + Element 桥接 20 档按公式重算 + 暗态同基 + tailwind.css 双源同批；规格 2026-12-03 §1.2-1.4）"
```

---

### 任务 2：画布分层 #f0f2f5（治白茫茫）

**文件：**
- 修改：`jknow-web/src/style/tokens.scss:28,32`
- 修改：`jknow-web/src/style/tailwind.css:80,82`
- 修改：`jknow-web/src/layout/components/AppMain.vue:116,120`

- [ ] **步骤 2.1：tokens.scss 画布与边框（L28、L32）**

```scss
  --color-bg: #f0f2f5;
```

```scss
  --color-border: #dde3ec;
```

（L29 的画布注释行、L30-31、`--el-bg-color-page: var(--color-bg)` 与 `--el-border-color: var(--color-border)` 桥接自动跟随；`--color-canvas` #ffffff 不动——图谱工作台纯白语义。）

- [ ] **步骤 2.2：tailwind.css @theme 同步（L80、L82）**

```css
  --color-bg: #f0f2f5;
```

```css
  --color-border: #dde3ec;
```

- [ ] **步骤 2.3：AppMain.vue 滚动条协调（L116、L120）**

```css
::-webkit-scrollbar-track {
  background-color: #e8ebf0;
}
```

```css
::-webkit-scrollbar-thumb {
  background-color: #c8ced8;
  border-radius: 3px;
}
```

- [ ] **步骤 2.4：截图验证画布分层**

新建 `.playwright-cli/theme-shot.mjs`（复用仓库现成 playwright 登录模式：captchaImage → docker exec redis 解码 → 登录存 token → goto 页面）：

```js
/* 主题截图：用法 node theme-shot.mjs <路径> <输出.png> [dark] */
import { execSync } from "node:child_process";
import { chromium } from "playwright";
const [, , PATH = "/jknow/knowledge/review", OUT = "theme-shot.png", MODE] = process.argv;
const BASE = "http://localhost:24110";
const cap = await (await fetch("http://localhost:19080/captchaImage")).json();
const raw = execSync("docker exec jknow-redis-1 redis-cli GET captcha_codes:" + cap.uuid, { encoding: "utf8" });
const m = /(\d+)\s*=/.exec(raw) || /(\d+)/.exec(raw);
const login = await (await fetch("http://localhost:19080/login", { method: "post", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ username: "admin", password: "admin123", code: m[1], uuid: cap.uuid }) })).json();
const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width: 1600, height: 900 } });
if (MODE === "dark") await page.emulateMedia({ colorScheme: "dark" });
await page.goto(BASE + "/login");
await page.evaluate((t) => { localStorage.setItem("Admin-Token", t); }, login.token);
await page.goto(BASE + PATH, { waitUntil: "networkidle" });
await page.waitForTimeout(1500);
await page.screenshot({ path: OUT, fullPage: false });
await browser.close();
console.log("saved", OUT);
```

（登录后 token 存储键以 `jknow-web/src/utils/auth.ts` 实际为准——若非 `Admin-Token`，跑 `LC_ALL=C grep -rn "Token" src/utils/auth.ts | head -5` 核对后替换。）

运行：
```bash
cd /d/workspace_com/jknow/.playwright-cli && node theme-shot.mjs /jknow/knowledge/review t2-canvas-after.png
```
预期：内容区画布呈浅灰 #f0f2f5、白卡片明显浮起、侧栏/顶栏仍白。肉眼核对后把图拖进视觉伴侣 content 目录终验。

- [ ] **步骤 2.5：Commit**

```bash
cd /d/workspace_com/jknow && git add jknow-web/src/style/tokens.scss jknow-web/src/style/tailwind.css jknow-web/src/layout/components/AppMain.vue && git commit -m "style(web): 画布分层治白茫茫——--color-bg #fcfcfd→#f0f2f5 经典企业灰（用户甲方案拍板）、边框 #e5eaf0→#dde3ec 加深半档、滚动条轨道/滑块同系；图谱画布 --color-canvas 纯白不动（规格 §1.1）"
```

---

### 任务 3：审核操作对归位 + KPI 墨色

**文件：**
- 修改：`jknow-web/src/views/jknow/knowledge/review/rows.tsx:323-334,407-419,560-604`
- 修改：`jknow-web/src/views/jknow/knowledge/review/overview.tsx:153,184-197`

- [ ] **步骤 3.1：PendingFactRow 确认升 primary（rows.tsx L323）**

```tsx
              <el-button
                type="primary"
                size="small"
                disabled={props.busy}
                onClick={() => emit("confirm")}
              >
                {S.review.confirm}
              </el-button>
```

- [ ] **步骤 3.2：PendingFactRow 驳回加 plain（L329）**

```tsx
              <el-button
                type="danger"
                plain
                size="small"
                disabled={props.busy}
                onClick={() => emit("reject")}
              >
                {S.review.reject}
              </el-button>
```

- [ ] **步骤 3.3：FactRow（低置信）同样处理（L407-419）**

确认按钮（L408）加 `type="primary"`，驳回按钮（L414）`type="danger"` 下加 `plain`，写法同步骤 3.1/3.2。

- [ ] **步骤 3.4：FactRow 关闭事实按钮保持 default（L487-501，不改）**

closeFact 是中性历史操作，不升 primary——此步是确认不动项，仅核对无误。

- [ ] **步骤 3.5：ConflictCard 三档归位（L565-604）**

- keepBoth（L565，「保留两条」中性）：**不改**
- close 按钮（L587，emit `resolve,"close"` = 采纳新并关闭旧，冲突卡主操作）：加 `type="primary"`（规格 §2.1「采纳类→primary」原则的应用）
- rejectNew（L599）：`type="danger"` 下加 `plain`

- [ ] **步骤 3.6：KPI tone 重映射（overview.tsx）**

L153 注释更新：

```tsx
/** KPI 概览条：四个数一行扫完。常规计数墨色，超限才给警示（红=稀缺告警资源） */
```

L184-186 待我处理恒墨：

```tsx
        {
          value: waitingTotal,
          label: S.review.kpiWaiting,
          cls: "text-ink"
        },
```

L188-192 最久等待 danger→warning（阈值 14 不变）：

```tsx
        {
          value: oldest,
          label: S.review.kpiOldest,
          cls: oldest >= 14 ? "text-warning" : "text-ink"
        },
```

L193-197 超14天队列保持 `text-danger` 不变（红色唯一保留位）。

- [ ] **步骤 3.7：截图验证**

```bash
cd /d/workspace_com/jknow/.playwright-cli && node theme-shot.mjs /jknow/knowledge/review t2-buttons-kpi-after.png
```
预期：确认=实底蓝、驳回=浅红底红字；KPI「16/5」墨、「25（若≥14）」琥珀、「8（若>0）」红。`text-warning` utility 由 @theme 的 `--color-warning` 注册自动生成，若类未生效（截图仍黑字）则查 `src/style/tailwind.css` @theme 是否被任务 1 改漏。

- [ ] **步骤 3.8：测试基线 + Commit**

```bash
cd /d/workspace_com/jknow/jknow-web && pnpm test && cd /d/workspace_com/jknow && git add jknow-web/src/views/jknow/knowledge/review/rows.tsx jknow-web/src/views/jknow/knowledge/review/overview.tsx && git commit -m "style(web): 审核操作对归位——确认升实底主色、驳回降浅红 plain、冲突卡三档（采纳 primary/保留 default/驳回 plain）+ KPI 数字墨色、最久等待超14天转琥珀、红色只留超14天队列一处（用户走查：主操作弱于破坏操作/红色泛用；规格 §2.1-2.2）"
```

---

### 任务 4：全局表头收敛 + 引用块底色

**文件：**
- 修改：`jknow-web/src/assets/styles/ruoyi.scss:85-94`
- 修改：`jknow-web/src/views/jknow/knowledge/mappings/index.vue:796-806`
- 修改：`jknow-web/src/views/jknow/knowledge/review/rows.tsx:273,401-403,470`

- [ ] **步骤 4.1：ruoyi.scss 表头 token 化（L85-94）**

```scss
.el-table {
  .el-table__header-wrapper, .el-table__fixed-header-wrapper {
    th {
      word-break: break-word;
      background-color: var(--color-fill, #f1f5f9) !important;
      color: var(--color-ink, #515a6e);
      height: 40px !important;
      font-size: 13px;
    }
  }
  .el-table__body-wrapper {
    .el-button [class*="el-icon-"] + span {
      margin-left: 1px;
    }
  }
}
```

（--color-fill = var(--color-neutral-soft)，亮 #f1f5f9 / 暗 #262626 自动跟随；html.dark 下此规则同样生效因为变量引用。）

- [ ] **步骤 4.2：mappings 页删页内重复定义（L796-806）**

删除整个 `:deep(.map-defs-table th.el-table__cell)` 规则块（背景/字色已由全局覆盖），保留 `.map-defs-table` 字号与 `td` 行高两条。删后注释行改为：

```scss
/* 表格：表头走全局 ruoyi.scss 皮（var(--color-fill)），此处只管字号与行高 */
:deep(.map-defs-table) {
  font-size: 13px;
}
:deep(.map-defs-table td.el-table__cell) {
  padding-top: 10px;
  padding-bottom: 10px;
}
```

- [ ] **步骤 4.3：rows.tsx 引用块三处加底色**

L273（PendingFactRow）：

```tsx
          <p class="rounded bg-fill px-2 py-1 text-sub italic text-ink-2">“{sentence(f.quote)}”</p>
```

L401-403（FactRow line-clamp 变体）：

```tsx
          <p class="mt-2 line-clamp-2 rounded bg-fill px-2 py-1 text-sub italic text-ink-2">
            “{fact.quote}”
          </p>
```

L470（FactRow 无截断变体）：

```tsx
          <p class="mt-2 rounded bg-fill px-2 py-1 text-sub italic text-ink-2">“{fact.quote}”</p>
```

（bg-fill utility 由 @theme 的 --color-fill 注册生成，暗态自动跟随。）

- [ ] **步骤 4.4：截图验证**

```bash
cd /d/workspace_com/jknow/jknow-web && pnpm test && cd /d/workspace_com/jknow/.playwright-cli && node theme-shot.mjs /jknow/knowledge/mappings t2-table-after.png && node theme-shot.mjs /jknow/knowledge/review t2-quote-after.png
```
预期：映射页表头浅灰与改前一致（视觉无回归，只是来源收敛）；审核卡引文出现圆角浅灰底。

- [ ] **步骤 4.5：Commit**

```bash
cd /d/workspace_com/jknow && git add jknow-web/src/assets/styles/ruoyi.scss jknow-web/src/views/jknow/knowledge/mappings/index.vue jknow-web/src/views/jknow/knowledge/review/rows.tsx && git commit -m "style(web): 全局表头 token 化（#f8f8f9→var(--color-fill)，映射页页内重复定义收敛删除）+ 审核引文块浅灰底呼吸层次（暗态自动跟随；规格 §2.3）"
```

---

### 任务 5：回归走查 + 终验

**文件：**
- 创建：`.playwright-cli/t2-*-after.png`（任务 2-4 已产出）
- 创建：视觉伴侣 `content/impl-final.html`（前后对比图）

- [ ] **步骤 5.1：五页亮暗截图**

```bash
cd /d/workspace_com/jknow/.playwright-cli
node theme-shot.mjs /jknow/knowledge/review t5-review-light.png
node theme-shot.mjs /jknow/knowledge/review t5-review-dark.png dark
node theme-shot.mjs /jknow/knowledge/docs t5-docs-light.png
node theme-shot.mjs /jknow/knowledge/mappings t5-mappings-light.png
node theme-shot.mjs /jknow/knowledge/graph t5-graph-light.png
node theme-shot.mjs /login t5-login-light.png
```

暗色截图若 emulateMedia 不够（项目暗色是 html.dark 类开关），改为 evaluate 里 `document.documentElement.classList.add("dark")` 后再截。

- [ ] **步骤 5.2：走查断言清单（逐条过）**

1. 审核页：KPI 16/5 墨色、25 琥珀（≥14 时）、8 红；确认实底蓝、驳回浅红
2. 审核页引文块圆角浅灰底
3. 画布 #f0f2f5、白卡浮起、侧栏/顶栏/tags 白
4. 映射页表头浅灰（与改前观感一致）
5. 图谱画布仍纯白（--color-canvas 未动）
6. 登录页画布正常（消费 --color-bg，无对比度突兀）
7. 暗色全站：soft 徽章字可读（≥4.5:1 契约），语义三系无刺眼
8. 无处残留亮红 #ef4444 / #f59e0b / #10b981（grep 已在任务 1 断言）

发现回归当场修（修在对应任务文件，追加 fix commit）。

- [ ] **步骤 5.3：对比度实测（暗态 soft 徽章）**

用浏览器 DevTools 取样或写 evaluate 脚本读取 `getComputedStyle` 的 `--color-danger-text` 对 `--color-danger-soft` 实际渲染底色，按 WCAG 公式算比值；预期 ≥4.5:1（亮态 5.4/4.8/4.8 已在设计期实算）。

- [ ] **步骤 5.4：pnpm test 终验**

```bash
cd /d/workspace_com/jknow/jknow-web && pnpm test
```
预期：422 基线全绿。

- [ ] **步骤 5.5：视觉伴侣终验图 + Commit**

写 `impl-final.html`（改动前后并排 split 视图，引用任务 2-5 截图文件名）到伴侣 content 目录，请用户终验。用户点头后：

```bash
cd /d/workspace_com/jknow && git status --short && git log --oneline -5
```
预期：工作区干净、四个 style commit 在案。计划执行完毕。
