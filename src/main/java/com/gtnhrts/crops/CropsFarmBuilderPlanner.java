package com.gtnhrts.crops;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.recipe.ItemKey;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure deterministic CropsNH Auto-Farm-Building Planner (Milestone 2).
 *
 * <p>Decoupled from Minecraft runtime so water-hydration grid placement, checkerboard parent/cross-stick
 * layout, anti-trample interior-to-rim hoe ordering, and exact bill-of-materials computation are 100%
 * unit-testable headless.</p>
 */
public final class CropsFarmBuilderPlanner {
    public static final ItemKey KEY_DIRT = ItemKey.of("minecraft:dirt", 0, "Dirt");
    public static final ItemKey KEY_EMPTY_BUCKET = ItemKey.of("minecraft:bucket", 0, "Bucket");
    public static final ItemKey KEY_WATER_BUCKET = ItemKey.of("minecraft:water_bucket", 0, "Water Bucket");
    public static final ItemKey KEY_CROP_STICKS = ItemKey.of("cropsnh:cropSticks", 0, "Crop Sticks");
    public static final ItemKey KEY_FALLBACK_HOE = ItemKey.of("minecraft:stone_hoe", 0, "Stone Hoe");

    public enum StepType {
        CLEAR_OBSTRUCTION,
        CAP_WATER_PIT,
        DIG_UNDER_SOIL,
        PLACE_UNDER_SOIL,
        PLACE_WATER_FLOOR,
        DIG_WATER_PIT,
        POUR_WATER,
        DIG_NON_DIRT_SOIL,
        PLACE_DIRT,
        HOE_SOIL,
        PLACE_CROP_STICKS,
        PLANT_PARENT_SEED
    }

    public static final class BuildStep {
        public final StepType type;
        public final BlockPos3 pos;
        public final ItemKey blockOrItem;
        public final String seedCropHint;

        public BuildStep(StepType type, BlockPos3 pos, ItemKey blockOrItem, String seedCropHint) {
            this.type = type;
            this.pos = pos;
            this.blockOrItem = blockOrItem;
            this.seedCropHint = seedCropHint != null ? seedCropHint : "";
        }

        @Override
        public String toString() {
            return type + "@" + pos + (seedCropHint.isEmpty() ? "" : ("(" + seedCropHint + ")"));
        }
    }

    /** Complete geometric layout computed solely inside a player-designated {@link CropsFarmZone}. */
    public static final class FarmLayout {
        public final CropsFarmZone zone;
        public final List<BlockPos3> waterPits;
        public final List<BlockPos3> farmlandSoilPositions;
        public final List<BlockPos3> parentCropPositions;
        public final List<BlockPos3> crossCropPositions;
        public final int parentParity;

        public FarmLayout(CropsFarmZone zone,
                          List<BlockPos3> waterPits,
                          List<BlockPos3> farmlandSoilPositions,
                          List<BlockPos3> parentCropPositions,
                          List<BlockPos3> crossCropPositions,
                          int parentParity) {
            this.zone = zone;
            this.waterPits = Collections.unmodifiableList(waterPits);
            this.farmlandSoilPositions = Collections.unmodifiableList(farmlandSoilPositions);
            this.parentCropPositions = Collections.unmodifiableList(parentCropPositions);
            this.crossCropPositions = Collections.unmodifiableList(crossCropPositions);
            this.parentParity = parentParity;
        }
    }

    /** Pure world-state inspector interface (implemented by live Minecraft client or headless JUnit mocks). */
    public interface BlockInspector {
        boolean isAirOrReplaceable(int x, int y, int z);
        boolean isProtectedContainer(int x, int y, int z);
        boolean isSolid(int x, int y, int z);
        boolean isWaterSource(int x, int y, int z);
        boolean isDirtOrGrass(int x, int y, int z);
        boolean isFarmland(int x, int y, int z);
        boolean isCropStick(int x, int y, int z);
        boolean hasPlantedCrop(int x, int y, int z);
        boolean matchesBlockKey(int x, int y, int z, ItemKey expectedBlock);
    }

    /** Per-tile soil specification (e.g. Farmland for Wheat/Flax, unhoed Dirt for Azure Bluet/Flowers, Soul Sand for Nether Wart). */
    public static final class SoilSpec {
        public static final SoilSpec FARMLAND = new SoilSpec(true, KEY_DIRT);
        public static final SoilSpec DIRT = new SoilSpec(false, KEY_DIRT);

        public final boolean needsHoe;
        public final ItemKey soilBlock;

        public SoilSpec(boolean needsHoe, ItemKey soilBlock) {
            this.needsHoe = needsHoe;
            this.soilBlock = soilBlock != null ? soilBlock : KEY_DIRT;
        }

        public static SoilSpec custom(ItemKey block) {
            if (block == null || KEY_DIRT.matches(block)) return DIRT;
            return new SoilSpec(false, block);
        }

        public boolean isDirtBased() {
            return KEY_DIRT.matches(soilBlock);
        }

        @Override
        public String toString() {
            if (needsHoe) return "FARMLAND";
            return isDirtBased() ? "DIRT(unhoed)" : ("CUSTOM(" + soilBlock.canonicalKey() + ")");
        }
    }

    /** Resolves required {@link SoilSpec} for a CropsNH crop ID (defaults to {@link SoilSpec#FARMLAND}). */
    public interface SoilResolver {
        SoilSpec resolve(String cropId);
    }

    /**
     * Per-tile {@code y - 2} (sub-soil) resolver supporting BOTH parent-crop growth sub-soils
     * (e.g. Ferrofern parent needing Iron at {@code y - 2}) AND cross-slot breeding/pool-sniping sub-soils
     * (e.g. Iron/Osmium/Copper at {@code y - 2}, or plain stone to block competing ore crops in a pool!).
     */
    public interface UnderSoilResolver {
        /** Returns true if the EXISTING block at {@code (x, underY, z)} already satisfies this tile's {@code y - 2} rule. */
        boolean isExistingUnderSoilSatisfied(int x, int underY, int z, String cropId, boolean isCrossSlot);

        /** Returns the desired block to place at {@code (x, underY, z)} when unsatisfied, or {@code null} if none required. */
        ItemKey resolveDesiredUnderSoil(String cropId, boolean isCrossSlot);
    }

    /** Exact bill of materials required to finish building the remaining steps inside the zone. */
    public static final class MaterialRequirements {
        public final int dirtNeeded;
        public final int waterBucketsNeeded;
        public final boolean needsHoe;
        public final int cropSticksNeeded;
        public final int underSoilNeeded;
        public final ItemKey underSoilKey;
        public final Map<ItemKey, Integer> underSoilBlocksNeeded;
        public final Map<ItemKey, Integer> extraSoilBlocksNeeded;
        public final Map<String, Integer> parentSeedsNeeded;

        public MaterialRequirements(int dirtNeeded,
                                    int waterBucketsNeeded,
                                    boolean needsHoe,
                                    int cropSticksNeeded,
                                    int underSoilNeeded,
                                    ItemKey underSoilKey,
                                    Map<String, Integer> parentSeedsNeeded) {
            this(dirtNeeded, waterBucketsNeeded, needsHoe, cropSticksNeeded,
                    underSoilNeeded, underSoilKey, Collections.emptyMap(), Collections.emptyMap(), parentSeedsNeeded);
        }

        public MaterialRequirements(int dirtNeeded,
                                    int waterBucketsNeeded,
                                    boolean needsHoe,
                                    int cropSticksNeeded,
                                    int underSoilNeeded,
                                    ItemKey underSoilKey,
                                    Map<ItemKey, Integer> extraSoilBlocksNeeded,
                                    Map<String, Integer> parentSeedsNeeded) {
            this(dirtNeeded, waterBucketsNeeded, needsHoe, cropSticksNeeded,
                    underSoilNeeded, underSoilKey, Collections.emptyMap(), extraSoilBlocksNeeded, parentSeedsNeeded);
        }

        public MaterialRequirements(int dirtNeeded,
                                    int waterBucketsNeeded,
                                    boolean needsHoe,
                                    int cropSticksNeeded,
                                    int underSoilNeeded,
                                    ItemKey underSoilKey,
                                    Map<ItemKey, Integer> underSoilBlocksNeeded,
                                    Map<ItemKey, Integer> extraSoilBlocksNeeded,
                                    Map<String, Integer> parentSeedsNeeded) {
            this.dirtNeeded = Math.max(0, dirtNeeded);
            this.waterBucketsNeeded = Math.max(0, waterBucketsNeeded);
            this.needsHoe = needsHoe;
            this.cropSticksNeeded = Math.max(0, cropSticksNeeded);
            this.underSoilNeeded = Math.max(0, underSoilNeeded);
            this.underSoilKey = underSoilKey;
            this.underSoilBlocksNeeded = Collections.unmodifiableMap(new LinkedHashMap<>(underSoilBlocksNeeded));
            this.extraSoilBlocksNeeded = Collections.unmodifiableMap(new LinkedHashMap<>(extraSoilBlocksNeeded));
            this.parentSeedsNeeded = Collections.unmodifiableMap(new LinkedHashMap<>(parentSeedsNeeded));
        }

        public boolean isEmpty() {
            return dirtNeeded <= 0 && waterBucketsNeeded <= 0 && !needsHoe
                    && cropSticksNeeded <= 0 && underSoilNeeded <= 0
                    && underSoilBlocksNeeded.isEmpty()
                    && extraSoilBlocksNeeded.isEmpty() && parentSeedsNeeded.isEmpty();
        }
    }

    private CropsFarmBuilderPlanner() {}

    /**
     * Computes optimal water source positions inside {@code zone} so 100% of farmland blocks
     * are within Minecraft / CropsNH's exact Chebyshev hydration radius ({@code <= 4} blocks along X and Z).
     *
     * <p>For any zone up to 9x9, places exactly 1 centered water source at {@code ((minX+maxX)/2, soilY, (minZ+maxZ)/2)}.</p>
     */
    public static List<BlockPos3> computeWaterPits(CropsFarmZone zone) {
        if (zone == null || !zone.isValid()) return Collections.emptyList();
        int soilY = zone.soilY();
        int w = zone.widthX();
        int l = zone.lengthZ();
        int nx = Math.max(1, (w + 8) / 9);
        int nz = Math.max(1, (l + 8) / 9);

        List<BlockPos3> pits = new ArrayList<>(nx * nz);
        for (int ix = 0; ix < nx; ix++) {
            int segMinX = zone.minX + (ix * w) / nx;
            int segMaxX = zone.minX + ((ix + 1) * w) / nx - 1;
            int wx = (segMinX + segMaxX) / 2;
            for (int iz = 0; iz < nz; iz++) {
                int segMinZ = zone.minZ + (iz * l) / nz;
                int segMaxZ = zone.minZ + ((iz + 1) * l) / nz - 1;
                int wz = (segMinZ + segMaxZ) / 2;
                pits.add(new BlockPos3(wx, soilY, wz));
            }
        }
        return pits;
    }

    /** Verifies every farmland soil position is within Chebyshev distance <= 4 of at least one water pit. */
    public static boolean isFullyHydrated(FarmLayout layout) {
        if (layout == null || layout.waterPits.isEmpty()) return false;
        for (BlockPos3 f : layout.farmlandSoilPositions) {
            boolean hydrated = false;
            for (BlockPos3 w : layout.waterPits) {
                if (Math.abs(f.x - w.x) <= 4 && Math.abs(f.z - w.z) <= 4) {
                    hydrated = true;
                    break;
                }
            }
            if (!hydrated) return false;
        }
        return true;
    }

    /** Computes the full geometric layout (water pits, farmland, checkerboard parent & cross-stick slots). */
    public static FarmLayout computeLayout(CropsFarmZone zone) {
        if (zone == null || !zone.isValid()) {
            return new FarmLayout(zone, Collections.emptyList(), Collections.emptyList(),
                    Collections.emptyList(), Collections.emptyList(), 0);
        }
        List<BlockPos3> waterPits = computeWaterPits(zone);
        Set<BlockPos3> waterSet = new LinkedHashSet<>(waterPits);

        int soilY = zone.soilY();
        int cropY = zone.y;

        // Pick parent parity so the 4 cardinal neighbors of the primary center water pit are parent anchors
        // (guarantees every cross-breeding slot has >= 2 orthogonal parent neighbors even in a 3x3 farm!)
        BlockPos3 primaryWater = waterPits.get(0);
        int parentParity = ((primaryWater.x + primaryWater.z + 1) & 1);

        List<BlockPos3> farmland = new ArrayList<>();
        List<BlockPos3> parents = new ArrayList<>();
        List<BlockPos3> cross = new ArrayList<>();

        for (int x = zone.minX; x <= zone.maxX; x++) {
            for (int z = zone.minZ; z <= zone.maxZ; z++) {
                BlockPos3 sp = new BlockPos3(x, soilY, z);
                if (waterSet.contains(sp)) continue;
                farmland.add(sp);
                BlockPos3 cp = new BlockPos3(x, cropY, z);
                if (((x + z) & 1) == parentParity) {
                    parents.add(cp);
                } else {
                    cross.add(cp);
                }
            }
        }
        return new FarmLayout(zone, waterPits, farmland, parents, cross, parentParity);
    }

    /**
     * Computes the exact ordered list of remaining construction steps inside {@code zone}:
     * <ol>
     *   <li>Clear obstructions at {@code y..y+1} inside zone (strictly skipping chests/containers);</li>
     *   <li>Optional under-soil environment blocks at {@code y - 2};</li>
     *   <li>Ensure water pit floor, dig water pit(s), pour water source(s);</li>
     *   <li>Replace non-dirt/non-farmland soil blocks with Dirt;</li>
     *   <li>Hoe farmland in anti-trample interior-to-rim order (deepest tiles tilled first!);</li>
     *   <li>Place single Crop Sticks on all farmland tiles (interior-to-rim);</li>
     *   <li>Plant checkerboard parent seeds on empty parent slots.</li>
     * </ol>
     */
    public static List<BuildStep> planBuildSteps(CropsFarmZone zone,
                                                 BlockInspector world,
                                                 List<String> parentSeedCropIds) {
        return planBuildSteps(zone, world, parentSeedCropIds, null, null);
    }

    /**
     * Per-tile soil-aware farm build planner supporting ALL 19 CropsNH soil types
     * (e.g. Farmland for Wheat/Flax, unhoed Dirt for Azure Bluet/Vanilla Flowers/Bonsai,
     * Soul Sand for Nether Wart, Sand for Cactus, Netherrack/Stone/Mycelium, etc.).
     */
    public static List<BuildStep> planBuildSteps(CropsFarmZone zone,
                                                 BlockInspector world,
                                                 List<String> parentSeedCropIds,
                                                 String targetOutputCrop,
                                                 SoilResolver soilResolver) {
        return planBuildSteps(zone, world, parentSeedCropIds, targetOutputCrop, soilResolver, null, null);
    }

    /**
     * Complete TWO-LAYER ({@code y - 1} soil + {@code y - 2} sub-soil) per-tile farm build planner
     * supporting ALL 19 CropsNH soil types, per-tile parent &amp; cross-slot {@code y - 2} sub-soils,
     * and optimal Mutation Pool cross-slot sniping ({@code crossSlotSoilOverride}).
     */
    public static List<BuildStep> planBuildSteps(CropsFarmZone zone,
                                                 BlockInspector world,
                                                 List<String> parentSeedCropIds,
                                                 String targetOutputCrop,
                                                 SoilResolver soilResolver,
                                                 SoilSpec crossSlotSoilOverride,
                                                 UnderSoilResolver underSoilResolver) {
        if (zone == null || !zone.isValid() || world == null) return Collections.emptyList();
        FarmLayout layout = computeLayout(zone);
        List<BuildStep> steps = new ArrayList<>();

        Map<BlockPos3, String> roles = (parentSeedCropIds != null && !parentSeedCropIds.isEmpty())
                ? CropsNhPlanner.assignParentRoles(layout.parentCropPositions, layout.crossCropPositions, parentSeedCropIds)
                : Collections.emptyMap();

        // Compute exact per-tile y - 1 SoilSpec (parent slots use their assigned parent's soil;
        // cross-slots use crossSlotSoilOverride if provided by the Pool-Sniping solver, else output crop's soil!)
        Map<BlockPos3, SoilSpec> tileSoils = new LinkedHashMap<>();
        SoilSpec crossSpec = crossSlotSoilOverride != null
                ? crossSlotSoilOverride
                : resolveSoil(soilResolver, targetOutputCrop);
        for (BlockPos3 sp : layout.farmlandSoilPositions) {
            BlockPos3 cp = new BlockPos3(sp.x, zone.y, sp.z);
            String roleCrop = roles.get(cp);
            SoilSpec spec = (roleCrop != null && !roleCrop.isEmpty())
                    ? resolveSoil(soilResolver, roleCrop)
                    : crossSpec;
            tileSoils.put(sp, spec);
        }

        // Phase 1: Clear obstructions at cropY and cropY + 1 inside zone (boustrophedon snake Z order!)
        int spanZ = zone.maxZ - zone.minZ + 1;
        for (int dy = 1; dy >= 0; dy--) {
            int cy = zone.y + dy;
            boolean revX = (dy == 0);
            int spanX = zone.maxX - zone.minX + 1;
            for (int ix = 0; ix < spanX; ix++) {
                int x = revX ? (zone.maxX - ix) : (zone.minX + ix);
                boolean revZ = (ix & 1) != 0;
                for (int iz = 0; iz < spanZ; iz++) {
                    int z = revZ ? (zone.maxZ - iz) : (zone.minZ + iz);
                    if (dy == 0 && world.isCropStick(x, cy, z)) continue;
                    if (!world.isAirOrReplaceable(x, cy, z) && !world.isProtectedContainer(x, cy, z)) {
                        steps.add(new BuildStep(StepType.CLEAR_OBSTRUCTION, new BlockPos3(x, cy, z), null, ""));
                    }
                }
            }
        }

        List<BlockPos3> snakeSoilPositions = new ArrayList<>(layout.farmlandSoilPositions);
        sortSnakeByXZ(snakeSoilPositions, zone.minX);

        // Phase 2: Per-tile y - 2 under-soil blocks (handles BOTH parent-crop y-2 growth requirements
        // AND cross-slot breeding/pool-sniping y-2 requirements, while NEVER digging already-valid y-2 blocks!).
        // Immediately closes each tile's y - 1 soil right after placing its y - 2 block so at most ONE 1x1 pit
        // is ever open at a time (preventing giant trenches and keeping all 4 cardinal rims flat & walkable!).
        List<BuildStep> phase2Steps = new ArrayList<>();
        Set<BlockPos3> phase2ClosedSoil = new LinkedHashSet<>();
        boolean hasPhase2Dig = false;
        int uy = zone.underSoilY();
        for (BlockPos3 sp : snakeSoilPositions) {
            BlockPos3 cp = new BlockPos3(sp.x, zone.y, sp.z);
            String roleCrop = roles.get(cp);
            boolean isCross = (roleCrop == null || roleCrop.isEmpty());
            String tileCrop = isCross ? targetOutputCrop : roleCrop;

            ItemKey desiredUnder = null;
            boolean satisfied = true;
            if (underSoilResolver != null) {
                satisfied = underSoilResolver.isExistingUnderSoilSatisfied(sp.x, uy, sp.z, tileCrop, isCross);
                if (!satisfied) {
                    desiredUnder = underSoilResolver.resolveDesiredUnderSoil(tileCrop, isCross);
                }
            } else if (zone.underSoilBlock != null) {
                satisfied = world.matchesBlockKey(sp.x, uy, sp.z, zone.underSoilBlock);
                if (!satisfied) {
                    desiredUnder = zone.underSoilBlock;
                }
            }

            if (!satisfied && desiredUnder != null) {
                if (world.isCropStick(cp.x, cp.y, cp.z)) {
                    phase2Steps.add(new BuildStep(StepType.CLEAR_OBSTRUCTION, cp, null, ""));
                }
                // Excavate y - 1 soil above to expose y - 2, replace y - 2, then IMMEDIATELY close y - 1!
                if (!world.isAirOrReplaceable(sp.x, sp.y, sp.z) && !world.isProtectedContainer(sp.x, sp.y, sp.z)) {
                    phase2Steps.add(new BuildStep(StepType.DIG_NON_DIRT_SOIL, sp, null, ""));
                    hasPhase2Dig = true;
                }
                if (!world.isAirOrReplaceable(sp.x, uy, sp.z) && !world.isProtectedContainer(sp.x, uy, sp.z)) {
                    phase2Steps.add(new BuildStep(StepType.DIG_UNDER_SOIL, new BlockPos3(sp.x, uy, sp.z), null, ""));
                    hasPhase2Dig = true;
                }
                phase2Steps.add(new BuildStep(StepType.PLACE_UNDER_SOIL, new BlockPos3(sp.x, uy, sp.z), desiredUnder, ""));
                SoilSpec spec = tileSoils.get(sp);
                phase2Steps.add(new BuildStep(StepType.PLACE_DIRT, sp, spec != null ? spec.soilBlock : KEY_DIRT, ""));
                phase2ClosedSoil.add(sp);
            }
        }

        // Phase 3: Level each remaining tile to its exact required soil block FIRST (enclosing all 4 walls around water pits!)
        List<BuildStep> phase3Steps = new ArrayList<>();
        Set<BlockPos3> phase3DigPositions = new LinkedHashSet<>();
        for (BlockPos3 sp : snakeSoilPositions) {
            if (phase2ClosedSoil.contains(sp)) continue;
            SoilSpec spec = tileSoils.get(sp);
            boolean soilReady;
            if (spec.needsHoe) {
                soilReady = world.isFarmland(sp.x, sp.y, sp.z) || world.isDirtOrGrass(sp.x, sp.y, sp.z);
            } else if (spec.isDirtBased()) {
                // Unhoed Dirt/Grass (e.g. Vanilla Flowers / Bonsai): reject Farmland!
                soilReady = world.isDirtOrGrass(sp.x, sp.y, sp.z) && !world.isFarmland(sp.x, sp.y, sp.z);
            } else {
                soilReady = world.matchesBlockKey(sp.x, sp.y, sp.z, spec.soilBlock);
            }
            if (soilReady) continue;

            BlockPos3 cp = new BlockPos3(sp.x, zone.y, sp.z);
            if (world.isCropStick(cp.x, cp.y, cp.z)) {
                phase3Steps.add(new BuildStep(StepType.CLEAR_OBSTRUCTION, cp, null, ""));
            }
            if (!world.isAirOrReplaceable(sp.x, sp.y, sp.z) && !world.isProtectedContainer(sp.x, sp.y, sp.z)) {
                phase3Steps.add(new BuildStep(StepType.DIG_NON_DIRT_SOIL, sp, null, ""));
                phase3DigPositions.add(sp);
            }
            phase3Steps.add(new BuildStep(StepType.PLACE_DIRT, sp, spec.soilBlock, ""));
        }

        // Zero-flood stage remodel guard: if ANY water pit is currently filled AND Phase 2 excavates y-2
        // (or Phase 3 digs a soil block orthogonally adjacent to that water pit), drain/cap the water pit
        // FIRST so water NEVER floods excavated holes! Phase 4 automatically refills it after Phase 3 seals walls.
        Set<BlockPos3> waterPitsToDrain = new LinkedHashSet<>();
        for (BlockPos3 wp : layout.waterPits) {
            if (!world.isWaterSource(wp.x, wp.y, wp.z)) continue;
            boolean adjSoilDig = false;
            for (BlockPos3 dp : phase3DigPositions) {
                if (Math.abs(dp.x - wp.x) + Math.abs(dp.z - wp.z) == 1) {
                    adjSoilDig = true;
                    break;
                }
            }
            if (hasPhase2Dig || adjSoilDig) {
                waterPitsToDrain.add(wp);
                steps.add(new BuildStep(StepType.CAP_WATER_PIT, wp, KEY_DIRT, ""));
            }
        }
        steps.addAll(phase2Steps);
        steps.addAll(phase3Steps);

        // Phase 4: Water pits (guarantee floor -> dig pit -> pour water source into enclosed 4-wall pit!)
        for (BlockPos3 wp : layout.waterPits) {
            if (world.isWaterSource(wp.x, wp.y, wp.z) && !waterPitsToDrain.contains(wp)) continue;
            if (!world.isSolid(wp.x, wp.y - 1, wp.z)) {
                steps.add(new BuildStep(StepType.PLACE_WATER_FLOOR, new BlockPos3(wp.x, wp.y - 1, wp.z), KEY_DIRT, ""));
            }
            if (!waterPitsToDrain.contains(wp)
                    && !world.isAirOrReplaceable(wp.x, wp.y, wp.z)
                    && !world.isProtectedContainer(wp.x, wp.y, wp.z)) {
                steps.add(new BuildStep(StepType.DIG_WATER_PIT, wp, null, ""));
            }
            steps.add(new BuildStep(StepType.POUR_WATER, wp, KEY_WATER_BUCKET, ""));
        }

        // Phase 5: Hoe ONLY tiles whose SoilSpec requires Farmland (interior-to-rim anti-trample order!)
        List<BlockPos3> toHoe = new ArrayList<>();
        for (BlockPos3 sp : layout.farmlandSoilPositions) {
            SoilSpec spec = tileSoils.get(sp);
            if (spec.needsHoe && !world.isFarmland(sp.x, sp.y, sp.z)) {
                toHoe.add(sp);
            }
        }
        sortInteriorToRim(toHoe, zone);
        for (BlockPos3 sp : toHoe) {
            // If converting unhoed Dirt -> Farmland during a stage transition where a Crop Stick already exists,
            // clear the stick first so the Hoe can till the soil block directly, then Phase 6 replaces the stick!
            BlockPos3 cp = new BlockPos3(sp.x, zone.y, sp.z);
            if (world.isCropStick(cp.x, cp.y, cp.z)) {
                steps.add(new BuildStep(StepType.CLEAR_OBSTRUCTION, cp, null, ""));
            }
            steps.add(new BuildStep(StepType.HOE_SOIL, sp, KEY_FALLBACK_HOE, ""));
        }

        // Phase 6: Place single Crop Sticks on every soil tile without sticks (also interior-to-rim!)
        List<BlockPos3> toStick = new ArrayList<>();
        for (BlockPos3 sp : layout.farmlandSoilPositions) {
            BlockPos3 cp = new BlockPos3(sp.x, zone.y, sp.z);
            if (!world.isCropStick(cp.x, cp.y, cp.z)) {
                toStick.add(cp);
            }
        }
        sortInteriorToRim(toStick, zone);
        for (BlockPos3 cp : toStick) {
            steps.add(new BuildStep(StepType.PLACE_CROP_STICKS, cp, KEY_CROP_STICKS, ""));
        }

        // Phase 7: Plant graph-colored parent seeds on empty parent crop slots in boustrophedon (snake) Z order
        // (2-parent uses x&1 striping -> 100% cross-slot coverage; 3/4-parent uses '+' hub assignment!)
        if (!roles.isEmpty()) {
            List<BlockPos3> snakeParentPositions = new ArrayList<>(layout.parentCropPositions);
            sortSnakeByXZ(snakeParentPositions, zone.minX);
            for (BlockPos3 cp : snakeParentPositions) {
                String seedId = roles.get(cp);
                if (seedId == null || seedId.trim().isEmpty()) continue;
                if (!world.hasPlantedCrop(cp.x, cp.y, cp.z)) {
                    steps.add(new BuildStep(StepType.PLANT_PARENT_SEED, cp, null, seedId.trim()));
                }
            }
        }

        return steps;
    }

    private static SoilSpec resolveSoil(SoilResolver resolver, String cropId) {
        if (resolver == null || cropId == null || cropId.trim().isEmpty()) return SoilSpec.FARMLAND;
        SoilSpec s = resolver.resolve(cropId);
        return s != null ? s : SoilSpec.FARMLAND;
    }

    /**
     * Computes exact remaining bill of materials needed beyond what the player currently holds.
     */
    public static MaterialRequirements computeMissingMaterials(CropsFarmZone zone,
                                                               BlockInspector world,
                                                               List<String> parentSeedCropIds,
                                                               int heldDirt,
                                                               int heldWaterBuckets,
                                                               boolean hasAnyHoe,
                                                               int heldCropSticks,
                                                               int heldUnderSoil,
                                                               Map<String, Integer> heldParentSeeds) {
        return computeMissingMaterials(zone, world, parentSeedCropIds, null, null,
                heldDirt, heldWaterBuckets, hasAnyHoe, heldCropSticks, heldUnderSoil,
                Collections.emptyMap(), heldParentSeeds);
    }

    public static MaterialRequirements computeMissingMaterials(CropsFarmZone zone,
                                                               BlockInspector world,
                                                               List<String> parentSeedCropIds,
                                                               String targetOutputCrop,
                                                               SoilResolver soilResolver,
                                                               int heldDirt,
                                                               int heldWaterBuckets,
                                                               boolean hasAnyHoe,
                                                               int heldCropSticks,
                                                               int heldUnderSoil,
                                                               Map<ItemKey, Integer> heldExtraSoils,
                                                               Map<String, Integer> heldParentSeeds) {
        return computeMissingMaterials(zone, world, parentSeedCropIds, targetOutputCrop, soilResolver,
                null, null, heldDirt, heldWaterBuckets, hasAnyHoe, heldCropSticks,
                heldUnderSoil, Collections.emptyMap(), heldExtraSoils, heldParentSeeds);
    }

    public static MaterialRequirements computeMissingMaterials(CropsFarmZone zone,
                                                               BlockInspector world,
                                                               List<String> parentSeedCropIds,
                                                               String targetOutputCrop,
                                                               SoilResolver soilResolver,
                                                               SoilSpec crossSlotSoilOverride,
                                                               UnderSoilResolver underSoilResolver,
                                                               int heldDirt,
                                                               int heldWaterBuckets,
                                                               boolean hasAnyHoe,
                                                               int heldCropSticks,
                                                               int heldUnderSoil,
                                                               Map<ItemKey, Integer> heldUnderSoilBlocks,
                                                               Map<ItemKey, Integer> heldExtraSoils,
                                                               Map<String, Integer> heldParentSeeds) {
        List<BuildStep> steps = planBuildSteps(zone, world, parentSeedCropIds, targetOutputCrop,
                soilResolver, crossSlotSoilOverride, underSoilResolver);
        int needDirt = 0;
        int needWater = 0;
        boolean needHoe = false;
        int needSticks = 0;
        int needUnder = 0;
        Map<ItemKey, Integer> needUnderBlocks = new LinkedHashMap<>();
        Map<ItemKey, Integer> needExtraSoils = new LinkedHashMap<>();
        Map<String, Integer> needSeeds = new LinkedHashMap<>();

        for (BuildStep s : steps) {
            switch (s.type) {
                case CAP_WATER_PIT:
                case PLACE_WATER_FLOOR:
                    needDirt++;
                    break;
                case PLACE_DIRT:
                    if (s.blockOrItem == null || KEY_DIRT.matches(s.blockOrItem)) {
                        needDirt++;
                    } else {
                        needExtraSoils.merge(s.blockOrItem, 1, Integer::sum);
                    }
                    break;
                case POUR_WATER:
                    needWater++;
                    break;
                case HOE_SOIL:
                    needHoe = true;
                    break;
                case PLACE_CROP_STICKS:
                    needSticks++;
                    break;
                case PLACE_UNDER_SOIL:
                    if (s.blockOrItem != null) {
                        if (zone != null && zone.underSoilBlock != null && zone.underSoilBlock.matches(s.blockOrItem)) {
                            needUnder++;
                        } else {
                            needUnderBlocks.merge(s.blockOrItem, 1, Integer::sum);
                        }
                    }
                    break;
                case PLANT_PARENT_SEED:
                    if (!s.seedCropHint.isEmpty()) {
                        needSeeds.merge(s.seedCropHint.toLowerCase(), 1, Integer::sum);
                    }
                    break;
                default:
                    break;
            }
        }

        // Also reserve spare Crop Sticks for the checkerboard cross-breeding slots so handoff is immediate!
        FarmLayout layout = computeLayout(zone);
        if (needSticks > 0 || !steps.isEmpty()) {
            needSticks += layout.crossCropPositions.size();
        }

        Map<ItemKey, Integer> missingUnderBlocks = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : needUnderBlocks.entrySet()) {
            int have = (heldUnderSoilBlocks != null) ? heldUnderSoilBlocks.getOrDefault(e.getKey(), 0) : 0;
            int miss = Math.max(0, e.getValue() - have);
            if (miss > 0) missingUnderBlocks.put(e.getKey(), miss);
        }

        Map<ItemKey, Integer> missingExtraSoils = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : needExtraSoils.entrySet()) {
            int have = (heldExtraSoils != null) ? heldExtraSoils.getOrDefault(e.getKey(), 0) : 0;
            int miss = Math.max(0, e.getValue() - have);
            if (miss > 0) missingExtraSoils.put(e.getKey(), miss);
        }

        // Subtract player's held seeds per crop ID
        Map<String, Integer> missingSeeds = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : needSeeds.entrySet()) {
            int have = (heldParentSeeds != null) ? heldParentSeeds.getOrDefault(e.getKey(), 0) : 0;
            int miss = Math.max(0, e.getValue() - have);
            if (miss > 0) missingSeeds.put(e.getKey(), miss);
        }

        return new MaterialRequirements(
                Math.max(0, needDirt - Math.max(0, heldDirt)),
                Math.max(0, needWater - Math.max(0, heldWaterBuckets)),
                needHoe && !hasAnyHoe,
                Math.max(0, needSticks - Math.max(0, heldCropSticks)),
                Math.max(0, needUnder - Math.max(0, heldUnderSoil)),
                zone != null ? zone.underSoilBlock : null,
                missingUnderBlocks,
                missingExtraSoils,
                missingSeeds
        );
    }

    /**
     * Boustrophedon (snake) column ordering: sorts by ascending {@code x}, alternating ascending/descending {@code z}
     * on alternating columns so adjacent columns connect in 1 step instead of sprinting across the entire farm length.
     */
    public static void sortSnakeByXZ(List<BlockPos3> list, int minX) {
        if (list == null || list.size() <= 1) return;
        list.sort((a, b) -> {
            if (a.x != b.x) return Integer.compare(a.x, b.x);
            boolean reverseZ = ((a.x - minX) & 1) != 0;
            return reverseZ ? Integer.compare(b.z, a.z) : Integer.compare(a.z, b.z);
        });
    }

    /**
     * Anti-trample concentric clockwise ordering: sorts coordinates by DESCENDING distance from the nearest zone edge
     * (interior tiles tilled/planted first, outer rim last) and then by clockwise perimeter angle
     * {@code Math.atan2(p.z - centerZ, p.x - centerX)} so each concentric ring walks smoothly in 1 continuous loop!
     */
    public static void sortInteriorToRim(List<BlockPos3> list, CropsFarmZone zone) {
        if (list == null || list.size() <= 1 || zone == null) return;
        final double centerX = 0.5D * (zone.minX + zone.maxX);
        final double centerZ = 0.5D * (zone.minZ + zone.maxZ);
        list.sort(Comparator.comparingInt((BlockPos3 p) -> -edgeDistance(p, zone))
                .thenComparingDouble((BlockPos3 p) -> Math.atan2(p.z - centerZ, p.x - centerX))
                .thenComparingInt((BlockPos3 p) -> p.x)
                .thenComparingInt((BlockPos3 p) -> p.z));
    }

    private static int edgeDistance(BlockPos3 p, CropsFarmZone zone) {
        int dx = Math.min(p.x - zone.minX, zone.maxX - p.x);
        int dz = Math.min(p.z - zone.minZ, zone.maxZ - p.z);
        return Math.min(dx, dz);
    }
}
