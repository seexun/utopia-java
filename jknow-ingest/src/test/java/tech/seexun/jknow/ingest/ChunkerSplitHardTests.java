package tech.seexun.jknow.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * splitHard 病态退化修复（2026-12 线上事故：3MB 无空格无标点的纯文本把解析线程卡死——
 * 旧实现每退一刀都对「起点到候选切点」的剩余全文重估 token，立方复杂度）。
 *
 * <p>两条线：</p>
 * <ul>
 *   <li><b>新旧逐字节一致</b>：修复前的 splitHard / splitBySentence 原样保留在
 *       {@link #referenceSplitHard}、{@link #referenceSplitBySentence}（只加退刀步数上限
 *       防死循环），在有代表性的输入与随机生成的几百条输入上对比切割结果，必须完全一致；</li>
 *   <li><b>病态输入限时</b>：无空格无标点、有空格无句终止符、无标点中文、长数字串，
 *       都要在远小于旧实现的耗时内出块，且每块估数 ≤ 预算、块区间无缝覆盖正文
 *       （缝隙只许是被切掉的空白）、没有空块。</li>
 * </ul>
 */
class ChunkerSplitHardTests {

    /** 参照实现的退刀步数上限（防死循环）：对照输入都远够不着它，触发即说明对照输入过大。 */
    private static final int REFERENCE_STEP_CAP = 5_000_000;

    // ---- 修复前的实现（原样保留作参照；来源：Chunker.Packer.splitHard / splitBySentence） ----

    private static List<int[]> referenceSplitHard(String block, int[] piece, int capacity) {
        List<int[]> out = new ArrayList<>();
        int start = piece[0];
        int end = piece[1];
        int steps = 0;
        while (start < end) {
            int cut = end;
            while (cut > start + 1
                    && TokenEstimator.tokens(block.substring(start, cut)) > capacity) {
                if (++steps > REFERENCE_STEP_CAP) {
                    throw new AssertionError("参照实现步数上限被触发（对照输入过大，与修复无关）");
                }
                // 先退到词界，再退字符
                int space = block.lastIndexOf(' ', cut - 1);
                int newCut = space > start ? space : cut - 1;
                if (newCut >= cut) {
                    newCut = cut - 1;
                }
                cut = newCut;
            }
            if (cut <= start) {
                cut = start + 1;
            }
            out.add(new int[] {start, cut});
            start = cut;
            while (start < end && Character.isWhitespace(block.charAt(start))) {
                start++;
            }
        }
        return out;
    }

    private static List<Blocks.Range> referenceSplitBySentence(byte[] bytes, Blocks.Range range,
            int capacity) {
        String block = new String(bytes, range.start(), range.end() - range.start(),
                StandardCharsets.UTF_8);
        List<int[]> atoms = new ArrayList<>();
        int lineStart = 0;
        for (int i = 0; i <= block.length(); i++) {
            if (i == block.length() || block.charAt(i) == '\n') {
                if (i > lineStart) {
                    atoms.add(new int[] {lineStart, i});
                }
                lineStart = i + 1;
            }
        }
        List<int[]> refined = new ArrayList<>();
        for (int[] line : atoms) {
            if (TokenEstimator.tokens(block.substring(line[0], line[1])) <= capacity) {
                refined.add(line);
            } else {
                refined.addAll(referenceSplitSentences(block, line, capacity));
            }
        }
        List<int[]> packed = new ArrayList<>();
        int[] run = null;
        for (int[] p : refined) {
            if (run == null) {
                run = p;
            } else {
                String joined = block.substring(run[0], p[1]);
                if (TokenEstimator.tokens(joined) <= capacity) {
                    run = new int[] {run[0], p[1]};
                } else {
                    packed.add(run);
                    run = p;
                }
            }
        }
        if (run != null) {
            packed.add(run);
        }
        List<Blocks.Range> out = new ArrayList<>();
        for (int[] p : packed) {
            byte[] head = block.substring(0, p[0]).getBytes(StandardCharsets.UTF_8);
            byte[] piece = block.substring(p[0], p[1]).getBytes(StandardCharsets.UTF_8);
            out.add(new Blocks.Range(range.start() + head.length,
                    range.start() + head.length + piece.length));
        }
        if (out.isEmpty()) {
            out.add(range);
        }
        return out;
    }

    private static List<int[]> referenceSplitSentences(String block, int[] line, int capacity) {
        List<int[]> sentences = new ArrayList<>();
        int sentStart = line[0];
        int i = line[0];
        while (i < line[1]) {
            char ch = block.charAt(i);
            if (".!?…。！？".indexOf(ch) >= 0) {
                boolean cjkTerminator = "。！？…".indexOf(ch) >= 0;
                int end = i + 1;
                while (end < line[1] && ")」』”’\"".indexOf(block.charAt(end)) >= 0) {
                    end++;
                }
                if (cjkTerminator || end >= line[1]
                        || Character.isWhitespace(block.charAt(end))
                        || ".!?…。！？".indexOf(block.charAt(end)) >= 0) {
                    while (end < line[1] && Character.isWhitespace(block.charAt(end))) {
                        end++;
                    }
                    sentences.add(new int[] {sentStart, end});
                    sentStart = end;
                }
                i = end;
            } else {
                i++;
            }
        }
        if (sentStart < line[1]) {
            sentences.add(new int[] {sentStart, line[1]});
        }
        List<int[]> out = new ArrayList<>();
        for (int[] s : sentences) {
            if (TokenEstimator.tokens(block.substring(s[0], s[1])) > capacity) {
                out.addAll(referenceSplitHard(block, s, capacity));
            } else {
                out.add(s);
            }
        }
        if (out.isEmpty()) {
            out.add(line);
        }
        return out;
    }

    // ---- 新旧对照 ----

    /**
     * 旧实现是立方级：这一档工作量（字符估价次数的量级）超过 600 万就跳过该组对照——
     * 上限只护测试自身（新实现的行为由病态限时测试与随机对照共同锁定）。
     */
    private static boolean oldImplAffordable(int len, int capacity) {
        long over = len - (14L * capacity + 7);
        long work = over > 0 ? over * over * len : (long) len * len;
        return work <= 6_000_000;
    }

    /** 有代表性的一批输入：中英混排、引号、换行缩进、表格、长 run-on、长中文无标点、数字、emoji/增补平面。 */
    private static List<String> representativeBlocks() {
        List<String> out = new ArrayList<>();
        out.add("");
        out.add("A.");
        out.add("One sentence here. Another sentence follows it. ".repeat(6));
        out.add("他说\"你好\"。然后离开！真的吗？是的……「完」".repeat(4));
        out.add("Mixed 中英文 text with 123 numbers and \"quotes\". 第二句。Third one!\n".repeat(4));
        out.add("    indented line with spaces\n\ttabbed line\nplain line. more text here\n".repeat(3));
        out.add("| col1 | col2 | col3 |\n| --- | --- | --- |\n| a | b | c |\n| d | e | f |\n| g | h | i |");
        out.add("The quick brown fox jumps over the lazy dog ".repeat(20));
        out.add("巡星地面站支持多频段同时接收信号".repeat(30));
        out.add("0123456789".repeat(40));
        out.add("1,234,567.89 USD paid on 2024-01-15. ".repeat(10));
        out.add("🛰 ground station 🌏 online now. done. ".repeat(6));
        out.add("🛰🛰🛰🛰🛰🛰🛰🛰".repeat(15));
        out.add("𝕏𝕐𝕫 math alphanumerics 𝕒𝕓𝕔. ".repeat(4));
        out.add("abc123def456 混合αβγ symbols ★☆☆. ".repeat(5));
        out.add("한국어 텍스트 처리. 두번째 문장입니다. ".repeat(5));
        out.add(".....!!!!???…。！？");
        out.add("a b ".repeat(60));
        out.add("tab\tseparated\tvalues\twithout\tterminators ".repeat(15));
        out.add("„German quotes“ and «guillemets» — dashes… done. ".repeat(5));
        out.add("line1. line2\n\nline3 after blank\nline4. end.");
        out.add("https://example.com/path?q=1&x=2 visited. ".repeat(8));
        out.add("x".repeat(400));
        out.add("word word word word word word ".repeat(30));
        out.add("巡星科技".repeat(100));
        out.add("1234567890".repeat(35));
        return out;
    }

    private static final String[] RANDOM_POOL = {"a", "b", "Z", " ", " ", " word ", "0", "7",
            "。", ".", "!", "？", "…", "，", "\"", ")", "」", "’", "|", "\t", "\n",
            "中", "文", "漢", "한", "★", "𝕏", "🛰"};

    private static final String[] RANDOM_POOL_NO_SPACE = {"a", "b", "Z", "0", "7", "word",
            "。", ".", "!", "？", "…", "，", "\"", ")", "」", "|", "中", "文", "漢", "한",
            "★", "𝕏", "🛰"};

    @Test
    void representativeInputsProduceIdenticalSplitsAsTheOldImplementation() {
        int compared = 0;
        for (String block : representativeBlocks()) {
            for (int capacity : new int[] {1, 3, 13, 50, 300}) {
                if (!oldImplAffordable(block.length(), capacity)) {
                    continue;
                }
                compareOne(block, capacity);
                compared++;
            }
        }
        assertTrue(compared >= 80, "对照对数意外地少: " + compared);
        System.out.printf("代表性输入对照：%d 组%n", compared);
    }

    @Test
    void randomBlocksProduceIdenticalSplitsAsTheOldImplementation() {
        Random rnd = new Random(20261208L);
        int compared = 0;
        for (int i = 0; i < 300; i++) {
            boolean withSpaces = i % 3 != 0; // 三分之一完全无空白（词界退路走不到的情形）
            int len = 1 + rnd.nextInt(200);
            String block = randomBlock(rnd, len, withSpaces);
            for (int capacity : new int[] {1, 13, 300}) {
                if (!oldImplAffordable(block.length(), capacity)) {
                    continue;
                }
                compareOne(block, capacity);
                compared++;
            }
        }
        assertTrue(compared >= 600, "对照对数意外地少: " + compared);
        System.out.printf("随机输入对照：%d 组%n", compared);
    }

    private static String randomBlock(Random rnd, int length, boolean withSpaces) {
        String[] pool = withSpaces ? RANDOM_POOL : RANDOM_POOL_NO_SPACE;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < length; i++) {
            sb.append(pool[rnd.nextInt(pool.length)]);
        }
        return sb.toString();
    }

    /** 同一组输入比两层：splitHard（整段直接硬切）与 splitBySentence（行→句→硬切→字节映射整条退路）。 */
    private static void compareOne(String block, int capacity) {
        List<int[]> fresh = Chunker.splitHard(block, new int[] {0, block.length()}, capacity);
        List<int[]> reference = referenceSplitHard(block, new int[] {0, block.length()}, capacity);
        assertEquals(reference.size(), fresh.size(),
                () -> describe(block, capacity, "splitHard 件数：参照 " + reference.size()
                        + " vs 新 " + fresh.size()));
        for (int i = 0; i < Math.min(fresh.size(), reference.size()); i++) {
            int index = i;
            assertTrue(Arrays.equals(reference.get(i), fresh.get(i)),
                    () -> describe(block, capacity, "splitHard 第 " + index + " 件：参照 "
                            + Arrays.toString(reference.get(index)) + " vs 新 "
                            + Arrays.toString(fresh.get(index))));
        }
        byte[] bytes = block.getBytes(StandardCharsets.UTF_8);
        List<Blocks.Range> freshRanges = Chunker.splitBySentence(bytes,
                new Blocks.Range(0, bytes.length), capacity);
        List<Blocks.Range> referenceRanges = referenceSplitBySentence(bytes,
                new Blocks.Range(0, bytes.length), capacity);
        assertEquals(referenceRanges.size(), freshRanges.size(),
                () -> describe(block, capacity, "splitBySentence 件数：参照 "
                        + referenceRanges.size() + " vs 新 " + freshRanges.size()));
        for (int i = 0; i < Math.min(freshRanges.size(), referenceRanges.size()); i++) {
            int index = i;
            assertEquals(referenceRanges.get(i), freshRanges.get(i),
                    () -> describe(block, capacity, "splitBySentence 第 " + index + " 件：参照 "
                            + referenceRanges.get(index) + " vs 新 " + freshRanges.get(index)));
        }
    }

    private static String describe(String block, int capacity, String what) {
        String head = block.length() <= 80
                ? block
                : block.substring(0, 80) + "…(" + block.length() + " 字)";
        return "capacity=" + capacity + " 输入[" + head + "] " + what;
    }

    // ---- 病态输入限时（旧实现对它们是立方/更糟，修复前跑不完） ----

    @Test
    void threeMegabytesWithoutSpacesOrPunctuationSplitsInTime() {
        // 线上事故输入：3145728 个字母 x，无空格无标点无换行
        String text = "x".repeat(3_145_728);
        assertPathologicalOk("3MB无空格无标点", text, 10_000);
    }

    @Test
    void threeMegabytesWithSpacesButNoTerminatorSplitsInTime() {
        // 逐个空格往回退同样退化：约 3MB 的「word 」，没有句终止符
        String text = "word ".repeat(629_145) + "word";
        assertPathologicalOk("3MB有空格无终止符", text, 10_000);
    }

    @Test
    void megabyteOfChineseWithoutPunctuationSplitsInTime() {
        // 约 1.05MB（UTF-8）的中文，没有标点没有空格
        String text = "巡星地面站支持多频段接收".repeat(30_000);
        assertPathologicalOk("1MB中文无标点", text, 10_000);
    }

    @Test
    void longDigitRunSplitsInTime() {
        String text = "0123456789".repeat(300_000);
        assertPathologicalOk("300万位数字串", text, 10_000);
    }

    /**
     * 病态输入的出块契约：耗时上限内完成；每块估数 ≤ 预算；块字节区间按序铺满正文、
     * 不重叠，缝隙只许是被切掉的空白；没有空块。
     */
    private static void assertPathologicalOk(String name, String text, long maxMillis) {
        long t0 = System.nanoTime();
        List<ChunkPiece> pieces = Chunker.chunkWithBudget(text, Chunker.BUDGET_TOKENS);
        long millis = (System.nanoTime() - t0) / 1_000_000;
        System.out.printf("%s：%d 字节 → %d 块，耗时 %dms%n", name,
                text.getBytes(StandardCharsets.UTF_8).length, pieces.size(), millis);

        assertTrue(millis < maxMillis, name + "：耗时 " + millis + "ms，超过上限 " + maxMillis + "ms");
        assertFalse(pieces.isEmpty(), name + "：没出块");
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        int prevEnd = 0;
        for (int i = 0; i < pieces.size(); i++) {
            ChunkPiece p = pieces.get(i);
            assertTrue(p.charStart() >= prevEnd,
                    name + "：第 " + i + " 块字节区间重叠/回退（" + p.charStart() + " < " + prevEnd + "）");
            for (int b = prevEnd; b < p.charStart(); b++) {
                assertTrue(bytes[b] == ' ' || bytes[b] == '\t' || bytes[b] == '\n' || bytes[b] == '\r',
                        name + "：第 " + i + " 块前的缝隙丢了正文字节（位置 " + b + "）");
            }
            prevEnd = p.charEnd();
            int cost = TokenEstimator.tokens(p.text());
            assertTrue(cost <= Chunker.BUDGET_TOKENS,
                    name + "：第 " + i + " 块估数 " + cost + " 超预算 " + Chunker.BUDGET_TOKENS);
            assertFalse(p.text().isBlank(), name + "：第 " + i + " 块是空块");
        }
        assertEquals(bytes.length, prevEnd,
                name + "：块没铺满正文（差 " + (bytes.length - prevEnd) + " 字节）");
    }
}
