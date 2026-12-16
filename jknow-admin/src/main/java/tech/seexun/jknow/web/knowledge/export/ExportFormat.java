package tech.seexun.jknow.web.knowledge.export;

/**
 * 三种导出格式：同一套三元组，只是落笔不同。Turtle 与 JSON-LD 是 rdf.rs:205-242 Format 逐字；
 * JSON-LD 走按主语分组的流式写法（对齐 oxrdfio JsonLdProfile::Streaming——
 * 导出是本系统里唯一一处「一次输出可能比库还大」的地方）。
 *
 * <p><b>TriG</b>（原系统没有）：默认图与 Turtle 导出逐条相同，后面每张来源图 / 导入图一个
 * GRAPH 块，只放现行三元组——「这条事实是谁说的」在文件里分得开。
 */
public enum ExportFormat {

    TURTLE,
    JSONLD,
    TRIG;

    /** format 参数解析：缺省 turtle；认不得返回 null（路由侧 422）。 */
    public static ExportFormat parse(String raw) {
        String s = (raw == null ? "turtle" : raw).trim().toLowerCase();
        return switch (s) {
            case "turtle", "ttl" -> TURTLE;
            case "jsonld", "json-ld", "json" -> JSONLD;
            case "trig" -> TRIG;
            default -> null;
        };
    }

    public String contentType() {
        return switch (this) {
            case TURTLE -> "text/turtle; charset=utf-8";
            case JSONLD -> "application/ld+json";
            case TRIG -> "application/trig; charset=utf-8";
        };
    }

    public String extension() {
        return switch (this) {
            case TURTLE -> "ttl";
            case JSONLD -> "jsonld";
            case TRIG -> "trig";
        };
    }
}
