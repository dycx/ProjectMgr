package com.demo.xmlconsumerv2;

import com.demo.xmlconsumerv2.config.ConfigLoader;
import com.demo.xmlconsumerv2.config.ConfigModels.ColumnSpec;
import com.demo.xmlconsumerv2.config.ConfigModels.ConsumerSpec;
import com.demo.xmlconsumerv2.config.ConfigModels.DomainRelationCatalog;
import com.demo.xmlconsumerv2.config.ConfigModels.ErrorPolicy;
import com.demo.xmlconsumerv2.config.ConfigModels.FieldGroupCatalog;
import com.demo.xmlconsumerv2.config.ConfigModels.JoinCardinality;
import com.demo.xmlconsumerv2.config.ConfigModels.LineSeparatorPolicy;
import com.demo.xmlconsumerv2.config.ConfigModels.OnMultiplePolicy;
import com.demo.xmlconsumerv2.config.ConfigModels.RelationSpec;
import com.demo.xmlconsumerv2.context.IndexedDataContext;
import com.demo.xmlconsumerv2.demo.DemoExtensions;
import com.demo.xmlconsumerv2.demo.SampleDataGenerator;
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
import com.demo.xmlconsumerv2.spi.ExtensionRegistry;
import com.demo.xmlconsumerv2.xml.StaxXmlCompactParser;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Exhaustive 16-case verification suite validating BOTH:
 * <ol>
 *   <li>100% preservation of all V1 capabilities &amp; expected outputs.</li>
 *   <li>Every P0/P1/P2 architectural fix, Super-DAG CSE, Bytecode CodeGen equivalence,
 *       atomic Temp-then-Rename cleanup, graded ErrorPolicy/DLQ, and static contract checks.</li>
 * </ol>
 */
public final class XmlConsumerV2ArchitectureTest {

    private static int passed = 0;

    public static void main(String[] args) throws Exception {
        Path projectRoot = args.length > 0 ? Path.of(args[0]) : Path.of(".");
        Path configDir = projectRoot.resolve("config");
        Path testOutDir = projectRoot.resolve("build/test-output");
        Files.createDirectories(testOutDir);

        ConfigLoader loader = new ConfigLoader();
        SourceSchemaCatalog schemaCatalog = loader.loadSourceSchema(configDir.resolve("xml-schema.json"));
        DomainRelationCatalog domain = loader.loadDomainRelations(configDir.resolve("domain-relations.json"));
        FieldGroupCatalog groups = loader.loadFieldGroups(configDir.resolve("field-groups.json"));

        Path sampleXml = testOutDir.resolve("deterministic_sample.xml");
        SampleDataGenerator.writeDeterministicSampleXml(sampleXml);
        StaxXmlCompactParser xmlParser = new StaxXmlCompactParser(schemaCatalog);
        IndexedDataContext sampleCtx = xmlParser.parse(sampleXml);

        // 1-6: Full V1 Regression + Super-DAG & Bytecode Equivalence
        testFull4HopAndHeterogeneousRules(domain, groups, schemaCatalog, loader, configDir, sampleCtx, testOutDir);
        testDeadJoinPruning(domain, groups, schemaCatalog, loader, configDir, sampleXml, schemaCatalog, testOutDir);
        testStreamingExpandLeftJoinAndRfc4180Csv(domain, groups, schemaCatalog, loader, configDir, sampleCtx, testOutDir);
        testCycleDetectionAtCompileTime(domain);
        testFaultIsolationAndAtomicTempFileCleanup(domain, sampleCtx, testOutDir);
        testSuperDag50ConsumersCseBytecodeEquivalenceAndSharedIndexes(domain, schemaCatalog, sampleXml, testOutDir);

        // 7-16: P0/P1/P2 Defect Regressions & Enterprise Safeguards
        testP0Fix1_EmptyXmlTagsNeverFalseJoinAndRespectDefault(testOutDir);
        testP0Fix2_HeterogeneousRawMapAndWhitespaceJoinKeys(testOutDir);
        testP0Fix3_Snowflake64BitLongPrecisionAndLeadingZeroStrings(testOutDir);
        testP0Fix4_MultiColumnSortAndStrictSortSyntax(domain);
        testP0Fix5_CompileTimeSchemaAndStaticSlotKindValidation(domain, schemaCatalog);
        testP0Fix6_BrokenHopListAggregationConsistency(domain, schemaCatalog, sampleCtx, testOutDir);
        testP1Fix_ReadOnlyImmutabilityInUserExtensions(domain, sampleCtx, testOutDir);
        testP1Fix_DuplicateOutputFilePlaceholderTraversalAndCartesianExpandGuards(domain, sampleCtx, testOutDir);
        testGradedErrorPolicies_FieldFallbackSkipRowDlqAndOnMultiple(testOutDir);
        testRfc4180CrlfBomFormulaSanitizationDatetimeAndLineage(domain, groups, loader, configDir, testOutDir);

        System.out.println("\nALL " + passed + " V2 ARCHITECTURE & REGRESSION TESTS PASSED!");
    }

    private static void testFull4HopAndHeterogeneousRules(
            DomainRelationCatalog domain,
            FieldGroupCatalog groups,
            SourceSchemaCatalog schema,
            ConfigLoader loader,
            Path configDir,
            IndexedDataContext sampleCtx,
            Path outDir) throws Exception {
        DemoExtensions ext = new DemoExtensions();
        JoinDagPlanner planner = new JoinDagPlanner(ext.buildRegistry(), schema, true);
        ConsumerSpec spec = loader.loadConsumer(
                configDir.resolve("consumers/consumer_01_full_4hop.json"), groups);
        CompiledCsvPlan plan = planner.compile(domain, spec);
        assertTrue(plan.projector().getClass().getName().contains("GeneratedRowProjector_"),
                "BytecodeProjectorCompiler must emit genuine loaded JVM bytecode class, got: "
                        + plan.projector().getClass().getName());

        Path csvFile = outDir.resolve("t1_full_4hop.csv");
        ExecutionResult res = new CsvConsumerEngine().consumeToFile(plan, sampleCtx, csvFile);

        assertTrue(res.success(), "consumer_01 should succeed: " + res.error());
        assertEquals(4L, res.rowCount(), "Expected 4 ClassA rows");
        assertEquals(20, res.columnCount(), "Expected exact 20 fixed CSV columns");
        assertEquals(4, ext.getRiskProviderInvocations(),
                "L4 DerivedSlotProvider should execute exactly once per ClassA row");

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

        // Row A001 (note: raw XML had "<a1> A001 </a1>", joined cleanly to "<k1>A001</k1>" and trimmed to "A001"!)
        Map<String, String> a1 = byA1.get("A001");
        assertTrue(a1 != null, "Padded <a1> A001 </a1> must trim to A001 and join cleanly");
        assertEquals("A", a1.get("biz_type"), "A001 biz_type");
        assertEquals("20261209", a1.get("created_ymd"), "A001 date converter");
        assertEquals("X100", a1.get("b_main_x"), "A001 b_main.x");
        assertEquals("X_SUB_NEW", a1.get("b_latest_sub_x"), "A001 latest active SUB x");
        assertEquals("170.75", a1.get("b_valid_sum"), "A001 sum of flag=Y ClassB records");
        assertEquals("3", a1.get("b_sub_count"), "A001 SUB count");
        assertEquals("X200", a1.get("b_backup_x"), "A001 localRelation b_backup via a.a2=A002");
        assertEquals("ValidC_100", a1.get("c_name"), "A001 Hop 2 filtered VALID ClassC");
        assertEquals("Z100", a1.get("d_z"), "A001 Hop 3 composite key (Y100, A) ClassD");
        assertEquals("SE******88", a1.get("d_secret_masked"), "A001 mask converter");
        assertEquals("50.00", a1.get("e_active_sum"), "A001 Hop 4 active ClassE sum");
        assertEquals("E1|E2", a1.get("e_codes"), "A001 Hop 4 sorted JOIN(code,|)");
        assertEquals("FROM_C_Y2", a1.get("coalesced_val"), "A001 coalesce skips empty b_main.x2 -> hits c.y2");
        assertEquals("50.00", a1.get("calc_price"), "A001 L2 expr bizType==A -> 12.50 * 4");
        assertEquals("BATCH-20261209:A001:Z100", a1.get("audit_tag"), "A001 L3 function reading ClassMeta");
        assertEquals("45", a1.get("risk_score"), "A001 L4 derived score");
        assertEquals("MEDIUM", a1.get("risk_grade"), "A001 L4 derived grade");
        assertEquals("FULL_CHAIN", a1.get("risk_reason"), "A001 L4 derived reason");
        assertEquals("Hello, \"world\"\nLine2", a1.get("note"), "A001 RFC-4180 round-trip note");

        // Row A002: broken at Hop 2
        Map<String, String> a2 = byA1.get("A002");
        assertEquals("X200", a2.get("b_main_x"), "A002 b_main.x");
        assertEquals("", a2.get("c_name"), "A002 Hop 2 short-circuit default");
        assertEquals("", a2.get("d_z"), "A002 Hop 3 short-circuit default");
        assertEquals("0.00", a2.get("e_active_sum"), "A002 Hop 4 short-circuit default");
        assertEquals("FROM_B_X2", a2.get("coalesced_val"), "A002 coalesce hits b_main.x2");
        assertEquals("88.80", a2.get("calc_price"), "A002 L2 expr bizType!=A -> fixedAmt");
        assertEquals("BATCH-20261209:A002:UNLINKED", a2.get("audit_tag"), "A002 L3 function unlinked");
        assertEquals("MISSING_C", a2.get("risk_reason"), "A002 L4 reason");

        // Row A003: broken at Hop 1 (must NOT false-join GhostEmptyKeyC!)
        Map<String, String> a3 = byA1.get("A003");
        assertEquals("N/A", a3.get("b_main_x"), "A003 Hop 1 missing default");
        assertEquals("NONE", a3.get("b_latest_sub_x"), "A003 list pick missing default");
        assertEquals("0.00", a3.get("b_valid_sum"), "A003 empty list sum");
        assertEquals("DEF_A3", a3.get("coalesced_val"), "A003 coalesce falls to a.defVal");
        assertEquals("MISSING_B", a3.get("risk_reason"), "A003 L4 reason");
        assertEquals("HIGH", a3.get("risk_grade"), "A003 L4 grade");

        // Row A004: Hop 3 composite key mismatch
        Map<String, String> a4 = byA1.get("A004");
        assertEquals("ValidC_400", a4.get("c_name"), "A004 Hop 2 hits C");
        assertEquals("", a4.get("d_z"), "A004 Hop 3 composite key mismatch -> null short-circuit");
        assertEquals("MISSING_D", a4.get("risk_reason"), "A004 L4 reason");

        pass("testFull4HopAndHeterogeneousRules");
    }

    private static void testDeadJoinPruning(
            DomainRelationCatalog domain,
            FieldGroupCatalog groups,
            SourceSchemaCatalog schema,
            ConfigLoader loader,
            Path configDir,
            Path sampleXml,
            SourceSchemaCatalog parseSchema,
            Path outDir) throws Exception {
        JoinDagPlanner planner = new JoinDagPlanner(new DemoExtensions().buildRegistry(), schema, true);
        ConsumerSpec spec = loader.loadConsumer(
                configDir.resolve("consumers/consumer_02_pruned_1hop.json"), groups);
        CompiledCsvPlan plan = planner.compile(domain, spec);

        assertEquals(List.of("a", "b_list", "b_main"), plan.activeAliases(),
                "Dead-Join Pruning should remove unused c, d, e_list hops");
        assertEquals(false, plan.hasExpand(), "Pruned plan should use non-expand fast path");

        IndexedDataContext freshCtx = new StaxXmlCompactParser(parseSchema).parse(sampleXml);
        ExecutionResult res = new CsvConsumerEngine().consumeToFile(
                plan, freshCtx, outDir.resolve("t2_pruned.csv"));
        assertTrue(res.success(), "consumer_02 should succeed");
        assertEquals(3L, res.rowCount(), "baseFilter should filter out A003 (flag=N)");
        assertEquals(Set.of("ClassB#k1"), freshCtx.getBuiltIndexKeys(),
                "Pruned consumer must NEVER build indexes on ClassC/ClassD/ClassE");

        pass("testDeadJoinPruning");
    }

    private static void testStreamingExpandLeftJoinAndRfc4180Csv(
            DomainRelationCatalog domain,
            FieldGroupCatalog groups,
            SourceSchemaCatalog schema,
            ConfigLoader loader,
            Path configDir,
            IndexedDataContext sampleCtx,
            Path outDir) throws Exception {
        JoinDagPlanner planner = new JoinDagPlanner(new DemoExtensions().buildRegistry(), schema, true);
        ConsumerSpec spec = loader.loadConsumer(
                configDir.resolve("consumers/consumer_03_expand_1toN.json"), groups);
        CompiledCsvPlan plan = planner.compile(domain, spec);

        assertTrue(plan.hasExpand(), "consumer_03 should detect EXPAND cardinality");
        assertEquals(List.of("a", "b_exp", "c_exp"), plan.activeAliases(), "Only a -> b_exp -> c_exp active");

        Path csvFile = outDir.resolve("t3_expand.csv");
        ExecutionResult res = new CsvConsumerEngine().consumeToFile(plan, sampleCtx, csvFile);
        assertTrue(res.success(), "consumer_03 should succeed");
        assertEquals(7L, res.rowCount(), "EXPAND LEFT JOIN total row count");

        List<List<String>> rows = parseRfc4180Csv(Files.readString(csvFile, StandardCharsets.UTF_8));
        assertEquals(8, rows.size(), "Header + 7 expanded rows");
        for (List<String> row : rows) {
            assertEquals(5, row.size(), "Fixed 5 columns across every expanded row");
        }
        boolean foundA003LeftJoin = rows.stream()
                .anyMatch(r -> "A003".equals(r.get(0)) && "NO_B".equals(r.get(1)) && "NO_C".equals(r.get(3)));
        assertTrue(foundA003LeftJoin, "A003 must be preserved with NO_B / NO_C (LEFT JOIN semantics)");

        boolean foundSubHop2 = rows.stream()
                .anyMatch(r -> "A001".equals(r.get(0).trim()) && "X_SUB_NEW".equals(r.get(2))
                        && "ValidC_SubNew".equals(r.get(3)) && "Hello, \"world\"\nLine2".equals(r.get(4)));
        assertTrue(foundSubHop2, "Expanded SUB row should reach 2nd hop ClassC and preserve RFC-4180 note");

        pass("testStreamingExpandLeftJoinAndRfc4180Csv");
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

        assertThrows(IllegalArgumentException.class, "Circular relation dependency",
                () -> planner.compile(domain, cyclicSpec));
        pass("testCycleDetectionAtCompileTime");
    }

    private static void testFaultIsolationAndAtomicTempFileCleanup(
            DomainRelationCatalog domain,
            IndexedDataContext sampleCtx,
            Path outDir) throws Exception {
        ExtensionRegistry registry = new DemoExtensions().buildRegistry();
        AtomicIntegerCompat rowCounter = new AtomicIntegerCompat();
        registry.registerFunction("boomOnThirdRow", (row, ctx, args) -> {
            if (rowCounter.inc() == 3) {
                throw new RuntimeException("Simulated mid-file crash after writing 2 rows");
            }
            return "OK";
        });
        JoinDagPlanner planner = new JoinDagPlanner(registry);

        ConsumerSpec okSpec = new ConsumerSpec("ok_consumer", null, null, null, "ok.csv", true,
                Collections.emptyList(), List.of(new ColumnSpec(null, "a1", "a.a1", null, null, null,
                null, null, Collections.emptyList(), null, null, Collections.emptyList(),
                Collections.emptyList(), null, List.of("trim"), "")));
        ConsumerSpec boomSpec = new ConsumerSpec("boom_consumer", null, null, null, "boom.csv", true,
                Collections.emptyList(), List.of(new ColumnSpec(null, "bad", null, null, null, null,
                null, null, Collections.emptyList(), null, "boomOnThirdRow", Collections.emptyList(),
                Collections.emptyList(), null, Collections.emptyList(), "")));

        Path faultDir = outDir.resolve("fault-atomic");
        if (Files.exists(faultDir)) {
            try (Stream<Path> s = Files.list(faultDir)) {
                for (Path p : s.toList()) Files.deleteIfExists(p);
            }
        }
        List<CompiledCsvPlan> plans = planner.compileAll(domain, List.of(okSpec, boomSpec));
        try (SuperDagFanOutEngine dispatcher = new SuperDagFanOutEngine(new CsvConsumerEngine(), 2)) {
            List<ExecutionResult> results = dispatcher.dispatchAll(plans, sampleCtx, faultDir, Map.of());
            assertEquals(2, results.size(), "Both consumer results returned");
            assertTrue(results.get(0).success(), "Healthy consumer must succeed despite sibling failure");
            assertEquals(false, results.get(1).success(), "Throwing consumer must fail");
        }
        assertTrue(Files.exists(faultDir.resolve("ok.csv")), "ok.csv must be atomically committed");
        assertEquals(false, Files.exists(faultDir.resolve("boom.csv")),
                "Half-written boom.csv MUST NOT exist on disk after failure");
        try (Stream<Path> files = Files.list(faultDir)) {
            List<String> names = files.map(p -> p.getFileName().toString()).toList();
            assertEquals(List.of("ok.csv"), names, "All temporary .tmp files must be cleaned up on failure");
        }
        pass("testFaultIsolationAndAtomicTempFileCleanup");
    }

    private static void testSuperDag50ConsumersCseBytecodeEquivalenceAndSharedIndexes(
            DomainRelationCatalog domain,
            SourceSchemaCatalog schema,
            Path sampleXml,
            Path outDir) throws Exception {
        DemoExtensions superExt = new DemoExtensions();
        List<ConsumerSpec> fiftySpecs = SampleDataGenerator.buildBenchmarkConsumerSpecs(50, 200);

        // Path A: Merged Super-DAG + Bytecode CodeGen
        JoinDagPlanner rawPlanner = new JoinDagPlanner(superExt.buildRegistry(), schema, false);
        List<CompiledCsvPlan> rawPlans = rawPlanner.compileAll(domain, fiftySpecs);
        SuperDagPlanner superPlanner = new SuperDagPlanner(schema, true);
        SuperDagPlan superPlan = superPlanner.buildSuperPlan(rawPlans);

        assertEquals(6, superPlan.totalCompiledJoinSteps(),
                "50 consumers' 232 join steps must collapse to 6 shared Super-DAG steps");
        assertTrue(superPlan.mergedGroups().get(0).consumers().get(0).projector()
                        .getClass().getName().contains("GeneratedRowProjector_"),
                "Super-DAG batch must use genuine bytecode-compiled RowProjectors");
        assertTrue(superPlan.totalHoistedColumnComputes() >= 3,
                "Repeated SUM/expr extractors across 33 consumers must be hoisted via CSE");

        IndexedDataContext sharedCtx = new StaxXmlCompactParser(schema).parse(sampleXml);
        Path superOutDir = outDir.resolve("fifty-superdag");
        try (SuperDagFanOutEngine dispatcher = new SuperDagFanOutEngine(new CsvConsumerEngine(), superPlanner, 8)) {
            List<ExecutionResult> results = dispatcher.dispatchAll(
                    superPlan, rawPlans, sharedCtx, superOutDir, Map.of(), new ExecutionMetrics());
            assertEquals(50, results.size(), "50 results");
            for (ExecutionResult r : results) {
                assertTrue(r.success(), "Consumer failed: " + r.consumerId() + " -> " + r.error());
                assertEquals(200, r.columnCount(), "Exact 200 columns");
                assertEquals(4L, r.rowCount(), "4 rows written");
            }
        }
        assertEquals(4, sharedCtx.getIndexBuildCount(), "4 shared indexes built once each");
        assertEquals(Set.of("ClassB#k1", "ClassC#k2", "ClassD#k3|type", "ClassE#k4"),
                sharedCtx.getBuiltIndexKeys(), "Built index keys");
        // Crucial V2 CSE proof: L4 calc_risk_bundle ran ONCE per ClassA row (4 times), NOT 33 * 4 = 132 times!
        assertEquals(4, superExt.getRiskProviderInvocations(),
                "Super-DAG CSE must execute L4 calc_risk_bundle ONCE per ClassA row across all 33 consumers");

        // Path B: Standalone Interpreted Engine (verify byte-for-byte identical CSV output!)
        JoinDagPlanner interpPlanner = new JoinDagPlanner(new DemoExtensions().buildRegistry(), schema, false);
        CsvConsumerEngine singleEngine = new CsvConsumerEngine();
        Path interpDir = outDir.resolve("fifty-interpreted");
        for (int idx : List.of(0, 1, 2, 49)) {
            CompiledCsvPlan p = interpPlanner.compile(domain, fiftySpecs.get(idx));
            Path refFile = interpDir.resolve(p.fileName());
            ExecutionResult r = singleEngine.consumeToFile(p, sharedCtx, refFile);
            assertTrue(r.success(), "Interpreted baseline must succeed");
            String superCsv = Files.readString(superOutDir.resolve(p.fileName()), StandardCharsets.UTF_8);
            String interpCsv = Files.readString(refFile, StandardCharsets.UTF_8);
            assertEquals(interpCsv, superCsv,
                    "Super-DAG + Bytecode output must be byte-for-byte identical to standalone interpreted output");
        }
        pass("testSuperDag50ConsumersCseBytecodeEquivalenceAndSharedIndexes");
    }

    private static void testP0Fix1_EmptyXmlTagsNeverFalseJoinAndRespectDefault(Path outDir) throws Exception {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Dataset>
                  <Category name="ClassA">
                    <Module><id>A1</id><fk></fk><emptyAttr></emptyAttr></Module>
                    <Module><id>A2</id><fk>   </fk><emptyAttr/></Module>
                  </Category>
                  <Category name="ClassB">
                    <Module><bk></bk><secret>LEAKED_EMPTY_JOIN</secret></Module>
                    <Module><bk>   </bk><secret>LEAKED_BLANK_JOIN</secret></Module>
                  </Category>
                </Dataset>
                """;
        Path xmlFile = outDir.resolve("empty_tags.xml");
        Files.writeString(xmlFile, xml, StandardCharsets.UTF_8);
        IndexedDataContext ctx = new StaxXmlCompactParser().parse(xmlFile);

        DomainRelationCatalog dom = new DomainRelationCatalog("ClassA", "a", List.of(
                new RelationSpec("b", "a", List.of("fk"), "ClassB", List.of("bk"),
                        null, null, List.of(), null, null, JoinCardinality.EXPAND)
        ));
        ConsumerSpec spec = new ConsumerSpec("empty_tag_test", null, null, null, "empty_tag.csv", true,
                List.of(), List.of(
                new ColumnSpec(null, "id", "a.id", null, null, null, null, null,
                        List.of(), null, null, List.of(), List.of(), null, List.of(), ""),
                new ColumnSpec(null, "empty_with_def", "a.emptyAttr", null, null, null, null, null,
                        List.of(), null, null, List.of(), List.of(), null, List.of(), "DEF_APPLIED"),
                new ColumnSpec(null, "b_secret", "b.secret", null, null, null, null, null,
                        List.of(), null, null, List.of(), List.of(), null, List.of(), "NO_JOIN")
        ));
        CompiledCsvPlan plan = new JoinDagPlanner(new ExtensionRegistry()).compile(dom, spec);
        Path csv = outDir.resolve("empty_tag.csv");
        ExecutionResult res = new CsvConsumerEngine().consumeToFile(plan, ctx, csv);
        assertTrue(res.success(), "empty_tag_test must succeed");
        assertEquals(2L, res.rowCount(), "Empty/blank FK must NOT cartesian-expand against empty/blank target keys");

        List<List<String>> rows = parseRfc4180Csv(Files.readString(csv, StandardCharsets.UTF_8));
        assertEquals("DEF_APPLIED", rows.get(1).get(1), "<emptyAttr></emptyAttr> must trigger column default");
        assertEquals("NO_JOIN", rows.get(1).get(2), "<fk></fk> must NOT false-join <bk></bk>");
        assertEquals("DEF_APPLIED", rows.get(2).get(1), "<emptyAttr/> must trigger column default");
        assertEquals("NO_JOIN", rows.get(2).get(2), "Whitespace <fk>   </fk> must NOT false-join");
        pass("testP0Fix1_EmptyXmlTagsNeverFalseJoinAndRespectDefault");
    }

    private static void testP0Fix2_HeterogeneousRawMapAndWhitespaceJoinKeys(Path outDir) throws Exception {
        // Upstream passes Map<String, List<Map<String, Object>>> with Long, Integer, BigDecimal, padded String!
        Map<String, List<Map<String, Object>>> raw = new LinkedHashMap<>();
        raw.put("Orders", List.of(
                Map.of("oid", 1001L, "custKey", " 500 "),
                Map.of("oid", "1002", "custKey", new BigDecimal("600.00"))
        ));
        raw.put("Customers", List.of(
                Map.of("cid", 500, "name", "Alice"),          // Integer(500) joins String(" 500 ")
                Map.of("cid", 600L, "name", "Bob")            // Long(600L) joins BigDecimal("600.00")
        ));
        IndexedDataContext ctx = IndexedDataContext.fromRawMap(raw);

        DomainRelationCatalog dom = new DomainRelationCatalog("Orders", "o", List.of(
                new RelationSpec("cust", "o", List.of("custKey"), "Customers", List.of("cid"),
                        null, null, List.of(), null, null, JoinCardinality.FIRST)
        ));
        ConsumerSpec spec = new ConsumerSpec("hetero_map", null, null, null, "hetero.csv", true,
                List.of(), List.of(
                new ColumnSpec(null, "oid", "o.oid", null, null, null, null, null,
                        List.of(), null, null, List.of(), List.of(), null, List.of(), ""),
                new ColumnSpec(null, "cname", "cust.name", null, null, null, null, null,
                        List.of(), null, null, List.of(), List.of(), null, List.of(), "MISS")
        ));
        CompiledCsvPlan plan = new JoinDagPlanner(new ExtensionRegistry()).compile(dom, spec);
        Path csv = outDir.resolve("hetero.csv");
        new CsvConsumerEngine().consumeToFile(plan, ctx, csv);
        List<List<String>> rows = parseRfc4180Csv(Files.readString(csv, StandardCharsets.UTF_8));
        assertEquals("Alice", rows.get(1).get(1), "String(' 500 ') must join Integer(500)");
        assertEquals("Bob", rows.get(2).get(1), "BigDecimal('600.00') must join Long(600L)");
        pass("testP0Fix2_HeterogeneousRawMapAndWhitespaceJoinKeys");
    }

    private static void testP0Fix3_Snowflake64BitLongPrecisionAndLeadingZeroStrings(Path outDir) throws Exception {
        // 9007199254740992L and 9007199254740993L collide to the SAME double in V1!
        Map<String, List<Map<String, Object>>> raw = Map.of(
                "T", List.of(Map.of(
                        "id1", 9007199254740992L,
                        "id2", 9007199254740993L,
                        "org", "0012",
                        "dept", "0034",
                        "sci", "1E2"
                )),
                "Events", List.of(
                        Map.of("k", "1", "ts", "2026-12-01"),
                        Map.of("k", "1", "ts", "2026-12-09")
                )
        );
        IndexedDataContext ctx = IndexedDataContext.fromRawMap(raw);
        DomainRelationCatalog dom = new DomainRelationCatalog("T", "t", List.of(
                new RelationSpec("ev", "t", List.of("org"), "Events", List.of("k"),
                        null, null, List.of(), null, null, JoinCardinality.LIST)
        ));
        Map<String, List<Map<String, Object>>> raw2 = new LinkedHashMap<>(raw);
        raw2.put("T", List.of(Map.of(
                "id1", 9007199254740992L,
                "id2", 9007199254740993L,
                "org", "0012",
                "dept", "0034",
                "sci", "1E2",
                "ek", "1"
        )));
        ctx = IndexedDataContext.fromRawMap(raw2);
        dom = new DomainRelationCatalog("T", "t", List.of(
                new RelationSpec("ev", "t", List.of("ek"), "Events", List.of("k"),
                        null, null, List.of(), null, null, JoinCardinality.LIST)
        ));

        ConsumerSpec spec = new ConsumerSpec("precision_test", null, null, null, "precision.csv", true,
                List.of(), List.of(
                new ColumnSpec(null, "snowflake_eq", null, null, null, null, null, null,
                        List.of(), "t.id1 == t.id2 ? 'COLLIDED_BUG' : 'DISTINCT_OK'", null, List.of(), List.of(), null, List.of(), ""),
                new ColumnSpec(null, "code_plus", null, null, null, null, null, null,
                        List.of(), "t.org + t.dept", null, List.of(), List.of(), null, List.of(), ""),
                new ColumnSpec(null, "code_eq", null, null, null, null, null, null,
                        List.of(), "t.org == '12' ? 'BUG' : 'SAFE'", null, List.of(), List.of(), null, List.of(), ""),
                new ColumnSpec(null, "sci_eq", null, null, null, null, null, null,
                        List.of(), "t.sci == '100' ? 'BUG' : 'SAFE'", null, List.of(), List.of(), null, List.of(), ""),
                new ColumnSpec(null, "max_date", null, "ev", null, null, null, "MAX(ts)",
                        List.of(), null, null, List.of(), List.of(), null, List.of(), "")
        ));
        CompiledCsvPlan plan = new JoinDagPlanner(new ExtensionRegistry()).compile(dom, spec);
        Path csv = outDir.resolve("precision.csv");
        new CsvConsumerEngine().consumeToFile(plan, ctx, csv);
        List<String> row = parseRfc4180Csv(Files.readString(csv, StandardCharsets.UTF_8)).get(1);
        assertEquals("DISTINCT_OK", row.get(0), "64-bit Snowflake Longs > 2^53 must NOT lose precision");
        assertEquals("00120034", row.get(1), "Leading-zero code strings '0012' + '0034' must concatenate, not add to 46");
        assertEquals("SAFE", row.get(2), "'0012' == '12' must be false");
        assertEquals("SAFE", row.get(3), "'1E2' == '100' must be false");
        assertEquals("2026-12-09", row.get(4), "MAX(ts) must work on ISO date strings");
        pass("testP0Fix3_Snowflake64BitLongPrecisionAndLeadingZeroStrings");
    }

    private static void testP0Fix4_MultiColumnSortAndStrictSortSyntax(DomainRelationCatalog domain) {
        Map<String, List<Map<String, Object>>> raw = Map.of(
                "ClassA", List.of(Map.of("a1", "A1")),
                "ClassB", List.of(
                        Map.of("k1", "A1", "type", "MAIN", "updateTime", "20261209", "x", "X_SECOND"),
                        Map.of("k1", "A1", "type", "MAIN", "updateTime", "20261209", "x", "X_FIRST"),
                        Map.of("k1", "A1", "type", "MAIN", "updateTime", "20261201", "x", "X_OLD")
                )
        );
        IndexedDataContext ctx = IndexedDataContext.fromRawMap(raw);
        ConsumerSpec spec = new ConsumerSpec("multisort", null, null, null, "ms.csv", false,
                List.of(), List.of(new ColumnSpec(null, "bx", "b_main.x", null, null, null, null, null,
                List.of(), null, null, List.of(), List.of(), null, List.of(), "")));
        JoinDagPlanner planner = new JoinDagPlanner(new ExtensionRegistry());
        CompiledCsvPlan plan = planner.compile(domain, spec);
        // domain-relations.json has b_main sortBy: "updateTime DESC, x ASC"
        // In V1, "DESC," flipped to ASC and picked X_OLD! In V2 it picks 20261209 + tie-breaker X_FIRST!
        java.io.StringWriter sw = new java.io.StringWriter();
        try (com.demo.xmlconsumerv2.csv.AtomicCsvRowWriter w =
                     new com.demo.xmlconsumerv2.csv.AtomicCsvRowWriter(sw, 1)) {
            new CsvConsumerEngine().consume(plan, ctx, w, new ExecutionMetrics());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        assertEquals("X_FIRST\n", sw.toString(), "Multi-column 'updateTime DESC, x ASC' must sort DESC then tie-break ASC");

        // Typo in sort direction ("updateTime DES") must fail at compile time
        ConsumerSpec badSort = new ConsumerSpec("badsort", null, null, null, "bs.csv", true,
                List.of(), List.of(new ColumnSpec(null, "bx", null, "b_list", null, "updateTime DES", "x", null,
                List.of(), null, null, List.of(), List.of(), null, List.of(), "")));
        assertThrows(IllegalArgumentException.class, "Invalid sort direction",
                () -> planner.compile(domain, badSort));
        pass("testP0Fix4_MultiColumnSortAndStrictSortSyntax");
    }

    private static void testP0Fix5_CompileTimeSchemaAndStaticSlotKindValidation(
            DomainRelationCatalog domain, SourceSchemaCatalog schema) {
        JoinDagPlanner planner = new JoinDagPlanner(new DemoExtensions().buildRegistry(), schema, false);

        // 1. Field typo rejected by SourceSchemaCatalog
        ConsumerSpec typoSpec = new ConsumerSpec("typo", null, null, null, "t.csv", true,
                List.of(), List.of(new ColumnSpec(null, "h", "b_main.pirceTypo", null, null, null, null, null,
                List.of(), null, null, List.of(), List.of(), null, List.of(), "")));
        assertThrows(IllegalArgumentException.class, "unknown field 'ClassB.pirceTypo'",
                () -> planner.compile(domain, typoSpec));

        // 2. LIST slot misused as direct RECORD ref ("b_list.x")
        ConsumerSpec listAsRec = new ConsumerSpec("list_as_rec", null, null, null, "l.csv", true,
                List.of(), List.of(new ColumnSpec(null, "h", "b_list.x", null, null, null, null, null,
                List.of(), null, null, List.of(), List.of(), null, List.of(), "")));
        assertThrows(IllegalArgumentException.class, "LIST slot",
                () -> planner.compile(domain, listAsRec));

        // 3. RECORD slot misused as fromList ("b_main")
        ConsumerSpec recAsList = new ConsumerSpec("rec_as_list", null, null, null, "r.csv", true,
                List.of(), List.of(new ColumnSpec(null, "h", null, "b_main", null, null, "x", null,
                List.of(), null, null, List.of(), List.of(), null, List.of(), "")));
        assertThrows(IllegalArgumentException.class, "cardinality=LIST, got RECORD",
                () -> planner.compile(domain, recAsList));

        // 4. Cross-alias reference inside record-level filter ("a.bizType == 'A'" inside ClassC filter)
        RelationSpec badFilterRel = new RelationSpec("c_bad", "b_main", List.of("x"), "ClassC", List.of("k2"),
                null, null, List.of(), "a.bizType == 'A'", null, JoinCardinality.FIRST);
        ConsumerSpec crossFilterSpec = new ConsumerSpec("cross_filter", null, null, null, "cf.csv", true,
                List.of(badFilterRel), List.of(new ColumnSpec(null, "h", "c_bad.cName", null, null, null, null, null,
                List.of(), null, null, List.of(), List.of(), null, List.of(), "")));
        assertThrows(IllegalArgumentException.class, "Invalid cross-alias reference",
                () -> planner.compile(domain, crossFilterSpec));

        // 5. Duplicate CSV headers rejected
        ColumnSpec c1 = new ColumnSpec(null, "dup_col", "a.a1", null, null, null, null, null,
                List.of(), null, null, List.of(), List.of(), null, List.of(), "");
        ConsumerSpec dupHdr = new ConsumerSpec("dup_hdr", null, null, null, "d.csv", true,
                List.of(), List.of(c1, c1));
        assertThrows(IllegalArgumentException.class, "duplicate column header",
                () -> planner.compile(domain, dupHdr));

        pass("testP0Fix5_CompileTimeSchemaAndStaticSlotKindValidation");
    }

    private static void testP0Fix6_BrokenHopListAggregationConsistency(
            DomainRelationCatalog domain,
            SourceSchemaCatalog schema,
            IndexedDataContext sampleCtx,
            Path outDir) throws Exception {
        // Notice defaultValue is "" (NOT "0") — COUNT() must still output "0" even when Hop 2/3 broke e_list to null!
        ConsumerSpec spec = new ConsumerSpec("broken_hop_agg", null, null, null, "bha.csv", true,
                List.of(), List.of(
                new ColumnSpec(null, "a1", "a.a1", null, null, null, null, null,
                        List.of(), null, null, List.of(), List.of(), null, List.of("trim"), ""),
                new ColumnSpec(null, "e_cnt", null, "e_list", null, null, null, "COUNT()",
                        List.of(), null, null, List.of(), List.of(), null, List.of(), "")
        ));
        CompiledCsvPlan plan = new JoinDagPlanner(new ExtensionRegistry(), schema, true).compile(domain, spec);
        Path csv = outDir.resolve("bha.csv");
        new CsvConsumerEngine().consumeToFile(plan, sampleCtx, csv);
        List<List<String>> rows = parseRfc4180Csv(Files.readString(csv, StandardCharsets.UTF_8));
        assertEquals("3", rows.get(1).get(1), "A001 has 3 total ClassE rows");
        assertEquals("0", rows.get(2).get(1), "A002 (broken at Hop 2) COUNT() must return '0', not empty string");
        assertEquals("0", rows.get(3).get(1), "A003 (broken at Hop 1) COUNT() must return '0', not empty string");
        pass("testP0Fix6_BrokenHopListAggregationConsistency");
    }

    private static void testP1Fix_ReadOnlyImmutabilityInUserExtensions(
            DomainRelationCatalog domain, IndexedDataContext sampleCtx, Path outDir) {
        ExtensionRegistry reg = new ExtensionRegistry();
        reg.registerFunction("tryMutateSharedState", (row, ctx, args) -> {
            boolean blockedListMutation = false;
            boolean blockedRecordMutation = false;
            try {
                row.getList("b_list").clear();
            } catch (UnsupportedOperationException expected) {
                blockedListMutation = true;
            }
            try {
                row.getRecord("a").put("a1", "CORRUPTED");
            } catch (UnsupportedOperationException expected) {
                blockedRecordMutation = true;
            }
            return (blockedListMutation && blockedRecordMutation) ? "IMMUTABLE_SAFE" : "MUTATION_LEAKED";
        });
        ConsumerSpec spec = new ConsumerSpec("imm_test", null, null, null, "imm.csv", true,
                List.of(), List.of(new ColumnSpec(null, "check", null, null, null, null, null, null,
                List.of(), null, "tryMutateSharedState", List.of("b_list"), List.of("b_list"), null, List.of(), "")));
        CompiledCsvPlan plan = new JoinDagPlanner(reg).compile(domain, spec);
        ExecutionResult res = new CsvConsumerEngine().consumeToFile(plan, sampleCtx, outDir.resolve("imm.csv"));
        assertTrue(res.success(), "Immutability probe consumer should succeed");
        try {
            String out = Files.readString(res.outputFile(), StandardCharsets.UTF_8);
            assertTrue(out.contains("IMMUTABLE_SAFE"), "Both List and Record mutations must be blocked");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        pass("testP1Fix_ReadOnlyImmutabilityInUserExtensions");
    }

    private static void testP1Fix_DuplicateOutputFilePlaceholderTraversalAndCartesianExpandGuards(
            DomainRelationCatalog domain, IndexedDataContext sampleCtx, Path outDir) {
        JoinDagPlanner planner = new JoinDagPlanner(new ExtensionRegistry());
        ColumnSpec a1Col = new ColumnSpec(null, "a1", "a.a1", null, null, null, null, null,
                List.of(), null, null, List.of(), List.of(), null, List.of(), "");

        // 1. Duplicate target file collision rejected
        CompiledCsvPlan p1 = planner.compile(domain, new ConsumerSpec("c1", null, null, null, "same.csv", true, List.of(), List.of(a1Col)));
        CompiledCsvPlan p2 = planner.compile(domain, new ConsumerSpec("c2", null, null, null, "same.csv", true, List.of(), List.of(a1Col)));
        try (SuperDagFanOutEngine eng = new SuperDagFanOutEngine(new CsvConsumerEngine(), 2)) {
            assertThrows(IllegalArgumentException.class, "Duplicate output CSV file collision",
                    () -> eng.dispatchAll(List.of(p1, p2), sampleCtx, outDir.resolve("dup"), Map.of()));

            // 2. Unresolved placeholder rejected
            CompiledCsvPlan pUnres = planner.compile(domain, new ConsumerSpec("cu", null, null, null, "out_${missing}.csv", true, List.of(), List.of(a1Col)));
            assertThrows(IllegalArgumentException.class, "Unresolved placeholder",
                    () -> eng.dispatchAll(List.of(pUnres), sampleCtx, outDir.resolve("dup"), Map.of()));

            // 3. Path traversal rejected
            CompiledCsvPlan pTrav = planner.compile(domain, new ConsumerSpec("ct", null, null, null, "../escape.csv", true, List.of(), List.of(a1Col)));
            assertThrows(IllegalArgumentException.class, "Path traversal rejected",
                    () -> eng.dispatchAll(List.of(pTrav), sampleCtx, outDir.resolve("dup"), Map.of()));
        }

        // 4. Parallel-branch cartesian EXPAND (Chasm Trap) rejected at compile time
        RelationSpec exp1 = new RelationSpec("b_exp1", "a", List.of("a1"), "ClassB", List.of("k1"),
                null, null, List.of(), null, null, JoinCardinality.EXPAND);
        RelationSpec exp2 = new RelationSpec("b_exp2", "a", List.of("a2"), "ClassB", List.of("k1"),
                null, null, List.of(), null, null, JoinCardinality.EXPAND);
        ConsumerSpec chasmSpec = new ConsumerSpec("chasm", null, null, null, "chasm.csv", true,
                List.of(exp1, exp2), List.of(
                new ColumnSpec(null, "x1", "b_exp1.x", null, null, null, null, null, List.of(), null, null, List.of(), List.of(), null, List.of(), ""),
                new ColumnSpec(null, "x2", "b_exp2.x", null, null, null, null, null, List.of(), null, null, List.of(), List.of(), null, List.of(), "")
        ));
        assertThrows(IllegalArgumentException.class, "Parallel-branch cartesian EXPAND",
                () -> planner.compile(domain, chasmSpec));

        pass("testP1Fix_DuplicateOutputFilePlaceholderTraversalAndCartesianExpandGuards");
    }

    private static void testGradedErrorPolicies_FieldFallbackSkipRowDlqAndOnMultiple(Path outDir) throws Exception {
        Map<String, List<Map<String, Object>>> dirtyData = Map.of(
                "ClassA", List.of(
                        Map.of("id", "1", "amt", "12.345", "dt", "2026-12-09"),
                        Map.of("id", "2", "amt", "CORRUPT_AMT", "dt", "BAD_DATE")
                ),
                "ClassB", List.of(
                        Map.of("k", "1", "v", "B1"),
                        Map.of("k", "1", "v", "B2") // duplicate match for id=1!
                )
        );
        IndexedDataContext ctx = IndexedDataContext.fromRawMap(dirtyData);
        DomainRelationCatalog dom = new DomainRelationCatalog("ClassA", "a", List.of());
        JoinDagPlanner planner = new JoinDagPlanner(new ExtensionRegistry());

        List<ColumnSpec> cols = List.of(
                new ColumnSpec(null, "id", "a.id", null, null, null, null, null, List.of(), null, null, List.of(), List.of(), null, List.of(), ""),
                new ColumnSpec(null, "amt", "a.amt", null, null, null, null, null, List.of(), null, null, List.of(), List.of(), null, List.of("scale:2"), "-1.00"),
                new ColumnSpec(null, "dt", "a.dt", null, null, null, null, null, List.of(), null, null, List.of(), List.of(), null, List.of("date:yyyy-MM-dd->yyyyMMdd"), "19700101")
        );

        // 1. FIELD_FALLBACK keeps both rows, substitutes defaults on row 2, and records 2 fallback audit counts
        ConsumerSpec fbSpec = new ConsumerSpec(
                "fb_consumer", "ClassA", "a", null, "fb.csv", true, 3,
                LineSeparatorPolicy.LF, ',', "UTF-8", false, false,
                ErrorPolicy.FIELD_FALLBACK, 0, false, List.of(), cols);
        ExecutionResult fbRes = new CsvConsumerEngine().consumeToFile(
                planner.compile(dom, fbSpec), ctx, outDir.resolve("fb.csv"));
        assertTrue(fbRes.success(), "FIELD_FALLBACK must succeed");
        assertEquals(2L, fbRes.rowCount(), "Both rows written");
        assertEquals(2L, fbRes.fallbackFields(), "2 dirty fields recorded in fallback metrics");
        List<List<String>> fbRows = parseRfc4180Csv(Files.readString(fbRes.outputFile(), StandardCharsets.UTF_8));
        assertEquals(List.of("2", "-1.00", "19700101"), fbRows.get(2), "Row 2 dirty fields fell back to defaults");

        // 2. SKIP_ROW_WITH_LIMIT skips dirty row 2 into .dlq.log and commits clean row 1
        ConsumerSpec dlqSpec = new ConsumerSpec(
                "dlq_consumer", "ClassA", "a", null, "dlq.csv", true, 3,
                LineSeparatorPolicy.LF, ',', "UTF-8", false, false,
                ErrorPolicy.SKIP_ROW_WITH_LIMIT, 1, false, List.of(), cols);
        Path dlqTarget = outDir.resolve("dlq.csv");
        ExecutionResult dlqRes = new CsvConsumerEngine().consumeToFile(
                planner.compile(dom, dlqSpec), ctx, dlqTarget);
        assertTrue(dlqRes.success(), "SKIP_ROW_WITH_LIMIT within threshold must succeed");
        assertEquals(1L, dlqRes.rowCount(), "1 clean row committed");
        assertEquals(1L, dlqRes.skippedRows(), "1 dirty row routed to DLQ");
        assertTrue(Files.exists(outDir.resolve("dlq.csv.dlq.log")), "DLQ sidecar log must be written");

        // 3. onMultiple=FAIL rejects silent 1:N ambiguity on FIRST join
        DomainRelationCatalog strict1to1Dom = new DomainRelationCatalog("ClassA", "a", List.of(
                new RelationSpec("b_strict", "a", List.of("id"), "ClassB", List.of("k"),
                        null, null, List.of(), List.of(), null, null, JoinCardinality.FIRST, OnMultiplePolicy.FAIL)
        ));
        ConsumerSpec strictSpec = new ConsumerSpec("strict_1to1", null, null, null, "s11.csv", true,
                List.of(), List.of(new ColumnSpec(null, "bv", "b_strict.v", null, null, null, null, null,
                List.of(), null, null, List.of(), List.of(), null, List.of(), "")));
        ExecutionResult strictRes = new CsvConsumerEngine().consumeToFile(
                planner.compile(strict1to1Dom, strictSpec), ctx, outDir.resolve("s11.csv"));
        assertEquals(false, strictRes.success(), "onMultiple=FAIL must abort when FIRST matches 2 rows");
        assertTrue(strictRes.error().getMessage().contains("Cardinality violation"), "Expected cardinality error");

        pass("testGradedErrorPolicies_FieldFallbackSkipRowDlqAndOnMultiple");
    }

    private static void testRfc4180CrlfBomFormulaSanitizationDatetimeAndLineage(
            DomainRelationCatalog domain,
            FieldGroupCatalog groups,
            ConfigLoader loader,
            Path configDir,
            Path outDir) throws Exception {
        Map<String, List<Map<String, Object>>> raw = Map.of(
                "ClassA", List.of(Map.of(
                        "id", "A1",
                        "ts", "2026-12-09 14:35:59",
                        "evil", "=CMD|' /C calc'!A0",
                        "negNum", "-123.45"
                ))
        );
        IndexedDataContext ctx = IndexedDataContext.fromRawMap(raw);
        DomainRelationCatalog dom = new DomainRelationCatalog("ClassA", "a", List.of());
        ConsumerSpec spec = new ConsumerSpec(
                " dialect_test", "ClassA", "a", null, "dialect.csv", true, 4,
                LineSeparatorPolicy.CRLF, ',', "UTF-8", true, true,
                ErrorPolicy.FAIL_FAST, 0, false, List.of(),
                List.of(
                        new ColumnSpec(null, "id", "a.id", null, null, null, null, null, List.of(), null, null, List.of(), List.of(), null, List.of(), ""),
                        new ColumnSpec(null, "ts_out", "a.ts", null, null, null, null, null, List.of(), null, null, List.of(), List.of(), null, List.of("date:yyyy-MM-dd HH:mm:ss->yyyyMMddHHmmss"), ""),
                        new ColumnSpec(null, "safe_cell", "a.evil", null, null, null, null, null, List.of(), null, null, List.of(), List.of(), null, List.of(), ""),
                        new ColumnSpec(null, "neg_num", "a.negNum", null, null, null, null, null, List.of(), null, null, List.of(), List.of(), null, List.of(), "")
                ));
        Path csvFile = outDir.resolve("dialect.csv");
        ExecutionResult res = new CsvConsumerEngine().consumeToFile(
                new JoinDagPlanner(new ExtensionRegistry()).compile(dom, spec), ctx, csvFile);
        assertTrue(res.success(), "dialect_test must succeed: " + res.error());

        byte[] bytes = Files.readAllBytes(csvFile);
        assertTrue(bytes.length > 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF,
                "UTF-8 BOM must be written when writeBom=true");
        String text = new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        assertTrue(text.contains("\r\n"), "CRLF line separator must be used when lineSeparator=CRLF");
        List<List<String>> rows = parseRfc4180Csv(text);
        assertEquals("20261209143559", rows.get(1).get(1), "LocalDateTime converter must format date+time");
        assertEquals("'=CMD|' /C calc'!A0", rows.get(1).get(2), "Spreadsheet formula payload must be neutralized with leading apostrophe");
        assertEquals("-123.45", rows.get(1).get(3), "Genuine negative decimal numbers must NOT be mangled by formula sanitizer");

        // Verify LineageAnalyzer traces ClassB.amount -> consumer_01_full_4hop.b_valid_sum
        ConsumerSpec c01 = loader.loadConsumer(configDir.resolve("consumers/consumer_01_full_4hop.json"), groups);
        Map<String, List<ImpactedColumn>> lineage = LineageAnalyzer.analyzeImpact(domain, List.of(c01));
        List<ImpactedColumn> bAmtImpact = lineage.getOrDefault("ClassB.amount", List.of());
        assertTrue(bAmtImpact.stream().anyMatch(ic -> "b_valid_sum".equals(ic.columnHeader())),
                "LineageAnalyzer must trace ClassB.amount -> b_valid_sum");

        pass("testRfc4180CrlfBomFormulaSanitizationDatetimeAndLineage");
    }

    // ---- Strict RFC-4180 CSV parser for verification ----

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

    private static final class AtomicIntegerCompat {
        private final java.util.concurrent.atomic.AtomicInteger v = new java.util.concurrent.atomic.AtomicInteger();
        int inc() { return v.incrementAndGet(); }
    }

    private static void assertThrows(Class<? extends Throwable> expectedType, String msgContains, Runnable action) {
        try {
            action.run();
        } catch (Throwable t) {
            if (!expectedType.isInstance(t)) {
                throw new AssertionError("Expected " + expectedType.getSimpleName() + " but got " + t, t);
            }
            if (msgContains != null && (t.getMessage() == null || !t.getMessage().contains(msgContains))) {
                throw new AssertionError("Expected message containing '" + msgContains + "', got: " + t.getMessage(), t);
            }
            return;
        }
        throw new AssertionError("Expected " + expectedType.getSimpleName() + " containing '" + msgContains + "', but nothing was thrown");
    }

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
