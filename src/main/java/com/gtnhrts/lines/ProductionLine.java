package com.gtnhrts.lines;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.RecipeStep;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Unified pure-client Production Line definition supporting three explicit-port modes with
 * strict Region Lock (zero fragile auto-guessing of adjacent hoppers/pipes):
 * <ol>
 *   <li>{@link Mode#SINGLE_MACHINE_PROXY}: Binds one GT/vanilla machine + explicit input/output proxy ports (1..N, or AE2).
 *       Automatically inherits all native recipes of that machine and runs a client-side {@link VirtualMachineShadow}.</li>
 *   <li>{@link Mode#BLACK_BOX}: Protects a 3D multi-machine region (100% locked internally), exposes explicit
 *       input/output ports (generic or filtered, including AE2), and maps outer-boundary multi-in -> multi-out recipes
 *       with zero manual timers via 4-tier adaptive harvesting.</li>
 *   <li>{@link Mode#PASSIVE}: Protects a 3D passive production line (100% locked internally), exposes read-only
 *       output ports (or AE2) and produced items/fluids so the planner harvests/waits instead of rebuilding upstream chains.</li>
 * </ol>
 */
public final class ProductionLine {
    public enum Mode {
        SINGLE_MACHINE_PROXY,
        BLACK_BOX,
        PASSIVE
    }

    public enum PortRole {
        INPUT_PORT,
        OUTPUT_PORT
    }

    /** Explicit whitelisted I/O port bound to a {@link ProductionLine}. */
    public static final class PortBinding {
        public final BlockPos3 pos;
        public final PortRole role;
        /** Empty set = generic/wildcard port (accepts any item/fluid); non-empty = filtered to canonical keys. */
        public final Set<String> filterKeys;
        public final String label;

        public PortBinding(BlockPos3 pos, PortRole role, Set<String> filterKeys, String label) {
            this.pos = Objects.requireNonNull(pos, "pos");
            this.role = Objects.requireNonNull(role, "role");
            this.filterKeys = (filterKeys == null || filterKeys.isEmpty())
                    ? Collections.emptySet()
                    : Collections.unmodifiableSet(new LinkedHashSet<>(filterKeys));
            this.label = (label == null || label.trim().isEmpty())
                    ? (isAe2() ? "AE2" : pos.toString())
                    : label.trim();
        }

        public static PortBinding generic(BlockPos3 pos, PortRole role) {
            return new PortBinding(pos, role, Collections.emptySet(), "");
        }

        public static PortBinding filtered(BlockPos3 pos, PortRole role, Set<String> canonicalKeys, String label) {
            return new PortBinding(pos, role, canonicalKeys, label);
        }

        public static PortBinding ae2Output() {
            return new PortBinding(WorldStation.AE2_WIRELESS_POS, PortRole.OUTPUT_PORT, Collections.emptySet(), "AE2");
        }

        public boolean isAe2() {
            return WorldStation.AE2_WIRELESS_POS.equals(pos);
        }

        public boolean isGeneric() {
            return filterKeys.isEmpty();
        }

        public boolean accepts(ItemKey key) {
            if (key == null) return false;
            if (filterKeys.isEmpty()) return true;
            if (filterKeys.contains(key.canonicalKey())) return true;
            // Also allow registry-only match for wildcard meta filters (e.g. "minecraft:log:*")
            String wild = key.registryId + ":*";
            return filterKeys.contains(wild);
        }

        @Override
        public String toString() {
            return role + "@" + (isAe2() ? "AE2" : pos) + (filterKeys.isEmpty() ? "[ANY]" : filterKeys);
        }
    }

    /** Multi-input -> multi-output outer-boundary recipe for a {@link Mode#BLACK_BOX} production line (zero manual timer!). */
    public static final class LineRecipe {
        public final String recipeId;
        public final List<RecipeStep.ItemAmount> inputs;
        public final List<RecipeStep.ItemAmount> outputs;

        public LineRecipe(String recipeId, List<RecipeStep.ItemAmount> inputs, List<RecipeStep.ItemAmount> outputs) {
            this.recipeId = (recipeId == null || recipeId.trim().isEmpty()) ? "r0" : recipeId.trim();
            this.inputs = inputs == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(inputs));
            this.outputs = outputs == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(outputs));
        }

        public RecipeStep.ItemAmount getPrimaryOutput() {
            return outputs.isEmpty() ? null : outputs.get(0);
        }
    }

    public final String id;
    public final String name;
    public final Mode mode;
    /** Optional 3D locked region (for BLACK_BOX/PASSIVE locks all internal machines/pipes/chests; for PROXY locks machinePos). */
    public final PassiveBlacklistStore.Region region;
    /** Target machine coordinates (non-null strictly for {@link Mode#SINGLE_MACHINE_PROXY}). */
    public final BlockPos3 machinePos;
    public final List<PortBinding> inputPorts;
    public final List<PortBinding> outputPorts;
    public final List<LineRecipe> blackBoxRecipes;
    public final List<ItemKey> passiveOutputs;
    public final boolean enabled;

    public ProductionLine(String id,
                          String name,
                          Mode mode,
                          PassiveBlacklistStore.Region region,
                          BlockPos3 machinePos,
                          List<PortBinding> inputPorts,
                          List<PortBinding> outputPorts,
                          List<LineRecipe> blackBoxRecipes,
                          List<ItemKey> passiveOutputs,
                          boolean enabled) {
        this.id = Objects.requireNonNull(id, "id").trim();
        this.name = (name == null || name.trim().isEmpty()) ? this.id : name.trim();
        this.mode = Objects.requireNonNull(mode, "mode");
        this.region = region;
        this.machinePos = machinePos;
        this.inputPorts = inputPorts == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(inputPorts));
        this.outputPorts = outputPorts == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(outputPorts));
        this.blackBoxRecipes = blackBoxRecipes == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(blackBoxRecipes));
        this.passiveOutputs = passiveOutputs == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(passiveOutputs));
        this.enabled = enabled;
    }

    /** Factory for Mode 1: Single-Machine Explicit I/O Proxy (inherits machine's native recipes + VirtualMachineShadow). */
    public static ProductionLine singleMachineProxy(String id, String name, BlockPos3 machinePos,
                                                    List<PortBinding> inputPorts, List<PortBinding> outputPorts,
                                                    PassiveBlacklistStore.Region optionalRegion) {
        Objects.requireNonNull(machinePos, "machinePos");
        return new ProductionLine(id, name, Mode.SINGLE_MACHINE_PROXY, optionalRegion, machinePos,
                inputPorts, outputPorts, Collections.emptyList(), Collections.emptyList(), true);
    }

    /** Factory for Mode 2: Black-Box Multi-Port Production Line (3D region locked, multi-in -> multi-out, zero manual timer). */
    public static ProductionLine blackBox(String id, String name, PassiveBlacklistStore.Region region,
                                          List<PortBinding> inputPorts, List<PortBinding> outputPorts,
                                          List<LineRecipe> recipes) {
        return new ProductionLine(id, name, Mode.BLACK_BOX, region, null,
                inputPorts, outputPorts, recipes, Collections.emptyList(), true);
    }

    /** Factory for Mode 3: Passive Production Line (3D region locked, output-only whitelist, zero input ports). */
    public static ProductionLine passive(String id, String name, PassiveBlacklistStore.Region region,
                                         List<PortBinding> outputPorts, List<ItemKey> outputs) {
        return new ProductionLine(id, name, Mode.PASSIVE, region, null,
                Collections.emptyList(), outputPorts, Collections.emptyList(), outputs, true);
    }

    /** Canonical virtual station machineId used by ProductionPlanner for BLACK_BOX and PASSIVE lines. */
    public String virtualStationMachineId() {
        if (mode == Mode.BLACK_BOX) return "gtnhrts:blackbox:" + id;
        if (mode == Mode.PASSIVE) return "gtnhrts:passive:" + id;
        return "gtnhrts:proxy:" + id;
    }

    /** Representative anchor coordinate (used for pathfinding distance scoring and highlight display). */
    public BlockPos3 getAnchorPos() {
        if (machinePos != null) return machinePos;
        for (PortBinding p : inputPorts) {
            if (!p.isAe2()) return p.pos;
        }
        for (PortBinding p : outputPorts) {
            if (!p.isAe2()) return p.pos;
        }
        if (region != null) {
            return new BlockPos3((region.minX + region.maxX) / 2, region.minY, (region.minZ + region.maxZ) / 2);
        }
        return new BlockPos3(0, 64, 0);
    }

    public boolean isInsideProtectedRegion(BlockPos3 pos) {
        if (pos == null) return false;
        if (region != null && region.contains(pos)) return true;
        return machinePos != null && machinePos.equals(pos);
    }

    public boolean isInputPort(BlockPos3 pos) {
        if (pos == null) return false;
        for (PortBinding p : inputPorts) {
            if (pos.equals(p.pos)) return true;
        }
        return false;
    }

    public boolean isOutputPort(BlockPos3 pos) {
        if (pos == null) return false;
        for (PortBinding p : outputPorts) {
            if (pos.equals(p.pos)) return true;
        }
        return false;
    }

    /**
     * Iron Rule #1: Any machine strictly inside a BLACK_BOX or PASSIVE protected region is 100% locked
     * from public borrowing. For SINGLE_MACHINE_PROXY, any OTHER machine inside its optional region is also locked
     * (while {@code machinePos} itself remains usable strictly via its bound proxy ports).
     */
    public boolean blocksPublicMachineAt(BlockPos3 pos) {
        if (!enabled || pos == null) return false;
        if (mode == Mode.SINGLE_MACHINE_PROXY) {
            if (pos.equals(machinePos)) return false; // Usable via proxy routing!
            return region != null && region.contains(pos);
        }
        return isInsideProtectedRegion(pos);
    }

    /**
     * Iron Rule #2: Public storage fetching may NEVER take from any INPUT_PORT (reserved exclusively for line feeds)
     * nor from any non-port internal chest/drawer inside a protected region.
     * OUTPUT_PORTs of PASSIVE lines remain readable; OUTPUT_PORTs of BLACK_BOX/PROXY lines stay isolated unless explicitly harvested.
     */
    public boolean blocksPublicStorageFetchAt(BlockPos3 pos) {
        if (!enabled || pos == null || WorldStation.AE2_WIRELESS_POS.equals(pos)) return false;
        if (isInputPort(pos)) return true;
        if (isOutputPort(pos)) {
            // PASSIVE output ports expose public read-only stock of their products; BLACK_BOX/PROXY output ports are harvested by line actions
            return mode != Mode.PASSIVE;
        }
        return isInsideProtectedRegion(pos);
    }

    /**
     * Iron Rule #3: Public overflow deposit may NEVER dump junk into any protected region, INPUT_PORT, or OUTPUT_PORT!
     */
    public boolean blocksPublicDepositAt(BlockPos3 pos) {
        if (!enabled || pos == null || WorldStation.AE2_WIRELESS_POS.equals(pos)) return false;
        return isInsideProtectedRegion(pos) || isInputPort(pos) || isOutputPort(pos);
    }

    /** Selects the best INPUT_PORT for {@code item}: prefers explicit filtered port first, then generic port. */
    public PortBinding findBestInputPortFor(ItemKey item) {
        if (item == null) return inputPorts.isEmpty() ? null : inputPorts.get(0);
        PortBinding genericFallback = null;
        for (PortBinding p : inputPorts) {
            if (!p.isGeneric() && p.accepts(item)) {
                return p;
            }
            if (p.isGeneric() && genericFallback == null) {
                genericFallback = p;
            }
        }
        return genericFallback;
    }

    /** Returns all OUTPUT_PORTs eligible to hold {@code item} (explicit filtered ports first, then generic ports). */
    public List<PortBinding> findOutputPortsFor(ItemKey item) {
        List<PortBinding> dedicated = new ArrayList<>();
        List<PortBinding> generic = new ArrayList<>();
        for (PortBinding p : outputPorts) {
            if (!p.isGeneric()) {
                if (item == null || p.accepts(item)) dedicated.add(p);
            } else {
                generic.add(p);
            }
        }
        if (!dedicated.isEmpty()) return dedicated;
        return generic;
    }

    public boolean producesPassiveItem(ItemKey key) {
        if (mode != Mode.PASSIVE || key == null) return false;
        for (ItemKey out : passiveOutputs) {
            if (out != null && out.matches(key)) return true;
        }
        return false;
    }

    public ProductionLine withEnabled(boolean newEnabled) {
        return new ProductionLine(id, name, mode, region, machinePos,
                inputPorts, outputPorts, blackBoxRecipes, passiveOutputs, newEnabled);
    }
}
