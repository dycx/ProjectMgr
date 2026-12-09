package com.demo.xmlconsumer;

import com.demo.xmlconsumer.config.ConfigLoader;
import com.demo.xmlconsumer.config.ConfigModels.ColumnSpec;
import com.demo.xmlconsumer.config.ConfigModels.ConsumerSpec;
import com.demo.xmlconsumer.config.ConfigModels.DomainRelationCatalog;
import com.demo.xmlconsumer.config.ConfigModels.FieldGroupCatalog;
import com.demo.xmlconsumer.config.ConfigModels.JoinCardinality;
import com.demo.xmlconsumer.config.ConfigModels.RelationSpec;
import com.demo.xmlconsumer.context.XmlDataContext;
import com.demo.xmlconsumer.demo.DemoExtensions;
import com.demo.xmlconsumer.demo.SampleDataGenerator;
import com.demo.xmlconsumer.engine.CsvConsumerEngine;
import com.demo.xmlconsumer.engine.CsvConsumerEngine.ExecutionResult;
import com.demo.xmlconsumer.engine.FanOutDispatcher;
import com.demo.xmlconsumer.planner.CompiledCsvPlan;
import com.demo.xmlconsumer.planner.JoinDagPlanner;
import com.demo.xmlconsumer.spi.ExtensionRegistry;
import com.demo.xmlconsumer.xml.StaxXmlStructuredParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Automated verification suite validating every architectural guarantee without external test JARs.
 */
public final class XmlConsumerArchitectureTest {

    private static int passed = 0;

    public static void main(String[] args) throws Exception {
        Path projectRoot = args.length > 0 ? Path.of(args[0]) : Path.of(".");
        Path configDir = projectRoot.resolve("config");
        Path testOutDir = projectRoot.resolve("build/test-output");
        Files.createDirectories(testOutDir);

        ConfigLoader loader = new ConfigLoader();
        DomainRelationCatalog domain = loader.loadDomainRelations(configDir.resolve("domain-relations.json"));
        FieldGroupCatalog groups = loader.loadFieldGroups(configDir.resolve("field-groups.json"));

        Path sampleXml = testOutDir.resolve("deterministic_sample.xml");
        SampleDataGenerator.writeDeterministicSampleXml(sampleXml);
        StaxXmlStructuredParser xmlParser = new StaxXmlStructuredParser();
        Map<String, List<Map<String, Object>>> sampleData = xmlParser.parse(sampleXml);

        testFull4HopAndHeterogeneousRules(domain, groups, loader, configDir, sampleData, testOutDir);
        testDeadJoinPruning(domain, groups, loader, configDir, sampleData, testOutDir);
        testExpandLeftJoinAndRfc4180Csv(domain, groups, loader, configDir, sampleData, testOutDir);
        testCycleDetectionAtCompileTime(domain);
        testFaultIsolationInFanOutDispatcher(domain, sampleData, testOutDir);
        testSharedIndexesAcross50ConcurrentConsumers(domain, sampleData, testOutDir);

        System.out.println("\nALL " + passed + " ARCHITECTURE TESTS PASSED!");
    }

    private static void testFull4HopAndHeterogeneousRules(
            DomainRelationCatalog domain,
            FieldGroupCatalog groups,
            ConfigLoader loader,
            Path configDir,
            Map<String, List<Map<String, Object>>> sampleData,
            Path outDir) throws Exception {
        DemoExtensions ext = new DemoExtensions();
        JoinDagPlanner planner = new JoinDagPlanner(ext.buildRegistry());
        ConsumerSpec spec = loader.loadConsumer(
                configDir.resolve("consumers/consumer_01_full_4hop.json"), groups);
        CompiledCsvPlan plan = planner.compile(domain, spec);

        XmlDataContext ctx = new XmlDataContext(sampleData);
        CsvConsumerEngine engine = new CsvConsumerEngine();
        Path csvFile = outDir.resolve("t1_full_4hop.csv");
        ExecutionResult res = engine.consumeToFile(plan, ctx, csvFile);

        assertTrue(res.success(), "consumer_01 should succeed: " + res.error());
        assertEquals(4L, res.rowCount(), "Expected 4 ClassA rows");
        assertEquals(20, res.columnCount(), "Expected exact 20 fixed CSV columns");

        // Verify L4 DerivedSlotProvider ran ONCE per row (4 times total), NOT 3x4=12 times!
        assertEquals(4, ext.getRiskProviderInvocations(),
                "L4 DerivedSlotProvider should execute exactly once per ClassA row");

        // Parse CSV via strict RFC-4180 parser and inspect every row by column name
        List<List<String>> rows = parseRfc4180Csv(Files.readString(csvFile, StandardCharsets.UTF_8));
        assertEquals(5, rows.size(), "Header + 4 data rows");
        List<String> headers = rows.get(0);
        assertEquals(20, headers.size(), "Header column count");

        Map<String, Map<String, String>> byA1 = new LinkedHashMap<>();
        for (int i = 1; i < rows.size(); i++) {
            List<String> r = rows.get(i);
            assertEquals(20, r.size(), "Fixed column count violated on row " + i);
            Map<String, String> rowMap = new LinkedHashMap<>();
            for (int c = 0; c < headers.size(); c++) {
                rowMap.put(headers.get(c), r.get(c));
            }
            byA1.put(rowMap.get("a1"), rowMap);
        }

        // Row A001: full 4-hop + composite key + 5 distinct ClassB rules + L1/L2/L3/L4 + RFC-4180 note
        Map<String, String> a1 = byA1.get("A001");
        assertEquals("A", a1.get("biz_type"), "A001 biz_type");
        assertEquals("20261209", a1.get("created_ymd"), "A001 date converter");
        assertEquals("X100", a1.get("b_main_x"), "A001 b_main.x");
        assertEquals("X_SUB_NEW", a1.get("b_latest_sub_x"), "A001 latest active SUB x");
        assertEquals("170.75", a1.get("b_valid_sum"), "A001 sum of flag=Y ClassB records (100.25+50.50+20.00)");
        assertEquals("3", a1.get("b_sub_count"), "A001 SUB count");
        assertEquals("X200", a1.get("b_backup_x"), "A001 localRelation b_backup via a.a2=A002");
        assertEquals("ValidC_100", a1.get("c_name"), "A001 Hop 2 filtered VALID ClassC");
        assertEquals("Z100", a1.get("d_z"), "A001 Hop 3 composite key (Y100, A) ClassD");
        assertEquals("SE******88", a1.get("d_secret_masked"), "A001 mask converter");
        assertEquals("50.00", a1.get("e_active_sum"), "A001 Hop 4 active ClassE sum (30.10+19.90)");
        assertEquals("E1|E2", a1.get("e_codes"), "A001 Hop 4 sorted JOIN(code,|)");
        assertEquals("FROM_C_Y2", a1.get("coalesced_val"), "A001 coalesce skips empty b_main.x2 -> hits c.y2");
        assertEquals("50.00", a1.get("calc_price"), "A001 L2 expr bizType==A -> 12.50 * 4");
        assertEquals("BATCH-20261209:A001:Z100", a1.get("audit_tag"), "A001 L3 function reading ClassMeta");
        assertEquals("45", a1.get("risk_score"), "A001 L4 derived score (10 + 4*5 + 15)");
        assertEquals("MEDIUM", a1.get("risk_grade"), "A001 L4 derived grade");
        assertEquals("FULL_CHAIN", a1.get("risk_reason"), "A001 L4 derived reason");
        assertEquals("Hello, \"world\"\nLine2", a1.get("note"), "A001 RFC-4180 round-trip note");

        // Row A002: broken at Hop 2 (ClassC missing)
        Map<String, String> a2 = byA1.get("A002");
        assertEquals("X200", a2.get("b_main_x"), "A002 b_main.x");
        assertEquals("", a2.get("c_name"), "A002 Hop 2 short-circuit default");
        assertEquals("", a2.get("d_z"), "A002 Hop 3 short-circuit default");
        assertEquals("0.00", a2.get("e_active_sum"), "A002 Hop 4 short-circuit default");
        assertEquals("FROM_B_X2", a2.get("coalesced_val"), "A002 coalesce hits b_main.x2");
        assertEquals("88.80", a2.get("calc_price"), "A002 L2 expr bizType!=A -> fixedAmt");
        assertEquals("BATCH-20261209:A002:UNLINKED", a2.get("audit_tag"), "A002 L3 function unlinked");
        assertEquals("MISSING_C", a2.get("risk_reason"), "A002 L4 reason");

        // Row A003: broken at Hop 1 (ClassB missing)
        Map<String, String> a3 = byA1.get("A003");
        assertEquals("N/A", a3.get("b_main_x"), "A003 Hop 1 missing default");
        assertEquals("NONE", a3.get("b_latest_sub_x"), "A003 list pick missing default");
        assertEquals("0.00", a3.get("b_valid_sum"), "A003 empty list sum");
        assertEquals("DEF_A3", a3.get("coalesced_val"), "A003 coalesce falls all the way to a.defVal");
        assertEquals("MISSING_B", a3.get("risk_reason"), "A003 L4 reason");
        assertEquals("HIGH", a3.get("risk_grade"), "A003 L4 grade");

        // Row A004: Hop 2 succeeds, Hop 3 fails composite key (Y400, B) != (Y400, A)
        Map<String, String> a4 = byA1.get("A004");
        assertEquals("ValidC_400", a4.get("c_name"), "A004 Hop 2 hits C");
        assertEquals("", a4.get("d_z"), "A004 Hop 3 composite key mismatch -> null short-circuit");
        assertEquals("MISSING_D", a4.get("risk_reason"), "A004 L4 reason");

        pass("testFull4HopAndHeterogeneousRules");
    }

    private static void testDeadJoinPruning(
            DomainRelationCatalog domain,
            FieldGroupCatalog groups,
            ConfigLoader loader,
            Path configDir,
            Map<String, List<Map<String, Object>>> sampleData,
            Path outDir) throws Exception {
        JoinDagPlanner planner = new JoinDagPlanner(new DemoExtensions().buildRegistry());
        ConsumerSpec spec = loader.loadConsumer(
                configDir.resolve("consumers/consumer_02_pruned_1hop.json"), groups);
        CompiledCsvPlan plan = planner.compile(domain, spec);

        // Only a -> b_list -> b_main should remain; c, d, e_list MUST be pruned!
        assertEquals(List.of("a", "b_list", "b_main"), plan.activeAliases(),
                "Dead-Join Pruning should remove unused c, d, e_list hops");
        assertEquals(false, plan.hasExpand(), "Pruned plan should use zero-alloc fast path");

        XmlDataContext freshCtx = new XmlDataContext(sampleData);
        ExecutionResult res = new CsvConsumerEngine().consumeToFile(
                plan, freshCtx, outDir.resolve("t2_pruned.csv"));
        assertTrue(res.success(), "consumer_02 should succeed");
        // baseFilter "flag == 'Y'" skips A003 -> 3 rows
        assertEquals(3L, res.rowCount(), "baseFilter should filter out A003 (flag=N)");
        // Only ClassB#k1 index should ever be built!
        assertEquals(Set.of("ClassB#k1"), freshCtx.getBuiltIndexKeys(),
                "Pruned consumer must NEVER build indexes on ClassC/ClassD/ClassE");

        pass("testDeadJoinPruning");
    }

    private static void testExpandLeftJoinAndRfc4180Csv(
            DomainRelationCatalog domain,
            FieldGroupCatalog groups,
            ConfigLoader loader,
            Path configDir,
            Map<String, List<Map<String, Object>>> sampleData,
            Path outDir) throws Exception {
        JoinDagPlanner planner = new JoinDagPlanner(new DemoExtensions().buildRegistry());
        ConsumerSpec spec = loader.loadConsumer(
                configDir.resolve("consumers/consumer_03_expand_1toN.json"), groups);
        CompiledCsvPlan plan = planner.compile(domain, spec);

        assertTrue(plan.hasExpand(), "consumer_03 should detect EXPAND cardinality");
        assertEquals(List.of("a", "b_exp", "c_exp"), plan.activeAliases(), "Only a -> b_exp -> c_exp active");

        XmlDataContext ctx = new XmlDataContext(sampleData);
        Path csvFile = outDir.resolve("t3_expand.csv");
        ExecutionResult res = new CsvConsumerEngine().consumeToFile(plan, ctx, csvFile);
        assertTrue(res.success(), "consumer_03 should succeed");
        // A001(4 B rows) + A002(1 B row) + A003(0 B rows -> 1 LEFT JOIN row) + A004(1 B row) = 7 data rows
        assertEquals(7L, res.rowCount(), "EXPAND LEFT JOIN total row count");

        List<List<String>> rows = parseRfc4180Csv(Files.readString(csvFile, StandardCharsets.UTF_8));
        assertEquals(8, rows.size(), "Header + 7 expanded rows");
        for (List<String> row : rows) {
            assertEquals(5, row.size(), "Fixed 5 columns across every expanded row");
        }
        // Verify A003 preserved as LEFT JOIN row with NO_B / NO_C
        boolean foundA003LeftJoin = rows.stream()
                .anyMatch(r -> "A003".equals(r.get(0)) && "NO_B".equals(r.get(1)) && "NO_C".equals(r.get(3)));
        assertTrue(foundA003LeftJoin, "A003 must be preserved with NO_B / NO_C (LEFT JOIN semantics)");

        // Verify A001 SUB row expanded & joined 2nd hop to ValidC_SubNew
        boolean foundSubHop2 = rows.stream()
                .anyMatch(r -> "A001".equals(r.get(0)) && "X_SUB_NEW".equals(r.get(2))
                        && "ValidC_SubNew".equals(r.get(3)) && "Hello, \"world\"\nLine2".equals(r.get(4)));
        assertTrue(foundSubHop2, "Expanded SUB row should reach 2nd hop ClassC and preserve RFC-4180 note");

        pass("testExpandLeftJoinAndRfc4180Csv");
    }

    private static void testCycleDetectionAtCompileTime(DomainRelationCatalog domain) {
        JoinDagPlanner planner = new JoinDagPlanner(new DemoExtensions().buildRegistry());
        RelationSpec cyc1 = new RelationSpec("cyc_x", "cyc_y", List.of("k"), "ClassB", List.of("k1"),
                null, null, Collections.emptyList(), null, null, JoinCardinality.FIRST);
        RelationSpec cyc2 = new RelationSpec("cyc_y", "cyc_x", List.of("k"), "ClassC", List.of("k2"),
                null, null, Collections.emptyList(), null, null, JoinCardinality.FIRST);
        ColumnSpec col = new ColumnSpec(null, "bad", "cyc_x.val", null, null, null, null, null,
                Collections.emptyList(), null, null, Collections.emptyList(), Collections.emptyList(),
                null, Collections.emptyList(), "");
        ConsumerSpec cyclicSpec = new ConsumerSpec(
                "cyclic_consumer", null, null, null, "cyclic.csv", true, List.of(cyc1, cyc2), List.of(col));

        boolean threwCycleError = false;
        try {
            planner.compile(domain, cyclicSpec);
        } catch (IllegalArgumentException e) {
            threwCycleError = e.getMessage().contains("Circular relation dependency");
        }
        assertTrue(threwCycleError, "Compiler must reject circular Join DAG at startup");
        pass("testCycleDetectionAtCompileTime");
    }

    private static void testFaultIsolationInFanOutDispatcher(
            DomainRelationCatalog domain,
            Map<String, List<Map<String, Object>>> sampleData,
            Path outDir) {
        ExtensionRegistry registry = new DemoExtensions().buildRegistry();
        registry.registerFunction("alwaysBoom", (row, ctx, args) -> {
            throw new RuntimeException("Simulated localized business bug");
        });
        JoinDagPlanner planner = new JoinDagPlanner(registry);

        ConsumerSpec okSpec = new ConsumerSpec("ok_consumer", null, null, null, "ok.csv", true,
                Collections.emptyList(), List.of(new ColumnSpec(null, "a1", "a.a1", null, null, null,
                null, null, Collections.emptyList(), null, null, Collections.emptyList(),
                Collections.emptyList(), null, Collections.emptyList(), "")));
        ConsumerSpec boomSpec = new ConsumerSpec("boom_consumer", null, null, null, "boom.csv", true,
                Collections.emptyList(), List.of(new ColumnSpec(null, "bad", null, null, null, null,
                null, null, Collections.emptyList(), null, "alwaysBoom", Collections.emptyList(),
                Collections.emptyList(), null, Collections.emptyList(), "")));

        List<CompiledCsvPlan> plans = List.of(
                planner.compile(domain, okSpec),
                planner.compile(domain, boomSpec)
        );
        XmlDataContext ctx = new XmlDataContext(sampleData);
        try (FanOutDispatcher dispatcher = new FanOutDispatcher(new CsvConsumerEngine(), 2)) {
            List<ExecutionResult> results = dispatcher.dispatchAll(plans, ctx, outDir.resolve("fault"), Map.of());
            assertEquals(2, results.size(), "Both consumer results returned");
            assertTrue(results.get(0).success(), "Healthy consumer must succeed despite sibling failure");
            assertEquals(false, results.get(1).success(), "Throwing consumer must be reported as failed");
            assertTrue(results.get(1).error() != null, "Failure cause must be captured");
        }
        pass("testFaultIsolationInFanOutDispatcher");
    }

    private static void testSharedIndexesAcross50ConcurrentConsumers(
            DomainRelationCatalog domain,
            Map<String, List<Map<String, Object>>> sampleData,
            Path outDir) {
        JoinDagPlanner planner = new JoinDagPlanner(new DemoExtensions().buildRegistry());
        List<ConsumerSpec> fiftySpecs = SampleDataGenerator.buildBenchmarkConsumerSpecs(50, 200);
        List<CompiledCsvPlan> plans = fiftySpecs.stream().map(s -> planner.compile(domain, s)).toList();

        XmlDataContext sharedCtx = new XmlDataContext(sampleData);
        try (FanOutDispatcher dispatcher = new FanOutDispatcher(new CsvConsumerEngine(), 8)) {
            List<ExecutionResult> results = dispatcher.dispatchAll(
                    plans, sharedCtx, outDir.resolve("fifty-check"), Map.of());
            assertEquals(50, results.size(), "50 results");
            for (ExecutionResult r : results) {
                assertTrue(r.success(), "Consumer failed: " + r.consumerId() + " -> " + r.error());
                assertEquals(200, r.columnCount(), "Every consumer writes exact 200 fixed columns");
                assertEquals(4L, r.rowCount(), "4 rows written");
            }
        }
        // Across ALL 50 concurrent consumers, only 4 distinct secondary indexes should EVER be built!
        assertEquals(4, sharedCtx.getIndexBuildCount(),
                "50 concurrent consumers must share the exact 4 lazy secondary indexes (built once each)");
        assertEquals(Set.of("ClassB#k1", "ClassC#k2", "ClassD#k3|type", "ClassE#k4"),
                sharedCtx.getBuiltIndexKeys(),
                "Built index keys match expected 4 hops");
        pass("testSharedIndexesAcross50ConcurrentConsumers");
    }

    // ---- Strict RFC-4180 CSV parser for test verification ----

    private static List<List<String>> parseRfc4180Csv(String content) {
        List<List<String>> rows = new ArrayList<>();
        List<String> currentRow = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean inQuotes = false;
        int i = 0;
        int n = content.length();

        while (i < n) {
            char c = content.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < n && content.charAt(i + 1) == '"') {
                        cell.append('"');
                        i += 2;
                    } else {
                        inQuotes = false;
                        i++;
                    }
                } else {
                    cell.append(c);
                    i++;
                }
            } else {
                if (c == '"') {
                    inQuotes = true;
                    i++;
                } else if (c == ',') {
                    currentRow.add(cell.toString());
                    cell.setLength(0);
                    i++;
                } else if (c == '\n' || c == '\r') {
                    if (c == '\r' && i + 1 < n && content.charAt(i + 1) == '\n') i++;
                    currentRow.add(cell.toString());
                    cell.setLength(0);
                    rows.add(currentRow);
                    currentRow = new ArrayList<>();
                    i++;
                } else {
                    cell.append(c);
                    i++;
                }
            }
        }
        if (cell.length() > 0 || !currentRow.isEmpty()) {
            currentRow.add(cell.toString());
            rows.add(currentRow);
        }
        return rows;
    }

    // ---- Tiny assertion helpers ----

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("Assertion failed: " + msg);
    }

    private static void assertEquals(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(msg + " | expected=<" + expected + "> actual=<" + actual + ">");
        }
    }

    private static void pass(String testName) {
        passed++;
        System.out.println("[PASS] " + testName);
    }
}
