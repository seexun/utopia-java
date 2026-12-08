package tech.seexun.jknow.web.knowledge.ingest;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * 推送载荷的严格 UTF-8 前置（审计 D-8 收口）：serde_json::from_slice 对字节切片强制合法
 * UTF-8（sources_routes.rs:452 push 与 :645 statements 同一句解析），字符串字面量里夹
 * {@code 0xFF} 也拒；{@code new String(raw, UTF_8)} 会把非法字节洗成 U+FFFD 后照常接受。
 * 这里用 CharsetDecoder REPORT——解码失败由调用方折进各自的 422 文案。
 */
final class StrictUtf8 {

    private StrictUtf8() {
    }

    /** 严格解码；非法字节序列抛 CharacterCodingException（不产生 U+FFFD 替换）。 */
    static String decode(byte[] raw) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw))
                .toString();
    }
}
