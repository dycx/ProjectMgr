package com.demo.xmlconsumer.demo;

import com.demo.xmlconsumer.config.ConfigLoader;
import com.demo.xmlconsumer.config.ConfigModels.ConsumerSpec;
import com.demo.xmlconsumer.config.ConfigModels.DomainRelationCatalog;
import com.demo.xmlconsumer.config.ConfigModels.FieldGroupCatalog;
import com.demo.xmlconsumer.context.XmlDataContext;
import com.demo.xmlconsumer.engine.CsvConsumerEngine;
import com.demo.xmlconsumer.engine.CsvConsumerEngine.ExecutionResult;
import com.demo.xmlconsumer.engine.FanOutDispatcher;
import com.demo.xmlconsumer.planner.CompiledCsvPlan;
import com.demo.xmlconsumer.planner.JoinDagPlanner;
import com.demo.xmlconsumer.xml.StaxXmlStructuredParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * End-to-end runnable demo showcasing:
 * <ol>
 *   <li>Deterministic sample XML -> 3 declarative JSON consumers -> inspect generated CSVs.</li>
 *   <li>~20MB XML -> StAX parse -> 50 concurrent consumers × 200 fixed CSV columns benchmark.</li>
 * </ol>
 */
public final class DemoMain {

    public static void main(String[] args) throws Exception {
        Path projectRoot = args.length > 0 ? Path.of(args[0]) : Path.of(".");
        Path configDir = projectRoot.resolve("config");
        Path outDir = projectRoot.resolve("build/demo-output");
        Files.createDirectories(outDir);

        ConfigLoader loader = new ConfigLoader();
        DomainRelationCatalog domain = loader.loadDomainRelations(configDir.resolve("domain-relations.json"));
        FieldGroupCatalog groups = loader.loadFieldGroups(configDir.resolve("field-groups.json"));

        DemoExtensions extensions = new DemoExtensions();
        JoinDagPlanner planner = new JoinDagPlanner(extensions.buildRegistry());
        StaxXmlStructuredParser xmlParser = new StaxXmlStructuredParser();
        CsvConsumerEngine engine = new CsvConsumerEngine();

        // ============================================================
        // Part 1: Deterministic 4-Hop + Edge-Case Sample Demo
        // ============================================================
        System.out.println("=== Part 1: Declarative Config-Driven XML Consumption Demo ===");
        Path sampleXml = outDir.resolve("sample.xml");
        SampleDataGenerator.writeDeterministicSampleXml(sampleXml);

        Map<String, List<Map<String, Object>>> structured = xmlParser.parse(sampleXml);
        XmlDataContext ctx = new XmlDataContext(structured);

        List<Path> consumerFiles = List.of(
                configDir.resolve("consumers/consumer_01_full_4hop.json"),
                configDir.resolve("consumers/consumer_02_pruned_1hop.json"),
                configDir.resolve("consumers/consumer_03_expand_1toN.json")
        );

        List<CompiledCsvPlan> plans = new ArrayList<>();
        for (Path cf : consumerFiles) {
            ConsumerSpec spec = loader.loadConsumer(cf, groups);
            CompiledCsvPlan plan = planner.compile(domain, spec);
            plans.add(plan);
            System.out.printf("Compiled %-26s | cols=%2d | activeSlots=%s | expand=%s%n",
                    plan.consumerId(), plan.columnCount(), plan.activeAliases(), plan.hasExpand());
        }

        try (FanOutDispatcher dispatcher = new FanOutDispatcher(engine, 4)) {
            List<ExecutionResult> results = dispatcher.dispatchAll(
                    plans, ctx, outDir.resolve("sample-csv"), Map.of("bizDate", "20261209"));
            for (ExecutionResult r : results) {
                System.out.printf("Executed %-26s | success=%s | rows=%d | cols=%d | %dms -> %s%n",
                        r.consumerId(), r.success(), r.rowCount(), r.columnCount(), r.elapsedMs(), r.outputFile());
                if (!r.success()) {
                    throw new RuntimeException("Consumer failed: " + r.consumerId(), r.error());
                }
                System.out.println(Files.readString(r.outputFile(), StandardCharsets.UTF_8));
            }
        }
        System.out.println("Shared secondary indexes built across 3 consumers: "
                + ctx.getIndexBuildCount() + " -> " + ctx.getBuiltIndexKeys());
        System.out.println("L4 calc_risk_bundle invocations (expected 4 = once per ClassA row): "
                + extensions.getRiskProviderInvocations());

        // ============================================================
        // Part 2: ~20MB XML × 50 Consumers × 200 Fixed Columns Benchmark
        // ============================================================
        System.out.println("\n=== Part 2: 20MB XML x 50 Consumers x 200 Columns Benchmark ===");
        Path benchXml = outDir.resolve("benchmark_20mb.xml");
        // 9,000 ClassA rows -> ~72,000 total XML modules -> ~20.7 MB raw XML
        long xmlBytes = SampleDataGenerator.writeBenchmark20MbXml(benchXml, 9_000);
        System.out.printf("Generated XML: %.2f MB (%s)%n", xmlBytes / (1024.0 * 1024.0), benchXml);

        long t0 = System.nanoTime();
        Map<String, List<Map<String, Object>>> benchData = xmlParser.parse(benchXml);
        long parseMs = (System.nanoTime() - t0) / 1_000_000L;
        System.out.printf("StAX Parsed XML in %d ms | categories=%s | ClassA=%d, ClassB=%d, ClassC=%d, ClassD=%d, ClassE=%d%n",
                parseMs,
                benchData.keySet(),
                benchData.get("ClassA").size(),
                benchData.get("ClassB").size(),
                benchData.get("ClassC").size(),
                benchData.get("ClassD").size(),
                benchData.get("ClassE").size());

        List<ConsumerSpec> benchSpecs = SampleDataGenerator.buildBenchmarkConsumerSpecs(50, 200);
        long tCompile = System.nanoTime();
        List<CompiledCsvPlan> benchPlans = benchSpecs.stream()
                .map(s -> planner.compile(domain, s))
                .toList();
        long compileMs = (System.nanoTime() - tCompile) / 1_000_000L;
        System.out.printf("Compiled 50 plans (10,000 total field mappings) in %d ms%n", compileMs);

        XmlDataContext benchCtx = new XmlDataContext(benchData);
        Path benchCsvDir = outDir.resolve("bench-csv");
        int threads = Math.min(8, Runtime.getRuntime().availableProcessors());
        long tRun = System.nanoTime();
        List<ExecutionResult> benchResults;
        try (FanOutDispatcher dispatcher = new FanOutDispatcher(engine, threads)) {
            benchResults = dispatcher.dispatchAll(benchPlans, benchCtx, benchCsvDir, Map.of());
        }
        long runMs = (System.nanoTime() - tRun) / 1_000_000L;

        long totalRows = 0;
        long totalCells = 0;
        long totalCsvBytes = 0;
        long failed = 0;
        for (ExecutionResult r : benchResults) {
            if (!r.success()) {
                failed++;
                r.error().printStackTrace();
            } else {
                totalRows += r.rowCount();
                totalCells += r.rowCount() * r.columnCount();
                totalCsvBytes += Files.size(r.outputFile());
            }
        }
        Runtime rt = Runtime.getRuntime();
        long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        System.out.printf("50 Consumers completed in %d ms (threads=%d, failed=%d)%n", runMs, threads, failed);
        System.out.printf("Output: %,d CSV rows | %,d total cells | %.2f MB CSV written to disk%n",
                totalRows, totalCells, totalCsvBytes / (1024.0 * 1024.0));
        System.out.printf("Shared secondary indexes built across ALL 50 consumers: %d -> %s%n",
                benchCtx.getIndexBuildCount(), benchCtx.getBuiltIndexKeys());
        System.out.printf("JVM Heap Used Snapshot: %d MB%n", usedMb);
    }
}
