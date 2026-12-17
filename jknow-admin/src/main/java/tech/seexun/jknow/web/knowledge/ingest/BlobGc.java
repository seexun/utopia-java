package tech.seexun.jknow.web.knowledge.ingest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tech.seexun.jknow.store.mapper.DocumentsWriteMapper;

/**
 * 文件内容回收（13：{data_dir}/files/{sha256} 只进不出——132 个文件里 103 个早已没有
 * 任何行引用）。机制照 {@link tech.seexun.jknow.web.knowledge.llm.AlertRetentionSweep}
 * 同一份：@Scheduled 每 24h 一轮、worker-enabled 门控；另在删库 / 删来源之后即时清一轮
 * （调用方在路由层，回收失败只记日志——删除本身已经成功，文件留到下一轮）。
 *
 * <p><b>引用全集是四张表</b>：documents.sha256、document_versions.sha256、
 * data_imports.sha256、ontology_versions.sha256（本体版本的 Turtle，V0124）
 * （{@link DocumentsWriteMapper#selectReferencedBlobShas}）。
 * <b>墓碑（软删）文档的行仍算引用</b>——它还能被恢复，真删 purge 落下 purged_at 才算
 * 放手；这与 purge 的独占判定（selectExclusiveBlobs）同一口径。
 *
 * <p><b>24 小时宽限</b>：无引用且最后修改早于 24h 的才删——上传是「文件先落盘、
 * 文档行后提交」，正在进行的上传在它的行落库前就是「无引用」，一刀切会把并发上传
 * 的原文收走。即时的删库 / 删来源回收走同一宽限：这两个动作释放的文件本来就早已落盘。
 */
@Component
public class BlobGc {

    private static final Logger log = LoggerFactory.getLogger(BlobGc.class);

    /** 无引用文件的宽限时长（避开进行中的上传）。 */
    public static final Duration GRACE = Duration.ofHours(24);

    /** 与告警 / 任务清扫同一节奏：每 24 小时一轮。 */
    static final long INTERVAL_MS = 24L * 60 * 60 * 1000;

    private final BlobStore blobs;
    private final DocumentsWriteMapper documents;
    private final boolean enabled;

    public BlobGc(BlobStore blobs, DocumentsWriteMapper documents,
                  @Value("${jknow.jobs.worker-enabled}") boolean enabled) {
        this.blobs = blobs;
        this.documents = documents;
        this.enabled = enabled;
    }

    /** 首轮立即，此后每 24h 一轮（fixedDelay——上一轮没跑完不叠 tick）。 */
    @Scheduled(fixedDelay = INTERVAL_MS, initialDelay = 0)
    public void tick() {
        if (!enabled) {
            return;
        }
        try {
            sweepOnce();
        } catch (Exception e) {
            log.warn("回收无引用文件失败: {}", e.getMessage());
        }
    }

    /**
     * 清一轮：三张引用表里谁都不指的、且最后修改早于 24h 的文件删掉。返回删掉的个数。
     * public：删库 / 删来源的路由即时清一轮复用同一个入口。
     */
    public int sweepOnce() throws IOException {
        Path dir = blobs.dir();
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        Set<String> referenced = new HashSet<>(documents.selectReferencedBlobShas());
        Instant cutoff = Instant.now().minus(GRACE);
        int deleted = 0;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.toList()) {
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                String sha = file.getFileName().toString();
                if (referenced.contains(sha)) {
                    continue;
                }
                if (Files.getLastModifiedTime(file).toInstant().isAfter(cutoff)) {
                    continue;
                }
                if (Files.deleteIfExists(file)) {
                    deleted++;
                }
            }
        }
        if (deleted > 0) {
            log.info("回收无引用文件 count={} grace_hours={}", deleted, GRACE.toHours());
        }
        return deleted;
    }
}
