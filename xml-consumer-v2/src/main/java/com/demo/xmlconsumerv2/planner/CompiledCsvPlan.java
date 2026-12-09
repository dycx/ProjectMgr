package com.demo.xmlconsumerv2.planner;

import com.demo.xmlconsumerv2.config.ConfigModels.ConsumerSpec;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Immutable, pre-compiled execution plan for a single CSV consumer.
 */
public final class CompiledCsvPlan {
    private final ConsumerSpec spec;
    private final String consumerId;
    private final String baseCategory;
    private final String baseAlias;
    private final Predicate<Map<String, Object>> baseFilter;
    private final String fileName;
    private final boolean writeHeader;
    private final int slotCount;
    private final Map<String, Integer> aliasToSlot;
    private final Map<String, SlotKind> slotKinds;
    private final Map<String, String> slotCategories;
    private final List<String> activeAliases;
    private final JoinStep[] joinSteps;
    private final boolean hasExpand;
    private final CompiledColumn[] columns;
    private final String[] headers;
    private final RowProjector projector;

    public CompiledCsvPlan(
            ConsumerSpec spec,
            String baseCategory,
            String baseAlias,
            Predicate<Map<String, Object>> baseFilter,
            int slotCount,
            Map<String, Integer> aliasToSlot,
            Map<String, SlotKind> slotKinds,
            Map<String, String> slotCategories,
            List<String> activeAliases,
            JoinStep[] joinSteps,
            boolean hasExpand,
            CompiledColumn[] columns,
            String[] headers,
            RowProjector projector) {
        this.spec = spec;
        this.consumerId = spec.consumerId();
        this.baseCategory = baseCategory;
        this.baseAlias = baseAlias;
        this.baseFilter = baseFilter;
        this.fileName = spec.fileName();
        this.writeHeader = spec.writeHeader();
        this.slotCount = slotCount;
        this.aliasToSlot = Collections.unmodifiableMap(aliasToSlot);
        this.slotKinds = Collections.unmodifiableMap(slotKinds);
        this.slotCategories = Collections.unmodifiableMap(slotCategories);
        this.activeAliases = Collections.unmodifiableList(activeAliases);
        this.joinSteps = joinSteps;
        this.hasExpand = hasExpand;
        this.columns = columns;
        this.headers = headers;
        this.projector = projector == null ? RowProjector.INTERPRETED : projector;
    }

    public ConsumerSpec spec() { return spec; }
    public String consumerId() { return consumerId; }
    public String baseCategory() { return baseCategory; }
    public String baseAlias() { return baseAlias; }
    public Predicate<Map<String, Object>> baseFilter() { return baseFilter; }
    public String fileName() { return fileName; }
    public boolean writeHeader() { return writeHeader; }
    public int slotCount() { return slotCount; }
    public Map<String, Integer> aliasToSlot() { return aliasToSlot; }
    public Map<String, SlotKind> slotKinds() { return slotKinds; }
    public Map<String, String> slotCategories() { return slotCategories; }
    public List<String> activeAliases() { return activeAliases; }
    public JoinStep[] joinSteps() { return joinSteps; }
    public boolean hasExpand() { return hasExpand; }
    public CompiledColumn[] columns() { return columns; }
    public String[] headers() { return headers; }
    public int columnCount() { return columns.length; }
    public RowProjector projector() { return projector; }

    public CompiledCsvPlan withProjector(RowProjector compiledProjector) {
        return new CompiledCsvPlan(
                spec, baseCategory, baseAlias, baseFilter, slotCount, aliasToSlot,
                slotKinds, slotCategories, activeAliases, joinSteps, hasExpand,
                columns, headers, compiledProjector);
    }
}
