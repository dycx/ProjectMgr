package com.demo.xmlconsumerv2.schema;

import java.util.List;

/**
 * Immutable compacted table for a single XML category.
 */
public final class CategoryTable {

    private final CategorySchema schema;
    private final List<IndexedRow> rows;

    public CategoryTable(CategorySchema schema, List<IndexedRow> rows) {
        this.schema = schema.freeze();
        this.rows = List.copyOf(rows);
    }

    public CategorySchema schema() {
        return schema;
    }

    public List<IndexedRow> rows() {
        return rows;
    }

    public int rowCount() {
        return rows.size();
    }

    public boolean isEmpty() {
        return rows.isEmpty();
    }
}
