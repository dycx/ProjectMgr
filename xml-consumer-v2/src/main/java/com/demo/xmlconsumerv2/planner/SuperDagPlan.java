package com.demo.xmlconsumerv2.planner;

import java.util.Collections;
import java.util.List;

/**
 * Compiled Cross-Consumer Merged Super-DAG execution plan.
 *
 * <p>Combines N non-EXPAND consumers sharing a {@code baseCategory} into a single deduplicated
 * Join DAG + shared CSE value buffer, while keeping any {@code EXPAND} consumers as standalone
 * streaming operator pipelines.</p>
 */
public final class SuperDagPlan {

    public record SharedValueCompute(
            int sharedIndex,
            String signature,
            SlotValueExtractor extractor,
            boolean[] requiredByConsumers
    ) {}

    public record RemappedConsumerBinding(
            CompiledCsvPlan originalPlan,
            CompiledColumn[] remappedColumns,
            RowProjector projector
    ) {}

    public record SuperDagGroup(
            String baseCategory,
            int superSlotCount,
            JoinStep[] superJoinSteps,
            boolean[][] stepRequiredByConsumers,
            SharedValueCompute[] sharedComputes,
            ThreadLocal<Object[]> sharedBufferThreadLocal,
            List<RemappedConsumerBinding> consumers,
            boolean anyConsumerHasBaseFilter,
            int originalJoinStepCount,
            int deduplicatedColumnComputeCount
    ) {
        public SuperDagGroup {
            consumers = Collections.unmodifiableList(consumers);
        }
    }

    private final List<SuperDagGroup> mergedGroups;
    private final List<CompiledCsvPlan> standalonePlans;

    public SuperDagPlan(List<SuperDagGroup> mergedGroups, List<CompiledCsvPlan> standalonePlans) {
        this.mergedGroups = Collections.unmodifiableList(mergedGroups);
        this.standalonePlans = Collections.unmodifiableList(standalonePlans);
    }

    public List<SuperDagGroup> mergedGroups() {
        return mergedGroups;
    }

    public List<CompiledCsvPlan> standalonePlans() {
        return standalonePlans;
    }

    public int totalOriginalJoinSteps() {
        int sum = mergedGroups.stream().mapToInt(SuperDagGroup::originalJoinStepCount).sum();
        for (CompiledCsvPlan p : standalonePlans) {
            sum += p.joinSteps().length;
        }
        return sum;
    }

    public int totalCompiledJoinSteps() {
        int sum = mergedGroups.stream().mapToInt(g -> g.superJoinSteps().length).sum();
        for (CompiledCsvPlan p : standalonePlans) {
            sum += p.joinSteps().length;
        }
        return sum;
    }

    public int totalHoistedColumnComputes() {
        return mergedGroups.stream().mapToInt(g -> g.sharedComputes().length).sum();
    }

    public int totalEliminatedDuplicateColumnComputes() {
        return mergedGroups.stream().mapToInt(SuperDagGroup::deduplicatedColumnComputeCount).sum();
    }
}
