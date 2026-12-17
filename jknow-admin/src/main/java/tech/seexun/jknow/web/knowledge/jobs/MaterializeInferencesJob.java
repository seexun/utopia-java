package tech.seexun.jknow.web.knowledge.jobs;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tech.seexun.jknow.web.knowledge.auth.AuditService;
import tech.seexun.jknow.store.ReasoningService;
import tech.seexun.jknow.store.ReasoningSolver.DeriveReport;
import tech.seexun.jknow.web.knowledge.shacl.ShaclService;

/**
 * 定时重推任务（main.rs:417-448 materialize_inferences 的 match 臂）。
 *
 * <p><b>先记时间再推</b>——推导抛错时也不该让这个库在下一分钟被重新扫起来，那会变成
 * 一个每分钟失败一次的循环。materialize 本来就在拿这一轮算出来的对上库里现有的，
 * 「对比」不是新机制：inserted/invalidated 有变化时才写审计——没有变化时不写，
 * 免得台账被每小时一条「什么都没变」淹掉。actor 是 nil（Rust Uuid::nil——系统任务）。
 */
@Component
public class MaterializeInferencesJob {

    private static final Logger log = LoggerFactory.getLogger(MaterializeInferencesJob.class);

    private final ReasoningService reasoning;
    private final AuditService audit;
    private final ShaclService shacl;

    public MaterializeInferencesJob(ReasoningService reasoning, AuditService audit,
                                    ShaclService shacl) {
        this.reasoning = reasoning;
        this.audit = audit;
        this.shacl = shacl;
    }

    public void handle(tech.seexun.jknow.store.entity.Job job) {
        JsonNode kbNode = job.payload().get("kb_id");
        if (kbNode == null || !kbNode.isTextual()) {
            throw new IllegalStateException("payload 缺少 kb_id");
        }
        UUID kbId = UUID.fromString(kbNode.asText());
        // 先记时间再推（main.rs:425）：失败也不留一个每分钟重扫的循环
        reasoning.markInferenceRan(kbId);
        DeriveReport report = reasoning.materialize(kbId);
        if (report.inserted() > 0 || report.invalidated() > 0) {
            String detail = "{\"scheduled\":true,\"inserted\":" + report.inserted()
                    + ",\"invalidated\":" + report.invalidated()
                    + ",\"rules\":" + report.rules() + "}";
            // actor=nil：系统任务（main.rs:437 Uuid::nil()）；审计失败不带垮任务
            audit.record(null, kbId, UUID.fromString("00000000-0000-0000-0000-000000000000"),
                    "inference.materialized", "knowledge_base", kbId, detail);
            log.info("推理物化完成 kb={} inserted={} invalidated={}", kbId, report.inserted(),
                    report.invalidated());
        }
        // 约束校验顺带跑一遍：抽取、手工写入、来源同步改的是图，不走导入收尾。库里导过形状才跑
        // （没形状一步就返回）；校验自己没跑成记在状态行里
        try {
            shacl.validate(kbId);
        } catch (RuntimeException e) {
            log.warn("kb={} 定时重推后的约束校验没跑成: {}", kbId, e.toString());
        }
    }
}
