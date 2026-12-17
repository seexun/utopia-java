package tech.seexun.jknow.web.knowledge.shacl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.OWL;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.RDFS;
import org.apache.jena.vocabulary.XSD;
import tech.seexun.jknow.store.ExportStore.ExportClass;
import tech.seexun.jknow.store.ExportStore.ExportRelation;
import tech.seexun.jknow.web.knowledge.export.Names;
import tech.seexun.jknow.web.knowledge.export.RdfEmitter;

/**
 * 把本体的约束写成 SHACL（{@code GET /shacl/shapes} 导出用；报告里原生违规的 sh:sourceShape 也指这里）：
 * <ul>
 *   <li>定义域 → sh:targetClass：每个类一张节点形状，挂在它身上的属性都从这儿走；</li>
 *   <li>值域 → sh:class（多值域用 sh:or）；属性的数据类型 → sh:datatype（日期值按导出的四种写法用 sh:or）；</li>
 *   <li>函数性 → sh:maxCount 1；互斥类 → sh:not；</li>
 *   <li>自反 / 不对称 / 传递环 / 逆函数性 → sh:sparql（SHACL 的核心约束里没有对应的东西）。</li>
 * </ul>
 *
 * <p><b>引擎不跑这一份</b>：本体里声明的公理由原生公理检查守着（{@code ReasoningService}），两边重复报
 * 没有意义。它是给人看、给别的工具读的：读的人拿到一份文件就能照着校验数据。
 * 形状的 IRI 按库铸（{@link Names#shape}）：类与关系的 key 可以改，形状 IRI 不跟着变。
 */
final class OntologyShapes {

    private static final String SH = Shacl.NS;

    private OntologyShapes() {
    }

    static Model build(Names names, List<ExportClass> classes, List<ExportRelation> relations) {
        Model m = ModelFactory.createDefaultModel();
        m.setNsPrefix("sh", SH);
        m.setNsPrefix("owl", OWL.NS);
        m.setNsPrefix("rdfs", RDFS.getURI());
        m.setNsPrefix("xsd", XSD.NS);
        RdfEmitter.Vocabulary vocab = RdfEmitter.vocabulary(names, classes, relations);

        Map<UUID, Resource> classShapes = new HashMap<>();
        for (ExportClass c : classes) {
            String iri = vocab.cls(c.id());
            if (iri == null) {
                continue;
            }
            Resource shape = m.createResource(names.shape("class", c.id()));
            shape.addProperty(RDF.type, res(m, Shacl.NODE_SHAPE));
            shape.addProperty(term(m, "targetClass"), res(m, iri));
            for (UUID other : c.disjoint()) {
                String disjoint = vocab.cls(other);
                if (disjoint != null) {
                    shape.addProperty(term(m, "not"), m.createResource()
                            .addProperty(term(m, "class"), res(m, disjoint)));
                }
            }
            classShapes.put(c.id(), shape);
        }

        for (ExportRelation r : relations) {
            String iri = vocab.relation(r.id());
            if (iri == null) {
                continue;
            }
            Resource shape = m.createResource(names.shape("property", r.id()));
            shape.addProperty(RDF.type, res(m, Shacl.PROPERTY_SHAPE));
            shape.addProperty(term(m, "path"), res(m, iri));
            if ("attribute".equals(r.kind())) {
                List<Resource> datatypes = new ArrayList<>();
                for (Resource type : switch (r.datatype() == null ? "text" : r.datatype()) {
                    case "number" -> List.of(XSD.decimal);
                    case "bool" -> List.of(XSD.xboolean);
                    case "date" -> List.of(XSD.gYear, XSD.gYearMonth, XSD.date, XSD.dateTime);
                    default -> List.of(XSD.xstring);
                }) {
                    datatypes.add(type);
                }
                constraint(m, shape, "datatype", datatypes);
            } else {
                List<Resource> ranges = new ArrayList<>();
                for (UUID range : r.ranges()) {
                    String cls = vocab.cls(range);
                    if (cls != null) {
                        ranges.add(res(m, cls));
                    }
                }
                constraint(m, shape, "class", ranges);
            }
            if (r.functional()) {
                shape.addProperty(term(m, "maxCount"), m.createTypedLiteral(1));
            }
            String path = "<" + iri + ">";
            if (r.isIrreflexive()) {
                sparql(m, shape, "SELECT DISTINCT $this ?value WHERE { $this " + path
                        + " ?value . FILTER(?value = $this) }", OWL.IrreflexiveProperty.getURI());
            }
            if (r.isAsymmetric()) {
                // 传递且不对称：环在闭包里才看得出来（A→B→C→A）
                sparql(m, shape, r.isTransitive()
                        ? "SELECT DISTINCT $this ?value WHERE { $this " + path + "+ $this }"
                        : "SELECT DISTINCT $this ?value WHERE { $this " + path + " ?value . ?value "
                                + path + " $this }", OWL.AsymmetricProperty.getURI());
            }
            if (r.inverseFunctional()) {
                sparql(m, shape, "SELECT DISTINCT $this ?value WHERE { $this " + path + " ?value . "
                        + "?other " + path + " ?value . FILTER(?other != $this) }",
                        OWL.InverseFunctionalProperty.getURI());
            }
            // 挂到定义域的类上：类形状带着这条属性，SHACL 的类目标连子类的实例一起管
            for (UUID domain : r.domains()) {
                Resource cls = classShapes.get(domain);
                if (cls != null) {
                    cls.addProperty(term(m, "property"), shape);
                }
            }
        }
        return m;
    }

    /**
     * 一条取值约束：一个值直接写（{@code sh:class <C>} / {@code sh:datatype xsd:x}）；几个值用
     * {@code sh:or} 的列表，每个成员各是一张只写这一条的形状；没有值不写（没写值域就不校验宾语）。
     */
    private static void constraint(Model m, Resource shape, String term, List<Resource> values) {
        Property p = term(m, term);
        if (values.size() == 1) {
            shape.addProperty(p, values.get(0));
        } else if (!values.isEmpty()) {
            RDFNode[] members = values.stream()
                    .map(v -> (RDFNode) m.createResource().addProperty(p, v))
                    .toArray(RDFNode[]::new);
            shape.addProperty(term(m, "or"), m.createList(members));
        }
    }

    private static void sparql(Model m, Resource shape, String select, String axiom) {
        shape.addProperty(term(m, "sparql"), m.createResource()
                .addProperty(RDF.type, res(m, SH + "SPARQLConstraint"))
                .addProperty(term(m, "select"), m.createLiteral(select))
                .addProperty(term(m, "message"), m.createLiteral(axiom)));
    }

    private static Property term(Model m, String local) {
        return m.createProperty(SH + local);
    }

    private static Resource res(Model m, String iri) {
        return m.createResource(iri);
    }

    /** 原生公理违规（axiom_violations.kind）在报告里对应哪种 SHACL 约束。 */
    static String componentOf(String kind) {
        return switch (kind) {
            case "functional" -> SH + "MaxCountConstraintComponent";
            case "signature" -> SH + "ClassConstraintComponent";
            default -> SH + "SparqlConstraintComponent";
        };
    }

    /** 原生公理违规在报告里的那句话：报告是给人和别的工具读的，只写 kind 没人看得懂。 */
    static String messageOf(String kind) {
        return switch (kind) {
            case "self_loop" -> "Irreflexive relation: the subject and the object are the same entity.";
            case "asymmetry" -> "Asymmetric relation used in both directions.";
            case "cycle" -> "Transitive relation forms a cycle.";
            case "functional" -> "Functional relation has more than one value.";
            case "inverse_functional" -> "Inverse-functional relation: several subjects point at the same object.";
            case "signature" -> "Statement falls outside the declared domain or range.";
            case "derived_contradiction" -> "A derived statement contradicts an asserted one.";
            default -> kind;
        };
    }
}
