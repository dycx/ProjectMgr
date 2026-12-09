package com.demo.xmlconsumerv2.context;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;

/**
 * Canonical join-key normalizer enforcing:
 * <ol>
 *   <li><strong>SQL NULL != NULL semantics on blank/empty XML values</strong>: {@code null}, {@code ""},
 *       and whitespace-only strings normalize to {@code null} so empty XML tags ({@code <x/>}) never
 *       false-join with empty target keys ({@code <k2/>}).</li>
 *   <li><strong>Cross-type equivalence</strong>: {@code Long(1001L)}, {@code Integer(1001)},
 *       {@code BigDecimal("1001.00")}, and {@code " 1001 "} all normalize to canonical {@code "1001"}
 *       while preserving leading-zero string codes ({@code "0012"} stays {@code "0012"}).</li>
 * </ol>
 */
public final class CanonicalKey {

    private CanonicalKey() {}

    /**
     * Normalizes a single join key to a canonical {@link String}, or {@code null} if null/blank.
     * Note: {@link String#trim()} returns {@code this} with zero allocation when no leading/trailing
     * whitespace is present.
     */
    public static String normalizeSingle(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof String s) {
            String trimmed = s.trim();
            return trimmed.isEmpty() ? null : trimmed;
        }
        if (raw instanceof Long || raw instanceof Integer || raw instanceof Short || raw instanceof Byte
                || raw instanceof BigInteger) {
            return raw.toString();
        }
        if (raw instanceof BigDecimal bd) {
            BigDecimal stripped = bd.stripTrailingZeros();
            return stripped.toPlainString();
        }
        if (raw instanceof Double || raw instanceof Float) {
            BigDecimal bd = new BigDecimal(raw.toString()).stripTrailingZeros();
            return bd.toPlainString();
        }
        String trimmed = raw.toString().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Immutable composite key holding normalized non-null string components.
     */
    public static final class Composite {
        private final String[] parts;
        private final int hashCode;

        private Composite(String[] parts) {
            this.parts = parts;
            this.hashCode = Arrays.hashCode(parts);
        }

        public static Composite ofRaw(Object[] rawValues) {
            int len = rawValues.length;
            String[] norm = new String[len];
            for (int i = 0; i < len; i++) {
                String p = normalizeSingle(rawValues[i]);
                if (p == null) {
                    return null; // SQL NULL != NULL if any component is null/blank
                }
                norm[i] = p;
            }
            return new Composite(norm);
        }

        public static Composite ofNormalized(String[] normalizedNonNullParts) {
            return new Composite(normalizedNonNullParts);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Composite other)) return false;
            return this.hashCode == other.hashCode && Arrays.equals(this.parts, other.parts);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }

        @Override
        public String toString() {
            return Arrays.toString(parts);
        }
    }
}
