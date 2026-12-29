package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 纯确定性的 CropsNH 自动农田建造规划器（里程碑 2）。
 *
 * <p>与 Minecraft 运行时彻底解耦，使水源湿润网格排布、棋盘格亲本/杂交架布局、
 * 由内向外防踩踏锄地顺序以及精确物料清单（BOM）计算均可 100% 在无头环境下进行单元测试。</p>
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

    /** 严格在玩家指定的 {@link CropsFarmZone} 内部计算得出的完整几何布局。 */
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

    /** 纯世界方块状态检查接口（由实时 Minecraft 客户端或无头 JUnit 桩实现）。 */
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

        default FarmLayout layout(CropsFarmZone zone) { return computeLayout(zone); }
        default boolean keepSoil(BlockPos3 p, String crop) { return false; }
    }

    /** 单格土壤规格（如小麦/亚麻用耕地、茜草花/原版花卉用未锄泥土、地狱疣用灵魂沙）。 */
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

    /** 解析指定 CropsNH 作物 ID 所需的 {@link SoilSpec}（默认为 {@link SoilSpec#FARMLAND} 耕地）。 */
    public interface SoilResolver {
        SoilSpec resolve(String cropId);
    }

    /**
     * 逐格 {@code y - 2} 底块（sub-soil）解析器：同时支持亲本作物生长所需的底块
     * （例如铁蕨亲本需要在 {@code y - 2} 放置铁块）与杂交位突变/突变池狙击所需的底块
     * （例如在 {@code y - 2} 放置铁/锇/铜块，或放置普通石头以屏蔽突变池中竞争的矿石作物！）。
     */
    public interface UnderSoilResolver {
        /** 若 {@code (x, underY, z)} 处的现有方块已满足该格的 {@code y - 2} 底块规则，则返回 true。 */
        boolean isExistingUnderSoilSatisfied(int x, int underY, int z, String cropId, boolean isCrossSlot);

        /** 返回底块不满足要求时应在 {@code (x, underY, z)} 放置的目标方块；若无需特殊底块则返回 {@code null}。 */
        ItemKey resolveDesiredUnderSoil(String cropId, boolean isCrossSlot);
    }

    /** 完成区域内全部剩余建造步骤所需的精确物料清单（BOM）。 */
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
     * 计算 {@code zone} 内部的最优水源位置，确保 100% 的耕地方块均处于
     * Minecraft / CropsNH 精确的切比雪夫湿润半径（X 与 Z 方向距离均 {@code <= 4} 格）之内。
     *
     * <p>对于任意不超过 9x9 的农田区域，仅在正中心 {@code ((minX+maxX)/2, soilY, (minZ+maxZ)/2)} 放置 1 格水源。</p>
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

    /** 校验每一个耕地坐标与至少一个水坑的切比雪夫距离均 <= 4。 */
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

    /** 计算完整几何布局（水坑位置、耕地格、棋盘格亲本位与杂交位）。 */
    public static FarmLayout computeLayout(CropsFarmZone zone) {
        if (zone == null || !zone.isValid()) {
            return new FarmLayout(zone, Collections.emptyList(), Collections.emptyList(),
                    Collections.emptyList(), Collections.emptyList(), 0);
        }
        List<BlockPos3> waterPits = computeWaterPits(zone);
        Set<BlockPos3> waterSet = new LinkedHashSet<>(waterPits);

        int soilY = zone.soilY();
        int cropY = zone.y;

        // 选择亲本奇偶性，使中心主水坑的正交四邻格均为亲本锚点格
        // （保证哪怕在最小的 3x3 农田中，每个杂交位也至少拥有 >= 2 个正交相邻亲本！）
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
     * 按严格顺序计算 {@code zone} 内剩余待执行的建造步骤列表：
     * <ol>
     *   <li>清理区域内 {@code y..y+1} 层的障碍物（严格跳过箱子与各类容器）；</li>
     *   <li>按需在 {@code y - 2} 层铺设底块环境方块；</li>
     *   <li>确保水坑底板实心、挖开水坑并倒入水源；</li>
     *   <li>将非泥土/非耕地的土壤层方块替换为泥土；</li>
     *   <li>按由内向外的防踩踏顺序锄地（最深处的内部格优先锄耕！）；</li>
     *   <li>在所有土壤格上放置单层作物架（同样由内向外）；</li>
     *   <li>在空闲亲本位上按棋盘格播种亲本种子。</li>
     * </ol>
     */
    public static List<BuildStep> planBuildSteps(CropsFarmZone zone,
                                                 BlockInspector world,
                                                 List<String> parentSeedCropIds) {
        return planBuildSteps(zone, world, parentSeedCropIds, null, null);
    }

    /**
     * 支持全部 19 种 CropsNH 土壤类型的逐格土壤感知农田建造规划器
     * （例如小麦/亚麻使用耕地，茜草花/原版花/盆景使用未锄泥土，
     * 地狱疣使用灵魂沙，仙人掌使用沙子，以及地狱岩/石头/菌丝等）。
     */
    public static List<BuildStep> planBuildSteps(CropsFarmZone zone,
                                                 BlockInspector world,
                                                 List<String> parentSeedCropIds,
                                                 String targetOutputCrop,
                                                 SoilResolver soilResolver) {
        return planBuildSteps(zone, world, parentSeedCropIds, targetOutputCrop, soilResolver, null, null);
    }

    /**
     * 完整的双层（{@code y - 1} 土壤层 + {@code y - 2} 底块层）逐格农田建造规划器，
     * 支持全部 19 种 CropsNH 土壤类型、逐格独立的亲本与杂交位 {@code y - 2} 底块，
     * 以及最优突变池杂交位环境狙击覆写（{@code crossSlotSoilOverride}）。
     */
    public static List<BuildStep> planBuildSteps(CropsFarmZone zone,
                                                 BlockInspector world,
                                                 List<String> parentSeedCropIds,
                                                 String targetOutputCrop,
                                                 SoilResolver soilResolver,
                                                 SoilSpec crossSlotSoilOverride,
                                                 UnderSoilResolver underSoilResolver) {
        if (zone == null || !zone.isValid() || world == null) return Collections.emptyList();
        FarmLayout layout = world.layout(zone);
        List<BuildStep> steps = new ArrayList<>();

        Map<BlockPos3, String> roles = (parentSeedCropIds != null && !parentSeedCropIds.isEmpty())
                ? CropsNhPlanner.assignParentRoles(layout.parentCropPositions, layout.crossCropPositions, parentSeedCropIds)
                : Collections.emptyMap();

        // 逐格计算精确的 y - 1 层 SoilSpec（亲本位采用所分配亲本作物的土壤；
        // 杂交位若由突变池狙击求解器指定了 crossSlotSoilOverride 则优先采用，否则采用目标产物的土壤！）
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

        // 阶段 1：按牛耕式（蛇形 Z 序）清理农田区域内 cropY 与 cropY + 1 层的障碍物！
        // 限定工作位后，其余格子和上方建筑均保留。
        Set<BlockPos3> working = new LinkedHashSet<>(layout.farmlandSoilPositions);
        working.addAll(layout.waterPits);
        boolean partial = working.size() < zone.area();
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
                    if (partial && (dy > 0 || !working.contains(new BlockPos3(x,zone.soilY(),z)))) continue;
                    if (dy == 0 && world.isCropStick(x, cy, z)) continue;
                    if (!world.isAirOrReplaceable(x, cy, z) && !world.isProtectedContainer(x, cy, z)) {
                        steps.add(new BuildStep(StepType.CLEAR_OBSTRUCTION, new BlockPos3(x, cy, z), null, ""));
                    }
                }
            }
        }

        List<BlockPos3> snakeSoilPositions = new ArrayList<>(layout.farmlandSoilPositions);
        sortSnakeByXZ(snakeSoilPositions, zone.minX);

        // 阶段 2：逐格处理 y - 2 底块（同时满足亲本作物 y-2 生长底块需求
        // 与杂交位突变/突变池狙击 y-2 底块需求，且绝不开挖已经合规的现有 y-2 方块！）。
        // 每放置完一格 y - 2 底块后立即回填上方的 y - 1 土壤，保证任意时刻最多只有一个 1x1 竖坑敞开
        // （避免挖出长条深沟，确保水坑与坑位四周正交边沿始终平坦可行走！）。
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
                // 先挖开上方 y - 1 土壤以暴露出 y - 2，替换好 y - 2 底块后立即回填封闭 y - 1！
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

        // 阶段 3：先将其余每格找平替换为其所需的精确土壤方块（同时合围封闭水坑四周的 4 面池壁！）
        List<BuildStep> phase3Steps = new ArrayList<>();
        Set<BlockPos3> phase3DigPositions = new LinkedHashSet<>();
        for (BlockPos3 sp : snakeSoilPositions) {
            if (phase2ClosedSoil.contains(sp)) continue;
            SoilSpec spec = tileSoils.get(sp);
            if (world.keepSoil(sp, roles.getOrDefault(new BlockPos3(sp.x,zone.y,sp.z),targetOutputCrop))) continue;
            boolean soilReady;
            if (spec.needsHoe) {
                soilReady = world.isFarmland(sp.x, sp.y, sp.z) || world.isDirtOrGrass(sp.x, sp.y, sp.z);
            } else if (spec.isDirtBased()) {
                // 要求未锄泥土/草方块（如原版花卉 / 盆景树苗）：若当前已是耕地则必须退耕换回泥土！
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

        // 换代改造零漫水守卫：若当前任意水坑已有水，且阶段 2 需要开挖 y-2
        // （或阶段 3 需要挖开与该水坑正交相邻的池壁土壤），则最优先抽干或封堵该水坑，
        // 确保水流绝不倒灌进施工坑洞！待阶段 3 合围四壁后，阶段 4 会自动重新注水。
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

        // 阶段 4：建造水坑（垫实坑底 -> 挖开水坑 -> 向四壁合围的水坑内注入水源！）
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

        // 阶段 5：仅对 SoilSpec 要求耕地的格子执行锄地（严格按由内向外的防踩踏顺序！）
        List<BlockPos3> toHoe = new ArrayList<>();
        for (BlockPos3 sp : layout.farmlandSoilPositions) {
            SoilSpec spec = tileSoils.get(sp);
            if (spec.needsHoe && !world.isFarmland(sp.x, sp.y, sp.z)
                    && !world.keepSoil(sp, roles.getOrDefault(new BlockPos3(sp.x,zone.y,sp.z),targetOutputCrop))) {
                toHoe.add(sp);
            }
        }
        sortInteriorToRim(toHoe, zone);
        for (BlockPos3 sp : toHoe) {
            // 若在突变阶段切换时需将未锄泥土改为耕地，且上面已插有作物架，
            // 则先拆掉作物架以便锄头直接耕作土壤，随后由阶段 6 重新插回作物架！
            BlockPos3 cp = new BlockPos3(sp.x, zone.y, sp.z);
            if (world.isCropStick(cp.x, cp.y, cp.z)) {
                steps.add(new BuildStep(StepType.CLEAR_OBSTRUCTION, cp, null, ""));
            }
            steps.add(new BuildStep(StepType.HOE_SOIL, sp, KEY_FALLBACK_HOE, ""));
        }

        // 阶段 6：在每个尚未插架的土壤格上放置单层作物架（同样由内向外！）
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

        // 阶段 7：按牛耕式（蛇形 Z 序）在空闲亲本位上播种种色分配好的亲本种子
        // （双亲突变采用 x&1 条纹实现 100% 杂交位覆盖；三亲/四亲突变采用 '+' 十字中心枢纽分配！）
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
     * 扣除玩家当前背包已持有物资后，计算完成剩余建造还需补充的精确物料清单。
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

        // 同时为棋盘格杂交位预留备用作物架（双层架所需），以便建完农田后无缝立即衔接杂交！
        FarmLayout layout = world.layout(zone);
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
            // 石莲等作物两层可用同一种石料，已用于下层的库存不能再用于上层。
            int bookedBelow = needUnderBlocks.getOrDefault(e.getKey(),0);
            if (zone.underSoilBlock != null && zone.underSoilBlock.matches(e.getKey())) bookedBelow += needUnder;
            int miss = Math.max(0, e.getValue() - Math.max(0, have - bookedBelow));
            if (miss > 0) missingExtraSoils.put(e.getKey(), miss);
        }

        // 按作物 ID 扣减玩家背包中已持有的对应种子数量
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
     * 牛耕式（蛇形）列排序：按 {@code x} 升序排列，相邻列交替按 {@code z} 升序/降序排列，
     * 使列与列首尾一步衔接，避免每列结束后横跨整片农田来回折返奔跑。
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
     * 防踩踏同心顺时针排序：先按距最近区域边缘的距离降序排列（内部地块先锄先种，最外圈最后收尾），
     * 同一圈内再按顺时针极角 {@code Math.atan2(p.z - centerZ, p.x - centerX)} 排序，使每一圈都能沿连续闭环平滑走完！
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
