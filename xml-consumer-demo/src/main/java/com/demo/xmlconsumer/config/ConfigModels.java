package com.demo.xmlconsumer.config;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Declarative configuration model records loaded from JSON/YAML.
 */
public final class ConfigModels {

    private ConfigModels() {}

    public enum JoinCardinality {
        /** 1:0..1 — stores a single {@code Map<String, Object>} (or null) in the target slot. */
        FIRST,
        /** 1:N without row expansion — stores {@code List<Map<String, Object>>} in the target slot. */
        LIST,
        /** 1:N with SQL LEFT JOIN row fan-out — expands 1 frame into N frames (or 1 frame with null). */
        EXPAND
    }

    public record RelationSpec(
            String alias,
            String from,
            List<String> sourceKeys,
            String targetCategory,
            List<String> targetKeys,
            String fromSlot,
            String provider,
            List<String> dependsOn,
            String filter,
            String sortBy,
            JoinCardinality cardinality
    ) {
        public boolean isDerivedProvider() {
            return provider != null && !provider.isBlank();
        }

        public boolean isSubListDerivation() {
            return fromSlot != null && !fromSlot.isBlank();
        }

        public boolean isCategoryLookup() {
            return !isDerivedProvider() && !isSubListDerivation();
        }

        public List<String> upstreamAliases() {
            if (isDerivedProvider()) {
                return dependsOn == null ? Collections.emptyList() : dependsOn;
            }
            if (isSubListDerivation()) {
                return List.of(fromSlot);
            }
            return from == null ? Collections.emptyList() : List.of(from);
        }
    }

    public record DomainRelationCatalog(
            String baseCategory,
            String baseAlias,
            List<RelationSpec> relations
    ) {}

    public record FieldGroupCatalog(
            Map<String, List<ColumnSpec>> groups
    ) {
        public static FieldGroupCatalog empty() {
            return new FieldGroupCatalog(Collections.emptyMap());
        }
    }

    public record ColumnSpec(
            String include,
            String header,
            String ref,
            String fromList,
            String filter,
            String sortBy,
            String pick,
            String agg,
            List<String> coalesce,
            String expr,
            String fn,
            List<String> args,
            List<String> dependsOn,
            String constant,
            List<String> converters,
            String defaultValue
    ) {
        public boolean isInclude() {
            return include != null && !include.isBlank();
        }
    }

    public record ConsumerSpec(
            String consumerId,
            String baseCategory,
            String baseAlias,
            String baseFilter,
            String fileName,
            boolean writeHeader,
            List<RelationSpec> localRelations,
            List<ColumnSpec> columns
    ) {}
}
