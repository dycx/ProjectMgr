package com.demo.xmlconsumer.planner;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Immutable, pre-compiled execution plan for a single CSV consumer.
 *
 * <p>Built ONCE at startup or config reload; safely shared across threads and executions.</p>
 */
public final class CompiledCsvPlan {
    private final String consumerId;
    private final String baseCategory;
    private final String baseAlias;
    private final Predicate<Map<String, Object>> baseFilter;
    private final String fileName;
    private final boolean writeHeader;
    private final int slotCount;
    private final Map<String, Integer> aliasToSlot;
    private final List<String> activeAliases;
    private final JoinStep[] joinSteps;
    private final boolean hasExpand;
    private final CompiledColumn[] columns;
    private final String[] headers;

    public CompiledCsvPlan(
            String consumerId,
            String baseCategory,
            String baseAlias,
            Predicate<Map<String, Object>> baseFilter,
            String fileName,
            boolean writeHeader,
            int slotCount,
            Map<String, Integer> aliasToSlot,
            List<String> activeAliases,
            JoinStep[] joinSteps,
            boolean hasExpand,
            CompiledColumn[] columns,
            String[] headers) {
        this.consumerId = consumerId;
        this.baseCategory = baseCategory;
        this.baseAlias = baseAlias;
        this.baseFilter = baseFilter;
        this.fileName = fileName;
        this.writeHeader = writeHeader;
        this.slotCount = slotCount;
        this.aliasToSlot = Collections.unmodifiableMap(aliasToSlot);
        this.activeAliases = Collections.unmodifiableList(activeAliases);
        this.joinSteps = joinSteps;
        this.hasExpand = hasExpand;
        this.columns = columns;
        this.headers = headers;
    }

    public String consumerId() { return consumerId; }
    public String baseCategory() { return baseCategory; }
    public String baseAlias() { return baseAlias; }
    public Predicate<Map<String, Object>> baseFilter() { return baseFilter; }
    public String fileName() { return fileName; }
    public boolean writeHeader() { return writeHeader; }
    public int slotCount() { return slotCount; }
    public Map<String, Integer> aliasToSlot() { return aliasToSlot; }
    public List<String> activeAliases() { return activeAliases; }
    public JoinStep[] joinSteps() { return joinSteps; }
    public boolean hasExpand() { return hasExpand; }
    public CompiledColumn[] columns() { return columns; }
    public String[] headers() { return headers; }
    public int columnCount() { return columns.length; }
}
