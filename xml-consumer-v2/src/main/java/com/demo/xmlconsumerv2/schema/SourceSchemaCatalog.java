package com.demo.xmlconsumerv2.schema;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compile-time source data contract catalog loaded from {@code xml-schema.json}.
 *
 * <p>Prevents typos in {@code alias.attr}, join keys, filters, sort fields, or expressions from
 * silently producing empty CSV columns in production, and pre-seeds deterministic {@code colIdx}
 * layouts so planners and bytecode generators can bind integer column offsets statically.</p>
 */
public final class SourceSchemaCatalog {

    public record CategoryContract(
            String categoryName,
            Map<String, FieldType> fields,
            List<String> allowPrefixes
    ) {
        public boolean acceptsField(String attr) {
            if (fields.containsKey(attr)) {
                return true;
            }
            for (String prefix : allowPrefixes) {
                if (attr.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }

        public FieldType resolveType(String attr) {
            FieldType explicit = fields.get(attr);
            return explicit != null ? explicit : FieldType.STRING;
        }
    }

    private final boolean strictFieldValidation;
    private final Map<String, CategoryContract> categories;
    private final Map<String, CategorySchema> preseededSchemas;

    public SourceSchemaCatalog(boolean strictFieldValidation, Map<String, CategoryContract> categories) {
        this.strictFieldValidation = strictFieldValidation;
        this.categories = Collections.unmodifiableMap(new LinkedHashMap<>(categories));
        Map<String, CategorySchema> seeds = new LinkedHashMap<>();
        for (CategoryContract c : categories.values()) {
            CategorySchema s = new CategorySchema(c.categoryName());
            for (Map.Entry<String, FieldType> e : c.fields().entrySet()) {
                s.register(e.getKey(), e.getValue());
            }
            seeds.put(c.categoryName(), s.freeze());
        }
        this.preseededSchemas = Collections.unmodifiableMap(seeds);
    }

    public static SourceSchemaCatalog permissive() {
        return new SourceSchemaCatalog(false, Collections.emptyMap());
    }

    public boolean isStrictFieldValidation() {
        return strictFieldValidation;
    }

    public boolean hasCategories() {
        return !categories.isEmpty();
    }

    public void validateCategory(String category, String location) {
        if (!strictFieldValidation || categories.isEmpty()) {
            return;
        }
        if (!categories.containsKey(category)) {
            throw new IllegalArgumentException(
                    "Schema validation failed at " + location + ": unknown category '" + category
                            + "' (known: " + categories.keySet() + ")");
        }
    }

    public FieldType validateField(String category, String attr, String location) {
        if (category == null) {
            return FieldType.ANY;
        }
        CategoryContract contract = categories.get(category);
        if (contract == null) {
            if (strictFieldValidation && !categories.isEmpty()) {
                throw new IllegalArgumentException(
                        "Schema validation failed at " + location + ": unknown category '" + category + "'");
            }
            return FieldType.ANY;
        }
        if (strictFieldValidation && !contract.acceptsField(attr)) {
            throw new IllegalArgumentException(
                    "Schema validation failed at " + location + ": unknown field '" + category + "." + attr
                            + "' (declared fields: " + contract.fields().keySet() + ")");
        }
        return contract.resolveType(attr);
    }

    /**
     * Returns the canonical pre-seeded column index if statically declared in {@code xml-schema.json},
     * or {@code -1} for dynamic/unseeded attributes.
     */
    public int preseededColumnIndex(String category, String attr) {
        if (category == null) {
            return -1;
        }
        CategorySchema seed = preseededSchemas.get(category);
        return seed == null ? -1 : seed.indexOf(attr);
    }

    public CategorySchema getPreseededSchema(String category) {
        return preseededSchemas.get(category);
    }

    /**
     * Creates a mutable {@link CategorySchema} builder initialized with the exact pre-seeded column
     * prefix indices (0..K-1) so runtime rows always match compile-time static column indices.
     */
    public CategorySchema newWorkingSchema(String category) {
        CategorySchema working = new CategorySchema(category);
        CategoryContract contract = categories.get(category);
        if (contract != null) {
            for (Map.Entry<String, FieldType> e : contract.fields().entrySet()) {
                working.register(e.getKey(), e.getValue());
            }
        }
        return working;
    }
}
