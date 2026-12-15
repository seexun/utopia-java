package tech.seexun.jknow.web.knowledge.import_;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 本体的一个快照：类（带父链闭包）与关系 / 属性（带定义域、值域）。导入在算计划时对着它判
 * 「这个类在不在」「这条属性挂不挂在这个类上」——RDF 导入与表格导入共用一份，判法只有一处。
 */
final class ImportOntology {

    private ImportOntology() {
    }

    record Clazz(UUID id, String key, String iri) {
    }

    record Prop(UUID id, String key, String iri, boolean attribute, String datatype,
                List<UUID> domains, List<UUID> ranges) {
    }

    /** 按 IRI 与按 key 各一份索引（key 是落库后的查找键），父链闭包给「最具体的类型」与签名检查用。 */
    record Snapshot(Map<String, Clazz> classesByIri, Map<String, Clazz> classesByKey,
                    Map<UUID, Set<UUID>> ancestors, Map<String, Prop> propsByIri,
                    Map<String, Prop> propsByKey) {

        /** {@code type} 自己、或它父链上的一环，在 {@code allowed} 里。 */
        boolean under(UUID type, List<UUID> allowed) {
            return allowed.contains(type)
                    || ancestors.getOrDefault(type, Set.of()).stream().anyMatch(allowed::contains);
        }

        /** {@code type} 与它所有的下级类（下级 = 父链上有它的那些类）。 */
        Set<UUID> family(UUID type) {
            Set<UUID> out = new HashSet<>();
            out.add(type);
            for (Map.Entry<UUID, Set<UUID>> e : ancestors.entrySet()) {
                if (e.getValue().contains(type)) {
                    out.add(e.getKey());
                }
            }
            return out;
        }

        /** 定义域含 {@code type}（含它的上级类上声明的）的关系与属性：一条属性挂在这些类的哪个上都说得通。 */
        List<Prop> propsOf(UUID type) {
            List<Prop> out = new java.util.ArrayList<>();
            for (Prop p : propsByKey.values()) {
                for (UUID domain : p.domains()) {
                    if (under(type, List.of(domain))) {
                        out.add(p);
                        break;
                    }
                }
            }
            return out;
        }
    }

    static Snapshot load(JdbcTemplate jdbc, UUID kbId) {
        Map<String, Clazz> byIri = new HashMap<>();
        Map<String, Clazz> byKey = new HashMap<>();
        List<Clazz> all = jdbc.query(
                "SELECT id, key, iri FROM entity_types WHERE kb_id = ?",
                (rs, i) -> new Clazz(rs.getObject("id", UUID.class), rs.getString("key"),
                        rs.getString("iri")), kbId);
        Map<UUID, Set<UUID>> parents = new HashMap<>();
        for (Clazz c : all) {
            byKey.put(c.key(), c);
            if (c.iri() != null) {
                byIri.put(c.iri(), c);
            }
            parents.put(c.id(), new HashSet<>());
        }
        jdbc.query(
                "SELECT p.child_id, p.parent_id FROM entity_type_parents p "
                        + "JOIN entity_types t ON t.id = p.child_id WHERE t.kb_id = ?",
                rs -> {
                    parents.get(rs.getObject("child_id", UUID.class))
                            .add(rs.getObject("parent_id", UUID.class));
                }, kbId);
        // 闭包：库里的类以千计、父链很短，逐类上行即可
        Map<UUID, Set<UUID>> ancestors = new HashMap<>();
        for (Clazz c : all) {
            Set<UUID> seen = new HashSet<>();
            List<UUID> agenda = new java.util.ArrayList<>(parents.get(c.id()));
            while (!agenda.isEmpty()) {
                UUID p = agenda.remove(agenda.size() - 1);
                if (seen.add(p) && parents.containsKey(p)) {
                    agenda.addAll(parents.get(p));
                }
            }
            ancestors.put(c.id(), seen);
        }
        Map<UUID, Prop> props = new LinkedHashMap<>();
        Map<String, Prop> propsByIri = new HashMap<>();
        Map<String, Prop> propsByKey = new HashMap<>();
        jdbc.query(
                "SELECT id, key, iri, kind, datatype FROM relation_types WHERE kb_id = ?",
                rs -> {
                    Prop p = new Prop(rs.getObject("id", UUID.class), rs.getString("key"),
                            rs.getString("iri"), "attribute".equals(rs.getString("kind")),
                            rs.getString("datatype"), new java.util.ArrayList<>(),
                            new java.util.ArrayList<>());
                    props.put(p.id(), p);
                }, kbId);
        jdbc.query(
                "SELECT d.relation_type_id, d.entity_type_id FROM relation_type_domains d "
                        + "JOIN relation_types r ON r.id = d.relation_type_id WHERE r.kb_id = ?",
                rs -> {
                    Prop p = props.get(rs.getObject("relation_type_id", UUID.class));
                    if (p != null) {
                        p.domains().add(rs.getObject("entity_type_id", UUID.class));
                    }
                }, kbId);
        jdbc.query(
                "SELECT g.relation_type_id, g.entity_type_id FROM relation_type_ranges g "
                        + "JOIN relation_types r ON r.id = g.relation_type_id WHERE r.kb_id = ?",
                rs -> {
                    Prop p = props.get(rs.getObject("relation_type_id", UUID.class));
                    if (p != null) {
                        p.ranges().add(rs.getObject("entity_type_id", UUID.class));
                    }
                }, kbId);
        for (Prop p : props.values()) {
            propsByKey.put(p.key(), p);
            if (p.iri() != null) {
                propsByIri.put(p.iri(), p);
            }
        }
        return new Snapshot(byIri, byKey, Map.copyOf(ancestors), propsByIri, propsByKey);
    }
}
