// 中文语言包。结构由 en.ts 定死（`Strings = typeof en`）——漏一条、多一条、
// 函数签名对不上，都是编译错误。这是唯一靠得住的同步办法：512 条字符串靠人眼对不齐。
//
// 术语约定：知识库 / 工作区 / 本体 / 类 / 实体 / 关系 / 属性 / 事实 / 证据 /
// 抽取 / 摄入 / 来源 / 文本块 / 图谱 / 审核 / 冲突 / 合并 / 置信度 / 时态 /
// 函数性 / 提示词 / 三元组。审核页专属基准见 docs/design/review-glossary.md。
//
// **不译的东西**：品牌字标（Utopia / Persona / Charter）、标识符（key、IRI）、
// 产品名（DeepSeek、Ollama…）、URL。字标不译是因为它们是标记不是词。
import type { Strings } from "./en";

export const zh: Strings = {
  err: {
    bad_email: "这看起来不像一个邮箱地址。",
    password_too_short: "密码至少 8 位。",
    bad_display_name: "显示名需要 1–64 个字符。",
    wrong_password: "当前密码不对。",
    registration_closed: "本部署已关闭自助注册——请找管理员开通账户。",
    no_chat_model: "还没有配置对话模型。到「管理 → 模型」里配一个。",
    // 对话流里没答成的那一轮：`error` 帧带的 code（服务端的英文原句只给日志）
    answer_empty: "模型没有给出回答，请再问一次。",
    answer_tool_text: "模型把工具调用写成了正文，没有作答，请再问一次。",
    answer_tool_call: "查证次数用完后模型仍在调用工具，请再问一次。",
    answer_too_long: "回答超出了长度上限，没有保留。",
    answer_failed: "这次没能答完，请再问一次。",
    answer_not_saved: "回答没能保存，请稍后再试。",
    search_failed: "没能检索文档。",
    mapping_search_failed: "没能检索相关数据映射。",
    stream_ended: "回答的连接意外中断了。重新打开这个对话，看看结果如何。",
    stream_lagged: "这个页面跟不上回答的速度，请重新打开这个对话。",
    model_out_of_credit: "模型账号付不起这次请求。去给账号充值，或者在「管理 → 模型」里换一个能用的端点。",
    model_rate_limited: "模型端点在限流，稍等一会儿再问。",
    model_unavailable: "模型端点暂时不可用，请稍后再试。",
    model_unreachable: "模型端点没有给出可用的回答。去「管理 → 模型」里检查端点地址。",
    context_too_long: "这场对话超出了模型的上下文长度。请新建一场对话。",
    model_rejected: "模型端点拒绝了这次请求。去「管理 → 模型」里检查模型设置。",
    answer_running: "这个对话里还有一个回答正在生成，等它写完再试。",
    retry_answered: "这个问题已经有回答了，或者后面已经接着问了别的。",
    retry_not_question: "只有问题可以重答。",
    retry_needs_conversation: "重答要指明问题所在的对话。",
    bad_upload: "这次上传读不出来。",
    upload_read_failed: "文件没能读完。",
    no_files: "没有附带文件。",
    upload_needs_folder: "文件只能上传到「文件夹」类型的来源里。",
    empty_file: "这个文件是空的。",
    file_too_large: "文件太大了——上限是 8 MB。",
    bad_ontology_file: "这不是一个能读的 OWL 或 RDFS 文件。",
    bad_name: "名称需要 1–64 个字符。",
    default_kb_open: "默认知识库对所有人开放——需要私密空间就另建一个。",
    default_kb_undeletable: "默认知识库不能删除。",
    last_owner_demote: "这是最后一位所有者——先把另一个人提上来。",
    last_owner_remove: "这是最后一位所有者——先把所有权交出去。",
    key_required: "需要填 key。",
    forms_required: "至少选一个这个关系涵盖的说法。",
    bad_key: "key 只能用小写字母、数字和下划线，最长 40 个字符。",
    self_parent: "一个类不能是自己的父类。",
    parent_cycle: "那个类已经在这个类下面了——层级会成环。",
    bad_lang: "选一个支持的语言。",
    attr_needs_class: "属性必须挂在某个类上。",
    builtin_name_attribute: "名字属性是内建的，不能修改。",
    attr_has_no_link:
      "属性没有逆，也没有父属性——它的宾语是字面值，谈不上反过来指回来。",
    link_target_is_attr: "要选一条关系，不是属性——属性的值是字面量。",
    sub_property_self: "一条关系不能是自己的父属性。",
    unknown_relation: "这个知识库里没有这条关系。",
    entity_name_required: "名称不能为空。",
    entity_name_too_long: "名称太长了——最多 100 个字符。",
    unknown_entity_type: "这个类不在当前本体里。",
    nothing_to_update: "没有要改的内容。",
    self_merge: "实体不能合并到自己身上。",
    close_at_required: "选一个这条事实结束的日期——新的那条没说自己何时开始。",
    empty_query: "输入点什么再检索。",
    no_data_sources: "这个知识库没有挂载任何数据库。",
    // 授权是逐工作区的（0014）：源没授权给本库所属的工作区
    source_not_granted:
      "这个数据源没有授权给本工作区。请部署管理员在「管理 → 数据源」里授权。",
    memory_source_permanent: "「记忆」是知识库自带的来源，会一直在。",
    source_name_required: "给这个来源起个名字。",
    bad_cron: "这个 cron 表达式解析不了。",
    bad_cron_fields: "cron 表达式有五段：分 时 日 月 周。",
    ds_name_required: "给这个数据源起个名字。",
    only_postgres: "目前只支持 PostgreSQL。",
    bad_conn_string: "连接串要以 postgres:// 开头",
    // 刷新结构失败；引擎的原话走 detail（括号里那句）
    schema_sync_failed:
      "库表结构没能读出来——引擎的原话在括号里。确认连接串里的库、schema 与账号权限，" +
      "再点「刷新结构」试试。",
    concurrency_range: "填一个 1 到 256 之间的数。",
    inference_off: "这个库没有打开物化推理。到设置里开。",
    bad_resolution: "这不是一个有效的裁决。",
    empty_state_span: "起止相同的状态任何时刻都不成立。给一个晚于起点的终点，或者让它开着。",
    unknown_marks: "单个日期标的是开始、结束，或者都不是。",
    marks_needs_state: "只有状态属性才说单个日期标的是什么，事件与恒常属性不说。",
  },
  errDetail: (msg: string, detail: string) => `${msg}（${detail}）`,
  toast: {
    copyFailed: "无法复制，请选中文字后手动复制。",
  },

  ask: {
    streamInterrupted: "回答连接已中断，请重新打开会话查看状态。",
    step: {
      failed: "失败",
      documentNotFound: "未找到文档",
      entityNotFound: "未找到实体",
      sourceNotFound: "没有这个数据源",
      unknownTool: "未知工具",
      unparsed: "参数不完整",
      missing: (param: string) => `缺少 ${param}`,
      invalid: (param: string) => `${param} 无效`,
      sources: (n: number) => `${n} 个来源`,
      sections: (n: number) => `${n} 段`,
      matches: (n: number, total?: number) =>
        total === undefined ? `${n} 个匹配` : `${n} 个匹配（共 ${total} 个）`,
      facts: (n: number, at: string | null, recorded: string | null) =>
        `${at ? `${at} 时的 ` : ""}${n} 条事实${recorded ? `，${recorded}` : ""}`,
      recordedBy: (t: string) => `按 ${t} 时的记录`,
      recordedBefore: (t: string) => `按 ${t} 之前的记录`,
      linked: (n: number, total: number) =>
        n === total ? `关联 ${n} 个` : `关联 ${total} 个，列出 ${n} 个`,
      dated: (n: number, total: number) =>
        n === total ? `${n} 条有日期的事实` : `${total} 条有日期的事实，列出 ${n} 条`,
      paths: (n: number, more: boolean, hops: number) =>
        n === 0 ? "没有路径" : `${n}${more ? "+" : ""} 条路径，最短 ${hops} 跳`,
      changes: (n: number, more: boolean) =>
        n === 0 ? "没有变更" : `${n}${more ? "+" : ""} 处变更`,
      now: "现在",
      rows: (n: number, more: boolean) => `${n}${more ? "+" : ""} 行`,
      rules: (n: number) => (n === 0 ? "无" : `${n} 条规则`),
      marked: (n: number) => `标出 ${n} 处`,
    },
  },
  origin: {
    ocr: (page: number | null) => (page === null ? "OCR 识别" : `OCR 识别 · 第 ${page} 页`),
    transcribed: (span: string | null, speakers: string[]) =>
      ["转写", span, speakers.length > 0 ? speakers.join("、") : null]
        .filter(Boolean)
        .join(" · "),
    described: "模型描述",
  },
  settings: {
    datasources: {
      connString: "连接串，前缀决定引擎",
      engineRaw: "连接串",
      fHost: "主机",
      fPort: "端口",
      fDatabase: "库",
      fUser: "用户",
      fPassword: "密码",
      fCatalog: "Catalog",
      fSchema: "Schema",
      fToken: "令牌",
      fWarehouse: "Warehouse",
      fWarehouseId: "Warehouse ID",
      fAccount: "账号主机",
    },
  },
  ontology: {
    ruleOpGt: "大于",
    ruleOpGte: "不小于",
    ruleOpLt: "小于",
    ruleOpLte: "不大于",
    ruleOpBetween: "介于",
    ruleOpIn: "属于",
    ruleOpNotIn: "不属于",
    ruleOpPresent: "有记录",
  },
  review: {
    alignmentConflict: "此裁决与当前状态冲突。请刷新并核对后再试。",
    alignmentKindWordBusy: "这个类别词正在被其他操作更新，请稍后重试。",
  },
};
