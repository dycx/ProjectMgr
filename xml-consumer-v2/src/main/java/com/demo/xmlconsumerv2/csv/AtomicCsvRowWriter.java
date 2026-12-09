package com.demo.xmlconsumerv2.csv;

import com.demo.xmlconsumerv2.expr.TypedExprEngine;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Atomic Temp-then-Rename RFC-4180 fixed-column CSV writer.
 *
 * <p>Key V2 production guarantees:</p>
 * <ul>
 *   <li><strong>Temp-then-Rename atomic commit</strong>: writes to a hidden {@code .tmp} sibling file;
 *       only promotes to {@code targetFile} when {@link #commit()} succeeds. If an exception aborts
 *       execution, {@link #close()} automatically deletes the partial {@code .tmp} file.</li>
 *   <li><strong>Configurable CSV dialect</strong>: delimiter, charset (UTF-8, GB18030, etc.),
 *       line separator ({@code LF} vs strict RFC-4180 {@code CRLF}), optional UTF-8 BOM, and
 *       optional spreadsheet formula-injection sanitization ({@code = + - @}).</li>
 *   <li><strong>Parallel chunk append support</strong>: {@link #formatRowTo(String[], int, char, String, boolean, Appendable)}
 *       allows worker threads to format CSV text in parallel into reusable thread-local buffers.</li>
 * </ul>
 */
public final class AtomicCsvRowWriter implements AutoCloseable {

    private final Path targetFile;
    private final Path tempFile;
    private final BufferedWriter writer;
    private final int expectedColumnCount;
    private final char delimiter;
    private final String lineSeparator;
    private final boolean sanitizeFormula;
    private long dataRowCount = 0;
    private boolean committed = false;
    private boolean closed = false;

    public AtomicCsvRowWriter(Path targetFile, int expectedColumnCount) throws IOException {
        this(targetFile, expectedColumnCount, ',', "\n", StandardCharsets.UTF_8, false, false);
    }

    public AtomicCsvRowWriter(
            Path targetFile,
            int expectedColumnCount,
            char delimiter,
            String lineSeparator,
            Charset charset,
            boolean writeBom,
            boolean sanitizeFormula) throws IOException {
        Path parent = targetFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        this.targetFile = targetFile;
        this.tempFile = targetFile.resolveSibling(
                "." + targetFile.getFileName().toString() + "." + System.nanoTime() + ".tmp");
        OutputStream rawOut = Files.newOutputStream(tempFile);
        if (writeBom && StandardCharsets.UTF_8.equals(charset)) {
            rawOut.write(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
        }
        this.writer = new BufferedWriter(new OutputStreamWriter(rawOut, charset), 64 * 1024);
        this.expectedColumnCount = expectedColumnCount;
        this.delimiter = delimiter;
        this.lineSeparator = lineSeparator == null ? "\n" : lineSeparator;
        this.sanitizeFormula = sanitizeFormula;
    }

    public AtomicCsvRowWriter(Writer rawWriter, int expectedColumnCount) {
        this.targetFile = null;
        this.tempFile = null;
        this.writer = (rawWriter instanceof BufferedWriter bw)
                ? bw
                : new BufferedWriter(rawWriter, 64 * 1024);
        this.expectedColumnCount = expectedColumnCount;
        this.delimiter = ',';
        this.lineSeparator = "\n";
        this.sanitizeFormula = false;
    }

    public void writeHeader(String[] headers) throws IOException {
        formatRowTo(headers, expectedColumnCount, delimiter, lineSeparator, false, writer);
    }

    public void writeDataRow(String[] row) throws IOException {
        formatRowTo(row, expectedColumnCount, delimiter, lineSeparator, sanitizeFormula, writer);
        dataRowCount++;
    }

    /**
     * Lightweight reusable {@code char[]} buffer writing directly into {@code BufferedWriter.write(char[], 0, len)}
     * without {@code Writer.append(CharSequence)}'s hidden {@code String.valueOf(csq)} heap copy.
     */
    public static final class CharChunkBuffer {
        private char[] buf;
        private int len = 0;

        public CharChunkBuffer(int initialCapacity) {
            this.buf = new char[initialCapacity];
        }

        public void reset() {
            this.len = 0;
        }

        public int length() {
            return len;
        }

        public char[] array() {
            return buf;
        }

        public void append(char c) {
            if (len + 1 > buf.length) {
                grow(len + 1);
            }
            buf[len++] = c;
        }

        public void append(String s) {
            int n = s.length();
            if (n == 0) return;
            if (len + n > buf.length) {
                grow(len + n);
            }
            s.getChars(0, n, buf, len);
            len += n;
        }

        private void grow(int minCap) {
            int newCap = Math.max(buf.length << 1, minCap);
            this.buf = java.util.Arrays.copyOf(buf, newCap);
        }
    }

    public void writePreformattedChunk(CharChunkBuffer chunk, long rowsInChunk) throws IOException {
        int n = chunk.length();
        if (n > 0) {
            writer.write(chunk.array(), 0, n);
            dataRowCount += rowsInChunk;
        }
    }

    public static void formatRowToChunk(
            String[] row,
            int expectedColumnCount,
            char delimiter,
            String lineSeparator,
            boolean sanitizeFormula,
            CharChunkBuffer out) {
        if (row.length != expectedColumnCount) {
            throw new IllegalStateException(
                    "Fixed CSV column count mismatch: expected " + expectedColumnCount
                            + " but got " + row.length);
        }
        for (int i = 0; i < expectedColumnCount; i++) {
            if (i > 0) {
                out.append(delimiter);
            }
            String rawCell = row[i];
            if (rawCell == null || rawCell.isEmpty()) {
                continue;
            }
            String cell = sanitizeFormula ? sanitizeFormulaCell(rawCell) : rawCell;
            boolean needsQuotes = false;
            int len = cell.length();
            for (int k = 0; k < len; k++) {
                char c = cell.charAt(k);
                if (c == delimiter || c == '"' || c == '\n' || c == '\r') {
                    needsQuotes = true;
                    break;
                }
            }
            if (!needsQuotes) {
                out.append(cell);
            } else {
                out.append('"');
                for (int k = 0; k < len; k++) {
                    char c = cell.charAt(k);
                    if (c == '"') {
                        out.append('"');
                        out.append('"');
                    } else {
                        out.append(c);
                    }
                }
                out.append('"');
            }
        }
        out.append(lineSeparator);
    }

    public static void formatRowTo(
            String[] row,
            int expectedColumnCount,
            char delimiter,
            String lineSeparator,
            boolean sanitizeFormula,
            Appendable out) throws IOException {
        if (row.length != expectedColumnCount) {
            throw new IllegalStateException(
                    "Fixed CSV column count mismatch: expected " + expectedColumnCount
                            + " but got " + row.length);
        }
        for (int i = 0; i < row.length; i++) {
            if (i > 0) {
                out.append(delimiter);
            }
            appendCell(row[i], delimiter, sanitizeFormula, out);
        }
        out.append(lineSeparator);
    }

    private static void appendCell(
            String rawCell,
            char delimiter,
            boolean sanitizeFormula,
            Appendable out) throws IOException {
        if (rawCell == null || rawCell.isEmpty()) {
            return;
        }
        String cell = sanitizeFormula ? sanitizeFormulaCell(rawCell) : rawCell;
        boolean needsQuotes = false;
        int len = cell.length();
        for (int i = 0; i < len; i++) {
            char c = cell.charAt(i);
            if (c == delimiter || c == '"' || c == '\n' || c == '\r') {
                needsQuotes = true;
                break;
            }
        }
        if (!needsQuotes) {
            out.append(cell);
            return;
        }
        out.append('"');
        for (int i = 0; i < len; i++) {
            char c = cell.charAt(i);
            if (c == '"') {
                out.append("\"\"");
            } else {
                out.append(c);
            }
        }
        out.append('"');
    }

    private static String sanitizeFormulaCell(String s) {
        char first = s.charAt(0);
        if (first == '=' || first == '@' || first == '\t' || first == '\r') {
            return "'" + s;
        }
        if ((first == '+' || first == '-') && !TypedExprEngine.isPlainDecimalWithoutLeadingZero(s)) {
            return "'" + s;
        }
        return s;
    }

    public long getDataRowCount() {
        return dataRowCount;
    }

    public void commit() throws IOException {
        if (committed) {
            return;
        }
        writer.flush();
        writer.close();
        closed = true;
        if (tempFile != null && targetFile != null) {
            try {
                Files.move(tempFile, targetFile,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tempFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        committed = true;
    }

    @Override
    public void close() throws IOException {
        try {
            if (!closed) {
                writer.close();
                closed = true;
            }
        } finally {
            if (!committed && tempFile != null) {
                Files.deleteIfExists(tempFile);
            }
        }
    }
}
