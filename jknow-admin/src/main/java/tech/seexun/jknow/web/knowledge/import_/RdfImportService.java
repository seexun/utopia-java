package tech.seexun.jknow.web.knowledge.import_;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tech.seexun.jknow.store.ReasoningService;
import tech.seexun.jknow.store.ReasoningService.ViolationKey;
import tech.seexun.jknow.store.ResolutionService;
import tech.seexun.jknow.store.mapper.DataImportsMapper.ImportRow;
import tech.seexun.jknow.web.knowledge.import_.ImportPlanner.Planned;
import tech.seexun.jknow.web.knowledge.import_.InstanceProjector.Projection;

/**
 * 一次 RDF 导入的<b>内容</b>：解析、算计划、落本体、落实例数据。记录、任务、进度、收尾
 * 这些两类导入一样的事在 {@link ImportRunner}。
 *
 * <p>一个 RDF 文件可以同时带本体与实例数据两层（系统自己的导出就是）。入口只有一个：
 * 选一次文件、看一次预览（两块）、点一次导入。落库在后台任务里跑（{@link #JOB_KIND}），
 * 记录带状态与进度；预览与落库走同一个计划——预览说不准的只有「事实新增还是已存在」，
 * 那要跑了落库闸门才知道。
 *
 * <p><b>幂等</b>：任务被重排（进程中途退出后的孤儿回收）会再跑一遍——本体部分重导入是
 * 原地更新，实体按 IRI 认出已有的，事实经闸门去重。
 */
@Service
public class RdfImportService {

    private static final Logger log = LoggerFactory.getLogger(RdfImportService.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    public static final String JOB_KIND = "import_rdf";

    /** 进度每落这么多条写一次库（每条都写是白费提交）。 */
    private static final int PROGRESS_EVERY = 500;

    private final ImportRunner runner;
    private final ImportPlanner vocabulary;
    private final EntityImportPlanner entities;
    private final ReasoningService reasoning;
    private final ResolutionService resolution;
    private final JdbcTemplate jdbc;
    /**
     * 检出基线用的那一条事务：多查询读同一个快照（baseline_tx 对等，审查 M-2）。
     * <b>不能标只读</b>：检出会顺带把公理编译成规则（rules 表 ON CONFLICT 幂等插入），
     * 只读事务里那条 INSERT 会被库拒掉——带逆属性、函数性的词表一导就失败。
     */
    private final TransactionTemplate baselineTx;

    public RdfImportService(ImportRunner runner, ImportPlanner vocabulary,
                            EntityImportPlanner entities, ReasoningService reasoning,
                            ResolutionService resolution, JdbcTemplate jdbc,
                            PlatformTransactionManager txManager) {
        this.runner = runner;
        this.vocabulary = vocabulary;
        this.entities = entities;
        this.reasoning = reasoning;
        this.resolution = resolution;
        this.jdbc = jdbc;
        this.baselineTx = new TransactionTemplate(txManager);
    }

    /** 一个文件两部分的计划；没有那一层就是 null。{@code nameLang}：名字用哪种语言，没选为 null。 */
    public record FilePlan(String filename, ImportPlanner.Planned vocabularyPart,
                          EntityImportPlanner.Plan entityPart, String nameLang) {

        public boolean hasVocabulary() {
            return vocabularyPart != null && (!vocabularyPart.plan().classes().isEmpty()
                    || !vocabularyPart.plan().relations().isEmpty()
                    || !vocabularyPart.plan().attributes().isEmpty());
        }

        public boolean hasEntities() {
            return entityPart != null;
        }

        /** 文件里带的 SHACL 形状数：带形状的文件就是这个库的形状文档（{@link #work}）。 */
        public int shapes() {
            return vocabularyPart.proj().shapes();
        }

        public ObjectNode toJson() {
            ObjectNode n = JSON.createObjectNode();
            n.put("filename", filename);
            n.put("format", vocabularyPart.plan().format());
            n.put("triples", vocabularyPart.plan().triples());
            // 带图名的文件（TriG / N-Quads）：命名图里的三元组并进默认图导，这里只报有几个
            if (vocabularyPart.proj().namedGraphs() > 0) {
                n.put("named_graphs", vocabularyPart.proj().namedGraphs());
            }
            if (shapes() > 0) {
                n.put("shapes", shapes());
            }
            if (hasVocabulary()) {
                n.set("ontology", vocabularyPart.plan().toJson(JSON));
            }
            if (entityPart != null) {
                n.set("entities", entityPart.toJson());
            }
            return n;
        }
    }

    /**
     * 解析文件、算出两部分的计划。不写任何东西。实例部分对着「本体落库之后」算：同一文件里
     * 声明的类和属性当作已经在（{@link ImportPlanner#plannedVocabulary}）。
     */
    public FilePlan plan(UUID kbId, String filename, byte[] bytes) {
        return plan(kbId, filename, bytes, null);
    }

    /** 同上，{@code nameLang} 指定实体的主名字用哪种语言（可空：取文件里第一个标签）。 */
    public FilePlan plan(UUID kbId, String filename, byte[] bytes, String nameLang) {
        // 两半各解析一遍：词表那一半沿用本体导入的投影，实例那一半只要三元组本身
        ImportPlanner.Planned voc = vocabulary.plan(kbId, filename, bytes);
        Projection proj = InstanceProjector.project(bytes, voc.format());
        EntityImportPlanner.Plan ent = null;
        if (!proj.instances().isEmpty()) {
            ent = entities.plan(kbId, proj,
                    hasVocabulary(voc) ? vocabulary.plannedVocabulary(kbId, voc) : null, nameLang);
        }
        return new FilePlan(filename, voc, ent, normalizedLang(nameLang));
    }

    /** 选定的语言原样记下（去空白、小写）；空串等于没选。 */
    private static String normalizedLang(String nameLang) {
        if (nameLang == null || nameLang.isBlank()) {
            return null;
        }
        return nameLang.strip().toLowerCase(java.util.Locale.ROOT);
    }

    private static boolean hasVocabulary(ImportPlanner.Planned voc) {
        return !voc.plan().classes().isEmpty() || !voc.plan().relations().isEmpty()
                || !voc.plan().attributes().isEmpty();
    }

    /**
     * 排任务。{@code planned} 是调用方为查权限已经算好的计划——不再解析一遍，大文件
     * 解析一次是按秒算的。
     */
    public ImportRunner.Queued enqueue(UUID kbId, UUID actor, FilePlan planned, byte[] bytes) {
        return runner.enqueue(kbId, actor, ImportRunner.RDF, JOB_KIND, planned.filename(),
                planned.vocabularyPart().format().wireName(), bytes, planned.nameLang(), null);
    }

    /**
     * 同步跑完一次导入，不排任务。建库时装本体包走这里：库建出来本体就该是齐的，
     * 不能等任务队列。失败原样上抛（记录已标 failed）。
     */
    public UUID importNow(UUID kbId, UUID actor, String filename, byte[] bytes) {
        FilePlan planned = plan(kbId, filename, bytes);
        UUID id = runner.store(kbId, actor, ImportRunner.RDF, filename,
                planned.vocabularyPart().format().wireName(), bytes, planned.nameLang(), null);
        run(id);
        return id;
    }

    /** 重新导入的原料：那条记录的文件名、原文，以及当时选定的名字语言。 */
    public record Source(String filename, byte[] bytes, String nameLang) {
    }

    public Source source(UUID kbId, UUID importId) {
        ImportRunner.Source s = runner.source(kbId, importId);
        return new Source(s.filename(), s.bytes(), s.nameLang());
    }

    /** 跑一次导入（任务里调；测试也直接调）。落库那一段是 {@link #work}。 */
    public void run(UUID importId) {
        runner.run(importId, this::work);
    }

    /**
     * 落库那一段：先落本体、再落实例数据，回报两部分的计数。文件里带 SHACL 形状的记在这次导入上
     * （约束校验按记录取原文）；只带形状（或只带本体与形状）的文件没走实例那一段，导入收尾
     * （推导、公理检查、约束校验）在这里补上。
     */
    private ObjectNode work(UUID kbId, UUID importId, ImportRow row, byte[] bytes) {
        FilePlan planned = plan(kbId, row.filename(), bytes, row.nameLang());
        ObjectNode summary = JSON.createObjectNode();
        if (planned.hasVocabulary()) {
            summary = applyVocabulary(kbId, row.importedBy(), planned, bytes);
        }
        if (planned.hasEntities()) {
            summary.set("entities", importEntities(kbId, importId, row.importedBy(), bytes, planned,
                    summary));
        }
        if (planned.shapes() > 0) {
            runner.setShapeCount(kbId, importId, planned.shapes());
            summary.put("shapes", planned.shapes());
            if (!planned.hasEntities()) {
                putShacl(summary, runner.afterData(kbId));
            }
        }
        return summary;
    }

    /** 约束校验的账放进摘要；库里没有形状（没跑）不放。 */
    private static void putShacl(ObjectNode summary, ObjectNode outcome) {
        if (outcome != null) {
            summary.set("shacl", outcome);
        }
    }

    /**
     * 本体部分落库。导入会改判据（公理链、domain/range、父边）：先把旧本体下会检出的违规
     * 记下来（0062），落库后按新本体对账——在旧判据下检出过的陈行以 criterion_changed
     * 收场，不是整批抹掉。落库是多笔提交：中途失败时一部分判据已经落了，照样对账
     * （对账自身失败只记告警，原错误照抛，不吞）。
     */
    private ObjectNode applyVocabulary(UUID kbId, UUID actor, FilePlan planned, byte[] bytes) {
        Set<ViolationKey> wasDetected = baselineTx.execute(status -> reasoning.detectionKeys(kbId));
        try {
            ObjectNode summary = vocabulary.applyVocabulary(kbId, actor, planned.vocabularyPart(),
                    bytes);
            reasoning.reconcileOntology(kbId, wasDetected);
            return summary;
        } catch (RuntimeException e) {
            try {
                reasoning.reconcileOntology(kbId, wasDetected);
            } catch (RuntimeException re) {
                log.warn("kb={} RDF 导入失败后的违规对账也没跑成: {}", kbId, re.toString());
            }
            throw e;
        }
    }

    /** {@code summary} 是这次导入的摘要：约束校验的账记在它的顶层——说的是整个库，不是实例这一半。 */
    private ObjectNode importEntities(UUID kbId, UUID importId, UUID actor, byte[] bytes,
                                      FilePlan planned, ObjectNode summary) {
        // 本体已落：实例计划对着库里的现状重算一遍（文件里新建的类、属性这时都有了 id）
        Projection proj = InstanceProjector.project(bytes, planned.vocabularyPart().format());
        EntityImportPlanner.Plan plan = entities.plan(kbId, proj, null, planned.nameLang());
        int total = (int) Math.min(Integer.MAX_VALUE,
                (long) plan.opCount());
        runner.updateProgress(kbId, importId, 0, total);
        EntityImportPlanner.Outcome out = entities.apply(kbId, importId, plan,
                done -> {
                    if (done % PROGRESS_EVERY == 0 || done == total) {
                        runner.updateProgress(kbId, importId, done, total);
                    }
                });
        // owl:sameAs 撞上库里几个不同的实体：数据落完再合并——合并要搬事实，得等事实都落到位。
        // 走与人工合并同一条路（记进合并台账，审核页可以撤销），留下的是库里最早创建的那个
        for (EntityImportPlanner.MergeOp m : plan.merges()) {
            resolution.mergeEntities(kbId, m.merged().id(), m.survivor().id(), actor,
                    "owl:sameAs：" + planned.filename());
        }
        ObjectNode json = out.toJson();
        json.put("merged_pairs", plan.merges().size());
        // 落完实例数据才有东西可推导、可检查；只落本体的导入不发这后面的事
        putShacl(summary, runner.afterData(kbId));
        return json;
    }

    public ImportRow get(UUID kbId, UUID importId) {
        return runner.get(kbId, importId);
    }

    public List<ImportRow> history(UUID kbId) {
        return runner.history(kbId);
    }

    /** 一条记录的接口形状（历史、进度共用）。 */
    public ObjectNode toJson(ImportRow row) {
        return runner.toJson(row);
    }
}
