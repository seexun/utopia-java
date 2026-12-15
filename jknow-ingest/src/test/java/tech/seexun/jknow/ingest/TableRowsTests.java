package tech.seexun.jknow.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.apache.poi.hssf.usermodel.HSSFCell;
import org.apache.poi.hssf.usermodel.HSSFCellStyle;
import org.apache.poi.hssf.usermodel.HSSFRow;
import org.apache.poi.hssf.usermodel.HSSFSheet;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.FormulaError;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

/**
 * 结构化读一张表（表格导入用）：四种格式、表头对齐、日期与数字的写法、工作表、读到一半停下，
 * 以及读空 / 读不了 / 没有那张工作表各报什么。
 */
class TableRowsTests {

    /** 读回来的整张表：表头、数据行、每一行的行号（表头是第 1 行）。 */
    private record Table(List<String> header, List<List<String>> rows, List<Integer> numbers) {
    }

    private static Table read(byte[] bytes, String format, String sheet) throws IOException {
        List<List<String>> rows = new ArrayList<>();
        List<Integer> numbers = new ArrayList<>();
        List<String> header = new ArrayList<>();
        TableRows.read(bytes, format, sheet, new TableRows.Sink() {
            @Override
            public void header(List<String> columns) {
                header.addAll(columns);
            }

            @Override
            public boolean row(int number, List<String> cells) {
                numbers.add(number);
                rows.add(cells);
                return true;
            }
        });
        return new Table(header, rows, numbers);
    }

    @Test
    void csv_header_is_the_first_line_with_text_and_rows_line_up_with_it() throws Exception {
        // 字节序标记、表头两头的空白、中间一个空表头、尾巴上一个只有空白的表头格；中间一个空行
        String csv = "\uFEFF名称, 员工数 ,,备注   \n"
                + "\n"
                + "星辰智造,1200\n"
                + "\"Acme, Inc.\",300,多出来的一格\n"
                + "蓝海\n";
        Table t = read(bytes(csv), "csv", null);
        assertEquals(List.of("名称", "员工数", "", "备注"), t.header(), "表头去两头空白，尾巴上的空列不算列");
        assertEquals(List.of(
                List.of("星辰智造", "1200", "", ""),
                List.of("Acme, Inc.", "300", "多出来的一格", ""),
                List.of("蓝海", "", "", "")), t.rows(), "短的补空、长的截掉");
        assertEquals(List.of(3, 4, 5), t.numbers(), "空行不回，但行号照表里的数");
    }

    @Test
    void a_quoted_field_may_hold_line_breaks_and_doubled_quotes() throws Exception {
        String csv = "name,note\n"
                + "Acme,\"第一行\n第二行 \"\"引号\"\"\"\n"
                + "Blue,\"\"\n";
        Table t = read(bytes(csv), "csv", null);
        assertEquals(List.of("Acme", "第一行\n第二行 \"引号\""), t.rows().get(0));
        assertEquals(List.of("Blue", ""), t.rows().get(1));
        assertEquals(List.of(2, 3), t.numbers(), "格内的换行不算行：行号按记录数走");
    }

    @Test
    void a_gbk_csv_is_decoded() throws Exception {
        byte[] gbk = "公司名称,员工人数\n星辰智能制造有限公司,一千二百\n"
                .getBytes(Charset.forName("GBK"));
        Table t = read(gbk, "csv", null);
        assertEquals(List.of("公司名称", "员工人数"), t.header());
        assertEquals(List.of("星辰智能制造有限公司", "一千二百"), t.rows().get(0));
    }

    @Test
    void tsv_is_tab_separated() throws Exception {
        Table t = read(bytes("name\theadcount\nAcme\t1200\n"), "tsv", null);
        assertEquals(List.of("name", "headcount"), t.header());
        assertEquals(List.of("Acme", "1200"), t.rows().get(0));
    }

    @Test
    void xlsx_is_read_sheet_by_sheet_and_cells_come_out_as_text() throws Exception {
        byte[] xlsx = xlsx();
        assertEquals(List.of("人物", "公司"), TableRows.sheets(xlsx, "xlsx"), "工作表按簿里的顺序");

        Table companies = read(xlsx, "xlsx", "公司");
        assertEquals(List.of("名称", "成立日期", "员工数", "上市", "两倍", "错误"), companies.header());
        // 日期格给 ISO 日期、数字不带千分位、布尔、公式给缓存里的结果、错误格是空串
        assertEquals(List.of("Acme", "2015-03-01", "1234.5", "true", "2469", ""),
                companies.rows().get(0));
        // 第 3 行整个是空的：不回；第 4 行只有前两格
        assertEquals(2, companies.rows().size());
        assertEquals(List.of("蓝海", "2020", "", "", "", ""), companies.rows().get(1));
        assertEquals(List.of(2, 4), companies.numbers());

        assertEquals(List.of("姓名"), read(xlsx, "xlsx", "人物").header());
        // 没说哪一张：取第一张
        assertEquals(List.of("姓名"), read(xlsx, "xlsx", null).header());
    }

    @Test
    void xls_is_read_with_the_cached_results_of_formulas() throws Exception {
        byte[] xls = xls();
        assertEquals(List.of("人物", "公司"), TableRows.sheets(xls, "xls"));
        Table companies = read(xls, "xls", "公司");
        assertEquals(List.of("名称", "成立日期", "两倍"), companies.header());
        assertEquals(List.of("Acme", "2015-03-01", "2468"), companies.rows().get(0),
                "表头右边没有名字的格（D 列的 1234）不算列；公式给缓存里的 1234 × 2");
        assertEquals(List.of("姓名"), read(xls, "xls", "人物").header());
    }

    @Test
    void stopping_early_reads_only_as_far_as_asked() throws Exception {
        StringBuilder csv = new StringBuilder("name\n");
        for (int i = 0; i < 10_000; i++) {
            csv.append("c").append(i).append('\n');
        }
        List<List<String>> rows = new ArrayList<>();
        TableRows.read(bytes(csv.toString()), "csv", null, new TableRows.Sink() {
            @Override
            public void header(List<String> columns) {
            }

            @Override
            public boolean row(int number, List<String> cells) {
                rows.add(cells);
                return rows.size() < 20;
            }
        });
        assertEquals(20, rows.size());
        assertEquals(List.of("c19"), rows.get(19));
    }

    @Test
    void an_empty_table_and_a_missing_sheet_are_told_apart() throws Exception {
        assertThrows(TableRows.EmptyTable.class, () -> read(bytes("\n \n"), "csv", null),
                "一条有字的行都没有");
        byte[] xlsx = xlsx();
        assertThrows(TableRows.SheetNotFound.class, () -> read(xlsx, "xlsx", "没有这张"),
                "说了一张没有的工作表");
    }

    @Test
    void a_file_that_is_not_what_its_name_says_is_an_io_exception() {
        // 不是 zip 的东西叫 .xlsx；文本叫 .xls——都该是 IOException（调用方好换成 422），不是运行时异常
        assertThrows(IOException.class, () -> read(bytes("not a zip at all"), "xlsx", null));
        assertThrows(IOException.class, () -> read(bytes("name,headcount\nAcme,1\n"), "xls", null));
        assertThrows(IOException.class, () -> TableRows.sheets(bytes("PK\u0003\u0004 truncated"), "xlsx"));
    }

    @Test
    void format_is_judged_by_the_file_name() {
        assertEquals("csv", TableRows.formatOf("companies.CSV"));
        assertEquals("tsv", TableRows.formatOf("a.b.tsv"));
        assertEquals("xlsx", TableRows.formatOf("book.xlsx"));
        assertEquals("xls", TableRows.formatOf("book.xls"));
        assertNull(TableRows.formatOf("notes.txt"));
        assertNull(TableRows.formatOf("table.ods"));
        assertNull(TableRows.formatOf("noext"));
    }

    @Test
    void a_missing_sheet_on_a_csv_is_not_a_thing() throws Exception {
        // csv 没有工作表：给了工作表名也照读那唯一的一张
        Table t = read(bytes("name\nAcme\n"), "csv", "随便");
        assertEquals(List.of("Acme"), t.rows().get(0));
        assertTrue(TableRows.sheets(bytes("name\n"), "csv").isEmpty());
    }

    // ---- 造工作簿 ----

    private static byte[] xlsx() throws IOException {
        try (XSSFWorkbook book = new XSSFWorkbook();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet people = book.createSheet("人物");
            people.createRow(0).createCell(0).setCellValue("姓名");
            XSSFSheet companies = book.createSheet("公司");
            XSSFRow head = companies.createRow(0);
            for (int c = 0; c < 6; c++) {
                head.createCell(c);
            }
            head.getCell(0).setCellValue("名称");
            head.getCell(1).setCellValue("成立日期");
            head.getCell(2).setCellValue("员工数");
            head.getCell(3).setCellValue("上市");
            head.getCell(4).setCellValue("两倍");
            head.getCell(5).setCellValue("错误");
            XSSFCellStyle date = book.createCellStyle();
            date.setDataFormat(book.createDataFormat().getFormat("yyyy\"年\"m\"月\"d\"日\""));
            XSSFRow acme = companies.createRow(1);
            acme.createCell(0).setCellValue("Acme");
            XSSFCell founded = acme.createCell(1);
            founded.setCellValue(LocalDate.of(2015, 3, 1));
            founded.setCellStyle(date);
            acme.createCell(2).setCellValue(1234.5);
            acme.createCell(3).setCellValue(true);
            XSSFCell doubled = acme.createCell(4);
            doubled.setCellFormula("C2*2");
            acme.createCell(5).setCellErrorValue(FormulaError.DIV0.getCode());
            book.getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(doubled);
            // 第 3 行空着（行号 3），第 4 行只有前两格
            XSSFRow blue = companies.createRow(3);
            blue.createCell(0).setCellValue("蓝海");
            blue.createCell(1).setCellValue("2020");
            book.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] xls() throws IOException {
        try (HSSFWorkbook book = new HSSFWorkbook();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            HSSFSheet people = book.createSheet("人物");
            people.createRow(0).createCell(0).setCellValue("姓名");
            HSSFSheet companies = book.createSheet("公司");
            HSSFRow head = companies.createRow(0);
            head.createCell(0).setCellValue("名称");
            head.createCell(1).setCellValue("成立日期");
            head.createCell(2).setCellValue("两倍");
            HSSFCellStyle date = book.createCellStyle();
            date.setDataFormat(book.createDataFormat().getFormat("m/d/yy"));
            HSSFRow acme = companies.createRow(1);
            acme.createCell(0).setCellValue("Acme");
            HSSFCell founded = acme.createCell(1);
            founded.setCellValue(LocalDate.of(2015, 3, 1));
            founded.setCellStyle(date);
            HSSFCell headcount = acme.createCell(3);
            headcount.setCellValue(1234);
            HSSFCell doubled = acme.createCell(2);
            doubled.setCellFormula("D2*2");
            book.getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(doubled);
            book.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
