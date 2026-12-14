// 英文语言包。这一份是**结构的权威**：`Strings = typeof en`，其余语言包按它定型，
// 漏一条就编译不过（见 docs/decisions/0004）。
//
// 加新文案时先加在这里，再补其余语言包——顺序反了会得到一个类型错误，那正是本意。
export const en = {
  /** 服务端校验错误的措辞。key = 服务端给的 code；缺一条就退回英文原句，不会崩。
      契约守卫（调错接口才碰得到）刻意不在这里——它们的读者是开发者 */
  err: {
    bad_email: "That doesn't look like an email address.",
    password_too_short: "Password must be at least 8 characters.",
    bad_display_name: "Display name must be 1-64 characters.",
    wrong_password: "Current password is incorrect.",
    registration_closed:
      "Sign-up is closed on this deployment — ask an administrator for an account.",
    no_chat_model:
      "No chat model configured yet. Set one under Administration → Models.",
    // 对话流里没答成的那一轮：`error` 帧带的 code（服务端的英文原句只给日志）
    answer_empty: "The model returned an empty answer. Ask again.",
    answer_tool_text: "The model wrote a tool call as text instead of answering. Ask again.",
    answer_tool_call: "The model kept calling tools after its lookups ran out. Ask again.",
    answer_too_long: "The answer went past the size limit and was not kept.",
    answer_failed: "The answer could not be completed. Ask again.",
    answer_not_saved: "The answer could not be saved. Try again later.",
    search_failed: "The documents could not be searched.",
    mapping_search_failed: "Relevant data mappings could not be retrieved.",
    stream_ended:
      "The answer stream ended unexpectedly. Reopen the conversation to check its status.",
    stream_lagged: "This page fell behind the answer stream. Reopen the conversation.",
    model_out_of_credit:
      "The model account cannot pay for this request. Top it up, or pick another endpoint under Administration → Models.",
    model_rate_limited: "The model endpoint is rate limiting. Wait a moment and ask again.",
    model_unavailable: "The model endpoint is unavailable right now. Try again shortly.",
    model_unreachable:
      "The model endpoint gave no usable answer. Check its address under Administration → Models.",
    context_too_long: "This conversation is too long for the model. Start a new conversation.",
    model_rejected:
      "The model endpoint refused the request. Check the model settings under Administration → Models.",
    // 重答（#936）被拒。生成中又来一个新问题（#961）也是 409；两边用同一个 code
    answer_running: "An answer is still being written in this conversation. Wait for it to finish.",
    retry_answered: "That question already has an answer, or the conversation went on after it.",
    retry_not_question: "Only a question can be answered again.",
    retry_needs_conversation: "A retry needs the conversation its question is in.",
    bad_upload: "That upload could not be read.",
    upload_read_failed: "The file could not be read to the end.",
    no_files: "No file was attached.",
    upload_needs_folder: "Files can only be uploaded into a folder source.",
    empty_file: "That file is empty.",
    file_too_large: "That file is too large — the limit is 8 MB.",
    bad_ontology_file: "That is not a readable OWL or RDFS file.",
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
    builtin_name_attribute: "The name attribute is built in and cannot be edited.",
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
      "This data source is not granted to this workspace. Ask a deployment admin to grant it in Administration → Data sources.",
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
  },
  /** 机器给的补充（cron 解析器的原话之类）缀在措辞后面 */
  errDetail: (msg: string, detail: string) => `${msg} (${detail})`,
  toast: {
    // 哪一处复制不成都说这一句：页面没有剪贴板 API，浏览器也不让用老办法复制
    copyFailed: "Could not copy. Select the text and copy it by hand.",
  },

  ask: {
    streamInterrupted: "The answer stream was interrupted. Reopen the conversation to check its status.",
    /* 轨迹上每一步的话（#942）。服务端只给字段：状态、数、时刻，怎么说在这里定。
       查询、实体名、来源名、问数的目的、记下的那句话是数据，原样显示；
       没有这些字段的旧消息仍显示当时存下的英文 */
    step: {
      failed: "failed",
      documentNotFound: "document not found",
      entityNotFound: "entity not found",
      sourceNotFound: "no such data source",
      unknownTool: "unknown tool",
      /* 参数整个解析不出来：多半是模型的输出撞上上限，在半路断了 */
      unparsed: "incomplete arguments",
      missing: (param: string) => `missing ${param}`,
      invalid: (param: string) => `invalid ${param}`,
      sources: (n: number) => `${n} source${n === 1 ? "" : "s"}`,
      sections: (n: number) => `${n} section${n === 1 ? "" : "s"}`,
      matches: (n: number, total?: number) =>
        total === undefined
          ? `${n} match${n === 1 ? "" : "es"}`
          : `${n} of ${total} matches`,
      /* `at` 是世界时间（那时成立的），`recorded` 是下面两句之一（那时记下的） */
      facts: (n: number, at: string | null, recorded: string | null) =>
        `${n} fact${n === 1 ? "" : "s"}${at ? ` at ${at}` : ""}${recorded ? `, ${recorded}` : ""}`,
      recordedBy: (t: string) => `as recorded by ${t}`,
      recordedBefore: (t: string) => `as recorded before ${t}`,
      linked: (n: number, total: number) =>
        n === total ? `${n} linked` : `${n} of ${total} linked`,
      dated: (n: number, total: number) =>
        n === total
          ? `${n} dated fact${n === 1 ? "" : "s"}`
          : `${n} of ${total} dated facts`,
      /* `more`：列到上限就停了，后面可能还有 */
      paths: (n: number, more: boolean, hops: number) =>
        n === 0
          ? "no path"
          : `${n}${more ? "+" : ""} path${n === 1 && !more ? "" : "s"}, shortest ${hops} hop${hops === 1 ? "" : "s"}`,
      changes: (n: number, more: boolean) =>
        n === 0 ? "no changes" : `${n}${more ? "+" : ""} change${n === 1 && !more ? "" : "s"}`,
      /* 没给 until 的窗口开到现在：「2026-09-01 → now」 */
      now: "now",
      rows: (n: number, more: boolean) =>
        `${n}${more ? "+" : ""} row${n === 1 && !more ? "" : "s"}`,
      rules: (n: number) => (n === 0 ? "none" : `${n} rule${n === 1 ? "" : "s"}`),
      /* rule_matches：这条规则此刻标出了几处 */
      marked: (n: number) => `${n} marked`,
    },
  },
  origin: {
    ocr: (page: number | null) => (page === null ? "OCR" : `OCR · p. ${page}`),
    transcribed: (span: string | null, speakers: string[]) =>
      ["Transcribed", span, speakers.length > 0 ? speakers.join(", ") : null]
        .filter(Boolean)
        .join(" · "),
    described: "Described by a model",
  },
  settings: {
    datasources: {
      connString: "Connection string — the scheme picks the engine",
      engineRaw: "Connection string",
      fHost: "Host",
      fPort: "Port",
      fDatabase: "Database",
      fUser: "User",
      fPassword: "Password",
      fCatalog: "Catalog",
      fSchema: "Schema",
      fToken: "Token",
      fWarehouse: "Warehouse",
      fWarehouseId: "Warehouse ID",
      fAccount: "Account host",
    },
  },
  ontology: {
    ruleOpGt: "is above",
    ruleOpGte: "is at least",
    ruleOpLt: "is below",
    ruleOpLte: "is at most",
    ruleOpBetween: "is between",
    ruleOpIn: "is one of",
    ruleOpNotIn: "is not one of",
    ruleOpPresent: "is recorded",
  },
  review: {
    alignmentConflict: "This decision conflicts with the current state. Refresh and review it before trying again.",
    alignmentKindWordBusy: "This kind word is being updated by another operation. Please try again shortly.",
  },
};

/** 语言包的结构契约。其余语言包写成 `const zh: Strings = {…}`，漏一条即编译失败 */
export type Strings = typeof en;
