package com.demo.xmlconsumer.planner;

import com.demo.xmlconsumer.config.ConfigModels.ColumnSpec;
import com.demo.xmlconsumer.config.ConfigModels.ConsumerSpec;
import com.demo.xmlconsumer.config.ConfigModels.DomainRelationCatalog;
import com.demo.xmlconsumer.config.ConfigModels.RelationSpec;
import com.demo.xmlconsumer.expr.SimpleExprEngine;
import com.demo.xmlconsumer.planner.SlotValueExtractor.CoalesceExtractor;
import com.demo.xmlconsumer.planner.SlotValueExtractor.ConstantExtractor;
import com.demo.xmlconsumer.planner.SlotValueExtractor.DirectSlotExtractor;
import com.demo.xmlconsumer.planner.SlotValueExtractor.ExprSlotExtractor;
import com.demo.xmlconsumer.planner.SlotValueExtractor.FunctionSlotExtractor;
import com.demo.xmlconsumer.planner.SlotValueExtractor.ListQueryExtractor;
import com.demo.xmlconsumer.planner.SlotValueExtractor.RawSlotExtractor;
import com.demo.xmlconsumer.spi.ColumnFunction;
import com.demo.xmlconsumer.spi.DerivedSlotProvider;
import com.demo.xmlconsumer.spi.ExtensionRegistry;
import com.demo.xmlconsumer.spi.ValueConverter;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Compiles a {@link ConsumerSpec} against the global {@link DomainRelationCatalog} into an
 * immutable {@link CompiledCsvPlan}.
 *
 * <p>Key compile-time responsibilities:</p>
 * <ol>
 *   <li>Merges global domain relations with consumer-specific {@code localRelations}.</li>
 *   <li>Collects all aliases referenced by the consumer's columns (refs, list queries, coalesce,
 *       expressions, L3 function args &amp; dependsOn).</li>
 *   <li>Performs DFS transitive dependency closure with <strong>Dead-Join Pruning</strong> and
 *       <strong>Cycle Detection</strong>, emitting a strict topological order.</li>
 *   <li>Assigns compact integer {@code slotIndex} values (0 for base alias, 1..k for active joins).</li>
 *   <li>Pre-compiles every {@link JoinStep}, {@link SlotValueExtractor}, expression AST, and
 *       {@link ValueConverter} chain — eliminating runtime config parsing and reflection.</li>
 * </ol>
 */
public final class JoinDagPlanner {

    private final ExtensionRegistry registry;

    public JoinDagPlanner(ExtensionRegistry registry) {
        this.registry = registry;
    }

    public CompiledCsvPlan compile(DomainRelationCatalog domain, ConsumerSpec consumer) {
        String baseCategory = consumer.baseCategory() != null ? consumer.baseCategory() : domain.baseCategory();
        String baseAlias = consumer.baseAlias() != null ? consumer.baseAlias() : domain.baseAlias();

        // 1. Merge global relations + consumer local overrides
        Map<String, RelationSpec> relationMap = new LinkedHashMap<>();
        for (RelationSpec rel : domain.relations()) {
            relationMap.put(rel.alias(), rel);
        }
        for (RelationSpec local : consumer.localRelations()) {
            relationMap.put(local.alias(), local);
        }

        // 2. Discover directly referenced aliases from columns (Dead-Join Pruning roots)
        Set<String> directlyNeeded = collectReferencedAliases(consumer.columns(), baseAlias, relationMap);

        // 3. DFS transitive closure + cycle detection + topological ordering
        List<String> topoAliases = new ArrayList<>();
        topoAliases.add(baseAlias); // slot 0 is always the driving base category
        Map<String, Integer> visitState = new HashMap<>(); // 1 = VISITING, 2 = VISITED
        visitState.put(baseAlias, 2);

        for (String alias : directlyNeeded) {
            if (!alias.equals(baseAlias)) {
                dfsTopo(alias, baseAlias, relationMap, visitState, topoAliases, new ArrayList<>());
            }
        }

        // 4. Assign compact integer slot indices
        Map<String, Integer> aliasToSlot = new LinkedHashMap<>();
        for (int i = 0; i < topoAliases.size(); i++) {
            aliasToSlot.put(topoAliases.get(i), i);
        }

        // 5. Compile active JoinSteps in topological order
        JoinStep[] joinSteps = new JoinStep[topoAliases.size() - 1];
        boolean hasExpand = false;
        for (int i = 1; i < topoAliases.size(); i++) {
            String alias = topoAliases.get(i);
            RelationSpec spec = relationMap.get(alias);
            JoinStep step = compileJoinStep(spec, i, aliasToSlot);
            joinSteps[i - 1] = step;
            if (step.isExpand()) {
                hasExpand = true;
            }
        }

        // 6. Compile all fixed CSV columns
        List<ColumnSpec> colSpecs = consumer.columns();
        CompiledColumn[] compiledColumns = new CompiledColumn[colSpecs.size()];
        String[] headers = new String[colSpecs.size()];
        for (int i = 0; i < colSpecs.size(); i++) {
            ColumnSpec colSpec = colSpecs.get(i);
            if (colSpec.header() == null || colSpec.header().isBlank()) {
                throw new IllegalArgumentException(
                        "Consumer '" + consumer.consumerId() + "' column #" + i + " is missing 'header'");
            }
            compiledColumns[i] = compileColumn(colSpec, aliasToSlot);
            headers[i] = colSpec.header();
        }

        Predicate<Map<String, Object>> baseFilter = (consumer.baseFilter() != null && !consumer.baseFilter().isBlank())
                ? SimpleExprEngine.compileRecordPredicate(consumer.baseFilter())
                : null;

        return new CompiledCsvPlan(
                consumer.consumerId(),
                baseCategory,
                baseAlias,
                baseFilter,
                consumer.fileName(),
                consumer.writeHeader(),
                topoAliases.size(),
                aliasToSlot,
                topoAliases,
                joinSteps,
                hasExpand,
                compiledColumns,
                headers
        );
    }

    private void dfsTopo(
            String alias,
            String baseAlias,
            Map<String, RelationSpec> relationMap,
            Map<String, Integer> visitState,
            List<String> topoOut,
            List<String> stack) {
        Integer state = visitState.get(alias);
        if (Integer.valueOf(2).equals(state)) {
            return;
        }
        if (Integer.valueOf(1).equals(state)) {
            stack.add(alias);
            throw new IllegalArgumentException(
                    "Circular relation dependency detected in Join DAG: " + String.join(" -> ", stack));
        }
        RelationSpec spec = relationMap.get(alias);
        if (spec == null) {
            throw new IllegalArgumentException(
                    "Unknown relation alias '" + alias + "' (baseAlias='" + baseAlias + "')");
        }
        visitState.put(alias, 1);
        stack.add(alias);
        for (String upstream : spec.upstreamAliases()) {
            if (!upstream.equals(baseAlias)) {
                dfsTopo(upstream, baseAlias, relationMap, visitState, topoOut, stack);
            }
        }
        stack.remove(stack.size() - 1);
        visitState.put(alias, 2);
        topoOut.add(alias);
    }

    private Set<String> collectReferencedAliases(
            List<ColumnSpec> columns, String baseAlias, Map<String, RelationSpec> relationMap) {
        Set<String> needed = new LinkedHashSet<>();
        needed.add(baseAlias);
        for (ColumnSpec col : columns) {
            if (col.ref() != null && !col.ref().isBlank()) {
                needed.add(extractAliasPrefix(col.ref()));
            }
            if (col.fromList() != null && !col.fromList().isBlank()) {
                needed.add(col.fromList());
            }
            for (String item : col.coalesce()) {
                needed.add(extractAliasPrefix(item));
            }
            if (col.expr() != null && !col.expr().isBlank()) {
                needed.addAll(SimpleExprEngine.extractReferencedAliases(col.expr()));
            }
            for (String arg : col.args()) {
                if (arg.startsWith("'") && arg.endsWith("'")) continue;
                String candidate = extractAliasPrefix(arg);
                if (candidate.equals(baseAlias) || relationMap.containsKey(candidate)) {
                    needed.add(candidate);
                }
            }
            for (String dep : col.dependsOn()) {
                needed.add(dep);
            }
        }
        return needed;
    }

    private JoinStep compileJoinStep(RelationSpec spec, int targetSlot, Map<String, Integer> aliasToSlot) {
        if (spec.isDerivedProvider()) {
            DerivedSlotProvider provider = registry.getSlotProvider(spec.provider());
            return new JoinStep.DerivedProviderStep(spec.alias(), provider, aliasToSlot, targetSlot);
        }

        Predicate<Map<String, Object>> filter = (spec.filter() != null && !spec.filter().isBlank())
                ? SimpleExprEngine.compileRecordPredicate(spec.filter())
                : null;
        Comparator<Map<String, Object>> comparator = JoinStep.parseSortComparator(spec.sortBy());

        if (spec.isSubListDerivation()) {
            int srcSlot = requireSlot(spec.fromSlot(), aliasToSlot);
            return new JoinStep.SubListDerivationStep(
                    spec.alias(), srcSlot, filter, comparator, spec.cardinality(), targetSlot);
        }

        int srcSlot = requireSlot(spec.from(), aliasToSlot);
        if (spec.sourceKeys().isEmpty() || spec.targetKeys().isEmpty()
                || spec.sourceKeys().size() != spec.targetKeys().size()) {
            throw new IllegalArgumentException(
                    "Relation '" + spec.alias() + "' must define matching sourceKey(s) and targetKey(s)");
        }
        if (spec.targetCategory() == null || spec.targetCategory().isBlank()) {
            throw new IllegalArgumentException("Relation '" + spec.alias() + "' missing targetCategory");
        }
        return new JoinStep.CategoryLookupStep(
                spec.alias(),
                srcSlot,
                spec.sourceKeys(),
                spec.targetCategory(),
                spec.targetKeys(),
                filter,
                comparator,
                spec.cardinality(),
                targetSlot
        );
    }

    private CompiledColumn compileColumn(ColumnSpec col, Map<String, Integer> aliasToSlot) {
        SlotValueExtractor extractor = buildExtractor(col, aliasToSlot);
        ValueConverter[] converters = new ValueConverter[col.converters().size()];
        for (int i = 0; i < col.converters().size(); i++) {
            converters[i] = registry.resolveConverter(col.converters().get(i));
        }
        return new CompiledColumn(col.header(), extractor, converters, col.defaultValue());
    }

    private SlotValueExtractor buildExtractor(ColumnSpec col, Map<String, Integer> aliasToSlot) {
        // Constant
        if (col.constant() != null) {
            return new ConstantExtractor(col.constant());
        }
        // L3 Java Function
        if (col.fn() != null && !col.fn().isBlank()) {
            ColumnFunction fn = registry.getFunction(col.fn());
            SlotValueExtractor[] argExtractors = new SlotValueExtractor[col.args().size()];
            for (int i = 0; i < col.args().size(); i++) {
                argExtractors[i] = compileArgExtractor(col.args().get(i), aliasToSlot);
            }
            return new FunctionSlotExtractor(fn, argExtractors, aliasToSlot);
        }
        // L2 Pre-compiled Expression
        if (col.expr() != null && !col.expr().isBlank()) {
            Function<Object[], Object> compiled = SimpleExprEngine.compileSlotExpression(col.expr(), aliasToSlot);
            return new ExprSlotExtractor(compiled);
        }
        // L1 Coalesce fallback chain
        if (!col.coalesce().isEmpty()) {
            SlotValueExtractor[] delegates = new SlotValueExtractor[col.coalesce().size()];
            for (int i = 0; i < col.coalesce().size(); i++) {
                delegates[i] = compileDirectRef(col.coalesce().get(i), aliasToSlot);
            }
            return new CoalesceExtractor(delegates);
        }
        // L1 List query (fromList or ref+agg)
        if ((col.fromList() != null && !col.fromList().isBlank())
                || (col.agg() != null && !col.agg().isBlank())) {
            String listAlias = (col.fromList() != null && !col.fromList().isBlank()) ? col.fromList() : col.ref();
            int listSlot = requireSlot(listAlias, aliasToSlot);
            Predicate<Map<String, Object>> filter = (col.filter() != null && !col.filter().isBlank())
                    ? SimpleExprEngine.compileRecordPredicate(col.filter())
                    : null;
            Comparator<Map<String, Object>> comparator = JoinStep.parseSortComparator(col.sortBy());
            return buildListQueryExtractor(listSlot, filter, comparator, col.pick(), col.agg());
        }
        // L1 Direct slot.attr projection
        if (col.ref() != null && !col.ref().isBlank()) {
            return compileDirectRef(col.ref(), aliasToSlot);
        }
        throw new IllegalArgumentException("Column '" + col.header() + "' has no extraction rule configured");
    }

    private SlotValueExtractor compileArgExtractor(String arg, Map<String, Integer> aliasToSlot) {
        if (arg.startsWith("'") && arg.endsWith("'") && arg.length() >= 2) {
            return new ConstantExtractor(arg.substring(1, arg.length() - 1));
        }
        if (arg.contains(".")) {
            return compileDirectRef(arg, aliasToSlot);
        }
        Integer slotIdx = aliasToSlot.get(arg);
        if (slotIdx != null) {
            return new RawSlotExtractor(slotIdx);
        }
        return new ConstantExtractor(arg);
    }

    private DirectSlotExtractor compileDirectRef(String ref, Map<String, Integer> aliasToSlot) {
        int dot = ref.indexOf('.');
        if (dot <= 0 || dot == ref.length() - 1) {
            throw new IllegalArgumentException("Expected 'alias.attr' syntax in ref, got: '" + ref + "'");
        }
        String alias = ref.substring(0, dot);
        String attr = ref.substring(dot + 1);
        int slotIdx = requireSlot(alias, aliasToSlot);
        return new DirectSlotExtractor(slotIdx, attr);
    }

    private ListQueryExtractor buildListQueryExtractor(
            int listSlot,
            Predicate<Map<String, Object>> filter,
            Comparator<Map<String, Object>> comparator,
            String pick,
            String agg) {
        if (agg == null || agg.isBlank()) {
            if (pick == null || pick.isBlank()) {
                throw new IllegalArgumentException("List query column requires either 'pick' or 'agg'");
            }
            return new ListQueryExtractor(
                    listSlot, filter, comparator, pick, ListQueryExtractor.AggOp.NONE, null, null);
        }
        int lp = agg.indexOf('(');
        int rp = agg.lastIndexOf(')');
        if (lp <= 0 || rp < lp) {
            throw new IllegalArgumentException("Invalid agg syntax (expected OP(attr)): " + agg);
        }
        String opName = agg.substring(0, lp).trim().toUpperCase();
        String inside = agg.substring(lp + 1, rp).trim();
        ListQueryExtractor.AggOp op = ListQueryExtractor.AggOp.valueOf(opName);
        if (op == ListQueryExtractor.AggOp.JOIN) {
            String[] parts = inside.split(",", 2);
            String attr = parts[0].trim();
            String delim = parts.length > 1 ? parts[1].trim() : "|";
            return new ListQueryExtractor(listSlot, filter, comparator, null, op, attr, delim);
        }
        return new ListQueryExtractor(listSlot, filter, comparator, null, op, inside, null);
    }

    private static String extractAliasPrefix(String ref) {
        int dot = ref.indexOf('.');
        return dot > 0 ? ref.substring(0, dot) : ref;
    }

    private static int requireSlot(String alias, Map<String, Integer> aliasToSlot) {
        Integer idx = aliasToSlot.get(alias);
        if (idx == null) {
            throw new IllegalArgumentException("Unresolved slot alias: '" + alias + "'");
        }
        return idx;
    }
}
