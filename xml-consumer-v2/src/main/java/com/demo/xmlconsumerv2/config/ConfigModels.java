package com.demo.xmlconsumerv2.config;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Declarative configuration models preserving 100% of V1 capabilities while adding V2 contracts:
 * {@link OnMultiplePolicy}, {@link ErrorPolicy}, {@link LineSeparatorPolicy}, {@code expectedColumnCount},
 * and L4 {@code producedFields} schema hints.
 */
public final class ConfigModels {

    private ConfigModels() {}

    public enum JoinCardinality {
        /** 1:0..1 — stores a single record (or null) in the target slot. */
        FIRST,
        /** 1:N without row expansion — stores {@code List<IndexedRow>} in the target slot. */
        LIST,
        /** 1:N with SQL LEFT JOIN row fan-out — streams N expanded rows (or 1 row with null). */
        EXPAND
    }

    /** Guard policy when a {@link JoinCardinality#FIRST} join matches &gt; 1 target records. */
    public enum OnMultiplePolicy {
        /** Deterministically pick the first record (after optional sortBy). */
        FIRST,
        /** Pick the first record and increment runtime ambiguity warning counter. */
        WARN,
        /** Fail fast when 1:1 join invariant is violated by dirty upstream data. */
        FAIL
    }

    /** Graded runtime fault-tolerance &amp; Dead-Letter Queue (DLQ) policy. */
    public enum ErrorPolicy {
        /** Abort consumer immediately and clean up temporary {@code *.tmp} file. */
        FAIL_FAST,
        /** Fall back to column {@code default} on field/converter error and record audit metric. */
        FIELD_FALLBACK,
        /** Route dirty rows to {@code *.dlq.log} and skip up to {@code maxSkippedRows}. */
        SKIP_ROW_WITH_LIMIT
    }

    /** CSV line ending policy (LF vs strict RFC-4180 CRLF). */
    public enum LineSeparatorPolicy {
        LF("\n"),
        CRLF("\r\n");

        private final String separator;

        LineSeparatorPolicy(String separator) {
            this.separator = separator;
        }

        public String separator() {
            return separator;
        }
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
            List<String> producedFields,
            String filter,
            String sortBy,
            JoinCardinality cardinality,
            OnMultiplePolicy onMultiple
    ) {
        public RelationSpec {
            sourceKeys = sourceKeys == null ? Collections.emptyList() : List.copyOf(sourceKeys);
            targetKeys = targetKeys == null ? Collections.emptyList() : List.copyOf(targetKeys);
            dependsOn = dependsOn == null ? Collections.emptyList() : List.copyOf(dependsOn);
            producedFields = producedFields == null ? Collections.emptyList() : List.copyOf(producedFields);
            cardinality = cardinality == null ? JoinCardinality.FIRST : cardinality;
            onMultiple = onMultiple == null ? OnMultiplePolicy.FIRST : onMultiple;
        }

        /** Backward-compatible convenience constructor matching V1's 11-arg signature. */
        public RelationSpec(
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
                JoinCardinality cardinality) {
            this(alias, from, sourceKeys, targetCategory, targetKeys, fromSlot, provider,
                    dependsOn, Collections.emptyList(), filter, sortBy, cardinality, OnMultiplePolicy.FIRST);
        }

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
                return dependsOn;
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
            String defaultValue,
            boolean blankAsNull
    ) {
        public ColumnSpec {
            coalesce = coalesce == null ? Collections.emptyList() : List.copyOf(coalesce);
            args = args == null ? Collections.emptyList() : List.copyOf(args);
            dependsOn = dependsOn == null ? Collections.emptyList() : List.copyOf(dependsOn);
            converters = converters == null ? Collections.emptyList() : List.copyOf(converters);
            defaultValue = defaultValue == null ? "" : defaultValue;
        }

        /** Backward-compatible convenience constructor matching V1's 16-arg signature. */
        public ColumnSpec(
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
                String defaultValue) {
            this(include, header, ref, fromList, filter, sortBy, pick, agg, coalesce,
                    expr, fn, args, dependsOn, constant, converters, defaultValue, true);
        }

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
            Integer expectedColumnCount,
            LineSeparatorPolicy lineSeparator,
            char delimiter,
            String charset,
            boolean writeBom,
            boolean sanitizeFormula,
            ErrorPolicy errorPolicy,
            int maxSkippedRows,
            boolean allowCartesianExpand,
            List<RelationSpec> localRelations,
            List<ColumnSpec> columns
    ) {
        public ConsumerSpec {
            lineSeparator = lineSeparator == null ? LineSeparatorPolicy.LF : lineSeparator;
            delimiter = delimiter == '\0' ? ',' : delimiter;
            charset = (charset == null || charset.isBlank()) ? "UTF-8" : charset;
            errorPolicy = errorPolicy == null ? ErrorPolicy.FAIL_FAST : errorPolicy;
            localRelations = localRelations == null ? Collections.emptyList() : List.copyOf(localRelations);
            columns = columns == null ? Collections.emptyList() : List.copyOf(columns);
        }

        /** Backward-compatible convenience constructor matching V1's 8-arg signature. */
        public ConsumerSpec(
                String consumerId,
                String baseCategory,
                String baseAlias,
                String baseFilter,
                String fileName,
                boolean writeHeader,
                List<RelationSpec> localRelations,
                List<ColumnSpec> columns) {
            this(consumerId, baseCategory, baseAlias, baseFilter, fileName, writeHeader,
                    null, LineSeparatorPolicy.LF, ',', "UTF-8", false, false,
                    ErrorPolicy.FAIL_FAST, 0, false, localRelations, columns);
        }
    }
}
