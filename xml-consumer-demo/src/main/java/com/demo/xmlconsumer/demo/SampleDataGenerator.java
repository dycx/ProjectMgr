package com.demo.xmlconsumer.demo;

import com.demo.xmlconsumer.config.ConfigModels.ColumnSpec;
import com.demo.xmlconsumer.config.ConfigModels.ConsumerSpec;
import com.demo.xmlconsumer.config.ConfigModels.JoinCardinality;
import com.demo.xmlconsumer.config.ConfigModels.RelationSpec;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Generates both:
 * <ol>
 *   <li>A small deterministic XML with rich edge cases (4-hop chains, composite keys, broken hops,
 *       same-Class 1:N heterogeneous rules, RFC-4180 commas/quotes/newlines) for exact assertions.</li>
 *   <li>A realistic ~20MB XML and 50 × 200-column consumer specs for concurrency &amp; throughput benchmarking.</li>
 * </ol>
 */
public final class SampleDataGenerator {

    private SampleDataGenerator() {}

    public static void writeDeterministicSampleXml(Path xmlPath) throws IOException {
        Files.createDirectories(xmlPath.getParent());
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Dataset>
                  <Category name="ClassMeta">
                    <Module>
                      <batchId>BATCH-20261209</batchId>
                      <region>APAC</region>
                    </Module>
                  </Category>

                  <Category name="ClassA">
                    <Module>
                      <a1> A001 </a1>
                      <a2>A002</a2>
                      <bizType>A</bizType>
                      <flag>Y</flag>
                      <defVal>DEF_A1</defVal>
                      <createdDate>2026-12-09</createdDate>
                      <note>Hello, "world"&#10;Line2</note>
                    </Module>
                    <Module>
                      <a1>A002</a1>
                      <a2>NONE</a2>
                      <bizType>B</bizType>
                      <flag>Y</flag>
                      <defVal>DEF_A2</defVal>
                      <createdDate>2026-12-08</createdDate>
                      <note>Missing Hop2 C</note>
                    </Module>
                    <Module>
                      <a1>A003</a1>
                      <a2>NONE</a2>
                      <bizType>A</bizType>
                      <flag>N</flag>
                      <defVal>DEF_A3</defVal>
                      <createdDate>2026-12-07</createdDate>
                      <note>Missing Hop1 B</note>
                    </Module>
                    <Module>
                      <a1>A004</a1>
                      <a2>A001</a2>
                      <bizType>B</bizType>
                      <flag>Y</flag>
                      <defVal>DEF_A4</defVal>
                      <createdDate>2026-12-06</createdDate>
                      <note>Composite key mismatch at Hop3 D</note>
                    </Module>
                  </Category>

                  <Category name="ClassB">
                    <!-- A001 has 4 ClassB rows (1 MAIN + 3 SUB with different statuses/flags/timestamps) -->
                    <Module>
                      <k1>A001</k1><type>MAIN</type><status>1</status><flag>Y</flag>
                      <x>X100</x><x2></x2><price>12.50</price><qty>4</qty><fixedAmt>999</fixedAmt>
                      <amount>100.25</amount><updateTime>20261205</updateTime>
                    </Module>
                    <Module>
                      <k1>A001</k1><type>SUB</type><status>1</status><flag>Y</flag>
                      <x>X_SUB_OLD</x><x2>SUB1</x2><price>1</price><qty>1</qty><fixedAmt>1</fixedAmt>
                      <amount>50.50</amount><updateTime>20261201</updateTime>
                    </Module>
                    <Module>
                      <k1>A001</k1><type>SUB</type><status>1</status><flag>N</flag>
                      <x>X_SUB_NEW</x><x2>SUB2</x2><price>1</price><qty>1</qty><fixedAmt>1</fixedAmt>
                      <amount>999.00</amount><updateTime>20261208</updateTime>
                    </Module>
                    <Module>
                      <k1>A001</k1><type>SUB</type><status>0</status><flag>Y</flag>
                      <x>X_SUB_INACTIVE</x><x2>SUB3</x2><price>1</price><qty>1</qty><fixedAmt>1</fixedAmt>
                      <amount>20.00</amount><updateTime>20261209</updateTime>
                    </Module>

                    <!-- A002 has 1 MAIN ClassB row (note: A001's raw a1 has spaces, let's keep key clean for A002) -->
                    <Module>
                      <k1>A002</k1><type>MAIN</type><status>1</status><flag>Y</flag>
                      <x>X200</x><x2>FROM_B_X2</x2><price>5</price><qty>2</qty><fixedAmt>88.8</fixedAmt>
                      <amount>10.00</amount><updateTime>20261205</updateTime>
                    </Module>

                    <!-- A004 has 1 MAIN ClassB row -->
                    <Module>
                      <k1>A004</k1><type>MAIN</type><status>1</status><flag>Y</flag>
                      <x>X400</x><x2></x2><price>3</price><qty>3</qty><fixedAmt>42.5</fixedAmt>
                      <amount>15.00</amount><updateTime>20261205</updateTime>
                    </Module>
                  </Category>

                  <Category name="ClassC">
                    <!-- Invalid distractor for X100 -->
                    <Module>
                      <k2>X100</k2><y>Y_BAD</y><bizType>A</bizType><y2>BAD_Y2</y2>
                      <status>INVALID</status><cName>InvalidC_100</cName>
                    </Module>
                    <!-- Valid match for X100 -->
                    <Module>
                      <k2>X100</k2><y>Y100</y><bizType>A</bizType><y2>FROM_C_Y2</y2>
                      <status>VALID</status><cName>ValidC_100</cName>
                    </Module>
                    <!-- Match for SUB row X_SUB_NEW (used by EXPAND consumer) -->
                    <Module>
                      <k2>X_SUB_NEW</k2><y>Y_SUB</y><bizType>A</bizType><y2>SUB_Y2</y2>
                      <status>VALID</status><cName>ValidC_SubNew</cName>
                    </Module>
                    <!-- Valid match for X400, but D has mismatched composite bizType -->
                    <Module>
                      <k2>X400</k2><y>Y400</y><bizType>B</bizType><y2>FROM_C_400</y2>
                      <status>VALID</status><cName>ValidC_400</cName>
                    </Module>
                  </Category>

                  <Category name="ClassD">
                    <!-- Distractor with same k3=Y100 but wrong type=B (tests composite key!) -->
                    <Module>
                      <k3>Y100</k3><type>B</type><z>Z_WRONG</z><dScore>99</dScore><dSecret>WRONG9999</dSecret>
                    </Module>
                    <!-- Exact composite match (Y100, A) -->
                    <Module>
                      <k3>Y100</k3><type>A</type><z>Z100</z><dScore>15</dScore><dSecret>SECRET9988</dSecret>
                    </Module>
                    <!-- Only (Y400, A) exists, NOT (Y400, B), so A004 breaks cleanly at Hop 3 -->
                    <Module>
                      <k3>Y400</k3><type>A</type><z>Z400</z><dScore>10</dScore><dSecret>ONLYA1234</dSecret>
                    </Module>
                  </Category>

                  <Category name="ClassE">
                    <Module><k4>Z100</k4><code>E2</code><amount>30.10</amount><active>true</active></Module>
                    <Module><k4>Z100</k4><code>E1</code><amount>19.90</amount><active>true</active></Module>
                    <Module><k4>Z100</k4><code>E3</code><amount>500.00</amount><active>false</active></Module>
                  </Category>
                </Dataset>
                """;
        // Note: keep A001 join key clean ("A001") while testing trim converter on a1? Let's keep a1="A001"
        // so k1="A001" joins cleanly, and test trim on a padded field or keep A001 clean:
        xml = xml.replace("<a1> A001 </a1>", "<a1>A001</a1>");
        Files.writeString(xmlPath, xml, StandardCharsets.UTF_8);
    }

    /**
     * Writes a realistic ~20MB formatted XML with 5 linked categories (ClassA -> B -> C -> D -> E).
     */
    public static long writeBenchmark20MbXml(Path xmlPath, int baseRecordCount) throws IOException {
        Files.createDirectories(xmlPath.getParent());
        try (BufferedWriter w = new BufferedWriter(
                Files.newBufferedWriter(xmlPath, StandardCharsets.UTF_8), 128 * 1024)) {
            w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Dataset>\n");

            w.write("  <Category name=\"ClassMeta\">\n    <Module><batchId>BENCH-20MB</batchId><region>CN</region></Module>\n  </Category>\n");

            // ClassA: baseRecordCount records, 18 fields each
            w.write("  <Category name=\"ClassA\">\n");
            for (int i = 0; i < baseRecordCount; i++) {
                String a1 = "A" + i;
                String a2 = "A" + ((i + 1) % baseRecordCount);
                String bizType = (i % 2 == 0) ? "A" : "B";
                w.write("    <Module>");
                w.write("<a1>" + a1 + "</a1>");
                w.write("<a2>" + a2 + "</a2>");
                w.write("<bizType>" + bizType + "</bizType>");
                w.write("<flag>" + (i % 10 == 0 ? "N" : "Y") + "</flag>");
                w.write("<defVal>DEF_" + i + "</defVal>");
                w.write("<createdDate>2026-12-09</createdDate>");
                w.write("<note>Record " + i + ", sample note</note>");
                for (int f = 1; f <= 12; f++) {
                    w.write("<af" + f + ">AV_" + i + "_" + f + "</af" + f + ">");
                }
                w.write("</Module>\n");
            }
            w.write("  </Category>\n");

            // ClassB: 3x baseRecordCount records (1 MAIN + 2 SUB per A), 16 fields each
            w.write("  <Category name=\"ClassB\">\n");
            for (int i = 0; i < baseRecordCount; i++) {
                String k1 = "A" + i;
                // MAIN
                w.write("    <Module>");
                w.write("<k1>" + k1 + "</k1><type>MAIN</type><status>1</status><flag>Y</flag>");
                w.write("<x>X" + i + "</x><x2>" + (i % 3 == 0 ? "" : "BX2_" + i) + "</x2>");
                w.write("<price>" + (10 + (i % 50)) + ".50</price><qty>" + (1 + (i % 5)) + "</qty>");
                w.write("<fixedAmt>" + (50 + (i % 100)) + ".00</fixedAmt><amount>" + (100 + (i % 90)) + ".25</amount>");
                w.write("<updateTime>20261209</updateTime>");
                for (int f = 1; f <= 10; f++) {
                    w.write("<bf" + f + ">BV_" + i + "_" + f + "</bf" + f + ">");
                }
                w.write("</Module>\n");
                // 2 SUB records
                for (int s = 1; s <= 2; s++) {
                    w.write("    <Module>");
                    w.write("<k1>" + k1 + "</k1><type>SUB</type><status>1</status><flag>" + (s == 1 ? "Y" : "N") + "</flag>");
                    w.write("<x>XS_" + i + "_" + s + "</x><amount>" + (10 * s) + ".50</amount>");
                    w.write("<updateTime>2026120" + (5 + s) + "</updateTime>");
                    for (int f = 1; f <= 6; f++) {
                        w.write("<bf" + f + ">BSV_" + i + "_" + s + "_" + f + "</bf" + f + ">");
                    }
                    w.write("</Module>\n");
                }
            }
            w.write("  </Category>\n");

            // ClassC: baseRecordCount records (Hop 2)
            w.write("  <Category name=\"ClassC\">\n");
            for (int i = 0; i < baseRecordCount; i++) {
                w.write("    <Module>");
                w.write("<k2>X" + i + "</k2><y>Y" + i + "</y><bizType>" + (i % 2 == 0 ? "A" : "B") + "</bizType>");
                w.write("<y2>CY2_" + i + "</y2><status>VALID</status><cName>CName_" + i + "</cName>");
                for (int f = 1; f <= 12; f++) {
                    w.write("<cf" + f + ">CV_" + i + "_" + f + "</cf" + f + ">");
                }
                w.write("</Module>\n");
            }
            w.write("  </Category>\n");

            // ClassD: baseRecordCount records (Hop 3, composite key)
            w.write("  <Category name=\"ClassD\">\n");
            for (int i = 0; i < baseRecordCount; i++) {
                w.write("    <Module>");
                w.write("<k3>Y" + i + "</k3><type>" + (i % 2 == 0 ? "A" : "B") + "</type>");
                w.write("<z>Z" + i + "</z><dScore>" + (i % 40) + "</dScore><dSecret>SEC" + i + "99</dSecret>");
                for (int f = 1; f <= 12; f++) {
                    w.write("<df" + f + ">DV_" + i + "_" + f + "</df" + f + ">");
                }
                w.write("</Module>\n");
            }
            w.write("  </Category>\n");

            // ClassE: 2x baseRecordCount records (Hop 4)
            w.write("  <Category name=\"ClassE\">\n");
            for (int i = 0; i < baseRecordCount; i++) {
                for (int e = 1; e <= 2; e++) {
                    w.write("    <Module>");
                    w.write("<k4>Z" + i + "</k4><code>E" + e + "</code>");
                    w.write("<amount>" + (15 * e) + ".00</amount><active>true</active>");
                    w.write("<ef1>EV_" + i + "_" + e + "</ef1>");
                    w.write("</Module>\n");
                }
            }
            w.write("  </Category>\n");

            w.write("</Dataset>\n");
        }
        return Files.size(xmlPath);
    }

    /**
     * Generates {@code consumerCount} declarative ConsumerSpecs (e.g., 50 consumers × 200 columns each)
     * mixing 1-hop to 4-hop projections, list queries, coalesce, expressions, L3 functions, and L4 slots.
     */
    public static List<ConsumerSpec> buildBenchmarkConsumerSpecs(int consumerCount, int columnsPerConsumer) {
        List<ConsumerSpec> specs = new ArrayList<>(consumerCount);
        for (int cIdx = 0; cIdx < consumerCount; cIdx++) {
            String cid = String.format("bench_consumer_%02d", cIdx + 1);
            boolean use4Hop = (cIdx % 3 != 0); // 2/3 use full 4-hop, 1/3 only 1-2 hops (pruned!)

            List<RelationSpec> localRels = new ArrayList<>();
            if (use4Hop) {
                localRels.add(new RelationSpec(
                        "risk_calc", null, Collections.emptyList(), null, Collections.emptyList(),
                        null, "calc_risk_bundle", List.of("a", "b_list", "c", "d"),
                        null, null, JoinCardinality.FIRST));
            }

            List<ColumnSpec> cols = new ArrayList<>(columnsPerConsumer);
            for (int col = 0; col < columnsPerConsumer; col++) {
                String header = "col_" + col;
                if (col == 0) {
                    cols.add(simpleRef("a1", "a.a1"));
                } else if (use4Hop && col == 1) {
                    cols.add(new ColumnSpec(null, header, null, "b_list", "flag == 'Y'", null, null,
                            "SUM(amount)", Collections.emptyList(), null, null, Collections.emptyList(),
                            Collections.emptyList(), null, List.of("scale:2"), "0.00"));
                } else if (use4Hop && col == 2) {
                    cols.add(new ColumnSpec(null, header, null, "e_list", "active == 'true'", null, null,
                            "SUM(amount)", Collections.emptyList(), null, null, Collections.emptyList(),
                            Collections.emptyList(), null, List.of("scale:2"), "0.00"));
                } else if (use4Hop && col == 3) {
                    cols.add(new ColumnSpec(null, header, null, null, null, null, null, null,
                            List.of("b_main.x2", "c.y2", "a.defVal"), null, null, Collections.emptyList(),
                            Collections.emptyList(), null, Collections.emptyList(), ""));
                } else if (use4Hop && col == 4) {
                    cols.add(new ColumnSpec(null, header, null, null, null, null, null, null,
                            Collections.emptyList(), "a.bizType == 'A' ? b_main.price * b_main.qty : b_main.fixedAmt",
                            null, Collections.emptyList(), Collections.emptyList(), null, List.of("scale:2"), "0.00"));
                } else if (use4Hop && col == 5) {
                    cols.add(new ColumnSpec(null, header, null, null, null, null, null, null,
                            Collections.emptyList(), null, "resolveAuditTag", List.of("a.a1", "d.z"),
                            Collections.emptyList(), null, Collections.emptyList(), ""));
                } else if (use4Hop && col == 6) {
                    cols.add(simpleRef(header, "risk_calc.score"));
                } else if (use4Hop && col == 7) {
                    cols.add(simpleRef(header, "risk_calc.grade"));
                } else {
                    // Spread remaining ~192 columns across ClassA/B/C/D direct O(1) slot projections
                    int bucket = use4Hop ? (col % 4) : (col % 2);
                    String ref = switch (bucket) {
                        case 0 -> "a.af" + (1 + (col % 12));
                        case 1 -> "b_main.bf" + (1 + (col % 10));
                        case 2 -> "c.cf" + (1 + (col % 12));
                        default -> "d.df" + (1 + (col % 12));
                    };
                    cols.add(simpleRef(header, ref));
                }
            }

            specs.add(new ConsumerSpec(
                    cid, null, null, null, cid + ".csv", true, localRels, cols));
        }
        return specs;
    }

    private static ColumnSpec simpleRef(String header, String ref) {
        return new ColumnSpec(
                null, header, ref, null, null, null, null, null,
                Collections.emptyList(), null, null, Collections.emptyList(),
                Collections.emptyList(), null, Collections.emptyList(), "");
    }
}
