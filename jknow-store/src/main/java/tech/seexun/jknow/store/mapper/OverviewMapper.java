package tech.seexun.jknow.store.mapper;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * 首页总览（GET /api/v1/overview）的 SQL：给定一组可见的库，按库各出一行，合计由调用方把各行
 * 加出来——合计恒等于各库之和，不会各算各的分叉。口径逐条照抄单库的查询（见 XML 内注释），
 * 首页的数字与点进去的那个页面一致。
 */
public interface OverviewMapper {

    /**
     * 一个库一行。待处理九档与审核页同一套 WHERE（只取 count，不取最老）；
     * updated_at 是 knowledge_bases 自己的那一列。
     */
    record KbLineRow(UUID id, String name, OffsetDateTime updatedAt,
                     long documents, long processing, long failed, long entities, long facts,
                     long pending, long duplicates, long conflicts, long unconfirmed, long lowconf,
                     long violations, long defects, long alignment, long errata) {
    }

    /** 近 30 天逐日的一行：metric 是 documents / entities / facts；没有记录的日子不出行。 */
    record DayRow(LocalDate day, String metric, long count) {
    }

    /** 窗口之前的存量（与逐日同一套「现在还在」的口径）：曲线的起点。 */
    record BaseRow(long documents, long entities, long facts) {
    }

    /** 不按库拆的三样：数据来源数、近 30 天的审核处理（总数、其中后台自裁的）。 */
    record ExtrasRow(long sources, long decidedTotal, long decidedAutomatic) {
    }

    /** 库集合非空才会调（空集直接返回空，调用方保证）。 */
    List<KbLineRow> selectKbLines(@Param("kbIds") List<UUID> kbIds, @Param("below") float below);

    /**
     * since（UTC 那一天的零点）起到现在的逐日计数：那天创建、现在还在的对象数。
     * 日界按 UTC——与审核页的 14 天柱同一个日界。
     */
    List<DayRow> selectDaily(@Param("kbIds") List<UUID> kbIds, @Param("since") OffsetDateTime since);

    /** since 之前的存量，口径同 {@link #selectDaily}。 */
    BaseRow selectBase(@Param("kbIds") List<UUID> kbIds, @Param("since") OffsetDateTime since);

    ExtrasRow selectExtras(@Param("kbIds") List<UUID> kbIds);
}
