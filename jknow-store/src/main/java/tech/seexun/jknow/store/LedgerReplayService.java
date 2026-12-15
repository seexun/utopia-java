package tech.seexun.jknow.store;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.store.mapper.FactsWriteMapper;
import tech.seexun.jknow.store.temporal.Validity;
import tech.seexun.jknow.store.temporal.WorldTime;

/**
 * 账本回放：把导出里带账本字段的事实原样写回（导入系统自己的导出时用）。
 *
 * <p><b>不走 {@link GraphWriteService} 的落库闸门</b>，这是有意的：闸门是「新观察到来」的
 * 语义——并区间、闭合旧行、按到达顺序排时间线；拿来重放一段已经结好的账，结果会随文件里
 * 的行序而变。回放的行区间、记录时间、撤销时间都是给定的，照写；它们也不参与时间线对账
 * （{@code TemporalService.reconcileFacts}）。落完照常跑公理检查，与库里别的行互不相容的
 * 那些由审核接住——宁可摆到人面前，不替人合。
 *
 * <p><b>重导不重复</b>，三道判重，先到先用：
 * <ol>
 *   <li>这一行的 id 就是库里的某一行（本库铸的事实 IRI 反解出来的 id，行还在）→ 已存在；</li>
 *   <li>现行语句：库里已有同主谓宾的现行行 → 已存在（这条断言账上已经有了）；</li>
 *   <li>已撤销的语句：库里有同主谓宾、同记录时间的行 → 已存在。</li>
 * </ol>
 * 行不在时沿用原 id 写回（同库恢复保得住订正链的指向）；别的库的 IRI 反解不出本库的 id，
 * 一律新铸。
 */
@Service
public class LedgerReplayService {

    /** 待回放的一行：账本里的一行 facts（不含 id 的分配）。{@code id} 是本库铸的事实时反解出的 id。 */
    public record Row(UUID id, UUID subjectId, UUID predicateId, UUID objectId, JsonNode objectValue,
                      Validity validity, OffsetDateTime recordedAt, OffsetDateTime invalidatedAt,
                      float confidence, boolean implied, List<Qualifier> qualifiers) {
    }

    /** 边上的一条属性。值与实体恰好一个。 */
    public record Qualifier(UUID qualifierTypeId, UUID entityId, JsonNode value) {
    }

    /** 一行的回放结果：落在哪一行、是不是这次新写的。 */
    public record Written(UUID id, boolean created) {
    }

    private final JdbcTemplate jdbc;
    private final FactsWriteMapper facts;
    private final TransactionTemplate tx;

    public LedgerReplayService(javax.sql.DataSource dataSource, FactsWriteMapper facts,
                               PlatformTransactionManager txManager) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.facts = facts;
        this.tx = new TransactionTemplate(txManager);
        // 加入调用方的事务：回放是导入里的一批，与那一批里新建的实体同一笔提交
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
    }

    /** 回放一批。调用方开着事务就加进去，没开就自己开一个。 */
    public List<Written> replay(UUID kbId, UUID importId, List<Row> rows) {
        return tx.execute(status -> replayInTx(kbId, importId, rows));
    }

    private List<Written> replayInTx(UUID kbId, UUID importId, List<Row> rows) {
        Set<UUID> present = presentIds(rows);
        List<Written> out = new ArrayList<>(rows.size());
        for (Row r : rows) {
            if (r.id() != null && present.contains(r.id())) {
                out.add(new Written(r.id(), false));
                continue;
            }
            UUID existing = r.invalidatedAt() == null ? liveSame(kbId, r) : sameRecorded(kbId, r);
            if (existing != null) {
                out.add(new Written(existing, false));
                continue;
            }
            UUID id = r.id() != null ? r.id() : Uuids.nowV7();
            insert(kbId, importId, id, r);
            for (Qualifier q : r.qualifiers()) {
                jdbc.update("""
                        INSERT INTO fact_qualifiers (fact_id, qualifier_type_id, value, entity_id)
                        VALUES (?, ?, ?::jsonb, ?)
                        """, id, q.qualifierTypeId(), q.value() == null ? null : q.value().toString(),
                        q.entityId());
            }
            out.add(new Written(id, true));
        }
        return out;
    }

    /**
     * 给这次新写的行接订正链：每个元素是 [本行, 被订正的那一行]。调用方只传这次新写的——
     * 已存在的行不动，它的链在库里。
     */
    public void linkSupersedes(List<UUID[]> links) {
        if (links.isEmpty()) {
            return;
        }
        List<Object[]> args = new ArrayList<>(links.size());
        for (UUID[] link : links) {
            args.add(new Object[]{link[1], link[0]});
        }
        tx.executeWithoutResult(status ->
                jdbc.batchUpdate("UPDATE facts SET supersedes = ? WHERE id = ?", args));
    }

    /** 这一批里带着本库 id 的行，哪些还在库里。 */
    private Set<UUID> presentIds(List<Row> rows) {
        Set<UUID> wanted = new HashSet<>();
        for (Row r : rows) {
            if (r.id() != null) {
                wanted.add(r.id());
            }
        }
        Set<UUID> out = new HashSet<>();
        if (wanted.isEmpty()) {
            return out;
        }
        jdbc.query(con -> {
            java.sql.PreparedStatement ps = con.prepareStatement(
                    "SELECT id FROM facts WHERE id = ANY(?::uuid[])");
            ps.setArray(1, con.createArrayOf("uuid", wanted.toArray(new UUID[0])));
            return ps;
        }, (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                out.add(rs.getObject("id", UUID.class)));
        return out;
    }

    /** 库里已有的同主谓宾现行行（与闸门的同断言查询同一条）。 */
    private UUID liveSame(UUID kbId, Row r) {
        List<FactsWriteMapper.FactSpanRow> same = r.objectId() != null
                ? facts.selectSameEntity(kbId, r.subjectId(), r.predicateId(), r.objectId())
                : facts.selectSameValue(kbId, r.subjectId(), r.predicateId(), r.objectValue());
        return same.isEmpty() ? null : same.get(0).id();
    }

    /** 已撤销的语句：同主谓宾、同记录时间的那一行。 */
    private UUID sameRecorded(UUID kbId, Row r) {
        if (r.recordedAt() == null) {
            return null;
        }
        List<UUID> ids = r.objectId() != null
                ? jdbc.queryForList("""
                        SELECT id FROM facts
                         WHERE kb_id = ? AND subject_id = ? AND predicate_id = ? AND object_id = ?
                           AND recorded_at = ?
                         LIMIT 1
                        """, UUID.class, kbId, r.subjectId(), r.predicateId(), r.objectId(),
                        r.recordedAt())
                : jdbc.queryForList("""
                        SELECT id FROM facts
                         WHERE kb_id = ? AND subject_id = ? AND predicate_id = ?
                           AND object_value = ?::jsonb AND object_id IS NULL
                           AND recorded_at = ?
                         LIMIT 1
                        """, UUID.class, kbId, r.subjectId(), r.predicateId(),
                        r.objectValue().toString(), r.recordedAt());
        return ids.isEmpty() ? null : ids.get(0);
    }

    private void insert(UUID kbId, UUID importId, UUID id, Row r) {
        Validity v = r.validity();
        // 见证锚点：导出里没有单独的两列，记录时间就是这次观察被记下的时刻；
        // 「结束了不知哪天」的终点锚与它同一刻（与闸门新写一行时同一个形状）
        OffsetDateTime recordedAt = r.recordedAt() == null ? OffsetDateTime.now() : r.recordedAt();
        boolean endedUnknown = WorldTime.ENDED_UNKNOWN.equals(v.toPrecision);
        jdbc.update("""
                INSERT INTO facts (id, kb_id, subject_id, predicate_id, object_id, object_value,
                                   valid_from, valid_from_precision, valid_to, valid_to_precision,
                                   recorded_at, invalidated_at, confidence, implied,
                                   attested_from, attested_to, import_id)
                VALUES (?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, kbId, r.subjectId(), r.predicateId(), r.objectId(),
                r.objectValue() == null ? null : r.objectValue().toString(),
                v.from, v.fromPrecision, v.to, v.toPrecision, recordedAt, r.invalidatedAt(),
                r.confidence(), r.implied(), recordedAt, endedUnknown ? recordedAt : null, importId);
    }
}
