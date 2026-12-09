package com.demo.xmlconsumerv2.planner;

import com.demo.xmlconsumerv2.config.ConfigModels.JoinCardinality;
import com.demo.xmlconsumerv2.config.ConfigModels.OnMultiplePolicy;
import com.demo.xmlconsumerv2.context.CanonicalKey;
import com.demo.xmlconsumerv2.context.IndexHandle;
import com.demo.xmlconsumerv2.context.IndexedDataContext;
import com.demo.xmlconsumerv2.engine.ExecutionMetrics;
import com.demo.xmlconsumerv2.schema.IndexedRow;
import com.demo.xmlconsumerv2.spi.DerivedSlotProvider;
import com.demo.xmlconsumerv2.spi.RowView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Pre-compiled Stage-1 Join DAG step operating on integer-indexed {@code Object[] slots}
 * with pre-bound {@link IndexHandle}s and pre-seeded {@code colIdx} array offsets.
 */
public sealed interface JoinStep
        permits JoinStep.CategoryLookupStep, JoinStep.SubListDerivationStep, JoinStep.DerivedProviderStep {

    String alias();

    int targetSlot();

    boolean isExpand();

    /** Canonical structural signature used by {@link SuperDagPlanner} for Cross-Consumer CSE. */
    String cseSignature();

    /** Binds a reusable {@link IndexHandle} once per {@link IndexedDataContext} before row iteration. */
    default IndexHandle bindHandle(IndexedDataContext ctx) {
        return null;
    }

    /** Fast path for non-EXPAND steps: mutates {@code slots[targetSlot]} in place. */
    void applyInPlace(IndexedDataContext ctx, IndexHandle boundHandle, Object[] slots, ExecutionMetrics metrics);

    /**
     * Zero-materialization streaming EXPAND helper: returns the matched records for the current
     * {@code slots} state so the engine can iterate over them in place without copying frames.
     */
    List<? extends Map<String, Object>> resolveExpandMatches(
            IndexedDataContext ctx, IndexHandle boundHandle, Object[] slots, ExecutionMetrics metrics);

    /** Clones this step onto a new Super-DAG slot topology. */
    JoinStep remapToSuperDag(int newTargetSlot, int[] localToSuperSlot, Map<String, Integer> superAliasToSlot);

    @SuppressWarnings("unchecked")
    static <R extends Map<String, Object>> List<R> filterAndSort(
            List<R> input,
            Predicate<Map<String, Object>> filter,
            Comparator<Map<String, Object>> comparator) {
        if (input == null || input.isEmpty()) {
            return Collections.emptyList();
        }
        List<R> result = input;
        if (filter != null) {
            List<R> filtered = null;
            for (R rec : input) {
                if (filter.test(rec)) {
                    if (filtered == null) filtered = new ArrayList<>(input.size());
                    filtered.add(rec);
                }
            }
            if (filtered == null) return Collections.emptyList();
            result = filtered;
        }
        if (comparator != null && result.size() > 1) {
            if (result == input) {
                result = new ArrayList<>(input);
            }
            ((List<Map<String, Object>>) (List<?>) result).sort(comparator);
        }
        return result;
    }

    static void enforceOnMultiple(
            String alias,
            List<?> matched,
            OnMultiplePolicy policy,
            ExecutionMetrics metrics) {
        if (matched.size() <= 1 || policy == OnMultiplePolicy.FIRST) {
            return;
        }
        if (policy == OnMultiplePolicy.WARN) {
            if (metrics != null) {
                metrics.recordAmbiguousFirstJoin(alias);
            }
        } else if (policy == OnMultiplePolicy.FAIL) {
            throw new IllegalStateException(
                    "Cardinality violation on FIRST relation '" + alias + "': matched "
                            + matched.size() + " records while onMultiple=FAIL");
        }
    }

    // ---- 1. Category Lookup Join (single or composite key, pre-bound IndexHandle) ----

    final class CategoryLookupStep implements JoinStep {
        private final String alias;
        private final int sourceSlot;
        private final String sourceCategory;
        private final List<String> sourceKeys;
        private final int[] sourceColIndices;
        private final String targetCategory;
        private final List<String> targetKeys;
        private final String filterExprRaw;
        private final String sortByRaw;
        private final Predicate<Map<String, Object>> filter;
        private final Comparator<Map<String, Object>> comparator;
        private final JoinCardinality cardinality;
        private final OnMultiplePolicy onMultiple;
        private final int targetSlot;
        private final String signature;

        public CategoryLookupStep(
                String alias,
                int sourceSlot,
                String sourceCategory,
                List<String> sourceKeys,
                int[] sourceColIndices,
                String targetCategory,
                List<String> targetKeys,
                String filterExprRaw,
                String sortByRaw,
                Predicate<Map<String, Object>> filter,
                Comparator<Map<String, Object>> comparator,
                JoinCardinality cardinality,
                OnMultiplePolicy onMultiple,
                int targetSlot) {
            this.alias = alias;
            this.sourceSlot = sourceSlot;
            this.sourceCategory = sourceCategory;
            this.sourceKeys = List.copyOf(sourceKeys);
            this.sourceColIndices = sourceColIndices;
            this.targetCategory = targetCategory;
            this.targetKeys = List.copyOf(targetKeys);
            this.filterExprRaw = filterExprRaw == null ? "" : filterExprRaw.trim();
            this.sortByRaw = sortByRaw == null ? "" : sortByRaw.trim();
            this.filter = filter;
            this.comparator = comparator;
            this.cardinality = cardinality;
            this.onMultiple = onMultiple;
            this.targetSlot = targetSlot;
            this.signature = "LOOKUP|src=" + sourceSlot
                    + "|sk=" + String.join(",", sourceKeys)
                    + "|tc=" + targetCategory
                    + "|tk=" + String.join(",", targetKeys)
                    + "|f=" + this.filterExprRaw
                    + "|s=" + this.sortByRaw
                    + "|c=" + cardinality
                    + "|m=" + onMultiple;
        }

        @Override public String alias() { return alias; }
        @Override public int targetSlot() { return targetSlot; }
        @Override public boolean isExpand() { return cardinality == JoinCardinality.EXPAND; }
        @Override public String cseSignature() { return signature; }

        public int sourceSlot() { return sourceSlot; }
        public List<String> sourceKeys() { return sourceKeys; }
        public String targetCategory() { return targetCategory; }
        public List<String> targetKeys() { return targetKeys; }

        @Override
        public IndexHandle bindHandle(IndexedDataContext ctx) {
            return ctx.bindIndex(targetCategory, targetKeys);
        }

        private List<IndexedRow> lookupMatches(
                IndexedDataContext ctx, IndexHandle handle, Object[] slots, ExecutionMetrics metrics) {
            Object parent = slots[sourceSlot];
            if (parent == null) {
                return null; // Broken upstream chain short-circuit
            }
            IndexHandle activeHandle = handle != null ? handle : ctx.bindIndex(targetCategory, targetKeys);
            List<IndexedRow> raw;
            if (sourceKeys.size() == 1) {
                Object keyVal = readField(parent, sourceCategory, sourceColIndices[0], sourceKeys.get(0));
                String norm = CanonicalKey.normalizeSingle(keyVal);
                if (norm == null) {
                    if (metrics != null) metrics.recordJoinMiss(alias);
                    return Collections.emptyList();
                }
                raw = activeHandle.lookupSingle(norm);
            } else {
                int len = sourceKeys.size();
                String[] normParts = new String[len];
                for (int i = 0; i < len; i++) {
                    Object v = readField(parent, sourceCategory, sourceColIndices[i], sourceKeys.get(i));
                    String norm = CanonicalKey.normalizeSingle(v);
                    if (norm == null) {
                        if (metrics != null) metrics.recordJoinMiss(alias);
                        return Collections.emptyList();
                    }
                    normParts[i] = norm;
                }
                raw = activeHandle.lookupComposite(normParts);
            }
            List<IndexedRow> matched = filterAndSort(raw, filter, comparator);
            if (metrics != null) {
                if (matched.isEmpty()) {
                    metrics.recordJoinMiss(alias);
                } else {
                    metrics.recordJoinHit(alias);
                }
            }
            return matched;
        }

        private static Object readField(Object parent, String expectedCat, int colIdx, String attr) {
            if (parent instanceof IndexedRow ir) {
                return ir.getPreseeded(expectedCat, colIdx, attr);
            }
            if (parent instanceof Map<?, ?> map) {
                return map.get(attr);
            }
            return null;
        }

        @Override
        public void applyInPlace(
                IndexedDataContext ctx, IndexHandle boundHandle, Object[] slots, ExecutionMetrics metrics) {
            List<IndexedRow> matched = lookupMatches(ctx, boundHandle, slots, metrics);
            if (matched == null) {
                slots[targetSlot] = null;
                return;
            }
            if (cardinality == JoinCardinality.LIST) {
                slots[targetSlot] = matched;
            } else {
                enforceOnMultiple(alias, matched, onMultiple, metrics);
                slots[targetSlot] = matched.isEmpty() ? null : matched.get(0);
            }
        }

        @Override
        public List<? extends Map<String, Object>> resolveExpandMatches(
                IndexedDataContext ctx, IndexHandle boundHandle, Object[] slots, ExecutionMetrics metrics) {
            List<IndexedRow> matched = lookupMatches(ctx, boundHandle, slots, metrics);
            return matched == null ? Collections.emptyList() : matched;
        }

        @Override
        public JoinStep remapToSuperDag(
                int newTargetSlot, int[] localToSuperSlot, Map<String, Integer> superAliasToSlot) {
            return new CategoryLookupStep(
                    alias, localToSuperSlot[sourceSlot], sourceCategory, sourceKeys, sourceColIndices,
                    targetCategory, targetKeys, filterExprRaw, sortByRaw, filter, comparator,
                    cardinality, onMultiple, newTargetSlot);
        }
    }

    // ---- 2. In-Memory Sublist Derivation (fromSlot) ----

    final class SubListDerivationStep implements JoinStep {
        private final String alias;
        private final int sourceSlot;
        private final String filterExprRaw;
        private final String sortByRaw;
        private final Predicate<Map<String, Object>> filter;
        private final Comparator<Map<String, Object>> comparator;
        private final JoinCardinality cardinality;
        private final OnMultiplePolicy onMultiple;
        private final int targetSlot;
        private final String signature;

        public SubListDerivationStep(
                String alias,
                int sourceSlot,
                String filterExprRaw,
                String sortByRaw,
                Predicate<Map<String, Object>> filter,
                Comparator<Map<String, Object>> comparator,
                JoinCardinality cardinality,
                OnMultiplePolicy onMultiple,
                int targetSlot) {
            this.alias = alias;
            this.sourceSlot = sourceSlot;
            this.filterExprRaw = filterExprRaw == null ? "" : filterExprRaw.trim();
            this.sortByRaw = sortByRaw == null ? "" : sortByRaw.trim();
            this.filter = filter;
            this.comparator = comparator;
            this.cardinality = cardinality;
            this.onMultiple = onMultiple;
            this.targetSlot = targetSlot;
            this.signature = "SUBLIST|src=" + sourceSlot
                    + "|f=" + this.filterExprRaw
                    + "|s=" + this.sortByRaw
                    + "|c=" + cardinality
                    + "|m=" + onMultiple;
        }

        @Override public String alias() { return alias; }
        @Override public int targetSlot() { return targetSlot; }
        @Override public boolean isExpand() { return cardinality == JoinCardinality.EXPAND; }
        @Override public String cseSignature() { return signature; }
        public int sourceSlot() { return sourceSlot; }

        @SuppressWarnings("unchecked")
        private List<Map<String, Object>> derive(Object[] slots) {
            Object raw = slots[sourceSlot];
            if (!(raw instanceof List<?> list)) {
                return null;
            }
            return filterAndSort((List<Map<String, Object>>) list, filter, comparator);
        }

        @Override
        public void applyInPlace(
                IndexedDataContext ctx, IndexHandle boundHandle, Object[] slots, ExecutionMetrics metrics) {
            List<Map<String, Object>> derived = derive(slots);
            if (derived == null) {
                slots[targetSlot] = null;
                return;
            }
            if (cardinality == JoinCardinality.LIST) {
                slots[targetSlot] = derived;
            } else {
                enforceOnMultiple(alias, derived, onMultiple, metrics);
                slots[targetSlot] = derived.isEmpty() ? null : derived.get(0);
            }
        }

        @Override
        public List<? extends Map<String, Object>> resolveExpandMatches(
                IndexedDataContext ctx, IndexHandle boundHandle, Object[] slots, ExecutionMetrics metrics) {
            List<Map<String, Object>> derived = derive(slots);
            return derived == null ? Collections.emptyList() : derived;
        }

        @Override
        public JoinStep remapToSuperDag(
                int newTargetSlot, int[] localToSuperSlot, Map<String, Integer> superAliasToSlot) {
            return new SubListDerivationStep(
                    alias, localToSuperSlot[sourceSlot], filterExprRaw, sortByRaw,
                    filter, comparator, cardinality, onMultiple, newTargetSlot);
        }
    }

    // ---- 3. L4 Virtual Derived Slot Provider ----

    final class DerivedProviderStep implements JoinStep {
        private final String alias;
        private final String providerName;
        private final DerivedSlotProvider provider;
        private final List<String> dependsOnAliases;
        private final int[] dependencySlots;
        private final Map<String, Integer> viewAliasMap;
        private final int targetSlot;
        private final String signature;

        public DerivedProviderStep(
                String alias,
                String providerName,
                DerivedSlotProvider provider,
                List<String> dependsOnAliases,
                int[] dependencySlots,
                Map<String, Integer> viewAliasMap,
                int targetSlot) {
            this.alias = alias;
            this.providerName = providerName;
            this.provider = provider;
            this.dependsOnAliases = List.copyOf(dependsOnAliases);
            this.dependencySlots = dependencySlots;
            this.viewAliasMap = Map.copyOf(viewAliasMap);
            this.targetSlot = targetSlot;
            StringBuilder sb = new StringBuilder("PROVIDER|").append(providerName).append("|deps=");
            for (int i = 0; i < dependsOnAliases.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(dependsOnAliases.get(i)).append('@').append(dependencySlots[i]);
            }
            this.signature = sb.toString();
        }

        @Override public String alias() { return alias; }
        @Override public int targetSlot() { return targetSlot; }
        @Override public boolean isExpand() { return false; }
        @Override public String cseSignature() { return signature; }
        public String providerName() { return providerName; }

        @Override
        public void applyInPlace(
                IndexedDataContext ctx, IndexHandle boundHandle, Object[] slots, ExecutionMetrics metrics) {
            slots[targetSlot] = provider.compute(new RowView(slots, viewAliasMap), ctx);
        }

        @Override
        public List<? extends Map<String, Object>> resolveExpandMatches(
                IndexedDataContext ctx, IndexHandle boundHandle, Object[] slots, ExecutionMetrics metrics) {
            applyInPlace(ctx, boundHandle, slots, metrics);
            return Collections.emptyList();
        }

        @Override
        public JoinStep remapToSuperDag(
                int newTargetSlot, int[] localToSuperSlot, Map<String, Integer> superAliasToSlot) {
            int[] remappedDeps = new int[dependencySlots.length];
            java.util.LinkedHashMap<String, Integer> localViewToSuper = new java.util.LinkedHashMap<>();
            for (Map.Entry<String, Integer> e : viewAliasMap.entrySet()) {
                localViewToSuper.put(e.getKey(), localToSuperSlot[e.getValue()]);
            }
            for (int i = 0; i < dependencySlots.length; i++) {
                remappedDeps[i] = localToSuperSlot[dependencySlots[i]];
            }
            return new DerivedProviderStep(
                    alias, providerName, provider, dependsOnAliases, remappedDeps, localViewToSuper, newTargetSlot);
        }
    }
}
