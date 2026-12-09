package com.demo.xmlconsumerv2.spi;

import com.demo.xmlconsumerv2.context.IndexedDataContext;

import java.util.Map;

/**
 * L4 Escape Hatch: virtual derived slot provider participating in BOTH single-consumer Join DAGs
 * and the cross-consumer Merged Super-DAG (computed ONCE per driving row across all consumers!).
 */
@FunctionalInterface
public interface DerivedSlotProvider {
    Map<String, Object> compute(RowView row, IndexedDataContext ctx);
}
