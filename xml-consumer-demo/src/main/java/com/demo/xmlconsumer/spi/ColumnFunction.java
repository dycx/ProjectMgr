package com.demo.xmlconsumer.spi;

import com.demo.xmlconsumer.context.XmlDataContext;

import java.util.List;

/**
 * L3 Escape Hatch: single-column custom Java function.
 *
 * <p>Use when one specific CSV column has complex/non-standard retrieval or calculation logic
 * without forcing the entire consumer back into hardcoded VOs.</p>
 */
@FunctionalInterface
public interface ColumnFunction {
    Object apply(RowView row, XmlDataContext ctx, List<Object> evaluatedArgs);
}
