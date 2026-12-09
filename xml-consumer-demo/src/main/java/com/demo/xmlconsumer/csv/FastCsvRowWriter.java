package com.demo.xmlconsumer.csv;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Streaming RFC-4180 compliant fixed-column CSV writer.
 *
 * <p>Writes cells directly to a 64KB {@link BufferedWriter} without {@code String.join}
 * intermediate allocations, and enforces the fixed-column-count invariant on every row.</p>
 */
public final class FastCsvRowWriter implements AutoCloseable {

    private final BufferedWriter writer;
    private final int expectedColumnCount;
    private long dataRowCount = 0;

    public FastCsvRowWriter(Path outputFile, int expectedColumnCount) throws IOException {
        Path parent = outputFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        this.writer = new BufferedWriter(
                Files.newBufferedWriter(outputFile, StandardCharsets.UTF_8), 64 * 1024);
        this.expectedColumnCount = expectedColumnCount;
    }

    public FastCsvRowWriter(Writer rawWriter, int expectedColumnCount) {
        this.writer = (rawWriter instanceof BufferedWriter bw)
                ? bw
                : new BufferedWriter(rawWriter, 64 * 1024);
        this.expectedColumnCount = expectedColumnCount;
    }

    public void writeHeader(String[] headers) throws IOException {
        writeInternal(headers);
    }

    public void writeDataRow(String[] row) throws IOException {
        writeInternal(row);
        dataRowCount++;
    }

    private void writeInternal(String[] row) throws IOException {
        if (row.length != expectedColumnCount) {
            throw new IllegalStateException(
                    "Fixed CSV column count mismatch: expected " + expectedColumnCount
                            + " but got " + row.length);
        }
        for (int i = 0; i < row.length; i++) {
            if (i > 0) {
                writer.write(',');
            }
            writeCell(row[i]);
        }
        writer.write('\n');
    }

    private void writeCell(String cell) throws IOException {
        if (cell == null || cell.isEmpty()) {
            return;
        }
        boolean needsQuotes = false;
        int len = cell.length();
        for (int i = 0; i < len; i++) {
            char c = cell.charAt(i);
            if (c == ',' || c == '"' || c == '\n' || c == '\r') {
                needsQuotes = true;
                break;
            }
        }
        if (!needsQuotes) {
            writer.write(cell);
            return;
        }
        writer.write('"');
        for (int i = 0; i < len; i++) {
            char c = cell.charAt(i);
            if (c == '"') {
                writer.write("\"\"");
            } else {
                writer.write(c);
            }
        }
        writer.write('"');
    }

    public long getDataRowCount() {
        return dataRowCount;
    }

    public void flush() throws IOException {
        writer.flush();
    }

    @Override
    public void close() throws IOException {
        writer.close();
    }
}
