package com.demo.xmlconsumerv2.engine;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Thread-safe runtime observability metrics tracking join hit/miss rates, ambiguous 1:1 warnings,
 * FIELD_FALLBACK occurrences, DLQ skipped rows, and Cross-Consumer Super-DAG CSE savings.
 */
public final class ExecutionMetrics {

    private final ConcurrentHashMap<String, LongAdder> joinHits = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, LongAdder> joinMisses = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, LongAdder> ambiguousFirstWarnings = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, LongAdder> fieldFallbacks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, LongAdder> skippedDlqRows = new ConcurrentHashMap<>();

    public void recordJoinHit(String alias) {
        joinHits.computeIfAbsent(alias, k -> new LongAdder()).increment();
    }

    public void recordJoinMiss(String alias) {
        joinMisses.computeIfAbsent(alias, k -> new LongAdder()).increment();
    }

    public void recordAmbiguousFirstJoin(String alias) {
        ambiguousFirstWarnings.computeIfAbsent(alias, k -> new LongAdder()).increment();
    }

    public void recordFieldFallback(String consumerId, String header) {
        fieldFallbacks.computeIfAbsent(consumerId + "." + header, k -> new LongAdder()).increment();
    }

    public void recordSkippedRow(String consumerId) {
        skippedDlqRows.computeIfAbsent(consumerId, k -> new LongAdder()).increment();
    }

    public long getAmbiguousWarnings(String alias) {
        LongAdder adder = ambiguousFirstWarnings.get(alias);
        return adder == null ? 0L : adder.sum();
    }

    public long getFieldFallbackCount(String consumerId, String header) {
        LongAdder adder = fieldFallbacks.get(consumerId + "." + header);
        return adder == null ? 0L : adder.sum();
    }

    public long getTotalFieldFallbacks() {
        return fieldFallbacks.values().stream().mapToLong(LongAdder::sum).sum();
    }

    public long getSkippedRows(String consumerId) {
        LongAdder adder = skippedDlqRows.get(consumerId);
        return adder == null ? 0L : adder.sum();
    }

    public Map<String, Double> joinMissRates() {
        Map<String, Double> rates = new LinkedHashMap<>();
        for (String alias : joinMisses.keySet()) {
            long misses = joinMisses.get(alias).sum();
            long hits = joinHits.getOrDefault(alias, new LongAdder()).sum();
            long total = hits + misses;
            if (total > 0) {
                rates.put(alias, (double) misses / total);
            }
        }
        for (String alias : joinHits.keySet()) {
            rates.putIfAbsent(alias, 0.0);
        }
        return Collections.unmodifiableMap(rates);
    }
}
