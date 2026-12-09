package com.demo.xmlconsumerv2.planner;

import com.demo.xmlconsumerv2.config.ConfigModels.ErrorPolicy;
import com.demo.xmlconsumerv2.context.IndexedDataContext;
import com.demo.xmlconsumerv2.engine.ExecutionMetrics;

/**
 * Row projection strategy executed once per output row to populate {@code String[] csvRow}.
 * Implemented either via the interpreted loop or via startup bytecode compilation
 * ({@link BytecodeProjectorCompiler}).
 */
@FunctionalInterface
public interface RowProjector {

    void project(
            Object[] slots,
            IndexedDataContext ctx,
            ErrorPolicy errorPolicy,
            String consumerId,
            ExecutionMetrics metrics,
            CompiledColumn[] columns,
            String[] csvRow);

    RowProjector INTERPRETED = (slots, ctx, errorPolicy, consumerId, metrics, columns, csvRow) -> {
        for (int i = 0; i < columns.length; i++) {
            csvRow[i] = columns[i].evaluateToString(slots, ctx, errorPolicy, consumerId, metrics);
        }
    };
}
