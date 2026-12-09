package com.demo.xmlconsumerv2.context;

import com.demo.xmlconsumerv2.schema.CategorySchema;
import com.demo.xmlconsumerv2.schema.CategoryTable;
import com.demo.xmlconsumerv2.schema.IndexedRow;
import com.demo.xmlconsumerv2.schema.SourceSchemaCatalog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe, strictly immutable read-only Facade + Flyweight secondary index manager over
 * compacted {@link CategoryTable}s.
 *
 * <p>Supports dual construction:</p>
 * <ol>
 *   <li>Direct zero-HashMap ingestion from {@code StaxXmlCompactParser}.</li>
 *   <li>Seamless compaction of upstream {@code Map<String, List<Map<String, Object>>>} structures
 *       via {@link #fromRawMap(Map, SourceSchemaCatalog)} (normalizing empty strings to {@code null}).</li>
 * </ol>
 */
public final class IndexedDataContext {

    public record IndexSpecKey(String category, List<String> keyFields) {
        public IndexSpecKey {
            keyFields = List.copyOf(keyFields);
        }

        public String displayName() {
            return category + "#" + String.join("|", keyFields);
        }
    }

    private final Map<String, CategoryTable> tables;
    private final ConcurrentHashMap<IndexSpecKey, IndexHandle> handles = new ConcurrentHashMap<>();
    private final AtomicInteger indexBuildCount = new AtomicInteger(0);

    public IndexedDataContext(Map<String, CategoryTable> tables) {
        this.tables = tables == null
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(tables));
    }

    /**
     * Compacts an upstream {@code Map<String, List<Map<String, Object>>>} into schema-indexed
     * {@link CategoryTable}s while normalizing empty strings ({@code ""}) to {@code null}.
     */
    public static IndexedDataContext fromRawMap(Map<String, List<Map<String, Object>>> rawData) {
        return fromRawMap(rawData, SourceSchemaCatalog.permissive(), true);
    }

    public static IndexedDataContext fromRawMap(
            Map<String, List<Map<String, Object>>> rawData,
            SourceSchemaCatalog schemaCatalog,
            boolean emptyStringAsNull) {
        if (rawData == null || rawData.isEmpty()) {
            return new IndexedDataContext(Collections.emptyMap());
        }
        SourceSchemaCatalog catalog = schemaCatalog == null ? SourceSchemaCatalog.permissive() : schemaCatalog;
        Map<String, CategoryTable> built = new LinkedHashMap<>();

        for (Map.Entry<String, List<Map<String, Object>>> entry : rawData.entrySet()) {
            String category = entry.getKey();
            List<Map<String, Object>> rawRows = entry.getValue();
            CategorySchema schema = catalog.newWorkingSchema(category);

            if (rawRows == null || rawRows.isEmpty()) {
                built.put(category, new CategoryTable(schema, Collections.emptyList()));
                continue;
            }
            // Pass 1: finalize all dynamic attribute indices for this category
            for (Map<String, Object> rawRow : rawRows) {
                if (rawRow != null) {
                    for (String attr : rawRow.keySet()) {
                        schema.getOrRegister(attr);
                    }
                }
            }
            schema.freeze();
            int colCount = schema.size();
            List<IndexedRow> compactRows = new ArrayList<>(rawRows.size());

            // Pass 2: pack each row into a flat Object[] array
            for (Map<String, Object> rawRow : rawRows) {
                if (rawRow == null) {
                    continue;
                }
                Object[] values = new Object[colCount];
                for (Map.Entry<String, Object> cell : rawRow.entrySet()) {
                    Object v = cell.getValue();
                    if (emptyStringAsNull && v instanceof String s && s.isEmpty()) {
                        v = null;
                    }
                    int colIdx = schema.indexOf(cell.getKey());
                    if (colIdx >= 0) {
                        values[colIdx] = v;
                    }
                }
                compactRows.add(new IndexedRow(schema, values));
            }
            built.put(category, new CategoryTable(schema, compactRows));
        }
        return new IndexedDataContext(built);
    }

    public CategoryTable getTable(String category) {
        return tables.get(category);
    }

    /**
     * Returns an unmodifiable list of {@link IndexedRow}s for the category.
     * Note: {@link IndexedRow} implements {@code Map<String, Object>}, so L3/L4 callers using
     * {@code getCategory("ClassMeta")} retain full source compatibility.
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> getCategory(String category) {
        CategoryTable table = tables.get(category);
        if (table == null) {
            return Collections.emptyList();
        }
        return (List<Map<String, Object>>) (List<?>) table.rows();
    }

    public List<IndexedRow> getRows(String category) {
        CategoryTable table = tables.get(category);
        return table == null ? Collections.emptyList() : table.rows();
    }

    public Set<String> categoryNames() {
        return tables.keySet();
    }

    /**
     * Binds (without eagerly building) a reusable {@link IndexHandle} for a join step.
     * The actual index hash table is built lazily at most once upon the first non-null lookup.
     */
    public IndexHandle bindIndex(String category, List<String> keyFields) {
        IndexSpecKey specKey = new IndexSpecKey(category, keyFields);
        return handles.computeIfAbsent(
                specKey,
                k -> new IndexHandle(k.displayName(), tables.get(category), k.keyFields(), indexBuildCount));
    }

    public List<IndexedRow> lookup(String category, String keyField, Object keyValue) {
        if (keyValue == null) {
            return Collections.emptyList();
        }
        return bindIndex(category, List.of(keyField)).lookupSingle(keyValue);
    }

    public List<IndexedRow> lookupComposite(String category, List<String> keyFields, Object[] keyValues) {
        if (keyFields.size() == 1) {
            return lookup(category, keyFields.get(0), keyValues[0]);
        }
        int len = keyFields.size();
        String[] norm = new String[len];
        for (int i = 0; i < len; i++) {
            String p = CanonicalKey.normalizeSingle(keyValues[i]);
            if (p == null) {
                return Collections.emptyList();
            }
            norm[i] = p;
        }
        return bindIndex(category, keyFields).lookupComposite(norm);
    }

    public int getIndexBuildCount() {
        return indexBuildCount.get();
    }

    public Set<String> getBuiltIndexKeys() {
        Set<String> built = new LinkedHashSet<>();
        for (Map.Entry<IndexSpecKey, IndexHandle> e : handles.entrySet()) {
            if (e.getValue().isBuilt()) {
                built.add(e.getKey().displayName());
            }
        }
        return Collections.unmodifiableSet(built);
    }
}
