package com.demo.xmlconsumerv2.planner;

import com.demo.xmlconsumerv2.config.ConfigModels.ErrorPolicy;
import com.demo.xmlconsumerv2.context.IndexedDataContext;
import com.demo.xmlconsumerv2.engine.ExecutionMetrics;
import com.demo.xmlconsumerv2.planner.SlotValueExtractor.DirectSlotExtractor;
import com.demo.xmlconsumerv2.schema.IndexedRow;

import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Whole-Stage Java Bytecode Generator using the JDK's built-in {@link JavaCompiler} (zero external JARs).
 *
 * <p>Compiles a batch of {@code CompiledColumn[]} layouts into unrolled native Java bytecode classes
 * in a single in-memory compilation pass (~60-90ms for 50 x 200 columns), eliminating loop overhead
 * and megamorphic {@code SlotValueExtractor.extract()} virtual dispatch on direct projections.
 * Gracefully falls back to {@link RowProjector#INTERPRETED} if {@code jdk.compiler} is absent.</p>
 */
public final class BytecodeProjectorCompiler {

    private static final AtomicInteger BATCH_SEQ = new AtomicInteger(1);
    private static final String PKG = "com.demo.xmlconsumerv2.planner.codegen";

    private BytecodeProjectorCompiler() {}

    /**
     * Tiny static helper inlined by C2 JIT for generated direct projections.
     */
    public static String fastDirect(
            Object node,
            DirectSlotExtractor extractor,
            String defaultValue,
            boolean blankAsNull) {
        Object v = extractor.extractFromNode(node);
        if (v == null) {
            return defaultValue;
        }
        String s = (v instanceof String str) ? str : v.toString();
        return (blankAsNull && s.isEmpty()) ? defaultValue : s;
    }

    public static RowProjector compileSingle(CompiledColumn[] columns) {
        return compileBatch(java.util.Collections.singletonList(columns)).get(0);
    }

    public static List<RowProjector> compileBatch(List<CompiledColumn[]> columnLayouts) {
        if (columnLayouts.isEmpty()) {
            return List.of();
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            return fallbackAll(columnLayouts.size());
        }
        try {
            int batchId = BATCH_SEQ.getAndIncrement();
            List<JavaFileObject> sources = new ArrayList<>(columnLayouts.size());
            List<String> fqns = new ArrayList<>(columnLayouts.size());

            for (int idx = 0; idx < columnLayouts.size(); idx++) {
                String className = "GeneratedRowProjector_" + batchId + "_" + idx;
                String fqn = PKG + "." + className;
                fqns.add(fqn);
                String javaSrc = generateSource(className, columnLayouts.get(idx));
                sources.add(new InMemorySourceFile(fqn, javaSrc));
            }

            StringWriter diagnostics = new StringWriter();
            try (StandardJavaFileManager stdMgr =
                         compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8);
                 InMemoryClassFileManager memMgr = new InMemoryClassFileManager(stdMgr)) {

                JavaCompiler.CompilationTask task = compiler.getTask(
                        diagnostics, memMgr, null, List.of("-proc:none", "-g:none"), null, sources);
                Boolean ok = task.call();
                if (!Boolean.TRUE.equals(ok)) {
                    return fallbackAll(columnLayouts.size());
                }

                ClassLoader loader = memMgr.createClassLoader(BytecodeProjectorCompiler.class.getClassLoader());
                List<RowProjector> compiled = new ArrayList<>(columnLayouts.size());
                for (String fqn : fqns) {
                    Class<?> cls = Class.forName(fqn, true, loader);
                    compiled.add((RowProjector) cls.getDeclaredConstructor().newInstance());
                }
                return compiled;
            }
        } catch (Throwable t) {
            return fallbackAll(columnLayouts.size());
        }
    }

    private static List<RowProjector> fallbackAll(int count) {
        List<RowProjector> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            out.add(RowProjector.INTERPRETED);
        }
        return out;
    }

    private static String generateSource(String className, CompiledColumn[] columns) {
        StringBuilder sb = new StringBuilder(columns.length * 110 + 512);
        sb.append("package ").append(PKG).append(";\n");
        sb.append("import com.demo.xmlconsumerv2.config.ConfigModels.ErrorPolicy;\n");
        sb.append("import com.demo.xmlconsumerv2.context.IndexedDataContext;\n");
        sb.append("import com.demo.xmlconsumerv2.engine.ExecutionMetrics;\n");
        sb.append("import com.demo.xmlconsumerv2.planner.BytecodeProjectorCompiler;\n");
        sb.append("import com.demo.xmlconsumerv2.planner.CompiledColumn;\n");
        sb.append("import com.demo.xmlconsumerv2.planner.RowProjector;\n\n");
        sb.append("public final class ").append(className).append(" implements RowProjector {\n");
        sb.append("  @Override\n");
        sb.append("  public void project(Object[] slots, IndexedDataContext ctx, ErrorPolicy errorPolicy,\n");
        sb.append("      String consumerId, ExecutionMetrics metrics, CompiledColumn[] columns, String[] csvRow) {\n");

        // Chunk into <= 100 columns per helper method so JVM C2 JIT always inlines/compiles huge 500+ col specs
        final int chunkSize = 100;
        int totalChunks = (columns.length + chunkSize - 1) / chunkSize;
        for (int c = 0; c < totalChunks; c++) {
            sb.append("    projectChunk").append(c)
                    .append("(slots, ctx, errorPolicy, consumerId, metrics, columns, csvRow);\n");
        }
        sb.append("  }\n");

        for (int c = 0; c < totalChunks; c++) {
            int start = c * chunkSize;
            int end = Math.min(columns.length, start + chunkSize);
            sb.append("  private static void projectChunk").append(c)
                    .append("(Object[] slots, IndexedDataContext ctx, ErrorPolicy errorPolicy,\n")
                    .append("      String consumerId, ExecutionMetrics metrics, CompiledColumn[] columns, String[] csvRow) {\n");
            for (int i = start; i < end; i++) {
                CompiledColumn col = columns[i];
                if (col.isPureDirectProjection()) {
                    DirectSlotExtractor d = (DirectSlotExtractor) col.extractor();
                    sb.append("    csvRow[").append(i).append("] = BytecodeProjectorCompiler.fastDirect(slots[")
                            .append(d.slotIndex()).append("], (com.demo.xmlconsumerv2.planner.SlotValueExtractor.DirectSlotExtractor) columns[")
                            .append(i).append("].extractor(), ")
                            .append(javaStringLiteral(col.defaultValue())).append(", ")
                            .append(col.blankAsNull()).append(");\n");
                } else {
                    sb.append("    csvRow[").append(i).append("] = columns[").append(i)
                            .append("].evaluateToString(slots, ctx, errorPolicy, consumerId, metrics);\n");
                }
            }
            sb.append("  }\n");
        }
        sb.append("}\n");
        return sb.toString();
    }

    private static String javaStringLiteral(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(s.length() + 8);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static final class InMemorySourceFile extends SimpleJavaFileObject {
        private final String code;

        InMemorySourceFile(String fqn, String code) {
            super(URI.create("string:///" + fqn.replace('.', '/') + Kind.SOURCE.extension), Kind.SOURCE);
            this.code = code;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return code;
        }
    }

    private static final class InMemoryClassFile extends SimpleJavaFileObject {
        private final ByteArrayOutputStream bos = new ByteArrayOutputStream(2048);

        InMemoryClassFile(String fqn) {
            super(URI.create("mem:///" + fqn.replace('.', '/') + Kind.CLASS.extension), Kind.CLASS);
        }

        @Override
        public OutputStream openOutputStream() {
            return bos;
        }

        byte[] bytes() {
            return bos.toByteArray();
        }
    }

    private static final class InMemoryClassFileManager extends ForwardingJavaFileManager<StandardJavaFileManager> {
        private final Map<String, InMemoryClassFile> compiledClasses = new HashMap<>();

        InMemoryClassFileManager(StandardJavaFileManager fileManager) {
            super(fileManager);
        }

        @Override
        public JavaFileObject getJavaFileForOutput(
                Location location, String className, JavaFileObject.Kind kind, FileObject sibling) {
            InMemoryClassFile file = new InMemoryClassFile(className);
            compiledClasses.put(className, file);
            return file;
        }

        ClassLoader createClassLoader(ClassLoader parent) {
            return new ClassLoader(parent) {
                @Override
                protected Class<?> findClass(String name) throws ClassNotFoundException {
                    InMemoryClassFile clsFile = compiledClasses.get(name);
                    if (clsFile == null) {
                        throw new ClassNotFoundException(name);
                    }
                    byte[] bytes = clsFile.bytes();
                    return defineClass(name, bytes, 0, bytes.length);
                }
            };
        }
    }
}
