package tech.seexun.jknow.store.entity;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 同步运行记录视图（models.rs:313-324 SyncRun，sources.rs:492-495 list_runs 投影）：
 * 渠道的可审计历史，每来源仅保留最近 50 条（finish_run 时修剪）。
 *
 * <p>实体三项与 detail（V0127）只有数据库来源写：它同步的是实体不是文档，新增 / 更新 / 失效
 * 各记各的列，逐表的明细（含连不上的关系数）放 detail；文档来源这几格是 0 与 null。
 */
public record SyncRunView(
        UUID id,
        OffsetDateTime startedAt,
        OffsetDateTime finishedAt,
        String status,
        int createdDocs,
        int updatedDocs,
        int createdEntities,
        int updatedEntities,
        int removedEntities,
        JsonNode detail,
        String error) {
}
