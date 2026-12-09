package com.demo.xmlconsumerv2.spi;

import com.demo.xmlconsumerv2.context.IndexedDataContext;

import java.util.List;

/**
 * L3 Escape Hatch: single-column custom Java function.
 */
@FunctionalInterface
public interface ColumnFunction {
    Object apply(RowView row, IndexedDataContext ctx, List<Object> evaluatedArgs);
}
