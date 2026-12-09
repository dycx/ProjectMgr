package com.demo.xmlconsumerv2.planner;

import com.demo.xmlconsumerv2.config.ConfigModels.ColumnSpec;
import com.demo.xmlconsumerv2.config.ConfigModels.ConsumerSpec;
import com.demo.xmlconsumerv2.config.ConfigModels.DomainRelationCatalog;
import com.demo.xmlconsumerv2.config.ConfigModels.RelationSpec;
import com.demo.xmlconsumerv2.expr.TypedExprEngine;
import com.demo.xmlconsumerv2.expr.TypedExprEngine.AttrRef;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Static Field-Level Lineage &amp; Upstream Change Impact Analyzer.
 *
 * <p>Traces every {@code Category.field} across join keys, filters, sorts, list aggregations,
 * coalesce chains, L2 AST expressions, and L3 function arguments to answer:
 * <em>"If upstream XML field ClassD.z or ClassB.amount changes, which consumers and CSV columns are affected?"</em></p>
 */
public final class LineageAnalyzer {

    public record ImpactedColumn(
            String consumerId,
            String columnHeader,
            String usageRole
    ) {}

    private LineageAnalyzer() {}

    public static Map<String, List<ImpactedColumn>> analyzeImpact(
            DomainRelationCatalog domain, List<ConsumerSpec> consumers) {
        Map<String, Set<ImpactedColumn>> impactSet = new LinkedHashMap<>();

        for (ConsumerSpec consumer : consumers) {
            String cid = consumer.consumerId();
            String baseCat = consumer.baseCategory() != null ? consumer.baseCategory() : domain.baseCategory();
            String baseAlias = consumer.baseAlias() != null ? consumer.baseAlias() : domain.baseAlias();

            Map<String, RelationSpec> rels = new LinkedHashMap<>();
            for (RelationSpec r : domain.relations()) rels.put(r.alias(), r);
            for (RelationSpec r : consumer.localRelations()) rels.put(r.alias(), r);

            Map<String, String> aliasCategory = resolveAliasCategories(baseAlias, baseCat, rels);

            if (consumer.baseFilter() != null && !consumer.baseFilter().isBlank()) {
                for (AttrRef ref : TypedExprEngine.extractAttrRefs(consumer.baseFilter(), baseAlias)) {
                    record(impactSet, baseCat, ref.attr(), cid, "<ROW_FILTER>", "baseFilter");
                }
            }

            for (ColumnSpec col : consumer.columns()) {
                String hdr = col.header();
                Set<String> touchedAliases = new LinkedHashSet<>();

                if (col.ref() != null && col.ref().contains(".")) {
                    int dot = col.ref().indexOf('.');
                    String a = col.ref().substring(0, dot);
                    String f = col.ref().substring(dot + 1);
                    touchedAliases.add(a);
                    record(impactSet, aliasCategory.get(a), f, cid, hdr, "directRef");
                }
                if (col.fromList() != null && !col.fromList().isBlank()) {
                    String a = col.fromList();
                    String cat = aliasCategory.get(a);
                    touchedAliases.add(a);
                    if (col.pick() != null && !col.pick().isBlank()) {
                        record(impactSet, cat, col.pick(), cid, hdr, "listPick");
                    }
                    if (col.agg() != null && col.agg().contains("(")) {
                        String inside = col.agg().substring(col.agg().indexOf('(') + 1, col.agg().lastIndexOf(')')).trim();
                        if (!inside.isEmpty() && !"*".equals(inside)) {
                            String attr = inside.split(",", 2)[0].trim();
                            record(impactSet, cat, attr, cid, hdr, "listAgg");
                        }
                    }
                    if (col.filter() != null && !col.filter().isBlank()) {
                        for (AttrRef r : TypedExprEngine.extractAttrRefs(col.filter(), a)) {
                            record(impactSet, cat, r.attr(), cid, hdr, "listFilter");
                        }
                    }
                    if (col.sortBy() != null && !col.sortBy().isBlank()) {
                        for (String clause : col.sortBy().split(",")) {
                            String attr = clause.trim().split("\\s+")[0].split(":", 2)[0];
                            record(impactSet, cat, attr, cid, hdr, "listSort");
                        }
                    }
                }
                for (String item : col.coalesce()) {
                    int dot = item.indexOf('.');
                    if (dot > 0) {
                        String a = item.substring(0, dot);
                        touchedAliases.add(a);
                        record(impactSet, aliasCategory.get(a), item.substring(dot + 1), cid, hdr, "coalesce");
                    }
                }
                if (col.expr() != null && !col.expr().isBlank()) {
                    for (AttrRef r : TypedExprEngine.extractAttrRefs(col.expr(), null)) {
                        if (r.alias() != null) {
                            touchedAliases.add(r.alias());
                            record(impactSet, aliasCategory.get(r.alias()), r.attr(), cid, hdr, "expr");
                        }
                    }
                }
                for (String arg : col.args()) {
                    if (!arg.startsWith("'") && arg.contains(".")) {
                        int dot = arg.indexOf('.');
                        String a = arg.substring(0, dot);
                        touchedAliases.add(a);
                        record(impactSet, aliasCategory.get(a), arg.substring(dot + 1), cid, hdr, "fnArg");
                    }
                }

                // Transitively attribute upstream join keys/filters/sorts along the column's hop path
                Set<String> visited = new LinkedHashSet<>();
                List<String> queue = new ArrayList<>(touchedAliases);
                while (!queue.isEmpty()) {
                    String alias = queue.remove(queue.size() - 1);
                    if (alias.equals(baseAlias) || !visited.add(alias)) continue;
                    RelationSpec rel = rels.get(alias);
                    if (rel == null) continue;
                    String targetCat = aliasCategory.get(alias);
                    if (rel.isCategoryLookup()) {
                        String srcCat = aliasCategory.get(rel.from());
                        for (String sk : rel.sourceKeys()) {
                            record(impactSet, srcCat, sk, cid, hdr, "joinSourceKey(" + alias + ")");
                        }
                        for (String tk : rel.targetKeys()) {
                            record(impactSet, targetCat, tk, cid, hdr, "joinTargetKey(" + alias + ")");
                        }
                    }
                    if (rel.filter() != null && !rel.filter().isBlank()) {
                        for (AttrRef r : TypedExprEngine.extractAttrRefs(rel.filter(), alias)) {
                            record(impactSet, targetCat, r.attr(), cid, hdr, "joinFilter(" + alias + ")");
                        }
                    }
                    if (rel.sortBy() != null && !rel.sortBy().isBlank()) {
                        for (String clause : rel.sortBy().split(",")) {
                            String attr = clause.trim().split("\\s+")[0].split(":", 2)[0];
                            record(impactSet, targetCat, attr, cid, hdr, "joinSort(" + alias + ")");
                        }
                    }
                    queue.addAll(rel.upstreamAliases());
                }
            }
        }

        Map<String, List<ImpactedColumn>> out = new LinkedHashMap<>();
        for (Map.Entry<String, Set<ImpactedColumn>> e : impactSet.entrySet()) {
            out.put(e.getKey(), List.copyOf(e.getValue()));
        }
        return Collections.unmodifiableMap(out);
    }

    private static Map<String, String> resolveAliasCategories(
            String baseAlias, String baseCat, Map<String, RelationSpec> rels) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(baseAlias, baseCat);
        boolean progress = true;
        while (progress) {
            progress = false;
            for (RelationSpec r : rels.values()) {
                if (map.containsKey(r.alias())) continue;
                if (r.isCategoryLookup() && r.targetCategory() != null) {
                    map.put(r.alias(), r.targetCategory());
                    progress = true;
                } else if (r.isSubListDerivation() && map.containsKey(r.fromSlot())) {
                    map.put(r.alias(), map.get(r.fromSlot()));
                    progress = true;
                }
            }
        }
        return map;
    }

    private static void record(
            Map<String, Set<ImpactedColumn>> map,
            String category,
            String field,
            String consumerId,
            String header,
            String role) {
        if (category == null || field == null || field.isBlank()) return;
        String key = category + "." + field;
        map.computeIfAbsent(key, k -> new LinkedHashSet<>())
                .add(new ImpactedColumn(consumerId, header, role));
    }
}
