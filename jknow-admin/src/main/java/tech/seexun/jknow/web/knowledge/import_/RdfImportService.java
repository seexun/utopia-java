package tech.seexun.jknow.web.knowledge.import_;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.common.jobs.TerminalFailure;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.llm.EmbedClient;
import tech.seexun.jknow.store.JobsService;
import tech.seexun.jknow.store.NameVectorsService;
import tech.seexun.jknow.store.ReasoningService;
import tech.seexun.jknow.store.ReasoningService.ViolationKey;
import tech.seexun.jknow.store.SettingsService;
import tech.seexun.jknow.store.entity.LlmSettingsRow;
import tech.seexun.jknow.store.mapper.RdfImportsMapper;
import tech.seexun.jknow.store.mapper.RdfImportsMapper.ImportRow;
import tech.seexun.jknow.web.knowledge.auth.AuditService;
import tech.seexun.jknow.web.knowledge.events.AppEventBus;
import tech.seexun.jknow.web.knowledge.ingest.BlobStore;
import tech.seexun.jknow.web.knowledge.import_.ImportPlanner.Planned;
import tech.seexun.jknow.web.knowledge.import_.InstanceProjector.Projection;
import tech.seexun.jknow.web.knowledge.llm.LlmSupport;

/**
 * 一次 RDF 导入：预览 → 排任务 → 先落本体、再落实例数据 → 写回记录。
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

    /** 实例数据大是正当的；本体那边 8 MB 的上限不适用于这里。 */
    public static final int MAX_BYTES = 32 * 1024 * 1024;

    /** 进度每落这么多条写一次库（每条都写是白费提交）。 */
    private static final int PROGRESS_EVERY = 500;

    private static final int NAME_VECTOR_PENDING = 256;

    private final RdfImportsMapper imports;
    private final ImportPlanner vocabulary;
    private final EntityImportPlanner entities;
    private final BlobStore blob;
    private final JobsService jobs;
    private final ReasoningService reasoning;
    private final AppEventBus events;
    private final AuditService audit;
    private final NameVectorsService nameVectors;
    private final SettingsService settings;
    private final JdbcTemplate jdbc;
    /**
     * 检出基线用的那一条事务：多查询读同一个快照（baseline_tx 对等，审查 M-2）。
     * <b>不能标只读</b>：检出会顺带把公理编译成规则（rules 表 ON CONFLICT 幂等插入），
     * 只读事务里那条 INSERT 会被库拒掉——带逆属性、函数性的词表一导就失败。
     */
    private final TransactionTemplate baselineTx;

    public RdfImportService(RdfImportsMapper imports, ImportPlanner vocabulary,
                            EntityImportPlanner entities, BlobStore blob, JobsService jobs,
                            ReasoningService reasoning, AppEventBus events, AuditService audit,
                            NameVectorsService nameVectors, SettingsService settings,
                            JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.imports = imports;
        this.vocabulary = vocabulary;
        this.entities = entities;
        this.blob = blob;
        this.jobs = jobs;
        this.reasoning = reasoning;
        this.events = events;
        this.audit = audit;
        this.nameVectors = nameVectors;
        this.settings = settings;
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

        public ObjectNode toJson() {
            ObjectNode n = JSON.createObjectNode();
            n.put("filename", filename);
            n.put("format", vocabularyPart.plan().format());
            n.put("triples", vocabularyPart.plan().triples());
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

    /** 排上任务的回执。 */
    public record Queued(UUID importId, long jobId) {
    }

    /**
     * 原文进 blob、建记录（queued）、排任务。{@code planned} 是调用方为查权限已经算好的
     * 计划——不再解析一遍，大文件解析一次是按秒算的。
     */
    public Queued enqueue(UUID kbId, UUID actor, FilePlan planned, byte[] bytes) {
        UUID id = store(kbId, actor, planned, bytes);
        long jobId = jobs.enqueue(JOB_KIND, JSON.createObjectNode()
                .put("kb_id", kbId.toString()).put("import_id", id.toString()));
        return new Queued(id, jobId);
    }

    /**
     * 同步跑完一次导入，不排任务。建库时装本体包走这里：库建出来本体就该是齐的，
     * 不能等任务队列。失败原样上抛（记录已标 failed）。
     */
    public UUID importNow(UUID kbId, UUID actor, String filename, byte[] bytes) {
        UUID id = store(kbId, actor, plan(kbId, filename, bytes), bytes);
        run(id);
        return id;
    }

    private UUID store(UUID kbId, UUID actor, FilePlan planned, byte[] bytes) {
        String sha = ImportPlanner.sha256Hex(bytes);
        try {
            blob.put(sha, bytes);
        } catch (Exception e) {
            throw AppException.other("could not store the file", e);
        }
        UUID id = Uuids.nowV7();
        imports.insertQueued(id, kbId, sha, planned.filename(),
                planned.vocabularyPart().format().wireName(), bytes.length, actor,
                planned.nameLang());
        return id;
    }

    /** 重新导入的原料：那条记录的文件名、原文，以及当时选定的名字语言。 */
    public record Source(String filename, byte[] bytes, String nameLang) {
    }

    public Source source(UUID kbId, UUID importId) {
        ImportRow row = get(kbId, importId);
        try {
            return new Source(row.filename(), blob.get(row.sha256()), row.nameLang());
        } catch (java.io.IOException e) {
            throw AppException.invalid("file_missing",
                    "The imported file is no longer in the file store");
        }
    }

    /** 上传的第一个文件。 */
    public record Upload(String filename, byte[] bytes) {
    }

    /** read_upload：取 multipart 里的第一个文件，带上限与空文件检查。 */
    public static Upload readUpload(MultipartHttpServletRequest multipart) {
        for (Map.Entry<String, List<MultipartFile>> part : multipart.getMultiFileMap()
                .entrySet()) {
            for (MultipartFile file : part.getValue()) {
                String filename = file.getOriginalFilename();
                if (filename == null) {
                    continue;
                }
                byte[] bytes;
                try {
                    bytes = file.getBytes();
                } catch (IOException e) {
                    throw AppException.invalidDetail("upload_read_failed",
                            "Could not read the uploaded file", e.toString());
                }
                if (bytes.length > MAX_BYTES) {
                    // 自己的码：文档上传的上限是 8 MB，共用的那个码会把数字说错
                    throw AppException.invalid("rdf_file_too_large",
                            "File is too large (max " + (MAX_BYTES / (1024 * 1024)) + " MB)");
                }
                if (bytes.length == 0) {
                    throw AppException.invalid("empty_file", "The file is empty");
                }
                return new Upload(filename, bytes);
            }
        }
        throw AppException.invalid("no_files", "No file in the upload");
    }

    /**
     * 跑一次导入（任务里调；测试也直接调）。已落完的记录不再跑——任务被重排时它那一遍
     * 早提交了。失败如实写回记录再以终态失败上抛：导入是人点的，重试由人决定。
     */
    public void run(UUID importId) {
        UUID kbId;
        try {
            kbId = jdbc.queryForObject("SELECT kb_id FROM rdf_imports WHERE id = ?", UUID.class,
                    importId);
        } catch (org.springframework.dao.EmptyResultDataAccessException e) {
            throw new TerminalFailure("import record not found: " + importId, null);
        }
        ImportRow row = imports.selectById(kbId, importId);
        if ("done".equals(row.status()) || "cleared".equals(row.status())) {
            return;
        }
        imports.markRunning(kbId, importId);
        UUID actor = row.importedBy();
        byte[] bytes;
        try {
            bytes = blob.get(row.sha256());
        } catch (java.io.IOException e) {
            imports.fail(kbId, importId, "The imported file is no longer in the file store");
            throw new TerminalFailure("import blob missing " + row.sha256(), e);
        }
        ObjectNode summary = JSON.createObjectNode();
        try {
            FilePlan planned = plan(kbId, row.filename(), bytes, row.nameLang());
            if (planned.hasVocabulary()) {
                summary = applyVocabulary(kbId, actor, planned, bytes);
            }
            if (planned.hasEntities()) {
                summary.set("entities", importEntities(kbId, importId, bytes, planned));
            }
            imports.finish(kbId, importId, summary);
        } catch (RuntimeException e) {
            imports.fail(kbId, importId, abbreviate(e));
            log.warn("kb={} import={} RDF 导入失败: {}", kbId, importId, e.toString());
            throw new TerminalFailure("rdf import failed: " + e.getMessage(), e);
        }
        audit.recordOpt(null, kbId, actor, "rdf.imported", "kb", kbId, summary.toString());
        events.emitGraph(kbId);
        events.emitReview(kbId);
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

    private ObjectNode importEntities(UUID kbId, UUID importId, byte[] bytes, FilePlan planned) {
        // 本体已落：实例计划对着库里的现状重算一遍（文件里新建的类、属性这时都有了 id）
        Projection proj = InstanceProjector.project(bytes, planned.vocabularyPart().format());
        EntityImportPlanner.Plan plan = entities.plan(kbId, proj, null, planned.nameLang());
        int total = (int) Math.min(Integer.MAX_VALUE,
                (long) plan.opCount());
        imports.updateProgress(kbId, importId, 0, total);
        EntityImportPlanner.Outcome out = entities.apply(kbId, importId, plan,
                done -> {
                    if (done % PROGRESS_EVERY == 0 || done == total) {
                        imports.updateProgress(kbId, importId, done, total);
                    }
                });
        afterEntities(kbId);
        return out.toJson();
    }

    /**
     * 落完实例数据的两件后续：跑一遍规则与公理检查（定义域/值域、唯一性那些违规这时才
     * 进审核），补新实体的名字向量（召回的第二条通道）。两件都不该把导入标成失败——
     * 数据已经落了；失败只记日志，定时重推会补上。
     */
    private void afterEntities(UUID kbId) {
        try {
            reasoning.materialize(kbId);
        } catch (RuntimeException e) {
            log.warn("kb={} RDF 导入后的规则重算没跑成（定时重推会补）: {}", kbId, e.toString());
        }
        try {
            // 公理检查（定义域/值域、唯一性那些）：检出一遍并落库，违规这时才进审核
            reasoning.run(kbId);
        } catch (RuntimeException e) {
            log.warn("kb={} RDF 导入后的公理检查没跑成: {}", kbId, e.toString());
        }
        try {
            LlmSettingsRow row = settings.get(workspaceOf(kbId));
            EmbedClient embed = LlmSupport.embedClient(row);
            if (embed != null) {
                nameVectors.embedPendingNames(kbId, NAME_VECTOR_PENDING, embed::embed);
            }
        } catch (Exception e) {
            log.warn("kb={} RDF 导入后的名字向量没补上（抽取任务会补）: {}", kbId, e.toString());
        }
    }

    public ImportRow get(UUID kbId, UUID importId) {
        ImportRow row = imports.selectById(kbId, importId);
        if (row == null) {
            throw AppException.NOT_FOUND;
        }
        return row;
    }

    public List<ImportRow> history(UUID kbId) {
        return imports.selectByKb(kbId);
    }

    /** 图谱重建确认框要的数：这个库里现在有多少实体、事实是导进来的。 */
    public ObjectNode importedCounts(UUID kbId) {
        ObjectNode n = JSON.createObjectNode();
        n.put("entities", jdbc.queryForObject("SELECT count(*) FROM entities WHERE kb_id = ? "
                + "AND import_id IS NOT NULL AND merged_into IS NULL", Long.class, kbId));
        n.put("facts", jdbc.queryForObject("SELECT count(*) FROM facts WHERE kb_id = ? "
                + "AND import_id IS NOT NULL AND invalidated_at IS NULL", Long.class, kbId));
        return n;
    }

    /** 一条记录的接口形状（历史、进度共用）。 */
    public ObjectNode toJson(ImportRow row) {
        ObjectNode n = JSON.createObjectNode();
        n.put("id", row.id().toString());
        n.put("filename", row.filename());
        n.put("format", row.format());
        n.put("byte_size", row.byteSize());
        n.put("status", row.status());
        n.put("progress_done", row.progressDone());
        n.put("progress_total", row.progressTotal());
        if (row.error() != null) {
            n.put("error", row.error());
        }
        n.set("summary", row.summary());
        if (row.nameLang() != null) {
            n.put("name_lang", row.nameLang());
        }
        if (row.importedByName() != null) {
            n.put("imported_by_name", row.importedByName());
        }
        n.put("imported_at", row.importedAt().toString());
        return n;
    }

    private UUID workspaceOf(UUID kbId) {
        return jdbc.queryForObject("SELECT workspace_id FROM knowledge_bases WHERE id = ?",
                UUID.class, kbId);
    }

    static String abbreviate(Throwable e) {
        String text = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        String one = text.replaceAll("\\s+", " ").trim();
        return one.length() > 600 ? one.substring(0, 600) + "…" : one;
    }
}
