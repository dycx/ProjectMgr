package com.demo.xmlconsumer.spi;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Lightweight, safe read-only view over the current row's {@code Object[] slots} array,
 * provided to L3 ({@link ColumnFunction}) and L4 ({@link DerivedSlotProvider}) Java extensions.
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
        return idx == null ? null : slots[idx];
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> getRecord(String alias) {
        Object raw = getRawSlot(alias);
        if (raw instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> getList(String alias) {
        Object raw = getRawSlot(alias);
        if (raw instanceof List<?> list) {
            return (List<Map<String, Object>>) list;
        }
        return Collections.emptyList();
    }

    public Object getAttr(String alias, String attr) {
        Map<String, Object> rec = getRecord(alias);
        return rec == null ? null : rec.get(attr);
    }

    public String getString(String alias, String attr) {
        Object v = getAttr(alias, attr);
        return v == null ? null : v.toString();
    }
}
