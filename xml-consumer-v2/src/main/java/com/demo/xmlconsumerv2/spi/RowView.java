package com.demo.xmlconsumerv2.spi;

import com.demo.xmlconsumerv2.schema.IndexedRow;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Strictly unmodifiable read-only view over the current row's {@code Object[] slots} array,
 * provided to L3 ({@link ColumnFunction}) and L4 ({@link DerivedSlotProvider}) Java extensions.
 *
 * <p>Guarantees that user extensions can never mutate shared {@link IndexedRow}s or index bucket lists
 * across 50 concurrent threads.</p>
 */
public final class RowView {
    private final Object[] slots;
    private final Map<String, Integer> aliasToSlot;

    public RowView(Object[] slots, Map<String, Integer> aliasToSlot) {
        this.slots = slots;
        this.aliasToSlot = aliasToSlot;
    }

    public Object getRawSlot(String alias) {
        Integer idx = aliasToSlot.get(alias);
        if (idx == null) {
            return null;
        }
        Object raw = slots[idx];
        if (raw instanceof IndexedRow) {
            return raw;
        }
        if (raw instanceof Map<?, ?> map) {
            return Collections.unmodifiableMap(map);
        }
        if (raw instanceof List<?> list) {
            return Collections.unmodifiableList(list);
        }
        return raw;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> getRecord(String alias) {
        Integer idx = aliasToSlot.get(alias);
        if (idx == null) {
            return null;
        }
        Object raw = slots[idx];
        if (raw instanceof IndexedRow ir) {
            return ir;
        }
        if (raw instanceof Map<?, ?> map) {
            return Collections.unmodifiableMap((Map<String, Object>) map);
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> getList(String alias) {
        Integer idx = aliasToSlot.get(alias);
        if (idx == null) {
            return Collections.emptyList();
        }
        Object raw = slots[idx];
        if (raw instanceof List<?> list) {
            return Collections.unmodifiableList((List<Map<String, Object>>) list);
        }
        return Collections.emptyList();
    }

    public Object getAttr(String alias, String attr) {
        Integer idx = aliasToSlot.get(alias);
        if (idx == null) {
            return null;
        }
        Object raw = slots[idx];
        if (raw instanceof IndexedRow ir) {
            return ir.getByAttr(attr);
        }
        if (raw instanceof Map<?, ?> map) {
            return map.get(attr);
        }
        return null;
    }

    public String getString(String alias, String attr) {
        Object v = getAttr(alias, attr);
        return v == null ? null : v.toString();
    }
}
