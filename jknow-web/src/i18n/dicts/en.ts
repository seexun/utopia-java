// 英文语言包。这一份是**结构的权威**：`Strings = typeof en`，其余语言包按它定型，
// 漏一条就编译不过（见 docs/decisions/0004）。
//
// 加新文案时先加在这里，再补其余语言包——顺序反了会得到一个类型错误，那正是本意。
export const en = {
  /** 服务端校验错误的措辞。key = 服务端给的 code；缺一条就退回英文原句，不会崩。
      契约守卫（调错接口才碰得到）刻意不在这里——它们的读者是开发者 */
  err: {
    // 系统信息（名称与 logo）：上传与改名的 422
    branding_name_invalid: "The system name must be 1 to 40 characters on one line.",
    branding_logo_too_large: "The logo must be at most 200 KB.",
    branding_logo_type: "The logo must be an SVG or PNG image.",
    branding_logo_unsafe:
      "This SVG contains scripts, external links or animation, so it cannot be used as a logo.",
    // 5xx 的统一口径：服务端原文（"Internal server error" 之类）对人没有信息量
    server_internal:
      "Internal server error. Please try again later or contact the administrator.",
    bad_email: "That doesn't look like an email address.",
    password_too_short: "Password must be at least 8 characters.",
    bad_display_name: "Display name must be 1-64 characters.",
    wrong_password: "Current password is incorrect.",
    registration_closed:
      "Sign-up is closed on this deployment — ask an administrator for an account.",
    no_chat_model:
      "No chat model configured yet. Set one under Configuration → Models.",
    // 对话流里没答成的那一轮：`error` 帧带的 code（服务端的英文原句只给日志）
    answer_empty: "The model returned an empty answer. Ask again.",
    answer_tool_text:
      "The model wrote a tool call as text instead of answering. Ask again.",
    answer_tool_call:
      "The model kept calling tools after its lookups ran out. Ask again.",
    answer_too_long: "The answer went past the size limit and was not kept.",
    answer_failed: "The answer could not be completed. Ask again.",
    answer_not_saved: "The answer could not be saved. Try again later.",
    search_failed: "The documents could not be searched.",
    mapping_search_failed: "Relevant data mappings could not be retrieved.",
    stream_ended:
      "The answer stream ended unexpectedly. Reopen the conversation to check its status.",
    stream_lagged:
      "This page fell behind the answer stream. Reopen the conversation.",
    model_out_of_credit:
      "The model account cannot pay for this request. Top it up, or pick another endpoint under Configuration → Models.",
    model_rate_limited:
      "The model endpoint is rate limiting. Wait a moment and ask again.",
    model_unavailable:
      "The model endpoint is unavailable right now. Try again shortly.",
    model_unreachable:
      "The model endpoint gave no usable answer. Check its address under Configuration → Models.",
    context_too_long:
      "This conversation is too long for the model. Start a new conversation.",
    model_rejected:
      "The model endpoint refused the request. Check the model settings under Configuration → Models.",
    // 重答（#936）被拒。生成中又来一个新问题（#961）也是 409；两边用同一个 code
    answer_running:
      "An answer is still being written in this conversation. Wait for it to finish.",
    retry_answered:
      "That question already has an answer, or the conversation went on after it.",
    retry_not_question: "Only a question can be answered again.",
    retry_needs_conversation:
      "A retry needs the conversation its question is in.",
    bad_upload: "That upload could not be read.",
    upload_read_failed: "The file could not be read to the end.",
    no_files: "No file was attached.",
    upload_needs_folder: "Files can only be uploaded into a folder source.",
    empty_file: "That file is empty.",
    file_too_large: "That file is too large — the limit is 8 MB.",
    // 导入（RDF、表格）的几条：文件上限与文档上传不同
    import_file_too_large: "That file is too large — the limit is 32 MB.",
    bad_rdf_file: "That is not a readable RDF file.",
    too_many_triples: "That file has more than 500,000 triples.",
    bad_table_file: "That table could not be read.",
    unsupported_table_format: "Only CSV, TSV, xlsx and xls tables are supported.",
    empty_table: "That table has no data rows.",
    sheet_not_found: "That sheet is not in this file.",
    too_many_rows: "That table has more than 200,000 data rows — split it and import again.",
    too_many_cells: "More than 1,000,000 cells to import — map fewer columns.",
    bad_mapping: "The mapping is incomplete: it needs an entity class and a name column.",
    unknown_entity_class: "The entity class in the mapping is not in this knowledge base.",
    column_not_in_table: "A column in the mapping is not in that table.",
    duplicate_column:
      "Two columns share a name, so the mapping cannot tell them apart — rename one of them.",
    name_column_mapped:
      "The name column cannot also map to an attribute or a relation (the name is recorded anyway).",
    column_mapped_twice: "One column is mapped twice.",
    unknown_target: "The attribute or relation in the mapping is not in this knowledge base.",
    target_out_of_domain:
      "The attribute or relation in the mapping does not apply to the chosen entity class.",
    file_missing: "The imported file is no longer in the file store.",
    bad_name: "Name must be 1-64 characters.",
    default_kb_open:
      "The default knowledge base stays open to everyone — create a separate one for private work.",
    default_kb_undeletable: "The default knowledge base cannot be deleted.",
    last_owner_demote: "This is the last owner — promote someone else first.",
    last_owner_remove: "This is the last owner — hand ownership over first.",
    key_required: "A key is required.",
    forms_required: "Pick at least one phrase this relation covers.",
    bad_key:
      "Keys are lowercase, letters digits and underscores only, up to 40 characters.",
    self_parent: "A class cannot be its own parent.",
    parent_cycle:
      "That class is already below this one — the hierarchy would loop.",
    bad_lang: "Pick a supported language.",
    attr_needs_class: "An attribute has to belong to a class.",
    builtin_name_attribute:
      "The name attribute is built in and cannot be edited.",
    attr_has_no_link:
      "An attribute has no inverse and no super-property — its value is a literal, not something to point back from.",
    link_target_is_attr:
      "Pick a relation, not an attribute — an attribute's value is a literal.",
    sub_property_self: "A relation cannot be its own super-property.",
    unknown_relation: "That relation is not in this knowledge base.",
    entity_name_required: "Name cannot be empty.",
    entity_name_too_long: "Name is too long — 100 characters at most.",
    unknown_entity_type: "That class is not in this ontology.",
    nothing_to_update: "Nothing to change.",
    self_merge: "An entity cannot be merged into itself.",
    close_at_required:
      "Pick the date this fact ended — the new one does not say when it started.",
    empty_query: "Type something to search for.",
    no_data_sources: "No databases are mounted on this knowledge base.",
    // 授权是逐工作区的（0014）：源没授权给本库所属的工作区
    source_not_granted:
      "This data source is not granted to this workspace. Ask a deployment admin to grant it in Configuration → Data sources.",
    memory_source_permanent:
      "The Memory source is part of the knowledge base and stays.",
    source_name_required: "Give this source a name.",
    bad_cron: "That cron expression could not be parsed.",
    bad_cron_fields:
      "A cron expression has five fields: minute hour day month weekday.",
    ds_name_required: "Give this data source a name.",
    only_postgres: "Only PostgreSQL is supported for now.",
    bad_conn_string: "A connection string starts with postgres://",
    // 刷新结构失败；引擎的原话走 detail（括号里那句）
    schema_sync_failed:
      "The schema could not be read — the engine's own message is in parentheses. Check " +
      "the catalog, schema and account privileges in the connection string, then try Refresh schema again.",
    concurrency_range: "Pick a number between 1 and 256.",
    inference_off:
      "Materialized inference is off for this knowledge base. Turn it on in Settings.",
    bad_resolution: "That is not a valid decision.",
    empty_state_span:
      "A state that ends where it starts holds at no moment. Give an end after the start, or leave it open.",
    unknown_marks: "A single date marks the start, the end, or neither.",
    marks_needs_state:
      "Only a state property says what a single date marks. Events and timeless properties don't.",
    // SPARQL 端点（图谱查询页）的拒绝原因
    sparql_busy: "Too many queries are running — wait a few seconds and try again.",
    sparql_missing_query: "The query is empty.",
    sparql_graph_param:
      "This endpoint serves one knowledge base — default-graph-uri / named-graph-uri cannot be set.",
    sparql_bad_accept: "The Accept header could not be read.",
    sparql_media_type:
      "Send the query as application/sparql-query or as a form field.",
    sparql_syntax: "The query has a syntax error.",
    sparql_dataset_clause:
      "FROM / FROM NAMED are not allowed here — the endpoint always serves this knowledge base.",
    sparql_quad_template:
      "CONSTRUCT takes a triple template; GRAPH inside the template is not supported.",
    sparql_service_disabled:
      "SERVICE is disabled — queries cannot reach other endpoints.",
    sparql_not_acceptable: "That result format does not go with this query type.",
    graph_too_large:
      "This knowledge base has more than 2,000,000 current triples or entity-to-entity facts — too large to load into memory.",
    sparql_scan_limit:
      "The query reads too many triples and was stopped — add conditions to narrow it down.",
    sparql_timeout:
      "The query did not finish within 30 seconds — narrow it down and try again.",
    // 图算法（图谱页的路径 / 中心度）的拒绝原因
    graph_busy:
      "Too many graph computations are running — wait a few seconds and try again.",
    graph_timeout:
      "The computation did not finish within 30 seconds — narrow it down and try again.",
    graph_scope_required:
      "This graph is too large for whole-graph betweenness. Select an entity and compute around it.",
    graph_same_endpoints: "The two ends are the same entity.",
    graph_unknown_kind: "Unknown centrality kind."
  },
  /** 机器给的补充（cron 解析器的原话之类）缀在措辞后面 */
  errDetail: (msg: string, detail: string) => `${msg} (${detail})`,
  toast: {
    saved: "Saved",
    created: "Created",
    deleted: "Deleted",
    added: "Added to the ontology",
    // 哪一处复制不成都说这一句：页面没有剪贴板 API，浏览器也不让用老办法复制
    copyFailed: "Could not copy. Select the text and copy it by hand."
  },
  account: {
    /* 侧边栏账户分组标题（规格定名，终审 I-3） */
    groupPersonal: "Personal Center",
    /* 网页标题用的短名：`Utopia | Persona` */
    titleTag: "Persona",
    profile: "Profile",
    cancel: "Cancel",
    colLastUsed: "Last used",
    colCreated: "Created",
    usersNav: "Users",
    adminChip: "Admin",
    backToApp: "← Back to app",
    profileTitle: "Profile",
    displayName: "Display name",
    email: "Email",
    save: "Save",
    passwordTitle: "Change password",
    currentPassword: "Current password",
    newPassword: "New password",
    changePassword: "Update password",
    passwordChanged: "Password updated",
    sso: {
      title: "Single sign-on",
      linkedAs: (subject: string) => `Linked as ${subject}`,
      notLinked: "Not linked.",
      link: "Link identity",
      unlink: "Unlink",
      unlinkTitle: "Unlink single sign-on?",
      linked: "Identity linked. You can now sign in with SSO.",
      unlinked: "Identity unlinked."
    },
    language: "Language",
    kbsNav: "Knowledge bases",
    kbsTitle: "Knowledge bases",
    kbsFilter: "Filter by name…",
    kbsLoadFailed: "Could not load your knowledge bases.",
    clearFilter: "Clear filter",
    kbOpen: "Open",
    kbRestricted: "Restricted",
    kbNameLabel: "Knowledge base",
    kbRoleLabel: "My role",
    kbDocsLabel: "Docs",
    kbMembersLabel: "Members",
    kbAccessLabel: "Access",
    addedBy: (name: string, date: string) => `Added by ${name} · ${date}`,
    joinedOn: (date: string) => `Joined ${date}`,
    openToEveryone: "Open to everyone",
    openKb: "Open",
    /* 个人令牌页（0014 / 0016 A2）：给 agent 的钥匙，以这个人的身份行事 */
    tokensNav: "Agents & tokens",
    tokensTitle: "Personal access tokens",
    newToken: "New token",
    tokenName: "Name",
    tokenNamePlaceholder: "My laptop",
    tokenScope: "Scope",
    scopeRead: "Read",
    scopeWrite: "Write",
    tokenKbs: "Knowledge bases",
    tokenExpires: "Expires",
    expiresDays: (n: number) => `${n} days`,
    expiresNever: "Never",
    issueToken: "Create token",
    issuedTitle: "Copy it now. It will not be shown again.",
    copy: "Copy",
    copied: "Copied",
    mcpTitle: "MCP client configuration",
    mcpBase: "Base",
    noTokens: "No tokens yet.",
    allBases: "All bases",
    nBases: (n: number) => `${n} base${n === 1 ? "" : "s"}`,
    neverUsed: "never used",
    noExpiry: "no expiry",
    revoke: "Revoke",
    revokeConfirm: "Revoke?",
    revokedOn: (d: string) => `revoked ${d}`,
    tokenDone: "Done",
    roleNames: {
      owner: "Owner",
      admin: "Admin",
      editor: "Editor",
      viewer: "Viewer"
    } as Record<string, string>
  },
  docs: {
    backTitle: (name: string) => `Back to ${name}`,
    searchPlaceholder: "Search the docs…",
    noResults: "No matches."
  },
  // 告警的措辞在客户端，按 kind 查——服务端只发 kind 与 detail，
  // 不产出展示文案（docs/decisions/0004）
  alerts: {
    title: "Alerts",
    badgeLabel: "Alerts",
    empty: "Nothing needs attention",
    markAllRead: "Mark all read",
    // 说清搜的是什么：标题的措辞在客户端，服务端搜不到它，
    // 所以别让人以为输入 "sync failed" 会有结果
    searchPlaceholder: "Search sources, knowledge bases, errors",
    noMatch: "Nothing matches",
    andMore: (n: number) => `and ${n} more`,
    system: "System",
    partialRows: (sheet: string, read: number, total: number) =>
      `${sheet}: read ${read} of ${total} rows`,
    partialRecords: (read: number, total: number) =>
      `read ${read} of ${total} records`,
    // kind → 一句说清出了什么事。第二句说该做什么——这才是告警比日志多出来的东西。
    // **一条告警就是一次故障**，所以标题里没有数量
    kinds: {
      "source.sync_failed": {
        title: "A source failed to sync",
        hint: "Nothing new came in from it. Check the source's settings."
      },
      "data_source.schema_sync_failed": {
        title: "A data source is mounted, but its schema is not",
        hint: "Ask cannot see which tables exist, so it will guess column names. Check the connection, then use Refresh schema."
      },
      "mapping.exploration_empty": {
        title: "Mapping exploration proposed nothing",
        hint: "The model read the mounted schema but found no metric or dimension to propose. Refresh the schema under Data mapping > Data sources, add column comments if you can, then run Explore again."
      },
      "llm.unreachable": {
        title: "The model endpoint gave no usable answer",
        hint: "Extraction and embedding are stopped. Check the endpoint URL in Configuration → Models."
      },
      "llm.rate_limited": {
        title: "The model endpoint is rate limiting us",
        hint: "Documents were retried and still turned away, so some are missing facts. Lower model concurrency in Configuration → Deployment, or raise the quota on the account."
      },
      "llm.out_of_credit": {
        title: "The model account cannot pay for requests",
        hint: "Extraction and embedding are stopped and will not resume on their own. Top up the account, or set an endpoint that can serve in Configuration → Models."
      },
      "document.needs_reader": {
        title: "A file needs a model to be read",
        hint: "Scans and images need a document-reading service, and recordings need a transcription model that labels speakers. Each line says what was missing. The file is kept and nothing was read from it yet; it is read as soon as the reader is saved under Configuration → Models."
      },
      "document.contents_truncated": {
        title: "A file was only partly read",
        hint: "A parser safety cap was reached. The line says which sheet or record range was left out; search and answers do not contain the omitted part."
      },
      "governance.tripped": {
        title: "The agent stopped deciding on its own",
        hint: "Two of its merges were reverted within seven days, so the switch went off. Look at what it did under Review → Agent, then turn it back on in the base settings when you want it to resume."
      }
    } as Record<string, { title: string; hint: string } | undefined>,
    // 没见过的 kind 也要能显示：新告警源上线时前端可能还没更新
    unknownKind: (kind: string) => kind,
    /** 修好之后接着跑（#216） */
    runAgain: "Run those again",
    requeued: (n: number) =>
      n === 1 ? "1 job back in the queue" : `${n} jobs back in the queue`
  },

  kbScope: {
    deniedTitle: "You don't have access to this knowledge base",
    missingTitle: "This knowledge base is gone",
    myKbs: "My knowledge bases"
  },
  /* 菜单入口的引导卡（P3）：kb-entry 解析不出工作区/库（无工作区且非管理员/
     建库 403——fetchKbsForWorkspace 静默回落空表）时，等待 8s 后以引导卡替代
     静默的「加载中」。状态一句话，动作在按钮上。 */
  kbEntry: {
    guideTitle: "You are not in any workspace yet",
    retry: "Reload"
  },
  nav: {
    ask: "Chat",
    search: "Search",
    graph: "Graph",
    sparql: "SPARQL",
    signOut: "Sign out",
    docs: "Docs",
    loading: "Loading…",
    serverUnreachable:
      "Something went wrong on the server. Please try again later.",
    notFound: "Page not found.",
    returnHome: "Return home",
    reportIssue: "Report an issue",
    refresh: "Refresh"
  },
  /* 空状态的共用文案（#313）。
     **状态一句话，动作在按钮上，不解释原理。** 从前这里是一整段：
     「图是空的。先去 基础配置 → 模型 配置对话模型，然后在文库上传文档——
     实体和关系会自动抽取。」——一句话里塞了状态、两个动作和一段原理，
     而盯着空页面的人要的是下一步点哪儿。原理属于文档，不属于空状态 */
  steps: {
    noModel: "No chat model yet.",
    /* 配模型要工作区管理员，别人只能去找人——所以话不同，按钮也不给 */
    noModelAsk: "No chat model yet. Ask an administrator.",
    configureModel: "Configure model",
    noDocs: "No documents yet.",
    upload: "Upload a document",
    processing: (n: number) => `Reading ${n} document${n === 1 ? "" : "s"}…`,
    viewProgress: "View progress",
    someFailed: (n: number) => `${n} document${n === 1 ? "" : "s"} failed.`,
    /* 文档齐了、抽取也跑完了，图还是空的：不是「还没开始」，是没抽出东西 */
    nothingExtracted: "Nothing extracted yet.",
    openLibrary: "Open Library"
  },
  login: {
    signIn: "Sign in",
    displayName: "Display name",
    email: "Email",
    githubUrl: "https://github.com/deeplethe/utopia",
    username: "Username",
    password: "Password",
    remember: "Remember me",
    signingIn: "Signing in…",
    usernameRequired: "Enter your username",
    passwordRequired: "Enter your password",
    sloganLine1: "Scattered knowledge,",
    sloganLine2: "one connected graph",
    sloganTags: "Library · Graph · Answers",
    valueWords: "Library|Graph|Answers",
    sloganCaps: "KNOWLEDGE · GRAPH · ANSWERS",
  },
  legal: {
    backToSignIn: "← Back to sign in",
    privacy: {
      title: "Privacy policy",
      sections: [
        {
          h: "A self-hosted platform",
          body: [
            "Utopia runs entirely on infrastructure chosen by the organization that deployed it (the operator). The Utopia project has no access to this deployment: the software sends no telemetry, no analytics and no crash reports to anyone."
          ]
        },
        {
          h: "What this instance stores",
          body: ["Everything below lives on the operator's own servers:"],
          bullets: [
            "Account details — your email address, display name and a hash of your password.",
            "Content — uploaded documents, text extracted from them, search indexes and embeddings, and the knowledge graph (entities, relations and their sources) built from that content.",
            "Activity — your conversations with the assistant, review decisions and ingestion logs, kept so the features that need them can work."
          ]
        },
        {
          h: "Where data can leave this server",
          body: [
            "If the operator configures an external model provider for chat or embeddings, excerpts of documents and your messages are sent to that provider to answer questions and index content. Which provider — or whether a fully local model is used — is a deployment setting. Nothing else is sent anywhere."
          ]
        },
        {
          h: "Who can see what",
          body: [
            "Access follows knowledge-base roles: viewers see the knowledge bases they were granted, editors can change content, admins manage members and settings. Deployment administrators can create accounts and see the user list."
          ]
        },
        {
          h: "Retention and deletion",
          body: [
            "Deleting a document removes it from the base and retires the facts that had no other source; facts with another source keep it as provenance. The content is kept so the deletion can be undone; a deleted document can be restored, and a re-upload of the same file restores it too. A knowledge-base admin can purge a deleted document, which removes its stored content for good. Deleting a knowledge base permanently removes its documents, graph and sources."
          ]
        },
        {
          h: "Questions",
          body: [
            "This deployment is run by your organization. For questions about how your data is handled here, contact its administrator."
          ]
        }
      ]
    },
    terms: {
      title: "Terms of use",
      sections: [
        {
          h: "About these terms",
          body: [
            "This instance of Utopia is operated by the organization that deployed it, not by the Utopia project. Your use of it is governed by that organization's own policies; these default terms cover the basics until the operator replaces them."
          ]
        },
        {
          h: "Your account",
          body: [
            "Keep your credentials to yourself. Administrators may create, suspend or remove accounts in line with the operator's policies."
          ]
        },
        {
          h: "Acceptable use",
          body: [],
          bullets: [
            "Upload only content you are authorized to store and share within your organization.",
            "Respect access levels: do not attempt to view or change knowledge bases beyond the roles you were granted.",
            "Do not use the platform to store or spread unlawful content."
          ]
        },
        {
          h: "AI-generated answers",
          body: [
            "Answers from the assistant are generated from your organization's documents by a language model, with citations. They can be wrong or incomplete — verify against the cited sources before relying on them."
          ]
        },
        {
          h: "The software",
          body: [
            "Utopia is open-source software provided “as is”, without warranty of any kind. Responsibility for operating this deployment — including backups, availability and compliance — lies with the operator."
          ]
        }
      ]
    }
  },
  library: {
    /** 删除是墓碑（#268）：说清作废了几条事实，并给撤销 */
    deletedWithFacts: (n: number) =>
      n === 0
        ? "Document deleted"
        : n === 1
          ? "Document deleted · 1 fact retired with it"
          : `Document deleted · ${n} facts retired with it`,
    undo: "Undo",
    restored: "Document restored",
    /** 「已删除」视图与真删（#268 下半） */
    deleted: "Deleted",
    colDeleted: "Deleted",
    restore: "Restore",
    purge: "Purge",
    purgeTitle: "Purge this document?",
    purgeConfirm: "Purge",
    purged: "Content purged",
    deletedEmpty:
      "Nothing deleted. Deleted documents wait here until they are restored or purged.",
    title: "Library",
    upload: "Upload files",
    uploading: "Uploading…",
    uploadFailed: "Upload failed",
    dropLabel: "Drag files here, or click “Upload files”",
    formats:
      "PDF · Word · Excel · PowerPoint · Markdown · HTML · TXT · CSV and more",
    emptyPull: "No documents yet",
    filterPlaceholder: "Filter by name",
    filterNoMatch: "No documents match your filter.",
    anyStatus: "Any extraction state",
    extractStatus: "Extraction state",
    statusFailed: "Failed",
    statusDone: "Extracted",
    statusQueued: "Queued",
    statusExtracting: "Extracting",
    statusNone: "Not extracted",
    retryFailed: (n: number) => `Retry ${n} failed`,
    retryQueued: (n: number) => `${n} queued for extraction`,
    colFile: "File",
    colStatus: "Status",
    colGraph: "Graph",
    colChunks: "Chunks",
    colSize: "Size",
    colSource: "Source",
    delete: "Delete",
    extract: "Extract",
    reExtract: "Re-extract",
    reprocess: "Reprocess",
    // 抽取进度（当前视图内聚合，SSE 推动刷新）
    extractProgress: (done: number, total: number) =>
      `Extracting · ${done} / ${total}`,
    // 失败详情：chip 可点开，不再只有 tooltip
    errorTitle: "Failure details",
    errorParse: "Ingestion pipeline",
    errorGraph: "Graph extraction",
    copyError: "Copy",
    errorCopied: "Error copied",
    /* 抽取丢弃：事实抽出来了却没能落地。此前完全无声——图里少了东西，没人说得出少了什么 */
    dropsChip: (n: number) => `${n} dropped`,
    dropsTitle: "Facts that did not land",
    dropsExample: "e.g.",
    dropReason: {
      object_missing: "Relation had no object",
      malformed_item: "The model's item did not fit the schema",
      truncated_reply: "The model's reply was cut off",
      quote_not_in_chunk:
        "Kept, but the quoted sentence is not in the text verbatim",
      value_not_in_quote: "The value is not in its own quoted sentence",
      time_not_in_quote: "A time mention's words are not in the text",
      unknown_ref: "The item points at nothing in the reply",
      name_not_in_text: "An extra name is not in the passage",
      name_claimed_by_another: "An extra name is already another thing's name",
      chunk_unextracted: "A passage the endpoint could not answer for",
      phrase_is_value: "Kept, but the phrase is the value itself",
      phrase_is_subject: "Kept, but the phrase is the subject's own name",
      object_undeclared: "Kept, but the object was not listed and is written as a value",
      out_of_scope: "Outside what this knowledge base records"
    } as Record<string, string>,
    // 来源级重抽：不危险，只是费时费钱——轻确认，文案直说成本与保留项
    reExtractSource: "Re-extract",
    reExtractTitle: "Re-extract this source?",
    reExtractConfirm: "Re-extract",
    queuedDocs: (n: number) => `${n} document${n === 1 ? "" : "s"} queued`,
    // 全库重建：毁灭性——打字级确认
    rebuild: "Rebuild graph",
    rebuildTitle: "Rebuild the knowledge graph?",
    // 页头「更多」菜单入口（三点图标按钮）的无障碍名称
    moreActions: "More actions",
    // 「重建」二字说不出会清掉什么——全站唯一留了后果说明的确认框
    rebuildWarning:
      "Every entity, fact, merge and pending review in this knowledge base is permanently removed, then all documents are re-extracted from scratch. Documents, search indexes, the ontology and the decision ledger are untouched.",
    rebuildConfirm: "Rebuild permanently",
    rebuildDone: (e: number, f: number, q: number) =>
      `Cleared ${e} entities and ${f} facts · ${q} documents queued`,
    status: {
      pending: "Queued",
      parsing: "Parsing",
      indexing: "Indexing",
      embedding: "Embedding",
      ready: "Ready",
      failed: "Failed"
    },
    graphStatus: {
      none: "—",
      queued: "Queued",
      extracting: "Extracting",
      done: "Done",
      failed: "Failed",
      skipped: "Not extracted"
    },
    sources: "Sources",
    allDocs: "All documents",
    uploads: "Uploads",
    sourceType: "Type",
    sourceKinds: {
      folder: "Folder",
      url: "URLs",
      rss: "RSS feed",
      api: "API",
      statements: "Statements",
      custom: "Custom",
      github_issues: "GitHub issues",
      jira_issues: "Jira issues",
      s3: "S3 / MinIO",
      azure_blob: "Azure Blob",
      gcs: "Google Cloud Storage",
      webdav: "WebDAV",
      notion: "Notion",
      database: "Database"
    },
    ingestGuide: "Read the ingest guide →",
    ingestGuideTitle: "Ingest interface guide",
    endpointField: "Endpoint URL",
    endpointCopied: "Endpoint URL copied",
    copyEndpoint: "Click to copy the full URL",
    // api 来源的推送状态（queued/running 不会出现，仅为类型完备）
    pushStatus: {
      never: "No pushes yet",
      queued: "—",
      running: "—",
      ok: "Push received",
      failed: "Push failed"
    },
    tokenTitle: "Source token",
    tokenWarning:
      "Anyone holding this token can push documents into this source. Rotate it if it leaks — the old token stops working immediately.",
    tokenUsage: "Send it with every push as:",
    tokenCopied: "Token copied",
    viewToken: "Token",
    rotateToken: "Rotate",
    noToken: "This source has no token yet — generate one to start pushing.",
    generateToken: "Generate token",
    close: "Close",
    authHeaderField: "Authorization header (optional, never shown again)",
    syncNow: "Sync now",
    syncStatus: {
      never: "Never synced",
      queued: "Queued",
      running: "Syncing…",
      ok: "Synced",
      failed: "Sync failed"
    },
    lastSyncAdded: (n: number) => `+${n} last sync`,
    sourceName: "Name",
    urlsField: "Page URLs (one per line)",
    feedUrl: "Feed URL",
    rssContentMode: "RSS content mode",
    rssModeFeed: "Feed content only",
    rssModeFull: "Full article content (new items)",
    rssModeFeedShort: "Feed only",
    rssModeFullShort: "Full articles",
    // 五个数一起读，所以收一个对象：分开传五个位置参数，调换两个不会有人发现
    rssHydrationCounts: (c: {
      pending: number;
      queued: number;
      retrying: number;
      complete: number;
      terminal: number;
    }) =>
      `pending ${c.pending} · queued ${c.queued} · retrying ${c.retrying} · complete ${c.complete} · terminal ${c.terminal}`,
    repoField: "Repository (owner/name)",
    jiraUrlField: "Jira site URL",
    jiraProjectField: "Project key",
    s3BucketField: "Bucket",
    s3PrefixField: "Prefix (optional — without one the whole bucket is read)",
    s3EndpointField: "Endpoint (leave empty for AWS S3)",
    s3RegionField: "Region",
    s3KeyField: "Access key ID",
    s3SecretField: "Secret access key",
    azAccountField: "Storage account name",
    azKeyField: "Account key",
    gcsKeyField: "Service account JSON (paste the whole file)",
    davUrlField: "Server URL",
    davPathField: "Folder (optional — defaults to the root)",
    davUserField: "Username",
    davPassField: "Password",
    notionTokenField: "Internal integration token",
    notionQueryField: "Search term (optional — empty takes every shared page)",
    tokenField: "GitHub token (optional, never shown again)",
    includePullRequests: "Treat pull requests as tickets too",
    interval: "Sync schedule",
    intervalManual: "Manual only",
    intervalEvery: (m: number) =>
      m < 60 ? `Every ${m} min` : `Every ${m / 60} h`,
    schedule: {
      manual: "Manual",
      interval: "Interval",
      daily: "Daily",
      weekly: "Weekly",
      advanced: "Advanced",
      every: "Every",
      minutes: "minutes",
      hours: "hours",
      at: "at",
      cronPlaceholder: "Enter a cron expression",
      whatIsCron: "What is cron?",
      cronDocsUrl: "https://crontab.guru",
      daysShort: ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"],
      dailyAt: (t: string) => `Daily ${t}`
    },
    createSource: "Create",
    cancel: "Cancel",
    deleteSource: "Delete source",
    newSourceTitle: "New source",
    iconLabel: "Icon",
    pageOf: (from: number, to: number, total: number) =>
      `${from}–${to} of ${total}`,
    syncHistory: "History",
    runNew: (n: number) => `+${n} new`,
    runUpdated: (n: number) => `~${n} updated`,
    runNothing: "no changes",
    runRemoved: (n: number) => `-${n} removed`,
    noRuns: "No syncs recorded yet.",
    sourceSettings: "Source settings",
    editSourceTitle: "Source settings",
    saveChanges: "Save changes",
    authHeaderEditField: "Authorization header",
    notInSource: "Not in source",
    cleanupMissing: (n: number) => `Clean up ${n} missing`,
    cleanupTitle: "Delete missing documents",
    cleanupConfirm: "Delete them",
    deleteSourceTitle: "Delete this source",
    dangerZone: "Danger zone",
    rebuildClearsImports: (entities: number, facts: number) =>
      `This includes ${entities} entities and ${facts} facts brought in by RDF imports; the import records stay and can be imported again.`
  },
  /* ---- RDF import (knowledge-base level: one file may carry both the ontology and instance data; entry under the settings page's "Data import" section) ---- */
  rdfImport: {
    title: "Import RDF",
    pick: "Choose file",
    change: "Choose another",
    // The two lines in the empty state: which files, then what is inside them and the limits (asked for by the user on 2026-12-15)
    formats:
      "RDF files: Turtle (.ttl), N-Triples (.nt), RDF/XML (.rdf / .owl), TriG (.trig) or N-Quads (.nq).",
    scope:
      "The ontology and the instance data can share one file; each file is limited to 32 MB and 500,000 triples.",
    reading: "Reading…",
    apply: "Import",
    cancel: "Cancel",
    parsed: (fmt: string, triples: number) =>
      `${fmt === "rdfxml" ? "RDF/XML" : fmt === "trig" ? "TriG" : fmt === "nquads" ? "N-Quads" : "Turtle"} · ${triples.toLocaleString()} triples`,
    /** Files with graph names (TriG / N-Quads): the triples in each named graph are merged into the default graph */
    namedGraphsN: (n: number) => `${n} named graph${n === 1 ? "" : "s"}`,
    nothing: "Nothing to import.",
    ontology: "Ontology",
    entities: "Instance data",
    classes: "Classes",
    relations: "Relations",
    attributes: "Attributes",
    disp: {
      create: "created",
      update: "updated",
      aligned: "aligned",
      superseded: "superseded",
      key_taken: "key taken"
    },
    attrOutcomes: {
      no_domain: "not built: no domain",
      domain_skipped: "not built: domain class was skipped",
      unknown_domain: "not built: domain class not in this file",
      unusable_range: "not built: unusable value type"
    },
    entityCount: "Entities",
    factCount: "Facts",
    createdN: (n: number) => `${n} new`,
    updatedN: (n: number) => `${n} updated`,
    newN: (n: number) => `${n} new`,
    existingN: (n: number) => `${n} already there`,
    sameNameN: (n: number) => `${n} same name`,
    untypedN: (n: number) => `${n} untyped`,
    skippedN: (n: number) => `${n} not imported`,
    warnUnknownClass: (n: number) =>
      `${n} ${n === 1 ? "entity carries a" : "entities carry a"} class not in the ontology`,
    warnSignature: (n: number) =>
      `${n} ${n === 1 ? "fact falls" : "facts fall"} outside the declared domain or range`,
    warnSameName: (n: number) =>
      `${n} ${n === 1 ? "entity shares" : "entities share"} a name with an existing entity`,
    identityGroupsN: (n: number) => `${n} joined by owl:sameAs`,
    warnMerges: (n: number) =>
      `${n} ${n === 1 ? "pair" : "pairs"} of existing entities ${n === 1 ? "is" : "are"} merged on import`,
    mergedPairsN: (n: number) => `${n} merged`,
    unknownClasses: "Classes not in the ontology",
    unknownPredicates: "Predicates not in the ontology",
    datatypeMismatches: "Literals of the wrong datatype",
    // Reified statements (the system's own export hangs the ledger fields on them)
    statementCount: "Statements",
    liveN: (n: number) => `${n} current`,
    retractedN: (n: number) => `${n} retracted`,
    evidenceNotRestored: (n: number) =>
      `${n} ${n === 1 ? "statement carries" : "statements carry"} provenance that was not restored`,
    supersedesUnresolved: (n: number) =>
      `${n} correction ${n === 1 ? "link" : "links"} could not be resolved`,
    // 约束形状（SHACL）随文件进来：形状数，与导入收尾那遍校验新检出 / 结案的数
    shapesN: (n: number) => `${n} shape${n === 1 ? "" : "s"}`,
    violationsN: (n: number) => `${n} constraint violation${n === 1 ? "" : "s"}`,
    closedN: (n: number) => `${n} closed`,
    shapes: "Shapes",
    shaclRun: "Validation",
    // The language of the main name, chosen when the file is multilingual
    nameLang: "Name language",
    langName: (code: string) => (code === "zh" ? "Chinese" : code === "en" ? "English" : code),
    reasons: {
      unknown_predicate: "predicate not in the ontology",
      object_shape: "object of the wrong shape",
      datatype_mismatch: "literal of the wrong datatype",
      vocabulary_object: "object is a vocabulary term",
      blank_node: "blank node",
      reified_statement: "OWL annotation block (owl:Axiom)",
      derived_statement: "derived statement (derived again after the import)",
      derived_graph: "triple in this system's derived graph (derived again after the import)",
      incomplete_statement: "statement without a subject, predicate or object",
      // SKOS: a hidden label is a spelling variant for search, not a name; collections are blank-node lists
      hidden_label: "SKOS hidden label (not a name)",
      skos_collection: "SKOS collection (not imported)"
    },
    unprojected: "Not projected yet",
    takenBy: (iri: string | null) =>
      iri
        ? `taken by ${iri}`
        : "taken by an entry defined in this knowledge base",
    progress: (done: number, total: number) => `${done} / ${total}`,
    status: {
      queued: "Queued",
      running: "Importing",
      done: "Done",
      failed: "Failed",
      cleared: "Cleared"
    },
    done: (classesCreated: number, classesUpdated: number, entities: number, facts: number) =>
      `Imported — ${classesCreated} classes created, ${classesUpdated} updated, ${entities} entities, ${facts} facts`,
    retry: "Import again",
    colFile: "File",
    colStatus: "Status",
    colVocabulary: "Classes / relations / attributes",
    colEntities: "Entities / facts",
    detail: "Detail",
    noHistory: "No imports yet.",
    by: (who: string, when: string) => `${who} · ${when}`,
    size: (bytes: number) =>
      bytes < 1024 ? `${bytes} B` : `${(bytes / 1024).toFixed(0)} KB`
  },
  /** Import a table: one row per entity, mapped onto attributes and relations (the ontology is untouched) */
  tableImport: {
    title: "Import table",
    tag: "Table",
    formats: "CSV, TSV, Excel (xlsx / xls): one row per entity, mapped onto entities and facts.",
    sheet: "Sheet",
    entityType: "Entity class",
    nameColumn: "Name column",
    column: "Column",
    target: "Import as",
    skipColumn: "Not imported",
    attributes: "Attributes",
    relations: "Relations",
    rows: "Rows",
    mapping: "Mapping",
    rowsN: (n: number) => `${n} rows`,
    matchedN: (n: number) => `${n} existing`,
    ambiguousN: (n: number) => `${n} ambiguous`,
    objectsN: (n: number) => `${n} new objects`,
    attributesN: (n: number) => `${n} attributes`,
    relationsN: (n: number) => `${n} relations`,
    reasons: {
      row_without_name: "rows with an empty name",
      value_mismatch: "cells in the wrong format",
      object_ambiguous: "ambiguous object names, not linked",
      object_not_found: "objects not found, not created"
    },
    cell: (column: string, cell: string, row: number) => `${column} · row ${row} · ${cell}`,
    done: (entities: number, facts: number) =>
      `Imported ${entities} entities and ${facts} facts`
  },
  /* Database table source (V0127, new in this system): wizard, table list, entity list. Labels and status words only */
  dbSource: {
    wizardTitle: "New database source",
    mappingTitle: "Tables and mapping",
    editMapping: "Edit mapping",
    stepDataSource: "Data source",
    stepTables: "Tables",
    stepMapping: "Mapping",
    dataSource: "Data source",
    noDataSources: "No data sources available",
    notMounted: "Not mounted",
    searchTables: "Search tables",
    noTables: "No matching tables",
    columnsN: (n: number) => `${n} columns`,
    refreshSchema: "Refresh schema",
    tablesN: (n: number) => `${n} tables`,
    selectedN: (n: number) => `${n} selected`,
    keyColumns: "Key columns",
    key: "key",
    filter: "Filter",
    filterPlaceholder: "Optional: a SQL WHERE condition",
    linkByName: "Name",
    linkByKey: "Primary key",
    incomplete: "Incomplete",
    complete: "Ready",
    prev: "Back",
    next: "Next",
    create: "Create and sync",
    save: "Save mapping",
    createdN: (n: number) => `${n} new`,
    updatedN: (n: number) => `${n} updated`,
    problemsTruncated: "Only the first 50 are listed",
    sampleTruncated: "Only the first 200 rows were previewed",
    colName: "Name",
    colClass: "Class",
    colTable: "Table",
    colUpdated: "Updated",
    noEntities: "No entities yet",
    syncing: "Syncing…",
    entityTag: "From table",
    deleteWarning: "The entities and facts it synced into the graph are removed too."
  },
  search: {
    placeholder: "Search the knowledge base… (keyword + semantic)",
    button: "Search",
    searching: "Searching…",
    noResults: "No results found",
    chunkOf: (filename: string, seq: number) => `${filename} · section ${seq}`
  },
  /* SPARQL 查询页（图谱查询）：编辑区与结果区。查询语句与 true / false 是标识符，不进词典 */
  sparql: {
    run: "Run",
    /** The "Graph" dropdown above the editor: the named graphs of the snapshot; picking one inserts a GRAPH clause */
    graphs: "Graph",
    graphsPick: "Pick a graph",
    graphsFailed: "Could not load the graphs",
    graphDerived: "Derived graph",
    graphSource: (name: string) => `Source · ${name}`,
    graphImport: (name: string) => `Import · ${name}`,
    rowsN: (n: number) => `${n} rows`,
    triplesN: (n: number) => `${n} triples`,
    tookMs: (ms: number) => `${ms} ms`,
    truncated: "Truncated",
    subject: "Subject",
    predicate: "Predicate",
    object: "Object"
  },
  ask: {
    streamInterrupted:
      "The answer stream was interrupted. Reopen the conversation to check its status.",
    /* 重开会话时，最后一问没有回答、也没有在写的回答（多半是答到一半失败了） */
    noActiveAnswer:
      "The last question has no answer. Retry it, or send a new message.",
    historyLoadFailed: "Could not load this conversation.",
    retryHistory: "Retry",
    // 重答最后那个没有回答的问题（#936）
    retryQuestion: "Retry",
    loadingHistory: "Loading conversation…",
    loadEarlierConversations: "Load earlier conversations",
    conversationsLoadFailed: "Could not load conversations.",
    retryConversations: "Retry",
    /* 新对话首屏问候：碑铭衬线，品牌名入句（标题不带句号） */
    greeting: "Ask Utopia what it remembers",
    placeholder: "Ask anything…",
    scopeLabel: "Knowledge base",
    send: "Send",
    stop: "Stop",
    stopping: "Stopping…",
    stopped: "Stopped",
    thinking: "Thinking…",
    /* 轨迹上每一步的话（#942）。服务端只给字段：状态、数、时刻，怎么说在这里定。
       查询、实体名、来源名、问数的目的、记下的那句话是数据，原样显示；
       没有这些字段的旧消息仍显示当时存下的英文 */
    step: {
      /* 问数那一步可以展开看它跑的 SQL（#936） */
      sql: "SQL"
    },
    newChat: "New chat",
    recent: "Recent",
    untitled: "Untitled",
    noConversations: "No conversations yet.",
    deleteConversation: "Delete conversation",
    searchConversations: "Search chats",
    moreActions: "More",
    rename: "Rename",
    copyTitle: "Copy title",
    deleteTitle: "Delete conversation?",
    deleteBtn: "Delete",
    cancel: "Cancel",
    // 这条回答背后一条来源都没有（#547）。是事实陈述，所以每条都挂，不猜哪条该挂
    noSources: "No sources cited",
    // 预览浮窗右上角那条出路：看完这一段还想看整篇的人走这里
    openOriginal: "Open original",
    // 复制（#936）：回答整段一个，代码块各一个
    copyAnswer: "Copy answer",
    copyCode: "Copy code",
    copied: "Copied"
  },
  graph: {
    // 还没判出类型的实体（0009）。不是一个类，是"这一格还空着"
    untyped: "Untyped",
    nodeBudget: "How many entities to draw",
    nodeBudgetMore: "Draw more",
    nodeBudgetLess: "Draw fewer",
    /* Budget-row explainer (user walkthrough "buttons do nothing"): a disabled
       control must show its reason up front */
    budgetCapped: (a: number, b: number) => `Capped at ${a} of ${b} entities`,
    /* Left panel groups (gvdata OperatorTree language, 2026-11-26): grouped
       headers + pinned stats bar + edge-of-panel collapse. Edge legend is
       always visible again (spec graph-edge-legend.md intent — user approved) */
    entityGroup: "Entity types",
    edgeGroup: "Relations",
    viewGroup: "View",
    nodeBudgetLabel: "Node budget",
    panelCollapse: "Collapse panel",
    panelExpand: "Expand panel",
    showAllEdgeLabels: "Show all edge labels",
    edgeFact: "Fact",
    edgeInferred: "Inferred",
    edgeDerived: "Derived",
    edgeContested: "Contested",
    edgeBlocked: "Blocked",
    searchMore: (n: number) => `${n} more — load 20`,
    zoomIn: "Zoom in",
    zoomOut: "Zoom out",
    fitView: "Fit view",
    layoutForce: "Force layout",
    layoutCircular: "Circular layout",
    layoutPack: "Cluster by type",
    searchEntity: "Search entities…",
    searchInSubgraph: "Search in subgraph…",
    backToOverview: "← Full graph",
    facts: "facts",
    noFacts: "No facts for this entity yet",
    confidence: "confidence",
    noEvidence: "No evidence recorded",
    noQuote: "(no quote)",
    openInDoc: "Open the passage in the document",
    /* 抽取器从原文读出来的谓词，规范成了标识符。词表外的说法会被降级成
       related to，原意只在这里活着。
       **措辞不能宣称这是引文**：关系 key 只能是 [a-z0-9_]，所以中文语料里
       「采购了」出来是 purchases——说"原文说的是 purchases"是假的。
       逐字原句就在旁边的证据引文里，没丢。 */
    proposedPredicate: (p: string) => `read from the text as “${p}”`,
    saidAs: (words: string) => `the documents say it “${words}”`,
    inferredPredicate:
      "not a relation in the ontology, this is the source's wording",
    unknownPredicate: "no relation stated",
    sectionRef: (filename: string, seq: number) =>
      `${filename} · section ${seq} →`,
    fromVersion: (v: number) => `v${v}`,
    /** 证据所在的文档已删（#268）：事实还在是因为另有出处 */
    sourceDeleted: "source deleted",
    staleFactChip: "unconfirmed",
    viewRelations: "Relations",
    /* 第三视图：记录时间轴——不是"事情何时发生"，而是"我们何时这么认为" */
    viewHistory: "History",
    viewDerived: "Derived",
    derivedEdges: (n: number) => `${n} derived`,
    derivedNoProof: "The premises are gone.",
    /* 争议（0017 §3） */
    contestedChip: "disputed",
    blockedTitle: "Did not land",
    blockedBy: (t: string) => `blocked by ${t}`,
    blockedReview: "Review",
    /** 证明链（0002 R2）：每一步是一条断言前提，展开到原句 */
    proofStep: (n: number) => `Step ${n}`,
    proofRetracted: "since retracted",
    proofLoading: "Tracing the proof…",
    close: "Close",
    // 派生边靠哪条规则来的。**四种都要有**——查不到的会退回原始 kind 串，
    // 而那对读的人没有意义
    ruleNames: {
      transitive: "transitive",
      symmetric: "symmetric",
      inverse: "inverse",
      sub_property: "sub-property"
    } as Record<string, string | undefined>,
    historyEmpty: "Nothing recorded for this entity yet.",
    historyKind: {
      asserted: "Recorded",
      corrected: "Interval corrected",
      rejected: "Withdrawn",
      /* 并入另一条断言：内容一字未少，不是撤回 */
      merged: "Merged into an existing fact",
      /* 实体合并。**两个方向分开说**——「吸收了谁」和「被谁吸收」在图上
         是两件事，回滚也是按方向做的 */
      merged_in: "Another entity was merged into this one",
      merged_away: "Merged into another entity",
      merge_reverted: "Merge undone",
      /* 改的是节点上的类,一条事实都没动 */
      retyped: "Type changed",
      retype_reverted: "Type change undone"
    } as Record<string, string>,
    /* 对方实体已经不在了（库被清理过）：合并事件仍然要列出来 */
    historyGoneEntity: "an entity that is gone",
    historyEngine: "engine",
    /* 有效区间的变化：修正后区间闭合到某个时点 */
    historyClosedAt: (t: string) => `closed at ${t}`,
    historyFrom: (t: string) => `from ${t}`,
    historyOngoing: "open-ended",
    undated: "Undated",
    /* 0064：句子没写时间，文档说了自己是哪天的。是「截至」，不是「自…起」 */
    asOf: (date: string, by: string | null) =>
      by ? `as of ${date} · ${by}` : `as of ${date}`,
    /* 实体面板的 Relations：两节的标题、组尾的折、行上的证据开关 */
    fromEntity: (name: string) => `From ${name}`,
    toEntity: (name: string) => `To ${name}`,
    openEntity: (name: string) => `Open ${name}`,
    past: (n: number) => (n === 1 ? "1 past" : `${n} past`),
    sources: (n: number) => (n === 1 ? "1 source" : `${n} sources`),
    /* 名字一节（0041）：本名、简称、曾用名 */
    names: "Names",
    shownName: "shown name",
    nameUntil: (d: string) => `until ${d}`,
    ongoing: "now",
    /* 必须跟 ongoing 看得出区别：混淆这两个正是迁移 0046 要修的东西——
       原文说 "former CEO"，界面却显示 now */
    endedUnknown: "ended, date unknown",
    stats: (n: number, e: number, active: number | null) =>
      `${n} entities · ${e} facts${active === null ? "" : ` · ${active} active`}`,
    /** 画布只画度数最高的一批。**说清楚画了多少、共多少**——从前这里写的是
     *  上限，一个上万实体的库右上角永远是 150 */
    statsCapped: (
      shown: number,
      total: number,
      shownE: number,
      totalE: number,
      active: number | null
    ) =>
      `showing ${shown} of ${total} entities · ${shownE} of ${totalE} facts${active === null ? "" : ` · ${active} active`}`,
    stabilizing: "Stabilizing layout",
    scrubUnitYear: "Yr",
    scrubUnitMonth: "Mo",
    scrubUnitDay: "Dy",
    scrubBarMerged: (n: number) => `each bar covers ${n} steps`,
    allTime: "All time",
    nowBtn: "Now",
    play: "Play timeline",
    pause: "Pause",
    /* 图算法：最短路径 / 中心度 / 多跳邻域 */
    pathTool: "Path",
    pathStart: "Start",
    pathEnd: "End",
    pathPick: "Click an entity",
    pathSwap: "Swap the two ends",
    pathClear: "Clear",
    pathUnreachable: "No connection between the two",
    pathLoading: "Searching…",
    computing: "Computing…",
    pathHops: (n: number) => `${n} ${n === 1 ? "hop" : "hops"}`,
    pathsN: (n: number) => `${n} shortest ${n === 1 ? "path" : "paths"}`,
    pathTruncated: "More shortest paths exist",
    pathFacts: (n: number) => `${n} facts`,
    centralityTool: "Centrality",
    centralityKind: {
      degree: "Degree",
      pagerank: "PageRank",
      betweenness: "Betweenness"
    } as Record<string, string>,
    centralityScope: "Scope",
    scopeGraph: "Whole graph",
    scopeFocus: "Selected",
    scopeSubgraph: (hops: number) => `within ${hops} hops of the selected entity`,
    hopsLabel: "Hops",
    hopsMore: "Reach one hop further",
    hopsLess: "Reach one hop less",
    hoodTruncated: "Node limit reached — some neighbours are not shown"
  },
  doc: {
    backToLibrary: "← Back to Library",
    sections: "sections",
    section: "Section",
    citedHere: "← cited here",
    loading: "Loading…",
    extracted: "Extracted",
    ongoing: "now",
    /** `#610`：`doc_time` 是从文件里读出来的日期；与上传时刻是两件事 */
    docDate: "Document date",
    uploadedAt: "Uploaded"
  },
  settings: {
    tabModels: "Models",
    tabMembers: "Users",
    tabDeployment: "Deployment",
    tabSso: "Single sign-on",
    tabBranding: "Site info",
    newUser: "Create user",
    initialPassword: "Initial password",
    createUserBtn: "Create",
    searchUsers: "Filter by name or email…",
    branding: {
      name: "System name",
      logo: "Logo",
      chooseImage: "Choose image",
      save: "Save"
    },
    deployment: {
      workers: "Background workers",
      workersApply: "Apply",
      /* 真正的节流：约束来自供应商的速率限制，而那是按模型算的 */
      modelConcurrency: "Model concurrency",
      /* 部署级默认值：新建库时用。名字刻意不叫"系统语言" */
      ontologyLang: "Default ontology language",
      modelDefault: "Default",
      modelReset: "Reset",
    },
    datasources: {
      tab: "Data sources",
      name: "Name",
      add: "Add data source",
      newTitle: "New data source",
      engine: "Engine",
      optional: "(optional)",
      testConn: "Test connection",
      testing: "Testing…",
      colConn: "Connection",
      colStatus: "Status",
      grantsNoneShort: "Not granted",
      grantsCount: (n: number) => (n === 1 ? "1 workspace" : `${n} workspaces`),
      test: "Test",
      testOk: "Connected",
      testFail: "Failed",
      neverTested: "Untested",
      remove: "Remove",
      empty: "No data sources registered yet. Register one below.",
      grants: "Available to",
      grantsNone:
        "Not granted to any workspace — no knowledge base can mount it.",
      grantAdd: "Grant a workspace…",
      grantRevoke: "Revoke",
      grantRevoked: (n: number) =>
        n === 0
          ? "Revoked."
          : `Revoked, and unmounted it from ${n} knowledge base(s).`
    },
    sso: {
      notConfigured: "Not configured",
      issuer: "Issuer",
      clientId: "Client ID",
      redirectUri: "Redirect URI",
      colUser: "User",
      colSubject: "Subject",
      empty: "Nobody has linked an identity yet.",
      unlink: "Unlink",
      unlinkTitle: (email: string) => `Unlink ${email}?`,
    },
    kbs: {
      defaultChip: "Default",
      newKb: "New knowledge base",
      packsLabel: "Bundled ontologies",
      packsPick: "Search packs…",
      packsNone: "None — the ontology grows out of the documents",
      packsCount: (c: number, p: number) => `${c} classes · ${p} properties`,
      name: "Name",
      description: "Description",
      visibility: "Visibility",
      visRestricted: "Invited only",
      create: "Create",
    },
    reasoningEffort: "Reasoning effort",
    reasoningDefault: "endpoint default",
    baseUrl: "Base URL",
    model: "Model",
    apiKey: "API key",
    save: "Save",
    test: "Test connection",
    arkProvider: "Volcengine Ark",
    backend: "Backend (optional)",
  },
  /* Model settings page (2026-12-14 interaction rework): names, statuses, form and test copy for the four endpoints */
  models: {
    chat: "Chat model",
    embed: "Embedding model",
    ocr: "Document reading (OCR)",
    transcribe: "Transcription",
    /* Per-endpoint status in the left column */
    statusOk: "Connected",
    statusFail: "Connection failed",
    statusConfigured: "Configured",
    statusNone: "Not configured",
    statusUnsaved: "Unsaved",
    statusUnwired: "Not wired up",
    notWiredShort: "Saved, not in effect yet",
    /* Form */
    provider: "Provider",
    providerCustom: "Custom",
    mineruProvider: "MinerU",
    changeKey: "Change",
    cancelChange: "Cancel",
    keyPlaceholder: "sk-…",
    advanced: "Advanced settings",
    advancedHide: "Hide advanced settings",
    revert: "Revert",
    /* Testing. An empty seconds is the "Test all" run — four requests go out together, no per-request timing */
    testAll: "Test all",
    testFailed: (error: string) => `Connection failed: ${error}`,
    okReply: (reply: string, seconds: string) =>
      `Connected, the model replied "${reply}"${seconds ? ` in ${seconds}s` : ""}`,
    okDim: (dim: number, seconds: string) =>
      `Connected, ${dim} dimensions${seconds ? `, in ${seconds}s` : ""}`,
    okVersion: (version: string, seconds: string) =>
      `Connected, service version ${version}${seconds ? `, in ${seconds}s` : ""}`,
    okReachable: (seconds: string) =>
      `Connected${seconds ? ` in ${seconds}s` : ""}`,
    testAllDone: (ok: number, failed: number, skipped: number) =>
      `Tested ${ok + failed}: ${ok} connected${failed ? `, ${failed} failed` : ""}${skipped ? `; ${skipped} not configured` : ""}.`,
    /* Leaving with unsaved changes */
    leaveConfirm: "Changes on this page that you have not saved will be lost.",
    leave: "Leave",
    stay: "Stay on this page"
  },
  ontology: {
    casesShort: "Regression cases",
    casesTitle: "Property regression cases",
    casesEmpty: "No cases yet",
    caseStatement: "Statement",
    caseExpected: "Expected",
    caseActual: "Actual",
    caseResult: "Result",
    caseChecked: "Last checked",
    caseOrigin: "Added by",
    casePassed: "Matches",
    caseMismatch: "Mismatch",
    caseNotChecked: "Not checked",
    caseUnbound: "No property bound",
    caseUndecided: "Undecided",
    caseUnavailableProperty: "Bound property no longer available",
    caseDecidedAt: "Decision made",
    caseHumanBound: "Human decision retained",
    caseAdoption: "Proposal adoption",
    casePerson: "Manual case",
    caseUnknownCreator: "Former member",
    caseEvidence: "Show source evidence",
    caseHideEvidence: "Hide source evidence",
    caseForward: "Subject → Object",
    caseReverse: "Object → Subject",
    title: "Ontology",
    tabClasses: "Classes",
    colName: "Name",
    colSignature: "Subject → Object",
    colInstances: "Instances",
    colFacts: "Facts",
    colOnClass: "On class",
    colDatatype: "Type",
    colUnit: "Unit",
    colSingleValued: "Single-valued",
    viewTable: "Table",
    viewDiagram: "Graph",
    axiomTransitive: "Transitive",
    axiomSymmetric: "Symmetric",
    axiomAsymmetric: "Asymmetric",
    axiomIrreflexive: "Irreflexive",
    tabProperties: "Properties",
    newClass: "New class",
    newSubClass: "New sub-class",
    newProperty: "New property",
    filter: "Filter…",
    missesShort: "Unmatched",
    uniquenessShort: "Overlaps",
    refineShort: "Refine types",
    /* ---- 约束校验（SHACL）：形状随 RDF 导入进库，校验对着默认图的快照跑 ---- */
    shaclShort: "Constraints",
    shaclTitle: "Constraint validation",
    shaclValidate: "Validate",
    shaclValidating: "Validating…",
    shaclNeverRun: "Not validated yet.",
    shaclLastRun: (t: string) => `Last validated ${t}`,
    shaclFailed: (why: string) => `Validation did not run: ${why}`,
    shaclConforms: "Conforms",
    shaclOpenViolations: (n: number) => `${n} violation${n === 1 ? "" : "s"}`,
    shaclOpenWarnings: (n: number) => `${n} warning${n === 1 ? "" : "s"}`,
    shaclOpenInfos: (n: number) => `${n} info${n === 1 ? "" : "s"}`,
    shaclNoShapes: "No constraint shapes imported.",
    shaclShapesDoc: "Shapes",
    shaclReport: "Report",
    shaclColFile: "File",
    shaclColShapes: "Shapes",
    shaclStatusOpen: "Open",
    shaclStatusAccepted: "Accepted",
    shaclStatusResolved: "Closed",
    shaclSeverityAll: "All severities",
    shaclSeverity: { violation: "Violation", warning: "Warning", info: "Info" },
    shaclColSeverity: "Severity",
    shaclColEntity: "Entity",
    shaclColPath: "Path",
    shaclColMessage: "Message",
    shaclColValue: "Value",
    shaclAccept: "Accept",
    shaclNoResults: "Nothing here.",
    /* ---- 本体版本：发布此刻的本体、两版对比、恢复（导入式） ---- */
    versionsShort: "Versions",
    versionsTitle: "Ontology versions",
    versionPublish: "Publish",
    versionDescLabel: "Description",
    versionsEmpty: "No versions yet.",
    versionColVersion: "Version",
    versionColDesc: "Description",
    versionColScale: "Classes · relations · attributes",
    versionColBy: "Published by",
    versionColAt: "Published at",
    versionDownload: "Download",
    versionCompare: "Compare",
    versionRestore: "Restore",
    versionCurrent: "Current",
    versionCompareTitle: "Compare versions",
    versionCompareFrom: "From",
    versionCompareTo: "To",
    versionAdded: (n: number) => `Added ${n}`,
    versionRemoved: (n: number) => `Removed ${n}`,
    versionChanged: (n: number) => `Changed ${n}`,
    versionNoDiff: "No differences.",
    versionKind: { class: "Class", relation: "Relation", attribute: "Attribute" },
    versionField: {
      label: "Label",
      description: "Description",
      parents: "Parents",
      disjoint_with: "Disjoint with",
      domains: "Domains",
      ranges: "Ranges",
      functional: "Functional",
      inverse_functional: "Inverse functional",
      transitive: "Transitive",
      symmetric: "Symmetric",
      asymmetric: "Asymmetric",
      irreflexive: "Irreflexive",
      inverse_of: "Inverse of",
      sub_property_of: "Sub-property of",
      temporal: "Temporal",
      unit: "Unit",
      datatype: "Datatype"
    },
    versionRestoreTitle: "Restore version",
    versionToCreate: "To create",
    versionToUpdate: "To update",
    versionRestoreDone: "Restored",
    /* ---- 业务规则（0021 / #277）---- */
    rulesShort: "Business rules",
    ruleUnknownExpression: "Unsupported expression (read-only)",
    ruleDependencies: "Potential dependencies",
    ruleDependenciesIncomplete:
      "Some definitions or classes could not be read completely. This list may be incomplete.",
    rulePotentialProducers: "May receive input from",
    rulePotentialConsumers: "May provide input to",
    rulesTitle: "Business rules",
    rulesEmpty: "No rules yet.",
    rulesNoMatch: "No rule matches that.",
    /** 搜的是整条规则，不只是名字——判据里的谓词和值也在里面 */
    ruleSearch: "Search rules, attributes, values",
    ruleColRule: "Rule",
    ruleColDerived: "Derived",
    ruleColStatus: "Status",
    /** 组与组之间。**读起来是「或者」而不是符号**——同一条判据的另一种满足方式 */
    ruleOr: "or",
    ruleConcludes: "Concludes",
    ruleConcludesRelationText: (join: string, conclude: string): string =>
      `${conclude} from X through ${join}`,
    ruleSideX: "X",
    ruleSideY: "Y",
    /* 从前是「当以下全部成立」。**一条规则现在可以写第二种情况**，那句话就
       不再是真的——标签退回一个「当」，全不全由下面那句说明交代 */
    ruleConditions: "When",
    ruleOpGt: "is above",
    ruleOpGte: "is at least",
    ruleOpLt: "is below",
    ruleOpLte: "is at most",
    ruleOpBetween: "is between",
    ruleOpIn: "is one of",
    ruleOpNotIn: "is not one of",
    ruleOpPresent: "is recorded",
    ruleEnabled: "On",
    ruleDisabled: "Off",
    /* 数字是「此刻凭它成立的结论条数」，不是历史总数 */
    ruleDerivedCount: (n: number) => (n === 1 ? "1 entity" : `${n} entities`),
    ruleVersion: (n: number) => `v${n}`,
    /* 常驻在卡片上，而不只在跑完那一刻的 toast 里——少推几条与「不满足」
       在结果里长得一样，读的人得随时看得见 */
    ruleCappedChip: "incomplete",
    instanceFacts: (n: number) => `${n} facts`,
    description: "Description",
    newAttribute: "New attribute",
    editClass: "Edit class",
    editProperty: "Edit property",
    editAttribute: "Edit attribute",
    connectTitle: "Connect a relationship",
    connectOpen: "Connect an existing relationship…",
    axiomsNone: "None declared.",
    attrDatatype: "Value type",
    attrUnit: "Unit",
    attrSingle: "Single-valued — a new value closes the previous one",
    datatypeNames: {
      text: "Text",
      number: "Number",
      date: "Date",
      bool: "Boolean"
    } as Record<string, string>,
    cancel: "Cancel",
    key: "Key",
    label: "Label",
    shapeColor: "Shape & color",
    parent: "Parent class",
    noParent: "(top level)",
    subclasses: "Subclasses",
    qualifiers: "Edge attributes",
    noQualifiers: "None",
    noSubclasses: "None",
    disjoint: "Cannot also be",
    noDisjoint: "None declared yet",
    disjointWithParent:
      "This class inherits from a class it says it cannot be — nothing could ever satisfy it.",
    /* 类型签名。措辞要说清它是引导不是闸门——本体写错时模型仍可覆盖 */
    signature: "Type signature",
    domainLabel: "Subject",
    rangeLabel: "Object",
    anyType: "Any type",
    searchTypes: "Search classes…",
    temporal: "Temporal semantics",
    temporalState: "State (has interval)",
    temporalEvent: "Event (point in time)",
    temporalEternal: "Eternal (timeless)",
    functional: "Functional (single value at a time)",
    inverseFunctional: "Inverse functional (one subject per object at a time)",
    axioms: "Axioms",
    transitive: "Transitive",
    symmetric: "Symmetric",
    asymmetric: "Asymmetric",
    irreflexive: "Irreflexive",
    axiomConflict:
      "Symmetric and asymmetric together hold only for a relation with no facts at all — one of the two is wrong.",
    noLink: "None",
    inverseOf: "Inverse",
    subPropertyOf: "Super-property",
    linkMeansInverse: (p: string, q: string) => `A ${p} B also means B ${q} A.`,
    linkMeansSuper: (p: string, q: string) => `A ${p} B also means A ${q} B.`,
    usage: (n: number) => `${n} in use`,
    builtin: "built-in",
    save: "Save",
    delete: "Delete",
    deleteBlocked: "In use — cannot delete",
    /* 预览必须警告的第一件事：functional 会让时序引擎自动关掉旧事实。
       part_of 那次一个错误的唯一性声明造了 59 条假冲突 */
    warnFunctional: (n: number) =>
      `${n} ${n === 1 ? "relation declares" : "relations declare"} itself functional`,
    /* 第二件事：description 逐字进抽取提示词，没有它的类抽得明显差 */
    warnNoDescription: (n: number) =>
      `${n} ${n === 1 ? "class arrives" : "classes arrive"} with no description`,
    /* key 撞了：报告不解决。自动加后缀会让下次重导入认不出自己上次建的是哪个 */
    warnKeyTaken: (n: number) =>
      `${n} ${n === 1 ? "key is" : "keys are"} already taken`,
    misses: "Not in the ontology yet",
    /* ---- 一端挂着两个以上开放值的谓词（#341） ----
       文案克制：状态一句话，后果一句话，动作在按钮上。这一档的读者要判断的是
       「这条关系一次只能有一个值吗」，不是读一篇关于双时态的说明 */
    uniqueness: "Overlapping values",
    uniquenessEmpty: "No overlaps. Every holder has at most one open value.",
    /* 主语侧 / 宾语侧：说人话，不写 functional / inverse functional */
    uniquenessSubject: (n: number) =>
      `${n} subject${n === 1 ? "" : "s"} with two or more open values`,
    uniquenessObject: (n: number) =>
      `${n} value${n === 1 ? "" : "s"} held open by two or more subjects`,
    /* 按钮按下去会动账本，所以先说清动多少 */
    uniquenessEffect: (close: number, review: number) =>
      review > 0
        ? `Closes ${close}, sends ${review} to review`
        : `Closes ${close}`,
    uniquenessDeclared: "Declared",
    uniquenessSince: (d: string) => `since ${d}`,
    /* 数字是**忽略之后**还在涨的那个——这一行的全部意义就在于此：
       当初"只出现过一次"的判断依据可能早就不成立了 */
    noMisses:
      "Nothing the documents say is waiting for a place in the ontology.",
    uncovered: (kindWords: number, phrases: number) => {
      const what = [
        kindWords > 0
          ? `${kindWords} ${kindWords === 1 ? "kind of thing" : "kinds of thing"}`
          : "",
        phrases > 0
          ? `${phrases} relation ${phrases === 1 ? "phrase" : "phrases"}`
          : ""
      ]
        .filter(Boolean)
        .join(" and ");
      return `The documents use ${what} the ontology has no place for.`;
    },
    approve: "Add",
    /* 映射那一档的按钮。刻意不叫 Add——它不加东西，本体里已经有了 */
    mapOver: "Use existing",
    proposals: "AI proposals",
    /* ---- 0061: the ontology agent ---- */
    askAgent: "Ask the agent",
    agentQueued:
      "The agent is looking — proposals appear here when it is done.",
    agentWaiting: "Agent working…",
    agentChip: "agent",
    servesQuestions: (n: number) =>
      n === 1 ? "serves 1 question" : `serves ${n} questions`,
    bindsShapes: (n: number) =>
      n === 1 ? "binds 1 phrase shape" : `binds ${n} phrase shapes`,
    bindsKindWords: (n: number) => (n === 1 ? "1 kind word" : `${n} kind words`),
    closestExisting: (key: string, label: string) => `closest: ${key} ${label}`,
    rejectProposal: "Reject",
    rejectReasonPrompt:
      "Why not? (optional — the agent reads it before proposing again)",
    rejectedProposal: "Rejected",
    /* ---- 0061: competency questions ---- */
    questions: "Competency questions",
    addQuestion: "Add",
    retireQuestion: "Retire",
    deleteQuestion: "Delete",
    questionAdded: "Question added",
    questionRetired: "Question retired",
    askQuestions: "Ask the agent for questions",
    questionsQueued:
      "The agent is writing questions — they appear here when it is done.",
    acceptQuestion: "Accept",
    questionAnswered: "answered",
    questionUnanswered: "not answered",
    questionVia: { graph: "from the graph", text: "from text", both: "graph and text" },
    questionsScore: (answered: number, checked: number) =>
      `${answered} of ${checked} answered`,
    viaGraph: (withGraph: number, graphOnly: number) =>
      `${withGraph} with graph facts · ${graphOnly} graph only`,
    proposalsChanged: (changed: number, decided: number) =>
      `${changed} of ${decided} proposals changed`,
    schemaFitView: "Fit view",
    schemaZoomIn: "Zoom in",
    schemaZoomOut: "Zoom out",
    schemaLegendInheritance: "Inheritance",
    schemaLegendRelation: "Relations",
    schemaLegendDisjoint: "Disjoint",
    schemaLegendRule: "Business rule",
    // 取景说明：大本体只画库用到的类，这里说没画的有多少、为什么、去哪找
    schemaMoreClasses: (n: number) => (n === 1 ? "+1 class" : `+${n} classes`),
    schemaClosePanel: "Close",
    // 面板里的四段：定义（表单）/ 关系（边）/ 属性（字面值字段）/ 实例。
    // 关系和属性是两种东西——左栏的 Properties 只列关系，属性挂在类下
    schemaTabDefinition: "Definition",
    schemaTabRelations: "Relations",
    schemaTabAttributes: "Attributes",
    schemaTabInstances: "Instances",
    /** 画布上并成一条的关系边写的字 */
    schemaBundle: (n: number) => `${n} relations`,
    schemaOutgoing: "From this class",
    schemaIncoming: "To this class",
    schemaNoRelationships:
      "This class takes part in no relationships. Its inheritance is shown under Definition.",
    schemaNoInstances: "No instances yet.",
    schemaConnectPlaceholder: "Search relationships…",
    schemaConnectAs: "As",
    schemaConnect: "Connect",
    schemaConnected: (label: string) => `Connected via ${label}.`
  },
  mapping: {
    title: "Data mapping",
    tabDefinitions: "Definitions",
    tabSources: "Data sources",
    filterAll: "All",
    filterProposed: "Pending",
    filterConfirmed: "Confirmed",
    filterRejected: "Rejected",
    searchPlaceholder: "Search concept, source or table…",
    keyword: "Keyword",
    empty:
      "No definitions yet. Mount a data source, then run Explore to have an agent propose a first batch.",
    emptyFiltered: "No definitions match.",
    colConcept: "Concept",
    colSource: "Source",
    colDefinition: "How it is computed",
    colStatus: "Status",
    derivedBadge: "Derived",
    noDefinition: "(empty)",
    /* action column (RuoYi style: “Actions” header, text links in a row) */
    colActions: "Actions",
    approve: "Confirm",
    reject: "Reject",
    selectMapping: (name: string, source: string) =>
      `Select ${name} from ${source}`,
    selected: (n: number) => (n === 1 ? "1 selected" : `${n} selected`),
    edit: "Edit",
    editTitle: "Revise definition",
    /* 新增口径（#562：人从零写一条） */
    newMapping: "New mapping",
    newMappingTitle: "New mapping",
    fieldConcept: "Concept",
    fieldKind: "Kind",
    kindMetric: "Metric",
    kindDimension: "Dimension",
    fieldSource: "Data source",
    sourcePlaceholder: "Pick a mounted data source…",
    fieldTable: "Table",
    fieldExpr: "Expression",
    fieldSql: "SQL",
    fieldUnit: "Unit",
    fieldSummary: "Summary",
    fieldDerived: "Derived metric (computed, not a column)",
    save: "Save",
    cancel: "Cancel",
    needOne: "Fill in at least one of table, expression or SQL.",
    history: "Revision history",
    historyEmpty: "Never revised.",
    historyBy: (who: string) => `Revised by ${who}`,
    historyUnknown: "a removed user",
    mount: "Mount",
    unmount: "Unmount",
    syncSchema: "Refresh schema",
    schemaSynced: (n: number) => `Schema ingested (${n} tables)`,
    // Mounted, schema did not. **Do not call this a failed mount** — the source is mounted
    schemaFailed:
      "The data source is mounted, but its schema could not be ingested — Ask cannot see which tables exist. " +
      "This is in the alert centre; check the connection, then use Refresh schema.",
    explore: "Explore mappings",
    exploreQueued:
      "Exploration queued — proposals will appear under Pending. If nothing can be proposed, the alert bell will say so.",
    // **最近一轮探索的账**——单看列表答不了「漏了多少」（#503）：
    // 十二条提议对着八十列的宽表与刚好覆盖完一个小库长得一样。这条贴出来人
    // 才能从「等量提议」里看出覆盖范围。
    lastRun: (r: {
      tables: number;
      columns: number;
      returned: number;
      accepted: number;
      truncated: boolean;
    }) => {
      const parts = [
        `${r.tables} tables`,
        `${r.columns} columns`,
        `returned ${r.returned}`,
        `accepted ${r.accepted}`
      ];
      if (r.truncated) parts.push("(schema truncated)");
      return `Last exploration: ${parts.join(" / ")}`;
    },
    sourcesEmpty: "No data sources mounted.",
    sourcesNoneAvailable:
      "No data sources registered yet — ask a deployment admin to register one.",
    newConn: "Register a new connection"
  },
  review: {
    title: "Review",
    empty: "Nothing to review — the graph is clean.",
    historyEmpty: "No merges yet.",
    /* Review redesign (2026-11-26): KPI bar / queue groups / stats card */
    kpiWaiting: "Awaiting me",
    kpiDone30: "Done in 30d",
    kpiOldest: "Longest wait (days)",
    kpiHighRisk: "Queues over 14d",
    statsTitle: (n: number) => `Stats · ${n} done in 30d`,
    queueGroupFacts: "Fact review",
    queueGroupEntity: "Entity & ontology",
    queueGroupStruct: "Structure & model",
    queueGroupHistory: "History & tools",
    railPending: "Awaiting your nod",
    railDuplicates: "Duplicates",
    railConflicts: "Conflicts",
    railUnconfirmed: "Unconfirmed",
    railLowConfidence: "Low confidence",
    railMappings: "Data mapping",
    railViolations: "Axioms",
    railDefects: "Ontology",
    railAlignment: "Alignment",
    railErrata: "Errata",
    railDecisions: "Decisions",
    railMerges: "Merges",
    railAgent: "Agent",
    categoryEmpty: "This queue is clear.",
    // agent 的队列（0025）
    agentTitle: "Agent",
    agentEmpty: "The agent has not looked at anything yet.",
    agentActions: {
      merge: "Merge",
      keep: "Keep apart",
      unsure: "Unsure"
    } as Record<string, string>,
    agentStatus: {
      proposed: "Proposed",
      applied: "Applied",
      accepted: "Accepted",
      overridden: "Overridden",
      reverted: "Reverted",
      superseded: "Superseded"
    } as Record<string, string>,
    agentSuggests: (action: string, pct: number) =>
      `Agent: ${action.toLowerCase()} · ${pct}%`,
    agentPrecedents: (n: number) =>
      n === 1 ? "1 precedent" : `${n} precedents`,
    agentPrecedentMerged: "merged by a person",
    agentPrecedentKept: "kept apart by a person",
    agentPrecedentReverted: "merge reverted by a person",
    agentPrecedentHabit: (merged: number, kept: number, reverted: number) =>
      `This type pair in this base: ${merged} merged, ${kept} kept apart, ${reverted} reverted`,
    agentAnsweredBy: (name: string, date: string) => `${name} · ${date}`,
    agentAsks: "Asks:",
    agentLookups: (n: number) => (n === 1 ? "1 lookup" : `${n} lookups`),
    agentLookedAt: "Looked at",
    overviewAgent: "Agent",
    overviewAgentOff: "Governance is off for this base.",
    overviewAgentSettings: "Turn it on in settings",
    overviewAgentOpen: "Waiting for your answer",
    overviewAgentApplied: "Decided on its own",
    overviewAgentAccepted: "Proposals you accepted",
    overviewAgentOverridden: (n: number) =>
      n === 1 ? "1 overridden, last 30 days" : `${n} overridden, last 30 days`,
    overviewAgentReverted: "Reverted by you",
    overviewAgentRunning: (n: number) =>
      n === 0
        ? "The agent is working on its last cluster"
        : `The agent is working · ${n} pairs still to look at`,
    overviewAgentQueue: (n: number) =>
      n === 1
        ? "1 pair waiting for the agent"
        : `${n} pairs waiting for the agent`,
    agentDeciding: "The agent is deciding this pair",
    // 总览（#377）
    overviewTitle: "Overview",
    overviewOpen: "Review these",
    overviewDecided: "Decided",
    overviewLast7: "Last 7 days",
    overviewLast30: "Last 30 days",
    overviewAutomatic: (n: number) =>
      n === 1 ? "1 by the adjudicator" : `${n} by the adjudicator`,
    overviewDaily: "Decisions per day, last 14 days",
    overviewByAction: "By kind",
    overviewByActor: "Who decided",
    overviewNoDecisions: "No decisions in the last 30 days.",
    overviewHealth: "Base health",
    overviewFacts: (n: number) =>
      n === 1
        ? "1 fact currently held. Of it:"
        : `${n} facts currently held. Of them:`,
    overviewContested: "Contested",
    // 决策台账
    decisionsTitle: "Decisions",
    decisionsEmpty: "No decisions recorded yet.",
    aiActor: "AI adjudicator",
    decisionActions: {
      "review.merge": "Merged",
      "review.keep": "Kept apart",
      "fact.confirm": "Confirmed",
      "fact.reject": "Rejected",
      "fact.nod_confirmed": "Confirmed a remembered fact",
      "fact.nod_rejected": "Rejected a remembered fact",
      "fact.close": "Closed",
      "conflict.close_old": "Closed old",
      "conflict.keep_both": "Kept both",
      "conflict.reject_new": "Rejected new",
      "merge.revert": "Reverted merge",
      "merge.manual": "Merged manually",
      "fact.time_corrected": "Time corrected"
    } as Record<string, string>,
    /** 升格给人裁决的原因。服务端存 code（可选 |detail），措辞在这里 */
    escalated: {
      escalate_no_model: "No chat model — the adjudicator could not run",
      escalate_no_verdict: "The adjudicator returned no verdict",
      escalate_entity_changed: "The entity changed while being adjudicated",
      escalate_unsure: "The adjudicator was not confident enough",
      /* 抽给人看的一份（0026）：机器有把握也不动手，detail 是它本来的答案 */
      escalate_sample: "Sampled for a person; the adjudicator was confident",
      /* 执行闸门（0027）：合并会立刻送出图外的东西，把握再高也留给人 */
      escalate_impact:
        "Held for a person; the merge would not stay in the graph",
      proposed: "The agent looked and left a proposal",
      governed: "Decided by the agent from precedent",
      namesake: "Two entities with this name in one document",
      /* 画像分不开时的并列：分数是真的，所以百分比照常显示（与 namesake 的哨兵值不同） */
      namesake_tie: "Same name, and the profiles cannot tell them apart",
      shared_name: "Another entity already has this name",
      /* 名字向量召回（0041 第 2 刀）：简称、另一种文字的同一个名字；只提议，裁决器判 */
      name_vector: "A similar name, found by vector recall",
      /* 名字互相包含：等值召回看不见，简称会静默变成第二个实体 */
      contains: "One name contains the other",
      ambiguous_name: "Same name, context did not settle it",
      type_drift: "Same name arrived under a different type",
      auto_merged: "Merged by the AI adjudicator",
      kept_apart: "The AI adjudicator judged these different"
    } as Record<string, string>,
    duplicates: "Duplicates",
    stageAdjudicating: "AI adjudicating",
    stageHuman: "Needs your decision",
    similarity: (pct: number) => `${pct}% context similarity`,
    factsCount: (n: number) => `${n} facts`,
    noFacts: "No recorded facts",
    merge: "Merge",
    keep: "Keep separate",
    /** 理由框（0026）。是一个问题，不是一张表：可以不答 */
    rationalePlaceholder: "What told you? Optional",
    // 重复项的类型筛选与批量裁决（#428）
    typesAny: "All",
    typesSame: "Same type",
    typesConflict: "Types differ",
    typesEmpty: "Nothing in this group.",
    typesDiffer: (a: string, b: string) => `${a} / ${b}`,
    pickPair: "Select this pair",
    selectPage: "Select this page",
    selected: (n: number) => (n === 1 ? "1 selected" : `${n} selected`),
    mergeSelected: "Merge selected",
    keepSelected: "Keep selected apart",
    batchDone: (ok: number, failed: number) =>
      failed === 0
        ? ok === 1
          ? "1 pair decided"
          : `${ok} pairs decided`
        : `${ok} decided, ${failed} could not be — they stay in the queue`,
    lowConfidence: "Low confidence",
    // 对齐队列（#725）
    alignment: "Alignment",
    alignmentValue: "a value",
    alignmentNone: "none fits",
    alignmentForward: "as written",
    alignmentReverse: "reversed",
    alignmentBind: "Bind",
    alignmentLeaveOpen: "Leave open",
    alignmentStatements: (n: number) =>
      n === 1 ? "1 statement" : `${n} statements`,
    alignmentEntities: (n: number) => (n === 1 ? "1 thing" : `${n} things`),
    alignmentVotes: (first: string, second: string) =>
      `Votes: ${first} · ${second}`,
    // 状态属性下，单个日期标的是什么（#966）
    alignmentMarks: "A single date",
    alignmentMarksStart: "starts it",
    alignmentMarksEnd: "ends it",
    alignmentMarksNone: "neither",
    alignmentMarksRequired: "Say what a single date marks first.",
    alignmentAwaitsMarks: (property: string) =>
      `Bound to ${property}, but what a single date marks is not settled. Until you say, statements with a single date stay in the open graph.`,
    alignmentRuleImplies: (property: string) => `also implies ${property}`,
    alignmentRuleReading: (reading: string) =>
      `object: read from the words as ${reading.replace(/_/g, " ")}`,
    alignmentRuleKindWord: (word: string) => `things called "${word}"`,
    alignmentApprove: "Approve rule",
    alignmentReject: "Reject",
    alignmentRuleAccepted:
      "Saved. Implied facts are being computed in the background.",
    // 勘误队列（0044 决定 7）
    errata: "Errata",
    errataRetract: "wants to retract",
    errataRevise: "wants to revise to",
    errataAdd: "wants to add",
    errataFlag: (flag: string) =>
      ({
        domain: "flagged: subject outside the property's kinds",
        range: "flagged: object outside the property's kinds",
        name_absent: "flagged: a name not in the document",
        no_date: "flagged: date property without a date"
      })[flag] ?? flag,
    errataHeld: (detail: string) => {
      const [kind, ...rest] = detail.split(" ");
      const value = rest.join(" ");
      if (kind === "derived")
        return `Held: ${value} derived fact(s) rest on it`;
      if (kind === "answered")
        return `Held: it was named in ${value} answer(s)`;
      if (kind === "contradiction")
        return `Held: "${value}" allows one value and would get two`;
      if (kind === "unflagged")
        return "Held: the structure did not doubt this fact; a person confirms the change";
      return `Held: ${detail}`;
    },
    errataQuote: "Document says:",
    errataApprove: "Apply",
    errataReject: "Reject",
    errataDecided: "Saved.",
    alignmentTooMany: (n: number) =>
      `${n} properties could apply; too many to ask the model. Pick one or leave it open.`,
    alignmentAccepted:
      "Decision saved. The typed graph is being recomputed and will refresh here when it is done.",
    defects: "Ontology",
    defectSymAsym: "Declared both symmetric and asymmetric",
    defectTransFunc: "Transitive and functional at once",
    defectCycle: "subClassOf runs in a circle",
    defectDisjointAncestor: "Disjoint with its own ancestor",
    defectInheritsDisjoint: "Inherits from two disjoint classes",
    defectInverseSelf: "Its own inverse — say symmetric instead",
    defectInverseNotMutual: "The inverse does not point back",
    defectSubPropertyCycle: "subPropertyOf runs in a circle",
    defectRulesDisagree: "Two rules produce contradicting derivations",
    rulesDisagreeRule: (
      a: string,
      va: string,
      b: string,
      vb: string,
      axiom: string
    ) => `${a} on ${va} with ${b} on ${vb}, against ${axiom}`,
    defectNeverInstantiable: "no instance can ever satisfy it",
    defectFixed: "I fixed the ontology",
    defectAccepted: "Leave it",
    violations: "Axioms",
    violationSelfLoop: "Points at itself",
    violationAsymmetry: "Both directions hold at once",
    violationCycle: "Cycle through the transitive chain",
    /** 互斥的三类只在同时成立时才报（#634），所以文案说「同一时间」 */
    violationFunctional: "More than one value at once",
    /** 宾语侧（#634）：同一个对象同一时间被不止一个主语指着 */
    violationInverseFunctional: "More than one holder at once",
    /** 签名违规（#190 / #196）：一条事实的主语或宾语落在谓词声明的类型之外——
     *  抽取时会掰正，采纳与合并这两条路从前绕过了检查 */
    violationSignature: "Subject or object outside the declared types",
    /** 0017：派生撞上断言。卡片是一次审核，线索指向上游的错 */
    violationDerived: "A derivation contradicts an assertion",
    derivedLine: (s: string, p: string, o: string) =>
      `Derived: ${s} · ${p} · ${o}`,
    derivedBy: (rule: string, via: string) => `by ${rule} on ${via}`,
    assertedLine: (t: string) => `Asserted: ${t}`,
    closeAssertion: "Give the assertion an end date",
    retractAssertion: "Retract the assertion",
    seeDuplicates: "See duplicates",
    openOntology: "Open the ontology",
    letBothStand: "Let both stand",
    violationVia: (p: string) => `via ${p}`,
    violationPath: (n: number) => `${n} facts in the cycle`,
    retractFact: "Data is wrong",
    /** 双事实与环上的违规：撤具体哪一条（#202） */
    retractThis: "Retract",
    relaxAxiom: "Axiom is wrong",
    /** 互斥组可以不止两条 */
    acceptBoth: (n: number): string =>
      n > 2 ? "All are right" : "Both are right",
    runCheck: "Run check",
    checkNeverRun:
      "Not checked yet. Contradictions are found by asking your ontology, so a run here only reports what its axioms actually say.",
    checking: "Checking…",
    checkNoAxioms:
      "No axioms declared, so nothing could be checked. Import an ontology that declares them.",
    checkFound: (n: number) => `${n} new`,
    /** 算出来了，但都是已经在队列里或已被裁决过的——说「3 处矛盾」而列表只有
     *  一条会让人以为界面漏了东西 */
    checkNothingNew: "Nothing new",
    checkClean: (n: number) => `${n} facts checked, no contradictions`,
    // 记忆抽出、等人点头的事实（0015）
    pending: "Awaiting your nod",
    pendingNoPredicate:
      "The ontology has no relation for this; the word is the model's own.",
    pendingOwnWords:
      "In the document's own words; binding to the ontology comes with alignment.",
    pendingNoPredicateChip: "no relation in ontology",
    pendingSaidBy: (name: string) => `said by ${name}`,
    /* 同一个人可以挂着好几个 agent，只写人名分不出是哪一个记的 */
    pendingSaidVia: (name: string, agent: string) =>
      `said by ${name} · via ${agent}`,
    nodCardTitle: (n: number) =>
      n === 1
        ? "One fact extracted from this. Confirm to add it to the graph, or reject."
        : `${n} facts extracted from this. Confirm to add them to the graph, or reject.`,
    confirm: "Confirm",
    reject: "Reject",
    confidence: (pct: number) => `${pct}%`,
    mergeHistory: "Merge history",
    mergedBy: (name: string) => `by ${name}`,
    mergedByAi: "by AI adjudicator",
    revert: "Revert",
    reverted: "Reverted",
    ongoing: "now",
    conflicts: "Conflicts",
    conflictReason: {
      no_time: "new fact has no date",
      simultaneous: "same start date",
      described_evidence: "the newer fact was read off a picture",
      low_confidence: "the newer fact was not sure enough"
    } as Record<string, string>,
    conflictVs: "vs",
    conflictSince: (d: string) => `since ${d}`,
    closeOld: "Close old",
    closeOldAt: (d: string) => `Close old at ${d}`,
    keepBoth: "Keep both",
    rejectNew: "Reject new",
    closeAtPlaceholder: "2024-06-15 · 2024-06 · 2024 · 2024-06-15T14:32Z",
    unconfirmed: "Unconfirmed",
    closeFact: "Close",
    closeFactAt: (d: string) => `Close at ${d}`
  },
  /** 通用组件文案（SearchSelect 等） */
  ui: {
    close: "Close",
    noMatches: "No matches",
    actions: "Actions",
    /** 打字解锁的确认框：解锁输入框的占位 */
    typeToConfirm: (name: string) => `Type “${name}” to confirm`,
    search: "Search",
    reset: "Reset",
    edit: "Edit",
    retry: "Retry",
  },
  kbset: {
    title: "Knowledge base settings",
    general: "General",
    members: "Members",
    imports: "Data import",
    materialize: "Materialize inference results automatically",
    autoResolveTypes: "Resolve entity types after extraction",
    governance: "The agent resolves duplicate entities automatically",
    inferEvery: "Re-derive interval",
    minutes: "minutes",
    lastInference: (when: string) => `last run: ${when}`,
    failedJobs: (n: number) => (n === 1 ? "1 failed job" : `${n} failed jobs`),
    requeue: "Retry failed jobs",
    requeued: (n: number) =>
      n === 1 ? "1 job re-queued" : `${n} jobs re-queued`,
    cardIdentity: "Name and description",
    cardAutomation: "Automation",
    cardJobs: "Failed jobs",
    ontologyLang: "Ontology language",
    cardNamespace: "Namespace",
    nsBaseLabel: "Base IRI",
    nsPrefixesLabel: "Prefixes",
    nsPrefix: "Prefix",
    nsIri: "IRI",
    nsAddPrefix: "Add prefix",
    cardScope: "Extraction scope",
    scopeKinds: "Entity kinds to extract",
    scopeText: "Scope description",
    scopeKindsPlaceholder: "Type and press Enter to add",
    defaultOpenLabel: "Open",
    activity: "Activity",
    auditAllActions: "All actions",
    auditSince: "From this date",
    auditUntil: "Up to this date",
    auditColTime: "Time",
    auditColActor: "Operator",
    auditColAction: "Action",
    auditColTarget: "Target",
    activityEmpty: "Nothing recorded yet.",
    deletedUser: "a removed user",
    // actor_id 为空的两种引擎动作：审阅队列里的自动裁决，和其余后台工作
    adjudicator: "AI adjudicator",
    engine: "the engine",
    auditActions: {
      "entity_type.created": "created entity type",
      "entity_type.updated": "updated entity type",
      "entity_type.deleted": "deleted an entity type",
      "relation_type.created": "created relation type",
      "relation_type.updated": "updated relation type",
      "relation_type.deleted": "deleted a relation type",
      "kb.updated": "updated knowledge base settings",
      "kb.member_set": "set a member role",
      "kb.member_removed": "removed a member",
      "source.created": "created source",
      "source.updated": "updated source",
      "source.deleted": "deleted a source",
      "document.deleted": "deleted document",
      "document.purged": "purged a document",
      "document.restored": "restored a document",
      "ontology.imported": "imported an ontology",
      "ontology.version_published": "published an ontology version",
      "ontology.version_restored": "restored an ontology version",
      "ontology.refinement_approved": "approved an ontology refinement",
      "ontology.types_resolved": "resolved entity types",
      "ontology.types_resolution_reverted": "reverted a type resolution",
      "ontology_proposal.adopted": "adopted an ontology proposal",
      "entity.renamed": "renamed an entity",
      "entity.retyped": "changed an entity's type",
      "graph.rebuild": "rebuilt the graph",
      "fact.confirm": "confirmed a fact",
      "fact.reject": "rejected a fact",
      "fact.close": "closed a fact",
      "fact.nod_confirmed": "confirmed a memory fact",
      "fact.nod_rejected": "rejected a memory fact",
      "fact.time_corrected": "corrected a fact's time",
      "inference.materialized": "materialized inferences",
      "mapping.decided": "decided a mapping",
      "mapping.revised": "revised a mapping",
      "mapping.written": "wrote a mapping",
      "review.merge": "merged a duplicate group",
      "review.keep": "kept a duplicate group apart",
      "merge.manual": "merged entities manually",
      "merge.revert": "reverted a merge",
      "rule.created": "created a business rule",
      "rule.updated": "updated a business rule",
      "rule.deleted": "deleted a business rule",
      "source.re_extract": "re-extracted a source",
      "token.issued": "issued a token",
      "token.revoked": "revoked a token",
      "violation.decided": "decided a violation",
      "defect.decided": "decided an ontology defect",
      "consistency.checked": "ran a consistency check",
      "errata.decided": "decided an erratum",
      "errata.reviewed": "reviewed a batch of errata",
      "competency_question.created": "created a competency question",
      "alignment.kind_word_decided": "decided a kind word",
      "alignment.phrase_decided": "decided a phrase",
      "alignment.rule_decided": "decided an alignment rule",
      "alignment.materialized": "materialized alignments",
      "relation_type.reconciled": "reconciled relation types",
      "ontology.regression_case_added": "added a regression case",
      "conflict.close_old": "resolved a conflict (closed the old fact)",
      "conflict.keep_both": "resolved a conflict (kept both)",
      "conflict.reject_new": "resolved a conflict (rejected the new fact)",
      "jobs.requeued": "requeued failed jobs",
      "data_source.granted": "granted a data source",
      "data_source.revoked": "revoked a data source grant",
      "kb.deleted": "deleted a knowledge base",
      "kb.exported": "exported a knowledge base",
      "kb.sparql": "ran a SPARQL query",
      "mcp.tool_called": "called an MCP tool"
    } as Record<string, string>,
    addMember: "Add…",
    addMemberTitle: "Add member",
    roles: { viewer: "Viewer", editor: "Editor", admin: "Admin" },
    remove: "Remove",
    noMembers: "No per-KB roles set.",
    noWriters: "Nobody has been given write access yet.",
    save: "Save",
    saved: "Saved",
    danger: "Danger zone",
    deleteKb: "Delete this knowledge base",
    deleteBtn: "Delete permanently",
    deleteRowTitle: "Delete this knowledge base",
    deleteRowBtn: "Delete"
  },
  members: {
    systemAdmin: "System admin",
    remove: "Remove",
    deactivate: "Deactivate",
    cancel: "Cancel",
    close: "Close",
    save: "Save",
    reactivate: "Restore",
    roleLabel: "Role",
    filterAll: "All users",
    filterAllRoles: "All roles",
    statusLabel: "Status",
    filterActive: "Active",
    filterDeactivated: "Deactivated",
    deactivateConfirm: (name: string) =>
      `Deactivate ${name}? They lose access everywhere. Their past decisions stay on record.`,
    addExisting: "Add existing user",
    userLabel: "User",
    pickUser: "Select a user to add…",
    add: "Add",
    roles: {
      owner: "Owner",
      admin: "Admin",
      editor: "Editor",
      viewer: "Viewer"
    }
  },
  home: {
    title: "Overview",
    enterGraph: "Open graph",
    kbs: "Libraries",
    documents: "Documents",
    entities: "Entities",
    facts: "Relations",
    sources: "Sources",
    last30: "Last 30 days",
    trendTitle: "Cumulative over 30 days",
    graphPreview: "Graph preview",
    graphOpen: "Open graph",
    ingestTitle: "Document processing",
    ready: "Ready",
    processing: "Processing",
    failed: "Failed",
    readyRate: "Ready rate",
    governanceTitle: "Governance",
    waiting: "To handle",
    pending: "Unconfirmed",
    duplicates: "Duplicates",
    conflicts: "Conflicts",
    violations: "Violations",
    others: "Others",
    decided30: "Handled in 30 days",
    kbListTitle: "Libraries",
    colName: "Name",
    colUpdated: "Updated",
    empty: "No knowledge library yet",
    added30: (n: string) => `+${n} in 30 days`,
    automaticOf: (auto: string) => `automatic ${auto}`,
    kbsCount: (n: string) => `${n} libraries`
  }
};

/** 语言包的结构契约。其余语言包写成 `const zh: Strings = {…}`，漏一条即编译失败 */
export type Strings = typeof en;
