package com.demo.xmlconsumer.planner;

import com.demo.xmlconsumer.config.ConfigModels.JoinCardinality;
import com.demo.xmlconsumer.context.XmlDataContext;
import com.demo.xmlconsumer.expr.SimpleExprEngine;
import com.demo.xmlconsumer.spi.DerivedSlotProvider;
import com.demo.xmlconsumer.spi.RowView;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Pre-compiled Stage-1 Join DAG step operating on integer-indexed {@code Object[] slots}.
 */
public sealed interface JoinStep
        permits JoinStep.CategoryLookupStep, JoinStep.SubListDerivationStep, JoinStep.DerivedProviderStep {

    String alias();

    int targetSlot();

    boolean isExpand();

    /** Fast path for non-EXPAND steps: mutates {@code slots[targetSlot]} in place with zero frame copies. */
    void applyInPlace(XmlDataContext ctx, Object[] slots);

    /** General path for EXPAND steps: appends 1..N expanded frames (LEFT JOIN semantics on 0 match). */
    void applyExpand(XmlDataContext ctx, Object[] sourceFrame, List<Object[]> outFrames);

    // ---- Shared helper: deterministic filter & sort ----

    static Comparator<Map<String, Object>> parseSortComparator(String sortBy) {
        if (sortBy == null || sortBy.isBlank()) {
            return null;
        }
        String[] parts = sortBy.trim().split("\\s+");
        String attr = parts[0];
        boolean desc = parts.length > 1 && "DESC".equalsIgnoreCase(parts[1]);
        return (m1, m2) -> {
            Object v1 = m1 == null ? null : m1.get(attr);
            Object v2 = m2 == null ? null : m2.get(attr);
            if (v1 == null && v2 == null) return 0;
            if (v1 == null) return 1;  // nulls last
            if (v2 == null) return -1;
            BigDecimal d1 = SimpleExprEngine.toBigDecimal(v1);
            BigDecimal d2 = SimpleExprEngine.toBigDecimal(v2);
            int cmp = (d1 != null && d2 != null)
                    ? d1.compareTo(d2)
                    : v1.toString().compareTo(v2.toString());
            return desc ? -cmp : cmp;
        };
    }

    static List<Map<String, Object>> filterAndSort(
            List<Map<String, Object>> input,
            Predicate<Map<String, Object>> filter,
            Comparator<Map<String, Object>> comparator) {
        if (input == null || input.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> result = input;
        if (filter != null) {
            List<Map<String, Object>> filtered = null;
            for (Map<String, Object> rec : input) {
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
            result.sort(comparator);
        }
        return result;
    }

    // ---- 1. Category Lookup Join (single or composite key) ----

    final class CategoryLookupStep implements JoinStep {
        private final String alias;
        private final int sourceSlot;
        private final List<String> sourceKeys;
        private final String singleSourceKey;
        private final String targetCategory;
        private final List<String> targetKeys;
        private final String singleTargetKey;
        private final Predicate<Map<String, Object>> filter;
        private final Comparator<Map<String, Object>> comparator;
        private final JoinCardinality cardinality;
        private final int targetSlot;

        public CategoryLookupStep(
                String alias,
                int sourceSlot,
                List<String> sourceKeys,
                String targetCategory,
                List<String> targetKeys,
                Predicate<Map<String, Object>> filter,
                Comparator<Map<String, Object>> comparator,
                JoinCardinality cardinality,
                int targetSlot) {
            this.alias = alias;
            this.sourceSlot = sourceSlot;
            this.sourceKeys = sourceKeys;
            this.singleSourceKey = sourceKeys.size() == 1 ? sourceKeys.get(0) : null;
            this.targetCategory = targetCategory;
            this.targetKeys = targetKeys;
            this.singleTargetKey = targetKeys.size() == 1 ? targetKeys.get(0) : null;
            this.filter = filter;
            this.comparator = comparator;
            this.cardinality = cardinality;
            this.targetSlot = targetSlot;
        }

        @Override public String alias() { return alias; }
        @Override public int targetSlot() { return targetSlot; }
        @Override public boolean isExpand() { return cardinality == JoinCardinality.EXPAND; }

        private List<Map<String, Object>> lookupMatches(XmlDataContext ctx, Object[] slots) {
            Object parent = slots[sourceSlot];
            // Null short-circuit: broken upstream chain immediately skips lookup
            if (!(parent instanceof Map<?, ?> parentMap)) {
                return null;
            }
            List<Map<String, Object>> raw;
            if (singleSourceKey != null) {
                Object keyVal = parentMap.get(singleSourceKey);
                if (keyVal == null) return Collections.emptyList();
                raw = ctx.lookup(targetCategory, singleTargetKey, keyVal);
            } else {
                int len = sourceKeys.size();
                Object[] keyVals = new Object[len];
                for (int i = 0; i < len; i++) {
                    Object v = parentMap.get(sourceKeys.get(i));
                    if (v == null) return Collections.emptyList();
                    keyVals[i] = v;
                }
                raw = ctx.lookupComposite(targetCategory, targetKeys, keyVals);
            }
            return filterAndSort(raw, filter, comparator);
        }

        @Override
        public void applyInPlace(XmlDataContext ctx, Object[] slots) {
            List<Map<String, Object>> matched = lookupMatches(ctx, slots);
            if (matched == null) {
                slots[targetSlot] = null;
                return;
            }
            if (cardinality == JoinCardinality.LIST) {
                slots[targetSlot] = matched;
            } else {
                slots[targetSlot] = matched.isEmpty() ? null : matched.get(0);
            }
        }

        @Override
        public void applyExpand(XmlDataContext ctx, Object[] sourceFrame, List<Object[]> outFrames) {
            List<Map<String, Object>> matched = lookupMatches(ctx, sourceFrame);
            if (matched == null || matched.isEmpty()) {
                // LEFT JOIN semantics: keep parent row with null target slot
                Object[] copy = Arrays.copyOf(sourceFrame, sourceFrame.length);
                copy[targetSlot] = null;
                outFrames.add(copy);
                return;
            }
            for (Map<String, Object> rec : matched) {
                Object[] copy = Arrays.copyOf(sourceFrame, sourceFrame.length);
                copy[targetSlot] = rec;
                outFrames.add(copy);
            }
        }
    }

    // ---- 2. In-Memory Sublist Derivation (fromSlot) ----

    final class SubListDerivationStep implements JoinStep {
        private final String alias;
        private final int sourceSlot;
        private final Predicate<Map<String, Object>> filter;
        private final Comparator<Map<String, Object>> comparator;
        private final JoinCardinality cardinality;
        private final int targetSlot;

        public SubListDerivationStep(
                String alias,
                int sourceSlot,
                Predicate<Map<String, Object>> filter,
                Comparator<Map<String, Object>> comparator,
                JoinCardinality cardinality,
                int targetSlot) {
            this.alias = alias;
            this.sourceSlot = sourceSlot;
            this.filter = filter;
            this.comparator = comparator;
            this.cardinality = cardinality;
            this.targetSlot = targetSlot;
        }

        @Override public String alias() { return alias; }
        @Override public int targetSlot() { return targetSlot; }
        @Override public boolean isExpand() { return cardinality == JoinCardinality.EXPAND; }

        @SuppressWarnings("unchecked")
        private List<Map<String, Object>> derive(Object[] slots) {
            Object raw = slots[sourceSlot];
            if (!(raw instanceof List<?> list)) {
                return null;
            }
            return filterAndSort((List<Map<String, Object>>) list, filter, comparator);
        }

        @Override
        public void applyInPlace(XmlDataContext ctx, Object[] slots) {
            List<Map<String, Object>> derived = derive(slots);
            if (derived == null) {
                slots[targetSlot] = null;
                return;
            }
            if (cardinality == JoinCardinality.LIST) {
                slots[targetSlot] = derived;
            } else {
                slots[targetSlot] = derived.isEmpty() ? null : derived.get(0);
            }
        }

        @Override
        public void applyExpand(XmlDataContext ctx, Object[] sourceFrame, List<Object[]> outFrames) {
            List<Map<String, Object>> derived = derive(sourceFrame);
            if (derived == null || derived.isEmpty()) {
                Object[] copy = Arrays.copyOf(sourceFrame, sourceFrame.length);
                copy[targetSlot] = null;
                outFrames.add(copy);
                return;
            }
            for (Map<String, Object> rec : derived) {
                Object[] copy = Arrays.copyOf(sourceFrame, sourceFrame.length);
                copy[targetSlot] = rec;
                outFrames.add(copy);
            }
        }
    }

    // ---- 3. L4 Virtual Derived Slot Provider ----

    final class DerivedProviderStep implements JoinStep {
        private final String alias;
        private final DerivedSlotProvider provider;
        private final Map<String, Integer> aliasToSlot;
        private final int targetSlot;

        public DerivedProviderStep(
                String alias,
                DerivedSlotProvider provider,
                Map<String, Integer> aliasToSlot,
                int targetSlot) {
            this.alias = alias;
            this.provider = provider;
            this.aliasToSlot = aliasToSlot;
            this.targetSlot = targetSlot;
        }

        @Override public String alias() { return alias; }
        @Override public int targetSlot() { return targetSlot; }
        @Override public boolean isExpand() { return false; }

        @Override
        public void applyInPlace(XmlDataContext ctx, Object[] slots) {
            slots[targetSlot] = provider.compute(new RowView(slots, aliasToSlot), ctx);
        }

        @Override
        public void applyExpand(XmlDataContext ctx, Object[] sourceFrame, List<Object[]> outFrames) {
            applyInPlace(ctx, sourceFrame);
            outFrames.add(sourceFrame);
        }
    }
}
