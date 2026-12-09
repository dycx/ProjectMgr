package com.demo.xmlconsumerv2.schema;

/**
 * Explicit logical field types used for compile-time schema validation and type-safe comparisons.
 */
public enum FieldType {
    STRING,
    INTEGER,
    DECIMAL,
    BOOLEAN,
    DATE,
    DATETIME,
    ANY;

    public boolean isNumeric() {
        return this == INTEGER || this == DECIMAL;
    }

    public static FieldType fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            return ANY;
        }
        return FieldType.valueOf(raw.trim().toUpperCase());
    }
}
