package com.demo.xmlconsumer.spi;

/**
 * Composable value transformer executed in a Chain of Responsibility after extraction.
 */
@FunctionalInterface
public interface ValueConverter {
    Object convert(Object value);
}
