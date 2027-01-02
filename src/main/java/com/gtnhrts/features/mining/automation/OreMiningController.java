package com.gtnhrts.features.mining.automation;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.FailureLog;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler.AimHit;
import com.gtnhrts.navigation.control.InputOverrideHandler.Input;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.navigation.world.FallingBlockWait;
import com.gtnhrts.navigation.world.MinecraftWorldView;
import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.interaction.window.AutomationHotbar;
import com.gtnhrts.production.execution.GtnhToolMatcher;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.block.BlockFalling;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.features.mining.GtnhOreSimulator.VeinSearchResult;
import com.gtnhrts.features.mining.GtnhOreSimulator;
import com.gtnhrts.features.mining.MiningManager;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinRoll;
import com.gtnhrts.features.mining.math.GtnhOreSimMath;
import com.gtnhrts.mixin.early.MixinPlayerControllerMP;
import com.gtnhrts.production.execution.TaskManager;
import gregtech.api.interfaces.IOreMaterial;
import gregtech.common.ores.OreInfo;
import gregtech.common.ores.OreManager;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 面向 GTNH 2.9.0 的种子导引式自动挖矿机，参考 {@code oHfok/oresim} 的 {@code OreMineProcess} 设计。
 *
 * <p>接近预测点后，按世界中确认的目标矿分层开采，开路交给寻路器，换点前扩大范围复查。
 */
public final class OreMiningController {
    public enum State {
        IDLE,
        APPROACHING_VEIN,
        MINING_BLOCK,
        PATHING_TO_ORE,
        COLLECTING_DROPS
    }

    /**
     * 针对深埋矿石的紧凑正交/垂直挖掘目标点约束，防止 {@code NavigationEngine}（{@code allowBreak = true}）
     * 在隔着一整面未挖通实心石墙、距离目标还有 2 格时就提前宣告 {@code ARRIVED}。
     */
    public static final class GoalMineOre implements Goal {
        public final int x;
        public final int y;
        public final int z;

        private final boolean allowStandingAbove;
        private final boolean layerGoal;
        private final Set<BlockPos3> obscuredStands;

        public GoalMineOre(BlockPos3 pos) {
            this(pos.x, pos.y, pos.z);
        }

        public GoalMineOre(int x, int y, int z) {
            this(x, y, z, true);
        }

        public GoalMineOre(int x, int y, int z, boolean allowStandingAbove) {
            this(x, y, z, allowStandingAbove, Collections.emptySet());
        }

        public GoalMineOre(int x, int y, int z, boolean allowStandingAbove, Set<BlockPos3> obscuredStands) {
            this(x, y, z, allowStandingAbove, obscuredStands, false);
        }

        public GoalMineOre(int x, int y, int z, boolean allowStandingAbove, Set<BlockPos3> obscuredStands, boolean layerGoal) {
            this.layerGoal = layerGoal;
            this.allowStandingAbove = allowStandingAbove;
            // A* 在后台运行。主线程发现另一个被遮挡的站位时，不能修改已提交的目标。
            this.obscuredStands = obscuredStands.isEmpty() ? Collections.emptySet() : new HashSet<>(obscuredStands);
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public boolean allowsStep(int fromY, int toY) {
            return !layerGoal || toY <= fromY || toY <= y + 1;
        }

        @Override
        public boolean isInGoal(int px, int py, int pz) {
            if (!allowStandingAbove && px == x && pz == z && py == y + 1) return false;
            return MinerScoringPolicy.isInTightMineGoal(x, y, z, px, py, pz)
                    && (obscuredStands.isEmpty() || !obscuredStands.contains(new BlockPos3(px, py, pz)));
        }

        @Override
        public double heuristic(int px, int py, int pz) {
            return Goals.blockHeuristic(this.x - px, this.y - py, this.z - pz);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GoalMineOre)) return false;
            GoalMineOre that = (GoalMineOre) o;
            return x == that.x && y == that.y && z == that.z && allowStandingAbove == that.allowStandingAbove
                    && layerGoal == that.layerGoal && obscuredStands.equals(that.obscuredStands);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * (31 * (31 * x + y) + z) + (allowStandingAbove ? 1 : 0)) + obscuredStands.hashCode() + (layerGoal ? 1 : 0);
        }

        @Override
        public String toString() {
            return "GoalMineOre(" + x + "," + y + "," + z + ")";
        }
    }

    /**
     * 纯 Java（无 Minecraft/GregTech 类导入）的目标打分、矿窝局部聚集性、目标点判定与掉落物过滤策略，
     * 用于彻底消除隔墙卡死与跨矿脉折返跑问题。
     */
    public static final class MinerScoringPolicy {
        public static final double POST_BREAK_DROP_RADIUS = 2.5D;
        public static final double POCKET_LOCALITY_RADIUS = 3.5D;
        public static final double EXPOSED_ORE_MAX_BONUS = 1.25D;
        public static final double Y_SLICE_PENALTY_PER_BLOCK = 1.35D;
        public static final double COMPOSITE_POCKET_SCORE_WINDOW = 3.0D;

        private MinerScoringPolicy() {}

        /**
         * 紧凑挖掘到位检查：要求水平正交相邻（{@code |dx| + |dz| == 1 && dy in [-1, 0]}）
         * 或垂直正上下方相邻（{@code dx == 0 && dz == 0 && (dy == -2 || dy == 1)}），
         * 确保深埋矿石方块至少有一个表面直接暴露在玩家 2 格高的已挖空身体空间旁。
         */
        public static boolean isInTightMineGoal(int oreX, int oreY, int oreZ, int px, int py, int pz) {
            int dx = px - oreX;
            int dy = py - oreY;
            int dz = pz - oreZ;
            int card = Math.abs(dx) + Math.abs(dz);
            return (card == 1 && (dy == -1 || dy == 0))
                    || (dx == 0 && dz == 0 && (dy == -2 || dy == 1));
        }

        public static Goal createTightMineGoal(BlockPos3 orePos) {
            return new GoalMineOre(orePos);
        }

        /**
         * 为候选矿石方块打分（分值越低越优先）：综合玩家脚部 {@code playerFeet} 的欧氏距离、
         * 超出舒适平巷高度带 {@code [feet.y, feet.y + 1]} 的 Y 轴高度惩罚、{@code lastMinedPos} 周围的矿簇局部性奖励，
         * 以及带上限的暴露矿石奖励（防止远处洞穴裸露矿石把矿工从当前 {@code < 3m} 的活跃矿窝拉开）。
         */
        public static double scoreOreCandidate(BlockPos3 orePos,
                                               BlockPos3 playerFeet,
                                               BlockPos3 lastMinedPos,
                                               boolean exposedToAir) {
            double distFeet = Math.sqrt(orePos.distSq(playerFeet));
            int sliceOutside;
            if (orePos.y < playerFeet.y) {
                sliceOutside = playerFeet.y - orePos.y;
            } else if (orePos.y > playerFeet.y + 1) {
                sliceOutside = orePos.y - (playerFeet.y + 1);
            } else {
                sliceOutside = 0;
            }
            double yPenalty = sliceOutside * Y_SLICE_PENALTY_PER_BLOCK
                    + Math.abs(orePos.y - playerFeet.y) * 0.15D;

            double localityBonus = 0.0D;
            if (lastMinedPos != null) {
                double distLast = Math.sqrt(orePos.distSq(lastMinedPos));
                if (distLast < POCKET_LOCALITY_RADIUS) {
                    localityBonus = (POCKET_LOCALITY_RADIUS - distLast) * 1.25D;
                    if (orePos.y == lastMinedPos.y && distLast <= 3.0D) {
                        localityBonus += 0.35D;
                    }
                }
            }

            double exposedBonus = exposedToAir ? EXPOSED_ORE_MAX_BONUS : 0.0D;
            return distFeet + yPenalty - localityBonus - exposedBonus;
        }

        /**
         * 为 {@code GoalComposite} 过滤排序后的候选目标，仅保留分值在最优候选 {@link #COMPOSITE_POCKET_SCORE_WINDOW}
         * 窗口内的目标，使 A* 寻路先挖完眼前的局部矿窝再跳往远处洞穴目标。
         */
        public static List<BlockPos3> selectActivePocketTargets(List<BlockPos3> sortedPositions,
                                                                List<Double> sortedScores,
                                                                int maxTargets) {
            if (sortedPositions == null || sortedPositions.isEmpty()) {
                return Collections.emptyList();
            }
            int limit = Math.max(1, Math.min(maxTargets, sortedPositions.size()));
            double bestScore = (sortedScores != null && !sortedScores.isEmpty()) ? sortedScores.get(0) : 0.0D;
            double cutoff = bestScore + COMPOSITE_POCKET_SCORE_WINDOW;
            List<BlockPos3> out = new ArrayList<>(limit);
            for (int i = 0; i < sortedPositions.size() && out.size() < limit; i++) {
                double sc = (sortedScores != null && i < sortedScores.size()) ? sortedScores.get(i) : bestScore;
                if (i == 0 || sc <= cutoff) {
                    out.add(sortedPositions.get(i));
                }
            }
            return out;
        }

        /**
         * 对廉价掘进废石（{@code cobblestone} 圆石、{@code stone} 石头、{@code dirt} 泥土、
         * {@code gravel} 沙砾、{@code netherrack} 地狱岩）返回 true，使碎块后的掉落物拾取阶段绝不会沿隧道折返去追废石，
         * 同时照常拾取粉碎矿、矿粉与宝石（包括红石/萤石粉）。
         */
        public static boolean isIgnoredFillerDrop(String itemIdentifier) {
            if (itemIdentifier == null || itemIdentifier.isEmpty()) return false;
            String s = itemIdentifier.trim().toLowerCase(Locale.ROOT);
            int colon = s.lastIndexOf(':');
            if (colon >= 0 && colon + 1 < s.length()) {
                s = s.substring(colon + 1);
            }
            if (s.startsWith("tile.")) {
                s = s.substring(5);
            }
            if (s.endsWith(".name")) {
                s = s.substring(0, s.length() - 5);
            }
            return s.equals("cobblestone")
                    || s.equals("stonebrick")
                    || s.equals("stone")
                    || s.equals("dirt")
                    || s.equals("gravel")
                    || s.equals("netherrack")
                    || s.equals("hellrock");
        }
    }

    /**
     * 纯 Java（无 Minecraft 类导入）的地表下井阶梯掘进与水体/海洋规避策略。
     *
     * <p>核心解决两大难题：
     * <ol>
     *   <li>当矿脉高度 Y 位于地表以下 30-60 米深处时的地表徘徊问题：按每级 8 格高差逐级阶梯式下挖。</li>
     *   <li>位于河流/湖泊/海洋正下方的水底矿脉：先挑选最近的干燥 3x3 岸边陆地柱下井，
     *       至少下潜至附近最低水体方块以下 5 格深处后，再在海床/河床岩层下方安全水平掘进。</li>
     * </ol>
     */
    public static final class ShaftEntryPolicy {
        public static final int DESCENT_STAGE_DROP = 8;
        public static final int SEABED_SAFETY_MARGIN = 5;

        public interface TerrainProbe {
            /** 若垂直区块柱 {@code (x, z)} 在客户端世界中已加载，则返回 true。 */
            boolean isColumnLoaded(int x, int z);
            /** 若垂直柱 {@code (x, z)} 在 {@code minCheckY} 及以上高度存在水或岩浆，则返回 true。 */
            boolean columnHasSurfaceLiquid(int x, int z, int minCheckY);
            /** 返回 {@code (x, z)} 处可站立的干燥地表脚部高度 Y；若被水淹没或无效则返回 {@code -1}。 */
            int findDrySurfaceFeetY(int x, int z);
            /** 返回 {@code (x, z)} 处在 {@code [minY..255]} 高度范围内的最低液体方块 Y；若完全干燥则返回 {@code -1}。 */
            int findLowestLiquidY(int x, int z, int minY);
        }

        private ShaftEntryPolicy() {}

        /**
         * 在 {@code (veinX, veinZ)} 周围查找最近的干燥 3x3 陆地柱（偏向玩家当前位置 {@code playerFeet}），
         * 确保自动挖矿机绝不会游进湖泊/河流/海洋中心开始往下挖井。
         */
        public static BlockPos3 findDryShaftEntry(int veinX, int veinZ, int minCheckY,
                                                  BlockPos3 playerFeet, TerrainProbe probe) {
            if (probe == null || playerFeet == null) return null;
            BlockPos3 best = null;
            double bestScore = Double.MAX_VALUE;
            for (int r = 0; r <= 44; r += 2) {
                for (int dx = -r; dx <= r; dx += 2) {
                    for (int dz = -r; dz <= r; dz += 2) {
                        if (r > 0 && Math.abs(dx) != r && Math.abs(dz) != r) continue;
                        int cx = veinX + dx;
                        int cz = veinZ + dz;
                        if (!isDry3x3Patch(cx, cz, minCheckY, probe)) continue;
                        int surfY = probe.findDrySurfaceFeetY(cx, cz);
                        if (surfY < 6) continue;
                        double distVein = Math.hypot(cx - veinX, cz - veinZ);
                        double distPlayer = Math.hypot(cx - playerFeet.x, cz - playerFeet.z);
                        double score = distVein * 1.35D + distPlayer * 0.65D;
                        if (score < bestScore) {
                            bestScore = score;
                            best = new BlockPos3(cx, surfY, cz);
                        }
                    }
                }
                if (best != null && r >= 4) {
                    break;
                }
            }
            return best;
        }

        private static boolean isDry3x3Patch(int cx, int cz, int minCheckY, TerrainProbe probe) {
            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    int x = cx + ox;
                    int z = cz + oz;
                    if (!probe.isColumnLoaded(x, z)) return false;
                    if (probe.columnHasSurfaceLiquid(x, z, minCheckY)) return false;
                }
            }
            return true;
        }

        /**
         * 计算进入矿脉的安全水平掘进高度 Y：将其限制在矿脉上方任何水体/岩浆底部至少以下
         * {@link #SEABED_SAFETY_MARGIN} 格处，确保水平打洞绝不会挖穿河床或海床导致灌水。
         */
        public static int computeSafeApproachY(int desiredVeinY, int lowestOverlyingLiquidY) {
            int clamped = Math.max(6, Math.min(240, desiredVeinY));
            if (lowestOverlyingLiquidY > 0) {
                clamped = Math.min(clamped, Math.max(6, lowestOverlyingLiquidY - SEABED_SAFETY_MARGIN));
            }
            return clamped;
        }

        /**
         * 计算下一阶段垂直下挖的中间目标高度 Y（每次最多比 {@code currentFeetY} 下降 {@link #DESCENT_STAGE_DROP} 格），
         * 使 A* 能在数毫秒内解出每一段岩石阶梯，彻底杜绝超深路径搜索超时。
         */
        public static int computeNextDescentStepY(int currentFeetY, int targetApproachY) {
            if (currentFeetY <= targetApproachY + DESCENT_STAGE_DROP) {
                return targetApproachY;
            }
            return Math.max(targetApproachY, currentFeetY - DESCENT_STAGE_DROP);
        }
    }

    /**
     * 不限朝向的垂直竖井阶梯下降目标：只要在距离 {@code (anchorX, anchorZ)} 水平漂移不超过 {@code maxDrift} 的范围内
     * 达到 {@code py <= targetY} 即视为达成，允许 A* 自由选择能绕开上方水塘、洞穴或沙砾的任意干燥方向开凿阶梯！
     */
    public static final class GoalDescendShaft implements Goal {
        public final int targetY;
        public final int anchorX;
        public final int anchorZ;
        public final int maxDrift;

        public GoalDescendShaft(int targetY, int anchorX, int anchorZ, int maxDrift) {
            this.targetY = targetY;
            this.anchorX = anchorX;
            this.anchorZ = anchorZ;
            this.maxDrift = Math.max(8, maxDrift);
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            return y <= targetY
                    && Math.abs(x - anchorX) <= maxDrift
                    && Math.abs(z - anchorZ) <= maxDrift;
        }

        @Override
        public double heuristic(int x, int y, int z) {
            int dy = Math.max(0, y - targetY);
            int dx = Math.max(0, Math.abs(x - anchorX) - maxDrift);
            int dz = Math.max(0, Math.abs(z - anchorZ) - maxDrift);
            return dy * 4.8D + (dx + dz) * 3.5D;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GoalDescendShaft)) return false;
            GoalDescendShaft that = (GoalDescendShaft) o;
            return targetY == that.targetY && anchorX == that.anchorX
                    && anchorZ == that.anchorZ && maxDrift == that.maxDrift;
        }

        @Override
        public int hashCode() {
            return (31 * (31 * (31 * targetY + anchorX) + anchorZ) + maxDrift) ^ 0x51C39E11;
        }

        @Override
        public String toString() {
            return "GoalDescendShaft(y<=" + targetY + ",anchor=" + anchorX + "," + anchorZ + ")";
        }
    }

    /**
     * 不限朝向的垂直竖井阶梯上升目标：只要在距离 {@code (anchorX, anchorZ)} 水平漂移不超过 {@code maxDrift} 的范围内
     * 达到 {@code py >= targetY} 即视为达成，允许从深层矿脉（如 Y=12）转场至浅层矿脉（如 Y=50）时自由向上开凿岩石阶梯。
     */
    public static final class GoalAscendShaft implements Goal {
        public final int targetY;
        public final int anchorX;
        public final int anchorZ;
        public final int maxDrift;

        public GoalAscendShaft(int targetY, int anchorX, int anchorZ, int maxDrift) {
            this.targetY = targetY;
            this.anchorX = anchorX;
            this.anchorZ = anchorZ;
            this.maxDrift = Math.max(8, maxDrift);
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            return y >= targetY
                    && Math.abs(x - anchorX) <= maxDrift
                    && Math.abs(z - anchorZ) <= maxDrift;
        }

        @Override
        public double heuristic(int x, int y, int z) {
            int dy = Math.max(0, targetY - y);
            int dx = Math.max(0, Math.abs(x - anchorX) - maxDrift);
            int dz = Math.max(0, Math.abs(z - anchorZ) - maxDrift);
            return dy * 5.2D + (dx + dz) * 3.5D;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GoalAscendShaft)) return false;
            GoalAscendShaft that = (GoalAscendShaft) o;
            return targetY == that.targetY && anchorX == that.anchorX
                    && anchorZ == that.anchorZ && maxDrift == that.maxDrift;
        }

        @Override
        public int hashCode() {
            return (31 * (31 * (31 * targetY + anchorX) + anchorZ) + maxDrift) ^ 0x29A71B3D;
        }

        @Override
        public String toString() {
            return "GoalAscendShaft(y>=" + targetY + ",anchor=" + anchorX + "," + anchorZ + ")";
        }
    }
    private static final int MAX_MINING_TICKS_PER_BLOCK = 240;
    private static final int MAX_DROP_COLLECT_TICKS = 120;

    private final MiningManager manager;

    private volatile State state = State.IDLE;
    private VeinRoll activeVein;
    private GtnhOreSimMath.VeinDef selectedVeinType;
    private final Set<Long> visitedVeinCenters = new HashSet<>();

    private BlockPos3 miningTarget;
    private BlockPos3 dropTarget;
    private final TargetProgress layerProgress = new TargetProgress();
    private EntityItem pickupItem;
    private long nextDropScan;
    private final Map<Integer, Long> skippedDrops = new HashMap<>();
    private final Map<BlockPos3, Long> blockedPickups = new HashMap<>();
    private BlockPos3 activePrimaryTarget;
    private MiningApproach approach;
    private boolean approachIssued;
    private int consecutivePathFailsOnTarget;
    private VeinLayerCursor layers;
    private OrePocketSurvey survey;
    private MiningArea area;
    private VeinLayerCursor plannedRoute;
    private final Map<BlockPos3, String> deferredReasons = new HashMap<>();
    private String toolShortage;
    private boolean surveyed;
    private SwimToShore swim;
    private int miningDimension;
    private VeinSurveyCycle cycle;
    private Block originalBlock;
    private final FallingBlockWait fallingBlocks = new FallingBlockWait();
    private int settlingTicks;
    private int miningTicks;
    private float bestBlockDamage;
    private final Map<BlockPos3, Set<BlockPos3>> obscuredStands = new HashMap<>();
    private int dropCollectTicks;
    private int minedCount;
    private int packCooldown;
    private boolean triedFullPack;
    private String packReason = "";
    private String statusText = "";

    public OreMiningController(MiningManager manager) {
        this.manager = manager;
    }

    public boolean isActive() {
        return state != State.IDLE;
    }

    public String diagnosticContext() {
        String vein = activeVein == null ? "-" : activeVein.vein.displayName + " [" + activeVein.vein.internalName
                + "] center=(" + activeVein.centerBlockX() + "," + activeVein.centerBlockY() + "," + activeVein.centerBlockZ() + ")";
        return "state=" + state + " dim=" + miningDimension + " vein=" + vein + " focus=" + getOverlayFocus()
                + " target=" + miningTarget + " ore=" + activePrimaryTarget + " drops=" + dropTarget
                + " mined=" + minedCount + " miningTicks=" + miningTicks + " pathFailures=" + consecutivePathFailsOnTarget
                + " " + statusText;
    }

    private void logFailure(String reason) {
        var focus = getOverlayFocus();
        TaskManager.get().reportProblem(RtsI18n.zhEn("自动挖矿", "Mining"),
                statusText + (focus == null ? "" : " " + focus), reason);
        FailureLog.record(Minecraft.getMinecraft(), "挖矿", "target=" + getOverlayFocus(), reason, null,
                () -> "挖矿 " + diagnosticContext());
    }

    public boolean isActivelyBreakingBlock() {
        return state == State.MINING_BLOCK && miningTarget != null;
    }

    public State getState() {
        return state;
    }

    public VeinRoll getActiveVein() {
        return activeVein;
    }

    public BlockPos3 getMiningTarget() {
        return miningTarget;
    }

    public BlockPos3 getOverlayFocus() {
        if (!isActive() || activeVein == null) return null;
        if (swim != null && swim.destination() != null) return swim.destination();
        if (state == State.APPROACHING_VEIN && approach != null && approach.target != null) return approach.target;
        if (miningTarget != null) return miningTarget;
        if (state == State.COLLECTING_DROPS && dropTarget != null) return dropTarget;
        if (state == State.PATHING_TO_ORE && activePrimaryTarget != null) return activePrimaryTarget;
        return new BlockPos3(activeVein.centerBlockX(), activeVein.centerBlockY(), activeVein.centerBlockZ());
    }

    public int getMinedCount() {
        return minedCount;
    }

    public String getStatusText() {
        if (isActive() && swim == null && (state == State.APPROACHING_VEIN
                || state == State.PATHING_TO_ORE || state == State.COLLECTING_DROPS)) {
            BlockPos3 next = NavigationEngine.get().getNextWaypoint();
            if (next != null) return statusText + RtsI18n.zhEn(" · 下一步 ", " · Next step ") + next;
        }
        return (statusText == null || statusText.isEmpty()) ? RtsI18n.tr("gtnhrts.navigation.state.idle", "Idle") : statusText;
    }

    /** 针对指定的预测 GTNH 矿脉启动种子导引式自动挖矿。 */
    public boolean startMiningVein(VeinRoll vein, String ignoredSearchQuery) {
        if (vein == null || vein.vein == null) return false;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return false;

        // 列表可能在玩家点选前已经过期。先核对，避免取消现有任务后才发现矿种变了。
        vein = recheckTarget(mc.theWorld, vein);
        if (vein == null) {
            statusText = RtsI18n.zhEn("矿点已耗尽或与当前探测结果不符，请刷新矿脉列表。",
                    "Vein depleted or inconsistent with the latest survey. Refresh the vein list.");
            return false;
        }

        TaskManager.get().stopAll(false);
        com.gtnhrts.building.topdown.client.controller.ClientRtsController.get().setLocalCameraEnabled(false, false);
        this.minedCount = 0;
        packCooldown = 0;
        triedFullPack = false;
        packReason = "";
        this.activeVein = vein;
        swim = null;
        miningDimension = mc.theWorld.provider.dimensionId;
        layers = null;
        selectedVeinType = vein.vein;
        this.visitedVeinCenters.clear();
        obscuredStands.clear();
        this.miningTarget = null;
        this.dropTarget = null;
        pickupItem = null;
        nextDropScan = 0;
        skippedDrops.clear();
        blockedPickups.clear();
        this.activePrimaryTarget = null;
        resetApproach();
        this.consecutivePathFailsOnTarget = 0;
        this.miningTicks = 0;
        this.dropCollectTicks = 0;
        NavigationEngine.get().input().setMiningFreeLook(true);
        this.state = State.APPROACHING_VEIN;
        this.statusText = RtsI18n.trf("gtnhrts.miner.heading", "Heading to %s @(%d,%d,%d)",
                vein.vein.displayName, vein.centerBlockX(), vein.centerBlockY(), vein.centerBlockZ());

        TaskManager.sendChat(EnumChatFormatting.AQUA + RtsI18n.tr("chat.gtnhrts.oresim_prefix", "[RTS Mining]") + " " + statusText);
        return true;
    }

    public void stop(boolean notify) {
        boolean wasActive = (state != State.IDLE);
        if (wasActive) TaskManager.get().cancelPacking(Minecraft.getMinecraft());
        NavigationEngine.get().input().setMiningFreeLook(false);
        state = State.IDLE;
        approach = null;
        approachIssued = false;
        swim = null;
        layers = null;
        area = null;
        plannedRoute = null;
        deferredReasons.clear();
        survey = null;
        surveyed = false;
        activeVein = null;
        cycle = null;
        selectedVeinType = null;
        visitedVeinCenters.clear();
        obscuredStands.clear();
        activePrimaryTarget = null;
        miningTarget = null;
        dropTarget = null;
        pickupItem = null;
        skippedDrops.clear();
        blockedPickups.clear();
        miningTicks = 0;
        dropCollectTicks = 0;
        if (!wasActive) {
            return;
        }
        NavigationEngine.get().cancel();
        statusText = RtsI18n.trf("gtnhrts.miner.stopped", "Stopped (mined %d)", minedCount);
        if (notify) {
            TaskManager.sendChat(EnumChatFormatting.YELLOW + RtsI18n.trf("chat.gtnhrts.miner.stopped",
                    "[RTS Mining] Mining stopped. Total mined: %d", minedCount));
        }
    }

    public void tick(Minecraft mc) {
        if (state == State.IDLE) return;
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            stop(false);
            return;
        }
        EntityPlayerSP player = mc.thePlayer;
        World world = mc.theWorld;
        int dimId = world.provider != null ? world.provider.dimensionId : 0;

        if (dimId != miningDimension) {
            stop(false);
            return;
        }
        if (TaskManager.get().packingOres()) {
            statusText = TaskManager.get().getLastNotice();
            NavigationEngine.get().input().stopAll(mc);
            return;
        }
        if (activeVein == null) {
            if (!advanceToNextVein(mc)) {
                TaskManager.sendChat(EnumChatFormatting.YELLOW + RtsI18n.trf("chat.gtnhrts.miner.no_more_veins",
                        "[RTS Mining] No more matching veins nearby. Total mined: %d", minedCount));
                stop(false);
            }
            return;
        }


        // 0. 第 8 项功能：瞬时堵岩浆与防烫伤守卫 —— 每 tick 必须在挖矿或移动之前最优先运行！
        if (LavaSafetyPlugger.tryInstantPlugNearbyLava(mc, NavigationEngine.get().input())) {
            statusText = RtsI18n.tr("gtnhrts.miner.plugging_lava", "Plugging exposed lava...");
            return;
        }

        if (swim != null || (player.isInWater() && !player.capabilities.isFlying)) {
            NavigationEngine engine = NavigationEngine.get();
            if (swim == null) {
                engine.cancel();
                approachIssued = false;
                swim = new SwimToShore();
                miningTarget = null;
                pickupItem = null;
                state = layers == null ? State.APPROACHING_VEIN : State.PATHING_TO_ORE;
            }
            BlockPos3 shoreGoal = layers == null ? approach.target : layers.current();
            int shoreX = shoreGoal == null ? activeVein.centerBlockX() : shoreGoal.x;
            int shoreZ = shoreGoal == null ? activeVein.centerBlockZ() : shoreGoal.z;
            SwimToShore.Result result = swim.tick(mc, engine.input(), shoreX, shoreZ);
            if (result == SwimToShore.Result.BLOCKED) {
                if (layers == null && approach.target != null) {
                    swim = null;
                    rejectApproach();
                    return;
                }
                logFailure("附近没有可游到的出口");
                stop(false);
                statusText = RtsI18n.zhEn("附近没有可游到的出口，采矿已停止。", "No reachable exit from the water. Mining stopped.");
                TaskManager.sendChat(statusText);
            } else if (result == SwimToShore.Result.LANDED) {
                swim = null;
                if (layers == null) approach.onLand(InputOverrideHandler.getPlayerFeet(player));
                engine.input().stopAll(mc);
            } else {
                statusText = RtsI18n.zhEn("正在游向岸边 ", "Swimming toward shore ") + (swim.destination() == null ? "" : swim.destination());
            }
            return;
        }

        NavigationEngine engine = NavigationEngine.get();
        boolean noEmptySlot = isInventoryFull(player);
        // The player may be making space manually. Resume with the live inventory when done.
        if (noEmptySlot && !RtsConfig.continueMiningWhenFull
                && (mc.currentScreen != null || player.inventory.getItemStack() != null)) {
            engine.input().stopAll(mc);
            triedFullPack = false;
            statusText = RtsI18n.zhEn("背包已满，放下光标物品并关闭界面后自动装包",
                    "Inventory full. Clear the cursor and close the screen to resume packing");
            return;
        }
        if (packCooldown > 0) packCooldown--;
        if (!noEmptySlot) {
            triedFullPack = false;
            packReason = "";
        }
        if (state != State.COLLECTING_DROPS && (packCooldown == 0 || noEmptySlot && !triedFullPack)
                && com.gtnhrts.production.execution.ProductionInventory.freeSlots(mc) <= 2
                && packOre(mc, noEmptySlot)) return;
        boolean stopForInventory = noEmptySlot && !RtsConfig.continueMiningWhenFull;
        if (layers != null && layers.current() != null && state != State.COLLECTING_DROPS
                && (stopForInventory || (!engine.isBusy() && state != State.MINING_BLOCK
                        && !(activePrimaryTarget != null && engine.getState() == NavigationEngine.State.ARRIVED)))
                && startNearbyPickup(mc, world, noEmptySlot, stopForInventory)) {
            tickCollectDrops(mc, world);
            return;
        }
        if (stopForInventory && state != State.COLLECTING_DROPS) {
            String detail = packReason.isEmpty() ? "" : " · " + packReason;
            logFailure("背包已满，停止采矿" + detail);
            TaskManager.sendChat(EnumChatFormatting.GOLD + RtsI18n.trf("chat.gtnhrts.miner.inv_full",
                    "[RTS Mining] Inventory full! Stopping after %d ore(s).", minedCount) + detail);
            stop(false);
            return;
        }

        // 开路只需采石工具，真正开采时按矿石的采收等级重新检查。
        if (!isActivelyBreakingBlock()) ensureMiningToolInHotbar(mc, Blocks.stone, 0, false);

        // 1. 若当前正在挖掘触及范围内的目标方块，持续按住左键直至方块破损
        if (state == State.MINING_BLOCK && miningTarget != null) {
            tickMineCurrentBlock(mc, world, dimId);
            return;
        }

        // 2. 若刚挖碎矿石，正在就近收集周围掉落的矿石物品
        if (state == State.COLLECTING_DROPS) {
            tickCollectDrops(mc, world);
            return;
        }

        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(player);
        if (layers != null) {
            tickLayer(mc, world, feet, dimId);
            return;
        }
        if (!surveyed && (cycle.expanded() || approach.atEntrance())) {
            surveyOrePockets(mc, world, feet);
            return;
        }
        // 预测矿点可能还在视距外。赶路阶段不挖不垫，看到真实地形以后才选干燥入口。
        if (!surveyed && approach.target == null && !approach.digging()) {
            int x = activeVein.centerBlockX(), z = activeVein.centerBlockZ();
            if (!world.blockExists(x,64,z)) {
                if (approachIssued && engine.getState() == NavigationEngine.State.FAILED) {
                    stop(false);
                    statusText = RtsI18n.zhEn("未能到达矿区附近。", "Could not approach the vein.");
                    TaskManager.sendChat(statusText);
                    return;
                }
                if (!approachIssued || !engine.isBusy()) {
                    engine.setGoalAndPath(new Goals.GroundNear(x,z,8), false, false, true, true);
                    approachIssued = true;
                }
                statusText = RtsI18n.zhEnf("正在赶往矿区 (%d, %d)", "Travelling to vein (%d, %d)", x, z);
                return;
            }
            approachIssued = false;
        }
        if (approach.target == null && !selectApproach(world, feet)) return;
        if (approach.ready) {
            engine.cancel();
            openRoute();
            tickLayer(mc, world, feet, dimId);
            return;
        }

        BlockPos3 target = approach.target;
        if (feet.equals(target) && (player.onGround || player.isOnLadder() || player.capabilities.isFlying)) {
            engine.cancel();
            approach.arrived();
            approachIssued = false;
            statusText = RtsI18n.zhEn("已到达 ", "Reached ") + target;
            return;
        }
        boolean checkProgress = approach.leg == MiningApproach.Leg.DESCEND || !engine.isBusy();
        if ((approachIssued && engine.getState() == NavigationEngine.State.FAILED)
                || (checkProgress && approach.stalled(feet, engine.input().isForced(Input.CLICK_LEFT)
                        ? ((MixinPlayerControllerMP) mc.playerController).gtnhrts$getBlockDamage() : 0))) {
            if (approach.leg == MiningApproach.Leg.DESCEND) {
                engine.cancel();
                approachIssued = false;
                if (!approach.retryDescent(feet)) {
                    stopSurvey(RtsI18n.zhEn("连续下掘未取得进展，已停止采矿。", "No descent progress. Mining stopped."));
                }
                return;
            }
            if (approach.tryTunnel()) {
                engine.cancel();
                approachIssued = false;
                statusText = RtsI18n.zhEn("步行受阻，正在寻找掘进路线", "Walking route blocked; planning a tunnel");
                return;
            }
            rejectApproach();
            return;
        }
        if (!approachIssued || !engine.isBusy()) {
            Goal goal = onCurrentFloor(Goals.block(target));
            if (area != null && approach.leg == MiningApproach.Leg.DESCEND) {
                goal = area.withHeights(target.y, target.y).keepAboveFloor(goal);
            }
            engine.setGoalAndPath(goal, approach.digging(), false);
            approachIssued = true;
        }
        String verb;
        switch (approach.leg) {
            case ENTRY: verb = RtsI18n.zhEn("矿脉入口", "Vein entrance"); break;
            case ASCEND: verb = RtsI18n.zhEn("上掘", "Ascending"); break;
            default: verb = RtsI18n.zhEn("下掘", "Descending");
        }
        if (approach.tunnelBounds() != null) verb = RtsI18n.zhEn("掘进至", "Tunneling to");
        statusText = RtsI18n.zhEnf("%s %s（距目标 %d 格）", "%s %s (%d blocks)", verb, target, Math.round(feet.dist(target)));
    }

    private VeinRoll recheckTarget(World world, VeinRoll selected) {
        if (manager.isPredictionBlocked()) return null;
        if (!manager.hasSeed()) return selected;
        VeinRoll current = GtnhOreSimulator.predictVeinAtOreChunk(manager.getActiveSeed(),
                world.provider.dimensionId, GtnhOreSimulator.getDimensionName(world),
                selected.oreseedX, selected.oreseedZ, world);
        if (current == null || !selected.vein.internalName.equals(current.vein.internalName)) return null;
        return current;
    }

    private void surveyOrePockets(Minecraft mc, World world, BlockPos3 feet) {
        if (survey == null) {
            // 远处矿点在出发时可能尚未加载。到达后复核同种矿的实际高度，不自动改挖别的矿。
            if (!cycle.expanded()) {
                VeinRoll current = recheckTarget(world, activeVein);
                if (current == null) {
                    leavePocket(mc, RtsI18n.zhEn("矿点与到达后的探测结果不符，跳过该位置。",
                            "Survey changed on arrival. Skipping this location."));
                    return;
                }
                activeVein = current;
            }
            MiningArea predicted = new MiningArea(activeVein.veinWestX, activeVein.veinEastX,
                    activeVein.veinNorthZ, activeVein.veinSouthZ, activeVein.veinMinY - 1, activeVein.veinMinY + 7);
            boolean variableHeight = !GtnhOreSimulator.getDimensionPool(world,
                    GtnhOreSimulator.getDimensionName(world)).respectsHeights;
            survey = cycle.start(predicted, variableHeight);
        }
        statusText = (cycle.expanded() ? RtsI18n.zhEn("扩大范围复查目标矿 ", "Rechecking wider area ")
                : RtsI18n.zhEn("确认目标矿 ", "Checking target ore ")) + survey.count();
        if (!survey.scan(4096, (x, y, z) -> {
            if (GtnhOreSimulator.isSurveyChunkLoaded(world, x, z)) return isRegularVeinOre(world, x, y, z);
            if (survey.missing == null) survey.missing = new BlockPos3(x, y, z);
            return false;
        })) return;
        boolean expanded = cycle.expanded();
        VeinSurveyCycle.Decision decision = cycle.afterScan(survey.count(), survey.missing != null, minedCount);
        GtnhRtsMod.LOG.info("[OreMining] {} @({}, {}, {}) expanded={} targets={} mined={} missing={} decision={}",
                activeVein.vein.internalName, activeVein.centerBlockX(), activeVein.centerBlockY(),
                activeVein.centerBlockZ(), expanded, survey.count(), cycle.mined(minedCount), survey.missing, decision);
        switch (decision) {
            case EXPAND:
                survey = null;
                statusText = RtsI18n.zhEn("首次未找到目标矿，扩大范围复查", "No initial match, widening search");
                TaskManager.sendChat(statusText);
                return;
            case UNLOADED:
                stopSurvey(RtsI18n.zhEn("复查区块未加载，停止采矿 ", "Unloaded area, stopped at ") + survey.missing);
                return;
            case NO_PROGRESS:
                if (toolShortage != null) {
                    stopSurvey(toolShortage);
                    return;
                }
                stopSurvey(RtsI18n.zhEn("已发现目标矿但未确认采掘进展，已停止，保留当前矿点。",
                        "Target ore found but no confirmed progress. Stopped without marking the vein complete."));
                return;
            case COMPLETE:
            case EMPTY:
                finishPocket(mc, decision);
                return;
            case MINE:
                break;
        }
        NavigationEngine.get().cancel();
        surveyed = true;
        plannedRoute = survey.planRoute(feet);
        survey = null;
        // 矿石队列不含夹石，额外留出楼梯、站位和头部空间，避免单块矿的寻路范围只有一格。
        MiningArea ore = plannedRoute.bounds;
        area = new MiningArea(ore.west() - 3, ore.east() + 3, ore.north() - 3, ore.south() + 3,
                ore.bottom(), Math.min(254, ore.top() + 1));
        approachIssued = false;
        approach = new MiningApproach(area.west(), area.east(), area.north(), area.south(), area.top());
        BlockPos3 first = plannedRoute.current();
        boolean atWorkLevel = feet.y >= area.top() && feet.y <= area.top() + 1
                && area.contains(feet.x, area.top(), feet.z);
        if (atWorkLevel || (GtnhOreSimulator.isSurveyChunkLoaded(world, first.x, first.z)
                && canReachLayerBlock(mc, world, first, feet))) openRoute();
        else state = State.APPROACHING_VEIN;
        statusText = RtsI18n.zhEn("锁定目标矿 ", "Target ore locked at ") + plannedRoute.current();
    }

    private void stopSurvey(String reason) {
        logFailure(reason);
        stop(false);
        statusText = reason;
        TaskManager.sendChat(reason);
    }

    private void recheckPocket() {
        NavigationEngine.get().cancel();
        cycle.routeFinished();
        surveyed = false;
        layers = plannedRoute = null;
        area = null;
        activePrimaryTarget = null;
        deferredReasons.clear();
        obscuredStands.clear();
        approachIssued = false;
        state = State.APPROACHING_VEIN;
        statusText = RtsI18n.zhEn("正在复查本矿点的剩余目标矿", "Rechecking remaining target ore");
    }

    private MiningArea currentFace() {
        BlockPos3 target = layers == null ? null : layers.current();
        return target == null ? area : area.withHeights(target.y, target.y);
    }

    private Goal onCurrentFloor(Goal goal) {
        return area == null ? goal : currentFace().keepAboveFloor(goal);
    }

    private void openRoute() {
        layers = plannedRoute;
        state = State.PATHING_TO_ORE;
    }

    private void finishPocket(Minecraft mc, VeinSurveyCycle.Decision decision) {
        String reason = decision == VeinSurveyCycle.Decision.COMPLETE
                ? RtsI18n.zhEnf("本点采到 %d 块目标矿，复查未发现剩余目标矿。", "Mined %d here. No more target ore on recheck.",
                        cycle.mined(minedCount))
                : RtsI18n.zhEn("两次搜索都未发现目标普通矿，本轮跳过该预测点。",
                        "No matching regular ore in either scan. Skipping this prediction for this run.");
        leavePocket(mc, reason);
    }

    private void leavePocket(Minecraft mc, String reason) {
        NavigationEngine.get().cancel();
        TaskManager.sendChat(reason);
        visitedVeinCenters.add(GtnhOreSimMath.packChunkPos(activeVein.oreseedX, activeVein.oreseedZ));
        if (cycle.mined(minedCount) > 0 && packOre(mc, isInventoryFull(mc.thePlayer))) {
            activeVein = null;
            return;
        }
        if (!advanceToNextVein(mc)) {
            TaskManager.sendChat(RtsI18n.zhEnf("附近已无待检查的匹配矿点，共采到 %d 块目标矿。",
                    "No matching sites left nearby. Mined %d target ores.", minedCount));
            stop(false);
        }
    }

    private void resetApproach() {
        toolShortage = null;
        cycle = new VeinSurveyCycle(minedCount);
        area = null;
        plannedRoute = null;
        deferredReasons.clear();
        survey = null;
        surveyed = false;
        approachIssued = false;
        approach = new MiningApproach(activeVein.veinWestX, activeVein.veinEastX,
                activeVein.veinNorthZ, activeVein.veinSouthZ, activeVein.veinMinY + 8);
    }

    private void rejectApproach() {
        BlockPos3 failed = approach.entry != null ? approach.entry : approach.target;
        NavigationEngine.get().cancel();
        approach.reject();
        approachIssued = false;
        statusText = RtsI18n.zhEnf("路线 %s 受阻，正在另选入口", "Route %s blocked; selecting another entrance", failed);
        TaskManager.sendChat(statusText);
    }

    private boolean selectApproach(World world, BlockPos3 feet) {
        final boolean underground = world.provider.hasNoSky || feet.y + 2 < world.getTopSolidOrLiquidBlock(feet.x, feet.z);
        MiningApproach.Terrain terrain = new MiningApproach.Terrain() {
            public int travelY(int x, int z) {
                if (!world.blockExists(x, 64, z)) return -1;
                if (underground) {
                    for (int dy = 0; dy <= 8; dy++) {
                        if (dryStand(world, x, feet.y + dy, z)) return feet.y + dy;
                        if (dy > 0 && dryStand(world, x, feet.y - dy, z)) return feet.y - dy;
                    }
                    return -1;
                }
                int y = surfaceY(x,z);
                if (!dryStand(world, x, y, z)) return -1;
                Material floor = world.getBlock(x, y - 1, z).getMaterial();
                return floor == Material.wood || floor == Material.leaves ? -1 : y;
            }
            public int entranceY(int x, int z) {
                return dryEntranceY(x,travelY(x,z),z);
            }
            public int tunnelY(int x, int z) {
                if (feet.y > 0 && feet.y < 255 && usableShaftFloor(x,feet.y,z)) {
                    return dryEntranceY(x,feet.y,z);
                }
                return entranceY(x,z);
            }
            private int dryEntranceY(int x, int y, int z) {
                if (y < 1) return -1;
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (!world.blockExists(x+dx,y,z+dz)) return -1;
                        for (int dy=-1; dy<=1; dy++) {
                            if (world.getBlock(x+dx,y+dy,z+dz).getMaterial().isLiquid()) return -1;
                        }
                    }
                }
                return y;
            }
            public int surfaceY(int x, int z) {
                if (world.provider.hasNoSky || !world.blockExists(x,64,z)) return -1;
                return world.getTopSolidOrLiquidBlock(x,z);
            }
            public boolean usableShaftFloor(int x, int y, int z) {
                if (y < 1 || y > 254 || !world.blockExists(x,y,z) || !isSafeSolidSupport(world,x,y-1,z)) return false;
                for (int level = y - 1; level <= y + 1; level++) {
                    Block b = world.getBlock(x,level,z);
                    if (b.getMaterial().isLiquid() || InputOverrideHandler.isDangerousStandBlock(b)
                            || (b.hasTileEntity(world.getBlockMetadata(x,level,z))
                                    && !MinecraftWorldView.isBreakableOreBlock(b))
                            || (level >= y && b.getBlockHardness(world,x,level,z) < 0)) return false;
                }
                return true;
            }
        };
        if (approach.select(feet, terrain)) return true;
        if (approach.entry != null) {
            rejectApproach();
        } else {
            logFailure("已加载地形中没有可达的矿脉入口");
            stop(false);
            statusText = RtsI18n.zhEn("已加载地形中没有可达的矿脉入口，已停止采矿。", "No reachable vein entrance in loaded terrain; mining stopped.");
            TaskManager.sendChat(statusText);
        }
        return false;
    }

    private static boolean dryStand(World world, int x, int y, int z) {
        return y > 0 && y < 255 && !world.getBlock(x,y,z).getMaterial().isLiquid()
                && !world.getBlock(x,y+1,z).getMaterial().isLiquid()
                && InputOverrideHandler.isStandableTile(world,x,y,z);
    }


    public MiningArea pathBreakBounds(BlockPos3 feet) {
        if (layers == null && approach != null) {
            MiningArea tunnel = approach.tunnelBounds();
            if (tunnel != null) return tunnel;
            if (area != null && approach.digging() && approach.target != null) {
                return area.shaftBreakBounds(feet, approach.target);
            }
        }
        if (area == null) return null;
        MiningArea face = currentFace();
        int ceiling = Math.max(face.top(), feet.y) + 1;
        if (layers == null && approach.entry != null) ceiling = Math.max(ceiling, approach.entry.y + 1);
        return face.breakBounds(ceiling);
    }

    private void tickLayer(Minecraft mc, World world, BlockPos3 feet, int dimId) {
        NavigationEngine engine = NavigationEngine.get();
        // 按预算跳过已沿路挖掉或发生变化的目标。
        for (int i = 0; i < 128; i++) {
            BlockPos3 pos = layers.current();
            if (pos == null) {
                if (layers.blocked() != null) {
                    stopAtLayerBlock(layers.blocked());
                    return;
                }
                recheckPocket();
                return;
            }
            boolean loaded = GtnhOreSimulator.isSurveyChunkLoaded(world, pos.x, pos.z);
            boolean matches = loaded && isRegularVeinOre(world, pos.x, pos.y, pos.z);
            boolean sameTarget = pos.equals(activePrimaryTarget);
            // 一种矿挖不了时，先在原地检查下一个目标。换镐后按新背包重新判断。
            if (matches && !sameTarget && toolShortage != null
                    && ToolSet1710.getMiningHotbarSlot(mc.thePlayer, world, pos.x, pos.y, pos.z) < 0
                    && spareMiningTool(mc, world.getBlock(pos.x, pos.y, pos.z),
                            world.getBlockMetadata(pos.x, pos.y, pos.z), true) < 0) {
                layers.skip();
                if (i >= 7) return;
                continue;
            }
            if (matches && hasAdjacentLava(world, pos)) {
                deferLayerBlock(RtsI18n.zhEn("紧邻岩浆", "adjacent lava"));
                return;
            }
            // 已选定落脚点，沿执行器的完整路线走完。路上够得着目标或已有方块被挖开都不换路。
            if (sameTarget && engine.isBusy()) return;
            if (loaded && !matches) {
                if (pos.equals(activePrimaryTarget)) engine.cancel();
                layers.advance(false);
                continue;
            }
            boolean reachable = loaded && canReachLayerBlock(mc, world, pos, feet);
            if (!sameTarget) {
                engine.cancel();
                activePrimaryTarget = pos;
                layerProgress.reset();
                consecutivePathFailsOnTarget = 0;
                obscuredStands.clear();
            }
            if (reachable) {
                beginMining(world, pos);
                tickMineCurrentBlock(mc, world, dimId);
                return;
            }
            float damage = engine.input().isForced(Input.CLICK_LEFT)
                    ? ((MixinPlayerControllerMP) mc.playerController).gtnhrts$getBlockDamage() : 0;
            if (layerProgress.stalled(feet, pos, damage)) {
                deferApproach(RtsI18n.zhEn("接近目标时长时间没有进展", "no approach progress"));
                return;
            }
            if (sameTarget && engine.getState() == NavigationEngine.State.FAILED && ++consecutivePathFailsOnTarget >= 2) {
                deferApproach(RtsI18n.zhEn("两次寻路失败", "two failed paths"));
                return;
            }
            state = State.PATHING_TO_ORE;
            statusText = RtsI18n.zhEnf("前往采面 Y=%d %s", "Approaching layer Y=%d %s", pos.y, pos);
            engine.approach(onCurrentFloor(miningApproachGoal(world, pos, feet)), true, false);
            return;
        }
    }

    private boolean isRegularVeinOre(World world, int x, int y, int z) {
        Block block = world.getBlock(x,y,z);
        if (block == null || block == Blocks.air || block == Blocks.stone || block == Blocks.netherrack
                || block == Blocks.end_stone || block == Blocks.dirt || block == Blocks.gravel) return false;
        // GT 还注册了 BW、GT++ 和统一矿石适配器，不能按方块类名提前排除。
        try (OreInfo<IOreMaterial> info = OreManager.getOreInfo(block, world.getBlockMetadata(x, y, z))) {
            if (info == null || info.material == null || info.isSmall) return false;
            int id = info.material.getId();
            return id == activeVein.vein.primaryId || id == activeVein.vein.secondaryId
                    || id == activeVein.vein.betweenId || id == activeVein.vein.sporadicId;
        }
    }

    private boolean canReachLayerBlock(Minecraft mc, World world, BlockPos3 pos, BlockPos3 feet) {
        if (unsafeUnderFallingColumn(world, feet, pos)) return false;
        if (feet.distSq(pos) > 49 || (feet.down().equals(pos) && !isSafeSolidSupport(world, pos.x, pos.y - 1, pos.z))) return false;
        return InputOverrideHandler.findReachableBlockHit(mc, pos) != null;
    }

    private static boolean unsafeUnderFallingColumn(World world, BlockPos3 feet, BlockPos3 pos) {
        return feet.x == pos.x && feet.z == pos.z && pos.y > feet.y
                && world.getBlock(pos.x, pos.y + 1, pos.z) instanceof BlockFalling;
    }

    private void deferApproach(String reason) {
        var pos = layers.current();
        if (deferredReasons.containsKey(pos)) {
            NavigationEngine.get().cancel();
            FailureLog.event("跳过本轮不可达矿点 " + pos + " " + reason);
            layers.skip();
            miningTarget = activePrimaryTarget = null;
            state = State.PATHING_TO_ORE;
            return;
        }
        deferLayerBlock(reason);
    }

    private void deferLayerBlock(String reason) {
        NavigationEngine.get().cancel();
        BlockPos3 blocked = layers.current();
        FailureLog.event("暂缓开采 " + blocked + " " + reason);
        deferredReasons.put(blocked, reason);
        layers.defer();
        miningTarget = activePrimaryTarget = null;
        state = State.PATHING_TO_ORE;
        statusText = RtsI18n.zhEn("暂缓开采 ", "Deferring block ") + blocked;
        if (layers.blocked() != null) stopAtLayerBlock(layers.blocked());
    }

    private void stopAtLayerBlock(BlockPos3 pos) {
        String reason = deferredReasons.get(pos);
        logFailure("本层补挖后仍受阻 " + pos + " " + reason);
        stop(false);
        statusText = RtsI18n.zhEnf("本层补挖后仍受阻 %s（%s），已停止。", "Layer retry blocked at %s (%s); stopped.", pos, reason);
        TaskManager.sendChat(statusText);
    }

    private void beginMining(World world, BlockPos3 pos) {
        NavigationEngine.get().cancel();
        miningTarget = pos;
        FailureLog.event("开始挖掘 " + pos);
        originalBlock = world.getBlock(pos.x, pos.y, pos.z);
        fallingBlocks.reset();
        settlingTicks = 0;
        bestBlockDamage = 0;
        miningTicks = 0;
        state = State.MINING_BLOCK;
        statusText = RtsI18n.zhEnf("分层开采 Y=%d %s（已采矿 %d）", "Mining layer Y=%d %s (%d ore)", pos.y, pos, minedCount);
    }

    private void tickMineCurrentBlock(Minecraft mc, World world, int dimId) {
        BlockPos3 pos = miningTarget;
        if (!GtnhOreSimulator.isSurveyChunkLoaded(world, pos.x, pos.z)) {
            deferLayerBlock(RtsI18n.zhEn("区块未加载", "chunk unloaded"));
            return;
        }
        Block b = world.getBlock(pos.x, pos.y, pos.z);
        if (fallingBlocks.waiting(world, pos)) {
            NavigationEngine.get().input().stopAll(mc);
            statusText = RtsI18n.zhEn("等待沙砾或沙子落稳 ", "Waiting for falling blocks at ") + pos;
            if (++settlingTicks > 100) deferLayerBlock(RtsI18n.zhEn("沙砾或沙子未落稳", "falling blocks did not settle"));
            return;
        }
        if (settlingTicks > 0) {
            // 同种沙砾连续回填时，新的方块应从零计算挖掘进度。
            bestBlockDamage = 0;
            miningTicks = settlingTicks = 0;
        }
        boolean refilled = b instanceof BlockFalling && b != originalBlock;
        if (refilled || b == null || b.isAir(world, pos.x, pos.y, pos.z) || b.getMaterial().isLiquid()) {
            // beginMining 仅接受已核对的目标矿，落沙回填也只结算一次。
            layers.advance(true);
            toolShortage = null;
            manager.getTracker().markResolved(dimId, pos.x, pos.y, pos.z);
            minedCount++;
            miningTarget = null;
            miningTicks = 0;
            NavigationEngine.get().input().clearAllKeys();
            NavigationEngine.get().input().clearLookTarget();
            NavigationEngine.get().input().tick(mc, false);

            state = State.PATHING_TO_ORE;
            nextDropScan = 0;
            return;
        }

        float damage = ((MixinPlayerControllerMP) mc.playerController).gtnhrts$getBlockDamage();
        if (damage > bestBlockDamage) {
            bestBlockDamage = damage;
            miningTicks = 0;
        } else {
            miningTicks++;
        }
        if (!isRegularVeinOre(world, pos.x, pos.y, pos.z)) {
            NavigationEngine.get().input().stopAll(mc);
            layers.advance(false);
            miningTarget = activePrimaryTarget = null;
            state = State.PATHING_TO_ORE;
            return;
        }
        if (miningTicks > MAX_MINING_TICKS_PER_BLOCK || hasAdjacentLava(world, pos)) {
            if (hasAdjacentLava(world, pos)) deferLayerBlock(RtsI18n.zhEn("紧邻岩浆", "adjacent lava"));
            else deferApproach(RtsI18n.zhEn("挖掘进度超时", "mining progress timed out"));
            return;
        }

        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        boolean unsafeFloor = feet.x == pos.x && feet.z == pos.z && feet.y == pos.y + 1
                && !isSafeSolidSupport(world, pos.x, pos.y - 1, pos.z);
        AimHit aim = unsafeFloor || unsafeUnderFallingColumn(world, feet, pos) ? null : InputOverrideHandler.findReachableBlockHit(mc, pos);
        if (aim == null) {
            // 失去视线或超出触及距离 -> 发起紧凑寻路以挖开矿石的正交侧面
            miningTarget = null;
            miningTicks = 0;
            NavigationEngine.get().input().stopAll(mc);
            activePrimaryTarget = pos;
            NavigationEngine.get().approach(onCurrentFloor(miningApproachGoal(world, pos, feet)), true, false);
            state = State.PATHING_TO_ORE;
            return;
        }

        int bestSlot = ToolSet1710.getMiningHotbarSlot(mc.thePlayer, world, pos.x, pos.y, pos.z);
        if (bestSlot < 0 && ensureMiningToolInHotbar(mc, b, world.getBlockMetadata(pos.x, pos.y, pos.z), true)) {
            bestSlot = ToolSet1710.getMiningHotbarSlot(mc.thePlayer, world, pos.x, pos.y, pos.z);
        }
        if (bestSlot < 0) {
            NavigationEngine.get().input().stopAll(mc);
            toolShortage = missingToolReason(mc.thePlayer, world, pos);
            FailureLog.event("跳过当前工具无法开采的矿点 " + pos + " " + toolShortage);
            layers.skip();
            miningTarget = activePrimaryTarget = null;
            state = State.PATHING_TO_ORE;
            statusText = toolShortage;
            return;
        }
        if (mc.thePlayer.inventory.currentItem != bestSlot) {
            mc.thePlayer.inventory.currentItem = bestSlot;
            if (mc.playerController != null) {
                mc.playerController.updateController();
            }
        }
        InputOverrideHandler input = NavigationEngine.get().input();
        fallingBlocks.beforeBreak(world, pos);
        input.clearAllKeys();
        input.aimToMine(pos, aim, mc.thePlayer);
        input.tick(mc, true);
    }

    private boolean startNearbyPickup(Minecraft mc, World world, boolean noEmptySlot, boolean scanNow) {
        long now = world.getTotalWorldTime();
        if (!scanNow && now < nextDropScan) return false;
        nextDropScan = now + 10;
        skippedDrops.values().removeIf(until -> until <= now);
        blockedPickups.values().removeIf(until -> until <= now);
        EntityPlayerSP player = mc.thePlayer;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(player);
        AxisAlignedBB search = player.boundingBox.expand(8, 2, 8);
        @SuppressWarnings("unchecked")
        List<EntityItem> items = world.getEntitiesWithinAABB(EntityItem.class, search);
        EntityItem best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (EntityItem item : items) {
            if (item.isDead || skippedDrops.containsKey(item.getEntityId())
                    || !canPickUp(player, item, noEmptySlot)) continue;
            if (blockedPickups.containsKey(dropPosition(item))
                    && !player.boundingBox.expand(1, 0.5, 1).intersectsWith(item.boundingBox)) continue;
            double dx = item.posX - player.posX, dz = item.posZ - player.posZ;
            if (item.posY < currentFace().top() || dx * dx + dz * dz > 64 || Math.abs(item.posY - feet.y) > 2.5
                    || item.posX < area.west() - 1 || item.posX >= area.east() + 1
                    || item.posZ < area.north() - 1 || item.posZ >= area.south() + 1) continue;
            double dy = item.posY - feet.y;
            double score = dx * dx + dz * dz + dy * dy + (isCheapFillerDropStack(item.getEntityItem()) ? 4 : 0);
            if (score < bestScore) {
                best = item;
                bestScore = score;
            }
        }
        if (best == null) return false;
        NavigationEngine.get().cancel();
        miningTarget = activePrimaryTarget = dropTarget = null;
        pickupItem = best;
        dropCollectTicks = 0;
        state = State.COLLECTING_DROPS;
        return true;
    }

    private static boolean canPickUp(EntityPlayerSP player, EntityItem item, boolean noEmptySlot) {
        ItemStack stack = item.getEntityItem();
        if (stack == null || stack.stackSize <= 0 || item.delayBeforeCanPickup > 40) return false;
        String owner = item.func_145798_i();
        if (owner != null && item.lifespan - item.age > 200 && !owner.equals(player.getCommandSenderName())) return false;
        if (!noEmptySlot) return true;
        for (ItemStack slot : player.inventory.mainInventory) {
            if (slot != null && slot.isStackable() && slot.getItem() == stack.getItem()
                    && (!slot.getHasSubtypes() || slot.getItemDamage() == stack.getItemDamage())
                    && slot.stackSize < Math.min(slot.getMaxStackSize(), player.inventory.getInventoryStackLimit())
                    && ItemStack.areItemStackTagsEqual(slot, stack)) return true;
        }
        return false;
    }

    private static BlockPos3 dropPosition(EntityItem item) {
        return new BlockPos3((int) Math.floor(item.posX), (int) Math.floor(item.posY), (int) Math.floor(item.posZ));
    }

    private void tickCollectDrops(Minecraft mc, World world) {
        EntityItem item = pickupItem;
        NavigationEngine engine = NavigationEngine.get();
        boolean gone = item == null || item.isDead || world.getEntityByID(item.getEntityId()) != item;
        boolean belowLayer = !gone && item.posY < currentFace().top();
        if (gone || belowLayer || !canPickUp(mc.thePlayer, item, isInventoryFull(mc.thePlayer))
                || ++dropCollectTicks > MAX_DROP_COLLECT_TICKS) {
            if (!gone && !belowLayer) skippedDrops.put(item.getEntityId(), world.getTotalWorldTime() + 600);
            pickupItem = null;
            dropTarget = null;
            nextDropScan = 0;
            engine.cancel();
            state = State.PATHING_TO_ORE;
            return;
        }
        BlockPos3 itemPos = dropPosition(item);
        boolean moved = !itemPos.equals(dropTarget);
        dropTarget = itemPos;
        statusText = RtsI18n.zhEn("拾取 ", "Picking up ") + item.getEntityItem().getDisplayName() + " " + itemPos;
        if (mc.thePlayer.boundingBox.expand(1, 0.5, 1).intersectsWith(item.boundingBox)) {
            if (engine.isBusy()) engine.cancel();
            return;
        }
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (moved || engine.getState() == NavigationEngine.State.IDLE
                || engine.getState() == NavigationEngine.State.ARRIVED && !itemPos.equals(feet)) {
            var goal = Goals.pickup(itemPos, item.posX, item.posZ);
            // 已在邻格但实际碰撞箱仍未相交，最后一段走近掉落物。
            if (goal.isInGoal(feet)) goal = Goals.block(itemPos);
            engine.approach(onCurrentFloor(goal), false, false);
        } else if (engine.getState() == NavigationEngine.State.FAILED) {
            // 同一格常同时掉落十几份矿粉，短时间内只为这个位置寻路一次。
            blockedPickups.put(itemPos, world.getTotalWorldTime() + 100);
            dropCollectTicks = MAX_DROP_COLLECT_TICKS;
        }
    }

    private static boolean isCheapFillerDropStack(ItemStack st) {
        if (st == null || st.getItem() == null) return true;
        Item it = st.getItem();
        if (it instanceof ItemBlock) {
            Block blk = ((ItemBlock) it).field_150939_a;
            if (blk == Blocks.cobblestone
                    || blk == Blocks.stone
                    || blk == Blocks.dirt
                    || blk == Blocks.gravel
                    || blk == Blocks.netherrack) {
                return true;
            }
        }
        try {
            Object reg = Item.itemRegistry.getNameForObject(it);
            if (reg != null && MinerScoringPolicy.isIgnoredFillerDrop(reg.toString())) {
                return true;
            }
        } catch (Throwable ignored) {}
        String unloc = it.getUnlocalizedName(st);
        return unloc != null && MinerScoringPolicy.isIgnoredFillerDrop(unloc);
    }

    private Goal miningApproachGoal(World world, BlockPos3 ore, BlockPos3 feet) {
        // 调用前已经尝试直接挥镐。几何上足够近但无法命中时，从别的面靠近这块矿。
        if (MinerScoringPolicy.isInTightMineGoal(ore.x, ore.y, ore.z, feet.x, feet.y, feet.z)) {
            obscuredStands.computeIfAbsent(ore, key -> new HashSet<>()).add(feet);
        }
        return new GoalMineOre(ore.x, ore.y, ore.z, isSafeSolidSupport(world, ore.x, ore.y - 1, ore.z),
                obscuredStands.getOrDefault(ore, Collections.emptySet()), true);
    }

    private static boolean isSafeSolidSupport(World world, int x, int y, int z) {
        if (world == null || y < 1 || y > 254 || !world.blockExists(x, y, z)) return false;
        Block b = world.getBlock(x, y, z);
        if (b == null || b == Blocks.air) return false;
        Material m = b.getMaterial();
        return m != null && m.blocksMovement() && !m.isLiquid() && m != Material.fire;
    }

    private boolean advanceToNextVein(Minecraft mc) {
        if (selectedVeinType == null || !manager.hasSeed() || mc.theWorld == null || mc.thePlayer == null) return false;
        int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        String dimName = GtnhOreSimulator.getDimensionName(mc.theWorld);
        List<VeinSearchResult> results = GtnhOreSimulator.findNextMatchingVein(
                manager.getActiveSeed(), dimId, dimName,
                mc.thePlayer.posX, mc.thePlayer.posZ,
                64, selectedVeinType, visitedVeinCenters, mc.theWorld);

        for (VeinSearchResult r : results) {
            activeVein = r.roll;
            resetApproach();
            layers = null;
            obscuredStands.clear();
            activePrimaryTarget = null;
            consecutivePathFailsOnTarget = 0;
            dropTarget = null;
            pickupItem = null;
            nextDropScan = 0;
            skippedDrops.clear();
            state = State.APPROACHING_VEIN;
            statusText = RtsI18n.trf("gtnhrts.miner.next_vein", "Advancing to next %s (%dm)",
                    r.roll.vein.displayName, (int) r.distanceBlocks);
            TaskManager.sendChat(EnumChatFormatting.AQUA + RtsI18n.tr("chat.gtnhrts.oresim_prefix", "[RTS Mining]") + " " + statusText);
            return true;
        }
        return false;
    }

    static int spareTool(boolean checkedHotbar, java.util.function.IntPredicate eligible) {
        if (!checkedHotbar) for (int i = 0; i < 9; i++) if (eligible.test(i)) return -1;
        for (int i = 9; i < 36; i++) if (eligible.test(i)) return i;
        return -1;
    }

    private static String missingToolReason(EntityPlayerSP player, World world, BlockPos3 pos) {
        var req = GtnhToolMatcher.inspectBlockRequirement(world, pos);
        String required = req.requiredToolClass == null ? "" : req.requiredToolClass;
        String detail = "";
        for (var stack : player.inventory.mainInventory) {
            if (stack == null || !stack.hasTagCompound() || !stack.getTagCompound().hasKey("InfiTool")) continue;
            var classes = stack.getItem().getToolClasses(stack);
            if (!required.isEmpty() && classes != null && !classes.isEmpty() && !classes.contains(required)) continue;
            var tag = stack.getTagCompound().getCompoundTag("InfiTool");
            int remaining = tag.getInteger("TotalDurability") - tag.getInteger("Damage");
            int level = Math.max(tag.getInteger("HarvestLevel"), tag.getInteger("HarvestLevel2"));
            String reason = tag.getBoolean("Broken") ? RtsI18n.zhEn("已损坏", "broken")
                    : ToolSet1710.isBrokenOrNearBreaking(stack) ? RtsI18n.zhEn("耐久保留 ", "durability reserve ") + RtsConfig.toolMinDurability
                    : ToolSet1710.miningUse(stack) == ToolSet1710.MiningUse.REJECT ? RtsI18n.zhEn("范围工具", "area tool")
                    : level < req.requiredHarvestLevel ? RtsI18n.zhEn("等级不足", "level too low")
                    : RtsI18n.zhEn("当前无法单格采收", "cannot harvest this block singly");
            String info = stack.getDisplayName() + RtsI18n.zhEnf(" 等级 %d 耐久 %d/%d · ", " level %d durability %d/%d · ",
                    level, remaining, tag.getInteger("TotalDurability")) + reason;
            FailureLog.event(info);
            if (detail.isEmpty()) detail = " · " + info;
        }
        return RtsI18n.zhEn("剩余矿石需要单格工具 ", "Remaining ore needs a single-block tool ")
                + required + (req.requiredHarvestLevel >= 0 ? " " + req.requiredHarvestLevel : "") + detail;
    }

    private static int spareMiningTool(Minecraft mc, Block block, int meta, boolean checkedHotbar) {
        var player = mc.thePlayer;
        return spareTool(checkedHotbar, i -> {
            ItemStack stack = player.inventory.mainInventory[i];
            return stack != null && !(stack.getItem() instanceof net.minecraft.item.ItemSword)
                    && (i < 9 || !AutomationHotbar.locked(mc, i))
                    && !ToolSet1710.isBrokenOrNearBreaking(stack)
                    && ToolSet1710.miningUse(stack) != ToolSet1710.MiningUse.REJECT
                    && ToolSet1710.canStackHarvestBlock(block, meta, stack);
        });
    }

    private static boolean ensureMiningToolInHotbar(Minecraft mc, Block block, int meta, boolean checkedHotbar) {
        if (block == null || !AutomationHotbar.ready(mc)) return false;
        var player = mc.thePlayer;
        int main = spareMiningTool(mc, block, meta, checkedHotbar);
        if (main < 0) return false;
        int hotbar = AutomationHotbar.destination(mc);
        if (!AutomationHotbar.swap(mc, main, hotbar)) return false;
        player.inventory.currentItem = hotbar;
        mc.playerController.updateController();
        return true;
    }

    private static boolean hasAdjacentLava(World world, BlockPos3 pos) {
        return LavaSafetyPlugger.hasAdjacentLava(world, pos);
    }

    public void packingFinished(String reason) {
        packReason = reason;
    }

    private boolean packOre(Minecraft mc, boolean full) {
        if (mc.currentScreen != null || mc.thePlayer.inventory.getItemStack() != null) {
            packReason = RtsI18n.zhEn("请放下手中物品并关闭界面", "Clear the cursor and close the screen");
            return false;
        }
        packCooldown = 40;
        triedFullPack = full;
        var carried = com.gtnhrts.compat.BackpackStorageBridge.scanPlayerBackpacks(mc.thePlayer);
        var bags = com.gtnhrts.compat.BackpackStorageBridge.available(carried, com.gtnhrts.world.BackpackRules.MINE);
        if (bags.isEmpty()) {
            packReason = carried.isEmpty() ? RtsI18n.zhEn("未识别到随身背包", "No backpack detected")
                    : RtsI18n.zhEn("没有可供挖矿使用的背包，请检查背包设置", "No eligible mining pack. Check backpack settings");
            return false;
        }
        if (com.gtnhrts.production.execution.ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)
                .stream().noneMatch(com.gtnhrts.production.execution.actions.BackpackTask::ore)) {
            packReason = RtsI18n.zhEn("主背包中没有可装入的矿物", "No packable ore in inventory");
            return false;
        }
        if (!TaskManager.get().startOrePacking(bags)) {
            packReason = RtsI18n.zhEn("正在操作其他容器", "Another container is in use");
            return false;
        }
        packReason = "";
        NavigationEngine.get().input().stopAll(mc);
        statusText = RtsI18n.zhEn("正在把矿物装入随身背包", "Packing ore into backpacks");
        return true;
    }

    private static boolean isInventoryFull(EntityPlayerSP player) {
        for (int i = 0; i < 36; i++) {
            if (player.inventory.mainInventory[i] == null) return false;
        }
        return true;
    }
}
