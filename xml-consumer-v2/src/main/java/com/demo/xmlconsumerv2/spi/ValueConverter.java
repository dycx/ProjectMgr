package com.demo.xmlconsumerv2.spi;

/**
 * Composable value transformer executed in a Chain of Responsibility after extraction.
 */
@FunctionalInterface
public interface ValueConverter {
    Object convert(Object value);
}
