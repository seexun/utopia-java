package tech.seexun.jknow.store.mapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * RDF 导入记录（rdf_imports）：一次导入一条——本体与实例数据两部分共用。排任务时建行
 * （queued），任务里推进度、写结果；预览不落行。
 */
public interface RdfImportsMapper {

    /** 一条记录（imported_by_name 删号后为 null；name_lang 没选时为 null）。 */
    record ImportRow(UUID id, String sha256, String filename, String format, long byteSize,
                     String status, int progressDone, int progressTotal, String error,
                     JsonNode summary, UUID importedBy, String importedByName,
                     OffsetDateTime importedAt, String nameLang) {
    }

    /** 排任务时建行：原文已按内容寻址存进 blob，这里记指纹。{@code nameLang} 见 V0119，可空。 */
    int insertQueued(@Param("id") UUID id, @Param("kbId") UUID kbId,
                     @Param("sha256") String sha256, @Param("filename") String filename,
                     @Param("format") String format, @Param("byteSize") long byteSize,
                     @Param("actor") UUID actor, @Param("nameLang") String nameLang);

    /** 单条（任务取原文指纹与文件名、界面轮询进度）。库外的 id 查不到。 */
    ImportRow selectById(@Param("kbId") UUID kbId, @Param("id") UUID id);

    /** 一个库的导入历史（近 50 条）。 */
    List<ImportRow> selectByKb(@Param("kbId") UUID kbId);

    /** 任务开跑。只认 queued（重放一个已完成的记录不是这里的事）。 */
    int markRunning(@Param("kbId") UUID kbId, @Param("id") UUID id);

    /** 落库过程中按批推进度。 */
    int updateProgress(@Param("kbId") UUID kbId, @Param("id") UUID id,
                       @Param("done") int done, @Param("total") int total);

    /** 跑完：摘要里是两部分的计数。 */
    int finish(@Param("kbId") UUID kbId, @Param("id") UUID id,
               @Param("summary") JsonNode summary);

    /** 跑挂：错误原文截短后留着，界面照实显示。 */
    int fail(@Param("kbId") UUID kbId, @Param("id") UUID id,
             @Param("error") String error);

    /** 图谱重建清掉了导进来的数据：落完的记录改记 cleared（记录与原文留着，可重新导入）。 */
    int markCleared(@Param("kbId") UUID kbId);
}
