package com.demo.xmlconsumer.engine;

import com.demo.xmlconsumer.context.XmlDataContext;
import com.demo.xmlconsumer.csv.FastCsvRowWriter;
import com.demo.xmlconsumer.planner.CompiledColumn;
import com.demo.xmlconsumer.planner.CompiledCsvPlan;
import com.demo.xmlconsumer.planner.JoinStep;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Core Template-Method execution engine shared by all N consumers.
 *
 * <p>Eliminates per-consumer VOs, mapping boilerplate, and file-writing boilerplate:</p>
 * <ul>
 *   <li>Fast path (no EXPAND joins): reuses a single {@code Object[] slots} and {@code String[] csvRow}
 *       for the entire file, streaming row-by-row directly into {@link FastCsvRowWriter}.</li>
 *   <li>Expand path (contains EXPAND / LEFT JOIN): expands each base row into 1..N frames,
 *       executes downstream hops per frame, and streams out immediately.</li>
 * </ul>
 */
public final class CsvConsumerEngine {

    public record ExecutionResult(
            String consumerId,
            Path outputFile,
            long rowCount,
            int columnCount,
            long elapsedMs,
            boolean success,
            Throwable error
    ) {}

    public ExecutionResult consumeToFile(
            CompiledCsvPlan plan, XmlDataContext ctx, Path outputFile) {
        long startNs = System.nanoTime();
        try (FastCsvRowWriter writer = new FastCsvRowWriter(outputFile, plan.columnCount())) {
            long rows = consume(plan, ctx, writer);
            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            return new ExecutionResult(
                    plan.consumerId(), outputFile, rows, plan.columnCount(), elapsedMs, true, null);
        } catch (Throwable t) {
            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            return new ExecutionResult(
                    plan.consumerId(), outputFile, 0, plan.columnCount(), elapsedMs, false, t);
        }
    }

    public long consume(
            CompiledCsvPlan plan, XmlDataContext ctx, FastCsvRowWriter writer) throws IOException {
        if (plan.writeHeader()) {
            writer.writeHeader(plan.headers());
        }

        List<Map<String, Object>> baseRecords = ctx.getCategory(plan.baseCategory());
        Predicate<Map<String, Object>> baseFilter = plan.baseFilter();
        JoinStep[] steps = plan.joinSteps();
        CompiledColumn[] columns = plan.columns();
        String[] csvRow = new String[columns.length];

        if (!plan.hasExpand()) {
            // Fast path: zero-copy slot buffer reuse across all rows
            Object[] slots = new Object[plan.slotCount()];
            for (Map<String, Object> baseRow : baseRecords) {
                if (baseFilter != null && !baseFilter.test(baseRow)) {
                    continue;
                }
                slots[0] = baseRow;
                for (JoinStep step : steps) {
                    step.applyInPlace(ctx, slots);
                }
                projectAndWrite(columns, slots, ctx, csvRow, writer);
            }
        } else {
            // Expand path: supports 1:N LEFT JOIN row fan-out + downstream multi-hop joins
            int slotCount = plan.slotCount();
            for (Map<String, Object> baseRow : baseRecords) {
                if (baseFilter != null && !baseFilter.test(baseRow)) {
                    continue;
                }
                List<Object[]> frames = new ArrayList<>(4);
                Object[] seed = new Object[slotCount];
                seed[0] = baseRow;
                frames.add(seed);

                for (JoinStep step : steps) {
                    if (step.isExpand()) {
                        List<Object[]> next = new ArrayList<>(frames.size() * 2);
                        for (Object[] frame : frames) {
                            step.applyExpand(ctx, frame, next);
                        }
                        frames = next;
                    } else {
                        for (Object[] frame : frames) {
                            step.applyInPlace(ctx, frame);
                        }
                    }
                }
                for (Object[] frame : frames) {
                    projectAndWrite(columns, frame, ctx, csvRow, writer);
                }
            }
        }

        writer.flush();
        return writer.getDataRowCount();
    }

    private static void projectAndWrite(
            CompiledColumn[] columns,
            Object[] slots,
            XmlDataContext ctx,
            String[] csvRow,
            FastCsvRowWriter writer) throws IOException {
        for (int i = 0; i < columns.length; i++) {
            csvRow[i] = columns[i].evaluateToString(slots, ctx);
        }
        writer.writeDataRow(csvRow);
    }
}
