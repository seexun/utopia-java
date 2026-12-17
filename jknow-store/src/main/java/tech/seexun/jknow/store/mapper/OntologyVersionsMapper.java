package tech.seexun.jknow.store.mapper;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * 本体版本（ontology_versions，V0124）：一次发布一条。那一版的 Turtle 在内容寻址的文件库里，
 * 这里只记元数据（指纹、序号、说明、规模）。
 */
public interface OntologyVersionsMapper {

    /** 一条版本（created_by_name 删号后为 null）。 */
    record VersionRow(UUID id, UUID kbId, int seq, String note, String sha256, UUID createdBy,
                      String createdByName, OffsetDateTime createdAt, JsonNode counts) {
    }

    int insert(@Param("id") UUID id, @Param("kbId") UUID kbId, @Param("seq") int seq,
               @Param("note") String note, @Param("sha256") String sha256,
               @Param("actor") UUID actor,
               @Param("counts") JsonNode counts);

    /** 这个库最大的序号；一个版本都没有为 null。 */
    Integer selectMaxSeq(@Param("kbId") UUID kbId);

    /** 一个库的全部版本，新的在前。 */
    List<VersionRow> selectByKb(@Param("kbId") UUID kbId);

    /** 库外的 id 查不到。 */
    VersionRow selectById(@Param("kbId") UUID kbId, @Param("id") UUID id);
}
