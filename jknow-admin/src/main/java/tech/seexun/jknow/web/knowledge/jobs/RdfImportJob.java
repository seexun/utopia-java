package tech.seexun.jknow.web.knowledge.jobs;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tech.seexun.jknow.common.jobs.TerminalFailure;
import tech.seexun.jknow.store.entity.Job;
import tech.seexun.jknow.web.knowledge.import_.RdfImportService;

/**
 * RDF 导入任务：按记录跑一次（本体先、实例后）。处理器幂等——已落完的记录直接返回，
 * 进程中途退出后的孤儿回收重排它不会落第二遍。
 */
@Component
public class RdfImportJob {

    private final RdfImportService imports;

    public RdfImportJob(RdfImportService imports) {
        this.imports = imports;
    }

    public void handle(Job job) {
        JsonNode id = job.payload().get("import_id");
        if (id == null || !id.isTextual()) {
            throw new TerminalFailure("payload 缺少 import_id", null);
        }
        imports.run(UUID.fromString(id.asText()));
    }
}
