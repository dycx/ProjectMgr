package com.demo.xmlconsumer.planner;

import com.demo.xmlconsumer.context.XmlDataContext;
import com.demo.xmlconsumer.expr.SimpleExprEngine;
import com.demo.xmlconsumer.spi.ColumnFunction;
import com.demo.xmlconsumer.spi.RowView;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Strategy interface for Stage-2 column value extraction from a resolved {@code Object[] slots} frame.
 */
@FunctionalInterface
public interface SlotValueExtractor {

    Object extract(Object[] slots, XmlDataContext ctx);

    /** L1: O(1) direct read of {@code slots[slotIndex].get(attrName)}. */
    record DirectSlotExtractor(int slotIndex, String attrName) implements SlotValueExtractor {
        @Override
        public Object extract(Object[] slots, XmlDataContext ctx) {
            Object node = slots[slotIndex];
            if (node instanceof Map<?, ?> map) {
                return map.get(attrName);
            }
            return null;
        }
    }

    /** L1: Returns the first non-null, non-empty value across an ordered fallback chain. */
    record CoalesceExtractor(SlotValueExtractor[] delegates) implements SlotValueExtractor {
        @Override
        public Object extract(Object[] slots, XmlDataContext ctx) {
            for (SlotValueExtractor delegate : delegates) {
                Object val = delegate.extract(slots, ctx);
                if (val != null && !(val instanceof String s && s.isEmpty())) {
                    return val;
                }
            }
            return null;
        }
    }

    /** L1: Query over a LIST slot — filter, optional sort, then either pick an attribute or aggregate. */
    final class ListQueryExtractor implements SlotValueExtractor {
        public enum AggOp { NONE, COUNT, SUM, AVG, MAX, MIN, JOIN }

        private final int listSlotIndex;
        private final Predicate<Map<String, Object>> filter;
        private final Comparator<Map<String, Object>> comparator;
        private final String pickAttr;
        private final AggOp aggOp;
        private final String aggAttr;
        private final String joinDelim;

        public ListQueryExtractor(
                int listSlotIndex,
                Predicate<Map<String, Object>> filter,
                Comparator<Map<String, Object>> comparator,
                String pickAttr,
                AggOp aggOp,
                String aggAttr,
                String joinDelim) {
            this.listSlotIndex = listSlotIndex;
            this.filter = filter;
            this.comparator = comparator;
            this.pickAttr = pickAttr;
            this.aggOp = aggOp;
            this.aggAttr = aggAttr;
            this.joinDelim = joinDelim;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Object extract(Object[] slots, XmlDataContext ctx) {
            Object raw = slots[listSlotIndex];
            if (!(raw instanceof List<?> list)) {
                return null;
            }
            List<Map<String, Object>> matched = JoinStep.filterAndSort(
                    (List<Map<String, Object>>) list, filter, comparator);

            if (aggOp == AggOp.NONE) {
                if (matched.isEmpty()) return null;
                return matched.get(0).get(pickAttr);
            }
            return switch (aggOp) {
                case COUNT -> matched.size();
                case SUM -> {
                    if (matched.isEmpty()) yield BigDecimal.ZERO;
                    BigDecimal sum = BigDecimal.ZERO;
                    boolean any = false;
                    for (Map<String, Object> rec : matched) {
                        BigDecimal d = SimpleExprEngine.toBigDecimal(rec.get(aggAttr));
                        if (d != null) {
                            sum = sum.add(d);
                            any = true;
                        }
                    }
                    yield any ? sum : BigDecimal.ZERO;
                }
                case AVG -> {
                    BigDecimal sum = BigDecimal.ZERO;
                    int cnt = 0;
                    for (Map<String, Object> rec : matched) {
                        BigDecimal d = SimpleExprEngine.toBigDecimal(rec.get(aggAttr));
                        if (d != null) {
                            sum = sum.add(d);
                            cnt++;
                        }
                    }
                    yield cnt == 0 ? null : sum.divide(BigDecimal.valueOf(cnt), MathContext.DECIMAL64);
                }
                case MAX -> {
                    BigDecimal best = null;
                    for (Map<String, Object> rec : matched) {
                        BigDecimal d = SimpleExprEngine.toBigDecimal(rec.get(aggAttr));
                        if (d != null && (best == null || d.compareTo(best) > 0)) {
                            best = d;
                        }
                    }
                    yield best;
                }
                case MIN -> {
                    BigDecimal best = null;
                    for (Map<String, Object> rec : matched) {
                        BigDecimal d = SimpleExprEngine.toBigDecimal(rec.get(aggAttr));
                        if (d != null && (best == null || d.compareTo(best) < 0)) {
                            best = d;
                        }
                    }
                    yield best;
                }
                case JOIN -> {
                    if (matched.isEmpty()) yield null;
                    StringBuilder sb = new StringBuilder();
                    for (Map<String, Object> rec : matched) {
                        Object v = rec.get(aggAttr);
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
    }

    /** L2: Pre-compiled AST expression evaluated against {@code Object[] slots}. */
    record ExprSlotExtractor(Function<Object[], Object> compiledExpr) implements SlotValueExtractor {
        @Override
        public Object extract(Object[] slots, XmlDataContext ctx) {
            return compiledExpr.apply(slots);
        }
    }

    /** L3: Custom Java {@link ColumnFunction} escape hatch with pre-compiled argument extractors. */
    record FunctionSlotExtractor(
            ColumnFunction function,
            SlotValueExtractor[] argExtractors,
            Map<String, Integer> aliasToSlot) implements SlotValueExtractor {
        @Override
        public Object extract(Object[] slots, XmlDataContext ctx) {
            List<Object> evaluatedArgs = new ArrayList<>(argExtractors.length);
            for (SlotValueExtractor argExt : argExtractors) {
                evaluatedArgs.add(argExt.extract(slots, ctx));
            }
            return function.apply(new RowView(slots, aliasToSlot), ctx, evaluatedArgs);
        }
    }

    /** Constant literal value. */
    record ConstantExtractor(Object constant) implements SlotValueExtractor {
        @Override
        public Object extract(Object[] slots, XmlDataContext ctx) {
            return constant;
        }
    }

    /** Raw slot reference (passes an entire Map or List slot as an argument to an L3 function). */
    record RawSlotExtractor(int slotIndex) implements SlotValueExtractor {
        @Override
        public Object extract(Object[] slots, XmlDataContext ctx) {
            return slots[slotIndex];
        }
    }
}
