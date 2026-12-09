package com.demo.xmlconsumerv2.xml;

import com.demo.xmlconsumerv2.context.IndexedDataContext;
import com.demo.xmlconsumerv2.schema.CategorySchema;
import com.demo.xmlconsumerv2.schema.CategoryTable;
import com.demo.xmlconsumerv2.schema.IndexedRow;
import com.demo.xmlconsumerv2.schema.SourceSchemaCatalog;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Streaming StAX parser that ingests 3-level XML directly into compacted {@link CategoryTable}s
 * ({@link CategorySchema} + {@link IndexedRow}{@code (Object[])}) without allocating per-row {@code HashMap}s.
 *
 * <p>Key V2 improvements over V1:</p>
 * <ul>
 *   <li><strong>Empty-tag normalization</strong>: {@code <x/>} and {@code <x></x>} become {@code null}
 *       instead of {@code ""}, eliminating empty-string false joins and broken {@code default} values.</li>
 *   <li><strong>Zero per-row HashMap bloat</strong>: packs fields directly into a reusable scratch array
 *       before sealing into a tight {@code Object[]}.</li>
 *   <li><strong>Bounded low-cardinality value pool</strong>: deduplicates repeated short enum/code/date
 *       strings ({@code "Y"}, {@code "MAIN"}, {@code "VALID"}, etc.) without polluting JVM StringTable.</li>
 *   <li><strong>Strict structural safety</strong>: detects unexpected depth &gt;= 5 nested elements and
 *       duplicate sibling tags inside a single {@code <Module>}.</li>
 * </ul>
 */
public final class StaxXmlCompactParser {

    private static final int MAX_VALUE_POOL_SIZE = 4096;
    private static final int MAX_POOLED_VALUE_LEN = 12;

    private final XMLInputFactory factory;
    private final SourceSchemaCatalog schemaCatalog;
    private final boolean emptyElementAsNull;
    private final boolean rejectDuplicateModuleFields;

    public StaxXmlCompactParser() {
        this(SourceSchemaCatalog.permissive(), true, true);
    }

    public StaxXmlCompactParser(SourceSchemaCatalog schemaCatalog) {
        this(schemaCatalog, true, true);
    }

    public StaxXmlCompactParser(
            SourceSchemaCatalog schemaCatalog,
            boolean emptyElementAsNull,
            boolean rejectDuplicateModuleFields) {
        this.factory = XMLInputFactory.newInstance();
        this.factory.setProperty(XMLInputFactory.IS_COALESCING, Boolean.TRUE);
        this.factory.setProperty(XMLInputFactory.SUPPORT_DTD, Boolean.FALSE);
        this.factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, Boolean.FALSE);
        this.schemaCatalog = schemaCatalog == null ? SourceSchemaCatalog.permissive() : schemaCatalog;
        this.emptyElementAsNull = emptyElementAsNull;
        this.rejectDuplicateModuleFields = rejectDuplicateModuleFields;
    }

    private static final class CategoryAccumulator {
        final CategorySchema schema;
        final List<IndexedRow> rows = new ArrayList<>();

        CategoryAccumulator(CategorySchema schema) {
            this.schema = schema;
        }
    }

    public IndexedDataContext parse(Path xmlFile) throws IOException, XMLStreamException {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(xmlFile), 64 * 1024)) {
            return parse(in);
        }
    }

    public IndexedDataContext parse(InputStream in) throws XMLStreamException {
        Map<String, CategoryAccumulator> accumulators = new LinkedHashMap<>();
        Map<String, String> keyPool = new HashMap<>(256);
        Map<String, String> valuePool = new HashMap<>(512);

        Object[] scratchValues = new Object[32];
        boolean[] seenInModule = new boolean[32];
        int maxColSeen = -1;

        XMLStreamReader reader = factory.createXMLStreamReader(in, "UTF-8");
        try {
            int depth = 0;
            CategoryAccumulator currentAcc = null;
            boolean inModule = false;
            String currentAttr = null;
            StringBuilder textBuf = new StringBuilder(64);

            while (reader.hasNext()) {
                int event = reader.next();
                switch (event) {
                    case XMLStreamConstants.START_ELEMENT -> {
                        depth++;
                        String localName = reader.getLocalName();
                        if (depth == 2) {
                            String attrName = reader.getAttributeValue(null, "name");
                            String category = (attrName != null && !attrName.isEmpty()) ? attrName : localName;
                            String pooledCat = keyPool.computeIfAbsent(category, k -> k);
                            currentAcc = accumulators.computeIfAbsent(
                                    pooledCat, c -> new CategoryAccumulator(schemaCatalog.newWorkingSchema(c)));
                        } else if (depth == 3 && currentAcc != null) {
                            inModule = true;
                            maxColSeen = -1;
                            int attrCount = reader.getAttributeCount();
                            for (int i = 0; i < attrCount; i++) {
                                String k = keyPool.computeIfAbsent(reader.getAttributeLocalName(i), s -> s);
                                int colIdx = currentAcc.schema.getOrRegister(k);
                                if (colIdx >= scratchValues.length) {
                                    int newLen = Math.max(colIdx + 1, scratchValues.length * 2);
                                    scratchValues = Arrays.copyOf(scratchValues, newLen);
                                    seenInModule = Arrays.copyOf(seenInModule, newLen);
                                }
                                String rawVal = reader.getAttributeValue(i);
                                scratchValues[colIdx] = normalizeText(rawVal, valuePool);
                                seenInModule[colIdx] = true;
                                if (colIdx > maxColSeen) {
                                    maxColSeen = colIdx;
                                }
                            }
                        } else if (depth == 4 && inModule) {
                            currentAttr = keyPool.computeIfAbsent(localName, k -> k);
                            textBuf.setLength(0);
                        } else if (depth >= 5 && inModule) {
                            throw new XMLStreamException(
                                    "Nested XML element '<" + localName + ">' at depth " + depth
                                            + " is not permitted inside flat field '<" + currentAttr + ">'",
                                    reader.getLocation());
                        }
                    }
                    case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
                        if (depth == 4 && currentAttr != null) {
                            textBuf.append(reader.getText());
                        }
                    }
                    case XMLStreamConstants.END_ELEMENT -> {
                        if (depth == 4 && inModule && currentAcc != null && currentAttr != null) {
                            int colIdx = currentAcc.schema.getOrRegister(currentAttr);
                            if (colIdx >= scratchValues.length) {
                                int newLen = Math.max(colIdx + 1, scratchValues.length * 2);
                                scratchValues = Arrays.copyOf(scratchValues, newLen);
                                seenInModule = Arrays.copyOf(seenInModule, newLen);
                            }
                            if (rejectDuplicateModuleFields && seenInModule[colIdx]) {
                                throw new XMLStreamException(
                                        "Duplicate field '<" + currentAttr + ">' inside single <Module> of category '"
                                                + currentAcc.schema.categoryName() + "'",
                                        reader.getLocation());
                            }
                            seenInModule[colIdx] = true;
                            scratchValues[colIdx] = normalizeBuilder(textBuf, valuePool);
                            if (colIdx > maxColSeen) {
                                maxColSeen = colIdx;
                            }
                            currentAttr = null;
                        } else if (depth == 3 && inModule && currentAcc != null) {
                            int len = Math.max(currentAcc.schema.size(), maxColSeen + 1);
                            Object[] rowValues = maxColSeen < 0
                                    ? new Object[0]
                                    : Arrays.copyOf(scratchValues, Math.min(len, scratchValues.length));
                            if (maxColSeen >= 0) {
                                Arrays.fill(scratchValues, 0, maxColSeen + 1, null);
                                Arrays.fill(seenInModule, 0, maxColSeen + 1, false);
                            }
                            currentAcc.rows.add(new IndexedRow(currentAcc.schema, rowValues));
                            inModule = false;
                            maxColSeen = -1;
                        } else if (depth == 2) {
                            currentAcc = null;
                        }
                        depth--;
                    }
                    default -> {
                        // ignore comments and processing instructions
                    }
                }
            }
        } finally {
            reader.close();
        }

        Map<String, CategoryTable> tables = new LinkedHashMap<>(accumulators.size());
        for (Map.Entry<String, CategoryAccumulator> e : accumulators.entrySet()) {
            CategoryAccumulator acc = e.getValue();
            tables.put(e.getKey(), new CategoryTable(acc.schema, acc.rows));
        }
        return new IndexedDataContext(tables);
    }

    private String normalizeBuilder(StringBuilder sb, Map<String, String> valuePool) {
        if (sb.length() == 0) {
            return emptyElementAsNull ? null : "";
        }
        return poolIfShort(sb.toString(), valuePool);
    }

    private String normalizeText(String s, Map<String, String> valuePool) {
        if (s == null || s.isEmpty()) {
            return emptyElementAsNull ? null : "";
        }
        return poolIfShort(s, valuePool);
    }

    private static String poolIfShort(String s, Map<String, String> valuePool) {
        if (s.length() <= MAX_POOLED_VALUE_LEN) {
            String existing = valuePool.get(s);
            if (existing != null) {
                return existing;
            }
            if (valuePool.size() < MAX_VALUE_POOL_SIZE) {
                valuePool.put(s, s);
            }
        }
        return s;
    }
}
