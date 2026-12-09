package com.demo.xmlconsumer.spi;

import com.demo.xmlconsumer.context.XmlDataContext;

import java.util.Map;

/**
 * L4 Escape Hatch: virtual derived slot provider participating in the Stage 1 Join DAG.
 *
 * <p>Executes ONCE per row (after its declared {@code dependsOn} upstream aliases are resolved)
 * and populates a virtual slot with multiple computed attributes so N downstream CSV columns
 * can project from it without redundant computation.</p>
 */
@FunctionalInterface
public interface DerivedSlotProvider {
    Map<String, Object> compute(RowView row, XmlDataContext ctx);
}
