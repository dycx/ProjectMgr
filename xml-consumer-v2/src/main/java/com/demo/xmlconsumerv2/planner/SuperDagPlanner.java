package com.demo.xmlconsumerv2.planner;

import com.demo.xmlconsumerv2.planner.SlotValueExtractor.SharedCseSlotExtractor;
import com.demo.xmlconsumerv2.planner.SuperDagPlan.RemappedConsumerBinding;
import com.demo.xmlconsumerv2.planner.SuperDagPlan.SharedValueCompute;
import com.demo.xmlconsumerv2.planner.SuperDagPlan.SuperDagGroup;
import com.demo.xmlconsumerv2.schema.SourceSchemaCatalog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Merges N {@link CompiledCsvPlan}s sharing the same driving {@code baseCategory} into a single
 * global {@link SuperDagPlan} using two-level Common Subexpression Elimination (CSE):
 *
 * <ol>
 *   <li><strong>Stage-1 Relation &amp; L4 Provider CSE</strong>: Identical lookup hops, sublist
 *       derivations, and L4 {@code DerivedSlotProvider}s across 50 consumers collapse into one
 *       shared super-slot, executing ONCE per driving row instead of 50 times.</li>
 *   <li><strong>Stage-2 List-Aggregation &amp; AST Expression CSE</strong>: Identical expensive
 *       {@code fromList} aggregations and L2 expressions referenced across multiple columns or
 *       consumers are hoisted into a shared per-row buffer.</li>
 * </ol>
 */
public final class SuperDagPlanner {

    private final SourceSchemaCatalog schemaCatalog;
    private final boolean enableBytecodeCodegen;

    public SuperDagPlanner() {
        this(SourceSchemaCatalog.permissive(), true);
    }

    public SuperDagPlanner(SourceSchemaCatalog schemaCatalog, boolean enableBytecodeCodegen) {
        this.schemaCatalog = schemaCatalog == null ? SourceSchemaCatalog.permissive() : schemaCatalog;
        this.enableBytecodeCodegen = enableBytecodeCodegen;
    }

    public SuperDagPlan buildSuperPlan(List<CompiledCsvPlan> plans) {
        Map<String, List<CompiledCsvPlan>> byBaseCategory = new LinkedHashMap<>();
        List<CompiledCsvPlan> standalone = new ArrayList<>();

        for (CompiledCsvPlan plan : plans) {
            if (plan.hasExpand()) {
                standalone.add(plan);
            } else {
                byBaseCategory.computeIfAbsent(plan.baseCategory(), k -> new ArrayList<>()).add(plan);
            }
        }

        List<SuperDagGroup> groups = new ArrayList<>();
        List<CompiledColumn[]> allGroupLayouts = new ArrayList<>();
        List<int[]> groupLayoutRanges = new ArrayList<>();

        record PendingGroup(
                String baseCategory,
                int superSlotCount,
                JoinStep[] superSteps,
                boolean[][] stepRequired,
                SharedValueCompute[] sharedComputes,
                ThreadLocal<Object[]> sharedBufRef,
                List<CompiledCsvPlan> plans,
                List<CompiledColumn[]> finalColumns,
                boolean anyBaseFilter,
                int origStepCount,
                int eliminatedColComputes
        ) {}

        List<PendingGroup> pendingGroups = new ArrayList<>();

        for (Map.Entry<String, List<CompiledCsvPlan>> entry : byBaseCategory.entrySet()) {
            List<CompiledCsvPlan> groupPlans = entry.getValue();
            if (groupPlans.size() == 1) {
                standalone.add(groupPlans.get(0));
                continue;
            }
            String baseCategory = entry.getKey();
            int consumerCount = groupPlans.size();

            // 1. Merge JoinSteps via structural CSE signature
            // Super-slot 0 is always the driving base row
            List<JoinStep> superSteps = new ArrayList<>();
            List<boolean[]> stepConsumers = new ArrayList<>();
            Map<String, Integer> sigToSuperSlot = new LinkedHashMap<>();
            Map<String, Integer> superAliasMap = new LinkedHashMap<>();
            superAliasMap.put("__base__", 0);

            int origStepCount = 0;
            boolean anyFilter = false;
            List<int[]> localToSuperPerConsumer = new ArrayList<>(consumerCount);

            for (int cIdx = 0; cIdx < consumerCount; cIdx++) {
                CompiledCsvPlan plan = groupPlans.get(cIdx);
                if (plan.baseFilter() != null) {
                    anyFilter = true;
                }
                JoinStep[] localSteps = plan.joinSteps();
                origStepCount += localSteps.length;

                int[] localToSuper = new int[plan.slotCount()];
                localToSuper[0] = 0;

                for (JoinStep localStep : localSteps) {
                    int candidateSlot = superSteps.size() + 1;
                    JoinStep Probe = localStep.remapToSuperDag(candidateSlot, localToSuper, superAliasMap);
                    String sig = Probe.cseSignature();
                    Integer existingSuperSlot = sigToSuperSlot.get(sig);
                    if (existingSuperSlot != null) {
                        localToSuper[localStep.targetSlot()] = existingSuperSlot;
                        stepConsumers.get(existingSuperSlot - 1)[cIdx] = true;
                    } else {
                        int assignedSlot = superSteps.size() + 1;
                        sigToSuperSlot.put(sig, assignedSlot);
                        superSteps.add(Probe);
                        boolean[] req = new boolean[consumerCount];
                        req[cIdx] = true;
                        stepConsumers.add(req);
                        localToSuper[localStep.targetSlot()] = assignedSlot;
                    }
                }
                localToSuperPerConsumer.add(localToSuper);
            }

            // Propagate transitive step requirements so upstream shared steps also carry downstream consumer flags
            for (int s = superSteps.size() - 1; s >= 0; s--) {
                JoinStep step = superSteps.get(s);
                boolean[] myConsumers = stepConsumers.get(s);
                if (step instanceof JoinStep.CategoryLookupStep cls && cls.sourceSlot() > 0) {
                    orInto(stepConsumers.get(cls.sourceSlot() - 1), myConsumers);
                } else if (step instanceof JoinStep.SubListDerivationStep sds && sds.sourceSlot() > 0) {
                    orInto(stepConsumers.get(sds.sourceSlot() - 1), myConsumers);
                }
            }

            // 2. Remap all columns onto super-slots and count repeated CSE-eligible extractors
            List<CompiledColumn[]> remappedColsPerConsumer = new ArrayList<>(consumerCount);
            Map<String, Integer> colCseFreq = new LinkedHashMap<>();
            Map<String, SlotValueExtractor> colCseRepresentative = new LinkedHashMap<>();

            for (int cIdx = 0; cIdx < consumerCount; cIdx++) {
                CompiledCsvPlan plan = groupPlans.get(cIdx);
                int[] localToSuper = localToSuperPerConsumer.get(cIdx);
                CompiledColumn[] origCols = plan.columns();
                CompiledColumn[] remapped = new CompiledColumn[origCols.length];
                for (int col = 0; col < origCols.length; col++) {
                    CompiledColumn rc = origCols[col].remapToSuperDag(
                            localToSuper, plan.aliasToSlot(), schemaCatalog);
                    remapped[col] = rc;
                    String sig = rc.extractor().cseSignature();
                    if (sig != null) {
                        colCseFreq.merge(sig, 1, Integer::sum);
                        colCseRepresentative.putIfAbsent(sig, rc.extractor());
                    }
                }
                remappedColsPerConsumer.add(remapped);
            }

            // 3. Hoist extractors with frequency >= 2 into SharedValueCompute slots
            ThreadLocal<Object[]> sharedBufRef = new ThreadLocal<>();
            Map<String, Integer> hoistedSigToIdx = new LinkedHashMap<>();
            List<SharedValueCompute> sharedComputes = new ArrayList<>();
            int eliminatedColComputes = 0;

            for (Map.Entry<String, Integer> e : colCseFreq.entrySet()) {
                if (e.getValue() >= 2) {
                    int idx = sharedComputes.size();
                    hoistedSigToIdx.put(e.getKey(), idx);
                    sharedComputes.add(new SharedValueCompute(
                            idx, e.getKey(), colCseRepresentative.get(e.getKey()), new boolean[consumerCount]));
                    eliminatedColComputes += (e.getValue() - 1);
                }
            }

            if (!sharedComputes.isEmpty()) {
                for (int cIdx = 0; cIdx < consumerCount; cIdx++) {
                    CompiledColumn[] cols = remappedColsPerConsumer.get(cIdx);
                    for (int col = 0; col < cols.length; col++) {
                        String sig = cols[col].extractor().cseSignature();
                        Integer sharedIdx = sig == null ? null : hoistedSigToIdx.get(sig);
                        if (sharedIdx != null) {
                            sharedComputes.get(sharedIdx).requiredByConsumers()[cIdx] = true;
                            cols[col] = cols[col].withExtractor(new SharedCseSlotExtractor(sharedIdx, sharedBufRef));
                        }
                    }
                }
            }

            int rangeStart = allGroupLayouts.size();
            allGroupLayouts.addAll(remappedColsPerConsumer);
            int rangeEnd = allGroupLayouts.size();
            groupLayoutRanges.add(new int[]{rangeStart, rangeEnd});

            pendingGroups.add(new PendingGroup(
                    baseCategory,
                    superSteps.size() + 1,
                    superSteps.toArray(new JoinStep[0]),
                    stepConsumers.toArray(new boolean[0][]),
                    sharedComputes.toArray(new SharedValueCompute[0]),
                    sharedBufRef,
                    groupPlans,
                    remappedColsPerConsumer,
                    anyFilter,
                    origStepCount,
                    eliminatedColComputes
            ));
        }

        // 4. Single batched bytecode compilation pass for ALL Super-DAG consumers
        List<RowProjector> compiledProjectors = enableBytecodeCodegen && !allGroupLayouts.isEmpty()
                ? BytecodeProjectorCompiler.compileBatch(allGroupLayouts)
                : List.of();

        for (int g = 0; g < pendingGroups.size(); g++) {
            PendingGroup pg = pendingGroups.get(g);
            int[] range = groupLayoutRanges.get(g);
            List<RemappedConsumerBinding> bindings = new ArrayList<>(pg.plans().size());
            for (int i = 0; i < pg.plans().size(); i++) {
                RowProjector proj = compiledProjectors.isEmpty()
                        ? RowProjector.INTERPRETED
                        : compiledProjectors.get(range[0] + i);
                bindings.add(new RemappedConsumerBinding(pg.plans().get(i), pg.finalColumns().get(i), proj));
            }
            groups.add(new SuperDagGroup(
                    pg.baseCategory(),
                    pg.superSlotCount(),
                    pg.superSteps(),
                    pg.stepRequired(),
                    pg.sharedComputes(),
                    pg.sharedBufRef(),
                    bindings,
                    pg.anyBaseFilter(),
                    pg.origStepCount(),
                    pg.eliminatedColComputes()
            ));
        }

        return new SuperDagPlan(groups, standalone);
    }

    private static void orInto(boolean[] target, boolean[] source) {
        for (int i = 0; i < target.length; i++) {
            if (source[i]) {
                target[i] = true;
            }
        }
    }
}
