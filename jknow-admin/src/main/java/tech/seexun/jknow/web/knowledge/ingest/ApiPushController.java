package tech.seexun.jknow.web.knowledge.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.store.secrets.SecretsBox;
import tech.seexun.jknow.web.knowledge.events.AppEventBus;
import tech.seexun.jknow.store.SourcesService;
import tech.seexun.jknow.store.entity.SourceRow;

/**
 * api 来源推送（sources_routes.rs:500-555 push）与推陈述（:563-793 push_statements）：
 * 来源专属密钥认证（Bearer ingest_token，常量时间比对），<b>无会话</b>——SessionFilter
 * 对这两条路径放行到路由层，源不存在/kind 不符由这里 404，未认证请求不写任何记录
 * （不给匿名流量制造落库路径）。
 *
 * <p>三路身份语义：新 external_id → 新增；同 ID 同内容 → 无操作；同 ID 新内容 →
 * 原地更新+版本记录。认证通过后每次推送都记一条 run（含格式错误——集成调试全靠它）。
 * 推送失败的两种性质分开（sources_routes.rs:427-450）：调用方发错了（Rejected）记进
 * run 但不算来源同步失败；我们这边没接住（Failed）才把来源标 failed 并进告警中心。
 *
 * <p>体上限 413 由 {@link PushBodyLimitFilter} 在 servlet 链入口压（D-7：push/KB 直灌
 * 2 MiB、statements 256 KiB，对齐 axum DefaultBodyLimit）；这里负责上限之内的一切：
 * IngestBody 强类型反序列化（D-9）——非法 UTF-8 / JSON 语法 / 字段类型错一步 422。
 */
@RestController
public class ApiPushController {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final SourcesService sources;
    private final SourceIngestService ingest;
    private final AppEventBus events;

    public ApiPushController(SourcesService sources, SourceIngestService ingest,
                             AppEventBus events) {
        this.sources = sources;
        this.ingest = ingest;
        this.events = events;
    }

    public record ActionResponse(String action) {
    }

    // ---- POST /api/v1/sources/{sourceId}/ingest（sources_routes.rs:504-555 push） ----

    @PostMapping("/api/v1/sources/{sourceId}/ingest")
    public ActionResponse push(@PathVariable UUID sourceId, @RequestBody byte[] raw,
                               HttpServletRequest request) {
        SourceRow source = requirePushSource(sourceId, "api");
        requireBearer(source, request);
        UUID run = sources.startRun(source.id());
        try {
            SourceIngestService.IngestAction action = handlePush(source, raw);
            return finish(source, run, action);
        } catch (StatementsContract.StatementRejectedException e) {
            // 4xx：负载不合格（JSON 解析、缺字段）——记进 run 供集成调试，但不算来源
            // 同步失败：来源没坏，是那一次请求不合格
            return fail(source, run, e.getMessage(), false);
        } catch (PushFailedException e) {
            // 摄入本身失败：该把来源标成 failed 并进告警中心
            return fail(source, run, e.getMessage(), true);
        }
    }

    // ---- POST /api/v1/sources/{sourceId}/statements（sources_routes.rs:563-793） ----

    /**
     * 推陈述（0054）：请求体就是开放抽取契约（e/s/n）外加 api 推送的那层信封。同一把
     * 钥匙、同一套身份语义（{@code statements:{external_id}}）、同一份 run 记录；不同
     * 的只有两点，都在门口定死：载荷照原样成为文档，一整块；信封与契约之外的任何键
     * 都拒收。
     */
    @PostMapping("/api/v1/sources/{sourceId}/statements")
    public ActionResponse pushStatements(@PathVariable UUID sourceId, @RequestBody byte[] raw,
                                         HttpServletRequest request) {
        SourceRow source = requirePushSource(sourceId, "statements");
        requireBearer(source, request);
        UUID run = sources.startRun(source.id());
        try {
            SourceIngestService.IngestAction action = handleStatementsPush(source, raw);
            return finish(source, run, action);
        } catch (StatementsContract.StatementRejectedException e) {
            return fail(source, run, e.getMessage(), false);
        } catch (PushFailedException e) {
            return fail(source, run, e.getMessage(), true);
        }
    }

    // ==== 认证（sources_routes.rs:505-524） ====

    /** 源不存在或 kind 不符 → 404（与其它来源端点同一「当不存在」口径）。 */
    private SourceRow requirePushSource(UUID sourceId, String kind) {
        SourceRow source = sources.require(sourceId);
        if (!kind.equals(source.kind())) {
            throw AppException.NOT_FOUND;
        }
        return source;
    }

    /** Bearer 密钥校验（常量时间比对）：缺失/空/不符一律 401。 */
    private void requireBearer(SourceRow source, HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        String token = header != null && header.startsWith("Bearer ")
                ? header.substring("Bearer ".length()).trim() : null;
        if (token == null || token.isEmpty()) {
            throw AppException.UNAUTHORIZED;
        }
        String stored;
        try {
            stored = sources.openIngestToken(source);
        } catch (AppException e) {
            if (!SecretsBox.UNOPENABLE_CODE.equals(e.code().orElse(null))) {
                throw e;
            }
            // 密文打不开（例：令牌是用换掉的旧密钥封的）对推送方来说就是凭据无效：
            // 按外部鉴权口径回 401，原因细节不出去。自救出口是已登录的 rotate-token
            throw AppException.UNAUTHORIZED;
        }
        if (!PushTokens.pushKeyMatches(stored, token)) {
            throw AppException.UNAUTHORIZED;
        }
    }

    // ==== 处理（sources_routes.rs:447-498 handle_push / :762-793 handle_statements_push） ====

    /**
     * IngestBody 的强类型反序列化（sources_routes.rs:364-382 + :452-453 一步 422）：
     * 严格 UTF-8 → JSON 语法 → 字段类型，全部先于身份、墓碑与空字段校验——与 serde 一致，
     * 墓碑请求带坏 doc_time 同样被拒（此前 docTime 在墓碑分支之后才解析，墓碑反而成功）。
     */
    private SourceIngestService.IngestAction handlePush(SourceRow source, byte[] raw) {
        JsonNode body;
        try {
            body = JSON.readTree(StrictUtf8.decode(raw));
        } catch (CharacterCodingException e) {
            // serde_json 对字节切片强制合法 UTF-8——非法字节不再被 U+FFFD 洗白后照单全收
            throw rejected("Invalid JSON payload: invalid utf-8 sequence");
        } catch (Exception e) {
            throw rejected("Invalid JSON payload: " + e.getMessage());
        }
        // serde IngestBody：filename: String 必填；content/deleted 缺省但类型错即拒；
        // external_id/doc_time 是 Option——显式 null 与缺省同义，类型错仍拒
        String filename = requiredString(body, "filename");
        String content = defaultedString(body, "content");
        String externalId = optionalString(body, "external_id");
        OffsetDateTime docTime = optionalDocTime(body);
        boolean deleted = defaultedBoolean(body, "deleted");
        String identity = externalId != null && !externalId.trim().isEmpty()
                ? externalId.trim() : filename.trim();
        if (identity.isEmpty()) {
            throw rejected("external_id or filename is required");
        }
        String key = "api:" + identity;

        // 墓碑：标记「不在来源中」（与 custom 的 deleted[] 同一条路径），content 可省略
        if (deleted) {
            try {
                ingest.markMissingKeys(source.id(), List.of(key));
            } catch (Exception e) {
                throw new PushFailedException(messageOf(e));
            }
            return SourceIngestService.IngestAction.Tombstoned;
        }

        if (filename.trim().isEmpty() || content.trim().isEmpty()) {
            throw rejected("filename and content are required");
        }
        try {
            SourceIngestService.IngestAction action = ingest.ingestItem(source.kbId(),
                    source.id(), key, filename.trim(), "text/plain",
                    content.getBytes(StandardCharsets.UTF_8), docTime);
            // 失而复得：曾被墓碑标记的身份再次正常推送，摘掉 missing 标记
            ingest.clearMissingKeys(source.id(), List.of(key));
            return action;
        } catch (Exception e) {
            throw new PushFailedException(messageOf(e));
        }
    }

    private SourceIngestService.IngestAction handleStatementsPush(SourceRow source, byte[] raw) {
        StatementsContract.Validated validated = StatementsContract.validate(raw);
        String key = "statements:" + validated.externalId();
        if (validated.deleted()) {
            try {
                ingest.markMissingKeys(source.id(), List.of(key));
            } catch (Exception e) {
                throw new PushFailedException(messageOf(e));
            }
            return SourceIngestService.IngestAction.Tombstoned;
        }
        // 整份一块：mimeType application/json，文件名 {identity}.json
        String filename = validated.externalId() + ".json";
        try {
            SourceIngestService.IngestAction action = ingest.ingestItem(source.kbId(),
                    source.id(), key, filename, "application/json",
                    validated.content().getBytes(StandardCharsets.UTF_8), validated.docTime());
            ingest.clearMissingKeys(source.id(), List.of(key));
            return action;
        } catch (Exception e) {
            throw new PushFailedException(messageOf(e));
        }
    }

    private static StatementsContract.StatementRejectedException rejected(String message) {
        return new StatementsContract.StatementRejectedException(message);
    }

    // ==== run 收尾（sources_routes.rs:527-554） ====

    private ActionResponse finish(SourceRow source, UUID run,
                                  SourceIngestService.IngestAction action) {
        int created = action == SourceIngestService.IngestAction.Created ? 1 : 0;
        int updated = action == SourceIngestService.IngestAction.Updated
                || action == SourceIngestService.IngestAction.Moved ? 1 : 0;
        sources.finishRun(run, source.id(), null, created, updated);
        // 来源行同步反映「上一次推送」：操作条/左栏状态点直接可用
        sources.finishSync(source.id(), null, created);
        events.emitSource(source.kbId());
        return new ActionResponse(action.wire());
    }

    private ActionResponse fail(SourceRow source, UUID run, String message,
                                boolean failedSync) {
        sources.finishRun(run, source.id(), message, 0, 0);
        if (failedSync) {
            sources.finishSync(source.id(), message, 0);
        }
        events.emitSource(source.kbId());
        throw AppException.validation(message);
    }

    // ==== IngestBody 强类型取值（serde IngestBody 的逐字段语义，sources_routes.rs:364-382） ====

    /** `filename: String`：缺键 → missing field；显式 null/非串 → invalid type（serde 同拒）。 */
    private static String requiredString(JsonNode body, String field) {
        JsonNode node = body.get(field);
        if (node == null) {
            throw rejected("Invalid JSON payload: missing field `" + field + "`");
        }
        if (!node.isTextual()) {
            throw rejected(invalidType(field, node, "a string"));
        }
        return node.asText();
    }

    /** `content: String` 带 serde(default)：缺键 → 缺省 ""；显式 null/非串 → invalid type
     *  （default 只补缺键，显式 null 仍是类型错）。 */
    private static String defaultedString(JsonNode body, String field) {
        JsonNode node = body.get(field);
        if (node == null) {
            return "";
        }
        if (!node.isTextual()) {
            throw rejected(invalidType(field, node, "a string"));
        }
        return node.asText();
    }

    /** `external_id: Option<String>`：缺键与显式 null 同为 None；非串 → invalid type。 */
    private static String optionalString(JsonNode body, String field) {
        JsonNode node = body.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw rejected(invalidType(field, node, "a string"));
        }
        return node.asText();
    }

    /** `deleted: bool` 带 serde(default)：缺键 → false；显式 null/非布尔 → invalid type。 */
    private static boolean defaultedBoolean(JsonNode body, String field) {
        JsonNode node = body.get(field);
        if (node == null) {
            return false;
        }
        if (!node.isBoolean()) {
            throw rejected(invalidType(field, node, "a boolean"));
        }
        return node.booleanValue();
    }

    /** `doc_time: Option<DateTime<Utc>>`（serde 在反序列化阶段就解析，先于墓碑分支）：
     *  缺键/显式 null → 无日期；非串 → invalid type；串但解析不动 → invalid RFC 3339。 */
    private static OffsetDateTime optionalDocTime(JsonNode body) {
        JsonNode node = body.get("doc_time");
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw rejected(invalidType("doc_time", node, "an RFC 3339 timestamp"));
        }
        try {
            return OffsetDateTime.parse(node.asText());
        } catch (Exception e) {
            throw rejected("Invalid JSON payload: doc_time: invalid RFC 3339 timestamp");
        }
    }

    /**
     * serde "invalid type: …, expected …" 的 Java 近似（字段名前置，便于定位）。
     * 包级可见：推陈述信封（{@link StatementsContract}）的 deleted 取同一文案口径。
     */
    static String invalidType(String field, JsonNode node, String expected) {
        return "Invalid JSON payload: " + field + ": invalid type: " + serdeKind(node)
                + ", expected " + expected;
    }

    /** serde 对 JSON 值的 Debug 形态：integer `5`、floating point `1.5`、boolean `true`、
     *  string "yes"、sequence、map、null。 */
    static String serdeKind(JsonNode node) {
        if (node.isNull()) {
            return "null";
        }
        if (node.isBoolean()) {
            return "boolean `" + node.booleanValue() + "`";
        }
        if (node.isIntegralNumber()) {
            return "integer `" + node.asText() + "`";
        }
        if (node.isNumber()) {
            return "floating point `" + node.asText() + "`";
        }
        if (node.isTextual()) {
            return "string \"" + node.asText() + "\"";
        }
        if (node.isArray()) {
            return "sequence";
        }
        return "map";
    }

    /** 嵌套异常链拼一句（Rust format!("{e}") 的近似：取最深一层可读消息）。 */
    private static String messageOf(Throwable e) {
        String message = e.getMessage();
        return message != null ? message : e.getClass().getSimpleName();
    }

    /** 摄入本身失败（我们没接住）——来源标 failed 并进告警中心。 */
    static final class PushFailedException extends RuntimeException {
        PushFailedException(String message) {
            super(message);
        }
    }
}
