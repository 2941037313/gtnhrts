package com.gtnhrts.recipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Unified immutable recipe descriptor covering GT5u machines, Vanilla furnaces, and 2x2/3x3 crafting recipes.
 */
public final class RecipeStep {
    public enum Kind {
        GT_MACHINE,
        SMELTING,
        CRAFTING_2X2,
        CRAFTING_3X3,
        TIC_STENCIL,
        TIC_PART_BUILDER,
        TIC_TOOL_ASSEMBLY,
        TIC_SMELTERY_MELT,
        TIC_SMELTERY_ALLOY,
        TIC_CASTING_TABLE,
        TIC_CASTING_BASIN,
        CAULDRON_WASH,
        WATER_FILL,
        CHISEL,
        BLACKBOX_LINE,
        PASSIVE_LINE
    }

    public static final class ItemAmount {
        public final ItemKey item;
        public final int count;

        public ItemAmount(ItemKey item, int count) {
            this.item = Objects.requireNonNull(item, "item");
            this.count = count;
        }
    }

    public final String recipeId;
    public final Kind kind;
    /** Target machine ID: "gt.recipe.*", "vanilla:furnace", or "vanilla:crafting_table". */
    public final String machineId;
    public final int minTier;
    public final int requiredCircuit;
    /** Minimum EBF coil heat in Kelvin (0 if not applicable). */
    public final int requiredHeat;
    /** Whether this recipe requires a Cleanroom (GTNH circuit/wafer recipes). */
    public final boolean requiresCleanroom;
    /** Whether GT5u flagged this recipe as a recycling/disassembly recipe. */
    public final boolean isRecycle;
    /** Primary output probability in basis points (10000 = 100%, 8000 = 80%, etc.). */
    public final int outputChance;
    /** Actual number of distinct fluid output tanks required on the machine (-1 = infer from primary+extra fluid outputs). */
    public final int actualFluidOutputSlots;
    /** Bug #97b: 0-based item output slot index in GT5u mOutputs (e.g. 1+ requires HV Macerator / multi-slot machine!). */
    public final int primaryOutputSlotIndex;
    public final int durationTicks;
    public final List<IngredientSpec> inputs;
    /** Optional 9-slot crafting matrix layout (length 9, null for empty slots) for shaped/shapeless grid crafting. */
    public final List<IngredientSpec> craftingGrid;
    public final boolean shaped;
    public final ItemKey primaryOutput;
    public final int primaryOutputCount;
    public final List<ItemAmount> extraOutputs;
    /** Optional durability/tier quality score for craftable tools (e.g. GT metatools / Railcraft crowbars, Bug #9). */
    public final int toolQualityScore;

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs) {
        this(recipeId, kind, machineId, minTier, requiredCircuit, 0, false, false, 10000, -1,
                durationTicks, inputs, craftingGrid, shaped, primaryOutput, primaryOutputCount, extraOutputs);
    }

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int requiredHeat, boolean requiresCleanroom, boolean isRecycle,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs) {
        this(recipeId, kind, machineId, minTier, requiredCircuit, requiredHeat, requiresCleanroom, isRecycle, 10000, -1,
                durationTicks, inputs, craftingGrid, shaped, primaryOutput, primaryOutputCount, extraOutputs);
    }

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int requiredHeat, boolean requiresCleanroom, boolean isRecycle, int outputChance,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs) {
        this(recipeId, kind, machineId, minTier, requiredCircuit, requiredHeat, requiresCleanroom, isRecycle, outputChance, -1,
                durationTicks, inputs, craftingGrid, shaped, primaryOutput, primaryOutputCount, extraOutputs);
    }

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int requiredHeat, boolean requiresCleanroom, boolean isRecycle, int outputChance,
                      int actualFluidOutputSlots,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs) {
        this(recipeId, kind, machineId, minTier, requiredCircuit, requiredHeat, requiresCleanroom, isRecycle,
                outputChance, actualFluidOutputSlots, 0, durationTicks, inputs, craftingGrid,
                shaped, primaryOutput, primaryOutputCount, extraOutputs);
    }

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int requiredHeat, boolean requiresCleanroom, boolean isRecycle, int outputChance,
                      int actualFluidOutputSlots, int primaryOutputSlotIndex,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs) {
        this(recipeId, kind, machineId, minTier, requiredCircuit, requiredHeat, requiresCleanroom, isRecycle,
                outputChance, actualFluidOutputSlots, primaryOutputSlotIndex, durationTicks, inputs, craftingGrid,
                shaped, primaryOutput, primaryOutputCount, extraOutputs, 0);
    }

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int requiredHeat, boolean requiresCleanroom, boolean isRecycle, int outputChance,
                      int actualFluidOutputSlots, int primaryOutputSlotIndex,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs,
                      int toolQualityScore) {
        this.recipeId = Objects.requireNonNull(recipeId, "recipeId");
        this.kind = Objects.requireNonNull(kind, "kind");
        this.machineId = machineId == null ? "" : machineId;
        this.minTier = Math.max(0, minTier);
        this.requiredCircuit = requiredCircuit;
        this.requiredHeat = Math.max(0, requiredHeat);
        this.requiresCleanroom = requiresCleanroom;
        this.isRecycle = isRecycle;
        this.outputChance = Math.max(1, Math.min(10000, outputChance));
        this.actualFluidOutputSlots = actualFluidOutputSlots;
        this.primaryOutputSlotIndex = Math.max(0, primaryOutputSlotIndex);
        this.durationTicks = Math.max(1, durationTicks);
        this.inputs = inputs == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(inputs));
        this.craftingGrid = craftingGrid == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(craftingGrid));
        this.shaped = shaped;
        this.primaryOutput = Objects.requireNonNull(primaryOutput, "primaryOutput");
        this.primaryOutputCount = Math.max(1, primaryOutputCount);
        this.extraOutputs = extraOutputs == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(extraOutputs));
        this.toolQualityScore = Math.max(0, toolQualityScore);
    }

    public boolean isMachineRecipe() {
        return kind == Kind.GT_MACHINE || kind == Kind.SMELTING;
    }

    public boolean isCraftingRecipe() {
        return kind == Kind.CRAFTING_2X2 || kind == Kind.CRAFTING_3X3;
    }

    public boolean isTinkersRecipe() {
        return kind == Kind.TIC_STENCIL || kind == Kind.TIC_PART_BUILDER || kind == Kind.TIC_TOOL_ASSEMBLY;
    }

    public boolean isTinkersSmelteryRecipe() {
        return kind == Kind.TIC_SMELTERY_MELT || kind == Kind.TIC_SMELTERY_ALLOY
                || kind == Kind.TIC_CASTING_TABLE || kind == Kind.TIC_CASTING_BASIN;
    }

    public boolean isProductionLineRecipe() {
        return kind == Kind.BLACKBOX_LINE || kind == Kind.PASSIVE_LINE;
    }

    public boolean hasFluidInputs() {
        for (IngredientSpec in : inputs) {
            if (!in.isProgrammedCircuit && !in.alternatives.isEmpty() && in.alternatives.get(0).isFluid()) {
                return true;
            }
        }
        return false;
    }

    public boolean producesFluid() {
        if (primaryOutput.isFluid()) return true;
        for (ItemAmount ex : extraOutputs) {
            if (ex.item.isFluid()) return true;
        }
        return false;
    }

    /**
     * Normalized consumed input cost per single produced primary output (lower = more material-efficient).
     * Fluid quantities (in mB) are scaled by 1/144 (~1 ingot equivalent) so fluid recipes compare fairly against solid recipes.
     */
    public double consumedInputsPerOutput() {
        double consumed = 0.0;
        for (IngredientSpec in : inputs) {
            if (!in.nonConsumed && !in.isProgrammedCircuit) {
                ItemKey rep = !in.alternatives.isEmpty() ? in.alternatives.get(0) : null;
                boolean isFl = rep != null && (rep.isFluid() || rep.isSmelteryFluid());
                if (isFl && rep.isFluid() && "water".equalsIgnoreCase(rep.getFluidName())) {
                    // Bug #106: Free infinite Water must not be priced like 7 ingots/bucket (otherwise 1000mB Water
                    // loses to 200mB Distilled Water that requires 320 slow Distillery batches!).
                    consumed += in.count / 10000.0;
                } else {
                    consumed += isFl ? (in.count / 144.0) : in.count;
                }
            }
        }
        double outNorm = (primaryOutput.isFluid() || primaryOutput.isSmelteryFluid())
                ? (primaryOutputCount / 144.0) : primaryOutputCount;
        return consumed / Math.max(0.01, outNorm);
    }

    public static int euToTier(int euPerTick) {
        if (euPerTick <= 8) return 0;   // ULV
        if (euPerTick <= 32) return 1;  // LV / Steam
        if (euPerTick <= 128) return 2; // MV
        if (euPerTick <= 512) return 3; // HV
        if (euPerTick <= 2048) return 4; // EV
        if (euPerTick <= 8192) return 5; // IV
        if (euPerTick <= 32768) return 6; // LuV
        if (euPerTick <= 131072) return 7; // ZPM
        return 8; // UV+
    }

    @Override
    public String toString() {
        return kind + "(" + machineId + ") -> " + primaryOutputCount + "x " + primaryOutput.displayName;
    }
}
