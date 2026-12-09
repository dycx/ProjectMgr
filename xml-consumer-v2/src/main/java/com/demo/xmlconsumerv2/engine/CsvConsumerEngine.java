package com.demo.xmlconsumerv2.engine;

import com.demo.xmlconsumerv2.config.ConfigModels.ConsumerSpec;
import com.demo.xmlconsumerv2.config.ConfigModels.ErrorPolicy;
import com.demo.xmlconsumerv2.context.IndexHandle;
import com.demo.xmlconsumerv2.context.IndexedDataContext;
import com.demo.xmlconsumerv2.csv.AtomicCsvRowWriter;
import com.demo.xmlconsumerv2.planner.CompiledColumn;
import com.demo.xmlconsumerv2.planner.CompiledCsvPlan;
import com.demo.xmlconsumerv2.planner.JoinStep;
import com.demo.xmlconsumerv2.planner.RowProjector;
import com.demo.xmlconsumerv2.schema.IndexedRow;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Single-consumer streaming execution engine featuring:
 * <ul>
 *   <li><strong>Pre-bound {@link IndexHandle}s</strong> (zero hot-loop string concatenation).</li>
 *   <li><strong>Zero-materialization recursive streaming {@code EXPAND} operator pipeline</strong>
 *       (eliminates {@code List<Object[]> frames} heap allocation explosions on 1:N joins).</li>
 *   <li><strong>Atomic Temp-then-Rename write + Graded {@link ErrorPolicy} + DLQ sidecar log</strong>.</li>
 * </ul>
 */
public final class CsvConsumerEngine {

    public record ExecutionResult(
            String consumerId,
            Path outputFile,
            long rowCount,
            long skippedRows,
            long fallbackFields,
            int columnCount,
            long elapsedMs,
            boolean success,
            Throwable error
    ) {}

    public ExecutionResult consumeToFile(
            CompiledCsvPlan plan, IndexedDataContext ctx, Path outputFile) {
        return consumeToFile(plan, ctx, outputFile, new ExecutionMetrics());
    }

    public ExecutionResult consumeToFile(
            CompiledCsvPlan plan,
            IndexedDataContext ctx,
            Path outputFile,
            ExecutionMetrics metrics) {
        long startNs = System.nanoTime();
        ConsumerSpec spec = plan.spec();
        Path dlqFile = outputFile.resolveSibling(outputFile.getFileName().toString() + ".dlq.log");
        BufferedWriter[] lazyDlqWriter = new BufferedWriter[1];

        try (AtomicCsvRowWriter writer = new AtomicCsvRowWriter(
                outputFile,
                plan.columnCount(),
                spec.delimiter(),
                spec.lineSeparator().separator(),
                Charset.forName(spec.charset()),
                spec.writeBom(),
                spec.sanitizeFormula())) {

            long rows = consume(plan, ctx, writer, metrics, dlqFile, lazyDlqWriter);
            closeQuietly(lazyDlqWriter[0]);
            writer.commit();

            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            return new ExecutionResult(
                    plan.consumerId(),
                    outputFile,
                    rows,
                    metrics.getSkippedRows(plan.consumerId()),
                     countConsumerFallbacks(plan, metrics),
                    plan.columnCount(),
                    elapsedMs,
                    true,
                    null);
        } catch (Throwable t) {
            closeQuietly(lazyDlqWriter[0]);
            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            return new ExecutionResult(
                    plan.consumerId(),
                    outputFile,
                    0L,
                    metrics.getSkippedRows(plan.consumerId()),
                    countConsumerFallbacks(plan, metrics),
                    plan.columnCount(),
                    elapsedMs,
                    false,
                    t);
        }
    }

    public long consume(
            CompiledCsvPlan plan,
            IndexedDataContext ctx,
            AtomicCsvRowWriter writer,
            ExecutionMetrics metrics) throws IOException {
        return consume(plan, ctx, writer, metrics, null, new BufferedWriter[1]);
    }

    private long consume(
            CompiledCsvPlan plan,
            IndexedDataContext ctx,
            AtomicCsvRowWriter writer,
            ExecutionMetrics metrics,
            Path dlqFile,
            BufferedWriter[] lazyDlqWriter) throws IOException {
        if (plan.writeHeader()) {
            writer.writeHeader(plan.headers());
        }

        List<IndexedRow> baseRecords = ctx.getRows(plan.baseCategory());
        Predicate<Map<String, Object>> baseFilter = plan.baseFilter();
        JoinStep[] steps = plan.joinSteps();
        IndexHandle[] handles = new IndexHandle[steps.length];
        for (int i = 0; i < steps.length; i++) {
            handles[i] = steps[i].bindHandle(ctx);
        }

        CompiledColumn[] columns = plan.columns();
        RowProjector projector = plan.projector();
        ErrorPolicy errorPolicy = plan.spec().errorPolicy();
        int maxSkipped = plan.spec().maxSkippedRows();
        String cid = plan.consumerId();

        Object[] slots = new Object[plan.slotCount()];
        String[] csvRow = new String[columns.length];
        long skippedCount = 0;

        if (!plan.hasExpand()) {
            for (int rowIdx = 0; rowIdx < baseRecords.size(); rowIdx++) {
                IndexedRow baseRow = baseRecords.get(rowIdx);
                if (baseFilter != null && !baseFilter.test(baseRow)) {
                    continue;
                }
                try {
                    slots[0] = baseRow;
                    for (int s = 0; s < steps.length; s++) {
                        steps[s].applyInPlace(ctx, handles[s], slots, metrics);
                    }
                    projector.project(slots, ctx, errorPolicy, cid, metrics, columns, csvRow);
                    writer.writeDataRow(csvRow);
                } catch (RuntimeException ex) {
                    skippedCount = handleRowError(
                            cid, rowIdx, baseRow, ex, errorPolicy, maxSkipped,
                            skippedCount, metrics, dlqFile, lazyDlqWriter);
                }
            }
        } else {
            // Zero-materialization streaming recursive operator pipeline for 1:N EXPAND (LEFT JOIN)
            for (int rowIdx = 0; rowIdx < baseRecords.size(); rowIdx++) {
                IndexedRow baseRow = baseRecords.get(rowIdx);
                if (baseFilter != null && !baseFilter.test(baseRow)) {
                    continue;
                }
                try {
                    slots[0] = baseRow;
                    streamExpandRecursive(
                            0, steps, handles, slots, ctx, projector,
                            errorPolicy, cid, metrics, columns, csvRow, writer);
                } catch (RuntimeException ex) {
                    skippedCount = handleRowError(
                            cid, rowIdx, baseRow, ex, errorPolicy, maxSkipped,
                            skippedCount, metrics, dlqFile, lazyDlqWriter);
                }
            }
        }

        return writer.getDataRowCount();
    }

    private static void streamExpandRecursive(
            int stepIdx,
            JoinStep[] steps,
            IndexHandle[] handles,
            Object[] slots,
            IndexedDataContext ctx,
            RowProjector projector,
            ErrorPolicy errorPolicy,
            String consumerId,
            ExecutionMetrics metrics,
            CompiledColumn[] columns,
            String[] csvRow,
            AtomicCsvRowWriter writer) throws IOException {
        if (stepIdx == steps.length) {
            projector.project(slots, ctx, errorPolicy, consumerId, metrics, columns, csvRow);
            writer.writeDataRow(csvRow);
            return;
        }
        JoinStep step = steps[stepIdx];
        if (!step.isExpand()) {
            step.applyInPlace(ctx, handles[stepIdx], slots, metrics);
            streamExpandRecursive(
                    stepIdx + 1, steps, handles, slots, ctx, projector,
                    errorPolicy, consumerId, metrics, columns, csvRow, writer);
            return;
        }
        List<? extends Map<String, Object>> matched =
                step.resolveExpandMatches(ctx, handles[stepIdx], slots, metrics);
        int targetSlot = step.targetSlot();
        if (matched.isEmpty()) {
            // SQL LEFT JOIN semantics: emit 1 row with null target slot
            slots[targetSlot] = null;
            streamExpandRecursive(
                    stepIdx + 1, steps, handles, slots, ctx, projector,
                    errorPolicy, consumerId, metrics, columns, csvRow, writer);
        } else {
            for (int i = 0; i < matched.size(); i++) {
                slots[targetSlot] = matched.get(i);
                streamExpandRecursive(
                        stepIdx + 1, steps, handles, slots, ctx, projector,
                        errorPolicy, consumerId, metrics, columns, csvRow, writer);
            }
        }
    }

    static long handleRowError(
            String consumerId,
            int rowIdx,
            IndexedRow baseRow,
            RuntimeException ex,
            ErrorPolicy policy,
            int maxSkipped,
            long currentSkipped,
            ExecutionMetrics metrics,
            Path dlqFile,
            BufferedWriter[] lazyDlqWriter) throws IOException {
        if (policy != ErrorPolicy.SKIP_ROW_WITH_LIMIT) {
            throw ex;
        }
        long nextSkipped = currentSkipped + 1;
        if (metrics != null) {
            metrics.recordSkippedRow(consumerId);
        }
        if (dlqFile != null) {
            if (lazyDlqWriter[0] == null) {
                Files.createDirectories(dlqFile.getParent());
                lazyDlqWriter[0] = Files.newBufferedWriter(dlqFile, StandardCharsets.UTF_8);
            }
            lazyDlqWriter[0].write("row=" + rowIdx + " | record=" + baseRow + " | error=" + ex.getMessage() + "\n");
        }
        if (nextSkipped > maxSkipped) {
            throw new IllegalStateException(
                    "Consumer '" + consumerId + "' exceeded maxSkippedRows=" + maxSkipped
                            + " (skipped=" + nextSkipped + "): " + ex.getMessage(), ex);
        }
        return nextSkipped;
    }

    static long countConsumerFallbacks(CompiledCsvPlan plan, ExecutionMetrics metrics) {
        long sum = 0;
        for (String h : plan.headers()) {
            sum += metrics.getFieldFallbackCount(plan.consumerId(), h);
        }
        return sum;
    }

    private static void closeQuietly(BufferedWriter w) {
        if (w != null) {
            try {
                w.flush();
                w.close();
            } catch (IOException ignored) {
            }
        }
    }
}
