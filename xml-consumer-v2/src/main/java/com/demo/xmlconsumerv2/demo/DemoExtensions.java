package com.demo.xmlconsumerv2.demo;

import com.demo.xmlconsumerv2.context.IndexedDataContext;
import com.demo.xmlconsumerv2.expr.TypedExprEngine;
import com.demo.xmlconsumerv2.spi.ExtensionRegistry;
import com.demo.xmlconsumerv2.spi.RowView;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Sample L3 ({@code ColumnFunction}) and L4 ({@code DerivedSlotProvider}) Java extensions,
 * preserving 100% of V1's business logic while benefiting from V2's Cross-Consumer Super-DAG
 * deduplication and unmodifiable {@link RowView} thread safety.
 */
public final class DemoExtensions {

    private final AtomicInteger riskProviderInvocations = new AtomicInteger(0);

    public ExtensionRegistry buildRegistry() {
        ExtensionRegistry registry = new ExtensionRegistry();

        // L3 Escape Hatch: Single-column Java function that also queries ClassMeta outside the Join DAG
        registry.registerFunction("resolveAuditTag", (RowView row, IndexedDataContext ctx, List<Object> args) -> {
            List<Map<String, Object>> metas = ctx.getCategory("ClassMeta");
            String batchId = metas.isEmpty() ? "NO_BATCH" : String.valueOf(metas.get(0).get("batchId"));
            String a1 = !args.isEmpty() && args.get(0) != null ? args.get(0).toString().trim() : "NULL_A";
            String z = args.size() > 1 && args.get(1) != null && !args.get(1).toString().isEmpty()
                    ? args.get(1).toString()
                    : "UNLINKED";
            return batchId + ":" + a1 + ":" + z;
        });

        // L4 Escape Hatch: Virtual derived slot executing ONCE per ClassA row across ALL consumers in Super-DAG!
        registry.registerSlotProvider("calc_risk_bundle", (RowView row, IndexedDataContext ctx) -> {
            riskProviderInvocations.incrementAndGet();

            List<Map<String, Object>> bList = row.getList("b_list");
            Map<String, Object> cRec = row.getRecord("c");
            Map<String, Object> dRec = row.getRecord("d");

            int score = 10 + bList.size() * 5;
            String reason;
            if (bList.isEmpty()) {
                score += 80;
                reason = "MISSING_B";
            } else if (cRec == null) {
                score += 40;
                reason = "MISSING_C";
            } else if (dRec == null) {
                score += 25;
                reason = "MISSING_D";
            } else {
                BigDecimal dScore = TypedExprEngine.toBigDecimal(dRec.get("dScore"));
                if (dScore != null) {
                    score += dScore.intValue();
                }
                reason = "FULL_CHAIN";
            }

            String grade = score >= 80 ? "HIGH" : (score >= 45 ? "MEDIUM" : "LOW");
            return Map.of(
                    "score", String.valueOf(score),
                    "grade", grade,
                    "reason", reason
            );
        });

        return registry;
    }

    public int getRiskProviderInvocations() {
        return riskProviderInvocations.get();
    }

    public void resetCounters() {
        riskProviderInvocations.set(0);
    }
}
