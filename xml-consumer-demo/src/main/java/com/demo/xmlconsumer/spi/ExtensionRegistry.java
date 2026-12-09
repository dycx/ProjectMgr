package com.demo.xmlconsumer.spi;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;

/**
 * Central Registry for L3 {@link ColumnFunction}s, L4 {@link DerivedSlotProvider}s,
 * and {@link ValueConverter}s. Validated at plan compile time.
 */
public final class ExtensionRegistry {

    private final Map<String, ColumnFunction> functions = new HashMap<>();
    private final Map<String, DerivedSlotProvider> slotProviders = new HashMap<>();
    private final Map<String, ValueConverter> customConverters = new HashMap<>();

    public ExtensionRegistry registerFunction(String name, ColumnFunction fn) {
        functions.put(name, fn);
        return this;
    }

    public ExtensionRegistry registerSlotProvider(String name, DerivedSlotProvider provider) {
        slotProviders.put(name, provider);
        return this;
    }

    public ExtensionRegistry registerConverter(String name, ValueConverter converter) {
        customConverters.put(name, converter);
        return this;
    }

    public ColumnFunction getFunction(String name) {
        ColumnFunction fn = functions.get(name);
        if (fn == null) {
            throw new IllegalArgumentException("Unregistered ColumnFunction (L3): '" + name + "'");
        }
        return fn;
    }

    public DerivedSlotProvider getSlotProvider(String name) {
        DerivedSlotProvider provider = slotProviders.get(name);
        if (provider == null) {
            throw new IllegalArgumentException("Unregistered DerivedSlotProvider (L4): '" + name + "'");
        }
        return provider;
    }

    /**
     * Resolves and pre-compiles a converter spec string (e.g., "trim", "scale:2",
     * "date:yyyy-MM-dd->yyyyMMdd", "mask:3:4", or a custom registered converter).
     */
    public ValueConverter resolveConverter(String spec) {
        ValueConverter custom = customConverters.get(spec);
        if (custom != null) {
            return custom;
        }
        if ("trim".equals(spec)) {
            return v -> v.toString().trim();
        }
        if ("upper".equals(spec)) {
            return v -> v.toString().toUpperCase();
        }
        if ("lower".equals(spec)) {
            return v -> v.toString().toLowerCase();
        }
        if (spec.startsWith("scale:")) {
            int scale = Integer.parseInt(spec.substring("scale:".length()));
            return v -> {
                String s = v.toString().trim();
                if (s.isEmpty()) return null;
                return new BigDecimal(s).setScale(scale, RoundingMode.HALF_UP).toPlainString();
            };
        }
        if (spec.startsWith("date:")) {
            String pattern = spec.substring("date:".length());
            String[] parts = pattern.split("->", 2);
            if (parts.length != 2) {
                throw new IllegalArgumentException("Invalid date converter spec (expected date:in->out): " + spec);
            }
            DateTimeFormatter inFmt = DateTimeFormatter.ofPattern(parts[0]);
            DateTimeFormatter outFmt = DateTimeFormatter.ofPattern(parts[1]);
            return v -> {
                String s = v.toString().trim();
                if (s.isEmpty()) return null;
                return LocalDate.parse(s, inFmt).format(outFmt);
            };
        }
        if (spec.startsWith("mask:")) {
            String[] parts = spec.substring("mask:".length()).split(":", 2);
            int head = Integer.parseInt(parts[0]);
            int tail = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            return v -> {
                String s = v.toString();
                if (s.length() <= head + tail) return s;
                return s.substring(0, head)
                        + "*".repeat(s.length() - head - tail)
                        + s.substring(s.length() - tail);
            };
        }
        if (spec.startsWith("prefix:")) {
            String prefix = spec.substring("prefix:".length());
            return v -> prefix + v;
        }
        if (spec.startsWith("suffix:")) {
            String suffix = spec.substring("suffix:".length());
            return v -> v + suffix;
        }
        throw new IllegalArgumentException("Unknown ValueConverter spec: '" + spec + "'");
    }
}
