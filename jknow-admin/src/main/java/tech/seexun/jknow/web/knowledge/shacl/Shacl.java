package tech.seexun.jknow.web.knowledge.shacl;

import java.util.Set;

/**
 * SHACL（W3C Shapes Constraint Language）的词汇，与本系统认形状的规矩。
 *
 * <p>形状从文件来：RDF 导入的文件里带形状，那次导入就是这个库的形状文档（{@link ShaclService}）。
 * 公理检查（自环、不对称、环、函数性、签名、派生矛盾）照旧由 {@code ReasoningService} 跑，
 * SHACL 引擎只跑导入的形状——两边不重复报；本体自己的约束可以导出成 SHACL
 * （{@link OntologyShapes}），报告里原生违规也按 SHACL 的词汇说（{@code sh:ValidationReport}）。
 */
public final class Shacl {

    public static final String NS = "http://www.w3.org/ns/shacl#";

    public static final String NODE_SHAPE = NS + "NodeShape";
    public static final String PROPERTY_SHAPE = NS + "PropertyShape";

    /**
     * 形状的标志：主语带着其中任何一个的节点就是形状。不要求写 {@code rdf:type}——公开的形状文件
     * 多半不写（{@code ex:CompanyShape sh:targetClass ex:Company; sh:property […]}）。
     * 导入预览数形状（{@code OwlProjector}）与校验时取形状文档（{@link ShaclShapes}）认同一份。
     */
    public static final Set<String> SHAPE_PREDICATES = Set.of(
            NS + "targetClass", NS + "targetNode", NS + "targetObjectsOf", NS + "targetSubjectsOf",
            NS + "property", NS + "path");

    /** 三种严重度（{@code sh:severity} 的值）在库里的小写名。 */
    public static final String VIOLATION = "violation";
    public static final String WARNING = "warning";
    public static final String INFO = "info";

    private Shacl() {
    }
}
