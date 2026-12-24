package tech.seexun.jknow.store.mapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * 数据导入记录（data_imports）：一次导入一条。两类共用——RDF（本体与实例数据两部分）、
 * 表格（一张表按映射落成实体与事实），{@code kind} 分。排任务时建行（queued），任务里
 * 推进度、写结果；预览不落行。
 */
public interface DataImportsMapper {

    /**
     * 一条记录（imported_by_name 删号后为 null；name_lang 没选时为 null；mapping 只有表格导入有；
     * shapeCount 是那次导入的文件里带的 SHACL 形状数）。
     */
    record ImportRow(UUID id, String sha256, String filename, String format, long byteSize,
                     String status, int progressDone, int progressTotal, String error,
                     JsonNode summary, UUID importedBy, String importedByName,
                     OffsetDateTime importedAt, String nameLang, String kind, JsonNode mapping,
                     int shapeCount) {
    }

    /** 排任务时建行：原文已按内容寻址存进 blob，这里记指纹。{@code nameLang} / {@code mapping} 可空。 */
    int insertQueued(@Param("id") UUID id, @Param("kbId") UUID kbId,
                     @Param("sha256") String sha256, @Param("filename") String filename,
                     @Param("format") String format, @Param("byteSize") long byteSize,
                     @Param("actor") UUID actor, @Param("kind") String kind,
                     @Param("nameLang") String nameLang,
                     @Param("mapping") JsonNode mapping);

    /** 单条（任务取原文指纹与文件名、界面轮询进度）。库外的 id 查不到。 */
    ImportRow selectById(@Param("kbId") UUID kbId, @Param("id") UUID id);

    /** 一个库的导入历史（近 50 条；数据库来源的锚点不在其中）。 */
    List<ImportRow> selectByKb(@Param("kbId") UUID kbId);

    // ---- 数据库来源的常驻锚点（V0127）----

    /**
     * 建数据库来源时建它的锚点：此后这个来源写下的实体与事实都盖这条记录的 id。
     * 没有原文——指纹取来源 id 的摘要，大小 0；filename 跟着来源名。
     */
    int insertAnchor(@Param("id") UUID id, @Param("kbId") UUID kbId,
                     @Param("sourceId") UUID sourceId, @Param("sha256") String sha256,
                     @Param("filename") String filename, @Param("actor") UUID actor,
                     @Param("mapping") JsonNode mapping);

    /** 某个来源的锚点 id；没有（不是数据库来源）为 null。 */
    UUID selectAnchorIdBySource(@Param("sourceId") UUID sourceId);

    /** 改来源的名字 / 映射 / 建它的人时锚点跟着改；传 null 的项不动。 */
    int updateAnchor(@Param("sourceId") UUID sourceId, @Param("filename") String filename,
                     @Param("mapping") JsonNode mapping, @Param("actor") UUID actor);

    /** 任务开跑。只认 queued（重放一个已完成的记录不是这里的事）。 */
    int markRunning(@Param("kbId") UUID kbId, @Param("id") UUID id);

    /** 落库过程中按批推进度。 */
    int updateProgress(@Param("kbId") UUID kbId, @Param("id") UUID id,
                       @Param("done") int done, @Param("total") int total);

    /** 跑完：摘要里是各类计数。 */
    int finish(@Param("kbId") UUID kbId, @Param("id") UUID id,
               @Param("summary") JsonNode summary);

    /** 跑挂：错误原文截短后留着，界面照实显示。 */
    int fail(@Param("kbId") UUID kbId, @Param("id") UUID id,
             @Param("error") String error);

    /** 图谱重建清掉了导进来的数据：落完的记录改记 cleared（记录与原文留着，可重新导入）。
     *  文件里的 SHACL 形状随数据一起清：形状文档跟记录走，记录清了形状不再生效。 */
    int markCleared(@Param("kbId") UUID kbId);

    /** RDF 导入落完时记下文件里带了多少个 SHACL 形状（0 = 不是形状文档）。 */
    int setShapeCount(@Param("kbId") UUID kbId, @Param("id") UUID id,
                      @Param("count") int count);
}
