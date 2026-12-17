package tech.seexun.jknow.web.knowledge.import_;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.common.jobs.TerminalFailure;
import tech.seexun.jknow.common.uuids.Uuids;
import tech.seexun.jknow.llm.EmbedClient;
import tech.seexun.jknow.store.JobsService;
import tech.seexun.jknow.store.NameVectorsService;
import tech.seexun.jknow.store.ReasoningService;
import tech.seexun.jknow.store.SettingsService;
import tech.seexun.jknow.store.entity.LlmSettingsRow;
import tech.seexun.jknow.store.mapper.DataImportsMapper;
import tech.seexun.jknow.store.mapper.DataImportsMapper.ImportRow;
import tech.seexun.jknow.web.knowledge.auth.AuditService;
import tech.seexun.jknow.web.knowledge.events.AppEventBus;
import tech.seexun.jknow.web.knowledge.ingest.BlobStore;
import tech.seexun.jknow.web.knowledge.llm.LlmSupport;
import tech.seexun.jknow.web.knowledge.shacl.ShaclService;

/**
 * 一次数据导入的<b>生命周期</b>，两类导入（RDF、表格）共用：原文进 blob、建记录、排任务、
 * 跑起来（取原文、记状态、失败如实写回）、收尾（推导、公理检查、名字向量、审计、事件）。
 * 每一类怎么解析、怎么落库是它自己的服务的事（{@link RdfImportService}、
 * {@link TableImportService}），这里只管「一条记录从排队到收场」。
 *
 * <p>记录带状态与进度；{@link #run} 可重入——任务被重排（进程中途退出后的孤儿回收）
 * 时已落完的记录直接返回。
 */
@Service
public class ImportRunner {

    private static final Logger log = LoggerFactory.getLogger(ImportRunner.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 记录的种类（{@code data_imports.kind}）。 */
    public static final String RDF = "rdf";
    public static final String TABLE = "table";

    /** 文件上限。数据文件大是正当的；本体那边 8 MB 的上限不适用于这里。 */
    public static final int MAX_BYTES = 32 * 1024 * 1024;

    private static final int NAME_VECTOR_PENDING = 256;

    private final DataImportsMapper imports;
    private final BlobStore blob;
    private final JobsService jobs;
    private final ReasoningService reasoning;
    private final ShaclService shacl;
    private final AppEventBus events;
    private final AuditService audit;
    private final NameVectorsService nameVectors;
    private final SettingsService settings;
    private final JdbcTemplate jdbc;

    public ImportRunner(DataImportsMapper imports, BlobStore blob, JobsService jobs,
                        ReasoningService reasoning,
                        ShaclService shacl,
                        AppEventBus events, AuditService audit,
                        NameVectorsService nameVectors, SettingsService settings,
                        JdbcTemplate jdbc) {
        this.imports = imports;
        this.blob = blob;
        this.jobs = jobs;
        this.reasoning = reasoning;
        this.shacl = shacl;
        this.events = events;
        this.audit = audit;
        this.nameVectors = nameVectors;
        this.settings = settings;
        this.jdbc = jdbc;
    }

    /** 一类导入落库的那一段：拿到原文与当时的记录，落库，回报进记录的摘要。 */
    @FunctionalInterface
    public interface Work {
        ObjectNode run(UUID kbId, UUID importId, ImportRow row, byte[] bytes);
    }

    /** 排上任务的回执。 */
    public record Queued(UUID importId, long jobId) {
    }

    /** 一次导入的原料与当时的选择：记录上都有，照它再排一次就是「重新导入」。 */
    public record Source(String kind, String filename, byte[] bytes, String nameLang,
                         JsonNode mapping) {
    }

    /**
     * 原文进 blob、建记录（queued）、排任务。{@code kind} 见 {@link #RDF} / {@link #TABLE}，
     * {@code jobKind} 是这一类导入的任务种类；{@code nameLang}（RDF 的名字语言）与
     * {@code mapping}（表格的映射）按类各带一样，另一样为 null。
     */
    public Queued enqueue(UUID kbId, UUID actor, String kind, String jobKind, String filename,
                          String format, byte[] bytes, String nameLang, JsonNode mapping) {
        UUID id = store(kbId, actor, kind, filename, format, bytes, nameLang, mapping);
        long jobId = jobs.enqueue(jobKind, JSON.createObjectNode()
                .put("kb_id", kbId.toString()).put("import_id", id.toString()));
        return new Queued(id, jobId);
    }

    /** 只存原文、建记录（不排任务）：同步跑完的那条路（建库装本体包）从这儿起。 */
    public UUID store(UUID kbId, UUID actor, String kind, String filename, String format,
                      byte[] bytes, String nameLang, JsonNode mapping) {
        String sha = ImportPlanner.sha256Hex(bytes);
        try {
            blob.put(sha, bytes);
        } catch (Exception e) {
            throw AppException.other("could not store the file", e);
        }
        UUID id = Uuids.nowV7();
        imports.insertQueued(id, kbId, sha, filename, format, bytes.length, actor, kind,
                nameLang, mapping);
        return id;
    }

    /** 一条记录的原料：文件名、原文，以及当时的选择。 */
    public Source source(UUID kbId, UUID importId) {
        ImportRow row = get(kbId, importId);
        try {
            return new Source(row.kind(), row.filename(), blob.get(row.sha256()), row.nameLang(),
                    row.mapping());
        } catch (IOException e) {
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
                    throw AppException.invalid("import_file_too_large",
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
     * 跑一条记录（任务里调；测试也直接调）。已落完的记录不再跑——任务被重排时它那一遍
     * 早提交了。失败如实写回记录再以终态失败上抛：导入是人点的，重试由人决定。
     * {@code work} 是这一类导入的落库那一段。
     */
    public void run(UUID importId, Work work) {
        UUID kbId;
        try {
            kbId = jdbc.queryForObject("SELECT kb_id FROM data_imports WHERE id = ?", UUID.class,
                    importId);
        } catch (org.springframework.dao.EmptyResultDataAccessException e) {
            throw new TerminalFailure("import record not found: " + importId, null);
        }
        ImportRow row = imports.selectById(kbId, importId);
        if ("done".equals(row.status()) || "cleared".equals(row.status())) {
            return;
        }
        imports.markRunning(kbId, importId);
        byte[] bytes;
        try {
            bytes = blob.get(row.sha256());
        } catch (IOException e) {
            imports.fail(kbId, importId, "The imported file is no longer in the file store");
            throw new TerminalFailure("import blob missing " + row.sha256(), e);
        }
        ObjectNode summary;
        try {
            summary = work.run(kbId, importId, row, bytes);
            imports.finish(kbId, importId, summary);
        } catch (RuntimeException e) {
            imports.fail(kbId, importId, abbreviate(e));
            log.warn("kb={} import={} {} 导入失败: {}", kbId, importId, row.kind(), e.toString());
            throw new TerminalFailure(row.kind() + " import failed: " + e.getMessage(), e);
        }
        audit.recordOpt(null, kbId, row.importedBy(), row.kind() + ".imported", "kb", kbId,
                summary.toString());
        events.emitGraph(kbId);
        events.emitReview(kbId);
    }

    /**
     * 落完数据的三件后续：跑一遍规则与公理检查（定义域/值域、唯一性那些违规这时才进
     * 审核），补新实体的名字向量（召回的第二条通道），跑一遍 SHACL 约束校验（库里导过形状
     * 才跑）。三件都不该把导入标成失败——数据已经落了；失败只记日志，定时重推会补上。
     *
     * @return 这一轮约束校验的账（放进导入记录的摘要）；库里没有形状是 null
     */
    public ObjectNode afterData(UUID kbId) {
        try {
            reasoning.materialize(kbId);
        } catch (RuntimeException e) {
            log.warn("kb={} 导入后的规则重算没跑成（定时重推会补）: {}", kbId, e.toString());
        }
        try {
            // 公理检查（定义域/值域、唯一性那些）：检出一遍并落库，违规这时才进审核
            reasoning.run(kbId);
        } catch (RuntimeException e) {
            log.warn("kb={} 导入后的公理检查没跑成: {}", kbId, e.toString());
        }
        ObjectNode shaclReport = null;
        try {
            // 约束校验：导入的形状 × 默认图快照。校验自己没跑成记在状态行里，不算失败
            ShaclService.Outcome outcome = shacl.validate(kbId);
            if (outcome.ran()) {
                shaclReport = outcome.toJson();
            }
        } catch (RuntimeException e) {
            log.warn("kb={} 导入后的约束校验没跑成: {}", kbId, e.toString());
        }
        try {
            LlmSettingsRow row = settings.get(workspaceOf(kbId));
            EmbedClient embed = LlmSupport.embedClient(row);
            if (embed != null) {
                nameVectors.embedPendingNames(kbId, NAME_VECTOR_PENDING, embed::embed);
            }
        } catch (Exception e) {
            log.warn("kb={} 导入后的名字向量没补上（抽取任务会补）: {}", kbId, e.toString());
        }
        return shaclReport;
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

    /** 落库过程中按批推进度。 */
    public void updateProgress(UUID kbId, UUID importId, int done, int total) {
        imports.updateProgress(kbId, importId, done, total);
    }

    /** RDF 导入落完时记下文件里带了多少个 SHACL 形状（0 = 不是形状文档）。 */
    public void setShapeCount(UUID kbId, UUID importId, int count) {
        imports.setShapeCount(kbId, importId, count);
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
        n.put("kind", row.kind());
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
        if (row.shapeCount() > 0) {
            n.put("shapes", row.shapeCount());
        }
        if (row.nameLang() != null) {
            n.put("name_lang", row.nameLang());
        }
        if (row.mapping() != null) {
            n.set("mapping", row.mapping());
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
