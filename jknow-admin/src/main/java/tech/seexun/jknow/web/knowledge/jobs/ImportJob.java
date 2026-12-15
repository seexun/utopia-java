package tech.seexun.jknow.web.knowledge.jobs;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tech.seexun.jknow.common.jobs.TerminalFailure;
import tech.seexun.jknow.store.entity.Job;
import tech.seexun.jknow.web.knowledge.import_.RdfImportService;
import tech.seexun.jknow.web.knowledge.import_.TableImportService;

/**
 * 数据导入任务：按记录跑一次。两个任务种类各对应一类导入（{@link RdfImportService#JOB_KIND}
 * RDF——本体先、实例后；{@link TableImportService#JOB_KIND} 表格）。处理器幂等——已落完的
 * 记录直接返回，进程中途退出后的孤儿回收重排它不会落第二遍。
 */
@Component
public class ImportJob {

    private final RdfImportService rdf;
    private final TableImportService table;

    public ImportJob(RdfImportService rdf, TableImportService table) {
        this.rdf = rdf;
        this.table = table;
    }

    public void rdf(Job job) {
        rdf.run(importId(job));
    }

    public void table(Job job) {
        table.run(importId(job));
    }

    private static UUID importId(Job job) {
        JsonNode id = job.payload().get("import_id");
        if (id == null || !id.isTextual()) {
            throw new TerminalFailure("payload 缺少 import_id", null);
        }
        return UUID.fromString(id.asText());
    }
}
