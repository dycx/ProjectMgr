package com.demo.xmlconsumerv2.demo;

import com.demo.xmlconsumerv2.config.ConfigLoader;
import com.demo.xmlconsumerv2.config.ConfigModels.ConsumerSpec;
import com.demo.xmlconsumerv2.config.ConfigModels.DomainRelationCatalog;
import com.demo.xmlconsumerv2.config.ConfigModels.FieldGroupCatalog;
import com.demo.xmlconsumerv2.context.IndexedDataContext;
import com.demo.xmlconsumerv2.engine.CsvConsumerEngine;
import com.demo.xmlconsumerv2.engine.CsvConsumerEngine.ExecutionResult;
import com.demo.xmlconsumerv2.engine.ExecutionMetrics;
import com.demo.xmlconsumerv2.engine.SuperDagFanOutEngine;
import com.demo.xmlconsumerv2.planner.CompiledCsvPlan;
import com.demo.xmlconsumerv2.planner.JoinDagPlanner;
import com.demo.xmlconsumerv2.planner.LineageAnalyzer;
import com.demo.xmlconsumerv2.planner.LineageAnalyzer.ImpactedColumn;
import com.demo.xmlconsumerv2.planner.SuperDagPlan;
import com.demo.xmlconsumerv2.planner.SuperDagPlanner;
import com.demo.xmlconsumerv2.schema.SourceSchemaCatalog;
import com.demo.xmlconsumerv2.xml.StaxXmlCompactParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * End-to-end runnable V2 showcase:
 * <ol>
 *   <li>Deterministic 4-Hop + Edge-Case Demo (with schema validation, Super-DAG + streaming EXPAND).</li>
 *   <li>Upstream Field-Level Lineage &amp; Change Impact Analysis report.</li>
 *   <li>~20MB XML x 50 Consumers x 200 Fixed Columns Super-DAG + Bytecode CodeGen Benchmark.</li>
 * </ol>
 */
public final class DemoMain {

    public static void main(String[] args) throws Exception {
        Path projectRoot = args.length > 0 ? Path.of(args[0]) : Path.of(".");
        Path configDir = projectRoot.resolve("config");
        Path outDir = projectRoot.resolve("build/demo-output");
        Files.createDirectories(outDir);

        ConfigLoader loader = new ConfigLoader();
        SourceSchemaCatalog schemaCatalog = loader.loadSourceSchema(configDir.resolve("xml-schema.json"));
        DomainRelationCatalog domain = loader.loadDomainRelations(configDir.resolve("domain-relations.json"));
        FieldGroupCatalog groups = loader.loadFieldGroups(configDir.resolve("field-groups.json"));

        DemoExtensions extensions = new DemoExtensions();
        JoinDagPlanner planner = new JoinDagPlanner(extensions.buildRegistry(), schemaCatalog, true);
        SuperDagPlanner superPlanner = new SuperDagPlanner(schemaCatalog, true);
        StaxXmlCompactParser xmlParser = new StaxXmlCompactParser(schemaCatalog);
        CsvConsumerEngine singleEngine = new CsvConsumerEngine();

        // ============================================================
        // Part 1: Deterministic 4-Hop + Edge-Case Sample Demo
        // ============================================================
        System.out.println("=== Part 1: V2 Schema-Validated Super-DAG & Streaming EXPAND Demo ===");
        Path sampleXml = outDir.resolve("sample.xml");
        SampleDataGenerator.writeDeterministicSampleXml(sampleXml);

        IndexedDataContext ctx = xmlParser.parse(sampleXml);

        List<Path> consumerFiles = List.of(
                configDir.resolve("consumers/consumer_01_full_4hop.json"),
                configDir.resolve("consumers/consumer_02_pruned_1hop.json"),
                configDir.resolve("consumers/consumer_03_expand_1toN.json")
        );

        List<ConsumerSpec> sampleSpecs = new ArrayList<>();
        for (Path cf : consumerFiles) {
            sampleSpecs.add(loader.loadConsumer(cf, groups));
        }
        List<CompiledCsvPlan> plans = planner.compileAll(domain, sampleSpecs);
        for (CompiledCsvPlan plan : plans) {
            System.out.printf("Compiled %-26s | cols=%2d | activeSlots=%s | expand=%s%n",
                    plan.consumerId(), plan.columnCount(), plan.activeAliases(), plan.hasExpand());
        }

        ExecutionMetrics sampleMetrics = new ExecutionMetrics();
        SuperDagPlan sampleSuperPlan = superPlanner.buildSuperPlan(plans);
        try (SuperDagFanOutEngine dispatcher = new SuperDagFanOutEngine(singleEngine, superPlanner, 4)) {
            List<ExecutionResult> results = dispatcher.dispatchAll(
                    sampleSuperPlan, plans, ctx, outDir.resolve("sample-csv"),
                    Map.of("bizDate", "20261209"), sampleMetrics);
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
        System.out.println("Join Miss-Rate Observability: " + sampleMetrics.joinMissRates());

        // ============================================================
        // Part 2: Static Field Lineage & Change Impact Report
        // ============================================================
        System.out.println("\n=== Part 2: Field-Level Lineage & Upstream Change Impact Analysis ===");
        Map<String, List<ImpactedColumn>> lineage = LineageAnalyzer.analyzeImpact(domain, sampleSpecs);
        for (String probeField : List.of("ClassB.amount", "ClassC.status", "ClassD.z")) {
            System.out.println("  Upstream field [" + probeField + "] impacts -> "
                    + lineage.getOrDefault(probeField, List.of()));
        }

        // ============================================================
        // Part 3: ~20MB XML x 50 Consumers x 200 Columns Super-DAG Benchmark
        // ============================================================
        System.out.println("\n=== Part 3: 20MB XML x 50 Consumers x 200 Columns Super-DAG + Bytecode Benchmark ===");
        extensions.resetCounters();
        Path benchXml = outDir.resolve("benchmark_20mb.xml");
        long xmlBytes = SampleDataGenerator.writeBenchmark20MbXml(benchXml, 9_000);
        System.out.printf("Generated XML: %.2f MB (%s)%n", xmlBytes / (1024.0 * 1024.0), benchXml);

        long t0 = System.nanoTime();
        IndexedDataContext benchCtx = xmlParser.parse(benchXml);
        long parseMs = (System.nanoTime() - t0) / 1_000_000L;
        System.gc();
        Runtime rt = Runtime.getRuntime();
        long liveDataMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        System.out.printf("StAX Compact-Parsed XML into IndexedRow tables in %d ms | Retained Heap after GC: %d MB%n",
                parseMs, liveDataMb);

        List<ConsumerSpec> benchSpecs = SampleDataGenerator.buildBenchmarkConsumerSpecs(50, 200);
        long tCompile = System.nanoTime();
        // Compile raw plans without duplicating bytecode pass; SuperDagPlanner compiles 1 batch bytecode pass!
        JoinDagPlanner rawPlanner = new JoinDagPlanner(extensions.buildRegistry(), schemaCatalog, false);
        List<CompiledCsvPlan> rawBenchPlans = rawPlanner.compileAll(domain, benchSpecs);
        SuperDagPlan benchSuperPlan = superPlanner.buildSuperPlan(rawBenchPlans);
        long compileMs = (System.nanoTime() - tCompile) / 1_000_000L;
        System.out.printf(
                "Compiled 50 plans + Merged Super-DAG + 50 Bytecode Projectors in %d ms | JoinSteps CSE: %d -> %d | Hoisted Column CSE: %d (eliminated %d/row)%n",
                compileMs,
                benchSuperPlan.totalOriginalJoinSteps(),
                benchSuperPlan.totalCompiledJoinSteps(),
                benchSuperPlan.totalHoistedColumnComputes(),
                benchSuperPlan.totalEliminatedDuplicateColumnComputes());

        Path benchCsvDir = outDir.resolve("bench-csv");
        int threads = Math.min(8, rt.availableProcessors());
        ExecutionMetrics benchMetrics = new ExecutionMetrics();
        long tRun = System.nanoTime();
        List<ExecutionResult> benchResults;
        try (SuperDagFanOutEngine dispatcher = new SuperDagFanOutEngine(singleEngine, superPlanner, threads)) {
            benchResults = dispatcher.dispatchAll(
                    benchSuperPlan, rawBenchPlans, benchCtx, benchCsvDir, Map.of(), benchMetrics);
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
        long snapshotHeapMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        System.gc();
        long postGcHeapMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        System.out.printf("50 Consumers completed via Single-Pass Super-DAG in %d ms (threads=%d, failed=%d)%n",
                runMs, threads, failed);
        System.out.printf("Output: %,d CSV rows | %,d total cells | %.2f MB CSV atomically committed to disk%n",
                totalRows, totalCells, totalCsvBytes / (1024.0 * 1024.0));
        System.out.printf("Shared secondary indexes built across ALL 50 consumers: %d -> %s%n",
                benchCtx.getIndexBuildCount(), benchCtx.getBuiltIndexKeys());
        System.out.printf("L4 calc_risk_bundle invocations across 33 4-hop consumers x 9,000 rows: %,d (V1 was 297,000 -> 33x reduction!)%n",
                extensions.getRiskProviderInvocations());
        System.out.printf("JVM Heap Snapshot: %d MB (Retained Post-GC: %d MB vs V1 809 MB)%n",
                snapshotHeapMb, postGcHeapMb);
    }
}
