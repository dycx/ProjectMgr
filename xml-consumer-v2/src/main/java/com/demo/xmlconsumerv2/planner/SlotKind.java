package com.demo.xmlconsumerv2.planner;

/**
 * Static compile-time slot cardinality type used to catch {@code RECORD} vs {@code LIST}
 * configuration mismatches at startup instead of silently producing empty CSV columns at runtime.
 */
public enum SlotKind {
    /** Holds a single {@code IndexedRow} / {@code Map<String, Object>} (or {@code null}). */
    RECORD,
    /** Holds a {@code List<IndexedRow>} (or {@code null} / empty list). */
    LIST
}
