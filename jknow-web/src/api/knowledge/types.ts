// 领域类型：旧仓 web/src/api.ts 的类型面原样搬运（snake_case 直用，仅换框架层）。
import type { SourceKind } from "@/utils/sourceKinds";

export interface User {
  id: string;
  org_id: string;
  email: string;
  display_name: string;
  is_admin: boolean;
  created_at: string;
}

/** 个人访问令牌（0014）：给 MCP 客户端的长命钥匙，以发它的人的身份行事。
 *  有效权限 = 这个人的角色 ∩ scope；`kb_ids` 为空 = 这个人能进的全部库。 */
export interface TokenView {
  id: string;
  name: string;
  /** 给人认的那一小截（`utp_pat_ab12`），够对上配置文件里那一串，又不足以复原 */
  token_prefix: string;
  scope: "read" | "write";
  kb_ids: string[] | null;
  expires_at: string | null;
  last_used_at: string | null;
  /** 撤销打戳不删行 */
  revoked_at: string | null;
  created_at: string;
}

export interface Workspace {
  id: string;
  org_id: string;
  name: string;
  created_at: string;
}

/** 建库时可选的预置本体包（`GET /ontology-packs`）。 */
export type OntologyPack = {
  id: string;
  name: string;
  summary: string;
  classes: number;
  properties: number;
};

export interface Kb {
  id: string;
  workspace_id: string;
  name: string;
  kind: string;
  description: string | null;
  visibility: "open" | "restricted";
  /** 部署的公共默认空间（第一个建的库）：永远 open、不可删除 */
  is_default: boolean;
  /** 抽取遇到本体外的说法时，是否允许系统自动补进本体并改写等它的事实。
      关掉不影响"留意"：未匹配统计照常累积可见，只是变成你点一下的提案 */
  auto_extend_ontology: boolean;
  /** 把推出来的事实写进账本（R1）。**缺省关**——推理往图里加东西，
   *  而声明可能是错的，不该在用户没表态时就按它改图 */
  materialize_inferences: boolean;
  /** 抽取结束自动排一轮类型消解（只自动落地子树内精化的那一档） */
  auto_type_resolution: boolean;
  /** 治理开关（0025，缺省关）：agent 按先进先出过等人的重复对，先读台账里人的
   *  先例再裁；打开就开始，关掉就停 */
  governance: boolean;
  /** 这次打开治理的时刻；保险丝只数它之后的撤回 */
  governance_since: string | null;
  /** 多久重推一次（分钟）。事实持续在变，只靠手点会让派生一直是缺的 */
  inference_interval_minutes: number;
  /** 上次推完的时间 */
  last_inference_at: string | null;
  /** 内置本体按哪种语言播种、新描述写哪种语言。**跟语料走，不跟界面走**
      （界面语言在客户端，见 docs/decisions/0004） */
  ontology_lang: "en" | "zh";
  /** 命名空间：导出、SPARQL、本体版本快照里给本库自己铸的 IRI 用的地址前缀；空 = URN */
  base_iri: string;
  /** 命名空间：前缀 → IRI。导出的 Turtle 头多写这些前缀；SPARQL 查询里没声明的自动补 */
  prefixes: Record<string, string>;
  /** 抽取范围的类别词清单。非空 = 硬闸：抽取回复里类别不在清单上的东西不进图；空 = 不限类别 */
  extraction_kinds: string[];
  /** 抽取范围的说明：逐字进抽取提示词，由模型照着判断；空 = 没有。两样都空 = 不限制 */
  extraction_scope: string | null;
  /** 调用者在本库的角色（仅详情接口返回）：前端据此门控破坏性入口 */
  my_role?: "viewer" | "editor" | "admin" | "owner" | null;
}

/** 账户层"我的知识库"行：库 + 我的角色 + 加入信息 + 概览统计。 */
export interface MyKb {
  kb: Kb;
  my_role: "viewer" | "editor" | "admin" | "owner" | null;
  joined_at: string | null;
  added_by_name: string | null;
  doc_count: number;
  member_count: number;
}

/** 审计事件（纯审计展示）。 */
export interface AuditEvent {
  id: string;
  action: string;
  target_kind: string;
  target_id: string | null;
  detail: Record<string, unknown>;
  /** null = 引擎自动（裁决器、一致性检查、推理）；有 id 没名字 = 账号已移除 */
  actor_id: string | null;
  actor_name: string | null;
  created_at: string;
}

export interface KbMember {
  user_id: string;
  email: string;
  display_name: string;
  role: "viewer" | "editor" | "admin";
}

export interface Doc {
  id: string;
  kb_id: string;
  source_id: string | null;
  filename: string;
  mime: string;
  size_bytes: number;
  status: string;
  graph_status: string;
  /** 摄入管道的失败原因 */
  error: string | null;
  /** 图谱抽取管道的失败原因（与 error 分列：两条管道各存各的） */
  graph_error: string | null;
  chunk_count: number;
  /** 文档标签。**今天没有任何界面用它**——故意留着，理由写在
   *  `migrations/0002_ingest.sql` 的 `tags` 列上 */
  tags: string[];
  missing_since: string | null;
  /** 墓碑（#268）：删了但留着，可撤销 */
  deleted_at: string | null;
  /** 真删过：内容没了，回不来 */
  purged_at: string | null;
  /** 这份文件的字要靠哪一种模型读、而那种模型没配（0040）：ocr / transcribe；文档此时是 failed */
  reader_needed: "ocr" | "transcribe" | null;
  created_at: string;
  /** 文档日期——`#610`：从文件名或正文首行解析出来的「文件上写的日期」，
   *  与 `created_at`（上传时刻）必须分开展示。`null` 表示没认出来（`#610` 决定 3） */
  doc_time: string | null;
  /** `doc_time` 是怎么来的：`"content"` = 文件名或正文，`"none"` = 没认出来。
   *  上传时刻不在这里—— `created_at` 才是 */
  doc_time_source: "content" | "none";
}

/** 一类抽取丢弃在一篇文档里的聚合：事实抽出来了，却没能落地。 */
export interface ExtractionDrop {
  document_id: string;
  /** 稳定的原因码，前端按它查文案（attr_domain_mismatch / low_confidence / ...） */
  reason: string;
  /** 该原因下的具体对象（属性 key、谓词名、"salary@organization"） */
  detail: string;
  count: number;
  example: string | null;
}

export interface SourceView {
  id: string;
  kind: SourceKind;
  name: string;
  config: {
    urls?: string[];
    feed_url?: string;
    content_mode?: "feed" | "full_new_items";
    endpoint?: string;
    /** github_issues：owner/name */
    repo?: string;
    /** github_issues：PR 在 GitHub 模型里也是工单，默认不收 */
    include_pull_requests?: boolean;
    /** jira_issues：站点地址，如 https://issues.apache.org/jira */
    base_url?: string;
    /** jira_issues：项目 key，如 KAFKA */
    project?: string;
    /** false = 这个来源下的文档只检索、不抽取（schema 文档，0035 决定 7）；缺省抽取 */
    extract?: boolean;
    /** database：挂在哪个数据源上、各张表怎么映射 */
    data_source_id?: string;
    tables?: TableSourceTable[];
  } | null;
  icon: string | null;
  sync_interval_minutes: number | null;
  sync_cron: string | null;
  last_sync_at: string | null;
  last_sync_status: "never" | "queued" | "running" | "ok" | "failed";
  last_sync_error: string | null;
  last_sync_added: number;
  doc_count: number;
  missing_count: number;
  /** database：从表里同步进来的实体数（已消失的行不算）；别的类型是 0 */
  entity_count: number;
  /** 全文补全那一块；**不是 RSS 全文来源的就是 null**，不用再拿 kind 与
   *  content_mode 自己推一遍适不适用（0026 / #417） */
  rss_full_content: RssFullContentSummary | null;
}

/** 数据库表来源里的一列落到哪：属性，或关系（按名字连，或按本来源另一张表的主键连） */
export interface TableSourceColumn {
  column: string;
  target: {
    kind: "attribute" | "relation";
    key: string;
    /** 关系的连法：name（缺省）= 格子里是对方的名字；key = 格子里是另一行的主键值 */
    by?: "name" | "key";
    /** by=key 时：目标表（schema.table）与它的主键列 */
    table?: string;
    column?: string;
  };
}

/** 数据库表来源里的一张表：主键列定身份、名称列当名字、其余列各落到哪 */
export interface TableSourceTable {
  /** schema.table */
  table: string;
  key_columns: string[];
  entity_type: string;
  name_column: string;
  /** SQL 的 WHERE 片段，只读符合条件的行 */
  filter?: string;
  columns: TableSourceColumn[];
}

/** 一个 RSS 来源当前代的全文补全进度。五个计数一起读，所以一起给。 */
export interface RssFullContentSummary {
  state: "pending" | "active" | "disabled";
  pending: number;
  /** queued 与 hydrating 合成一格 */
  queued: number;
  retrying: number;
  complete: number;
  /** terminal、deleted、superseded 合成一格 */
  terminal: number;
}

export interface SearchResult {
  id: string;
  document_id: string;
  seq: number;
  text: string;
  filename: string;
}

/** 这个库走到哪一步了（#313）。凭据不出库：模型那项只说配没配 */
export interface Readiness {
  has_chat_model: boolean;
  documents: number;
  processing: number;
  failed: number;
  entities: number;
}

export interface LlmSettingsView {
  chat_base_url?: string | null;
  chat_model?: string | null;
  /** 推理强度：none | minimal | low | medium | high；空 = 端点默认 */
  chat_reasoning_effort?: string | null;
  has_chat_key?: boolean;
  /** 已保存密钥的末 4 位（界面打码显示）；没配为 null（四把同此） */
  chat_api_key_hint?: string | null;
  embed_base_url?: string | null;
  embed_model?: string | null;
  embed_dim?: number | null;
  has_embed_key?: boolean;
  embed_api_key_hint?: string | null;
  /** mineru | ark（0065） */
  ocr_provider?: string;
  ocr_base_url?: string | null;
  ocr_backend?: string | null;
  ocr_model?: string | null;
  has_ocr_key?: boolean;
  ocr_api_key_hint?: string | null;
  transcribe_base_url?: string | null;
  transcribe_model?: string | null;
  has_transcribe_key?: boolean;
  transcribe_api_key_hint?: string | null;
}

export interface Member {
  user_id: string;
  email: string;
  display_name: string;
  role: string;
  is_admin: boolean;
}

export interface OrgUser {
  id: string;
  email: string;
  display_name: string;
  is_admin: boolean;
}

/** 一个身份提供方 subject 绑定到的账号（0056） */
export interface OidcIdentity {
  user_id: string;
  subject: string;
  email: string;
}

/** 问数数据源（凭据不下发,只有 host:port/db 摘要）。 */
export interface DataSourceView {
  id: string;
  name: string;
  engine: string;
  summary: string;
  created_at: string;
  last_test_at: string | null;
  last_test_ok: boolean | null;
}

export interface GraphNode {
  id: string;
  name: string;
  // 没判出类型时为 null（0009）
  type_key: string | null;
  type_label: string | null;
  color: string;
  shape: "circle" | "square";
  degree: number;
  disambiguator: string | null;
}

export interface SyncRun {
  id: string;
  started_at: string;
  finished_at: string | null;
  status: "running" | "ok" | "failed";
  created_docs: number;
  updated_docs: number;
  /** database 来源的三个计数（别的类型是 0） */
  created_entities: number;
  updated_entities: number;
  removed_entities: number;
  /** database 来源逐表的明细；别的类型是 null */
  detail: { tables: TableSourceRunTable[] } | null;
  error: string | null;
}

/** 一次同步里一张表的账 */
export interface TableSourceRunTable {
  table: string;
  created: number;
  updated: number;
  removed: number;
  relations: number;
  objects_created: number;
  object_not_found: number;
  object_ambiguous: number;
  value_mismatch: number;
  row_without_name: number;
}

/** 分块的抽取产物（文档查看器右栏）。 */
export interface ChunkFact {
  chunk_id: string;
  fact_id: string;
  /** A live open-layer statement with a usable phrase, eligible for a regression case. */
  is_open_statement: boolean;
  subject_id: string;
  subject: string;
  /** 本体没认下这条关系时是原文说法；两者都拿不出时为 null */
  predicate: string | null;
  /** true = 名字来自原文，不是本体认下的关系 */
  inferred: boolean;
  object_id: string | null;
  object: string | null;
  valid_from: string | null;
  valid_to: string | null;
  confidence: number;
}

/** 一条推出来的事实，连同它的证明（实体面板的「推出来的」那一档）。
 *
 * `premises` 是这一档存在的理由：不给出前提的话，一条派生边跟一条普通的边
 * 在界面上看不出区别，而那正是「推理污染知识」的样子。 */
/** 一条条件：这个属性、这样比、跟这个值比 */
export interface RuleCondition {
  /** 组号：同组「与」，组间「或」（决定记录 0029）。不带 = 第 0 组 */
  group?: number;
  predicate_id: string;
  /** gt | gte | lt | lte | between | in | not_in | present */
  op: string;
  /** 数字 / [lo,hi] / 字符串数组；present 不带 */
  operand?: unknown;
  predicate_label?: string;
  /** x = rule subject (default); y = the entity reached by the one declared join */
  side?: "x" | "y";
}

export interface RuleInput {
  name: string;
  description?: string;
  subject_type_id: string;
  /** typing = class; attribute = value; relation = an edge to the joined Y */
  conclusion: "typing" | "attribute" | "relation";
  conclude_type_id?: string;
  conclude_predicate_id?: string;
  join_predicate_id?: string;
  conclude_value?: unknown;
  conditions: RuleCondition[];
}

/** 一条规则标住的一个实体，连同让它成立的那几条读数 */
export interface RuleMatch {
  derived_id: string;
  entity_id: string;
  entity: string;
  concluded: string | null;
  valid_from: string | null;
  valid_to: string | null;
  object_id?: string | null;
  object_entity?: string | null;
  relation_predicate?: string | null;
  /** 「全烃 = 12.3」这种可读形态，按前提顺序 */
  premises: string[];
}

export interface BusinessRule extends Omit<
  RuleInput,
  "conclusion" | "join_predicate_id"
> {
  conclusion: "typing" | "attribute" | "computed" | "relation";
  /** Raw server tree; unsupported nodes must remain read-only. */
  conclude_expr?: unknown;
  id: string;
  enabled: boolean;
  subject_label: string;
  conclude_type_label: string | null;
  conclude_predicate_label: string | null;
  join_predicate_id?: string | null;
  join_predicate_label?: string | null;
  /** 此刻凭它成立的结论条数 */
  derived_count: number;
  /** 上次跑的时候有几个实体的读数组合没展开完。**大于零就意味着少推了** */
  capped: number;
  /** 当前定义是第几版。改判据或结论就加一，改名不算。老的夹具没有它，界面按第 1 版读 */
  version?: number;
}

/** 规则定义史的一版：说了什么、从什么时候到什么时候、此刻凭它成立几条 */
export interface RuleVersion {
  id: string;
  seq: number;
  definition: {
    subject_type_id: string;
    conclusion: BusinessRule["conclusion"];
    conclude_type_id: string | null;
    conclude_predicate_id: string | null;
    conclude_value: unknown;
    conclude_expr: unknown;
    join_predicate_id: string | null;
    conditions: {
      group: number;
      seq: number;
      side: string;
      predicate_id: string;
      op: string;
      operand: unknown;
    }[];
  };
  recorded_at: string;
  superseded_at: string | null;
  derived_count: number;
  /** 定义里提到的类与谓词现在叫什么；改名或删掉的查不到，界面就显示 id */
  labels: Record<string, string>;
}

export interface DerivedFact {
  id: string;
  subject_id: string;
  subject: string;
  /** 字面值结论（规则推出的归类与属性）没有实体宾语 */
  object_id: string | null;
  object: string;
  predicate: string;
  /** 靠哪条规则推的 */
  /** 靠哪条规则推的。后两种是 0017 补上的跨谓词规则 */
  rule: "transitive" | "symmetric" | "inverse" | "sub_property" | "business";
  /** 业务规则的名字。公理推的为 null——公理没有名字 */
  rule_name?: string | null;
  /** 凭业务规则定义的哪一版推出的。公理推的为 null */
  rule_version?: number | null;
  valid_from: string | null;
  valid_to: string | null;
  confidence: number;
  derived_at: string;
  /** 直接前提，按推导顺序 */
  premises: string[];
}

/** 一条**没有落地**的派生（0017 §3）：推出来了，撞上一条断言，拦在图外。
 *  没有自己的 id，用那条违规的 id 指它——面板、幽灵边、Review 卡片三处靠它对上 */
export interface BlockedDerivation {
  violation_id: string;
  subject_id: string;
  subject: string;
  object_id: string;
  object: string;
  predicate: string;
  rule: string;
  via_label: string;
  valid_from: string | null;
  valid_to: string | null;
  against_fact: string;
  against_text: string;
  premises: string[];
}

/** 证明的一步：一条前提，连同它的证据（0002 R2）。
 *
 * 那一步自己的前提在 `premises` 里再往下一层。所以证明是一棵树，
 * 深度与推理同一条上限。断言那一步 `premises` 是空的——它的叶子是
 * `evidence` 里的原句，不必再往下问
 */
export interface ProofStep {
  seq: number;
  fact_id: string;
  subject_id: string;
  subject: string;
  predicate_id: string | null;
  predicate: string | null;
  object_id: string | null;
  object: string | null;
  valid_from: string | null;
  valid_to: string | null;
  confidence: number;
  /** 这条前提后来被撤了；派生随之失效，证明仍要读得出当时靠的是什么 */
  retracted: boolean;
  evidence: Evidence[];
  /** 这一步自己的前提（0030）：按 seq 展开的子证明。叶子的 premises 为空 */
  premises: ProofStep[];
}

export interface Proof {
  derived: DerivedFact;
  steps: ProofStep[];
}

/** 审核页的分档。**与服务端的 queue 参数是同一组字面量**——拼错会拿到
 *  一个明确的 unknown_queue 错误，而不是悄悄的空列表。 */
export type ReviewQueue =
  | "pending"
  | "duplicates"
  | "conflicts"
  | "unconfirmed"
  | "lowconf"
  | "mappings"
  | "violations"
  | "defects"
  // 对齐器两票不一致的签名与类别词（#725，0044 决定 3）
  | "alignment"
  // 勘误 agent 被闸门拦下、等人答的动作（0044 决定 7）
  | "errata"
  | "merges"
  // agent 的每一笔（0025）：建议、自动裁决与人的回答
  | "agent";

/** 重复项按两边类型的关系筛：any 全部；same 两边都有类型且相等；conflict 都有且不等 */
export type ReviewTypeFilter = "any" | "same" | "conflict";

/** 各档的真实条数。左栏的徽标读它，不读列表长度 */
export interface ReviewCounts {
  /** 记忆抽出、等人点头的事实（0015） */
  pending: number;
  duplicates: number;
  /** 重复项里两边同类型 / 类型冲突的各多少（#428）；没类型的一侧哪档都不算 */
  duplicates_same_type: number;
  duplicates_type_conflict: number;
  conflicts: number;
  unconfirmed: number;
  lowconf: number;
  mappings: number;
  violations: number;
  defects: number;
  /** 对齐器拿不定的签名与类别词（#725） */
  alignment: number;
  /** 勘误 agent 留给人的动作（0044 决定 7） */
  errata: number;
  merges: number;
  /** agent 写下、等人回答的建议（0025） */
  agent: number;
  /** agent 的全部记录（Agent 队列翻页用） */
  agent_rows: number;
  /** 这个库的 govern 任务此刻在跑 */
  agent_running: boolean;
  /** 还没轮到 agent 看的对 */
  agent_queue: number;
}

/** 类型消解的一条建议：一个待精化的实体、送去检索的画像、以及候选类。
 *
 * `profile` 回给调用方是有意的——检索找不着的时候，第一个要看的就是
 * 「我们拿什么去找的」，而不是猜是画像不对还是类的描述不对。 */
export interface TypeSuggestion {
  entity_id: string;
  name: string;
  /** 现在挂着的类，可能没有（0009） */
  coarse: string | null;
  coarse_description: string | null;
  proposed_type: string | null;
  specific_type: string | null;
  fact_count: number;
  profile: string;
  candidates: {
    id: string;
    key: string;
    label: string;
    description: string;
    distance: number;
  }[];
}

/** 跑完一轮的结果。**三档分开报**：自动改了的、留给人的、裁决说「都不是」的。
 *  最后那一档带着理由——这一步押在「选择都不是是个体面答案」上，
 *  不记理由，最大的那一档就是不透明的。 */
export interface ResolutionOutcome {
  batch: string | null;
  retyped: number;
  for_review: {
    entity_id: string;
    name: string;
    coarse: string | null;
    from_type_id: string | null;
    to_type_id: string;
    choice: string;
    confidence: number;
    reason: string | null;
    /** 选中的类不在粗类的子树里——换的是分类轴，不是往下走一格 */
    crosses_axis: boolean;
  }[];
  left_alone: {
    name: string;
    coarse: string | null;
    specific_type: string | null;
    reason: string | null;
    top_candidate: string | null;
  }[];
}
export interface ReviewSide {
  id: string;
  name: string;
  // 没判出类型时为 null（0009）
  type_label: string | null;
  color: string;
  disambiguator: string | null;
  degree: number;
  top_facts: string[];
}

/** agent 在一对上留下的、还开着的建议（0025）；卡片上的裁决就是对它的回答 */
export interface ReviewProposal {
  id: string;
  action: "merge" | "keep" | "unsure";
  confidence: number;
  reason: string | null;
}

export interface ReviewItem {
  id: string;
  score: number;
  reason: string | null;
  stage: "adjudicating" | "human";
  created_at: string;
  left: ReviewSide;
  right: ReviewSide;
  proposal: ReviewProposal | null;
}

/** agent 的一笔（0025）：看了哪一对、想怎么办、凭什么、人怎么答的 */
export interface AgentDecision {
  id: string;
  run_id: string;
  target_kind: "review";
  target_id: string;
  action: "merge" | "keep" | "unsure";
  confidence: number;
  reason: string | null;
  /** 它被给看的先例：同对 / 同名 / 撤回各一条一条，类型对的习惯是一条汇总 */
  precedents: AgentPrecedent[];
  status:
    | "proposed"
    | "applied"
    | "accepted"
    | "overridden"
    | "reverted"
    | "superseded";
  merge_id: string | null;
  /** defer 留给人的那一个问题；只有 unsure 的行才有 */
  question: string | null;
  /** 第二层看了什么：一条一次查询 */
  trace: { tool: string; args: Record<string, string>; note: string }[];
  /** 第二层花的模型调用 */
  calls: number;
  created_at: string;
  decided_at: string | null;
  decided_by_name: string | null;
  left: string | null;
  right: string | null;
}

export type AgentPrecedent =
  | {
      family: "same_pair" | "same_name" | "revert";
      event_id: string;
      action: string;
      left: string;
      right: string;
      at: string;
      /** 人拍板时写的那一句（0026）；0026 之前的决定没有 */
      why?: string | null;
    }
  | { family: "type_pair"; merged: number; kept: number; reverted: number };

/** 数据映射的一条口径：业务概念 → 数据资产定义（见 docs/decisions/0011）。
 *
 * 字段是列而不是 JSON 里的键——从前它是一条 `mapped_to` 事实，
 * 这几样全塞在 `object_value` 里。 */
export interface ConceptMapping {
  id: string;
  concept_id: string;
  concept_name: string;
  /** 挂载的数据源。同一概念在不同源上可以有不同定义 */
  source: string;
  table_name: string | null;
  expr: string | null;
  sql: string | null;
  unit: string | null;
  summary: string | null;
  /** 派生指标：算出来的，不是表里的列 */
  derived: boolean;
  status: "proposed" | "confirmed" | "rejected";
}
/** 一条口径改动之前的样子。**整版快照而不是差异**（0006）：
 *  读的时候要回答的是「当时是什么」，差异得从头重放才答得出来 */
export interface MappingRevision {
  id: string;
  before: Record<string, unknown>;
  /** 改的人；用户是软删除的，所以归因不会因为人离职而丢 */
  changed_by_name: string | null;
  changed_at: string;
}
/** 一处公理违规（0002 R0）。判据来自本体自己声明的公理，没声明就不报 */
/** derived_contradiction 独有（0017）：推出来的那条三元组——它没有落库，
 *  只能在这里写出来。其它种类是 `{}` */
export interface ViolationDetail {
  axiom?: "functional" | "inverse_functional" | "asymmetry" | "self_loop";
  rule?: "transitive" | "symmetric" | "inverse" | "sub_property";
  via_label?: string;
  subject?: string;
  predicate?: string;
  object?: string;
  valid_from?: string | null;
  valid_to?: string | null;
  premises?: string[];
}
export type ViolationResolution =
  "fact_retracted" | "fact_closed" | "axiom_relaxed" | "accepted";
export interface AxiomViolation {
  id: string;
  kind:
    | "self_loop"
    | "asymmetry"
    | "cycle"
    | "functional"
    | "inverse_functional"
    | "signature"
    | "derived_contradiction";
  /** 判据来自哪条关系。判「公理写错了」时从这里进本体去改 */
  predicate: string | null;
  left_fact: string;
  left_text: string;
  /** 自反那一类与 left 相同——一条事实跟自己矛盾 */
  right_fact: string;
  right_text: string;
  /** `path` 的长度：环上的、互斥组里的事实，派生的前提；自环与签名为 0 */
  path_len: number;
  detected_at: string;
  detail: ViolationDetail;
  /** 审核线索（0017 §2），一次只给一条：旧断言没写结束日期、有同名实体、
   *  抽取置信度低。没有就空 */
  hint: "stale" | "duplicate" | "unsure" | null;
  /** 环上的每一条事实（按顺序），或互斥组里的每一条（按 id）；自环与签名为空。
   *  撤事实要指名撤哪条（#202） */
  path: { id: string; text: string }[];
}
/** 本体自己的一处自相矛盾。**与 AxiomViolation 不是一回事**：那个说
 *  「事实与定义抵触」，这个说「定义自己站不住」，后者更根本 */
/** 对齐队列里的一条（#725）：一条短语签名，或一个类别词，都是对齐器两票不一致、等人定的 */
export type AlignmentItem =
  | {
      kind: "phrase";
      id: string;
      phrase: string;
      subject_class: string | null;
      object_class: string | null;
      object_is_value: boolean;
      statement_count: number;
      examples: string[];
      /** 两票；候选多到没问模型时两票为空、`reason` 说明（0053） */
      votes: {
        first?: AlignmentVote | null;
        second?: AlignmentVote | null;
        reason?: string;
        candidates?: number;
      } | null;
      decided_at: string;
      /** 人绑过、还没说单个日期标哪一端的签名（#966）：现在绑到的属性与方向。
       *  两票不一致的条目两个都是 null */
      bound_to: string | null;
      direction: "forward" | "reverse" | null;
    }
  | {
      kind: "kind_word";
      kind_word: string;
      words: string[];
      examples: string[];
      phrases: string[];
      entity_count: number;
      votes: { first?: string | null; second?: string | null } | null;
      decided_at: string;
    }
  | {
      /** 对齐器提的一条蕴含规则（0044 决定 3 第五片） */
      kind: "rule";
      id: string;
      trigger: "phrase" | "kind_word";
      phrase: string;
      subject_class: string | null;
      object_class: string | null;
      object_is_value: boolean;
      property: string;
      property_label: string;
      reading: string | null;
      statement_count: number;
      examples: string[];
      votes: {
        agent?: { property: string; reading: string | null } | null;
      } | null;
      decided_at: string;
    };
/** 勘误 agent 被闸门拦下的一笔（0044 决定 7）：它想撤、改或加什么，凭哪句原话，为什么留给人 */
export interface ErrataItem {
  id: string;
  document_id: string;
  document: string;
  action: "retract" | "revise" | "add";
  /** 结构报的理由；空 = 抽样看到的 */
  flag: "domain" | "range" | "name_absent" | "no_date" | null;
  fact_id: string | null;
  /** 动作指向的那条事实：撤的就是看的那条，改的是改成的，加的是加的 */
  proposed: { subject: string; property: string; object: string } | null;
  reason: string;
  quote: string | null;
  /** 闸门的理由：`derived 2` / `answered 1` / `contradiction CEO of`（0027 的写法） */
  detail: string | null;
  created_at: string;
}
export interface AlignmentVote {
  property: string;
  direction: "forward" | "reverse";
  /** 状态属性下，只带一个日期的陈述那个日期标的是什么（#966）；事件与恒常没有 */
  marks?: AlignmentMarks | null;
}
/** 单个日期在状态上标的是开始、结束，还是都不是（`phrase_bindings.marks`，#966） */
export type AlignmentMarks = "start" | "end" | "none";

export interface OntologyDefect {
  id: string;
  kind:
    | "symmetric_and_asymmetric"
    | "transitive_and_functional"
    | "subclass_cycle"
    | "disjoint_with_ancestor"
    | "inherits_disjoint"
    // 0017 加的三类：都在谓词上，前两类关于逆，第三类是子属性成环
    | "inverse_of_itself"
    | "inverse_not_mutual"
    | "sub_property_cycle"
    // 0017：两条规则加在一起产出互斥的派生，按规则对聚合报一次
    | "rules_disagree";
  subject_label: string | null;
  other_label: string | null;
  path_labels: string[];
  detected_at: string;
  detail: DefectDetail;
}
/** rules_disagree 独有：哪两条规则、撞在哪条公理上、几对、几个例子 */
export interface DefectDetail {
  count?: number;
  rules?: {
    rule_a: string;
    via_a: string;
    rule_b: string;
    via_b: string;
    axiom: string;
    count: number;
    examples: [string, string][];
  }[];
}
export interface FactReviewItem {
  id: string;
  subject_name: string;
  predicate_label: string | null;
  object_name: string | null;
  valid_from: string | null;
  valid_to: string | null;
  confidence: number;
  evidence_count: number;
  quote: string | null;
}

/** 一句记忆抽出、等人点头的事实（0015）。`quote` 是那句记忆的全文——
 *  确认界面把原句放在三元组上面，人对着原句判断，而不是凭空判断三元组。 */
export interface PendingFactItem {
  id: string;
  subject_id: string;
  subject_name: string;
  predicate_id: string | null;
  /** 本体里的关系名；为空时显示 `proposed_predicate`（斜体，标明是原话） */
  predicate_label: string | null;
  proposed_predicate: string | null;
  /** 开放陈述（0044）：文档自己的关系短语；有它就没有 predicate，那不是缺陷 */
  phrase: string | null;
  /** 按文档角色词记的限定：值或实体 */
  qualifiers:
    | {
        role: string;
        value?: unknown;
        entity_id?: string;
        entity_name?: string;
      }[]
    | null;
  /** 照抄的时间词，不是算出来的日期 */
  time_words: { text: string; char_start: number }[] | null;
  object_id: string | null;
  object_name: string | null;
  object_value: { value?: unknown; unit?: string; summary?: string } | null;
  valid_from: string | null;
  valid_to: string | null;
  confidence: number;
  chunk_id: string;
  quote: string;
  proposed_by: string | null;
  proposed_by_name: string | null;
  /** 经 MCP 记进来时，那个 agent 的令牌名；网页端对话里为空 */
  proposed_token_name: string | null;
  created_at: string;
}

/** 时态冲突（自动闭合拿不准的那些）：旧事实 vs 新事实。 */
export interface ConflictItem {
  id: string;
  reason: "no_time" | "simultaneous" | "low_confidence";
  created_at: string;
  predicate_label: string;
  old_fact_id: string;
  old_subject: string;
  old_object: string | null;
  old_valid_from: string | null;
  new_fact_id: string;
  new_subject: string;
  new_object: string | null;
  new_valid_from: string | null;
  new_confidence: number;
}

/** 决策台账事件（audit_events 的 review 域切片）：detail 是决策时的自包含快照。 */
export interface ReviewHistoryEvent {
  id: string;
  action: string;
  target_kind: string;
  target_id: string | null;
  detail: Record<string, unknown>;
  /** null = 系统（AI 裁决器） */
  actor_name: string | null;
  created_at: string;
}

/** 一档队列里等着的：多少条、最老的一条从什么时候起等（空队列是 null） */
export interface QueueWait {
  count: number;
  oldest_at: string | null;
}

/** 一个时间窗口里的决定 */
export interface DecidedWindow {
  total: number;
  /** 其中台账上没有 actor 的——AI 裁决器自己办的 */
  automatic: number;
  by_action: { action: string; count: number }[];
  /** actor_id 为 null 的一行是裁决器；label 是台账里的身份快照 */
  by_actor: { actor_id: string | null; label: string | null; count: number }[];
}

/** 一个时间窗口里 agent 写下的行，按现在的状态数 */
export interface AgentWindow {
  applied: number;
  proposed: number;
  accepted: number;
  overridden: number;
  reverted: number;
}

/** 审核台总览（#377）：等着办的、办过的、库的成色。与左栏计数同一套口径 */
export interface ReviewSummary {
  /** agent 在这个库里做过什么（0025） */
  agent: {
    running: boolean;
    queue: number;
    open: number;
    last_7d: AgentWindow;
    last_30d: AgentWindow;
  };
  waiting: Record<
    | "pending"
    | "duplicates"
    | "conflicts"
    | "unconfirmed"
    | "lowconf"
    | "violations"
    | "defects"
    | "alignment"
    | "errata",
    QueueWait
  >;
  decided: {
    last_7d: DecidedWindow;
    last_30d: DecidedWindow;
    /** 近 14 天，一天一条，含零 */
    daily: { day: string; count: number }[];
  };
  health: {
    facts: number;
    low_confidence: number;
    unconfirmed: number;
    contested: number;
  };
}

export interface MergeLog {
  id: string;
  source_name: string;
  target_name: string;
  merged_by_name: string | null;
  reason: string | null;
  created_at: string;
  reverted_at: string | null;
}

/** 边上的属性（0037）：`{ key: "amount", value: { value: 4e9, unit: "$" } }` */
export interface FactQualifier {
  qualifier_type_id: string;
  key: string;
  label: string;
  value: { value?: unknown; unit?: string } | null;
  entity_id: string | null;
  entity_name: string | null;
}

/** 最短路径上的一跳：两端顺着路径方向，加上连接这两个实体的全部事实 */
export interface GraphPathStep {
  from: string;
  to: string;
  facts: string[];
}

/** 一条最少跳数的路径。nodes 含两端 */
export interface GraphPath {
  nodes: string[];
  steps: GraphPathStep[];
}

/** 三种中心度：度（按合计排）、PageRank（沿关系方向）、介数（无向） */
export type CentralityKind = "degree" | "pagerank" | "betweenness";

export interface CentralityRow {
  entity_id: string;
  score: number;
  in_degree: number;
  out_degree: number;
  node: GraphNode | null;
}

/** scope：graph 是全图；subgraph 是围绕选中实体几跳之内的子图（介数在全图算不动时） */
export interface Centrality {
  kind: CentralityKind;
  scope: "graph" | "subgraph";
  nodes: number;
  edges: number;
  rows: CentralityRow[];
  took_ms: number;
}

export interface GraphEdge {
  id: string;
  source: string;
  target: string;
  /** 本体没认下这条关系时是原文说法；两者都拿不出时为 null（0052 之前的老数据） */
  predicate: string | null;
  label: string | null;
  /** 这条边是从哪条开放陈述算出来的，那条陈述的原话（0044 决定 1）：
   *  画布一条陈述只画一条边，有类型化行就画它，原话跟在这里不丢 */
  said_as: string | null;
  /** true = 这条边的名字来自原文，不是本体认下的关系 */
  inferred: boolean;
  /** true = 这条边是**推出来的**，不是任何人断言的（R1）。
   *  与 `inferred` 不是一回事：那个说「名字来自原文」，这个说「不是谁说的」 */
  derived: boolean;
  /** 推它出来的那条规则；断言的边为 null。
   *  界面靠它认出 `inverse`——那种边与来源边是同一件事的两种说法，
   *  画两条只是把冗余画了两遍（见 Graph 的 `layOutParallelEdges`） */
  rule: string | null;
  /** 推它出来用到的前提事实 id（按证明顺序）；断言的边为空。
   *  并边要靠它认准来源——只按节点对匹配会把说法挂到错的边上 */
  premises: string[];
  valid_from: string | null;
  valid_to: string | null;
  /** **读出来的**区间（0022）：没起点的事实从最早的证据起，结束了不知哪天的到说出
   *  它的那份文档为止。滑杆按这两个过滤；上面那两个是原文说了什么，只用来显示。
   *  前端不自己解释 NULL——规则只在服务端的 world_axis 里有一份 */
  holds_from: string | null;
  holds_to: string | null;
  confidence: number;
  /** 有争议（0017 §3）：有一条 open 的公理违规或时态冲突指着它。整条边画成警戒色 */
  contested: boolean;
  /** 幽灵边（0017 §3）：没落地的派生。`id` 是那条 `derived_contradiction` 违规的 id；
   *  `derived` 同时为 true，跟着派生开关走。点它打开主语的面板 */
  blocked: boolean;
  /** 边上的属性（0037） */
  qualifiers: FactQualifier[];
}

/** 实体的一个名字（0041）。`canonical` 是面板标题上那个；曾用名在世界轴上有结束 */
export interface NameView {
  fact_id: string;
  name: string;
  canonical: boolean;
  recorded_at: string;
  valid_from: string | null;
  valid_from_precision: string | null;
  valid_to: string | null;
  valid_to_precision: string | null;
  document_ids: string[];
  evidence_count: number;
}

export interface EntityFact {
  id: string;
  direction: "out" | "in";
  /** 同 GraphEdge：本体外的关系回落到原文说法，两者都没有时为 null */
  predicate_key: string | null;
  predicate_label: string | null;
  /** 这条边是从哪条开放陈述算出来的，那条陈述的原话（0044 决定 1）：
   *  画布一条陈述只画一条边，有类型化行就画它，原话跟在这里不丢 */
  said_as: string | null;
  /** true = 名字来自原文，不是本体认下的关系 */
  inferred: boolean;
  /** 关系的时态类别。没有谓词就无从谈起，为 null */
  temporal: string | null;
  other_id: string | null;
  other_name: string | null;
  /** 字面值宾语（属性事实/问数映射）：{"value":…} 或 {"summary":…} */
  object_value: Record<string, unknown> | null;
  /** 边上的属性（0037） */
  qualifiers: FactQualifier[];
  valid_from: string | null;
  valid_to: string | null;
  /** 读出来的区间（0022），与 GraphEdge 同义：「此刻成立」按它判 */
  holds_from: string | null;
  holds_to: string | null;
  /** 见证从文档的哪条日期来，照文档的字（0064）：「提报日期 2026年9月4日」。没有起止的
      事实，`holds_from` 就是见证的日期——它是「截至」，不是起点 */
  attested_by?: string | null;
  valid_from_precision: string | null;
  /** year | month | day，外加 unknown = 原文说它结束了但没说哪天 */
  valid_to_precision: string | null;
  confidence: number;
  evidence_count: number;
  /** 证据全部停留在来源文档的旧版（未被现行内容确认；不代表事实失效） */
  stale: boolean;
  /** 修正行：区间闭合来自引擎对账/人工裁决而非抽取原文 */
  corrected: boolean;
  /** 有争议（0017 §3）：哪一种、Review 里那一项的 id、派生撞断言时推出来的那句话。
   *  行不压暗——断言仍然活着 */
  contested: {
    kind: string;
    ref_id: string;
    derived?: string | null;
  } | null;
  /** 证据集合里最新的文档时间（开放事实的"最后确认时间"） */
  last_evidence_time: string | null;
}

/** 实体的一次认知变更（记录时间轴上的事件，与 EntityFact 的有效时间轴正交）。
 *
 * 不是每个事件都来自一条事实：retyped / retype_reverted 来自改类账本，
 * 没有谓词、没有对方、没有方向。 */
export interface EntityHistoryEvent {
  /** 事实事件才有；改类事件为 null */
  fact_id: string | null;
  /** 记录时刻：写入 = recorded_at，作废 = invalidated_at，改类 = 改类那一刻 */
  at: string;
  kind:
    | "asserted"
    | "corrected"
    | "rejected"
    | "merged"
    /** 别人并进了它：事实搬到它名下 */
    | "merged_in"
    /** 它并进了别人：这个 id 从此不再单独存在 */
    | "merged_away"
    | "merge_reverted"
    | "retyped"
    | "retype_reverted";
  direction: "out" | "in" | null;
  predicate_label: string | null;
  other_name: string | null;
  object_value: Record<string, unknown> | null;
  valid_from: string | null;
  valid_to: string | null;
  valid_from_precision: string | null;
  /** year | month | day，外加 unknown = 原文说它结束了但没说哪天 */
  valid_to_precision: string | null;
  confidence: number | null;
  /** null = 引擎自动（抽取写入 / 时态对账闭合 / 高置信自动改类） */
  actor_name: string | null;
  action: string | null;
  document_id: string | null;
  filename: string | null;
  quote: string | null;
  /** 改类事件的两端。起点为 null = 从「未分类」改过来（0009 之后最常见的一种） */
  from_type_label: string | null;
  to_type_label: string | null;
}

/** Stored comparisons against the regular phrase-alignment decisions. */
export interface OntologyRegressionCase {
  id: string;
  kb_id: string;
  statement_id: string;
  expected_property_id: string;
  expected_direction: "forward" | "reverse";
  created_by: string | null;
  created_at: string;
  origin: "adoption" | "person";
  last_checked_at: string | null;
  last_result: {
    passed: boolean;
    human_bound: boolean;
    actual_property_id: string | null;
    actual_direction: "forward" | "reverse" | null;
    status: "bound" | "none" | "undecided";
    decided_at: string | null;
  } | null;
  subject_id: string;
  subject_label: string;
  phrase: string;
  object_id: string | null;
  object_label: string | null;
  object_value: Record<string, unknown> | null;
  expected_property_label: string;
  expected_property_key: string;
  actual_property_label: string | null;
  actual_property_key: string | null;
  created_by_label: string | null;
}

export interface Evidence {
  /** 模型在这一块里实际用的谓词说法。本体外的谓词不落到关系上，界面显示的就是这里 */
  proposed_predicate: string | null;
  quote: string | null;
  chunk_id: string;
  document_id: string;
  filename: string;
  seq: number;
  /** 证据出自文档的第几版 */
  doc_version: number;
  /** 文档已有更新版本（证据停留在旧版；不代表事实失效） */
  stale: boolean;
  /** 这条证据的文档已被删除；事实还活着是因为另有出处（#268） */
  document_deleted: boolean;
  /** 这块文字从哪来（0040）；证明链那条路不带，缺席即原文 */
  origin?: "stated" | "ocr" | "transcribed" | "described";
  origin_model?: string | null;
  anchor?: Record<string, unknown> | null;
}

export interface ChunkFull {
  id: string;
  seq: number;
  text: string;
  /** 这块文字从哪来（0040） */
  origin: "stated" | "ocr" | "transcribed" | "described";
  origin_model: string | null;
  /** ocr: {page, bbox?}；transcribed: {start_ms, end_ms, speaker} */
  anchor: Record<string, unknown> | null;
}

export interface EntityTypeView {
  id: string;
  key: string;
  label: string;
  color: string;
  shape: "circle" | "square";
  builtin: boolean;
  /** 全部父类（subClassOf 可以有多个） */
  parents: string[];
  /** 与它互斥的类：**声明「不可能同时是」** */
  disjoint: string[];
  /** 左栏画树时挂在哪一支下。不参与语义，只管展示 */
  primary_parent: string | null;
  description: string;
  usage: number;
}

export interface RelationTypeView {
  id: string;
  key: string;
  label: string;
  temporal: string;
  functional: boolean;
  inverse_functional: boolean;
  /** 其余四条 OWL 公理。**推理机的判据全在这里** */
  is_transitive: boolean;
  is_symmetric: boolean;
  is_asymmetric: boolean;
  is_irreflexive: boolean;
  /** 指向另一个关系的两条：`p⁻¹ = q` 与 `p ⊑ q`。是 id 不是布尔，
   *  所以界面上是下拉框 */
  inverse_of: string | null;
  sub_property_of: string | null;
  builtin: boolean;
  description: string;
  /** relation（宾语是实体）| attribute（宾语是字面值） */
  kind: "relation" | "attribute";
  /** 可以当主语的类。attribute 至少一个；relation 留空 = 不限 */
  domains: string[];
  /** 可以当宾语的类。只对 relation 有意义——attribute 的值域是 datatype */
  ranges: string[];
  /** 这条关系的边能带哪些属性（0037）：属性定义的 id */
  qualifiers: string[];
  datatype: "text" | "number" | "date" | "bool" | null;
  unit: string | null;
  usage: number;
}

/** 一条能力问题（0061 决定 1）：本体该答得上来的问题，代理提本体时照着看 */
export interface CompetencyQuestion {
  id: string;
  kb_id: string;
  question: string;
  expected_answer: string | null;
  needs: unknown | null;
  origin: "person" | "agent";
  status: "accepted" | "proposed" | "rejected" | "retired";
  created_at: string;
  updated_at: string;
  last_checked_at: string | null;
  last_result: unknown | null;
}

/** 本体的两个数（0061 决定 5） */
export interface QuestionReport {
  questions: {
    accepted: number;
    proposed: number;
    checked: number;
    answered: number;
    /** 答上了且途中从图谱拿到过事实 */
    answered_with_graph: number;
    /** 答上了且只走了图谱：本体本身答的 */
    answered_graph_only: number;
  };
  proposals: {
    open: number;
    adopted: number;
    adopted_edited: number;
    rejected: number;
    decided: number;
    changed: number;
    changed_share: number | null;
  };
  /** 文档说了、本体还放不下的：没有类的类别词、没绑到属性的短语形状（代理读的就是这两样） */
  uncovered: { kind_words: number; phrases: number };
}

/** 一条谓词的一端挂着两个以上开放值（#341）。
 *
 *  本体自己长出来的库里没人声明过唯一性，于是接任不闭合前任：两条 `leads`
 *  都开着，"六月谁在管"两个都答。引擎不自动推断这个公理（它驱动账本改写），
 *  所以只能把证据摆出来问人。 */
export interface UniquenessCandidate {
  predicate_id: string;
  key: string;
  label: string;
  kind: string;
  /** subject = 主语侧（functional）；object = 宾语侧（inverse functional） */
  side: "subject" | "object";
  axiom: "functional" | "inverse_functional";
  /** 已经声明过、只是还没对过账（导入的，或声明之前就在的行） */
  declared: boolean;
  holders: number;
  open_facts: number;
  /** 对账会闭合几条，几条拿不准要进人审 */
  would_close: number;
  would_review: number;
  examples: {
    holder: string;
    values: {
      fact_id: string;
      name: string | null;
      valid_from: string | null;
      confidence: number;
    }[];
  }[];
}

/** `description` 与 `reason` 不是一回事：description 逐字进抽取提示词，是模型判断
    "什么算这个类"的唯一依据；reason 只是给人看的"为什么该加"。喂错了这个类会成为
    下一个倾倒场——实测 technology 就是这么来的。 */
/** 代理提的一条多带的几格（0061）：谁提的、服务哪些问题、会绑上哪些形状。
    Suggest 的一份没有这些，渲染照旧 */
export interface AgentProposalFields {
  proposed_by?: "suggest" | "agent";
  /** 服务的能力问题 id */
  serves?: string[];
  /** 会归到这个类下的类别词 */
  kind_words?: string[];
  /** 原文里的几句，给人核对定义用 */
  examples?: string[];
  /** 本体里离这条提案最近的已有元素（按向量）：采纳前看它是不是其实已经有了 */
  closest?: { key: string; label: string; distance: number }[];
  domains?: string[];
  ranges?: string[];
  parents?: string[];
  signatures?: {
    phrases?: {
      phrase: string;
      subject: string | null;
      object: string | null;
      value: boolean;
      /** map_to 的形状：读属性的方向 forward | reverse */
      direction?: string;
    }[];
    kind_words?: string[];
  };
}

export interface OntologyProposals {
  entity_types: (AgentProposalFields & {
    key: string;
    label: string;
    description?: string;
    reason?: string;
  })[];
  relation_types: (AgentProposalFields & {
    key: string;
    label: string;
    temporal?: string;
    functional?: boolean;
    description?: string;
    reason?: string;
    /** 这条关系归并了哪些表层说法。有它才谈得上把等待的事实改写过去 */
    forms?: string[];
  })[];
  /**
   * 宾语是字面值的说法（"成立日期 = 2015"）。
   *
   * 跟 relation_types 分开是因为它们要的东西不一样：属性有 datatype，
   * 而把它当关系建出来，那个值就会变成一个假实体。domain 不在这里——
   * 服务端从事实的主语类型里取，猜错会让整条被丢弃
   */
  attribute_types?: (AgentProposalFields & {
    key: string;
    label: string;
    datatype?: string;
    unit?: string;
    description?: string;
    reason?: string;
    forms?: string[];
  })[];
  /**
   * 本体里**已经有**这个意思，只需把说法挂过去。
   *
   * 跟 relation_types 的区别是不建东西：同一个意思长出第二个 key，
   * 这批事实就永久分在两处，谁也认不出它们本是一回事。
   */
  map_to?: (AgentProposalFields & {
    key: string;
    /** 服务端标的：目标落在关系还是属性上。两条改写路径不一样，
        而模型只答得出一个 key，看不出它在哪一档。代理提的还有 class */
    kind?: string;
    /** 代理提的：目标的标签，人看键看不懂 */
    label?: string;
    forms?: string[];
    reason?: string;
  })[];
}

/** 一个类/属性在这次导入里的去向。key_taken = key 被另一个 IRI 占着，报告但不动 */
export interface PlannedItem {
  iri: string;
  key: string;
  label: string;
  has_description: boolean;
  disposition: "create" | "update" | "key_taken" | "aligned" | "superseded";
  functional?: boolean;
  conflict_with?: string | null;
  /** 属性才有：建得出来吗。datatype / no_range / degraded_to_text 建得出来，其余四种不建（detail 是相关的 IRI） */
  attr?: { outcome: string; detail?: string | null };
}

/** 导入里词表那一半的计划：类、关系、属性的去向（预览与落库同一个计划） */
export interface VocabularyPlan {
  format: string;
  triples: number;
  classes: PlannedItem[];
  relations: PlannedItem[];
  attributes: PlannedItem[];
  /** 出现过但今天不消费的公理 → 次数。不是已跳过，是暂未投影 */
  unprojected: [string, number][];
  classes_without_description: number;
  functional_relations: number;
}

/** 导入里实例数据那一半的计划：实体按 IRI 认，事实对本体；导不进的按原因报数 */
export interface EntityImportPlan {
  entities: number;
  entities_created: number;
  entities_updated: number;
  /** 与库里已有实体同名、但不按 IRI 合并的个数 */
  same_name: number;
  untyped: number;
  names_from_iri: number;
  /** 文件里的实例事实总数（落库的 + 导不进的） */
  facts: number;
  /** 定义域/值域不符的条数：照导，落完进审核 */
  signature_breaks: number;
  extra_types: number;
  /** 导不进的事实按原因计数 */
  skipped: Record<string, number>;
  unknown_classes: [string, number][];
  unknown_predicates: [string, number][];
  datatype_mismatches: [string, number][];
  /** 具体化语句（系统自己的导出把账本字段挂在它上面）：现行 / 已撤销 / 库里已有的条数 */
  statements?: { live: number; retracted: number; existing: number };
  /** 语句上带着出处、但导不回的条数（导出里没有分块 id，证据行挂不上） */
  evidence_not_restored?: number;
  /** 限定词对不上本体或宾语的条数 */
  qualifiers_unknown?: number;
  /** 实例名字上出现过的语言（主标签）与标签数，按标签数从多到少 */
  label_languages?: [string, number][];
  /** 这次选定的名字语言；没选没有 */
  name_lang?: string;
  /** owl:sameAs 并成一个实体的身份数 */
  identity_groups?: number;
  /** 文件里的一个身份撞上库里几个不同的实体，导入时自动合并的对（被并方, 存活方） */
  merges?: [string, string][];
}

/** 一次 RDF 导入的预览：文件里有哪一层就有哪一块 */
export interface RdfImportPlan {
  filename: string;
  format: string;
  triples: number;
  /** 带图名的文件（TriG / N-Quads）里命名图的个数；里面的三元组并入默认图一起导 */
  named_graphs?: number;
  /** 文件里带的 SHACL 形状数：带形状的文件就是这个库的约束文档，导入收尾跑一遍校验 */
  shapes?: number;
  ontology?: VocabularyPlan;
  entities?: EntityImportPlan;
}

/** 落库后实例那一半的账 */
export interface EntityImportSummary {
  entities_created: number;
  entities_updated: number;
  facts_new: number;
  facts_existing: number;
  /** 具体化语句里按账本回放的条数（现行 / 已撤销）；已存在的算在 `facts_existing` 里 */
  statements?: { replayed_live: number; replayed_retracted: number };
  /** 订正链指向的语句不在文件里、接不上的条数 */
  supersedes_unresolved?: number;
  /** 文件里的身份（owl:sameAs）撞上库里几个实体，这次导入合并了几对 */
  merged_pairs?: number;
}

/** 导入里词表那一半的账（服务端 `summary` 的顶层键） */
export interface OntologyImportSummary {
  classes_created?: number;
  classes_updated?: number;
  classes_key_taken?: number;
  classes_without_description?: number;
  relations_seen?: number;
  relations_created?: number;
  relations_superseded?: number;
  relations_updated?: number;
  functional_relations?: number;
  /** 逆属性 / 父属性连上了几条——目标 IRI 不在这个库里时会静默跳过 */
  inverse_linked?: number;
  sub_property_linked?: number;
  attributes_seen?: number;
  attributes_created?: number;
  /** **按原因分组的计数**，不是一个数：`{no_domain: 3, unknown_domain: 1}`。
   *  跳过一个属性的理由不止一种，而理由才是人下一步要处理的东西 */
  attributes_skipped?: Record<string, number>;
  /** 没投影下来的 IRI 与出现次数（服务端最多记 30 条） */
  unprojected?: [string, number][];
  triples?: number;
  /** 这次导入带进来的 SHACL 形状数（没有形状没有这一项） */
  shapes?: number;
  /** 导入收尾那遍约束校验的账（库里没有形状文档就没有） */
  shacl?: ShaclOutcome;
}

/** 表格导入：一列落到哪个属性 / 关系（按 key 指本体里的那一条） */
export interface TableImportTarget {
  kind: "attribute" | "relation";
  key: string;
}

export interface TableImportColumn {
  column: string;
  /** 不导这一列 */
  target: TableImportTarget | null;
}

/** 表格导入的映射：行是哪个类的实体、哪一列是名字、其余列各落到哪。
 *  预览的前半程只带了实体类（名称列还没定）；真正导入时四样都齐 */
export interface TableImportMapping {
  entity_type: string;
  name_column?: string | null;
  sheet?: string | null;
  columns: TableImportColumn[];
}

/** 表格导入的计划：多少行、建多少、沿用多少、连多少，哪些格子导不了（名单是 [列, 格子, 行]） */
export interface TableImportPlan {
  rows: number;
  cells: number;
  entities: number;
  entities_created: number;
  entities_matched: number;
  entity_ambiguous: number;
  /** 关系列里找不到、按值域类新建的宾语个数（算在 `entities_created` 之外，落库时一起建） */
  objects_created: number;
  facts: number;
  attributes: number;
  relations: number;
  /** `row_without_name` / `value_mismatch` / `object_ambiguous` / `object_not_found`，没有的原因不在 */
  skipped: Record<string, number>;
  value_mismatches: [string, string, number][];
  object_ambiguous_cells: [string, string, number][];
  object_not_found_cells: [string, string, number][];
}

/** 表格导入的预览：表的形状；选了实体类再给能映射的列；定了名称列再给计划 */
export interface TableImportPreview {
  filename: string;
  format: string;
  /** csv / tsv 没有工作表 */
  sheets: string[];
  sheet: string | null;
  header: string[];
  sample_rows: string[][];
  entity_types: { key: string; label: string }[];
  targets?: { kind: TableImportTarget["kind"]; key: string; label: string | null }[];
  plan?: TableImportPlan;
}

/** 一次导入记下的账：RDF 的词表那一半在顶层、实例那一半在 `entities` 下；表格导入的
 *  计划在 `table` 下。全是可选的——没有那一层就没有那一段，界面按缺失处理而不是显示 0 */
export interface RdfImportSummary extends OntologyImportSummary {
  entities?: EntityImportSummary;
  table?: TableImportPlan;
}

/** queued 排队 / running 导入中 / done 完成 / failed 失败 / cleared 图谱重建清掉了它导进来的数据 */
export type RdfImportStatus = "queued" | "running" | "done" | "failed" | "cleared";

export interface RdfImportView {
  id: string;
  /** rdf：一个 RDF 文件（本体与实例数据两层）；table：一张表按映射落成实体与事实 */
  kind: "rdf" | "table";
  filename: string;
  format: string;
  byte_size: number;
  status: RdfImportStatus;
  progress_done: number;
  progress_total: number;
  error?: string;
  summary: RdfImportSummary;
  imported_by_name?: string;
  imported_at: string;
  /** 这次导入选定的名字语言（没选没有） */
  name_lang?: string;
  /** 表格导入当时用的映射（重新导入照它重跑） */
  mapping?: TableImportMapping;
  /** 这条导入带进来的 SHACL 形状数（形状文档随导入记录走，记录清除即失效） */
  shapes?: number;
}

/* ---- 约束校验（SHACL）---- */

/** 跑了一遍约束校验的账。`ran` 为 false 是库里没有形状文档，这一遍没跑 */
export interface ShaclOutcome {
  ran: boolean;
  /** 开着的违规一条都没有才是 true；没跑成为 null */
  conforms?: boolean | null;
  new: number;
  resolved: number;
  /** 开着的按严重度计数：violation / warning / info */
  open: Record<string, number>;
  took_ms: number;
  /** 没跑成的原因（形状文档解析不了之类） */
  error?: string | null;
}

export type ShaclSeverity = "violation" | "warning" | "info";
/** open 待处理 / accepted 人接受过 / resolved 这一轮没再检出 */
export type ShaclStatus = "open" | "accepted" | "resolved";

/** 最近一遍的状态；一遍都没跑过、或形状文档清掉以后没有 */
export interface ShaclState {
  attempted_at: string | null;
  validated_at: string | null;
  conforms: boolean | null;
  took_ms: number | null;
  new_detected: number | null;
  resolved: number | null;
  error: string | null;
}

export interface ShaclSummary {
  state: ShaclState | null;
  /** 形状文档：哪次导入的哪个文件、几个形状 */
  shapes: { import_id: string; filename: string; count: number }[];
  open: Record<ShaclSeverity, number>;
}

export interface ShaclValidateResponse extends ShaclOutcome {
  summary: ShaclSummary;
}

export interface ShaclResult {
  id: string;
  severity: ShaclSeverity;
  /** 违规落在哪个节点上（IRI） */
  focus: string;
  /** 出问题的属性路径；不是单条属性的是路径的写法 */
  path: string | null;
  source_shape: string;
  value: string | null;
  value_kind: "iri" | "literal" | "bnode" | null;
  message: string | null;
  component: string | null;
  /** 焦点节点是库里的实体时它的 id；不是实体（字面量、库外的 IRI）为 null */
  entity_id: string | null;
  entity_name: string | null;
  shape_import_id: string;
  status: ShaclStatus;
  first_detected_at: string;
  last_detected_at: string;
  resolved_at: string | null;
}

export interface ShaclResults {
  total: number;
  items: ShaclResult[];
}

/** 一个本体版本：发布那一刻本体的 Turtle 在内容寻址的文件库里，这里只有元数据 */
export interface OntologyVersion {
  id: string;
  seq: number;
  /** 给人看的序号（v3） */
  ref: string;
  note: string;
  sha256: string;
  created_by?: string;
  created_by_name?: string | null;
  created_at: string;
  counts: { classes: number; relations: number; attributes: number };
}

export type OntologyTermKind = "class" | "relation" | "attribute";

/** 对比里的一项：身份按 IRI（本系统铸的按 key），字段变化逐条列出 */
export interface OntologyTermDiff {
  id: string;
  iri: string;
  key: string;
  kind: OntologyTermKind;
  label: string;
  changes?: { field: string; from: string; to: string }[];
}

/** 两版对比：added = b 有 a 没有，removed = a 有 b 没有 */
export interface OntologyCompare {
  a: { ref: string; seq?: number; created_at?: string };
  b: { ref: string; seq?: number; created_at?: string };
  added: OntologyTermDiff[];
  removed: OntologyTermDiff[];
  changed: OntologyTermDiff[];
  counts: { added: number; removed: number; changed: number };
}

/** 恢复预览：那一版走本体导入的计划（与导入对话框的预览同一个形状） */
export interface OntologyRestorePreview extends VocabularyPlan {
  version: OntologyVersion;
}

/** 恢复的结果：记成了一条导入记录 */
export interface OntologyRestoreResult {
  import_id: string;
  version: OntologyVersion;
  status: string;
  summary: Record<string, unknown>;
}

/** 首页总览（GET /v1/overview）：这个人看得到的所有库合成一份。合计是各库行之和。 */
export interface Overview {
  totals: {
    kbs: number;
    documents: number;
    /** 文档里既不在加工、也没失败的那部分 */
    ready: number;
    processing: number;
    failed: number;
    sources: number;
    entities: number;
    facts: number;
    /** 待处理五档，与审核页同一套口径；pending 是「待确认事实」 */
    pending: number;
    duplicates: number;
    conflicts: number;
    violations: number;
    others: number;
    decided_30d: number;
    decided_30d_automatic: number;
  };
  last_30d: { documents: number; entities: number; facts: number };
  /** 30 天窗口之前的存量（与逐日同口径）：累计曲线的起点 */
  base: { documents: number; entities: number; facts: number };
  /** 近 30 天逐日：那天创建、现在还在的对象数；含补 0 的天，最老的一天在前 */
  daily: { day: string; documents: number; entities: number; facts: number }[];
  /** 各库一览，文档多的在前 */
  per_kb: {
    id: string;
    name: string;
    documents: number;
    entities: number;
    facts: number;
    pending: number;
    failed: number;
    updated_at: string;
  }[];
}

export type OverviewMetric = "documents" | "entities" | "facts";

export interface Source {
  n: number;
  /** 缺省 = 文档 chunk 引用；charter = 内置手册（跳 /docs/{slug}#{anchor}） */
  kind?: "charter";
  chunk_id?: string;
  document_id?: string;
  slug?: string;
  anchor?: string;
  heading?: string;
  filename: string;
  excerpt: string;
  /** 块里被引到的那几句（图谱事实的引文，#968 的后续）：界面在原文里把它们标出来 */
  quotes?: string[];
}

/** Agentic 对话的行动轨迹（工具调用一步一条）。 */
export interface ChatStep {
  kind:
    | "search"
    | "document"
    | "docs"
    | "entity"
    | "facts"
    | "neighbors"
    | "timeline"
    | "path"
    | "changes"
    | "query"
    | "tool";
  /** 数据：查询、实体名、来源名、工具名。照原样显示 */
  label: string;
  /** 服务端写的英文。**有 `status` 的步骤不读它**，界面按下面的字段自己说（#942）；
   *  那之前存下的消息只有它。问数与 remember 的 detail 是数据（目的、记下的那句话） */
  detail: string;
  status?: "ok" | "failed" | "not_found" | "invalid";
  /** 列出了几个；`total` 是一共有几个（列出来的少于有的时候） */
  count?: number;
  total?: number;
  /** 列到上限就停了，后面可能还有，总数不知道 */
  more?: boolean;
  /** 世界时间：问的是那时成立的事实。RFC 3339 */
  valid_at?: string;
  /** 记录时间：按那时（`as_of`）或那之前（`before`）记下的。RFC 3339 */
  as_of?: string;
  before?: string;
  /** changes 的窗口，YYYY-MM-DD；没有 until 就是开到现在 */
  since?: string;
  until?: string;
  /** paths_between：最短的那条几跳 */
  hops?: number;
  /** 参数不对时是哪一个；`missing` 分开没给与给错了 */
  param?: string;
  missing?: boolean;
  /** 问数跑的那条 SQL（#936） */
  sql?: string;
  /** `remember` 那一步带着它：那句记忆落成的 chunk。对话里的确认卡按它取
   *  待确认项（0015）；回放时也据此重画 */
  chunk_id?: string;
  /** 这一步发生时正文已经有多长（UTF-16 码元，与 `string.length` 同一单位）。
   *  据此把轨迹穿回正文里，而不是全堆在最前面。
   *  **这条迁移之前的消息没有它**——缺省时整段轨迹回到顶部，即旧的样子 */
  at?: number;
}

/** 会话行（Chat 左栏列表）。 */
export interface ConversationRow {
  id: string;
  title: string;
  created_at: string;
  updated_at: string;
  message_count: number;
}

/** 会话消息（含落库的行动轨迹与引用，历史回放用）。 */
export interface ConversationMessage {
  id: string;
  role: "user" | "assistant";
  content: string;
  steps: ChatStep[];
  sources: Source[];
  stopped: boolean;
  created_at: string;
}

/** 告警中心的一组（0005）：**连着的、同类的几次故障**。
 *
 * 存储那边仍是一次故障一行，折叠在服务端读的时候做——这样翻页数的是组，
 * 一段连续故障不会被页边界切断。 */
export type AlertGroup = {
  kb_id: string | null;
  /** 系统级告警没有库名 */
  kb_name: string | null;
  /** `source.sync_failed` / `llm.unreachable` —— 措辞在 i18n 里按这个查 */
  kind: string;
  severity: "info" | "warning" | "error";
  /** 这一组几次 */
  count: number;
  /** 其中我没读过的几次 */
  unread: number;
  latest_at: string;
  /** 跟 latest_at 一起圈出这一组，标已读时原样发回去 */
  earliest_at: string;
  /** 明细，最多几条，新的在前 */
  lines: {
    name?: string;
    error?: string;
    job?: string;
    warnings?: {
      kind: string;
      detail: Record<string, unknown>;
    }[];
  }[];
};
