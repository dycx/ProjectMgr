package com.demo.xmlconsumerv2.schema;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 * Immutable compact row backed by a shared {@link CategorySchema} and a flat {@code Object[] values} array.
 *
 * <p>Design highlights:</p>
 * <ul>
 *   <li>Internal engine stages access fields in {@code O(1)} via {@link #get(int)} without hashing.</li>
 *   <li>Implements unmodifiable {@link Map}{@code <String, Object>} so L3/L4 Java extensions
 *       ({@code RowView.getRecord(alias)}) keep 100% API compatibility while preventing concurrent
 *       mutation bugs across 50 threads.</li>
 * </ul>
 */
public final class IndexedRow extends AbstractMap<String, Object> {

    private final CategorySchema schema;
    private final Object[] values;

    public IndexedRow(CategorySchema schema, Object[] values) {
        this.schema = schema;
        this.values = values;
    }

    public CategorySchema schema() {
        return schema;
    }

    /**
     * Fast direct array access by pre-compiled column index.
     */
    public Object get(int colIdx) {
        return (colIdx >= 0 && colIdx < values.length) ? values[colIdx] : null;
    }

    /**
     * Fast access using a compile-time pre-seeded column index (guaranteed prefix match when the row's
     * category matches, falling back to schema name lookup otherwise).
     */
    public Object getPreseeded(String expectedCategory, int preseededColIdx, String attrName) {
        if (preseededColIdx >= 0 && expectedCategory != null && expectedCategory.equals(schema.categoryName())) {
            return preseededColIdx < values.length ? values[preseededColIdx] : null;
        }
        return getByAttr(attrName);
    }

    public Object getByAttr(String attrName) {
        int idx = schema.indexOf(attrName);
        return (idx >= 0 && idx < values.length) ? values[idx] : null;
    }

    @Override
    public Object get(Object key) {
        if (!(key instanceof String attr)) {
            return null;
        }
        return getByAttr(attr);
    }

    @Override
    public boolean containsKey(Object key) {
        if (!(key instanceof String attr)) {
            return false;
        }
        int idx = schema.indexOf(attr);
        return idx >= 0 && idx < values.length && values[idx] != null;
    }

    @Override
    public int size() {
        int count = 0;
        int limit = Math.min(values.length, schema.size());
        for (int i = 0; i < limit; i++) {
            if (values[i] != null) {
                count++;
            }
        }
        return count;
    }

    @Override
    public Set<Entry<String, Object>> entrySet() {
        final int limit = Math.min(values.length, schema.size());
        return new AbstractSet<>() {
            @Override
            public Iterator<Entry<String, Object>> iterator() {
                return new Iterator<>() {
                    private int nextIdx = findNext(0);

                    private int findNext(int start) {
                        for (int i = start; i < limit; i++) {
                            if (values[i] != null) {
                                return i;
                            }
                        }
                        return -1;
                    }

                    @Override
                    public boolean hasNext() {
                        return nextIdx >= 0;
                    }

                    @Override
                    public Entry<String, Object> next() {
                        if (nextIdx < 0) {
                            throw new NoSuchElementException();
                        }
                        int cur = nextIdx;
                        nextIdx = findNext(cur + 1);
                        return new SimpleImmutableEntry<>(schema.attrName(cur), values[cur]);
                    }
                };
            }

            @Override
            public int size() {
                return IndexedRow.this.size();
            }
        };
    }

    @Override
    public Object put(String key, Object value) {
        throw new UnsupportedOperationException("IndexedRow is strictly read-only across concurrent consumers");
    }

    @Override
    public Object remove(Object key) {
        throw new UnsupportedOperationException("IndexedRow is strictly read-only across concurrent consumers");
    }

    @Override
    public void clear() {
        throw new UnsupportedOperationException("IndexedRow is strictly read-only across concurrent consumers");
    }
}
