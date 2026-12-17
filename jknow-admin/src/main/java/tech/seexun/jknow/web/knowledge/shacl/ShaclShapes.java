package tech.seexun.jknow.web.knowledge.shacl;

import java.io.ByteArrayInputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.jena.graph.Graph;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.graph.Triple;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.riot.system.StreamRDFBase;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.util.iterator.ExtendedIterator;
import org.apache.jena.vocabulary.RDF;

/**
 * 一份文件里的<b>形状文档</b>：文件可以同时带本体、实例数据与形状，校验只要形状那一小块。
 *
 * <p>闭包的走法：根是形状节点（{@link Shacl#SHAPE_PREDICATES}，或类型写着 sh:NodeShape /
 * sh:PropertyShape）；每个形状收它作主语的全部三元组；宾语是空白节点的接着收（{@code sh:property}
 * 的属性形状、{@code sh:or} 的列表）；{@code sh:node} / {@code sh:not} / {@code sh:property} 与
 * {@code sh:or} / {@code sh:xone} 列表里指到的 IRI 形状也收（复用的形状不必自带目标）。
 * 别的 IRI（类、属性）只是引用，不进形状文档——指到了也没有三元组可收。
 */
final class ShaclShapes {

    /** 从一个形状指向另一个形状的谓词。 */
    private static final List<String> POINTERS = List.of(
            Shacl.NS + "node", Shacl.NS + "not", Shacl.NS + "property");
    /** 宾语是形状列表的谓词。 */
    private static final List<String> LISTS = List.of(Shacl.NS + "or", Shacl.NS + "xone");

    private ShaclShapes() {
    }

    /** 解析一份 RDF 文件（带图名的格式各张图并在一起，与导入同一口径），取出形状文档。 */
    static Graph of(byte[] bytes, Lang lang) {
        Graph all = ModelFactory.createDefaultModel().getGraph();
        RDFParser.create().source(new ByteArrayInputStream(bytes)).lang(lang)
                .base("urn:utopia:import").parse(new StreamRDFBase() {
                    @Override
                    public void triple(Triple t) {
                        all.add(t);
                    }

                    @Override
                    public void quad(Quad q) {
                        all.add(q.asTriple());
                    }
                });
        return canonical(closure(all));
    }

    /**
     * 空白节点按结构重新起名（{@code _:s0}、{@code _:s1}…）。解析器给的标号每次解析都不一样，
     * 属性形状又多是空白节点——不重新起名，同一处违规每校验一次就换个来源形状、被当成新检出的。
     * 走法：主语按结构键排序出发，每个节点的三元组按（谓词、宾语的结构键）排序；结构相同的两个
     * 空白节点（同一条性质上挂着两个一模一样的属性形状）互换无所谓，它们报出来的违规一样。
     */
    private static Graph canonical(Graph out) {
        List<Node> roots = new ArrayList<>();
        ExtendedIterator<Triple> all = out.find();
        try {
            while (all.hasNext()) {
                Node subject = all.next().getSubject();
                if (!roots.contains(subject)) {
                    roots.add(subject);
                }
            }
        } finally {
            all.close();
        }
        roots.sort(Comparator.comparing(n -> key(out, n, new HashSet<>())));
        Graph canon = ModelFactory.createDefaultModel().getGraph();
        Map<Node, Node> names = new HashMap<>();
        Deque<Node> queue = new ArrayDeque<>(roots);
        Set<Node> done = new HashSet<>();
        while (!queue.isEmpty()) {
            Node node = queue.remove();
            if (!done.add(node)) {
                continue;
            }
            List<Triple> ts = new ArrayList<>();
            ExtendedIterator<Triple> it = out.find(node, null, null);
            try {
                it.forEachRemaining(ts::add);
            } finally {
                it.close();
            }
            Set<Node> stack = new HashSet<>();
            stack.add(node);
            ts.sort(Comparator.comparing((Triple t) -> t.getPredicate().getURI())
                    .thenComparing(t -> key(out, t.getObject(), stack)));
            for (Triple t : ts) {
                Node object = t.getObject();
                if (object.isBlank()) {
                    queue.add(object);
                    object = nameOf(names, object);
                }
                canon.add(Triple.create(t.getSubject().isBlank() ? nameOf(names, t.getSubject())
                        : t.getSubject(), t.getPredicate(), object));
            }
        }
        return canon;
    }

    /** 一个空白节点的稳定名字：按它第一次被走到的顺序编号，同一个节点只起一次。 */
    private static Node nameOf(Map<Node, Node> names, Node node) {
        Node named = names.get(node);
        if (named == null) {
            named = NodeFactory.createBlankNode("s" + names.size());
            names.put(node, named);
        }
        return named;
    }

    /** 一个节点的结构键：它的三元组按（谓词、宾语）排好序拼起来；宾语是空白节点的往下看。 */
    private static String key(Graph g, Node node, Set<Node> stack) {
        if (!node.isBlank()) {
            return node.toString();
        }
        if (!stack.add(node)) {
            return "_:";
        }
        List<String> parts = new ArrayList<>();
        ExtendedIterator<Triple> it = g.find(node, null, null);
        try {
            while (it.hasNext()) {
                Triple t = it.next();
                parts.add(t.getPredicate().getURI() + " " + key(g, t.getObject(), stack));
            }
        } finally {
            it.close();
        }
        Collections.sort(parts);
        stack.remove(node);
        return "(" + String.join("; ", parts) + ")";
    }

    /** 形状闭包。图里没有形状就是一张空图。 */
    static Graph closure(Graph g) {
        Deque<Node> queue = new ArrayDeque<>();
        enqueueSubjects(g, RDF.type.asNode(), NodeFactory.createURI(Shacl.NODE_SHAPE), queue);
        enqueueSubjects(g, RDF.type.asNode(), NodeFactory.createURI(Shacl.PROPERTY_SHAPE), queue);
        for (String predicate : Shacl.SHAPE_PREDICATES) {
            enqueueSubjects(g, NodeFactory.createURI(predicate), null, queue);
        }
        Graph out = ModelFactory.createDefaultModel().getGraph();
        Set<Node> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            Node shape = queue.remove();
            if (!seen.add(shape)) {
                continue;
            }
            ExtendedIterator<Triple> it = g.find(shape, null, null);
            try {
                while (it.hasNext()) {
                    Triple t = it.next();
                    out.add(t);
                    Node object = t.getObject();
                    String predicate = t.getPredicate().getURI();
                    if (object.isBlank()) {
                        queue.add(object);
                    } else if (object.isURI() && POINTERS.contains(predicate)) {
                        queue.add(object);
                    }
                    if (LISTS.contains(predicate)) {
                        // 成员是 IRI 的形状；空白的单元格上面已经入队（seen 挡住重复）
                        queue.addAll(members(g, object));
                    }
                }
            } finally {
                it.close();
            }
        }
        return out;
    }

    /** rdf:List 的成员，从头走到 rdf:nil。宾语不是列表就只有它自己。 */
    private static List<Node> members(Graph g, Node head) {
        List<Node> out = new ArrayList<>();
        Node current = head;
        Set<Node> guard = new HashSet<>();
        while (current != null && current.isBlank() && guard.add(current)) {
            Triple first = one(g, current, RDF.first.asNode());
            if (first != null) {
                out.add(first.getObject());
            }
            Triple rest = one(g, current, RDF.rest.asNode());
            current = rest == null ? null : rest.getObject();
        }
        if (out.isEmpty() && !RDF.nil.asNode().equals(head)) {
            out.add(head);
        }
        return out;
    }

    private static Triple one(Graph g, Node s, Node p) {
        ExtendedIterator<Triple> it = g.find(s, p, null);
        try {
            return it.hasNext() ? it.next() : null;
        } finally {
            it.close();
        }
    }

    private static void enqueueSubjects(Graph g, Node predicate, Node object, Deque<Node> queue) {
        ExtendedIterator<Triple> it = g.find(null, predicate, object);
        try {
            while (it.hasNext()) {
                queue.add(it.next().getSubject());
            }
        } finally {
            it.close();
        }
    }
}
