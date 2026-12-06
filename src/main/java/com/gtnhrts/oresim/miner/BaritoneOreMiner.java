package com.gtnhrts.oresim.miner;

import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goal;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.baritone.control.InputOverrideHandler.AimHit;
import com.gtnhrts.baritone.control.InputOverrideHandler.Input;
import com.gtnhrts.baritone.world.ToolSet1710;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.oresim.GtnhOreSimulator;
import com.gtnhrts.oresim.GtnhOreSimulator.VeinSearchResult;
import com.gtnhrts.oresim.MinedOreTracker;
import com.gtnhrts.oresim.OreSimManager;
import com.gtnhrts.oresim.math.GtnhOreSimMath;
import com.gtnhrts.oresim.math.GtnhOreSimMath.PredictedOre;
import com.gtnhrts.oresim.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.oresim.math.GtnhOreSimMath.VeinRoll;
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
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 面向 GTNH 2.9.0 的种子导引式 Baritone 自动挖矿机，参考 {@code oHfok/oresim} 的 {@code OreMineProcess} 设计。
 *
 * <p>将精确的 GTNH OreSim 预测矿石坐标与实时暴露矿石检测相结合，借助 {@link BaritoneEngine}
 * （{@code allowBreak = true}）直接掘进至地下深埋预测矿脉，自动切换快捷栏最优工具采集匹配的 GT 矿石、
 * 拾取掉落物，并在当前矿脉采尽后自动无缝衔接至下一个最近的同类矿脉。
 */
public final class BaritoneOreMiner {
    public enum State {
        IDLE,
        APPROACHING_VEIN,
        MINING_BLOCK,
        PATHING_TO_ORE,
        COLLECTING_DROPS
    }

    /**
     * 针对深埋矿石的紧凑正交/垂直挖掘目标点约束，防止 {@code BaritoneEngine}（{@code allowBreak = true}）
     * 在隔着一整面未挖通实心石墙、距离目标还有 2 格时就提前宣告 {@code ARRIVED}。
     */
    public static final class GoalMineOre implements Goal {
        public final int x;
        public final int y;
        public final int z;

        public GoalMineOre(BlockPos3 pos) {
            this(pos.x, pos.y, pos.z);
        }

        public GoalMineOre(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public boolean isInGoal(int px, int py, int pz) {
            return MinerScoringPolicy.isInTightMineGoal(this.x, this.y, this.z, px, py, pz);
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
            return x == that.x && y == that.y && z == that.z;
        }

        @Override
        public int hashCode() {
            return (31 * (31 * x + y) + z) ^ 0x6B43A917;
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
         * 紧凑挖掘到位检查：要求水平正交相邻（{@code |dx| + |dz| == 1 && dy in [-1, 1]}）
         * 或垂直正上下方相邻（{@code dx == 0 && dz == 0 && (dy == -2 || dy == 1)}），
         * 确保深埋矿石方块至少有一个表面直接暴露在玩家 2 格高的已挖空身体空间旁。
         */
        public static boolean isInTightMineGoal(int oreX, int oreY, int oreZ, int px, int py, int pz) {
            int dx = px - oreX;
            int dy = py - oreY;
            int dz = pz - oreZ;
            int card = Math.abs(dx) + Math.abs(dz);
            return (card == 1 && dy >= -1 && dy <= 1)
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
    private static final int MAX_COMPOSITE_TARGETS = 16;
    private static final int MAX_MINING_TICKS_PER_BLOCK = 240;
    private static final int MAX_DROP_COLLECT_TICKS = 45;
    private static final int REPATH_INTERVAL_TICKS = 40;

    private final OreSimManager manager;

    private volatile State state = State.IDLE;
    private VeinRoll activeVein;
    private String searchQuery = "";
    private final Set<Integer> wantedMaterialIds = new HashSet<>();
    private final Set<Long> exhaustedVeinCenters = new HashSet<>();

    private BlockPos3 miningTarget;
    private BlockPos3 lastMinedPos;
    private BlockPos3 dropOriginPos;
    private BlockPos3 activePrimaryTarget;
    private BlockPos3 cachedDryShaftEntry;
    private long cachedDryShaftVeinKey = Long.MIN_VALUE;
    private BlockPos3 lastStallFeet;
    private int stallTicks;
    private int consecutivePathFailsOnTarget;
    private int miningTicks;
    private BlockPos3 dropTarget;
    private int dropCollectTicks;
    private int repathCooldown;
    private int minedCount;
    private String statusText = "";

    public BaritoneOreMiner(OreSimManager manager) {
        this.manager = manager;
    }

    public boolean isActive() {
        return state != State.IDLE;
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

    public int getMinedCount() {
        return minedCount;
    }

    public String getStatusText() {
        return (statusText == null || statusText.isEmpty()) ? RtsI18n.tr("gtnhrts.baritone.state.idle", "Idle") : statusText;
    }

    /** 针对指定的预测 GTNH 矿脉启动种子导引式自动挖矿。 */
    public boolean startMiningVein(VeinRoll vein, String fallbackQuery) {
        if (vein == null || vein.vein == null) return false;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return false;

        TaskManager.get().stopAll(false);
        this.activeVein = vein;
        this.searchQuery = fallbackQuery != null ? fallbackQuery : vein.vein.internalName;
        this.wantedMaterialIds.clear();
        populateWantedMaterials(vein.vein);
        this.exhaustedVeinCenters.clear();
        this.miningTarget = null;
        this.lastMinedPos = null;
        this.dropOriginPos = null;
        this.activePrimaryTarget = null;
        this.cachedDryShaftEntry = null;
        this.cachedDryShaftVeinKey = Long.MIN_VALUE;
        this.lastStallFeet = null;
        this.stallTicks = 0;
        this.consecutivePathFailsOnTarget = 0;
        this.miningTicks = 0;
        this.dropTarget = null;
        this.dropCollectTicks = 0;
        this.repathCooldown = 0;
        this.minedCount = 0;
        this.state = State.APPROACHING_VEIN;
        this.statusText = RtsI18n.trf("gtnhrts.miner.heading", "Heading to %s @(%d,%d,%d)",
                vein.vein.displayName, vein.centerBlockX(), vein.centerBlockY(), vein.centerBlockZ());

        TaskManager.sendChat(EnumChatFormatting.AQUA + RtsI18n.tr("chat.gtnhrts.oresim_prefix", "[OreSim-Baritone] ") + statusText);
        return true;
    }

    public void stop(boolean notify) {
        if (state == State.IDLE) return;
        state = State.IDLE;
        activeVein = null;
        miningTarget = null;
        lastMinedPos = null;
        dropOriginPos = null;
        dropTarget = null;
        miningTicks = 0;
        dropCollectTicks = 0;
        BaritoneEngine.get().cancel();
        statusText = RtsI18n.trf("gtnhrts.miner.stopped", "Stopped (mined %d)", minedCount);
        if (notify) {
            TaskManager.sendChat(EnumChatFormatting.YELLOW + RtsI18n.trf("chat.gtnhrts.miner.stopped",
                    "[OreSim-Baritone] Mining stopped. Total mined: %d", minedCount));
        }
    }

    private void populateWantedMaterials(VeinDef v) {
        if (v.primaryId >= 0) wantedMaterialIds.add(v.primaryId);
        if (v.secondaryId >= 0) wantedMaterialIds.add(v.secondaryId);
        if (v.betweenId >= 0) wantedMaterialIds.add(v.betweenId);
        if (v.sporadicId >= 0) wantedMaterialIds.add(v.sporadicId);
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

        if (isInventoryFull(player)) {
            statusText = RtsI18n.trf("gtnhrts.miner.inv_full", "Inventory full (mined %d)", minedCount);
            TaskManager.sendChat(EnumChatFormatting.GOLD + RtsI18n.trf("chat.gtnhrts.miner.inv_full",
                    "[OreSim-Baritone] Inventory full! Stopping after %d ore(s).", minedCount));
            stop(false);
            return;
        }

        if (activeVein == null) {
            if (!advanceToNextVein(mc)) {
                TaskManager.sendChat(EnumChatFormatting.YELLOW + RtsI18n.trf("chat.gtnhrts.miner.no_more_veins",
                        "[OreSim-Baritone] No more matching veins nearby. Total mined: %d", minedCount));
                stop(false);
            }
            return;
        }

        if (repathCooldown > 0) repathCooldown--;

        // 0. 第 8 项功能：瞬时堵岩浆与防烫伤守卫 —— 每 tick 必须在挖矿或移动之前最优先运行！
        if (LavaSafetyPlugger.tryInstantPlugNearbyLava(mc, BaritoneEngine.get().input())) {
            statusText = RtsI18n.tr("gtnhrts.miner.plugging_lava", "Plugging exposed lava...");
            return;
        }

        // 若快捷栏中没有可用的镐或电钻，确保自动将主背包（槽位 9..35）中的可用挖掘工具换入快捷栏
        ensureMiningPickaxeInHotbar(mc, world);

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

        // 3. 顺手立即采集触及范围内任何已暴露出来的所需 GT 矿石！
        BlockPos3 reachableOre = findReachableWantedOre(mc, world);
        if (reachableOre != null) {
            BaritoneEngine.get().cancel();
            miningTarget = reachableOre;
            miningTicks = 0;
            state = State.MINING_BLOCK;
            statusText = RtsI18n.trf("gtnhrts.miner.mining_block", "Mining %s ore @%s (mined %d)",
                    activeVein.vein.displayName, reachableOre, minedCount);
            tickMineCurrentBlock(mc, world, dimId);
            return;
        }

        // 4. 否则检查 Baritone 是否需要分配新目标（或当前目标已完成/失败）
        BaritoneEngine engine = BaritoneEngine.get();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(player);

        // 防卡死看门狗：仅当 Baritone 未处于挥镐破岩状态时才累加停滞 tick 计数！
        boolean baritoneBreaking = engine.input().isForced(InputOverrideHandler.Input.CLICK_LEFT);
        if (!baritoneBreaking && feet.equals(lastStallFeet)) {
            stallTicks++;
            if (stallTicks >= 110) {
                stallTicks = 0;
                if (activePrimaryTarget != null) {
                    manager.getTracker().markResolved(dimId,
                            activePrimaryTarget.x, activePrimaryTarget.y, activePrimaryTarget.z);
                    activePrimaryTarget = null;
                }
                engine.cancel();
                repathCooldown = 0;
            }
        } else {
            lastStallFeet = feet;
            stallTicks = 0;
        }

        if (engine.getState() == BaritoneEngine.State.FAILED && activePrimaryTarget != null) {
            consecutivePathFailsOnTarget++;
            if (consecutivePathFailsOnTarget >= 2) {
                manager.getTracker().markResolved(dimId,
                        activePrimaryTarget.x, activePrimaryTarget.y, activePrimaryTarget.z);
                activePrimaryTarget = null;
                consecutivePathFailsOnTarget = 0;
                repathCooldown = 0;
            }
        }

        if (engine.isBusy() && repathCooldown > 0) {
            // 仍在积极向目标点打洞或行走中
            return;
        }

        // 检查与当前矿脉的距离及安全下井路线（妥善处理深层 Y 竖井及地表河流/湖泊/海洋绕行！）
        int tx = activeVein.centerBlockX();
        int tz = activeVein.centerBlockZ();
        int rawVeinY = Math.max(6, Math.min(240, activeVein.centerBlockY()));
        int lowestWaterY = findLowestWaterAboveVein(world, tx, tz, rawVeinY, feet);
        int safeApproachY = ShaftEntryPolicy.computeSafeApproachY(rawVeinY, lowestWaterY);
        int distToVein = distanceToVeinBounds(feet, activeVein);
        boolean needsVerticalShaft = (feet.y - safeApproachY) > ShaftEntryPolicy.DESCENT_STAGE_DROP;
        boolean needsUpwardShaft = (safeApproachY - feet.y) > ShaftEntryPolicy.DESCENT_STAGE_DROP;

        if (distToVein > 22 || needsVerticalShaft || needsUpwardShaft || player.isInWater()) {
            state = State.APPROACHING_VEIN;
            long veinKey = GtnhOreSimMath.packChunkPos(activeVein.oreseedX, activeVein.oreseedZ);
            if (cachedDryShaftVeinKey != veinKey || cachedDryShaftEntry == null) {
                cachedDryShaftVeinKey = veinKey;
                cachedDryShaftEntry = resolveDryShaftEntry(world, tx, tz, safeApproachY, feet);
            }

            // 步骤 A：仅当仍在地表/近地表（或水中）时，先步行前往干燥的 3x3 岸边下井入口！
            if (cachedDryShaftEntry != null && (player.isInWater()
                    || (feet.y >= cachedDryShaftEntry.y - 2
                            && feet.y > safeApproachY + 10
                            && horizontalBlockDist(feet.x, feet.z, cachedDryShaftEntry.x, cachedDryShaftEntry.z) > 6))) {
                statusText = RtsI18n.zhEnf("前往矿脉 %s (%dm, Y=%d)", "Traveling to %s (%dm, Y=%d)",
                        activeVein.vein.displayName, distToVein, safeApproachY);
                if (!engine.isBusy()) {
                    // 沿地表步行至干燥岸边入口，期间严禁水下挖掘
                    engine.setGoalAndPath(Goals.near(
                            cachedDryShaftEntry.x, cachedDryShaftEntry.y, cachedDryShaftEntry.z, 2),
                            !player.isInWater(), false);
                    repathCooldown = REPATH_INTERVAL_TICKS;
                }
                return;
            }

            // 步骤 B：朝任意干燥方向按每级 8 格分段阶梯式下挖至 safeApproachY！
            if (needsVerticalShaft) {
                int stepY = ShaftEntryPolicy.computeNextDescentStepY(feet.y, safeApproachY);
                int guideX = cachedDryShaftEntry != null ? cachedDryShaftEntry.x : feet.x;
                int guideZ = cachedDryShaftEntry != null ? cachedDryShaftEntry.z : feet.z;
                statusText = RtsI18n.zhEnf("下井掘进 %s (Y=%d -> %d)", "Descending to %s (Y=%d -> %d)",
                        activeVein.vein.displayName, feet.y, safeApproachY);
                if (!engine.isBusy()) {
                    engine.setGoalAndPath(new GoalDescendShaft(stepY, guideX, guideZ, 30), true, false);
                    repathCooldown = 30;
                }
                return;
            }

            // 步骤 B2：当玩家初始深度比 safeApproachY 更深时，按每级 8 格分段阶梯式向上掘进！
            if (needsUpwardShaft) {
                int stepUpY = Math.min(safeApproachY, feet.y + ShaftEntryPolicy.DESCENT_STAGE_DROP);
                statusText = RtsI18n.zhEnf("上行掘进 %s (Y=%d -> %d)", "Ascending to %s (Y=%d -> %d)",
                        activeVein.vein.displayName, feet.y, safeApproachY);
                if (!engine.isBusy()) {
                    engine.setGoalAndPath(new GoalAscendShaft(stepUpY, feet.x, feet.z, 30), true, true);
                    repathCooldown = 30;
                }
                return;
            }

            // 步骤 C：已到达目标安全深度 -> 严格在海床/河床岩层下方水平掘进切入矿脉
            statusText = RtsI18n.trf("gtnhrts.miner.traveling", "Traveling to %s (%dm, Y=%d)",
                    activeVein.vein.displayName, distToVein, safeApproachY);
            if (!engine.isBusy()) {
                int stepHorizX = feet.x + clampStep(tx - feet.x, 16);
                int stepHorizZ = feet.z + clampStep(tz - feet.z, 16);
                engine.setGoalAndPath(Goals.near(stepHorizX, safeApproachY, stepHorizZ, 4), true, false);
                repathCooldown = REPATH_INTERVAL_TICKS;
            }
            return;
        }

        // 5. 已进入或靠近矿脉内部：通过 MinerScoringPolicy 汇总暴露矿石与 OreSim 预测矿石坐标！
        List<BlockPos3> targets = collectNearestOreTargets(world, dimId, feet);
        if (targets.isEmpty()) {
            // 当前矿脉已采尽！自动转场前往下一个最近的同类型矿脉
            exhaustedVeinCenters.add(GtnhOreSimMath.packChunkPos(activeVein.oreseedX, activeVein.oreseedZ));
            if (!advanceToNextVein(mc)) {
                TaskManager.sendChat(EnumChatFormatting.GREEN + RtsI18n.trf("chat.gtnhrts.miner.vein_complete",
                        "[OreSim-Baritone] Vein complete! Total mined: %d", minedCount));
                stop(false);
            }
            return;
        }

        // 使用紧凑正交/垂直挖掘目标构建 GoalComposite，防止 Baritone 隔着石墙提前停下
        List<Goal> goals = new ArrayList<>(Math.min(MAX_COMPOSITE_TARGETS, targets.size()));
        for (int i = 0; i < Math.min(MAX_COMPOSITE_TARGETS, targets.size()); i++) {
            BlockPos3 p = targets.get(i);
            if (feet.x == p.x && feet.z == p.z && feet.y == p.y + 1 && !isSafeSolidSupport(world, p.x, p.y - 1, p.z)) {
                goals.add(new Goals.GoalAdjacentBlock(p));
            } else {
                goals.add(MinerScoringPolicy.createTightMineGoal(p));
            }
        }

        state = State.PATHING_TO_ORE;
        BlockPos3 best = targets.get(0);
        if (!best.equals(activePrimaryTarget)) {
            activePrimaryTarget = best;
            consecutivePathFailsOnTarget = 0;
        }
        int d = (int) Math.round(Math.sqrt(best.distSq(feet)));
        statusText = RtsI18n.trf("gtnhrts.miner.tunneling", "Tunneling to %s (%dm, mined %d)",
                activeVein.vein.displayName, d, minedCount);
        engine.setGoalAndPath(Goals.composite(goals), true, false);
        repathCooldown = REPATH_INTERVAL_TICKS;
    }

    private void tickMineCurrentBlock(Minecraft mc, World world, int dimId) {
        BlockPos3 pos = miningTarget;
        Block b = world.getBlock(pos.x, pos.y, pos.z);
        if (b == null || b == Blocks.air || b.getMaterial().isLiquid()) {
            // 成功挖掉矿石方块！
            manager.getTracker().markResolved(dimId, pos.x, pos.y, pos.z);
            minedCount++;
            lastMinedPos = pos;
            miningTarget = null;
            miningTicks = 0;
            BaritoneEngine.get().input().clearAllKeys();
            BaritoneEngine.get().input().clearLookTarget();
            BaritoneEngine.get().input().tick(mc, false);

            // 短暂切换至以刚挖碎矿石为中心（2.5m 半径）的精准掉落物拾取阶段，忽略巷道圆石废料！
            EntityItem nearDrop = findNearestValuableDropAround(world, pos, MinerScoringPolicy.POST_BREAK_DROP_RADIUS);
            if (nearDrop != null) {
                dropOriginPos = pos;
                dropTarget = new BlockPos3(
                        (int) Math.floor(nearDrop.posX),
                        (int) Math.floor(nearDrop.posY + 0.125D),
                        (int) Math.floor(nearDrop.posZ));
                dropCollectTicks = 0;
                state = State.COLLECTING_DROPS;
                Goal dropGoal = Goals.near(dropTarget.x, dropTarget.y, dropTarget.z, 1);
                BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                if (!dropGoal.isInGoal(feet.x, feet.y, feet.z)) {
                    BaritoneEngine.get().setGoalAndPath(dropGoal, false, false);
                }
            } else {
                dropOriginPos = null;
                state = State.PATHING_TO_ORE;
                repathCooldown = 0;
            }
            return;
        }

        miningTicks++;
        if (miningTicks > MAX_MINING_TICKS_PER_BLOCK || hasAdjacentLava(world, pos)) {
            manager.getTracker().markResolved(dimId, pos.x, pos.y, pos.z);
            miningTarget = null;
            miningTicks = 0;
            BaritoneEngine.get().input().stopAll(mc);
            state = State.PATHING_TO_ORE;
            repathCooldown = 0;
            return;
        }

        AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, pos);
        if (aim == null) {
            // 失去视线或超出触及距离 -> 发起紧凑寻路以挖开矿石的正交侧面
            miningTarget = null;
            miningTicks = 0;
            BaritoneEngine.get().input().clearAllKeys();
            BaritoneEngine.get().setGoalAndPath(MinerScoringPolicy.createTightMineGoal(pos), true, false);
            state = State.PATHING_TO_ORE;
            repathCooldown = 15;
            return;
        }

        int bestSlot = ToolSet1710.getBestHotbarSlot(mc.thePlayer, world, pos.x, pos.y, pos.z);
        if (mc.thePlayer.inventory.currentItem != bestSlot) {
            mc.thePlayer.inventory.currentItem = bestSlot;
            if (mc.playerController != null) {
                mc.playerController.updateController();
            }
        }
        InputOverrideHandler input = BaritoneEngine.get().input();
        input.clearAllKeys();
        input.setLookTarget(aim.rotation, false);
        input.setInput(Input.CLICK_LEFT, true);
        input.tick(mc, true);
    }

    private void tickCollectDrops(Minecraft mc, World world) {
        dropCollectTicks++;
        BlockPos3 center = dropOriginPos != null ? dropOriginPos : InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        EntityItem item = findNearestValuableDropAround(world, center, MinerScoringPolicy.POST_BREAK_DROP_RADIUS);
        if (item == null || dropCollectTicks > MAX_DROP_COLLECT_TICKS) {
            dropTarget = null;
            dropOriginPos = null;
            dropCollectTicks = 0;
            BaritoneEngine.get().cancel();
            state = State.PATHING_TO_ORE;
            repathCooldown = 0;
            return;
        }
        statusText = RtsI18n.trf("gtnhrts.miner.collecting_drop", "Collecting ore drop (mined %d)", minedCount);
        if (!BaritoneEngine.get().isBusy()) {
            BlockPos3 p = new BlockPos3(
                    (int) Math.floor(item.posX),
                    (int) Math.floor(item.posY + 0.125D),
                    (int) Math.floor(item.posZ));
            Goal dropGoal = Goals.near(p.x, p.y, p.z, 1);
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            if (!dropGoal.isInGoal(feet.x, feet.y, feet.z)) {
                BaritoneEngine.get().setGoalAndPath(dropGoal, false, false);
            }
        }
    }

    private static EntityItem findNearestValuableDropAround(World world, BlockPos3 center, double radius) {
        if (world == null || center == null) return null;
        double cx = center.x + 0.5D;
        double cy = center.y + 0.5D;
        double cz = center.z + 0.5D;
        double maxDistSq = radius * radius;
        AxisAlignedBB box = AxisAlignedBB.getBoundingBox(
                cx - radius, cy - radius, cz - radius,
                cx + radius, cy + radius, cz + radius);
        @SuppressWarnings("unchecked")
        List<EntityItem> items = world.getEntitiesWithinAABB(EntityItem.class, box);
        EntityItem best = null;
        double bestDist = Double.MAX_VALUE;
        for (EntityItem ei : items) {
            if (ei == null || ei.isDead) continue;
            ItemStack st = ei.getEntityItem();
            if (st == null || st.stackSize <= 0 || isCheapFillerDropStack(st)) continue;
            double dx = ei.posX - cx;
            double dy = ei.posY - cy;
            double dz = ei.posZ - cz;
            double d = dx * dx + dy * dy + dz * dz;
            if (d <= maxDistSq && d < bestDist) {
                bestDist = d;
                best = ei;
            }
        }
        return best;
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

    /** 查找最近的可触及目标 GT 矿石（优先 {@code lastMinedPos} 周围的活跃矿窝，严禁挖穿脚下悬空洞穴或岩浆）。 */
    private BlockPos3 findReachableWantedOre(Minecraft mc, World world) {
        EntityPlayerSP player = mc.thePlayer;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(player);
        BlockPos3 underFeet = feet.down();
        double bestScore = Double.MAX_VALUE;
        BlockPos3 best = null;

        for (int dx = -4; dx <= 4; dx++) {
            for (int dy = -3; dy <= 4; dy++) {
                for (int dz = -4; dz <= 4; dz++) {
                    int x = feet.x + dx;
                    int y = feet.y + dy;
                    int z = feet.z + dz;
                    if (y < 2 || y > 254) continue;
                    if (x == underFeet.x && y == underFeet.y && z == underFeet.z
                            && !isSafeSolidSupport(world, x, y - 1, z)) {
                        continue; // 严禁挖掘脚下正下方紧邻洞穴悬空或液体的方块！
                    }
                    if (!isWantedOreAt(world, x, y, z)) continue;

                    BlockPos3 candidate = new BlockPos3(x, y, z);
                    if (hasAdjacentLava(world, candidate)) continue;
                    if (InputOverrideHandler.findReachableBlockHit(mc, candidate) == null) continue;

                    double sc = MinerScoringPolicy.scoreOreCandidate(candidate, feet, lastMinedPos, true);
                    if (sc < bestScore) {
                        bestScore = sc;
                        best = candidate;
                    }
                }
            }
        }
        return best;
    }

    private static boolean isSafeSolidSupport(World world, int x, int y, int z) {
        if (world == null || y < 1 || y > 254 || !world.blockExists(x, y, z)) return false;
        Block b = world.getBlock(x, y, z);
        if (b == null || b == Blocks.air) return false;
        Material m = b.getMaterial();
        return m != null && m.blocksMovement() && !m.isLiquid() && m != Material.fire;
    }

    private static boolean hasExposedPassableFace(World world, int x, int y, int z) {
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] d : dirs) {
            int nx = x + d[0], ny = y + d[1], nz = z + d[2];
            if (ny < 0 || ny > 255 || !world.blockExists(nx, ny, nz)) continue;
            Block nb = world.getBlock(nx, ny, nz);
            if (nb == null || nb == Blocks.air) return true;
            Material m = nb.getMaterial();
            if (m != null && !m.blocksMovement() && m != Material.lava) {
                return true;
            }
        }
        return false;
    }

    /**
     * 收集经 {@link MinerScoringPolicy} 评分（含 {@code lastMinedPos} 矿簇局部性、Y 高度带惩罚
     * 与封顶暴露矿石奖励）的候选目标，并筛选出当前活跃矿窝窗口内的目标集。
     */
    private List<BlockPos3> collectNearestOreTargets(World world, int dimId, BlockPos3 feet) {
        final class WeightedTarget {
            final BlockPos3 pos;
            final double score;

            WeightedTarget(BlockPos3 pos, double score) {
                this.pos = pos;
                this.score = score;
            }
        }

        List<WeightedTarget> candidates = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        MinedOreTracker tracker = manager.getTracker();

        // A. 周围 10 米内真实可见的目标 GT 矿石（真实暴露于空气的表面可获得封顶 EXPOSED_ORE_MAX_BONUS 加成）
        for (int dx = -10; dx <= 10; dx++) {
            for (int dy = -6; dy <= 6; dy++) {
                for (int dz = -10; dz <= 10; dz++) {
                    int x = feet.x + dx;
                    int y = feet.y + dy;
                    int z = feet.z + dz;
                    if (y < 2 || y > 254 || !world.blockExists(x, y, z)) continue;
                    if (!isWantedOreAt(world, x, y, z)) continue;
                    long packed = GtnhOreSimMath.packBlockPos(x, y, z);
                    if (tracker.isResolved(dimId, packed)) continue;
                    BlockPos3 pos = new BlockPos3(x, y, z);
                    if (hasAdjacentLava(world, pos)) continue;
                    seen.add(packed);
                    boolean exposed = hasExposedPassableFace(world, x, y, z);
                    candidates.add(new WeightedTarget(
                            pos, MinerScoringPolicy.scoreOreCandidate(pos, feet, lastMinedPos, exposed)));
                }
            }
        }

        // B. 当前矿脉跨越其 5x5 重叠区块范围的全部 OreSim 预测矿石坐标
        int minCx = (activeVein.veinWestX - 2) >> 4;
        int maxCx = (activeVein.veinEastX + 2) >> 4;
        int minCz = (activeVein.veinNorthZ - 2) >> 4;
        int maxCz = (activeVein.veinSouthZ + 2) >> 4;
        List<PredictedOre> sim = new ArrayList<>();
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                sim.clear();
                GtnhOreSimMath.simulateVeinInChunk(activeVein, cx, cz, sim);
                for (int i = 0, n = sim.size(); i < n; i++) {
                    PredictedOre po = sim.get(i);
                    long packed = po.packPos();
                    if (seen.contains(packed) || tracker.isResolved(dimId, packed)) continue;
                    boolean exposed = false;
                    BlockPos3 pos = new BlockPos3(po.x, po.y, po.z);
                    if (world.blockExists(po.x, po.y, po.z)) {
                        Block b = world.getBlock(po.x, po.y, po.z);
                        if (b == null || b == Blocks.air || b.getMaterial().isLiquid() || b == Blocks.bedrock) {
                            tracker.markResolved(dimId, po.x, po.y, po.z);
                            continue;
                        }
                        // 关键修复：在已加载区块中，40-70% 的 OreSim 理论候选坐标实际生成的是普通石头/泥土/沙砾/花岗岩
                        // 而非矿石。必须立即将这些非矿石方块标记为已排除（resolved），
                        // 确保 GoalMineOre 绝不会走到普通石头旁边陷入死循环卡死！
                        if (!isPotentialOreBlock(b)) {
                            tracker.markResolved(dimId, po.x, po.y, po.z);
                            continue;
                        }
                        if (!isWantedOreAt(world, po.x, po.y, po.z)) {
                            // 对远处刚加载的 GT 矿石预留短暂的 S35 TileEntity 同步时间，但对 12 米内的非矿石立即果断剔除
                            if (pos.distSq(feet) <= 144.0D || hasSyncedNonMatchingGtMaterial(world, po.x, po.y, po.z)) {
                                tracker.markResolved(dimId, po.x, po.y, po.z);
                                continue;
                            }
                        }
                        exposed = hasExposedPassableFace(world, po.x, po.y, po.z);
                    }
                    if (hasAdjacentLava(world, pos)) {
                        tracker.markResolved(dimId, po.x, po.y, po.z);
                        continue;
                    }
                    seen.add(packed);
                    candidates.add(new WeightedTarget(
                            pos, MinerScoringPolicy.scoreOreCandidate(pos, feet, lastMinedPos, exposed)));
                }
            }
        }

        candidates.sort(Comparator.comparingDouble(w -> w.score));
        List<BlockPos3> sortedPos = new ArrayList<>(candidates.size());
        List<Double> sortedScores = new ArrayList<>(candidates.size());
        for (int i = 0; i < candidates.size(); i++) {
            WeightedTarget wt = candidates.get(i);
            sortedPos.add(wt.pos);
            sortedScores.add(wt.score);
        }
        return MinerScoringPolicy.selectActivePocketTargets(sortedPos, sortedScores, MAX_COMPOSITE_TARGETS);
    }

    private boolean advanceToNextVein(Minecraft mc) {
        if (!manager.hasSeed() || mc.theWorld == null || mc.thePlayer == null) return false;
        int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        String dimName = GtnhOreSimulator.getDimensionName(mc.theWorld);
        List<VeinSearchResult> results = GtnhOreSimulator.findNearestVeins(
                manager.getActiveSeed(), dimId, dimName,
                mc.thePlayer.posX, mc.thePlayer.posZ,
                64, searchQuery, 24, mc.theWorld);

        for (VeinSearchResult r : results) {
            long key = GtnhOreSimMath.packChunkPos(r.roll.oreseedX, r.roll.oreseedZ);
            if (exhaustedVeinCenters.contains(key)) continue;
            activeVein = r.roll;
            lastMinedPos = null;
            dropOriginPos = null;
            wantedMaterialIds.clear();
            populateWantedMaterials(r.roll.vein);
            state = State.APPROACHING_VEIN;
            repathCooldown = 0;
            statusText = RtsI18n.trf("gtnhrts.miner.next_vein", "Advancing to next %s (%dm)",
                    r.roll.vein.displayName, (int) r.distanceBlocks);
            TaskManager.sendChat(EnumChatFormatting.AQUA + RtsI18n.tr("chat.gtnhrts.oresim_prefix", "[OreSim-Baritone] ") + statusText);
            return true;
        }
        return false;
    }

    private boolean isWantedOreAt(World world, int x, int y, int z) {
        Block b = world.getBlock(x, y, z);
        if (!isPotentialOreBlock(b)) {
            return false;
        }
        try (OreInfo<IOreMaterial> info = OreManager.getOreInfo(world, x, y, z)) {
            if (info != null && info.material != null) {
                return wantedMaterialIds.contains(info.material.getId());
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private boolean hasSyncedNonMatchingGtMaterial(World world, int x, int y, int z) {
        try (OreInfo<IOreMaterial> info = OreManager.getOreInfo(world, x, y, z)) {
            if (info != null && info.material != null) {
                return !wantedMaterialIds.contains(info.material.getId());
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isPotentialOreBlock(Block b) {
        if (b == null || b == Blocks.air || b == Blocks.stone || b == Blocks.dirt
                || b == Blocks.gravel || b == Blocks.sand || b == Blocks.cobblestone
                || b == Blocks.grass || b == Blocks.netherrack || b == Blocks.end_stone) {
            return false;
        }
        String cls = b.getClass().getName();
        if (cls.contains("BlockOres") || cls.contains("BWOre") || cls.contains("BlockOre")) {
            return true;
        }
        String unloc = b.getUnlocalizedName();
        if (unloc == null) return false;
        String lower = unloc.toLowerCase(Locale.ROOT);
        return lower.contains("ore") || lower.contains("mineral");
    }

    private static void ensureMiningPickaxeInHotbar(Minecraft mc, World world) {
        if (mc == null || mc.thePlayer == null || world == null) return;
        if (mc.thePlayer.openContainer != null && mc.thePlayer.openContainer.windowId != 0) return;
        for (int i = 0; i < 9; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st != null && !ToolSet1710.isBrokenOrNearBreaking(st)
                    && ToolSet1710.canStackHarvestBlock(Blocks.stone, 0, st)) {
                return;
            }
        }
        for (int i = 9; i < 36; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st != null && !ToolSet1710.isBrokenOrNearBreaking(st)
                    && ToolSet1710.canStackHarvestBlock(Blocks.stone, 0, st)) {
                int dstHotbar = 8;
                for (int h = 8; h >= 0; h--) {
                    if (mc.thePlayer.inventory.mainInventory[h] == null) {
                        dstHotbar = h;
                        break;
                    }
                }
                com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(mc, i, dstHotbar);
                return;
            }
        }
    }

    private static int clampStep(int delta, int maxStep) {
        return Math.max(-maxStep, Math.min(maxStep, delta));
    }

    private static int horizontalBlockDist(int x1, int z1, int x2, int z2) {
        return (int) Math.round(Math.hypot(x1 - x2, z1 - z2));
    }

    private static int findLowestWaterAboveVein(World world, int tx, int tz, int veinY, BlockPos3 feet) {
        if (world == null) return -1;
        int lowest = -1;
        int[][] samples = {
                {tx, tz}, {tx + 8, tz}, {tx - 8, tz}, {tx, tz + 8}, {tx, tz - 8},
                {feet.x, feet.z}
        };
        for (int[] s : samples) {
            int sx = s[0], sz = s[1];
            if (!world.blockExists(sx, veinY, sz)) continue;
            for (int y = Math.max(veinY, 32); y <= 140; y++) {
                Block b = world.getBlock(sx, y, sz);
                if (b != null && b.getMaterial() != null && b.getMaterial().isLiquid()) {
                    if (lowest < 0 || y < lowest) {
                        lowest = y;
                    }
                    break;
                }
            }
        }
        return lowest;
    }

    private static BlockPos3 resolveDryShaftEntry(World world, int veinX, int veinZ, int minCheckY, BlockPos3 feet) {
        if (world == null || feet == null) return null;
        return ShaftEntryPolicy.findDryShaftEntry(veinX, veinZ, minCheckY, feet, new ShaftEntryPolicy.TerrainProbe() {
            @Override
            public boolean isColumnLoaded(int x, int z) {
                return world.blockExists(x, 64, z);
            }

            @Override
            public boolean columnHasSurfaceLiquid(int x, int z, int minY) {
                for (int y = 250; y >= Math.max(30, minY); y--) {
                    Block b = world.getBlock(x, y, z);
                    if (b == null || b == Blocks.air) continue;
                    Material m = b.getMaterial();
                    if (m != null && m.isLiquid()) return true;
                    if (m != null && m.blocksMovement() && m != Material.leaves && m != Material.wood) {
                        // 成功探测到实心地表且未遇到地表水或岩浆！
                        return false;
                    }
                }
                return false;
            }

            @Override
            public int findDrySurfaceFeetY(int x, int z) {
                for (int y = 240; y >= 32; y--) {
                    Block below = world.getBlock(x, y - 1, z);
                    if (below == null || below == Blocks.air) continue;
                    Material m = below.getMaterial();
                    if (m == null || m.isLiquid()) return -1;
                    if (m == Material.leaves || m == Material.plants || m == Material.vine) continue;
                    if (m.blocksMovement()
                            && InputOverrideHandler.isStandableTile(world, x, y, z)) {
                        return y;
                    }
                }
                return -1;
            }

            @Override
            public int findLowestLiquidY(int x, int z, int minY) {
                for (int y = Math.max(6, minY); y <= 140; y++) {
                    Block b = world.getBlock(x, y, z);
                    if (b != null && b.getMaterial() != null && b.getMaterial().isLiquid()) {
                        return y;
                    }
                }
                return -1;
            }
        });
    }

    private static boolean hasAdjacentLava(World world, BlockPos3 pos) {
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] d : dirs) {
            int x = pos.x + d[0], y = pos.y + d[1], z = pos.z + d[2];
            if (y < 0 || y > 255 || !world.blockExists(x, y, z)) continue;
            Block b = world.getBlock(x, y, z);
            if (b == Blocks.lava || b == Blocks.flowing_lava) return true;
        }
        return false;
    }

    private static int distanceToVeinBounds(BlockPos3 p, VeinRoll v) {
        int dx = p.x < v.veinWestX ? (v.veinWestX - p.x) : (p.x > v.veinEastX ? (p.x - v.veinEastX) : 0);
        int dy = p.y < (v.veinMinY - 1) ? ((v.veinMinY - 1) - p.y) : (p.y > (v.veinMinY + 7) ? (p.y - (v.veinMinY + 7)) : 0);
        int dz = p.z < v.veinNorthZ ? (v.veinNorthZ - p.z) : (p.z > v.veinSouthZ ? (p.z - v.veinSouthZ) : 0);
        return (int) Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz));
    }

    private static boolean isInventoryFull(EntityPlayerSP player) {
        for (int i = 0; i < 36; i++) {
            if (player.inventory.mainInventory[i] == null) return false;
        }
        return true;
    }
}
