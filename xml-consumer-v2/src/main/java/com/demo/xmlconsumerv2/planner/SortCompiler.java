package com.demo.xmlconsumerv2.planner;

import com.demo.xmlconsumerv2.expr.TypedExprEngine;
import com.demo.xmlconsumerv2.schema.FieldType;
import com.demo.xmlconsumerv2.schema.IndexedRow;
import com.demo.xmlconsumerv2.schema.SourceSchemaCatalog;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Multi-column deterministic sort compiler with strict compile-time syntax and schema validation.
 *
 * <p>Fixes V1's silent sort-direction inversion bug where {@code "updateTime DESC, id ASC"}
 * silently degraded to ascending order. Supports comma-separated multi-key specs such as
 * {@code "updateTime DESC, x ASC"} and explicit type hints {@code "amount:num DESC"}.</p>
 */
public final class SortCompiler {

    public record SortKey(
            String attr,
            int preseededColIdx,
            FieldType fieldType,
            boolean descending
    ) {}

    private SortCompiler() {}

    public static List<SortKey> parseSortKeys(
            String sortBy,
            String targetCategory,
            SourceSchemaCatalog schemaCatalog,
            String contextLocation) {
        if (sortBy == null || sortBy.isBlank()) {
            return List.of();
        }
        SourceSchemaCatalog catalog = schemaCatalog == null ? SourceSchemaCatalog.permissive() : schemaCatalog;
        String[] clauses = sortBy.split(",");
        List<SortKey> keys = new ArrayList<>(clauses.length);

        for (String rawClause : clauses) {
            String clause = rawClause.trim();
            if (clause.isEmpty()) {
                throw new IllegalArgumentException("Empty sortBy clause in '" + sortBy + "' at " + contextLocation);
            }
            String[] tokens = clause.split("\\s+");
            if (tokens.length > 2) {
                throw new IllegalArgumentException(
                        "Invalid sortBy clause '" + clause + "' (expected '<attr> [ASC|DESC]') at " + contextLocation);
            }
            String fieldSpec = tokens[0];
            FieldType hintedType = null;
            int colon = fieldSpec.indexOf(':');
            String attr;
            if (colon > 0) {
                attr = fieldSpec.substring(0, colon).trim();
                String hint = fieldSpec.substring(colon + 1).trim().toLowerCase();
                hintedType = switch (hint) {
                    case "num", "number", "decimal" -> FieldType.DECIMAL;
                    case "str", "string" -> FieldType.STRING;
                    default -> throw new IllegalArgumentException(
                            "Unknown sort type hint ':" + hint + "' in '" + sortBy + "' at " + contextLocation);
                };
            } else {
                attr = fieldSpec;
            }

            boolean desc = false;
            if (tokens.length == 2) {
                String dir = tokens[1];
                if ("DESC".equalsIgnoreCase(dir)) {
                    desc = true;
                } else if ("ASC".equalsIgnoreCase(dir)) {
                    desc = false;
                } else {
                    throw new IllegalArgumentException(
                            "Invalid sort direction '" + dir + "' (expected ASC or DESC) in '"
                                    + sortBy + "' at " + contextLocation);
                }
            }

            FieldType schemaType = catalog.validateField(targetCategory, attr, contextLocation + " sortBy");
            FieldType effectiveType = hintedType != null ? hintedType : schemaType;
            int preseededIdx = catalog.preseededColumnIndex(targetCategory, attr);
            keys.add(new SortKey(attr, preseededIdx, effectiveType, desc));
        }
        return List.copyOf(keys);
    }

    public static Comparator<Map<String, Object>> compileComparator(
            String sortBy,
            String targetCategory,
            SourceSchemaCatalog schemaCatalog,
            String contextLocation) {
        List<SortKey> keys = parseSortKeys(sortBy, targetCategory, schemaCatalog, contextLocation);
        if (keys.isEmpty()) {
            return null;
        }
        final SortKey[] keyArr = keys.toArray(new SortKey[0]);
        return (m1, m2) -> {
            for (SortKey key : keyArr) {
                Object v1 = readField(m1, targetCategory, key);
                Object v2 = readField(m2, targetCategory, key);
                if (v1 == null && v2 == null) continue;
                if (v1 == null) return 1;  // nulls always last
                if (v2 == null) return -1;
                int cmp = TypedExprEngine.compareValues(v1, v2, key.fieldType());
                if (cmp != 0) {
                    return key.descending() ? -cmp : cmp;
                }
            }
            return 0;
        };
    }

    private static Object readField(Map<String, Object> rec, String category, SortKey key) {
        if (rec == null) return null;
        if (rec instanceof IndexedRow ir) {
            return ir.getPreseeded(category, key.preseededColIdx(), key.attr());
        }
        return rec.get(key.attr());
    }
}
