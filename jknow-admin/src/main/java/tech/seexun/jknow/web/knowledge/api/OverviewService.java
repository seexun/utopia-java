package tech.seexun.jknow.web.knowledge.api;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tech.seexun.jknow.store.ReviewService;
import tech.seexun.jknow.store.entity.UserRow;
import tech.seexun.jknow.store.mapper.OverviewMapper;
import tech.seexun.jknow.store.mapper.OverviewMapper.DayRow;
import tech.seexun.jknow.store.mapper.OverviewMapper.KbLineRow;
import tech.seexun.jknow.web.knowledge.rbac.VisibleKbs;

/**
 * 首页总览：这个用户能看到的所有库，合成一份——规模、近 30 天新增、加工与治理的账、各库一行。
 * 只读、不缓存（与其它读面同一个理由：数字跟着库走，陈旧的总览比慢一点的总览更坏）。
 *
 * <p>合计是把各库行加出来的，不是另起一条 SQL 数的：合计恒等于各库之和。
 * 逐日序列缺的日子补 0（曲线要等距），日界按 UTC，与审核页的 14 天柱一致。
 * 逐日数的是「那天创建、现在还在」的对象，所以 {@code base + Σdaily} 就是合计里的大数
 * （关系差一个派生矛盾的幽灵边数——它们不按时间分布，不进曲线）。
 */
@Service
public class OverviewService {

    private static final int DAYS = 30;

    private final VisibleKbs visible;
    private final OverviewMapper overview;

    public OverviewService(VisibleKbs visible, OverviewMapper overview) {
        this.visible = visible;
        this.overview = overview;
    }

    public record Overview(Totals totals, @JsonProperty("last_30d") Window last30, Base base,
                           List<Day> daily, List<KbLine> perKb) {
    }

    /**
     * 合计。ready 是文档里既不在加工、也没失败的那部分；待处理五档与审核页同一套口径，
     * pending = 九档之和里的「待确认事实」，其余四档各自单列（others = 未证实 + 低置信 +
     * 本体缺陷 + 对齐 + 勘误）。
     */
    public record Totals(long kbs, long documents, long ready, long processing, long failed,
                         long sources, long entities, long facts,
                         long pending, long duplicates, long conflicts, long violations, long others,
                         @JsonProperty("decided_30d") long decided30d,
                         @JsonProperty("decided_30d_automatic") long decided30dAutomatic) {

        static final Totals EMPTY = new Totals(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    /** 近 30 天新增（现存对象的逐日之和）。 */
    public record Window(long documents, long entities, long facts) {
    }

    /** 30 天窗口之前的存量：累计曲线的起点，口径与逐日相同。 */
    public record Base(long documents, long entities, long facts) {
    }

    /** 一天的数（含补 0 的天）：那天创建、现在还在的对象。 */
    public record Day(LocalDate day, long documents, long entities, long facts) {
    }

    /** 各库一览的一行。pending 与合计里的待处理同口径（九档之和）。 */
    public record KbLine(UUID id, String name, long documents, long entities, long facts,
                         long pending, long failed, OffsetDateTime updatedAt) {
    }

    public Overview of(UserRow user) {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        List<UUID> ids = visible.of(user).ids();
        if (ids.isEmpty()) {
            return new Overview(Totals.EMPTY, new Window(0, 0, 0), new Base(0, 0, 0), emptyDays(today),
                    List.of());
        }
        List<KbLineRow> lines = overview.selectKbLines(ids, ReviewService.LOW_CONFIDENCE_BELOW);
        OverviewMapper.ExtrasRow extras = overview.selectExtras(ids);
        OffsetDateTime since = today.minusDays(DAYS - 1).atStartOfDay(ZoneOffset.UTC).toOffsetDateTime();
        OverviewMapper.BaseRow base = overview.selectBase(ids, since);

        Map<LocalDate, Day> byDay = new HashMap<>();
        for (Day d : emptyDays(today)) {
            byDay.put(d.day(), d);
        }
        for (DayRow r : overview.selectDaily(ids, since)) {
            Day d = byDay.get(r.day());
            if (d == null) {
                continue;
            }
            // 同一天同一指标可能来两行（关系：断言的边与派生的边各一行），是相加不是覆盖
            byDay.put(r.day(), switch (r.metric()) {
                case "documents" -> new Day(d.day(), d.documents() + r.count(), d.entities(), d.facts());
                case "entities" -> new Day(d.day(), d.documents(), d.entities() + r.count(), d.facts());
                default -> new Day(d.day(), d.documents(), d.entities(), d.facts() + r.count());
            });
        }
        List<Day> daily = new ArrayList<>(byDay.values());
        daily.sort(Comparator.comparing(Day::day));

        List<KbLine> perKb = new ArrayList<>();
        for (KbLineRow l : lines) {
            perKb.add(new KbLine(l.id(), l.name(), l.documents(), l.entities(), l.facts(),
                    waiting(l), l.failed(), l.updatedAt()));
        }
        perKb.sort(Comparator.comparingLong(KbLine::documents).reversed()
                .thenComparing(KbLine::name));

        return new Overview(totals(lines, extras), window(daily),
                new Base(base.documents(), base.entities(), base.facts()), List.copyOf(daily), perKb);
    }

    /** 合计 = 各库行之和；ready、others、kbs 三个是派生的。 */
    static Totals totals(List<KbLineRow> lines, OverviewMapper.ExtrasRow extras) {
        long documents = 0;
        long processing = 0;
        long failed = 0;
        long entities = 0;
        long facts = 0;
        long pending = 0;
        long duplicates = 0;
        long conflicts = 0;
        long violations = 0;
        long others = 0;
        for (KbLineRow l : lines) {
            documents += l.documents();
            processing += l.processing();
            failed += l.failed();
            entities += l.entities();
            facts += l.facts();
            pending += l.pending();
            duplicates += l.duplicates();
            conflicts += l.conflicts();
            violations += l.violations();
            others += l.unconfirmed() + l.lowconf() + l.defects() + l.alignment() + l.errata();
        }
        return new Totals(lines.size(), documents, documents - processing - failed, processing,
                failed, extras.sources(), entities, facts, pending, duplicates, conflicts,
                violations, others, extras.decidedTotal(), extras.decidedAutomatic());
    }

    static Window window(List<Day> daily) {
        long documents = 0;
        long entities = 0;
        long facts = 0;
        for (Day d : daily) {
            documents += d.documents();
            entities += d.entities();
            facts += d.facts();
        }
        return new Window(documents, entities, facts);
    }

    /** 九档待处理之和（审核页「待我处理」的口径）。 */
    static long waiting(KbLineRow l) {
        return l.pending() + l.duplicates() + l.conflicts() + l.unconfirmed() + l.lowconf()
                + l.violations() + l.defects() + l.alignment() + l.errata();
    }

    /** 近 DAYS 天，每天一行、全是 0；最老的一天在前。 */
    private static List<Day> emptyDays(LocalDate today) {
        List<Day> out = new ArrayList<>(DAYS);
        for (int back = DAYS - 1; back >= 0; back--) {
            out.add(new Day(today.minusDays(back), 0, 0, 0));
        }
        return out;
    }
}
