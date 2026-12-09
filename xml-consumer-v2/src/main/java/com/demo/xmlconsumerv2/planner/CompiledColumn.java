package com.demo.xmlconsumerv2.planner;

import com.demo.xmlconsumerv2.config.ConfigModels.ErrorPolicy;
import com.demo.xmlconsumerv2.context.IndexedDataContext;
import com.demo.xmlconsumerv2.engine.ExecutionMetrics;
import com.demo.xmlconsumerv2.schema.SourceSchemaCatalog;
import com.demo.xmlconsumerv2.spi.ValueConverter;

import java.util.Map;

/**
 * Pre-compiled CSV column definition combining an extractor strategy, converter chain,
 * blank-as-null normalization, and {@link ErrorPolicy#FIELD_FALLBACK} fault isolation.
 */
public final class CompiledColumn {
    private final String header;
    private final SlotValueExtractor extractor;
    private final ValueConverter[] converters;
    private final String defaultValue;
    private final boolean blankAsNull;

    public CompiledColumn(
            String header,
            SlotValueExtractor extractor,
            ValueConverter[] converters,
            String defaultValue,
            boolean blankAsNull) {
        this.header = header;
        this.extractor = extractor;
        this.converters = converters;
        this.defaultValue = defaultValue == null ? "" : defaultValue;
        this.blankAsNull = blankAsNull;
    }

    public String header() { return header; }
    public SlotValueExtractor extractor() { return extractor; }
    public ValueConverter[] converters() { return converters; }
    public String defaultValue() { return defaultValue; }
    public boolean blankAsNull() { return blankAsNull; }

    public boolean isPureDirectProjection() {
        return converters.length == 0 && extractor instanceof SlotValueExtractor.DirectSlotExtractor;
    }

    public String evaluateToString(
            Object[] slots,
            IndexedDataContext ctx,
            ErrorPolicy errorPolicy,
            String consumerId,
            ExecutionMetrics metrics) {
        try {
            Object val = extractor.extract(slots, ctx);
            if (blankAsNull && val instanceof String s && s.isEmpty()) {
                val = null;
            }
            for (ValueConverter converter : converters) {
                if (val == null) break;
                val = converter.convert(val);
            }
            if (val == null) {
                return defaultValue;
            }
            String str = val.toString();
            if (blankAsNull && str.isEmpty()) {
                return defaultValue;
            }
            return str;
        } catch (RuntimeException ex) {
            if (errorPolicy == ErrorPolicy.FIELD_FALLBACK) {
                if (metrics != null) {
                    metrics.recordFieldFallback(consumerId, header);
                }
                return defaultValue;
            }
            throw new ColumnEvaluationException(header, ex);
        }
    }

    public CompiledColumn withExtractor(SlotValueExtractor newExtractor) {
        return new CompiledColumn(header, newExtractor, converters, defaultValue, blankAsNull);
    }

    public CompiledColumn remapToSuperDag(
            int[] localToSuperSlot,
            Map<String, Integer> localAliasToSlot,
            SourceSchemaCatalog schemaCatalog) {
        return new CompiledColumn(
                header,
                extractor.remapToSuperDag(localToSuperSlot, localAliasToSlot, schemaCatalog),
                converters,
                defaultValue,
                blankAsNull);
    }

    public static final class ColumnEvaluationException extends RuntimeException {
        private final String columnHeader;

        public ColumnEvaluationException(String columnHeader, Throwable cause) {
            super("Failed evaluating column '" + columnHeader + "': " + cause.getMessage(), cause);
            this.columnHeader = columnHeader;
        }

        public String columnHeader() {
            return columnHeader;
        }
    }
}
