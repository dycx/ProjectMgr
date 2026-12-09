package com.demo.xmlconsumer.context;

import java.util.Arrays;

/**
 * Immutable value object representing a composite (multi-column) join key.
 */
public final class CompositeKey {
    private final Object[] values;
    private final int hashCode;

    public CompositeKey(Object[] values) {
        this.values = values;
        this.hashCode = Arrays.hashCode(values);
    }

    public static CompositeKey of(Object[] values) {
        for (Object v : values) {
            if (v == null) {
                return null; // SQL-like NULL != NULL semantics
            }
        }
        return new CompositeKey(values);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof CompositeKey other)) return false;
        return Arrays.equals(this.values, other.values);
    }

    @Override
    public int hashCode() {
        return hashCode;
    }

    @Override
    public String toString() {
        return Arrays.toString(values);
    }
}
