package com.demo.xmlconsumerv2.context;

import com.demo.xmlconsumerv2.schema.CategorySchema;
import com.demo.xmlconsumerv2.schema.CategoryTable;
import com.demo.xmlconsumerv2.schema.IndexedRow;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pre-bound, lazily populated secondary index handle for a specific {@code (category, keyFields)} tuple.
 *
 * <p>Resolved ONCE before row iteration, eliminating millions of {@code category + "#" + key} string
 * concatenations and {@code ConcurrentHashMap} lookups from the hot row loop. All bucket lists are
 * sealed with {@link List#copyOf} so concurrent consumers can never mutate shared index state.</p>
 */
public final class IndexHandle {

    private final String indexId;
    private final CategoryTable table;
    private final List<String> keyFields;
    private final int[] targetColIndices;
    private final AtomicInteger buildCounter;
    private volatile Map<Object, List<IndexedRow>> index;

    IndexHandle(
            String indexId,
            CategoryTable table,
            List<String> keyFields,
            AtomicInteger buildCounter) {
        this.indexId = indexId;
        this.table = table;
        this.keyFields = List.copyOf(keyFields);
        this.buildCounter = buildCounter;
        if (table == null || table.isEmpty()) {
            this.targetColIndices = new int[0];
            this.index = Collections.emptyMap();
        } else {
            CategorySchema schema = table.schema();
            this.targetColIndices = new int[keyFields.size()];
            for (int i = 0; i < keyFields.size(); i++) {
                this.targetColIndices[i] = schema.indexOf(keyFields.get(i));
            }
        }
    }

    public String indexId() {
        return indexId;
    }

    public boolean isBuilt() {
        return index != null && (table != null && !table.isEmpty());
    }

    public List<IndexedRow> lookupSingle(Object rawKey) {
        String norm = CanonicalKey.normalizeSingle(rawKey);
        if (norm == null) {
            return Collections.emptyList();
        }
        return ensureBuilt().getOrDefault(norm, Collections.emptyList());
    }

    public List<IndexedRow> lookupComposite(String[] normalizedParts) {
        CanonicalKey.Composite key = CanonicalKey.Composite.ofNormalized(normalizedParts);
        return ensureBuilt().getOrDefault(key, Collections.emptyList());
    }

    private Map<Object, List<IndexedRow>> ensureBuilt() {
        Map<Object, List<IndexedRow>> local = index;
        if (local != null) {
            return local;
        }
        synchronized (this) {
            local = index;
            if (local == null) {
                local = buildIndex();
                index = local;
            }
            return local;
        }
    }

    private Map<Object, List<IndexedRow>> buildIndex() {
        buildCounter.incrementAndGet();
        List<IndexedRow> rows = table.rows();
        if (rows.isEmpty()) {
            return Collections.emptyMap();
        }
        for (int colIdx : targetColIndices) {
            if (colIdx < 0) {
                return Collections.emptyMap();
            }
        }

        Map<Object, List<IndexedRow>> mutable = new HashMap<>(Math.max(16, (int) (rows.size() / 0.75f) + 1));
        if (targetColIndices.length == 1) {
            int col = targetColIndices[0];
            for (IndexedRow row : rows) {
                String key = CanonicalKey.normalizeSingle(row.get(col));
                if (key != null) {
                    mutable.computeIfAbsent(key, k -> new ArrayList<>(2)).add(row);
                }
            }
        } else {
            int keyLen = targetColIndices.length;
            for (IndexedRow row : rows) {
                String[] parts = new String[keyLen];
                boolean anyNull = false;
                for (int i = 0; i < keyLen; i++) {
                    String p = CanonicalKey.normalizeSingle(row.get(targetColIndices[i]));
                    if (p == null) {
                        anyNull = true;
                        break;
                    }
                    parts[i] = p;
                }
                if (!anyNull) {
                    mutable.computeIfAbsent(CanonicalKey.Composite.ofNormalized(parts), k -> new ArrayList<>(2))
                            .add(row);
                }
            }
        }

        // Seal every bucket list into compact immutable JDK ListN (zero slack capacity + thread-safe)
        Map<Object, List<IndexedRow>> sealed = new HashMap<>(Math.max(16, (int) (mutable.size() / 0.75f) + 1));
        for (Map.Entry<Object, List<IndexedRow>> e : mutable.entrySet()) {
            sealed.put(e.getKey(), List.copyOf(e.getValue()));
        }
        return Collections.unmodifiableMap(sealed);
    }
}
