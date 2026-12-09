package com.demo.xmlconsumer.planner;

import com.demo.xmlconsumer.context.XmlDataContext;
import com.demo.xmlconsumer.spi.ValueConverter;

/**
 * Pre-compiled CSV column definition combining an extractor strategy, a converter chain,
 * and a default fallback string.
 */
public final class CompiledColumn {
    private final String header;
    private final SlotValueExtractor extractor;
    private final ValueConverter[] converters;
    private final String defaultValue;

    public CompiledColumn(
            String header,
            SlotValueExtractor extractor,
            ValueConverter[] converters,
            String defaultValue) {
        this.header = header;
        this.extractor = extractor;
        this.converters = converters;
        this.defaultValue = defaultValue == null ? "" : defaultValue;
    }

    public String header() {
        return header;
    }

    public String evaluateToString(Object[] slots, XmlDataContext ctx) {
        Object val = extractor.extract(slots, ctx);
        for (ValueConverter converter : converters) {
            if (val == null) break;
            val = converter.convert(val);
        }
        return val != null ? val.toString() : defaultValue;
    }
}
