package com.demo.xmlconsumer.context;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Read-only Facade + Flyweight lazy secondary index cache over the parsed XML structure:
 * Map<Category, List<Map<Attr, Value>>>.
 *
 * <p>Thread-safe for concurrent fan-out across 50+ consumers. Each secondary index is built
 * at most once on first access and shared across all consumers for the lifetime of a single XML.</p>
 */
public final class XmlDataContext {

    private final Map<String, List<Map<String, Object>>> rawData;
    private final ConcurrentHashMap<String, Map<Object, List<Map<String, Object>>>> indexCache =
            new ConcurrentHashMap<>();
    private final AtomicInteger indexBuildCount = new AtomicInteger(0);

    public XmlDataContext(Map<String, List<Map<String, Object>>> rawData) {
        this.rawData = rawData == null ? Collections.emptyMap() : rawData;
    }

    public List<Map<String, Object>> getCategory(String category) {
        return rawData.getOrDefault(category, Collections.emptyList());
    }

    public Set<String> categoryNames() {
        return Collections.unmodifiableSet(rawData.keySet());
    }

    /**
     * O(1) lookup by a single key field, backed by a shared lazy index.
     */
    public List<Map<String, Object>> lookup(String category, String keyField, Object keyValue) {
        if (keyValue == null) {
            return Collections.emptyList();
        }
        String cacheKey = category + "#" + keyField;
        Map<Object, List<Map<String, Object>>> index = indexCache.computeIfAbsent(
                cacheKey, k -> buildSingleKeyIndex(category, keyField));
        return index.getOrDefault(keyValue, Collections.emptyList());
    }

    /**
     * O(1) lookup by composite (multi-column) key fields, backed by a shared lazy index.
     */
    public List<Map<String, Object>> lookupComposite(
            String category, List<String> keyFields, Object[] keyValues) {
        if (keyFields.size() == 1) {
            return lookup(category, keyFields.get(0), keyValues[0]);
        }
        CompositeKey composite = CompositeKey.of(keyValues);
        if (composite == null) {
            return Collections.emptyList();
        }
        String cacheKey = category + "#" + String.join("|", keyFields);
        Map<Object, List<Map<String, Object>>> index = indexCache.computeIfAbsent(
                cacheKey, k -> buildCompositeKeyIndex(category, keyFields));
        return index.getOrDefault(composite, Collections.emptyList());
    }

    private Map<Object, List<Map<String, Object>>> buildSingleKeyIndex(String category, String keyField) {
        indexBuildCount.incrementAndGet();
        List<Map<String, Object>> records = getCategory(category);
        if (records.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Object, List<Map<String, Object>>> map = new HashMap<>(Math.max(16, records.size()));
        for (Map<String, Object> record : records) {
            Object val = record.get(keyField);
            if (val != null) {
                map.computeIfAbsent(val, k -> new ArrayList<>(2)).add(record);
            }
        }
        return map;
    }

    private Map<Object, List<Map<String, Object>>> buildCompositeKeyIndex(
            String category, List<String> keyFields) {
        indexBuildCount.incrementAndGet();
        List<Map<String, Object>> records = getCategory(category);
        if (records.isEmpty()) {
            return Collections.emptyMap();
        }
        int keyLen = keyFields.size();
        Map<Object, List<Map<String, Object>>> map = new HashMap<>(Math.max(16, records.size()));
        for (Map<String, Object> record : records) {
            Object[] parts = new Object[keyLen];
            boolean anyNull = false;
            for (int i = 0; i < keyLen; i++) {
                Object v = record.get(keyFields.get(i));
                if (v == null) {
                    anyNull = true;
                    break;
                }
                parts[i] = v;
            }
            if (!anyNull) {
                map.computeIfAbsent(new CompositeKey(parts), k -> new ArrayList<>(2)).add(record);
            }
        }
        return map;
    }

    public int getIndexBuildCount() {
        return indexBuildCount.get();
    }

    public Set<String> getBuiltIndexKeys() {
        return Collections.unmodifiableSet(indexCache.keySet());
    }
}
