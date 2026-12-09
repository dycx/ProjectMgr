package com.demo.xmlconsumerv2.planner;

import com.demo.xmlconsumerv2.context.IndexedDataContext;
import com.demo.xmlconsumerv2.expr.TypedExprEngine;
import com.demo.xmlconsumerv2.schema.FieldType;
import com.demo.xmlconsumerv2.schema.IndexedRow;
import com.demo.xmlconsumerv2.schema.SourceSchemaCatalog;
import com.demo.xmlconsumerv2.spi.ColumnFunction;
import com.demo.xmlconsumerv2.spi.RowView;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Strategy interface for Stage-2 column value extraction from a resolved {@code Object[] slots} frame.
 *
 * <p>V2 enhancements:</p>
 * <ul>
 *   <li>{@link DirectSlotExtractor} reads {@link IndexedRow} via pre-seeded integer {@code colIdx}
 *       and exposes metadata for Whole-Stage Java Bytecode Generation.</li>
 *   <li>{@link ListQueryExtractor} treats broken upstream chains ({@code slot == null}) uniformly
 *       with empty lists so {@code COUNT()} and {@code SUM()} never drift between {@code 0} and {@code ""},
 *       and supports both numeric and string/date {@code MAX}/{@code MIN}.</li>
 *   <li>Every extractor supports {@link #remapToSuperDag} and {@link #cseSignature()} so
 *       {@link SuperDagPlanner} can deduplicate expensive list aggregations/expressions across 50 consumers.</li>
 * </ul>
 */
public interface SlotValueExtractor {

    Object extract(Object[] slots, IndexedDataContext ctx);

    SlotValueExtractor remapToSuperDag(
            int[] localToSuperSlot,
            Map<String, Integer> localAliasToSlot,
            SourceSchemaCatalog schemaCatalog);

    /** Non-null if this extractor is an expensive pure computation eligible for Cross-Consumer CSE. */
    default String cseSignature() {
        return null;
    }

    /**
     * L1: O(1) direct read of {@code ((IndexedRow) slots[slotIndex]).get(colIdx)} backed by a
     * JLS 17.5 thread-safe immutable {@link SchemaBinding} inline cache (covers both static
     * schema fields and dynamic prefix fields with zero HashMap lookup in the hot loop).
     */
    final class DirectSlotExtractor implements SlotValueExtractor {
        private record SchemaBinding(com.demo.xmlconsumerv2.schema.CategorySchema schema, int colIdx) {}

        private final int slotIndex;
        private final String expectedCategory;
        private final int preseededColIdx;
        private final String attrName;
        private SchemaBinding cachedBinding;

        public DirectSlotExtractor(
                int slotIndex,
                String expectedCategory,
                int preseededColIdx,
                String attrName) {
            this.slotIndex = slotIndex;
            this.expectedCategory = expectedCategory;
            this.preseededColIdx = preseededColIdx;
            this.attrName = attrName;
        }

        public int slotIndex() { return slotIndex; }
        public String expectedCategory() { return expectedCategory; }
        public int preseededColIdx() { return preseededColIdx; }
        public String attrName() { return attrName; }

        public Object extractFromNode(Object node) {
            if (node == null) {
                return null;
            }
            if (node instanceof IndexedRow ir) {
                com.demo.xmlconsumerv2.schema.CategorySchema s = ir.schema();
                SchemaBinding b = this.cachedBinding;
                if (b != null && b.schema == s) {
                    return ir.get(b.colIdx);
                }
                return resolveAndCache(ir, s);
            }
            if (node instanceof Map<?, ?> map) {
                return map.get(attrName);
            }
            return null;
        }

        private Object resolveAndCache(IndexedRow ir, com.demo.xmlconsumerv2.schema.CategorySchema s) {
            int idx = (preseededColIdx >= 0 && expectedCategory != null && expectedCategory.equals(s.categoryName()))
                    ? preseededColIdx
                    : s.indexOf(attrName);
            this.cachedBinding = new SchemaBinding(s, idx);
            return ir.get(idx);
        }

        @Override
        public Object extract(Object[] slots, IndexedDataContext ctx) {
            return extractFromNode(slots[slotIndex]);
        }

        @Override
        public SlotValueExtractor remapToSuperDag(
                int[] localToSuperSlot,
                Map<String, Integer> localAliasToSlot,
                SourceSchemaCatalog schemaCatalog) {
            return new DirectSlotExtractor(
                    localToSuperSlot[slotIndex], expectedCategory, preseededColIdx, attrName);
        }
    }

    /** L1: Returns the first non-null, non-empty value across an ordered fallback chain. */
    record CoalesceExtractor(SlotValueExtractor[] delegates) implements SlotValueExtractor {
        @Override
        public Object extract(Object[] slots, IndexedDataContext ctx) {
            for (SlotValueExtractor delegate : delegates) {
                Object val = delegate.extract(slots, ctx);
                if (val != null && !(val instanceof String s && s.isEmpty())) {
                    return val;
                }
            }
            return null;
        }

        @Override
        public SlotValueExtractor remapToSuperDag(
                int[] localToSuperSlot,
                Map<String, Integer> localAliasToSlot,
                SourceSchemaCatalog schemaCatalog) {
            SlotValueExtractor[] mapped = new SlotValueExtractor[delegates.length];
            for (int i = 0; i < delegates.length; i++) {
                mapped[i] = delegates[i].remapToSuperDag(localToSuperSlot, localAliasToSlot, schemaCatalog);
            }
            return new CoalesceExtractor(mapped);
        }
    }

    /** L1: Query over a LIST slot — filter, optional multi-key sort, then pick or aggregate. */
    final class ListQueryExtractor implements SlotValueExtractor {
        public enum AggOp { NONE, COUNT, SUM, AVG, MAX, MIN, JOIN }

        private final int listSlotIndex;
        private final String targetCategory;
        private final String filterRaw;
        private final String sortRaw;
        private final Predicate<Map<String, Object>> filter;
        private final Comparator<Map<String, Object>> comparator;
        private final String targetAttr;
        private final int preseededColIdx;
        private final FieldType attrType;
        private final AggOp aggOp;
        private final String joinDelim;
        private final String signature;

        public ListQueryExtractor(
                int listSlotIndex,
                String targetCategory,
                String filterRaw,
                String sortRaw,
                Predicate<Map<String, Object>> filter,
                Comparator<Map<String, Object>> comparator,
                String targetAttr,
                int preseededColIdx,
                FieldType attrType,
                AggOp aggOp,
                String joinDelim) {
            this.listSlotIndex = listSlotIndex;
            this.targetCategory = targetCategory;
            this.filterRaw = filterRaw == null ? "" : filterRaw.trim();
            this.sortRaw = sortRaw == null ? "" : sortRaw.trim();
            this.filter = filter;
            this.comparator = comparator;
            this.targetAttr = targetAttr;
            this.preseededColIdx = preseededColIdx;
            this.attrType = attrType == null ? FieldType.ANY : attrType;
            this.aggOp = aggOp;
            this.joinDelim = joinDelim;
            this.signature = "LISTQ|slot=" + listSlotIndex
                    + "|f=" + this.filterRaw
                    + "|s=" + this.sortRaw
                    + "|op=" + aggOp
                    + "|a=" + (targetAttr == null ? "" : targetAttr)
                    + "|d=" + (joinDelim == null ? "" : joinDelim);
        }

        @Override
        public String cseSignature() {
            return signature;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Object extract(Object[] slots, IndexedDataContext ctx) {
            Object raw = slots[listSlotIndex];
            List<Map<String, Object>> baseList = (raw instanceof List<?> l)
                    ? (List<Map<String, Object>>) l
                    : Collections.emptyList();
            List<Map<String, Object>> matched = baseList.isEmpty()
                    ? Collections.emptyList()
                    : JoinStep.filterAndSort(baseList, filter, comparator);

            if (aggOp == AggOp.NONE) {
                if (matched.isEmpty()) return null;
                return readField(matched.get(0));
            }
            return switch (aggOp) {
                case COUNT -> matched.size();
                case SUM -> {
                    if (matched.isEmpty()) yield BigDecimal.ZERO;
                    BigDecimal sum = BigDecimal.ZERO;
                    for (Map<String, Object> rec : matched) {
                        Object v = readField(rec);
                        if (v != null && !(v instanceof String s && s.trim().isEmpty())) {
                            BigDecimal d = TypedExprEngine.toBigDecimalStrict(v);
                            if (d != null) {
                                sum = sum.add(d);
                            }
                        }
                    }
                    yield sum;
                }
                case AVG -> {
                    BigDecimal sum = BigDecimal.ZERO;
                    int cnt = 0;
                    for (Map<String, Object> rec : matched) {
                        Object v = readField(rec);
                        if (v != null && !(v instanceof String s && s.trim().isEmpty())) {
                            BigDecimal d = TypedExprEngine.toBigDecimalStrict(v);
                            if (d != null) {
                                sum = sum.add(d);
                                cnt++;
                            }
                        }
                    }
                    yield cnt == 0 ? null : sum.divide(BigDecimal.valueOf(cnt), MathContext.DECIMAL64);
                }
                case MAX -> {
                    Object best = null;
                    for (Map<String, Object> rec : matched) {
                        Object v = readField(rec);
                        if (v != null && !(v instanceof String s && s.isEmpty())) {
                            if (best == null || TypedExprEngine.compareValues(v, best, attrType) > 0) {
                                best = v;
                            }
                        }
                    }
                    yield best;
                }
                case MIN -> {
                    Object best = null;
                    for (Map<String, Object> rec : matched) {
                        Object v = readField(rec);
                        if (v != null && !(v instanceof String s && s.isEmpty())) {
                            if (best == null || TypedExprEngine.compareValues(v, best, attrType) < 0) {
                                best = v;
                            }
                        }
                    }
                    yield best;
                }
                case JOIN -> {
                    if (matched.isEmpty()) yield null;
                    StringBuilder sb = new StringBuilder();
                    for (Map<String, Object> rec : matched) {
                        Object v = readField(rec);
                        if (v != null && !v.toString().isEmpty()) {
                            if (sb.length() > 0) sb.append(joinDelim);
                            sb.append(v);
                        }
                    }
                    yield sb.length() == 0 ? null : sb.toString();
                }
                default -> null;
            };
        }

        private Object readField(Map<String, Object> rec) {
            if (rec instanceof IndexedRow ir) {
                return ir.getPreseeded(targetCategory, preseededColIdx, targetAttr);
            }
            return rec.get(targetAttr);
        }

        @Override
        public SlotValueExtractor remapToSuperDag(
                int[] localToSuperSlot,
                Map<String, Integer> localAliasToSlot,
                SourceSchemaCatalog schemaCatalog) {
            return new ListQueryExtractor(
                    localToSuperSlot[listSlotIndex], targetCategory, filterRaw, sortRaw,
                    filter, comparator, targetAttr, preseededColIdx, attrType, aggOp, joinDelim);
        }
    }

    /** L2: Pre-compiled AST expression evaluated against {@code Object[] slots}. */
    final class ExprSlotExtractor implements SlotValueExtractor {
        private final String rawExpression;
        private final Function<Object[], Object> compiledExpr;
        private final Map<String, SlotKind> slotKinds;
        private final Map<String, String> slotCategories;
        private final Map<String, Set<String>> derivedFields;
        private final String signature;

        public ExprSlotExtractor(
                String rawExpression,
                Function<Object[], Object> compiledExpr,
                Map<String, Integer> aliasToSlot,
                Map<String, SlotKind> slotKinds,
                Map<String, String> slotCategories,
                Map<String, Set<String>> derivedFields) {
            this.rawExpression = rawExpression;
            this.compiledExpr = compiledExpr;
            this.slotKinds = Map.copyOf(slotKinds);
            this.slotCategories = Map.copyOf(slotCategories);
            this.derivedFields = Map.copyOf(derivedFields);
            StringBuilder sig = new StringBuilder("EXPR|").append(rawExpression.trim()).append('|');
            for (String alias : TypedExprEngine.extractReferencedAliases(rawExpression)) {
                sig.append(alias).append('@').append(aliasToSlot.get(alias)).append(',');
            }
            this.signature = sig.toString();
        }

        @Override
        public String cseSignature() {
            return signature;
        }

        @Override
        public Object extract(Object[] slots, IndexedDataContext ctx) {
            return compiledExpr.apply(slots);
        }

        @Override
        public SlotValueExtractor remapToSuperDag(
                int[] localToSuperSlot,
                Map<String, Integer> localAliasToSlot,
                SourceSchemaCatalog schemaCatalog) {
            Map<String, Integer> remappedAliases = new LinkedHashMap<>();
            for (Map.Entry<String, Integer> e : localAliasToSlot.entrySet()) {
                remappedAliases.put(e.getKey(), localToSuperSlot[e.getValue()]);
            }
            Function<Object[], Object> recompiled = TypedExprEngine.compileSlotExpression(
                    rawExpression, remappedAliases, slotKinds, slotCategories, derivedFields, schemaCatalog);
            return new ExprSlotExtractor(
                    rawExpression, recompiled, remappedAliases, slotKinds, slotCategories, derivedFields);
        }
    }

    /** L3: Custom Java {@link ColumnFunction} escape hatch with reusable pre-sized arg array view. */
    final class FunctionSlotExtractor implements SlotValueExtractor {
        private final String fnName;
        private final ColumnFunction function;
        private final SlotValueExtractor[] argExtractors;
        private final Map<String, Integer> aliasToSlot;

        public FunctionSlotExtractor(
                String fnName,
                ColumnFunction function,
                SlotValueExtractor[] argExtractors,
                Map<String, Integer> aliasToSlot) {
            this.fnName = fnName;
            this.function = function;
            this.argExtractors = argExtractors;
            this.aliasToSlot = Map.copyOf(aliasToSlot);
        }

        @Override
        public Object extract(Object[] slots, IndexedDataContext ctx) {
            Object[] evalArr = new Object[argExtractors.length];
            for (int i = 0; i < argExtractors.length; i++) {
                evalArr[i] = argExtractors[i].extract(slots, ctx);
            }
            return function.apply(new RowView(slots, aliasToSlot), ctx, Arrays.asList(evalArr));
        }

        @Override
        public SlotValueExtractor remapToSuperDag(
                int[] localToSuperSlot,
                Map<String, Integer> localAliasToSlot,
                SourceSchemaCatalog schemaCatalog) {
            SlotValueExtractor[] mappedArgs = new SlotValueExtractor[argExtractors.length];
            for (int i = 0; i < argExtractors.length; i++) {
                mappedArgs[i] = argExtractors[i].remapToSuperDag(localToSuperSlot, localAliasToSlot, schemaCatalog);
            }
            Map<String, Integer> remappedAliases = new LinkedHashMap<>();
            for (Map.Entry<String, Integer> e : aliasToSlot.entrySet()) {
                remappedAliases.put(e.getKey(), localToSuperSlot[e.getValue()]);
            }
            return new FunctionSlotExtractor(fnName, function, mappedArgs, remappedAliases);
        }
    }

    /** Constant literal value. */
    record ConstantExtractor(Object constant) implements SlotValueExtractor {
        @Override
        public Object extract(Object[] slots, IndexedDataContext ctx) {
            return constant;
        }

        @Override
        public SlotValueExtractor remapToSuperDag(
                int[] localToSuperSlot,
                Map<String, Integer> localAliasToSlot,
                SourceSchemaCatalog schemaCatalog) {
            return this;
        }
    }

    /** Raw slot reference (passes an entire read-only IndexedRow or List slot to an L3 function). */
    record RawSlotExtractor(int slotIndex) implements SlotValueExtractor {
        @Override
        public Object extract(Object[] slots, IndexedDataContext ctx) {
            Object raw = slots[slotIndex];
            if (raw instanceof List<?> list) {
                return Collections.unmodifiableList(list);
            }
            return raw;
        }

        @Override
        public SlotValueExtractor remapToSuperDag(
                int[] localToSuperSlot,
                Map<String, Integer> localAliasToSlot,
                SourceSchemaCatalog schemaCatalog) {
            return new RawSlotExtractor(localToSuperSlot[slotIndex]);
        }
    }

    /** Reads a pre-computed value from the Super-DAG's per-row {@code Object[] sharedValues} CSE buffer. */
    record SharedCseSlotExtractor(int sharedValueIndex, ThreadLocal<Object[]> sharedBufferRef)
            implements SlotValueExtractor {
        @Override
        public Object extract(Object[] slots, IndexedDataContext ctx) {
            Object[] buf = sharedBufferRef.get();
            return buf == null ? null : buf[sharedValueIndex];
        }

        @Override
        public SlotValueExtractor remapToSuperDag(
                int[] localToSuperSlot,
                Map<String, Integer> localAliasToSlot,
                SourceSchemaCatalog schemaCatalog) {
            return this;
        }
    }
}
