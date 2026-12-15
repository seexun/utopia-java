package tech.seexun.jknow.ingest;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.eventusermodel.ReadOnlySharedStringsTable;
import org.apache.poi.xssf.model.StylesTable;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;

/**
 * 结构化读一张表（表格导入用）：表头 + 逐行回调。
 *
 * <p>与 {@link SpreadsheetText} / {@link CsvText}（给文档摄取渲染 Markdown 表，行数有上限）
 * 不同：这里<b>一行不丢</b>，也不先把整张表攒在内存里——上限由调用方在回调里判，超了就抛。
 * csv / tsv 复用文档摄取的记录解析器与编码探测（GBK 的表也读得出）；xlsx <b>流式读</b>
 * （几十 MB 的工作簿不整个装进内存）；xls 走 POI 用户模型（格式本身限 65536 行）。
 *
 * <p>格子一律给成文字，口径与文档摄取的表格一致：数字按 Excel 认的精度（15 位有效数字，
 * 不带千分位）、日期格式的数字给 {@code yyyy-MM-dd}（带时间的给到分 / 秒）、公式给缓存
 * 里的结果、错误格是空串。表头是第一条有字的行，格子两头的空白去掉；数据行按表头的
 * 列数对齐（短补空、长截掉），全空的行不算数据行。
 */
public final class TableRows {

    private TableRows() {
    }

    /** 读到一行时的回调。{@link #row} 回 false 就此停下（只要表头与前几行时用）。 */
    public interface Sink {

        void header(List<String> header) throws IOException;

        /** {@code number} 是这一行在表里的行号：表头是第 1 行，数据行从 2 起（与 Excel 里看到的一致）。 */
        boolean row(int number, List<String> cells) throws IOException;
    }

    /** 没有这样的工作表。 */
    public static final class SheetNotFound extends IOException {

        SheetNotFound(String sheet) {
            super("No such sheet: " + sheet);
        }
    }

    /** 表里一条有字的行都没有。 */
    public static final class EmptyTable extends IOException {

        EmptyTable() {
            super("The table has no header row");
        }
    }

    /** 文件的表格格式：csv | tsv | xlsx | xls；不是这四种回 null。 */
    public static String formatOf(String filename) {
        String name = filename.toLowerCase(Locale.ROOT);
        if (name.endsWith(".csv")) {
            return "csv";
        }
        if (name.endsWith(".tsv")) {
            return "tsv";
        }
        if (name.endsWith(".xlsx")) {
            return "xlsx";
        }
        if (name.endsWith(".xls")) {
            return "xls";
        }
        return null;
    }

    /** 工作表的名字；csv / tsv 没有工作表，回空表。 */
    public static List<String> sheets(byte[] bytes, String format) throws IOException {
        return switch (format) {
            case "csv", "tsv" -> List.of();
            case "xlsx" -> xlsxSheets(bytes);
            case "xls" -> xlsSheets(bytes);
            default -> throw new IllegalArgumentException("not a table format: " + format);
        };
    }

    /** 读一张表。{@code sheet} 是工作表名（xlsx / xls）；空值取第一张。 */
    public static void read(byte[] bytes, String format, String sheet, Sink sink)
            throws IOException {
        switch (format) {
            case "csv" -> delimited(bytes, ',', sink);
            case "tsv" -> delimited(bytes, '\t', sink);
            case "xlsx" -> xlsx(bytes, sheet, sink);
            case "xls" -> xls(bytes, sheet, sink);
            default -> throw new IllegalArgumentException("not a table format: " + format);
        }
    }

    // ---- csv / tsv ----

    private static void delimited(byte[] bytes, char delim, Sink sink) throws IOException {
        CsvText.Parser parser = new CsvText.Parser(TextCodecs.plainText(bytes), delim);
        List<String> header = null;
        int number = 0;
        List<String> record;
        while ((record = parser.nextRecord()) != null) {
            number++;
            if (blank(record)) {
                continue;
            }
            if (header == null) {
                header = cutTail(record);
                sink.header(header);
            } else if (!sink.row(number, fit(record, header.size()))) {
                return;
            }
        }
        if (header == null) {
            throw new EmptyTable();
        }
    }

    // ---- xlsx：流式读 ----

    private static List<String> xlsxSheets(byte[] bytes) throws IOException {
        try (OPCPackage pkg = openPackage(bytes)) {
            List<String> out = new ArrayList<>();
            XSSFReader.SheetIterator it = sheetsOf(pkg);
            while (it.hasNext()) {
                try (InputStream stream = it.next()) {
                    out.add(it.getSheetName());
                }
            }
            return out;
        }
    }

    private static void xlsx(byte[] bytes, String sheet, Sink sink) throws IOException {
        try (OPCPackage pkg = openPackage(bytes)) {
            XSSFReader reader;
            StylesTable styles;
            ReadOnlySharedStringsTable strings;
            XSSFReader.SheetIterator it;
            try {
                reader = new XSSFReader(pkg);
                styles = reader.getStylesTable();
                strings = new ReadOnlySharedStringsTable(pkg);
                it = (XSSFReader.SheetIterator) reader.getSheetsData();
            } catch (Exception e) {
                // 打不开、缺部件（运行时异常与受检异常都有）：都是「这个文件不是一张好好的 xlsx 表」
                throw new IOException("Malformed xlsx: " + e.getMessage(), e);
            }
            boolean found = false;
            while (it.hasNext()) {
                try (InputStream stream = it.next()) {
                    String name = it.getSheetName();
                    if (sheet != null && !sheet.equals(name)) {
                        continue;
                    }
                    found = true;
                    new SheetParser(styles, strings, sink).parse(stream);
                    // 没说哪一张：只读第一张
                    if (sheet == null) {
                        break;
                    }
                }
            }
            if (!found) {
                throw new SheetNotFound(sheet);
            }
        }
    }

    private static OPCPackage openPackage(byte[] bytes) throws IOException {
        try {
            return OPCPackage.open(new ByteArrayInputStream(bytes));
        } catch (Exception e) {
            // 不是 OOXML 包、部件缺损（运行时异常与受检异常都有）：都是打不开
            throw new IOException("Malformed xlsx: " + e.getMessage(), e);
        }
    }

    private static XSSFReader.SheetIterator sheetsOf(OPCPackage pkg) throws IOException {
        try {
            return (XSSFReader.SheetIterator) new XSSFReader(pkg).getSheetsData();
        } catch (Exception e) {
            throw new IOException("Malformed xlsx: " + e.getMessage(), e);
        }
    }

    /** 工作表 XML（StAX 游标）：{@code <c r="B3" s="12" t="s"><v>…</v></c>} 一格一格给出来。 */
    private static final class SheetParser {

        private final StylesTable styles;
        private final ReadOnlySharedStringsTable strings;
        private final Sink sink;
        /** 样式号 → 是不是日期格式（判一次要跑正则，同一个样式号在表里出现成千上万次）。 */
        private final Map<Integer, Boolean> dateStyles = new HashMap<>();
        private List<String> header;
        private int width;

        SheetParser(StylesTable styles, ReadOnlySharedStringsTable strings, Sink sink) {
            this.styles = styles;
            this.strings = strings;
            this.sink = sink;
        }

        void parse(InputStream stream) throws IOException {
            XMLInputFactory factory = XMLInputFactory.newFactory();
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, Boolean.FALSE);
            XMLStreamReader r = null;
            // 一格里的东西
            String reference = null;
            String type = null;
            int style = 0;
            StringBuilder value = null;
            StringBuilder inline = null;
            boolean inText = false;
            // 一行里的格子：列号 → 文字
            Map<Integer, String> cells = new HashMap<>();
            int number = 0;
            int nextColumn = 0;
            try {
                r = factory.createXMLStreamReader(stream);
                while (r.hasNext()) {
                    int event = r.next();
                    if (event == XMLStreamConstants.START_ELEMENT) {
                        switch (r.getLocalName()) {
                            case "row" -> {
                                cells.clear();
                                nextColumn = 0;
                                String at = attribute(r, "r");
                                number = at == null ? number + 1 : Integer.parseInt(at);
                            }
                            case "c" -> {
                                reference = attribute(r, "r");
                                type = attribute(r, "t");
                                String s = attribute(r, "s");
                                style = s == null ? 0 : Integer.parseInt(s);
                                value = null;
                                inline = null;
                            }
                            case "v" -> value = new StringBuilder();
                            // 行内字符串：文字直接在 <is> 的 <t> 里，或包在 <r>（带格式的几段）里
                            case "is" -> inline = new StringBuilder();
                            case "t" -> inText = true;
                            default -> {
                            }
                        }
                    } else if (event == XMLStreamConstants.CHARACTERS) {
                        if (value != null) {
                            value.append(r.getText());
                        } else if (inline != null && inText) {
                            inline.append(r.getText());
                        }
                    } else if (event == XMLStreamConstants.END_ELEMENT) {
                        switch (r.getLocalName()) {
                            case "t" -> inText = false;
                            case "c" -> {
                                // 没写 r 的格子按出现顺序排
                                int column = reference == null ? nextColumn
                                        : new CellReference(reference).getCol();
                                nextColumn = column + 1;
                                String text = cell(type, value, inline, style);
                                if (!text.isEmpty()) {
                                    cells.put(column, text);
                                }
                            }
                            case "row" -> {
                                if (!emit(number, cells)) {
                                    return;
                                }
                            }
                            default -> {
                            }
                        }
                    }
                }
            } catch (XMLStreamException e) {
                throw new IOException("Malformed xlsx sheet: " + e.getMessage(), e);
            } finally {
                if (r != null) {
                    try {
                        r.close();
                    } catch (XMLStreamException e) {
                        // 关读取器失败无事可做：该读的已经读完，要报的错已经报了
                    }
                }
            }
            if (header == null) {
                throw new EmptyTable();
            }
        }

        /** 回 false：回调说不要往下读了。 */
        private boolean emit(int number, Map<Integer, String> cells) throws IOException {
            if (cells.isEmpty()) {
                return true;
            }
            if (header == null) {
                List<String> row = new ArrayList<>();
                for (int c = 0; c <= Collections.max(cells.keySet()); c++) {
                    row.add(cells.containsKey(c) ? cells.get(c) : "");
                }
                header = cutTail(row);
                width = header.size();
                sink.header(header);
                return true;
            }
            List<String> row = new ArrayList<>(width);
            for (int c = 0; c < width; c++) {
                row.add(cells.containsKey(c) ? cells.get(c) : "");
            }
            return sink.row(number, row);
        }

        private String cell(String type, StringBuilder value, StringBuilder inline, int style) {
            if ("inlineStr".equals(type)) {
                return inline == null ? "" : inline.toString();
            }
            if (value == null) {
                return "";
            }
            String text = value.toString();
            if ("s".equals(type)) {
                return strings.getItemAt(Integer.parseInt(text.trim())).getString();
            }
            if ("b".equals(type)) {
                return "1".equals(text.trim()) ? "true" : "false";
            }
            if ("e".equals(type)) {
                // 错误格（#DIV/0! 那些）不是值
                return "";
            }
            if ("str".equals(type) || "d".equals(type)) {
                return text;
            }
            // 没写类型 = 数字
            double number;
            try {
                number = Double.parseDouble(text.trim());
            } catch (NumberFormatException e) {
                return text;
            }
            return isDate(style) ? SpreadsheetText.excelDate(number)
                    : SpreadsheetText.excelNumber(number);
        }

        private boolean isDate(int style) {
            return dateStyles.computeIfAbsent(style, this::dateStyle);
        }

        private boolean dateStyle(int index) {
            if (styles == null) {
                return false;
            }
            XSSFCellStyle cellStyle = styles.getStyleAt(index);
            return cellStyle != null
                    && DateUtil.isADateFormat(cellStyle.getDataFormat(),
                            cellStyle.getDataFormatString());
        }

        private static String attribute(XMLStreamReader r, String name) {
            for (int i = 0; i < r.getAttributeCount(); i++) {
                if (r.getAttributeLocalName(i).equals(name)) {
                    return r.getAttributeValue(i);
                }
            }
            return null;
        }
    }

    // ---- xls ----

    private static List<String> xlsSheets(byte[] bytes) throws IOException {
        try (HSSFWorkbook book = openWorkbook(bytes)) {
            List<String> out = new ArrayList<>();
            for (int i = 0; i < book.getNumberOfSheets(); i++) {
                out.add(book.getSheetName(i));
            }
            return out;
        }
    }

    private static void xls(byte[] bytes, String sheet, Sink sink) throws IOException {
        try (HSSFWorkbook book = openWorkbook(bytes)) {
            Sheet table = sheet == null ? book.getSheetAt(0) : book.getSheet(sheet);
            if (table == null) {
                throw new SheetNotFound(sheet);
            }
            List<String> header = null;
            for (Row row : table) {
                List<String> cells = new ArrayList<>();
                for (int c = 0; c < row.getLastCellNum(); c++) {
                    cells.add(cellValue(row.getCell(c)));
                }
                if (blank(cells)) {
                    continue;
                }
                if (header == null) {
                    header = cutTail(cells);
                    sink.header(header);
                } else if (!sink.row(row.getRowNum() + 1, fit(cells, header.size()))) {
                    return;
                }
            }
            if (header == null) {
                throw new EmptyTable();
            }
        }
    }

    private static HSSFWorkbook openWorkbook(byte[] bytes) throws IOException {
        try {
            return new HSSFWorkbook(new ByteArrayInputStream(bytes));
        } catch (RuntimeException e) {
            // POI 碰到不是 BIFF8 的东西（比如改名成 .xls 的 xlsx）抛的是运行时异常
            throw new IOException("Malformed xls: " + e.getMessage(), e);
        }
    }

    private static String cellValue(Cell cell) {
        if (cell == null) {
            return "";
        }
        // 公式格给缓存里的结果
        CellType type = cell.getCellType() == CellType.FORMULA
                ? cell.getCachedFormulaResultType() : cell.getCellType();
        return switch (type) {
            case NUMERIC -> {
                double v = cell.getNumericCellValue();
                yield DateUtil.isCellDateFormatted(cell) ? SpreadsheetText.excelDate(v)
                        : SpreadsheetText.excelNumber(v);
            }
            case STRING -> cell.getStringCellValue();
            case BOOLEAN -> cell.getBooleanCellValue() ? "true" : "false";
            // 空格、错误格（#DIV/0! 那些）不是值
            default -> "";
        };
    }

    // ---- 公共 ----

    private static boolean blank(List<String> cells) {
        for (String cell : cells) {
            if (!cell.isBlank()) {
                return false;
            }
        }
        return true;
    }

    /** 去掉尾巴上全是空白的格子（表头右边多画出来的空列不算列），格子两头的空白去掉。 */
    private static List<String> cutTail(List<String> cells) {
        int end = cells.size();
        while (end > 0 && cells.get(end - 1).isBlank()) {
            end--;
        }
        List<String> out = new ArrayList<>(end);
        for (int i = 0; i < end; i++) {
            out.add(cells.get(i).strip());
        }
        return out;
    }

    /** 按表头的列数对齐：短的补空，长的截掉（表头右边没名字的格子导不了）。 */
    private static List<String> fit(List<String> cells, int width) {
        List<String> out = new ArrayList<>(width);
        for (int c = 0; c < width; c++) {
            out.add(c < cells.size() ? cells.get(c) : "");
        }
        return out;
    }
}
