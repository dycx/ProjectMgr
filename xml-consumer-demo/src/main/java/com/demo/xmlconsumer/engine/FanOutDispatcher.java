package com.demo.xmlconsumer.engine;

import com.demo.xmlconsumer.context.XmlDataContext;
import com.demo.xmlconsumer.engine.CsvConsumerEngine.ExecutionResult;
import com.demo.xmlconsumer.planner.CompiledCsvPlan;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Bounded concurrent Fan-Out dispatcher executing N consumers (e.g., 50) against a single
 * shared read-only {@link XmlDataContext} with per-consumer fault isolation.
 */
public final class FanOutDispatcher implements AutoCloseable {

    private final CsvConsumerEngine engine;
    private final ExecutorService executor;

    public FanOutDispatcher(CsvConsumerEngine engine, int concurrency) {
        this.engine = engine;
        int threads = Math.max(1, concurrency);
        this.executor = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "xml-consumer-worker");
            t.setDaemon(true);
            return t;
        });
    }

    public List<ExecutionResult> dispatchAll(
            List<CompiledCsvPlan> plans,
            XmlDataContext ctx,
            Path outputDir,
            Map<String, String> filePlaceholders) {
        List<CompletableFuture<ExecutionResult>> futures = new ArrayList<>(plans.size());
        for (CompiledCsvPlan plan : plans) {
            Path targetFile = outputDir.resolve(resolveFileName(plan.fileName(), filePlaceholders));
            futures.add(CompletableFuture.supplyAsync(
                    () -> engine.consumeToFile(plan, ctx, targetFile), executor));
        }
        List<ExecutionResult> results = new ArrayList<>(plans.size());
        for (CompletableFuture<ExecutionResult> future : futures) {
            results.add(future.join());
        }
        return results;
    }

    private static String resolveFileName(String pattern, Map<String, String> placeholders) {
        String resolved = pattern;
        if (placeholders != null) {
            for (Map.Entry<String, String> e : placeholders.entrySet()) {
                resolved = resolved.replace("${" + e.getKey() + "}", e.getValue());
            }
        }
        return resolved;
    }

    @Override
    public void close() {
        executor.shutdown();
    }
}
