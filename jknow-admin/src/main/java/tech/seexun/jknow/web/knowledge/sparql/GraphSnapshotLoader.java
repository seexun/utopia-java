package tech.seexun.jknow.web.knowledge.sparql;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import tech.seexun.jknow.store.ExportStore.ExportClass;
import tech.seexun.jknow.store.ExportStore.ExportEntity;
import tech.seexun.jknow.store.ExportStore.ExportRelation;
import tech.seexun.jknow.store.ExportStore;
import tech.seexun.jknow.store.GraphSnapshotStore;
import tech.seexun.jknow.store.GraphSnapshotStore.Edge;
import tech.seexun.jknow.web.knowledge.export.Names;
import tech.seexun.jknow.web.knowledge.export.RdfEmitter;

/**
 * 把一个库装进 RDF 快照的<b>默认图</b>那一段：词表 → 实体 → 身份声明 → 现行断言事实。
 * SPARQL 端点（{@link SparqlService}）与 SHACL 校验共用这一份装载——查询看到的图和校验
 * 对着的那张图是同一张。顺序同导出（{@code ExportController.emitAll}），「现在」取数据库时钟
 * （{@link GraphSnapshotStore#now}）。
 *
 * <p>每一段的分页游标是自己的：事实那一段从头来，不接实体那一段的游标。
 */
public final class GraphSnapshotLoader {

    private GraphSnapshotLoader() {
    }

    /** 默认图前半段装完时留下的三样：IRI 怎么铸、词表、「现在」。事实那一段与命名图要用。 */
    public record Head(Names names, RdfEmitter.Vocabulary vocab, OffsetDateTime now) {
    }

    /**
     * 词表、实体、身份声明写进 {@code sink}。{@code names} 是调用方按库的命名空间铸好的
     * （{@code KbNames}），带着导入实体的外部 IRI。
     */
    public static Head emitHead(Connection conn, UUID kbId, Names names, RdfEmitter sink)
            throws SQLException {
        List<ExportClass> classes = ExportStore.classes(conn, kbId);
        List<ExportRelation> relations = ExportStore.relations(conn, kbId);
        RdfEmitter.Vocabulary vocab = RdfEmitter.vocabulary(names, classes, relations);
        for (ExportClass c : classes) {
            sink.emitClass(vocab, c);
        }
        for (ExportRelation r : relations) {
            sink.emitRelation(vocab, r);
        }
        UUID after = null;
        List<ExportEntity> entities;
        while (!(entities = ExportStore.entitiesPage(conn, kbId, after)).isEmpty()) {
            after = entities.get(entities.size() - 1).id();
            for (ExportEntity e : entities) {
                sink.emitEntity(names, vocab, e);
            }
        }
        // 身份声明（别名、未撤销的合并）与导出同一份 owl:sameAs；别名上不复制事实
        RdfEmitter.emitIdentities(sink, conn, kbId, names);
        return new Head(names, vocab, GraphSnapshotStore.now(conn));
    }

    /**
     * 现行断言事实，一页一页写进 {@code sink}；写进去的每一条再告诉 {@code onFact}
     * （传 null 不告诉）——SPARQL 快照用它把同一条事实分进来源图 / 导入图。
     */
    public static void emitFacts(Connection conn, UUID kbId, RdfEmitter sink, Head head,
                                 Consumer<Edge> onFact) throws SQLException {
        UUID after = null;
        List<Edge> page;
        while (!(page = GraphSnapshotStore.factsPage(conn, kbId, after)).isEmpty()) {
            after = page.get(page.size() - 1).id();
            for (Edge e : page) {
                if (sink.emitCurrentTriple(head.names(), head.vocab(), e, head.now())
                        && onFact != null) {
                    onFact.accept(e);
                }
            }
        }
    }
}
