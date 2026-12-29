package com.gtnhrts.production.recipe;

import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

/** 只解析机器物品，不创建工作站。多方块的供电等级由结构决定。 */
public final class MissingMachineCraft {
    private MissingMachineCraft() {}

    public record Model(String map, ItemKey item, int tier, boolean steam, boolean controller, boolean circuit,
                        int inputs, int outputs) {
        public Model(String map, ItemKey item, int tier, boolean steam, boolean controller, boolean circuit) {
            this(map, item, tier, steam, controller, circuit, Integer.MAX_VALUE, Integer.MAX_VALUE);
        }

        boolean supports(RecipeStep step, StageMetrics.MachineSlots slots) {
            if (item == null || !step.machineId.equals(map) || !circuit && step.requiredCircuit >= 0) return false;
            if (steam && (step.minTier > 1 || step.requiresCleanroom)) return false;
            if (controller) return true;
            return tier >= step.minTier && slots.fluidIn() <= 1 && slots.fluidOut() <= 1
                    && slots.itemIn() <= inputs && (slots.fluidPrimary() || step.primaryOutputSlotIndex < outputs);
        }
    }

    public static ItemKey resolve(RecipeStep step, List<Model> models, Predicate<ItemKey> craftable) {
        if (step == null) return null;
        ItemKey fixed = switch (step.kind) {
            case CRAFTING_3X3 -> ItemKey.of("minecraft:crafting_table");
            case SMELTING -> ItemKey.of("minecraft:furnace");
            case CAULDRON_WASH -> ItemKey.of("minecraft:cauldron");
            case NASA_T1_WORKBENCH -> ItemKey.of("GalacticraftCore:tile.rocketWorkbench");
            case ENDER_IO -> step.enderIo() == null ? null : ItemKey.of(step.enderIo().machine().block);
            case GT_MACHINE -> "railcraft:coke_oven".equals(step.machineId)
                    ? ItemKey.of("Railcraft:machine.alpha", 7) : null;
            default -> null;
        };
        if (fixed != null) return craftable.test(fixed) ? fixed : null;
        if (step.kind != RecipeStep.Kind.GT_MACHINE || step.machineId == null) return null;
        var slots = StageMetrics.machineSlots(step);
        return models.stream().filter(m -> m.supports(step, slots))
                .sorted(Comparator.comparing(Model::controller).thenComparingInt(Model::tier)
                        .thenComparing(Model::steam).thenComparingInt(m -> m.item.meta))
                .map(Model::item).filter(craftable).findFirst().orElse(null);
    }

    public static ProductionQueue.QueueEntry draft(ItemKey machine) {
        return machine == null ? null : new ProductionQueue.QueueEntry(machine, null, 1);
    }
}
