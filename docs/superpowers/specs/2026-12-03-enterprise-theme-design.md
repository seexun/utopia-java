# 企业级主题收敛设计：画布分层 + 语义稳重板 + 按钮归位

- 日期：2026-12-03
- 状态：已批准（设计四节经用户确认，2026-12-03 终端拍板）
- 决策记录：主色**维持 #2563eb**（用户拍板，C 换企业蓝选项否决）；画布选**甲（#f0f2f5 经典企业灰）**（视觉伴侣三方案中用户点选）；按钮主次归位与 KPI 墨色方案在整页对照示例中过目未提出异议。
- 视觉伴侣选型存档：`.superpowers/brainstorm/21864-1796266952/content/`（problems / full-system / whiteness 三屏）。

## 修订记录（2026-12-03 终审收口）

执行期发现并修正的规格缺口（实现已按此落地）：

- §1.6 原写「双源」，实为**三源**：`utopia.scss` 的 `.knowledge-page` 作用域块也声明 EP 语义桥接（第三源），已补记。
- EP `dark/css-vars.css` 在暗态以 `html.dark`（0,1,1）重声明语义基色，压过 tokens.scss `:root`（0,1,0）的桥接——tokens.scss 的 `html.dark` 块须重申基色桥接，否则暗态下 `.knowledge-page` 之外的壳层回退 EP 旧色板（终审 C1）。
- §1.4 的对比度契约原算的是 text 档对 soft，但 EP plain/text/link 按钮默认文字走主色档（对 soft 3.79 不达标）——需在 `variables.module.scss` 显式覆盖按钮变量。
- plain 按钮的悬停/按下态 EP 默认变实底（字白、底回落 dark-2），与「红色回归稀缺」目标相悖——按钮变量覆盖须含 hover/active 态。

## 0 背景与问题

用户走查（2026-12-03 审核页截图 + 伴侣问题板）定位四个问题：

1. **动作按钮权重倒置**（最刺眼）：审核卡「确认」= 灰边 default，「驳回」= 实底红 `type="danger"`（`rows.tsx` 四处）——主操作弱于破坏操作，误点风险高。
2. **语义红泛用**：同屏 KPI 红数字 ×2 + 实底红按钮 ×N + 角标红，红色失去告警稀缺性。
3. **白茫茫**：画布 `--color-bg: #fcfcfd` 与卡面 `#ffffff` 明度差 ≈1%，肉眼不可分，五个面（侧栏/顶栏/tags/卡/画布）全靠 1px 细边框硬撑。
4. **色板气质**：Tailwind 500 系（#ef4444/#f59e0b/#10b981）偏「互联网鲜」，与国内企业级稳重认知（TDesign/Arco 系压暗半档）有气质差。

**已做对的（不动）**：tokens.scss 单源 + Element Plus 全量桥接（无第二蓝残留，旧 #409EFF 缓存已在 settings.ts 归一化）；全站零硬编码色纪律；浅色侧栏+主色选中态骨架。

## 1 令牌层（`src/style/tokens.scss` 一处，全站联动）

### 1.1 画布与边框

| Token | 现值 | 新值 | 推导 |
|---|---|---|---|
| `--color-bg` | `#fcfcfd` | **`#f0f2f5`** | 经典企业灰画布（antd/若依生态通行值）；`--el-bg-color-page` 桥接自动跟随 |
| `--color-border` | `#e5eaf0` | **`#dde3ec`** | 画布变灰后原边框对比不足，加深半档（slate 系） |
| 滚动条轨道（AppMain.vue） | `#f1f1f1` | `#e8ebf0` | 与新画布协调 |
| 滚动条滑块（AppMain.vue） | `#c0c0c0` | `#c8ced8` | 同上同系 |

### 1.2 语义三系换基（企业稳重系）

色值推导规则沿用文件头既有公式：`light-N = 基色×(1-N/10) + 白×N/10`，`dark-2 = 基色×0.8`；`soft = light-9`；`text` 手调至对 soft 洗底 ≥4.5:1（实算见 1.4）。

| 系 | 基色 | soft（=light-9） | text | Element light-3 / light-5 / light-7 / light-8 / dark-2 |
|---|---|---|---|---|
| danger | `#ef4444` → **`#d54941`** | `#fef2f2` → **`#fbedec`** | `#b91c1c` → **`#aa3a34`** | `#f47c7c→#e2807a` / `#f7a2a2→#eaa4a0` / `#fac7c7→#f2c8c6` / `#fcdada→#f7dbd9` / `#bf3636→#aa3a34` |
| warning | `#f59e0b` → **`#e37318`** | `#fffbeb` → **`#fcf1e8`** | `#b45309` → **`#a85410`** | `#f8bb54→#eb9d5d` / `#facf85→#f1b98c` / `#fce2b6→#f7d5ba` / `#fdecce→#f9e3d1` / `#c47e09→#b65c13` |
| success | `#10b981` → **`#2ba471`** | `#ecfdf5` → **`#eaf6f1`** | `#047857` → **`#1d7a52`** | `#58cea7→#6bbf9c` / `#88dcc0→#95d2b8` / `#b7ead9→#bfe4d4` / `#cff1e6→#d5ede3` / `#0d9467→#22835a` |

`--el-color-error` 全系与 danger 同步（现有桥接关系不变，改 danger 值即联动）。

### 1.6 多源同步（tailwind.css @theme + utopia.scss 知识页作用域块）

项目令牌是**有意的同名多源**，三处同批同值落地：

- `tokens.scss :root`（无 @layer，级联压过）为运行时真源；
- `src/style/tailwind.css` 的 `@theme` 块管 Tailwind utility 注册，注释已约定「同名双源，两处都要覆盖」：
  - `@theme` 语义九值（L68-75）：success/warning/danger 各 base/soft/text
  - `@theme` 面值（L80/L82）：`--color-bg`、`--color-border`
  - `@theme` 的 `--color-fill`（=var(--color-neutral-soft) 引用）自动跟随，无需改
- `utopia.scss` 的 `.knowledge-page` 作用域块（语义四行 `--el-color-success/warning/danger/error` 改引 `var(--color-*)`）：存在理由是把 EP 语义变量限定在知识页子树、不污染若依原生页（挂 html:root 会把系统管理/监控页一并重涂）；其中性色部分早已 token 化，本次语义四行补齐。

**暗态接管机制**：EP `dark/css-vars.css` 以 `html.dark`（0,1,1）重声明语义**基色与 light-3..9/dark-2 全套阶梯**为 EP 默认色板，等特异性下压过 tokens.scss `:root`（0,1,0）的桥接。故 tokens.scss 的 `html.dark` 块内**重申四行基色桥接**（tokens.scss 在 main.ts 装配件于 dark css-vars 之后，等特异性后手胜）。基色本身不随明暗变；暗态 light-N 阶梯仍由 EP dark css-vars 供值（本为暗底设计，实测达标），soft/text 档走本文件 html.dark 的令牌暗档。

### 1.3 暗态分支（`html.dark` 块，只换值不动结构）

| Token | 现值 | 新值 |
|---|---|---|
| `--color-danger-soft` | `rgb(239 68 68 / 22%)` | `rgb(213 73 65 / 22%)` |
| `--color-warning-soft` | `rgb(245 158 11 / 22%)` | `rgb(227 115 24 / 22%)` |
| `--color-success-soft` | `rgb(16 185 129 / 22%)` | `rgb(43 164 113 / 22%)` |
| `--color-danger-text` | `#f47c7c` | `#e2807a`（新 light-3 档，沿用既有「暗态 text 复用 light-3」规则） |
| `--color-warning-text` | `#f8bb54` | `#eb9d5d` |
| `--color-success-text` | `#58cea7` | `#6bbf9c` |

primary 系暗态（`#93b4f5` 等）不动。暗态画布（`#1a1a1a` 系）不动——白茫茫是亮态问题。

### 1.4 对比度契约（亮态 text 对 soft，WCAG ≥4.5:1）

- `#aa3a34` on `#fbedec` → **5.4:1** ✓
- `#a85410` on `#fcf1e8` → **4.8:1** ✓
- `#1d7a52` on `#eaf6f1` → **4.8:1** ✓

暗态 text 对暗态 soft（22% 基色叠 `#1a1a1a`）走查时实测复核，沿用既有 ≥4.5:1 契约。

**EP 按钮的事实修正**：EP plain/text/link 按钮默认文字走**主色档**（`--el-color-danger` 对 danger soft 仅 3.79:1，不达契约），并非上表 text 档——故在 `variables.module.scss` 顶层覆盖按钮变量改引深字档（`var(--color-danger-text)`），亮暗两态全局生效。覆盖**常态 / 悬停 / 按下三态**：EP 默认 hover/active 变实底（active 字白、底回落 danger-dark-2），与「红色回归稀缺」相悖；三态底色一律保持 light-9/light-8 浅底系——plain 的语义是「浅底描边」，实底红只留给真实告警。禁用态不在此覆盖（EP 的 `.is-plain.is-disabled` 规则直接落色 `color: var(--el-color-danger-light-5)`，不消费按钮文字变量，覆盖了也是 no-op）。

### 1.5 明确不动的

`--color-primary` 全系（含 hover/soft/text/glow、Element 桥接、`variables.module.scss` 的 `$--color-primary`）；`--color-canvas`（图谱工作台纯白是正确语义）；墨色三档；分类色板 `--cat-*`；渐变 `--gradient-brand`；圆角/阴影/动效 token。

## 2 组件层

### 2.1 审核操作对归位（`review/rows.tsx` 四处：pending 事实、低置信事实、冲突、违规/对齐）

原则：**主操作 = 实底主色；否定/破坏操作 = `danger plain`；中性选择保持 default**。

- 「确认 / 采纳 / 合并」类：`type="default"` → `type="primary"`（实底 #2563eb）
- 「驳回 / 拒绝」类：`type="danger"` → `type="danger" plain`（浅底 #fbedec + 红字）
- 冲突队列的「保留旧」等中性项：保持 default 不变

### 2.2 KPI 条 tone 重映射（`review/overview.tsx`，组件零改动只换字段）

| KPI | 现 tone | 新 tone |
|---|---|---|
| 待我处理 | primary | **neutral**（墨色） |
| 近30天已办 | neutral | neutral（不变） |
| 最久等待（天） | danger | **warning** |
| 超14天队列 | danger | danger（不变） |

红色从此同屏只出现一次，回归告警稀缺性。

### 2.3 全站细节加固

- **el-table 表头**统一走 `var(--color-fill)`（亮 #f1f5f9 / 暗自动跟随）：`ruoyi.scss` 现硬编码 `#f8f8f9 !important` 就地 token 化（全局一处）；数据映射页页内 `:deep(.map-defs-table th)` 重复定义删除收敛（规格初稿写 #f8fafc 字面值，自检修正为 token——暗态跟随必须走引用）。映射页收敛实况：页内规则删除后，表头字色回落到全局 `--color-ink-2`（中灰），与全站所有 el-table 一致；此前页内自定义的近黑字色是离群值。**这是预期结果，非回归**
- **引用块**（审核行卡的引文 `<p>` 三处）底色 `var(--color-fill)` + 圆角内边距——白卡内的呼吸层次，暗态自动跟随。空态与代码块当前无具体站点，不做（YAGNI，规格初稿措辞收窄）
- 其余壳层（侧栏/顶栏/tags-view/面包屑）**零改动**

## 3 回归与验证

1. **亮暗双态截图走查**：审核 / 文库 / 数据映射 / 图谱 / 登录 五页（登录与错误页消费 `--color-bg`，画布变色波及）
2. **图谱画布**确认仍纯白（`--color-canvas` 未动，肉眼验证）
3. **暗色全站**切一遍：soft 徽章 text 对比度实测 ≥4.5:1
4. **换肤抽屉**安全性确认（主色未动，`handleThemeStyle` 产物与静态档本就一致）
5. `pnpm test` 422 基线：受影响 spec（若有快照/色值断言）适配有账目
6. 视觉伴侣放实现前后对比图终验

## 4 不做的事（YAGNI）

不换主色；不动侧栏配色与选中态；不引入运行时换肤机制；不动图谱画布白底；不做表头以外的 RuoYi 壳改造；不新增 dark 模式画布档。

## 5 验收标准

1. 审核页：KPI「16/5」墨色、「25」琥珀、「8」红；「确认」实底蓝、「驳回」浅红钮
2. 全站画布 #f0f2f5，白卡片浮起，「白茫茫」消失；侧栏/顶栏仍白
3. 全站红只剩：超14天 KPI、驳回浅红钮、真实告警徽章
4. 暗色模式无回归，对比度契约守住
5. `pnpm test` 零退化（422 基线 + 适配账目）
