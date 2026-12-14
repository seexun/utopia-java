package tech.seexun.jknow.web.knowledge.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.llm.ChatClient;
import tech.seexun.jknow.llm.EmbedClient;
import tech.seexun.jknow.web.knowledge.auth.SessionFilter;
import tech.seexun.jknow.web.knowledge.rbac.Role;
import tech.seexun.jknow.web.knowledge.rbac.WorkspaceAccess;
import tech.seexun.jknow.store.DocumentsWriteService;
import tech.seexun.jknow.store.JobsService;
import tech.seexun.jknow.store.SettingsService;
import tech.seexun.jknow.store.entity.LlmSettingsRow;
import tech.seexun.jknow.store.entity.UserRow;
import tech.seexun.jknow.store.mapper.KbMapper;
import tech.seexun.jknow.store.mapper.WorkspaceMapper;
import tech.seexun.jknow.store.secrets.SecretsBox;

/**
 * 工作区设置写路径三端点（对齐旧仓库 crates/utopia-server/src/api/settings_routes.rs:45-237）：
 * 主卡 PUT（密钥 COALESCE：None/空串=保留旧值）、OCR 卡（换供应商不保留旧密钥+配上即
 * requeue_waiting_for_reader）、转写卡（同上）。GET 面（脱敏视图）在 WorkspaceKbController。
 * 另有两个连通性测试端点：测已保存的四套、按一套测屏幕上的值（{@link #test} / {@link #testOne}）。
 *
 * <p>SSE document 事件推送（Rust {@code state.emit_document}）M1 已随事件面整体 deferred
 * （COVERAGE.md 同款处置），此处不补——前端列表靠轮询/重取，M2 事件里程碑统一回收。
 */
@RestController
@PreAuthorize("@ss.hasPermi('knowledge:settings:list')")
public class SettingsPutController {

    /** reasoning effort 的值域（settings_routes.rs:82-88）；PUT 与单套测试共用。 */
    private static final List<String> REASONING_EFFORTS =
            List.of("none", "minimal", "low", "medium", "high");
    private static final String BAD_EFFORT =
            "reasoning effort is one of none, minimal, low, medium, high, or empty";
    /** 四套模型设置：路径里的 {kind}，也是「全部测试」返回体的键。 */
    private static final List<String> KINDS = List.of("chat", "embed", "ocr", "transcribe");

    private final SettingsService settings;
    private final DocumentsWriteService documents;
    private final JobsService jobs;
    private final KbMapper kbs;
    private final WorkspaceAccess workspaceAccess;
    private final ObjectMapper mapper;
    private final WorkspaceMapper workspaces;
    private final SecretsBox secrets;

    public SettingsPutController(SettingsService settings, DocumentsWriteService documents,
                                 JobsService jobs, KbMapper kbs, WorkspaceAccess workspaceAccess,
                                 ObjectMapper mapper, WorkspaceMapper workspaces,
                                 SecretsBox secrets) {
        this.settings = settings;
        this.documents = documents;
        this.jobs = jobs;
        this.kbs = kbs;
        this.workspaceAccess = workspaceAccess;
        this.mapper = mapper;
        this.workspaces = workspaces;
        this.secrets = secrets;
    }

    /**
     * settings_routes.rs:46-57 PutSettingsReq：None 或空串 = 保留旧密钥；effort 缺席=不改。
     * Rust 侧字段全 Option（serde 缺键=None——serde-probe 实测），而全局
     * fail-on-missing-creator-properties 会把缺键拒成 422：沿用 SearchReqDeserializer
     * 先例，自定义反序列化恢复「缺键=None」的 serde 语义（键在而值非字符串才容错丢弃，
     * 同 RegisterRequest.org_name 的处置）。
     */
    @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
            using = SettingsPutController.PutSettingsDeserializer.class)
    public record PutSettingsRequest(String chatBaseUrl, String chatApiKey, String chatModel,
                                      String chatReasoningEffort, String embedBaseUrl,
                                      String embedApiKey, String embedModel, Integer embedDim) {
    }

    static final class PutSettingsDeserializer
            extends com.fasterxml.jackson.databind.JsonDeserializer<PutSettingsRequest> {
        @Override
        public PutSettingsRequest deserialize(com.fasterxml.jackson.core.JsonParser p,
                                              com.fasterxml.jackson.databind.DeserializationContext ctxt)
                throws java.io.IOException {
            com.fasterxml.jackson.databind.JsonNode n = p.getCodec().readTree(p);
            Integer dim = null;
            if (n.hasNonNull("embed_dim")) {
                com.fasterxml.jackson.databind.JsonNode d = n.get("embed_dim");
                if (!d.isIntegralNumber()) {
                    throw com.fasterxml.jackson.databind.exc.MismatchedInputException.from(p,
                            PutSettingsRequest.class,
                            "invalid type: " + d.getNodeType().toString().toLowerCase()
                                    + ", expected i32");
                }
                dim = d.asInt();
            }
            return new PutSettingsRequest(optText(n, "chat_base_url"), optText(n, "chat_api_key"),
                    optText(n, "chat_model"), optText(n, "chat_reasoning_effort"),
                    optText(n, "embed_base_url"), optText(n, "embed_api_key"),
                    optText(n, "embed_model"), dim);
        }
    }

    /** settings_routes.rs:125-135 PutOcrReq（全 Option，serde 缺键=None）。 */
    @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
            using = SettingsPutController.PutOcrDeserializer.class)
    public record PutOcrRequest(String provider, String baseUrl, String apiKey, String backend,
                                String model) {
    }

    static final class PutOcrDeserializer
            extends com.fasterxml.jackson.databind.JsonDeserializer<PutOcrRequest> {
        @Override
        public PutOcrRequest deserialize(com.fasterxml.jackson.core.JsonParser p,
                                         com.fasterxml.jackson.databind.DeserializationContext ctxt)
                throws java.io.IOException {
            com.fasterxml.jackson.databind.JsonNode n = p.getCodec().readTree(p);
            return new PutOcrRequest(optText(n, "provider"), optText(n, "base_url"),
                    optText(n, "api_key"), optText(n, "backend"), optText(n, "model"));
        }
    }

    /** settings_routes.rs:191-197 PutTranscribeReq（全 Option，serde 缺键=None）。 */
    @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
            using = SettingsPutController.PutTranscribeDeserializer.class)
    public record PutTranscribeRequest(String baseUrl, String apiKey, String model) {
    }

    static final class PutTranscribeDeserializer
            extends com.fasterxml.jackson.databind.JsonDeserializer<PutTranscribeRequest> {
        @Override
        public PutTranscribeRequest deserialize(com.fasterxml.jackson.core.JsonParser p,
                                                com.fasterxml.jackson.databind.DeserializationContext ctxt)
                throws java.io.IOException {
            com.fasterxml.jackson.databind.JsonNode n = p.getCodec().readTree(p);
            return new PutTranscribeRequest(optText(n, "base_url"), optText(n, "api_key"),
                    optText(n, "model"));
        }
    }

    /**
     * 单套连通性测试的入参：界面当前这一套表单的值。四套共用一个形状——OCR 的
     * provider / backend 连通性测试用不到，不收。同样是全 Option、缺键=None。
     */
    @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
            using = SettingsPutController.TestOneDeserializer.class)
    public record TestOneRequest(String baseUrl, String apiKey, String model,
                                 String reasoningEffort) {
    }

    static final class TestOneDeserializer
            extends com.fasterxml.jackson.databind.JsonDeserializer<TestOneRequest> {
        @Override
        public TestOneRequest deserialize(com.fasterxml.jackson.core.JsonParser p,
                                          com.fasterxml.jackson.databind.DeserializationContext ctxt)
                throws java.io.IOException {
            com.fasterxml.jackson.databind.JsonNode n = p.getCodec().readTree(p);
            return new TestOneRequest(optText(n, "base_url"), optText(n, "api_key"),
                    optText(n, "model"), optText(n, "reasoning_effort"));
        }
    }

    /** Option&lt;String&gt; 的 serde 语义：缺键/显式 null/非字符串值都归 None（先例：org_name）。 */
    private static String optText(com.fasterxml.jackson.databind.JsonNode n, String field) {
        return n.hasNonNull(field) && n.get(field).isTextual() ? n.get(field).asText() : null;
    }

    /** settings_routes.rs:59-122 put（Admin）。 */
    @PreAuthorize("@ss.hasPermi('knowledge:settings:edit')")
    @PutMapping("/api/v1/workspaces/{workspaceId}/settings")
    public Map<String, Object> put(@PathVariable UUID workspaceId,
                                   @RequestBody PutSettingsRequest req,
                                   HttpServletRequest request) {
        UserRow user = user(request);
        workspaceAccess.requireRole(user, workspaceId, Role.ADMIN);
        settings.upsert(workspaceId,
                nonempty(req.chatBaseUrl()), nonempty(req.chatApiKey()), nonempty(req.chatModel()),
                nonempty(req.embedBaseUrl()), nonempty(req.embedApiKey()), nonempty(req.embedModel()),
                req.embedDim());
        if (req.chatReasoningEffort() != null) {
            String effort = nonempty(req.chatReasoningEffort());
            if (effort != null && !REASONING_EFFORTS.contains(effort)) {
                throw AppException.invalid("bad_reasoning_effort", BAD_EFFORT);
            }
            settings.setChatReasoningEffort(workspaceId, effort);
        }
        // 配好嵌入模型的这一刻，就是本体索引能开工的最早时刻（settings_routes.rs:102-119）：
        // 注册时自动建的默认库装着本体包而那一刻还没有模型——在这里补排一次，
        // 索引在用户还在想上传什么的时候就建起来了（enqueue 失败不阻断保存，let _ = 同义）。
        if (nonempty(req.embedModel()) != null) {
            for (UUID kbId : kbs.selectIdsForWorkspace(workspaceId)) {
                try {
                    jobs.enqueueUnlessQueued("embed_ontology",
                            mapper.createObjectNode().put("kb_id", kbId.toString()));
                } catch (Exception e) {
                    // Rust 调用点 let _ =：补排失败不阻断保存，抽取侧另有兜底
                }
            }
        }
        return Map.of("ok", true);
    }

    /** settings_routes.rs:142-188 put_ocr（Admin）：配上的这一刻，等它的扫描件/图片重新排队。 */
    @PreAuthorize("@ss.hasPermi('knowledge:settings:edit')")
    @PutMapping("/api/v1/workspaces/{workspaceId}/settings/ocr")
    public Map<String, Object> putOcr(@PathVariable UUID workspaceId,
                                      @RequestBody PutOcrRequest req,
                                      HttpServletRequest request) {
        UserRow user = user(request);
        workspaceAccess.requireRole(user, workspaceId, Role.ADMIN);
        String provider = nonempty(req.provider());
        if (provider != null && !List.of("mineru", "ark").contains(provider)) {
            throw AppException.invalid("unsupported_reader_provider",
                    "The OCR provider must be mineru or ark");
        }
        LlmSettingsRow saved = settings.upsertOcr(workspaceId, provider, nonempty(req.baseUrl()),
                nonempty(req.apiKey()), nonempty(req.backend()), nonempty(req.model()));
        int requeued = 0;
        if (saved.ocrReady()) {
            requeued = documents.requeueWaitingForReader(workspaceId, "ocr").size();
        }
        return Map.of("ok", true, "requeued", requeued);
    }

    /** settings_routes.rs:201-237 put_transcribe（Admin）：等它的录音重新排队。 */
    @PreAuthorize("@ss.hasPermi('knowledge:settings:edit')")
    @PutMapping("/api/v1/workspaces/{workspaceId}/settings/transcribe")
    public Map<String, Object> putTranscribe(@PathVariable UUID workspaceId,
                                             @RequestBody PutTranscribeRequest req,
                                             HttpServletRequest request) {
        UserRow user = user(request);
        workspaceAccess.requireRole(user, workspaceId, Role.ADMIN);
        String baseUrl = nonempty(req.baseUrl());
        String model = nonempty(req.model());
        settings.upsertTranscribe(workspaceId, baseUrl, nonempty(req.apiKey()), model);
        int requeued = 0;
        if (baseUrl != null && model != null) {
            requeued = documents.requeueWaitingForReader(workspaceId, "transcribe").size();
        }
        return Map.of("ok", true, "requeued", requeued);
    }

    /** settings_routes.rs:66-71 nonempty：trim 后非空才有值；空串=保留旧密钥。 */
    private static String nonempty(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static UserRow user(HttpServletRequest request) {
        UserRow user = (UserRow) request.getAttribute(SessionFilter.USER_ATTR);
        if (user == null) {
            throw AppException.UNAUTHORIZED;
        }
        return user;
    }

    /**
     * settings_routes.rs:239-296 test（M5 任务 6 切流演练落位）：连通性测试，测<b>已保存</b>
     * 的四套——对话发一条最小消息；embedding 试算一条并返回维度；OCR 问一声 health
     * （MinerU GET /health 同路径）；转写 Java 未迁移读取器执行器（D4 边缘裁剪记录），
     * 只报 unsupported。四套各测各的：哪一把钥匙打不开只报在那一套上。界面「全部测试」用。
     */
    @PostMapping("/api/v1/workspaces/{id}/settings/test")
    public ObjectNode test(@PathVariable UUID id, HttpServletRequest request) {
        UserRow user = user(request);
        workspaceAccess.requireRole(user, id, Role.ADMIN);
        LlmSettingsRow saved = workspaces.selectSettings(id);
        ObjectNode out = mapper.createObjectNode();
        for (String kind : KINDS) {
            out.set(kind, testKind(saved, kind, null));
        }
        return out;
    }

    /**
     * 单套连通性测试（模型配置页「测试连接」）：测<b>屏幕上</b>的这一套，不用先保存；
     * api_key 留空 = 用已保存的。要写权限——留空的钥匙会带着已保存的密钥去连请求里给的
     * 地址，能改设置的人本来就能这么做，只读的人不行。
     */
    @PreAuthorize("@ss.hasPermi('knowledge:settings:edit')")
    @PostMapping("/api/v1/workspaces/{id}/settings/{kind}/test")
    public ObjectNode testOne(@PathVariable UUID id, @PathVariable String kind,
                              @RequestBody TestOneRequest req, HttpServletRequest request) {
        UserRow user = user(request);
        workspaceAccess.requireRole(user, id, Role.ADMIN);
        return testKind(workspaces.selectSettings(id), kind, req);
    }

    /** 已保存的某一套：钥匙仍是封印形态，屏幕上留空要用时才开封。 */
    private record SavedEndpoint(String baseUrl, String model, String reasoningEffort,
                                 String sealedKey) {
    }

    /** 没有行 = 哪一套都没配过。OCR 的测试只问 health、不带钥匙——不取封印串，也就不开封。 */
    private static SavedEndpoint savedEndpoint(LlmSettingsRow row, String kind) {
        if (row == null) {
            return new SavedEndpoint(null, null, null, null);
        }
        return switch (kind) {
            case "chat" -> new SavedEndpoint(row.chatBaseUrl(), row.chatModel(),
                    row.chatReasoningEffort(), row.chatApiKey());
            case "embed" -> new SavedEndpoint(row.embedBaseUrl(), row.embedModel(), null,
                    row.embedApiKey());
            default -> new SavedEndpoint(row.ocrBaseUrl(), null, null, null);
        };
    }

    /**
     * 一套的连通性。onScreen 为 null = 测已保存的；否则屏幕上的值盖在已保存的之上——
     * 只盖填了的字段，api_key 留空才开封已保存的<b>这一把</b>（别的套的钥匙打不开不拖累
     * 这一套）。返回体各套同形：ok + reply / dim / version，失败带 error。
     */
    private ObjectNode testKind(LlmSettingsRow row, String kind, TestOneRequest onScreen) {
        if (!KINDS.contains(kind)) {
            throw AppException.invalid("bad_settings_kind",
                    "kind is one of chat, embed, ocr, transcribe");
        }
        if ("transcribe".equals(kind)) {
            return mapper.createObjectNode().put("ok", false).put("unsupported", true)
                    .put("error", "transcription executor not migrated (D4)");
        }
        SavedEndpoint saved = savedEndpoint(row, kind);
        String baseUrl = overlay(screen(onScreen, TestOneRequest::baseUrl), saved.baseUrl());
        if (baseUrl == null) {
            return notConfigured();
        }
        if ("ocr".equals(kind)) {
            return testOcr(baseUrl);
        }
        String model = overlay(screen(onScreen, TestOneRequest::model), saved.model());
        if (model == null) {
            return notConfigured();
        }
        String apiKey = screen(onScreen, TestOneRequest::apiKey);
        if (apiKey == null) {
            // 留空才开封已保存的这一把——屏幕上带了新钥匙就不碰库里那把（它可能已经打不开）
            try {
                apiKey = unseal(saved.sealedKey());
            } catch (AppException e) {
                // 打不开（换过 secret.key）：报在这一套上，别套照常测
                return mapper.createObjectNode().put("ok", false)
                        .put("code", SecretsBox.UNOPENABLE_CODE).put("error", e.getMessage());
            }
        }
        if (!"chat".equals(kind)) {
            return testEmbed(baseUrl, apiKey, model);
        }
        // 推理强度：这个字段没给 = 用已保存的；给了就用屏幕上的（空串 = 不带），值域同 PUT
        String effort = onScreen == null || onScreen.reasoningEffort() == null
                ? saved.reasoningEffort() : nonempty(onScreen.reasoningEffort());
        if (effort != null && !REASONING_EFFORTS.contains(effort)) {
            throw AppException.invalid("bad_reasoning_effort", BAD_EFFORT);
        }
        return testChat(baseUrl, apiKey, model, effort);
    }

    /** 屏幕上的值（trim 后空 = 没填）；测已保存的（onScreen 为 null）时恒为 null。 */
    private static String screen(TestOneRequest onScreen, Function<TestOneRequest, String> field) {
        return onScreen == null ? null : nonempty(field.apply(onScreen));
    }

    /** 屏幕上填了用屏幕上的，留空用已保存的。 */
    private static <T> T overlay(T onScreen, T saved) {
        return onScreen != null ? onScreen : saved;
    }

    private String unseal(String sealedKey) {
        return sealedKey == null ? null : secrets.openOpt(sealedKey);
    }

    /** 没配地址或模型：没什么可测的——带稳定 code，界面按「未配置」显示，不算连接失败。 */
    private ObjectNode notConfigured() {
        return mapper.createObjectNode().put("ok", false).put("code", "not_configured")
                .put("error", "Not configured");
    }

    /** 对话：发一条最小消息；ok 时带回复的前 50 个字符。 */
    private ObjectNode testChat(String baseUrl, String apiKey, String model, String effort) {
        ObjectNode out = mapper.createObjectNode();
        try {
            var reply = new ChatClient(baseUrl, apiKey, model, effort).chatAtStreaming(
                    List.of(ChatClient.ChatMessage.user("Reply with exactly one word: OK")), 0.0);
            out.put("ok", true);
            out.put("reply", reply.text().codePoints().limit(50)
                    .collect(StringBuilder::new, StringBuilder::appendCodePoint,
                            StringBuilder::append).toString());
        } catch (Exception e) {
            failed(out, e);
        }
        return out;
    }

    /** embedding 试算一条；ok 时带向量维度。 */
    private ObjectNode testEmbed(String baseUrl, String apiKey, String model) {
        ObjectNode out = mapper.createObjectNode();
        try {
            var v = new EmbedClient(baseUrl, apiKey, model).embed(List.of("connectivity test"));
            if (v.isEmpty()) {
                out.put("ok", false).put("error", "Empty response");
            } else {
                out.put("ok", true).put("dim", v.get(0).length);
            }
        } catch (Exception e) {
            failed(out, e);
        }
        return out;
    }

    /** OCR 只问一声 health（10 秒超时）；ok 时带服务报的 version。 */
    private ObjectNode testOcr(String baseUrl) {
        ObjectNode out = mapper.createObjectNode();
        try {
            HttpResponse<String> resp = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder().uri(URI.create(baseUrl + "/health"))
                            .timeout(Duration.ofSeconds(10)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() / 100 != 2) {
                out.put("ok", false).put("error", "the OCR service answered " + resp.statusCode());
            } else {
                out.put("ok", true);
                out.set("version", mapper.readTree(resp.body()).path("version"));
            }
        } catch (Exception e) {
            out.put("ok", false).put("error", "the OCR service is unreachable");
        }
        return out;
    }

    private static void failed(ObjectNode out, Exception e) {
        // 异常没话时（比如空指针）报异常类型——不让界面出现一行「null」
        String reason = e.getMessage();
        out.put("ok", false).put("error",
                reason == null || reason.isBlank() ? e.getClass().getSimpleName() : reason);
    }
}
