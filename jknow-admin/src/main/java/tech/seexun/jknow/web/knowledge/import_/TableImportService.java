package tech.seexun.jknow.web.knowledge.import_;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tech.seexun.jknow.common.AppException;
import tech.seexun.jknow.ingest.TableRows;
import tech.seexun.jknow.store.mapper.DataImportsMapper.ImportRow;
import tech.seexun.jknow.web.knowledge.import_.EntityImportPlanner.Outcome;
import tech.seexun.jknow.web.knowledge.import_.ImportOntology.Clazz;
import tech.seexun.jknow.web.knowledge.import_.ImportOntology.Prop;
import tech.seexun.jknow.web.knowledge.import_.ImportOntology.Snapshot;
import tech.seexun.jknow.web.knowledge.import_.TableImportPlanner.Mapping;
import tech.seexun.jknow.web.knowledge.import_.TableImportPlanner.Plan;

/**
 * 一次表格导入：<b>只落实体与事实，不碰本体</b>。两步——选文件看表的形状（表头、前几行、
 * 能选的实体类），定了映射再看计划（多少行、建多少、连多少、哪些格子导不了），点导入。
 * 规则在 {@link TableImportPlanner}，落库走 RDF 导入的 {@link EntityImportPlanner#apply}；
 * 记录、任务、进度、收尾在 {@link ImportRunner}。
 *
 * <p>预览、导入、重新导入算的是同一份计划：映射记在导入记录上，「重新导入」拿原文件 +
 * 原映射重跑，幂等。
 */
@Service
public class TableImportService {

    private static final Logger log = LoggerFactory.getLogger(TableImportService.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    public static final String JOB_KIND = "import_table";

    /** 进度每落这么多条写一次库（每条都写是白费提交）。 */
    private static final int PROGRESS_EVERY = 500;

    private final ImportRunner runner;
    private final TableImportPlanner planner;
    private final EntityImportPlanner entities;
    private final JdbcTemplate jdbc;

    public TableImportService(ImportRunner runner, TableImportPlanner planner,
                              EntityImportPlanner entities, JdbcTemplate jdbc) {
        this.runner = runner;
        this.planner = planner;
        this.entities = entities;
        this.jdbc = jdbc;
    }

    /** 一张表读出来的形状：格式、哪张工作表、表头。 */
    private record Table(String format, String sheet, List<String> header) {
    }

    /**
     * 预览。不带映射：只给表的形状与能选的实体类；带了映射（至少选了实体类）：再给这个类
     * 能映射的属性与关系；名称列也定了：再给计划。一个字节都不写库。
     *
     * @param sheetWanted 表单里的工作表名（换工作表看表头用）；空值取映射里的，再没有取第一张
     */
    public ObjectNode preview(UUID kbId, String filename, byte[] bytes, String sheetWanted,
                              JsonNode mappingNode) {
        String format = formatOf(filename);
        List<String> sheets = read(() -> TableRows.sheets(bytes, format));
        Mapping mapping = mappingNode == null ? null : TableImportPlanner.mapping(mappingNode);
        String sheet = sheetOf(sheetWanted, mapping, sheets);
        List<List<String>> sample = new ArrayList<>();
        Table table = open(bytes, format, sheet, sample);

        ObjectNode out = JSON.createObjectNode();
        out.put("filename", filename);
        out.put("format", format);
        out.put("sheet", sheet);
        ArrayNode sheetNames = out.putArray("sheets");
        sheets.forEach(sheetNames::add);
        ArrayNode header = out.putArray("header");
        table.header().forEach(header::add);
        ArrayNode rows = out.putArray("sample_rows");
        for (List<String> cells : sample) {
            ArrayNode row = rows.addArray();
            cells.forEach(row::add);
        }
        ArrayNode types = out.putArray("entity_types");
        jdbc.query("SELECT key, label FROM entity_types WHERE kb_id = ? ORDER BY key",
                rs -> {
                    ObjectNode t = types.addObject();
                    t.put("key", rs.getString("key"));
                    t.put("label", rs.getString("label"));
                }, kbId);
        if (mapping != null) {
            Snapshot onto = ImportOntology.load(jdbc, kbId);
            out.set("targets", targets(jdbc, kbId, onto, mapping.entityType()));
            if (mapping.nameColumn() != null) {
                out.set("plan", compute(kbId, bytes, table, mapping, onto).toJson());
            }
        }
        return out;
    }

    /** 排任务。映射先对一遍表和本体（算一次计划）：排不进去的在这里就拒，不留到任务里失败。 */
    public ImportRunner.Queued enqueue(UUID kbId, UUID actor, String filename, byte[] bytes,
                                       JsonNode mappingNode) {
        Mapping mapping = TableImportPlanner.mapping(mappingNode);
        String format = formatOf(filename);
        String sheet = sheetOf(null, mapping, read(() -> TableRows.sheets(bytes, format)));
        Table table = open(bytes, format, sheet, new ArrayList<>());
        compute(kbId, bytes, table, mapping, ImportOntology.load(jdbc, kbId));
        return runner.enqueue(kbId, actor, ImportRunner.TABLE, JOB_KIND, filename, format, bytes,
                null, storedMapping(mapping, sheet));
    }

    /** 跑一条记录（任务里调；测试也直接调）。落库那一段是 {@link #work}。 */
    public void run(UUID importId) {
        runner.run(importId, this::work);
    }

    /** 落库那一段：按记录上的映射重算计划、落库，回报计数。 */
    private ObjectNode work(UUID kbId, UUID importId, ImportRow row, byte[] bytes) {
        Mapping mapping = TableImportPlanner.mapping(row.mapping());
        Table table = open(bytes, row.format(), mapping.sheet(), new ArrayList<>());
        Plan plan = compute(kbId, bytes, table, mapping, ImportOntology.load(jdbc, kbId));
        int total = plan.write().opCount();
        runner.updateProgress(kbId, importId, 0, total);
        Outcome out = entities.apply(kbId, importId, plan.write(), done -> {
            if (done % PROGRESS_EVERY == 0 || done == total) {
                runner.updateProgress(kbId, importId, done, total);
            }
        });
        runner.afterData(kbId);
        ObjectNode summary = JSON.createObjectNode();
        summary.set("entities", out.toJson());
        summary.set("table", plan.toJson());
        log.info("kb={} import={} 表格导入落库：{}", kbId, importId, summary.path("entities"));
        return summary;
    }

    // ---- 内部 ----

    private static String formatOf(String filename) {
        String format = TableRows.formatOf(filename);
        if (format == null) {
            throw AppException.invalid("unsupported_table_format",
                    "Supported table formats: csv, tsv, xlsx, xls");
        }
        return format;
    }

    /**
     * 用哪张工作表：表单里点的那张 → 映射里的 → 第一张。csv / tsv 没有工作表，回 null；
     * 点名了一张而这个文件里没有的（csv 也算），是 422。
     */
    private static String sheetOf(String wanted, Mapping mapping, List<String> sheets) {
        String sheet = wanted != null && !wanted.isBlank() ? wanted.strip()
                : mapping != null && mapping.sheet() != null ? mapping.sheet()
                : sheets.isEmpty() ? null : sheets.get(0);
        if (sheet != null && !sheets.contains(sheet)) {
            throw AppException.invalid("sheet_not_found", "No such sheet: " + sheet);
        }
        return sheet;
    }

    /** 读表头，顺带把前 {@link TableImportPlanner#SAMPLE_ROWS} 行收进 {@code sample}（不要就传一个空表）。 */
    private Table open(byte[] bytes, String format, String sheet,
                       List<List<String>> sample) {
        AtomicReference<List<String>> header = new AtomicReference<>();
        int wanted = TableImportPlanner.SAMPLE_ROWS;
        read(() -> {
            TableRows.read(bytes, format, sheet, new TableRows.Sink() {
                @Override
                public void header(List<String> columns) {
                    header.set(columns);
                }

                @Override
                public boolean row(int number, List<String> cells) {
                    if (sample.size() < wanted) {
                        sample.add(cells);
                    }
                    return sample.size() < wanted;
                }
            });
            return null;
        });
        return new Table(format, sheet, List.copyOf(header.get()));
    }

    /** 计划：逐行读一遍，对着本体与库里的现状算出去向。 */
    private Plan compute(UUID kbId, byte[] bytes, Table table, Mapping mapping, Snapshot onto) {
        TableImportPlanner.Reader reader = planner.reader(table.header(), mapping, onto);
        read(() -> {
            TableRows.read(bytes, table.format(), table.sheet(), reader);
            return null;
        });
        return planner.plan(kbId, onto, reader, mapping, table.sheet());
    }

    /**
     * 这个类能映射的属性与关系（定义域含它的）：{kind, key, label}。表格导入的预览与数据库
     * 来源的向导（{@link TableSourceService#ontology}）共用这一份——两边下拉里的选项一个口径。
     */
    static ArrayNode targets(JdbcTemplate jdbc, UUID kbId, Snapshot onto, String entityType) {
        Clazz type = onto.classesByKey().get(entityType);
        if (type == null) {
            throw AppException.invalid("unknown_entity_class",
                    "No such class in this knowledge base: " + entityType);
        }
        Map<String, String> labels = jdbc.query(
                "SELECT key, label FROM relation_types WHERE kb_id = ?",
                rs -> {
                    Map<String, String> out = new java.util.HashMap<>();
                    while (rs.next()) {
                        out.put(rs.getString("key"), rs.getString("label"));
                    }
                    return out;
                }, kbId);
        ArrayNode arr = JSON.createArrayNode();
        for (Prop p : onto.propsOf(type.id())) {
            ObjectNode t = arr.addObject();
            t.put("kind", p.attribute() ? "attribute" : "relation");
            t.put("key", p.key());
            t.put("label", labels.get(p.key()));
        }
        return arr;
    }

    /** 记进导入记录的映射：用户定的那几样，加上这次用的工作表。 */
    private static JsonNode storedMapping(Mapping mapping, String sheet) {
        ObjectNode n = JSON.createObjectNode();
        n.put("entity_type", mapping.entityType());
        n.put("name_column", mapping.nameColumn());
        n.put("sheet", sheet);
        ArrayNode columns = n.putArray("columns");
        for (TableImportPlanner.Column c : mapping.columns()) {
            ObjectNode col = columns.addObject();
            col.put("column", c.column());
            if (c.target() == null) {
                col.putNull("target");
            } else {
                ObjectNode t = col.putObject("target");
                t.put("kind", c.target().kind());
                t.put("key", c.target().key());
            }
        }
        return n;
    }

    @FunctionalInterface
    private interface Reading<T> {

        T read() throws IOException;
    }

    /**
     * 读表那一段的错换成说得清的 422：没有这张工作表、表是空的、文件读不了。调用方在回调里
     * 抛的（上限、映射对不上）原样出去。
     */
    private static <T> T read(Reading<T> reading) {
        try {
            return reading.read();
        } catch (TableRows.SheetNotFound e) {
            throw AppException.invalid("sheet_not_found", e.getMessage());
        } catch (TableRows.EmptyTable e) {
            throw AppException.invalid("empty_table", "The table has no header row");
        } catch (AppException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw AppException.invalidDetail("bad_table_file", "Could not read this table",
                    e.getMessage());
        }
    }
}
