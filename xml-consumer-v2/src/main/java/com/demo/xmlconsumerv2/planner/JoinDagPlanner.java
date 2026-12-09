package com.demo.xmlconsumerv2.planner;

import com.demo.xmlconsumerv2.config.ConfigModels.ColumnSpec;
import com.demo.xmlconsumerv2.config.ConfigModels.ConsumerSpec;
import com.demo.xmlconsumerv2.config.ConfigModels.DomainRelationCatalog;
import com.demo.xmlconsumerv2.config.ConfigModels.JoinCardinality;
import com.demo.xmlconsumerv2.config.ConfigModels.RelationSpec;
import com.demo.xmlconsumerv2.expr.TypedExprEngine;
import com.demo.xmlconsumerv2.planner.SlotValueExtractor.CoalesceExtractor;
import com.demo.xmlconsumerv2.planner.SlotValueExtractor.ConstantExtractor;
import com.demo.xmlconsumerv2.planner.SlotValueExtractor.DirectSlotExtractor;
import com.demo.xmlconsumerv2.planner.SlotValueExtractor.ExprSlotExtractor;
import com.demo.xmlconsumerv2.planner.SlotValueExtractor.FunctionSlotExtractor;
import com.demo.xmlconsumerv2.planner.SlotValueExtractor.ListQueryExtractor;
import com.demo.xmlconsumerv2.planner.SlotValueExtractor.RawSlotExtractor;
import com.demo.xmlconsumerv2.schema.FieldType;
import com.demo.xmlconsumerv2.schema.SourceSchemaCatalog;
import com.demo.xmlconsumerv2.spi.ColumnFunction;
import com.demo.xmlconsumerv2.spi.DerivedSlotProvider;
import com.demo.xmlconsumerv2.spi.ExtensionRegistry;
import com.demo.xmlconsumerv2.spi.ValueConverter;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Compiles {@link ConsumerSpec}s into immutable {@link CompiledCsvPlan}s with full compile-time
 * contract enforcement:
 * <ul>
 *   <li>Source schema category &amp; field validation ({@link SourceSchemaCatalog}).</li>
 *   <li>Static {@link SlotKind} ({@code RECORD} vs {@code LIST}) type checking across joins, expressions, and columns.</li>
 *   <li>Duplicate CSV header, {@code expectedColumnCount}, and ambiguous multi-rule column checks.</li>
 *   <li>Cycle detection, Dead-Join Pruning, and Parallel-Branch Multi-EXPAND Chasm-Trap prevention.</li>
 *   <li>Optional Whole-Stage Java Bytecode Generation via {@link BytecodeProjectorCompiler}.</li>
 * </ul>
 */
public final class JoinDagPlanner {

    private final ExtensionRegistry registry;
    private final SourceSchemaCatalog schemaCatalog;
    private final boolean enableBytecodeCodegen;

    public JoinDagPlanner(ExtensionRegistry registry) {
        this(registry, SourceSchemaCatalog.permissive(), true);
    }

    public JoinDagPlanner(ExtensionRegistry registry, SourceSchemaCatalog schemaCatalog) {
        this(registry, schemaCatalog, true);
    }

    public JoinDagPlanner(
            ExtensionRegistry registry,
            SourceSchemaCatalog schemaCatalog,
            boolean enableBytecodeCodegen) {
        this.registry = registry;
        this.schemaCatalog = schemaCatalog == null ? SourceSchemaCatalog.permissive() : schemaCatalog;
        this.enableBytecodeCodegen = enableBytecodeCodegen;
    }

    public SourceSchemaCatalog schemaCatalog() {
        return schemaCatalog;
    }

    public boolean isBytecodeCodegenEnabled() {
        return enableBytecodeCodegen;
    }

    public CompiledCsvPlan compile(DomainRelationCatalog domain, ConsumerSpec consumer) {
        CompiledCsvPlan raw = compileWithoutCodegen(domain, consumer);
        if (!enableBytecodeCodegen) {
            return raw;
        }
        return raw.withProjector(BytecodeProjectorCompiler.compileSingle(raw.columns()));
    }

    /**
     * Batch-compiles multiple consumer specs, sharing a single in-memory {@code javac} compilation pass
     * for all generated {@link RowProjector} bytecode classes.
     */
    public List<CompiledCsvPlan> compileAll(DomainRelationCatalog domain, List<ConsumerSpec> consumers) {
        List<CompiledCsvPlan> rawPlans = new ArrayList<>(consumers.size());
        List<CompiledColumn[]> layouts = new ArrayList<>(consumers.size());
        for (ConsumerSpec spec : consumers) {
            CompiledCsvPlan plan = compileWithoutCodegen(domain, spec);
            rawPlans.add(plan);
            layouts.add(plan.columns());
        }
        if (!enableBytecodeCodegen || rawPlans.isEmpty()) {
            return rawPlans;
        }
        List<RowProjector> projectors = BytecodeProjectorCompiler.compileBatch(layouts);
        List<CompiledCsvPlan> out = new ArrayList<>(rawPlans.size());
        for (int i = 0; i < rawPlans.size(); i++) {
            out.add(rawPlans.get(i).withProjector(projectors.get(i)));
        }
        return out;
    }

    public CompiledCsvPlan compileWithoutCodegen(DomainRelationCatalog domain, ConsumerSpec consumer) {
        String cid = consumer.consumerId();
        String baseCategory = consumer.baseCategory() != null ? consumer.baseCategory() : domain.baseCategory();
        String baseAlias = consumer.baseAlias() != null ? consumer.baseAlias() : domain.baseAlias();
        schemaCatalog.validateCategory(baseCategory, "consumer '" + cid + "' baseCategory");

        List<ColumnSpec> colSpecs = consumer.columns();
        if (colSpecs.isEmpty()) {
            throw new IllegalArgumentException("Consumer '" + cid + "' must define at least 1 column");
        }
        if (consumer.expectedColumnCount() != null && consumer.expectedColumnCount() != colSpecs.size()) {
            throw new IllegalArgumentException(
                    "Consumer '" + cid + "' expectedColumnCount=" + consumer.expectedColumnCount()
                            + " violated: actual column count is " + colSpecs.size());
        }

        // 1. Merge global relations + consumer local overrides
        Map<String, RelationSpec> relationMap = new LinkedHashMap<>();
        for (RelationSpec rel : domain.relations()) {
            relationMap.put(rel.alias(), rel);
        }
        for (RelationSpec local : consumer.localRelations()) {
            relationMap.put(local.alias(), local);
        }

        // 2. Discover directly referenced aliases from columns (Dead-Join Pruning roots)
        Set<String> directlyNeeded = collectReferencedAliases(colSpecs, baseAlias, relationMap);

        // 3. DFS transitive closure + cycle detection + topological ordering
        List<String> topoAliases = new ArrayList<>();
        topoAliases.add(baseAlias);
        Map<String, Integer> visitState = new HashMap<>();
        visitState.put(baseAlias, 2);

        for (String alias : directlyNeeded) {
            if (!alias.equals(baseAlias)) {
                dfsTopo(alias, baseAlias, relationMap, visitState, topoAliases, new ArrayList<>());
            }
        }

        // 4. Assign compact integer slot indices and initialize static type metadata
        Map<String, Integer> aliasToSlot = new LinkedHashMap<>();
        for (int i = 0; i < topoAliases.size(); i++) {
            aliasToSlot.put(topoAliases.get(i), i);
        }

        Map<String, SlotKind> slotKinds = new LinkedHashMap<>();
        Map<String, String> slotCategories = new LinkedHashMap<>();
        Map<String, Set<String>> derivedFields = new LinkedHashMap<>();
        slotKinds.put(baseAlias, SlotKind.RECORD);
        slotCategories.put(baseAlias, baseCategory);

        // 5. Compile active JoinSteps in topological order with static SlotKind & Schema checks
        JoinStep[] joinSteps = new JoinStep[topoAliases.size() - 1];
        List<String> expandAliases = new ArrayList<>();
        for (int i = 1; i < topoAliases.size(); i++) {
            String alias = topoAliases.get(i);
            RelationSpec spec = relationMap.get(alias);
            JoinStep step = compileJoinStep(
                    cid, spec, i, aliasToSlot, slotKinds, slotCategories, derivedFields);
            joinSteps[i - 1] = step;
            if (step.isExpand()) {
                expandAliases.add(alias);
            }
        }

        // 6. Guard against parallel-branch cartesian EXPAND (Chasm Trap)
        if (expandAliases.size() > 1 && !consumer.allowCartesianExpand()) {
            validateLinearExpandLineage(cid, expandAliases, relationMap);
        }

        // 7. Compile all fixed CSV columns + duplicate header & rule ambiguity checks
        CompiledColumn[] compiledColumns = new CompiledColumn[colSpecs.size()];
        String[] headers = new String[colSpecs.size()];
        Set<String> seenHeaders = new HashSet<>(colSpecs.size() * 2);
        for (int i = 0; i < colSpecs.size(); i++) {
            ColumnSpec colSpec = colSpecs.get(i);
            String header = colSpec.header();
            if (header == null || header.isBlank()) {
                throw new IllegalArgumentException(
                        "Consumer '" + cid + "' column #" + i + " is missing 'header'");
            }
            if (!seenHeaders.add(header)) {
                throw new IllegalArgumentException(
                        "Consumer '" + cid + "' defines duplicate column header: '" + header + "'");
            }
            compiledColumns[i] = compileColumn(
                    cid, colSpec, aliasToSlot, slotKinds, slotCategories, derivedFields);
            headers[i] = header;
        }

        Predicate<Map<String, Object>> baseFilter = (consumer.baseFilter() != null && !consumer.baseFilter().isBlank())
                ? TypedExprEngine.compileRecordPredicate(consumer.baseFilter(), baseAlias, baseCategory, schemaCatalog)
                : null;

        return new CompiledCsvPlan(
                consumer,
                baseCategory,
                baseAlias,
                baseFilter,
                topoAliases.size(),
                aliasToSlot,
                slotKinds,
                slotCategories,
                topoAliases,
                joinSteps,
                !expandAliases.isEmpty(),
                compiledColumns,
                headers,
                RowProjector.INTERPRETED
        );
    }

    private void validateLinearExpandLineage(
            String consumerId, List<String> expandAliases, Map<String, RelationSpec> relationMap) {
        // In topological order, every subsequent EXPAND must transitively depend on the previous EXPAND
        for (int i = 1; i < expandAliases.size(); i++) {
            String prev = expandAliases.get(i - 1);
            String curr = expandAliases.get(i);
            if (!dependsTransitivelyOn(curr, prev, relationMap, new HashSet<>())) {
                throw new IllegalArgumentException(
                        "Parallel-branch cartesian EXPAND (Chasm Trap) detected in consumer '" + consumerId
                                + "' between '" + prev + "' and '" + curr
                                + "'. Set allowCartesianExpand=true only if cross-join expansion is intentional.");
            }
        }
    }

    private boolean dependsTransitivelyOn(
            String current, String targetAncestor, Map<String, RelationSpec> relationMap, Set<String> visited) {
        if (!visited.add(current)) {
            return false;
        }
        RelationSpec spec = relationMap.get(current);
        if (spec == null) {
            return false;
        }
        for (String up : spec.upstreamAliases()) {
            if (up.equals(targetAncestor) || dependsTransitivelyOn(up, targetAncestor, relationMap, visited)) {
                return true;
            }
        }
        return false;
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
                needed.addAll(TypedExprEngine.extractReferencedAliases(col.expr()));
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

    private JoinStep compileJoinStep(
            String consumerId,
            RelationSpec spec,
            int targetSlot,
            Map<String, Integer> aliasToSlot,
            Map<String, SlotKind> slotKinds,
            Map<String, String> slotCategories,
            Map<String, Set<String>> derivedFields) {
        String alias = spec.alias();
        String location = "consumer '" + consumerId + "' relation '" + alias + "'";

        if (spec.isDerivedProvider()) {
            DerivedSlotProvider provider = registry.getSlotProvider(spec.provider());
            int[] depSlots = new int[spec.dependsOn().size()];
            for (int i = 0; i < spec.dependsOn().size(); i++) {
                depSlots[i] = requireSlot(spec.dependsOn().get(i), aliasToSlot);
            }
            slotKinds.put(alias, SlotKind.RECORD);
            derivedFields.put(alias, new LinkedHashSet<>(spec.producedFields()));
            return new JoinStep.DerivedProviderStep(
                    alias, spec.provider(), provider, spec.dependsOn(), depSlots, aliasToSlot, targetSlot);
        }

        SlotKind producedKind = (spec.cardinality() == JoinCardinality.LIST) ? SlotKind.LIST : SlotKind.RECORD;

        if (spec.isSubListDerivation()) {
            int srcSlot = requireSlot(spec.fromSlot(), aliasToSlot);
            if (slotKinds.get(spec.fromSlot()) != SlotKind.LIST) {
                throw new IllegalArgumentException(
                        "Invalid fromSlot '" + spec.fromSlot() + "' at " + location
                                + ": source slot must have cardinality=LIST, got RECORD");
            }
            String inheritedCategory = slotCategories.get(spec.fromSlot());
            Predicate<Map<String, Object>> filter = (spec.filter() != null && !spec.filter().isBlank())
                    ? TypedExprEngine.compileRecordPredicate(spec.filter(), alias, inheritedCategory, schemaCatalog)
                    : null;
            Comparator<Map<String, Object>> comparator =
                    SortCompiler.compileComparator(spec.sortBy(), inheritedCategory, schemaCatalog, location);

            slotKinds.put(alias, producedKind);
            if (inheritedCategory != null) {
                slotCategories.put(alias, inheritedCategory);
            }
            return new JoinStep.SubListDerivationStep(
                    alias, srcSlot, spec.filter(), spec.sortBy(), filter, comparator,
                    spec.cardinality(), spec.onMultiple(), targetSlot);
        }

        if (spec.from() == null || spec.from().isBlank()) {
            throw new IllegalArgumentException("Relation '" + alias + "' missing 'from' alias at " + location);
        }
        int srcSlot = requireSlot(spec.from(), aliasToSlot);
        if (slotKinds.get(spec.from()) != SlotKind.RECORD) {
            throw new IllegalArgumentException(
                    "Invalid 'from' alias '" + spec.from() + "' at " + location
                            + ": cannot lookup directly from a LIST slot (use fromSlot or FIRST/EXPAND upstream)");
        }
        if (spec.sourceKeys().isEmpty() || spec.targetKeys().isEmpty()
                || spec.sourceKeys().size() != spec.targetKeys().size()) {
            throw new IllegalArgumentException(
                    "Relation '" + alias + "' must define matching sourceKey(s) and targetKey(s)");
        }
        if (spec.targetCategory() == null || spec.targetCategory().isBlank()) {
            throw new IllegalArgumentException("Relation '" + alias + "' missing targetCategory");
        }

        String sourceCategory = slotCategories.get(spec.from());
        int[] srcColIndices = new int[spec.sourceKeys().size()];
        for (int i = 0; i < spec.sourceKeys().size(); i++) {
            String sk = spec.sourceKeys().get(i);
            validateSlotField(spec.from(), sk, sourceCategory, derivedFields, location + " sourceKey");
            srcColIndices[i] = schemaCatalog.preseededColumnIndex(sourceCategory, sk);
        }

        String targetCat = spec.targetCategory();
        schemaCatalog.validateCategory(targetCat, location + " targetCategory");
        for (String tk : spec.targetKeys()) {
            schemaCatalog.validateField(targetCat, tk, location + " targetKey");
        }

        Predicate<Map<String, Object>> filter = (spec.filter() != null && !spec.filter().isBlank())
                ? TypedExprEngine.compileRecordPredicate(spec.filter(), alias, targetCat, schemaCatalog)
                : null;
        Comparator<Map<String, Object>> comparator =
                SortCompiler.compileComparator(spec.sortBy(), targetCat, schemaCatalog, location);

        slotKinds.put(alias, producedKind);
        slotCategories.put(alias, targetCat);

        return new JoinStep.CategoryLookupStep(
                alias, srcSlot, sourceCategory, spec.sourceKeys(), srcColIndices,
                targetCat, spec.targetKeys(), spec.filter(), spec.sortBy(),
                filter, comparator, spec.cardinality(), spec.onMultiple(), targetSlot);
    }

    private CompiledColumn compileColumn(
            String consumerId,
            ColumnSpec col,
            Map<String, Integer> aliasToSlot,
            Map<String, SlotKind> slotKinds,
            Map<String, String> slotCategories,
            Map<String, Set<String>> derivedFields) {
        validateSingleExtractionRule(consumerId, col);
        SlotValueExtractor extractor = buildExtractor(
                consumerId, col, aliasToSlot, slotKinds, slotCategories, derivedFields);
        ValueConverter[] converters = new ValueConverter[col.converters().size()];
        for (int i = 0; i < col.converters().size(); i++) {
            converters[i] = registry.resolveConverter(col.converters().get(i));
        }
        return new CompiledColumn(col.header(), extractor, converters, col.defaultValue(), col.blankAsNull());
    }

    private void validateSingleExtractionRule(String consumerId, ColumnSpec col) {
        int rules = 0;
        if (col.constant() != null) rules++;
        if (col.fn() != null && !col.fn().isBlank()) rules++;
        if (col.expr() != null && !col.expr().isBlank()) rules++;
        if (!col.coalesce().isEmpty()) rules++;
        boolean isListQuery = (col.fromList() != null && !col.fromList().isBlank())
                || (col.agg() != null && !col.agg().isBlank());
        if (isListQuery) rules++;
        if (!isListQuery && col.ref() != null && !col.ref().isBlank()) rules++;

        if (rules == 0) {
            throw new IllegalArgumentException(
                    "Consumer '" + consumerId + "' column '" + col.header() + "' has no extraction rule configured");
        }
        if (rules > 1) {
            throw new IllegalArgumentException(
                    "Consumer '" + consumerId + "' column '" + col.header()
                            + "' configures multiple mutually-exclusive extraction rules");
        }
    }

    private SlotValueExtractor buildExtractor(
            String consumerId,
            ColumnSpec col,
            Map<String, Integer> aliasToSlot,
            Map<String, SlotKind> slotKinds,
            Map<String, String> slotCategories,
            Map<String, Set<String>> derivedFields) {
        String location = "consumer '" + consumerId + "' column '" + col.header() + "'";

        if (col.constant() != null) {
            return new ConstantExtractor(col.constant());
        }
        if (col.fn() != null && !col.fn().isBlank()) {
            ColumnFunction fn = registry.getFunction(col.fn());
            SlotValueExtractor[] argExtractors = new SlotValueExtractor[col.args().size()];
            for (int i = 0; i < col.args().size(); i++) {
                argExtractors[i] = compileArgExtractor(
                        col.args().get(i), aliasToSlot, slotKinds, slotCategories, derivedFields, location);
            }
            return new FunctionSlotExtractor(col.fn(), fn, argExtractors, aliasToSlot);
        }
        if (col.expr() != null && !col.expr().isBlank()) {
            Function<Object[], Object> compiled = TypedExprEngine.compileSlotExpression(
                    col.expr(), aliasToSlot, slotKinds, slotCategories, derivedFields, schemaCatalog);
            return new ExprSlotExtractor(
                    col.expr(), compiled, aliasToSlot, slotKinds, slotCategories, derivedFields);
        }
        if (!col.coalesce().isEmpty()) {
            SlotValueExtractor[] delegates = new SlotValueExtractor[col.coalesce().size()];
            for (int i = 0; i < col.coalesce().size(); i++) {
                delegates[i] = compileDirectRef(
                        col.coalesce().get(i), aliasToSlot, slotKinds, slotCategories, derivedFields, location);
            }
            return new CoalesceExtractor(delegates);
        }
        if ((col.fromList() != null && !col.fromList().isBlank())
                || (col.agg() != null && !col.agg().isBlank())) {
            String listAlias = (col.fromList() != null && !col.fromList().isBlank()) ? col.fromList() : col.ref();
            int listSlot = requireSlot(listAlias, aliasToSlot);
            if (slotKinds.get(listAlias) != SlotKind.LIST) {
                throw new IllegalArgumentException(
                        "Invalid list query target '" + listAlias + "' at " + location
                                + ": slot must have cardinality=LIST, got RECORD");
            }
            String listCategory = slotCategories.get(listAlias);
            Predicate<Map<String, Object>> filter = (col.filter() != null && !col.filter().isBlank())
                    ? TypedExprEngine.compileRecordPredicate(col.filter(), listAlias, listCategory, schemaCatalog)
                    : null;
            Comparator<Map<String, Object>> comparator =
                    SortCompiler.compileComparator(col.sortBy(), listCategory, schemaCatalog, location);
            return buildListQueryExtractor(
                    listSlot, listCategory, col.filter(), col.sortBy(),
                    filter, comparator, col.pick(), col.agg(), location);
        }
        return compileDirectRef(
                col.ref(), aliasToSlot, slotKinds, slotCategories, derivedFields, location);
    }

    private SlotValueExtractor compileArgExtractor(
            String arg,
            Map<String, Integer> aliasToSlot,
            Map<String, SlotKind> slotKinds,
            Map<String, String> slotCategories,
            Map<String, Set<String>> derivedFields,
            String location) {
        if (arg.startsWith("'") && arg.endsWith("'") && arg.length() >= 2) {
            return new ConstantExtractor(arg.substring(1, arg.length() - 1));
        }
        if (arg.contains(".")) {
            return compileDirectRef(arg, aliasToSlot, slotKinds, slotCategories, derivedFields, location);
        }
        Integer slotIdx = aliasToSlot.get(arg);
        if (slotIdx != null) {
            return new RawSlotExtractor(slotIdx);
        }
        return new ConstantExtractor(arg);
    }

    private DirectSlotExtractor compileDirectRef(
            String ref,
            Map<String, Integer> aliasToSlot,
            Map<String, SlotKind> slotKinds,
            Map<String, String> slotCategories,
            Map<String, Set<String>> derivedFields,
            String location) {
        int dot = ref.indexOf('.');
        if (dot <= 0 || dot == ref.length() - 1) {
            throw new IllegalArgumentException("Expected 'alias.attr' syntax in ref at " + location + ", got: '" + ref + "'");
        }
        String alias = ref.substring(0, dot);
        String attr = ref.substring(dot + 1);
        int slotIdx = requireSlot(alias, aliasToSlot);
        if (slotKinds.get(alias) != SlotKind.RECORD) {
            throw new IllegalArgumentException(
                    "Cannot project '" + ref + "' directly at " + location
                            + " because '" + alias + "' is a LIST slot (use fromList/fromSlot instead)");
        }
        String category = slotCategories.get(alias);
        validateSlotField(alias, attr, category, derivedFields, location);
        int preseededColIdx = schemaCatalog.preseededColumnIndex(category, attr);
        return new DirectSlotExtractor(slotIdx, category, preseededColIdx, attr);
    }

    private void validateSlotField(
            String alias,
            String attr,
            String category,
            Map<String, Set<String>> derivedFields,
            String location) {
        if (category != null) {
            schemaCatalog.validateField(category, attr, location);
        } else if (derivedFields.containsKey(alias)) {
            Set<String> produced = derivedFields.get(alias);
            if (!produced.isEmpty() && !produced.contains(attr)) {
                throw new IllegalArgumentException(
                        "Unknown derived field '" + alias + "." + attr + "' at " + location
                                + " (declared producedFields: " + produced + ")");
            }
        }
    }

    private ListQueryExtractor buildListQueryExtractor(
            int listSlot,
            String listCategory,
            String filterRaw,
            String sortRaw,
            Predicate<Map<String, Object>> filter,
            Comparator<Map<String, Object>> comparator,
            String pick,
            String agg,
            String location) {
        if (agg == null || agg.isBlank()) {
            if (pick == null || pick.isBlank()) {
                throw new IllegalArgumentException("List query column requires either 'pick' or 'agg' at " + location);
            }
            FieldType pickType = schemaCatalog.validateField(listCategory, pick, location + " pick");
            int colIdx = schemaCatalog.preseededColumnIndex(listCategory, pick);
            return new ListQueryExtractor(
                    listSlot, listCategory, filterRaw, sortRaw, filter, comparator,
                    pick, colIdx, pickType, ListQueryExtractor.AggOp.NONE, null);
        }
        int lp = agg.indexOf('(');
        int rp = agg.lastIndexOf(')');
        if (lp <= 0 || rp < lp) {
            throw new IllegalArgumentException("Invalid agg syntax (expected OP(attr)) at " + location + ": " + agg);
        }
        String opName = agg.substring(0, lp).trim().toUpperCase();
        String inside = agg.substring(lp + 1, rp).trim();
        ListQueryExtractor.AggOp op = ListQueryExtractor.AggOp.valueOf(opName);
        if (op == ListQueryExtractor.AggOp.COUNT) {
            if (!inside.isEmpty() && !"*".equals(inside)) {
                schemaCatalog.validateField(listCategory, inside, location + " agg");
            }
            return new ListQueryExtractor(
                    listSlot, listCategory, filterRaw, sortRaw, filter, comparator,
                    null, -1, FieldType.INTEGER, op, null);
        }
        if (op == ListQueryExtractor.AggOp.JOIN) {
            String[] parts = inside.split(",", 2);
            String attr = parts[0].trim();
            if (attr.isEmpty()) {
                throw new IllegalArgumentException("JOIN(attr, delim) missing attr at " + location);
            }
            FieldType ft = schemaCatalog.validateField(listCategory, attr, location + " agg");
            int colIdx = schemaCatalog.preseededColumnIndex(listCategory, attr);
            String delim = parts.length > 1 ? parts[1].trim() : "|";
            return new ListQueryExtractor(
                    listSlot, listCategory, filterRaw, sortRaw, filter, comparator,
                    attr, colIdx, ft, op, delim);
        }
        if (inside.isEmpty()) {
            throw new IllegalArgumentException(op + "(attr) requires target attribute name at " + location);
        }
        FieldType ft = schemaCatalog.validateField(listCategory, inside, location + " agg");
        int colIdx = schemaCatalog.preseededColumnIndex(listCategory, inside);
        return new ListQueryExtractor(
                listSlot, listCategory, filterRaw, sortRaw, filter, comparator,
                inside, colIdx, ft, op, null);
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
