package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.AlchemyFurnaceSnapshot;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.AlembicSnapshot;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.InfusionRecipeInfo;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.JarSnapshot;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.MatrixSnapshot;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.PedestalSnapshot;
import com.gtnhrts.features.MagicTaskGuards;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.actions.DirectFetchAction;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.WalkAndOpenAction;
import com.gtnhrts.production.execution.gui.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 神秘时代 4（Thaumcraft 4）自动注魔控制器（Issue #37）。
 *
 * <p>完整覆盖：
 * <ul>
 *   <li>识别并校验注魔矩阵（{@code TileInfusionMatrix}）与中心/外围奥术基座（{@code TilePedestal}），保护基座与周围已有物品/源质罐。</li>
 *   <li>统计矩阵吸收范围内的源质罐缺口：优先搬运/摆放背包或仓储内已装源质罐（{@code BlockJarFilledItem}），其次从蒸馏器（{@code TileAlembic}）用空罐（{@code Thaumcraft:blockJar}）提取，缺时向炼金炉（{@code TileAlchemyFurnace}）投料蒸馏。</li>
 *   <li>按对称配对顺序将材料逐一摆上空外围基座与中心基座，再用法杖右键开启注魔。</li>
 *   <li>等待注魔完成后空手右键中心基座收取，并等待拾取延迟确认成品入包后循环下一份。</li>
 * </ul>
 * </p>
 */
public final class Tc4InfusionAutoController {
    private static final Tc4InfusionAutoController INSTANCE = new Tc4InfusionAutoController();

    private static final int PICKUP_DELAY_WAIT_TICKS = 45;
    private static final int CLICK_COOLDOWN_TICKS = 10;

    public enum Phase {
        IDLE,
        PAUSED,
        CHECK_ALTAR,
        PREPARE_ESSENTIA,
        LOAD_ALCHEMY_FURNACE,
        WAIT_DISTILL,
        COLLECT_ALEMBIC_JAR,
        PLACE_FILLED_JAR,
        FETCH_COMPONENTS,
        PLACE_PEDESTALS,
        PLACE_CENTER,
        ACTIVATE_MATRIX,
        WAIT_INFUSION,
        COLLECT_RESULT,
        WAIT_PICKUP
    }

    /** 纯 Java 可测的注魔规划器：对称基座分配、源质缺口计算与源质罐安全落点选择。 */
    public static final class InfusionPlanner {
        private InfusionPlanner() {}

        public static BlockPos3 centralPedestalOf(BlockPos3 matrixPos) {
            return matrixPos == null ? null : new BlockPos3(matrixPos.x, matrixPos.y - 2, matrixPos.z);
        }

        /**
         * 仅挑选当前为空的受保护外围基座，并优先按中心对称点对 {@code (+dx, +dz) / (-dx, -dz)} 成对分配，
         * 既保护已有物品的基座，又保持注魔祭坛对称性以降低不稳定度。
         */
        public static List<BlockPos3> selectSymmetricEmptyPedestals(BlockPos3 matrixPos,
                                                                    List<PedestalSnapshot> outerPedestals,
                                                                    int neededCount) {
            if (matrixPos == null || neededCount <= 0) return Collections.emptyList();
            Map<BlockPos3, PedestalSnapshot> emptyByPos = new LinkedHashMap<>();
            if (outerPedestals != null) {
                for (PedestalSnapshot p : outerPedestals) {
                    if (p != null && p.pos != null && p.isEmpty()) {
                        emptyByPos.put(p.pos, p);
                    }
                }
            }
            if (emptyByPos.size() < neededCount) return Collections.emptyList();

            List<BlockPos3> sorted = new ArrayList<>(emptyByPos.keySet());
            sorted.sort(Comparator.comparingInt((BlockPos3 p) -> {
                int dx = p.x - matrixPos.x;
                int dz = p.z - matrixPos.z;
                return dx * dx + dz * dz;
            }).thenComparingInt(p -> p.x).thenComparingInt(p -> p.z));

            List<BlockPos3> paired = new ArrayList<>();
            List<BlockPos3> unpaired = new ArrayList<>();
            Set<BlockPos3> visited = new HashSet<>();
            for (BlockPos3 p : sorted) {
                if (!visited.add(p)) continue;
                int dx = p.x - matrixPos.x;
                int dz = p.z - matrixPos.z;
                BlockPos3 mirror = new BlockPos3(matrixPos.x - dx, p.y, matrixPos.z - dz);
                if (emptyByPos.containsKey(mirror) && visited.add(mirror)) {
                    paired.add(p);
                    paired.add(mirror);
                } else {
                    unpaired.add(p);
                }
            }

            List<BlockPos3> chosen = new ArrayList<>(neededCount);
            int idx = 0;
            while (chosen.size() + 2 <= neededCount && idx + 1 < paired.size()) {
                chosen.add(paired.get(idx++));
                chosen.add(paired.get(idx++));
            }
            for (BlockPos3 u : unpaired) {
                if (chosen.size() >= neededCount) break;
                chosen.add(u);
            }
            while (chosen.size() < neededCount && idx < paired.size()) {
                chosen.add(paired.get(idx++));
            }
            return chosen.size() == neededCount ? chosen : Collections.emptyList();
        }

        /** 汇总矩阵吸收范围内已有源质罐存量，返回还缺少的源质种类与数量。 */
        public static Map<String, Integer> computeEssentiaDeficit(Map<String, Integer> requiredPerCraft,
                                                                  List<JarSnapshot> nearbyJars) {
            Map<String, Integer> available = new HashMap<>();
            if (nearbyJars != null) {
                for (JarSnapshot jar : nearbyJars) {
                    if (jar != null && jar.amount > 0 && !jar.aspectTag.isEmpty()) {
                        available.merge(jar.aspectTag, jar.amount, Integer::sum);
                    }
                }
            }
            Map<String, Integer> deficit = new LinkedHashMap<>();
            if (requiredPerCraft == null) return deficit;
            for (Map.Entry<String, Integer> e : requiredPerCraft.entrySet()) {
                int need = e.getValue() != null ? e.getValue() : 0;
                int have = available.getOrDefault(e.getKey(), 0);
                if (need > have) {
                    deficit.put(e.getKey(), need - have);
                }
            }
            return deficit;
        }

        /** 严格匹配注魔产物：校验 registryId、meta，且当配方产物带有 NBT 时要求实际 ItemStack NBT 完全一致。 */
        public static boolean matchesInfusionOutput(ItemKey actual, String actualNbt,
                                                    ItemKey expected, String expectedNbt) {
            if (actual == null || expected == null) return false;
            if (!actual.matches(expected)) return false;
            if (expectedNbt != null && !expectedNbt.isEmpty()) {
                return expectedNbt.equals(actualNbt);
            }
            return true;
        }

        /** 判断蒸馏器中的存量是否已达到可安全装罐阈值（凑够本次缺口或满蒸馏器，或炼金炉已彻底烧空无余料）。 */
        public static boolean isAlembicReadyToDraw(AlembicSnapshot alembic, int missingAmount, boolean furnaceStillWorking) {
            if (alembic == null || alembic.amount <= 0) return false;
            int targetDraw = Math.min(Math.max(1, missingAmount), Math.max(1, alembic.maxAmount));
            if (alembic.amount >= targetDraw) return true;
            return !furnaceStillWorking;
        }

        /** 炼金炉只向正上方连续的最多五层蒸馏器输送。空位和同种未满的蒸馏器都可接收。 */
        public static boolean canDistillAt(BlockPos3 furnace, List<AlembicSnapshot> alembics, String aspect) {
            for (int dy = 1; dy <= 5; dy++) {
                BlockPos3 above = new BlockPos3(furnace.x, furnace.y + dy, furnace.z);
                AlembicSnapshot found = null;
                for (AlembicSnapshot al : alembics) {
                    if (above.equals(al.pos)) {
                        found = al;
                        break;
                    }
                }
                if (found == null) return false;
                if (found.amount < found.maxAmount && (found.aspectTag.isEmpty() || aspect.equals(found.aspectTag))) {
                    return true;
                }
            }
            return false;
        }

        public static int amountInAlembics(List<AlembicSnapshot> alembics, String aspect) {
            int amount = 0;
            for (AlembicSnapshot al : alembics) {
                if (aspect.equals(al.aspectTag)) amount += al.amount;
            }
            return amount;
        }

        /** 只有上一份产出了所需源质且炉内缓冲已经排空，才允许为余下缺口重新开炉。 */
        public static boolean readyForNextDose(int bufferedVis, int before, int now) {
            return bufferedVis == 0 && (before < 0 || now > before);
        }

        /** 在矩阵周围寻找不覆盖现有方块、基座或罐子的安全空地用于摆放新源质罐。 */
        public static BlockPos3 findOpenJarSpot(BlockPos3 matrixPos, Set<BlockPos3> avoidPositions,
                                                Predicate<BlockPos3> canPlaceAt) {
            if (matrixPos == null || canPlaceAt == null) return null;
            int baseY = matrixPos.y - 2;
            for (int r = 2; r <= 7; r++) {
                for (int dx = -r; dx <= r; dx++) {
                    for (int dz = -r; dz <= r; dz++) {
                        if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                        for (int dy = 0; dy <= 2; dy++) {
                            BlockPos3 cand = new BlockPos3(matrixPos.x + dx, baseY + dy, matrixPos.z + dz);
                            if (avoidPositions != null && avoidPositions.contains(cand)) continue;
                            if (canPlaceAt.test(cand)) return cand;
                        }
                    }
                }
            }
            return null;
        }
    }

    private Phase phase = Phase.IDLE;
    private Phase pausedFromPhase = Phase.IDLE;
    private InfusionRecipeInfo activeRecipe;
    private BlockPos3 matrixPos;
    private int targetCount = 1;
    private int completedCount;

    private final List<BlockPos3> assignedPedestals = new ArrayList<>();
    private final List<ItemKey> pendingComponents = new ArrayList<>();
    private int placedComponentIdx;
    private String currentMissingAspect = "";
    private int currentMissingAmount;
    private BlockPos3 activeAlembicPos;
    private BlockPos3 activeFurnacePos;
    private ItemKey pendingDistillFeedItem;
    private WalkAndOpenAction furnaceOpenAction;
    private Container furnaceWindow;
    private final GuiClickDriver clicker = new GuiClickDriver();
    private DirectFetchAction fetchAction;
    private ItemKey activeFetchKey;
    private final Set<ItemKey> failedStorageFetchKeys = new HashSet<>();
    private String lastFetchFailureReason = "";

    private boolean pathStarted;
    private int walkTicks;
    private int cooldownTicks;
    private int waitTicks;
    private final Tc4EssentiaRecovery recovery = new Tc4EssentiaRecovery();
    private boolean fetchingFeed;
    private int retryClicks;
    private int invOutBeforeCollect;
    private boolean ownInfusionStarted;
    private World startedWorld;
    private int startedDim = Integer.MIN_VALUE;
    private String statusText = "__IDLE__";
    private String lastActionError = "";

    private Tc4InfusionAutoController() {}

    public static Tc4InfusionAutoController get() {
        return INSTANCE;
    }

    public boolean isActive() {
        return phase != Phase.IDLE && phase != Phase.PAUSED && !recovery.waitingForOrder();
    }

    public boolean isWaitingForOrder() {
        return phase != Phase.IDLE && phase != Phase.PAUSED && recovery.waitingForOrder();
    }

    public boolean isPaused() {
        return phase == Phase.PAUSED;
    }

    public Phase getPhase() {
        return phase;
    }

    public InfusionRecipeInfo getActiveRecipe() {
        return activeRecipe;
    }

    public BlockPos3 getMatrixPos() {
        return matrixPos;
    }

    public int getTargetCount() {
        return targetCount;
    }

    public int getCompletedCount() {
        return completedCount;
    }

    public String getStatusText() {
        if ("__IDLE__".equals(statusText)) return RtsI18n.zhEn(
                "优先使用已有源质。只蒸馏「要素用料」中勾选的材料，回收余量时缺少容器会自动补单。",
                "Uses existing essentia first. Only selected materials are distilled. Missing containers are ordered automatically.");
        if ("__STOPPED__".equals(statusText)) return RtsI18n.zhEn("已停止", "Stopped");
        return statusText;
    }

    public String getLastActionMessage() {
        if (lastActionError != null && !lastActionError.isEmpty()) return lastActionError;
        return getStatusText();
    }

    private boolean rejectAction(String reason) {
        lastActionError = reason;
        if (phase == Phase.IDLE) {
            statusText = reason;
        }
        return false;
    }

    public String diagnosticContext() {
        return "recipe=" + (activeRecipe != null ? activeRecipe.output.displayName : "none")
                + " matrix=" + matrixPos
                + " progress=" + completedCount + "/" + targetCount
                + " phase=" + phase
                + " " + getStatusText();
    }

    public boolean start(Minecraft mc, InfusionRecipeInfo recipe, int count, BlockPos3 preferredMatrix) {
        MagicTaskGuards.ConcurrencyDecision conc = MagicTaskGuards.checkStart(
                isActive() || isWaitingForOrder(), TaskManager.get().isAutoControlActive());
        if (conc == MagicTaskGuards.ConcurrencyDecision.REJECT_SELF_ALREADY_ACTIVE) {
            return rejectAction(RtsI18n.zhEn("注魔任务正在运行，请先暂停或停止后再重新启动",
                    "Infusion task is already running; pause or stop it before restarting"));
        }
        if (conc == MagicTaskGuards.ConcurrencyDecision.REJECT_OTHER_TASK_ACTIVE) {
            return rejectAction(RtsI18n.zhEn("已有其他自动化任务正在运行，请先暂停或停止",
                    "Another automation task is already running; stop or pause it first"));
        }
        if (!ThaumcraftMagicBridge.isAvailable()) {
            return rejectAction(RtsI18n.zhEn("未检测到神秘时代 4", "Thaumcraft 4 not installed"));
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            return rejectAction(RtsI18n.zhEn("请先进入世界", "Must be in a world"));
        }
        if (recipe == null || recipe.centralInput == null || recipe.output == null) {
            return rejectAction(RtsI18n.zhEn("请先选择有效的注魔配方", "Select a valid Infusion recipe first"));
        }
        if (!ThaumcraftMagicBridge.isResearchComplete(mc.thePlayer.getCommandSenderName(), recipe.researchKey)) {
            return rejectAction(RtsI18n.zhEn("尚未解锁研究：", "Research not unlocked: ") + recipe.researchKey);
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        boolean prefPerm = preferredMatrix != null && StorageAccessConfig.get().isStationPermitted(preferredMatrix, feet);
        boolean prefExists = preferredMatrix != null && ThaumcraftMagicBridge.readMatrix(mc.theWorld, preferredMatrix) != null;
        List<BlockPos3> autoCandidates = Collections.emptyList();
        if (preferredMatrix == null) {
            List<MatrixSnapshot> list = ThaumcraftMagicBridge.scanPermittedMatrices(mc, feet, 48);
            autoCandidates = new ArrayList<>(list.size());
            for (MatrixSnapshot m : list) autoCandidates.add(m.pos);
        }
        MagicTaskGuards.TargetResolution res = MagicTaskGuards.resolveTarget(
                preferredMatrix, prefPerm, prefExists, autoCandidates);
        if (!res.isOk()) {
            if (res.error == MagicTaskGuards.TargetError.PREFERRED_DENIED) {
                return rejectAction(RtsI18n.zhEn("指定的注魔矩阵超出工作区或已被禁止访问：",
                        "Selected Infusion Matrix is outside work area or denied: ") + preferredMatrix);
            }
            if (res.error == MagicTaskGuards.TargetError.PREFERRED_MISSING) {
                return rejectAction(RtsI18n.zhEn("指定的注魔矩阵已失效、不存在或未加载：",
                        "Selected Infusion Matrix is missing or unloaded: ") + preferredMatrix);
            }
            return rejectAction(RtsI18n.zhEn("工作区与权限范围内未找到可用注魔矩阵", "No permitted Infusion Matrix found in range"));
        }
        BlockPos3 chosen = res.target;
        if (findWandSlot(mc) < 0) {
            return rejectAction(RtsI18n.zhEn("开启注魔需要法杖（Wand），背包未找到法杖",
                    "Need a Thaumcraft Wand in inventory to start infusion"));
        }

        clearOwnTransientStateOnly();
        this.lastActionError = "";
        this.activeRecipe = recipe;
        this.matrixPos = chosen;
        this.targetCount = Math.max(1, Math.min(256, count));
        this.completedCount = 0;
        this.assignedPedestals.clear();
        this.pendingComponents.clear();
        this.failedStorageFetchKeys.clear();
        this.activeFetchKey = null;
        this.lastFetchFailureReason = "";
        this.placedComponentIdx = 0;
        this.currentMissingAspect = "";
        this.currentMissingAmount = 0;
        this.cooldownTicks = 0;
        this.waitTicks = 0;
        recovery.reset(mc);
        this.retryClicks = 0;
        this.ownInfusionStarted = false;
        this.startedWorld = mc.theWorld;
        this.startedDim = mc.thePlayer.dimension;
        this.phase = Phase.CHECK_ALTAR;
        this.statusText = RtsI18n.zhEn("正在检查注魔祭坛 ", "Checking Infusion Matrix ") + chosen
                + " · " + recipe.output.displayName + " (0/" + this.targetCount + ")";
        GtnhRtsMod.LOG.info("[TC4-Infusion] Started {} x{} at {}", recipe.output.displayName, this.targetCount, chosen);
        return true;
    }

    public void pause() {
        boolean controlsPlayer = isActive();
        if (!controlsPlayer && !isWaitingForOrder()) return;
        pausedFromPhase = phase;
        phase = Phase.PAUSED;
        if (controlsPlayer) {
            recovery.pause(Minecraft.getMinecraft());
            cancelTransientActions(Minecraft.getMinecraft());
        }
        lastActionError = "";
        statusText = RtsI18n.zhEn("已暂停 (", "Paused (") + completedCount + "/" + targetCount + ")";
    }

    public boolean resume(Minecraft mc) {
        MagicTaskGuards.ConcurrencyDecision conc = MagicTaskGuards.checkResume(
                phase == Phase.PAUSED, TaskManager.get().isAutoControlActive());
        if (conc == MagicTaskGuards.ConcurrencyDecision.REJECT_NOT_PAUSED) {
            return rejectAction(RtsI18n.zhEn("当前注魔任务未处于暂停状态", "Infusion task is not paused"));
        }
        if (conc == MagicTaskGuards.ConcurrencyDecision.REJECT_OTHER_TASK_ACTIVE) {
            return rejectAction(RtsI18n.zhEn("已有其他自动化任务正在运行，请先停止或暂停当前任务后再恢复",
                    "Another automation task is active; stop or pause it before resuming"));
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || activeRecipe == null || matrixPos == null) {
            return rejectAction(RtsI18n.zhEn("无法恢复注魔任务（上下文无效）", "Cannot resume Infusion task"));
        }
        if (startedWorld != null && (mc.theWorld != startedWorld || mc.thePlayer.dimension != startedDim)) {
            return rejectAction(RtsI18n.zhEn("已切换世界或维度，无法恢复原注魔任务",
                    "World or dimension changed; cannot resume previous Infusion task"));
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!StorageAccessConfig.get().isStationPermitted(matrixPos, feet)) {
            return rejectAction(RtsI18n.zhEn("目标注魔矩阵超出工作区或已被禁止访问：",
                    "Target Infusion Matrix is outside work area or denied: ") + matrixPos);
        }
        if (ThaumcraftMagicBridge.readMatrix(mc.theWorld, matrixPos) == null) {
            return rejectAction(RtsI18n.zhEn("目标注魔矩阵已消失或未加载：",
                    "Target Infusion Matrix missing or unloaded: ") + matrixPos);
        }
        cooldownTicks = 0;
        lastActionError = "";
        phase = (pausedFromPhase == Phase.IDLE || pausedFromPhase == Phase.PAUSED)
                ? Phase.CHECK_ALTAR : pausedFromPhase;
        statusText = RtsI18n.zhEn("已恢复 (", "Resumed (") + completedCount + "/" + targetCount + ")";
        return true;
    }

    public void stop() {
        if (phase == Phase.IDLE) return;
        boolean wasActive = isActive();
        if (MagicTaskGuards.shouldCancelSharedResourcesOnStop(wasActive)) {
            cancelTransientActions(Minecraft.getMinecraft());
        } else {
            clearOwnTransientStateOnly();
        }
        recovery.reset(Minecraft.getMinecraft());
        startedWorld = null;
        phase = Phase.IDLE;
        pausedFromPhase = Phase.IDLE;
        this.assignedPedestals.clear();
        this.pendingComponents.clear();
        this.failedStorageFetchKeys.clear();
        this.activeFetchKey = null;
        this.lastFetchFailureReason = "";
        this.ownInfusionStarted = false;
        cooldownTicks = 0;
        lastActionError = "";
        statusText = "__STOPPED__";
    }

    private void abortSafe(Minecraft mc, String reason) {
        cancelTransientActions(mc);
        recovery.reset(Minecraft.getMinecraft());
        startedWorld = null;
        phase = Phase.IDLE;
        pausedFromPhase = Phase.IDLE;
        ownInfusionStarted = false;
        lastActionError = reason;
        statusText = reason;
        GtnhRtsMod.LOG.warn("[TC4-Infusion] Stopped: {}", reason);
    }

    private void clearOwnTransientStateOnly() {
        fetchingFeed = false;
        fetchAction = null;
        furnaceOpenAction = null;
        clicker.clear();
        furnaceWindow = null;
        pendingDistillFeedItem = null;
        pathStarted = false;
        walkTicks = 0;
    }

    private void cancelTransientActions(Minecraft mc) {
        fetchingFeed = false;
        if (fetchAction != null) {
            try { fetchAction.cancel(mc); } catch (Throwable ignored) {}
            fetchAction = null;
        }
        if (furnaceOpenAction != null) {
            try { furnaceOpenAction.cancel(mc); } catch (Throwable ignored) {}
            furnaceOpenAction = null;
        }
        // 玩家中途暂停时，后续点击不能带到新开的窗口。光标或回执未结清时沿用原有交还逻辑。
        clicker.clear();
        if (mc != null && mc.thePlayer != null && furnaceWindow != null
                && mc.thePlayer.openContainer == furnaceWindow) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
        furnaceWindow = null;
        NavigationEngine.get().cancel();
        pathStarted = false;
        walkTicks = 0;
    }

    public void tick(Minecraft mc) {
        if (!isActive() && !isWaitingForOrder()) return;
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || activeRecipe == null || matrixPos == null
                || (startedWorld != null && (mc.theWorld != startedWorld || mc.thePlayer.dimension != startedDim))) {
            stop();
            return;
        }
        if (completedCount >= targetCount) {
            cancelTransientActions(mc);
            recovery.reset(mc);
            startedWorld = null;
            phase = Phase.IDLE;
            statusText = RtsI18n.zhEn("已完成注魔 ", "Completed infusion ") + activeRecipe.output.displayName
                    + " ×" + completedCount;
            return;
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!StorageAccessConfig.get().isStationPermitted(matrixPos, feet)) {
            abortSafe(mc, RtsI18n.zhEn("注魔矩阵超出工作区或被禁止访问", "Infusion Matrix outside work area or denied"));
            return;
        }
        MatrixSnapshot matrix = ThaumcraftMagicBridge.readMatrix(mc.theWorld, matrixPos);
        if (matrix == null) {
            abortSafe(mc, RtsI18n.zhEn("目标注魔矩阵已消失或未加载", "Target Infusion Matrix missing or unloaded"));
            return;
        }
        // 减少扫描频率时也按实际游戏 tick 计算等待时间。
        if (phase == Phase.WAIT_DISTILL) waitTicks++;
        if (cooldownTicks > 0) {
            cooldownTicks--;
            return;
        }

        switch (phase) {
            case CHECK_ALTAR:
                tickCheckAltar(mc, matrix, feet);
                break;
            case PREPARE_ESSENTIA:
                tickPrepareEssentia(mc, feet);
                break;
            case LOAD_ALCHEMY_FURNACE:
                tickLoadAlchemyFurnace(mc);
                break;
            case WAIT_DISTILL:
                tickWaitDistill(mc, feet);
                break;
            case COLLECT_ALEMBIC_JAR:
                tickCollectAlembicJar(mc);
                break;
            case PLACE_FILLED_JAR:
                tickPlaceFilledJar(mc, feet);
                break;
            case FETCH_COMPONENTS:
                tickFetchComponents(mc);
                break;
            case PLACE_PEDESTALS:
                tickPlacePedestals(mc);
                break;
            case PLACE_CENTER:
                tickPlaceCenter(mc);
                break;
            case ACTIVATE_MATRIX:
                tickActivateMatrix(mc, matrix);
                break;
            case WAIT_INFUSION:
                tickWaitInfusion(mc, matrix);
                break;
            case COLLECT_RESULT:
                tickCollectResult(mc);
                break;
            case WAIT_PICKUP:
                tickWaitPickup(mc);
                break;
            default:
                break;
        }
    }

    private void tickCheckAltar(Minecraft mc, MatrixSnapshot matrix, BlockPos3 feet) {
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        if (matrix.crafting) {
            if (ownInfusionStarted) {
                phase = Phase.WAIT_INFUSION;
            } else {
                abortSafe(mc, RtsI18n.zhEn("注魔矩阵正在运行已有注魔，为保护现场已停止，未接管",
                        "Infusion Matrix is already running another infusion; stopped safely"));
            }
            return;
        }
        BlockPos3 centerPos = InfusionPlanner.centralPedestalOf(matrixPos);
        if (!StorageAccessConfig.get().isStationPermitted(centerPos, feet)) {
            abortSafe(mc, RtsI18n.zhEn("中心基座不在允许权限范围内", "Central pedestal is not permitted"));
            return;
        }
        PedestalSnapshot center = ThaumcraftMagicBridge.readPedestal(mc.theWorld, centerPos);
        if (center == null) {
            abortSafe(mc, RtsI18n.zhEn("注魔矩阵正下方未找到中心奥术基座", "Central Arcane Pedestal missing below matrix"));
            return;
        }
        if (!center.isEmpty()) {
            if (ownInfusionStarted && InfusionPlanner.matchesInfusionOutput(
                    center.item, center.itemNbt, activeRecipe.output, activeRecipe.outputNbt)) {
                phase = Phase.COLLECT_RESULT;
                retryClicks = 0;
                return;
            }
            abortSafe(mc, RtsI18n.zhEn("中心基座已有物品，为防误取或覆盖已保护停止：",
                    "Central pedestal already holds an item (protected): ") + center.item.displayName);
            return;
        }

        // 检查源质罐存量是否已满足本次注魔
        List<JarSnapshot> jars = ThaumcraftMagicBridge.scanNearbyJars(mc.theWorld, matrixPos, feet);
        Map<String, Integer> deficit = InfusionPlanner.computeEssentiaDeficit(activeRecipe.aspects, jars);
        if (!deficit.isEmpty()) {
            Map.Entry<String, Integer> first = deficit.entrySet().iterator().next();
            if (!first.getKey().equals(currentMissingAspect)) {
                failedStorageFetchKeys.clear();
                lastFetchFailureReason = "";
            }
            currentMissingAspect = first.getKey();
            currentMissingAmount = first.getValue();
            phase = Phase.PREPARE_ESSENTIA;
            return;
        }
        failedStorageFetchKeys.clear();
        lastFetchFailureReason = "";

        // 校验外围空基座数量（绝不碰已有物品的基座）
        List<PedestalSnapshot> outer = ThaumcraftMagicBridge.scanInfusionPedestals(mc.theWorld, matrixPos, feet);
        List<BlockPos3> emptySpots = InfusionPlanner.selectSymmetricEmptyPedestals(
                matrixPos, outer, activeRecipe.components.size());
        if (emptySpots.size() < activeRecipe.components.size()) {
            abortSafe(mc, RtsI18n.zhEn("可用空外围基座不足（需要 ", "Not enough empty outer pedestals (need ")
                    + activeRecipe.components.size() + RtsI18n.zhEn("，当前空位 ", ", available ")
                    + outer.stream().filter(PedestalSnapshot::isEmpty).count() + ")");
            return;
        }

        assignedPedestals.clear();
        assignedPedestals.addAll(emptySpots);
        pendingComponents.clear();
        pendingComponents.addAll(activeRecipe.components);
        placedComponentIdx = 0;
        phase = Phase.FETCH_COMPONENTS;
    }

    private void tickPrepareEssentia(Minecraft mc, BlockPos3 feet) {
        if (recovery.needsContainer() || recovery.waitingForOrder()) {
            if (ensureJar(mc)) phase = Phase.CHECK_ALTAR;
            return;
        }
        if (fetchAction != null) {
            if (fetchingFeed && !Tc4AspectMaterials.get().allows(mc, activeFetchKey, liveDemand(mc, feet).toDistill())) {
                cancelTransientActions(mc);
                phase = Phase.CHECK_ALTAR;
                return;
            }
            IExecutionStep.Status st = fetchAction.tick(mc);
            boolean unsafeDelivery = st == IExecutionStep.Status.DONE && fetchingFeed
                    && findSafeFeedSlot(mc, activeFetchKey) < 0;
            if (st != IExecutionStep.Status.RUNNING) fetchingFeed = false;
            if (st == IExecutionStep.Status.DONE) {
                if (unsafeDelivery) failedStorageFetchKeys.add(activeFetchKey);
                fetchAction = null;
                activeFetchKey = null;
                lastFetchFailureReason = unsafeDelivery
                        ? RtsI18n.zhEn("取到的材料受保护，已跳过", "Protected delivery skipped") : "";
                cooldownTicks = MagicTaskGuards.AFTER_CONTAINER_TICKS;
                return;
            } else if (st == IExecutionStep.Status.FAILED) {
                String why = fetchAction.getFailureReason();
                GtnhRtsMod.LOG.warn("[TC4-Infusion] Essentia fetch failed for {}: {} ({})",
                        activeFetchKey, why, fetchAction.diagnosticDetail());
                lastFetchFailureReason = why != null ? why : "";
                if (activeFetchKey != null) {
                    failedStorageFetchKeys.add(activeFetchKey);
                }
                fetchAction = null;
                activeFetchKey = null;
            } else {
                String live = fetchAction.getStatusText();
                if (live != null && !live.isEmpty()) {
                    statusText = RtsI18n.zhEn("搬运源质相关物品：", "Fetching essentia item: ") + live;
                }
                return;
            }
        }
        // 1. 背包里已有对应源质的满罐 -> 直接去矩阵旁安全空地摆放
        if (findFilledJarSlotForAspect(mc, currentMissingAspect) >= 0) {
            phase = Phase.PLACE_FILLED_JAR;
            retryClicks = 0;
            return;
        }
        // 2. 附近蒸馏器中已有足量该源质 -> 用空罐去右键抽取（避免只缺 2 点却在刚出 1 点时浪费整只空罐）
        List<AlembicSnapshot> alembics = ThaumcraftMagicBridge.scanPermittedAlembics(mc.theWorld, matrixPos, feet, 32);
        List<AlchemyFurnaceSnapshot> furnaces = ThaumcraftMagicBridge.scanPermittedAlchemyFurnaces(
                mc.theWorld, matrixPos, feet, 32);
        for (AlembicSnapshot al : alembics) {
            if (currentMissingAspect.equals(al.aspectTag) && al.amount > 0
                    && !recovery.shouldKeepPooling(al, currentMissingAmount, alembics)) {
                if (!ensureJar(mc)) return;
                activeAlembicPos = al.pos;
                phase = Phase.COLLECT_ALEMBIC_JAR;
                retryClicks = 0;
                return;
            }
        }
        // 3. 尝试从已许可仓储直接取用准确匹配缺失源质的满罐（跳过已失败键，绝不无限重试同一失败箱子）
        Map<ItemKey, Integer> totalStock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        ItemKey bestJarKey = findBestFilledJarKeyInStock(
                totalStock, currentMissingAspect, currentMissingAmount, failedStorageFetchKeys);
        if (bestJarKey != null) {
            DirectFetchAction fa = new DirectFetchAction(bestJarKey, 1);
            if (fa.start(mc)) {
                fetchAction = fa;
                activeFetchKey = bestJarKey;
                statusText = RtsI18n.zhEn("正在从仓储搬运源质罐：", "Fetching essentia jar: ") + bestJarKey.displayName;
                return;
            }
            failedStorageFetchKeys.add(bestJarKey);
            if (!fa.getFailureReason().isEmpty()) {
                lastFetchFailureReason = fa.getFailureReason();
            }
        }
        // 4. 统一扣除所有已在场的罐、许可仓储中的成品罐、以及正汇集的各类源质。
        var jars = ThaumcraftMagicBridge.scanNearbyJars(mc.theWorld, matrixPos, feet);
        var altar = InfusionPlanner.computeEssentiaDeficit(activeRecipe.aspects, jars);
        if (!altar.containsKey(currentMissingAspect)) {
            phase = Phase.CHECK_ALTAR;
            return;
        }
        var demand = DistillationDemand.from(altar, totalStock, failedStorageFetchKeys, alembics);
        List<ItemKey> feed = planDistillation(mc, activeRecipe, demand, failedStorageFetchKeys, furnaces, alembics);
        if (feed.isEmpty()) {
            for (var furnace : furnaces) {
                if (furnace.bufferedVis > 0 && InfusionPlanner.canDistillAt(furnace.pos, alembics, currentMissingAspect)) {
                    activeFurnacePos = furnace.pos;
                    phase = Phase.WAIT_DISTILL;
                    waitTicks = 0;
                    return;
                }
            }
            abortSafe(mc, furnaces.isEmpty() || alembics.isEmpty()
                    ? RtsI18n.zhEn("缺少可用的炼金炉或蒸馏器", "No available alchemical furnace or alembic")
                    : RtsI18n.zhEn("勾选的蒸馏材料或蒸馏器不足，请检查「要素用料」：",
                            "Check Aspect Sources and free alembics for ") + demand.toDistill()
                        + (lastFetchFailureReason.isEmpty() ? "" : " · " + lastFetchFailureReason));
            return;
        }
        pendingDistillFeedItem = feed.get(0);
        if (!Tc4AspectMaterials.get().allows(mc, pendingDistillFeedItem, demand.toDistill())) {
            phase = Phase.CHECK_ALTAR;
            return;
        }
        // 只在确有获准的供体和可用炉子时补罐，不能因缺少授权凭空生成订单。
        if (!ensureJar(mc)) return;
        if (findSafeFeedSlot(mc, pendingDistillFeedItem) < 0) {
            DirectFetchAction fa = new DirectFetchAction(pendingDistillFeedItem, 1);
            if (fa.start(mc)) {
                fetchAction = fa;
                activeFetchKey = pendingDistillFeedItem;
                fetchingFeed = true;
                statusText = RtsI18n.zhEn("正在获取蒸馏原料：", "Fetching distillation item: ")
                        + pendingDistillFeedItem.displayName;
                return;
            }
            failedStorageFetchKeys.add(pendingDistillFeedItem);
            lastFetchFailureReason = fa.getFailureReason();
            return;
        }
        Map<String, Integer> yield = ThaumcraftMagicBridge.getItemAspects(ItemKeyAdapter.toStack(pendingDistillFeedItem, 1));
        for (var furnace : furnaces) {
            if (furnace.bufferedVis != 0 || !recovery.accepts(furnace.pos, alembics, yield)) continue;
            activeFurnacePos = furnace.pos;
            furnaceOpenAction = new WalkAndOpenAction(activeFurnacePos, "Alchemical Furnace");
            phase = Phase.LOAD_ALCHEMY_FURNACE;
            return;
        }
        abortSafe(mc, RtsI18n.zhEn("蒸馏器已变化，未投料", "Alembics changed before loading"));
    }

    private boolean ensureJar(Minecraft mc) {
        Tc4EssentiaRecovery.Status result = recovery.ensureJar(mc);
        if (result == Tc4EssentiaRecovery.Status.READY) return true;
        statusText = recovery.statusText();
        if (result == Tc4EssentiaRecovery.Status.FAILED) abortSafe(mc, statusText);
        return false;
    }

    private DistillationDemand liveDemand(Minecraft mc, BlockPos3 feet) {
        var alembics = ThaumcraftMagicBridge.scanPermittedAlembics(mc.theWorld, matrixPos, feet, 32);
        return liveDemand(mc, feet, alembics);
    }

    private DistillationDemand liveDemand(Minecraft mc, BlockPos3 feet, List<AlembicSnapshot> alembics) {
        var jars = ThaumcraftMagicBridge.scanNearbyJars(mc.theWorld, matrixPos, feet);
        var altar = InfusionPlanner.computeEssentiaDeficit(activeRecipe.aspects, jars);
        return DistillationDemand.from(altar, StationRegistry.get().getAvailableStockReadOnly(mc.thePlayer),
                failedStorageFetchKeys, alembics);
    }

    private List<ItemKey> planDistillation(Minecraft mc, InfusionRecipeInfo recipe, DistillationDemand demand,
                                            Set<ItemKey> excluded, List<AlchemyFurnaceSnapshot> furnaces,
                                            List<AlembicSnapshot> alembics) {
        List<ItemKey> protectedItems = new ArrayList<>(recipe.components);
        protectedItems.add(recipe.centralInput);
        protectedItems.add(recipe.output);
        protectedItems.addAll(excluded);
        return Tc4AspectMaterials.get().plan(mc, demand.toDistill(), protectedItems, null, Map.of(),
                aspects -> furnaces.stream().anyMatch(f -> f.bufferedVis == 0 && recovery.accepts(f.pos, alembics, aspects)));
    }

    private void tickLoadAlchemyFurnace(Minecraft mc) {
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        AlchemyFurnaceSnapshot snapshot = activeFurnacePos != null
                && StorageAccessConfig.get().isStationPermitted(activeFurnacePos, feet)
                ? ThaumcraftMagicBridge.readAlchemyFurnace(mc.theWorld, activeFurnacePos) : null;
        if (snapshot == null) {
            abortSafe(mc, RtsI18n.zhEn("炼金炉已失效或禁止访问", "Alchemical Furnace missing or denied"));
            return;
        }
        if (furnaceOpenAction != null) {
            IExecutionStep.Status st = furnaceOpenAction.tick(mc);
            if (st == IExecutionStep.Status.RUNNING) {
                statusText = RtsI18n.zhEn("正在前往炼金炉装填蒸馏原料…", "Opening Alchemical Furnace…");
                return;
            }
            if (st == IExecutionStep.Status.FAILED) {
                String why = furnaceOpenAction.getFailureReason();
                furnaceOpenAction = null;
                abortSafe(mc, RtsI18n.zhEn("打开炼金炉失败：", "Failed to open Alchemical Furnace: ") + why);
                return;
            }
            furnaceOpenAction = null;
            furnaceWindow = HeadlessContainerHelper.getOpenServerContainer(mc);
        }
        Container c = furnaceWindow;
        if (c == null || c != HeadlessContainerHelper.getOpenServerContainer(mc)) {
            clicker.clear();
            furnaceWindow = null;
            phase = recovery.hasPendingDose() ? Phase.WAIT_DISTILL : Phase.PREPARE_ESSENTIA;
            waitTicks = 0;
            return;
        }
        Object furnace = mc.theWorld.getTileEntity(activeFurnacePos.x, activeFurnacePos.y, activeFurnacePos.z);
        if (c.inventorySlots.size() < 2 || c.getSlot(0).inventory != furnace || c.getSlot(1).inventory != furnace) {
            abortSafe(mc, RtsI18n.zhEn("炼金炉窗口已变化，停止投料", "Alchemical Furnace window changed"));
            return;
        }
        if (!clicker.isIdle()) {
            clicker.tick(mc);
            return;
        }
        if (pendingDistillFeedItem != null) {
            loadOneDistillationItem(mc, feet, c, snapshot);
            return;
        }
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        furnaceWindow = null;
        phase = Phase.WAIT_DISTILL;
        waitTicks = 0;
        statusText = RtsI18n.zhEn("正在蒸馏源质：", "Distilling essentia: ") + currentMissingAspect;
    }

    private void loadOneDistillationItem(Minecraft mc, BlockPos3 feet, Container c, AlchemyFurnaceSnapshot snapshot) {
        Slot input = c.getSlot(0);
        Slot fuel = c.getSlot(1);
        if (input.getHasStack()) {
            abortSafe(mc, RtsI18n.zhEn("炼金炉中已有其他原料，已保留", "Existing furnace input left untouched"));
            return;
        }
        Slot feed = null;
        for (int i = 2; i < c.inventorySlots.size(); i++) {
            Slot slot = c.getSlot(i);
            if (slot.inventory == mc.thePlayer.inventory && slot.getHasStack()
                    && !Tc4CrucibleAutoController.CruciblePlanner.isProtectedFeedStack(slot.getStack())
                    && pendingDistillFeedItem.equals(ItemKeyAdapter.fromStack(slot.getStack()))) {
                feed = slot;
                break;
            }
        }
        if (feed == null) {
            abortSafe(mc, RtsI18n.zhEn("蒸馏原料已变化，未投料", "Distillation feed changed before loading"));
            return;
        }
        List<AlembicSnapshot> current = ThaumcraftMagicBridge.scanPermittedAlembics(mc.theWorld, matrixPos, feet, 32);
        DistillationDemand demand = liveDemand(mc, feet, current);
        if (!Tc4AspectMaterials.get().allows(mc, feed.getStack(), demand.toDistill())) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            furnaceWindow = null;
            pendingDistillFeedItem = null;
            phase = Phase.CHECK_ALTAR;
            return;
        }
        Map<String, Integer> yield = ThaumcraftMagicBridge.getItemAspects(feed.getStack());
        if (snapshot.bufferedVis > 0 || !recovery.accepts(activeFurnacePos, current, yield)) {
            abortSafe(mc, RtsI18n.zhEn("炼金炉或蒸馏器已变化，未投料", "Furnace or alembics changed before loading"));
            return;
        }
        // 先备燃料，避免把仅剩的一份煤同时当作原料和燃料。
        if (!snapshot.burning && !fuel.getHasStack()) {
            Slot source = findDistillationFuel(mc, c, feed);
            if (source == null) {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                furnaceWindow = null;
                if (!fetchDistillationFuel(mc)) {
                    abortSafe(mc, RtsI18n.zhEn("炼金炉缺少额外燃料，请准备煤或木炭",
                            "The furnace needs extra fuel. Supply coal or charcoal"));
                }
                return;
            }
            clicker.enqueueMoveExact(c, source, fuel, 1);
        } else {
            if (!recovery.begin(mc, activeFurnacePos, current, yield, demand.toBottle())) {
                abortSafe(mc, recovery.statusText());
                return;
            }
            clicker.enqueueMoveExact(c, feed, input, 1);
            pendingDistillFeedItem = null;
        }
        clicker.tick(mc);
    }

    private void tickWaitDistill(Minecraft mc, BlockPos3 feet) {
        if (recovery.hasPendingDose() || recovery.waitingForOrder()) {
            Tc4EssentiaRecovery.Status result = recovery.tick(mc);
            statusText = recovery.statusText();
            if (result == Tc4EssentiaRecovery.Status.FAILED) abortSafe(mc, statusText);
            else if (result == Tc4EssentiaRecovery.Status.READY) phase = Phase.CHECK_ALTAR;
            return;
        }
        // 进场时炉内已有缓存，只等其排完，不将其记为本任务的投料。
        var current = activeFurnacePos == null || !StorageAccessConfig.get().isStationPermitted(activeFurnacePos, feet)
                ? null : ThaumcraftMagicBridge.readAlchemyFurnace(mc.theWorld, activeFurnacePos);
        if (current == null || current.bufferedVis == 0) {
            phase = Phase.CHECK_ALTAR;
        } else if (waitTicks > 2400) {
            abortSafe(mc, RtsI18n.zhEn("炼金炉中的源质无法排出，请检查蒸馏器", "Furnace blocked; check the alembics"));
        } else {
            cooldownTicks = 10;
            statusText = RtsI18n.zhEn("等待炼金炉排出已有源质", "Waiting for the existing batch to drain");
        }
    }

    private void tickCollectAlembicJar(Minecraft mc) {
        if (activeAlembicPos == null) {
            phase = Phase.CHECK_ALTAR;
            return;
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!StorageAccessConfig.get().isStationPermitted(activeAlembicPos, feet)) {
            abortSafe(mc, RtsI18n.zhEn("蒸馏器超出工作区或被禁止访问", "Alembic outside work area or denied"));
            return;
        }
        AlembicSnapshot al = ThaumcraftMagicBridge.readAlembic(mc.theWorld, activeAlembicPos);
        if (al == null || al.amount <= 0 || !currentMissingAspect.equals(al.aspectTag)) {
            phase = findFilledJarSlotForAspect(mc, currentMissingAspect) >= 0
                    ? Phase.PLACE_FILLED_JAR : Phase.CHECK_ALTAR;
            retryClicks = 0;
            return;
        }
        if (!walkToBlock(mc, activeAlembicPos)) return;
        int emptyJarSlot = Tc4EssentiaRecovery.findEmptyJarSlot(mc);
        if (emptyJarSlot < 0) {
            phase = Phase.PREPARE_ESSENTIA;
            return;
        }
        if (mc.thePlayer.inventory.getFirstEmptyStack() < 0) {
            abortSafe(mc, RtsI18n.zhEn("请留一个背包空位收取源质罐", "Free one inventory slot for the filled jar"));
            return;
        }
        if (!selectHotbarSlot(mc, emptyJarSlot)) return;
        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, activeAlembicPos);
        if (hit == null) return;
        if (++retryClicks > 6) {
            abortSafe(mc, RtsI18n.zhEn("从蒸馏器收取源质罐超时", "Timed out drawing essentia from alembic"));
            return;
        }
        InputOverrideHandler.rightClickBlockWithSneak(mc, mc.thePlayer.inventory.getCurrentItem(), hit, false);
        cooldownTicks = CLICK_COOLDOWN_TICKS;
        statusText = RtsI18n.zhEn("正在用空罐收取蒸馏器源质：", "Collecting from alembic: ") + al.aspectTag;
    }

    private void tickPlaceFilledJar(Minecraft mc, BlockPos3 feet) {
        int jarSlot = findFilledJarSlotForAspect(mc, currentMissingAspect);
        if (jarSlot < 0) {
            phase = Phase.CHECK_ALTAR;
            return;
        }
        Set<BlockPos3> avoid = new HashSet<>();
        avoid.add(matrixPos);
        avoid.add(InfusionPlanner.centralPedestalOf(matrixPos));
        for (PedestalSnapshot p : ThaumcraftMagicBridge.scanInfusionPedestals(mc.theWorld, matrixPos, feet)) {
            avoid.add(p.pos);
        }
        List<JarSnapshot> nearby = ThaumcraftMagicBridge.scanNearbyJars(mc.theWorld, matrixPos, feet);
        if (!InfusionPlanner.computeEssentiaDeficit(activeRecipe.aspects, nearby).containsKey(currentMissingAspect)) {
            phase = Phase.CHECK_ALTAR;
            return;
        }
        for (JarSnapshot j : nearby) {
            avoid.add(j.pos);
        }
        BlockPos3 spot = InfusionPlanner.findOpenJarSpot(matrixPos, avoid, pos -> canPlaceJarAt(mc, pos, feet));
        if (spot == null) {
            abortSafe(mc, RtsI18n.zhEn("注魔矩阵周围没有安全空地可摆放新源质罐",
                    "No open floor space near matrix to place filled jar"));
            return;
        }
        BlockPos3 support = spot.down();
        if (!walkToBlock(mc, support)) return;
        BlockPos3 liveFeet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!StorageAccessConfig.get().isStationPermitted(spot, liveFeet)
                || !StorageAccessConfig.get().isStationPermitted(support, liveFeet)) {
            abortSafe(mc, RtsI18n.zhEn("源质罐落点超出工作区或被禁止访问", "Jar placement spot outside work area or denied"));
            return;
        }
        if (!selectHotbarSlot(mc, jarSlot)) return;
        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockSideHit(mc, support, ForgeDirection.UP, false);
        if (hit == null) {
            abortSafe(mc, RtsI18n.zhEn("无法对准源质罐落点：", "Cannot reach jar placement spot: ") + spot);
            return;
        }
        if (++retryClicks > 6) {
            abortSafe(mc, RtsI18n.zhEn("摆放源质罐超时", "Timed out placing essentia jar"));
            return;
        }
        InputOverrideHandler.rightClickBlockWithSneak(mc, mc.thePlayer.inventory.getCurrentItem(), hit, false);
        cooldownTicks = CLICK_COOLDOWN_TICKS;
        statusText = RtsI18n.zhEn("正在摆放源质罐：", "Placing essentia jar: ") + currentMissingAspect;
    }

    private void tickFetchComponents(Minecraft mc) {
        if (fetchAction != null) {
            IExecutionStep.Status st = fetchAction.tick(mc);
            if (st == IExecutionStep.Status.DONE) {
                fetchAction = null;
                cooldownTicks = MagicTaskGuards.AFTER_CONTAINER_TICKS;
                return;
            } else if (st == IExecutionStep.Status.FAILED) {
                String why = fetchAction.getFailureReason();
                fetchAction = null;
                abortSafe(mc, RtsI18n.zhEn("获取注魔材料失败：", "Failed to fetch infusion ingredient: ") + why);
                return;
            } else {
                return;
            }
        }
        // 统计本轮所需的全部物品（中心物品 + 所有外围组件）
        Map<ItemKey, Integer> needed = new LinkedHashMap<>();
        BlockPos3 centerPos = InfusionPlanner.centralPedestalOf(matrixPos);
        PedestalSnapshot center = ThaumcraftMagicBridge.readPedestal(mc.theWorld, centerPos);
        if (center == null || center.isEmpty()) {
            needed.merge(activeRecipe.centralInput, 1, Integer::sum);
        }
        for (int i = placedComponentIdx; i < pendingComponents.size(); i++) {
            needed.merge(pendingComponents.get(i), 1, Integer::sum);
        }
        for (Map.Entry<ItemKey, Integer> e : needed.entrySet()) {
            int have = countOreEquivalentInPlayerInv(mc, e.getKey());
            if (have < e.getValue()) {
                int miss = e.getValue() - have;
                DirectFetchAction fa = new DirectFetchAction(e.getKey(), miss);
                if (fa.start(mc)) {
                    fetchAction = fa;
                    statusText = RtsI18n.zhEn("正在取注魔材料：", "Fetching infusion item: ")
                            + e.getKey().displayName + " ×" + miss;
                    return;
                }
                abortSafe(mc, RtsI18n.zhEn("背包与仓储中缺少注魔材料：", "Missing infusion material: ")
                        + e.getKey().displayName + " ×" + miss);
                return;
            }
        }
        phase = Phase.PLACE_PEDESTALS;
        retryClicks = 0;
    }

    private void tickPlacePedestals(Minecraft mc) {
        if (placedComponentIdx >= pendingComponents.size()) {
            phase = Phase.PLACE_CENTER;
            retryClicks = 0;
            return;
        }
        BlockPos3 pedPos = assignedPedestals.get(placedComponentIdx);
        ItemKey comp = pendingComponents.get(placedComponentIdx);
        PedestalSnapshot ped = ThaumcraftMagicBridge.readPedestal(mc.theWorld, pedPos);
        if (ped == null) {
            abortSafe(mc, RtsI18n.zhEn("目标基座已消失：", "Pedestal missing: ") + pedPos);
            return;
        }
        if (!ped.isEmpty()) {
            if (retryClicks > 0 && ThaumcraftMagicBridge.itemsOreEquivalent(ped.item, comp)) {
                placedComponentIdx++;
                retryClicks = 0;
                return;
            }
            abortSafe(mc, RtsI18n.zhEn("外围基座已被其他物品占用，已保护停止", "Outer pedestal occupied; protected"));
            return;
        }
        if (!walkToBlock(mc, pedPos)) return;
        if (!StorageAccessConfig.get().isStationPermitted(pedPos, InputOverrideHandler.getPlayerFeet(mc.thePlayer))) {
            abortSafe(mc, RtsI18n.zhEn("外围基座超出工作区或被禁止访问", "Outer pedestal outside work area or denied"));
            return;
        }
        int slot = findOreEquivalentSlot(mc, comp);
        if (slot < 0) {
            phase = Phase.FETCH_COMPONENTS;
            return;
        }
        if (!selectHotbarSlot(mc, slot)) return;
        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, pedPos);
        if (hit == null) return;
        if (++retryClicks > 6) {
            abortSafe(mc, RtsI18n.zhEn("向基座摆放物品超时：", "Timed out placing on pedestal: ") + comp.displayName);
            return;
        }
        InputOverrideHandler.rightClickBlockWithSneak(mc, mc.thePlayer.inventory.getCurrentItem(), hit, false);
        cooldownTicks = CLICK_COOLDOWN_TICKS;
        statusText = RtsI18n.zhEn("摆放外围材料 (", "Placing pedestal item (")
                + (placedComponentIdx + 1) + "/" + pendingComponents.size() + "): " + comp.displayName;
    }

    private void tickPlaceCenter(Minecraft mc) {
        BlockPos3 centerPos = InfusionPlanner.centralPedestalOf(matrixPos);
        PedestalSnapshot center = ThaumcraftMagicBridge.readPedestal(mc.theWorld, centerPos);
        if (center == null) {
            abortSafe(mc, RtsI18n.zhEn("中心基座不存在", "Central pedestal missing"));
            return;
        }
        if (!center.isEmpty()) {
            if (retryClicks > 0 && ThaumcraftMagicBridge.itemsOreEquivalent(center.item, activeRecipe.centralInput)) {
                phase = Phase.ACTIVATE_MATRIX;
                retryClicks = 0;
                return;
            }
            abortSafe(mc, RtsI18n.zhEn("中心基座已被其他物品占用，已保护停止", "Central pedestal occupied; protected"));
            return;
        }
        if (!walkToBlock(mc, centerPos)) return;
        if (!StorageAccessConfig.get().isStationPermitted(centerPos, InputOverrideHandler.getPlayerFeet(mc.thePlayer))) {
            abortSafe(mc, RtsI18n.zhEn("中心基座超出工作区或被禁止访问", "Central pedestal outside work area or denied"));
            return;
        }
        int slot = findOreEquivalentSlot(mc, activeRecipe.centralInput);
        if (slot < 0) {
            phase = Phase.FETCH_COMPONENTS;
            return;
        }
        if (!selectHotbarSlot(mc, slot)) return;
        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, centerPos);
        if (hit == null) return;
        if (++retryClicks > 6) {
            abortSafe(mc, RtsI18n.zhEn("向中心基座摆放核心物品超时", "Timed out placing central item"));
            return;
        }
        InputOverrideHandler.rightClickBlockWithSneak(mc, mc.thePlayer.inventory.getCurrentItem(), hit, false);
        cooldownTicks = CLICK_COOLDOWN_TICKS;
        statusText = RtsI18n.zhEn("摆放中心物品：", "Placing central item: ") + activeRecipe.centralInput.displayName;
    }

    private void tickActivateMatrix(Minecraft mc, MatrixSnapshot matrix) {
        if (matrix.crafting) {
            ownInfusionStarted = true;
            phase = Phase.WAIT_INFUSION;
            waitTicks = 0;
            statusText = RtsI18n.zhEn("注魔进行中 (", "Infusion running (") + completedCount + "/" + targetCount + ")…";
            return;
        }
        if (!walkToBlock(mc, matrixPos)) return;
        int wandSlot = findWandSlot(mc);
        if (wandSlot < 0) {
            abortSafe(mc, RtsI18n.zhEn("背包未找到法杖，无法开启注魔", "Wand missing from inventory"));
            return;
        }
        if (!selectHotbarSlot(mc, wandSlot)) return;
        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, matrixPos);
        if (hit == null) return;
        if (++retryClicks > 8) {
            abortSafe(mc, RtsI18n.zhEn("法杖右键注魔矩阵未能启动，请检查祭坛结构与配方匹配",
                    "Matrix did not start crafting; check altar structure and recipe"));
            return;
        }
        InputOverrideHandler.rightClickBlockWithSneak(mc, mc.thePlayer.inventory.getCurrentItem(), hit, false);
        ownInfusionStarted = true;
        cooldownTicks = 12;
        statusText = matrix.active
                ? RtsI18n.zhEn("正在用法杖启动注魔…", "Activating infusion with wand…")
                : RtsI18n.zhEn("正在用法杖激活注魔矩阵…", "Forming Infusion Matrix with wand…");
    }

    private void tickWaitInfusion(Minecraft mc, MatrixSnapshot matrix) {
        BlockPos3 centerPos = InfusionPlanner.centralPedestalOf(matrixPos);
        PedestalSnapshot center = ThaumcraftMagicBridge.readPedestal(mc.theWorld, centerPos);
        if (!matrix.crafting) {
            if (center != null && !center.isEmpty()
                    && InfusionPlanner.matchesInfusionOutput(
                            center.item, center.itemNbt, activeRecipe.output, activeRecipe.outputNbt)) {
                phase = Phase.COLLECT_RESULT;
                retryClicks = 0;
                return;
            }
            if (++waitTicks > 40) {
                // 注魔停止但中心基座不是预期成品（掉料/被打断/配方不符）：保留现场并提示，绝不自动重做或误取！
                String actual = (center == null || center.isEmpty())
                        ? RtsI18n.zhEn("空", "empty") : center.item.displayName;
                abortSafe(mc, RtsI18n.zhEn("注魔结束但中心基座物品与目标成品不符（当前：",
                        "Infusion stopped but central item does not match expected output (found: ")
                        + actual + RtsI18n.zhEn("），已保留现场停止，未自动重做", "); preserved scene without retrying"));
                return;
            }
            return;
        }
        waitTicks = 0;
        String remSummary = matrix.remainingEssentia.isEmpty()
                ? RtsI18n.zhEn("吸收基座物品中…", "Absorbing pedestal items…")
                : RtsI18n.zhEn("吸收源质中：", "Drawing essentia: ") + matrix.remainingEssentia;
        statusText = RtsI18n.zhEn("注魔进行中 (", "Infusing (") + completedCount + "/" + targetCount + ") · " + remSummary;
        cooldownTicks = 6;
    }

    private void tickCollectResult(Minecraft mc) {
        BlockPos3 centerPos = InfusionPlanner.centralPedestalOf(matrixPos);
        PedestalSnapshot center = ThaumcraftMagicBridge.readPedestal(mc.theWorld, centerPos);
        if (center == null || center.isEmpty()) {
            phase = Phase.WAIT_PICKUP;
            waitTicks = 0;
            return;
        }
        if (!InfusionPlanner.matchesInfusionOutput(
                center.item, center.itemNbt, activeRecipe.output, activeRecipe.outputNbt)) {
            abortSafe(mc, RtsI18n.zhEn("中心基座物品并非预期成品，已保留现场停止：",
                    "Central pedestal item is not expected output; stopped: ") + center.item.displayName);
            return;
        }
        if (!walkToBlock(mc, centerPos)) return;
        if (!StorageAccessConfig.get().isStationPermitted(centerPos, InputOverrideHandler.getPlayerFeet(mc.thePlayer))) {
            abortSafe(mc, RtsI18n.zhEn("中心基座超出工作区或被禁止访问", "Central pedestal outside work area or denied"));
            return;
        }
        int emptySlot = mc.thePlayer.inventory.getFirstEmptyStack();
        if (emptySlot < 0) {
            statusText = RtsI18n.zhEn("背包已满，腾出一格后自动收取注魔成品",
                    "Free one inventory slot to collect the infusion output automatically");
            cooldownTicks = CLICK_COOLDOWN_TICKS;
            return;
        }
        if (!selectHotbarSlot(mc, emptySlot)) return;
        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, centerPos);
        if (hit == null) return;
        if (++retryClicks > 6) {
            abortSafe(mc, RtsI18n.zhEn("从中心基座收取成品超时", "Timed out collecting infusion result"));
            return;
        }
        if (retryClicks == 1) {
            invOutBeforeCollect = countStrictOutputInPlayerInv(mc, activeRecipe);
        }
        InputOverrideHandler.rightClickBlockWithSneak(mc, null, hit, false);
        cooldownTicks = CLICK_COOLDOWN_TICKS;
        statusText = RtsI18n.zhEn("正在收取注魔成品：", "Collecting infusion output: ") + activeRecipe.output.displayName;
    }

    private void tickWaitPickup(Minecraft mc) {
        // 基座空手取出存在拾取延迟：仅在背包实收完整产物数量后才计数，超时保留现场中止绝不盲目自增或重做！
        waitTicks++;
        int nowOut = countStrictOutputInPlayerInv(mc, activeRecipe);
        int gained = nowOut - invOutBeforeCollect;
        if (gained >= activeRecipe.outputCount) {
            completedCount += Math.max(1, gained / Math.max(1, activeRecipe.outputCount));
            ownInfusionStarted = false;
            statusText = RtsI18n.zhEn("已确认实收注魔成品 (", "Confirmed infusion output (")
                    + completedCount + "/" + targetCount + ")";
            phase = Phase.CHECK_ALTAR;
            return;
        }
        if (waitTicks >= PICKUP_DELAY_WAIT_TICKS) {
            abortSafe(mc, RtsI18n.zhEn("成品拾取超时，未确认完整入包；已保留现场停止，请检查掉落物（未自动重做）",
                    "Output pickup timed out without full confirmation; stopped safely without retrying"));
        }
    }

    /** 启动前预览若缺源质时将用于炼金炉蒸馏的原料，让玩家在启动前明确知晓。 */
    public String previewDistillFeedSummary(Minecraft mc, InfusionRecipeInfo recipe, BlockPos3 preferredMatrix) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || recipe == null) return "";
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        BlockPos3 mat = null;
        if (preferredMatrix != null) {
            if (!StorageAccessConfig.get().isStationPermitted(preferredMatrix, feet)
                    || ThaumcraftMagicBridge.readMatrix(mc.theWorld, preferredMatrix) == null) {
                return "";
            }
            mat = preferredMatrix;
        } else {
            List<MatrixSnapshot> list = ThaumcraftMagicBridge.scanPermittedMatrices(mc, feet, 48);
            if (!list.isEmpty()) mat = list.get(0).pos;
        }
        if (mat == null) return "";
        List<JarSnapshot> jars = ThaumcraftMagicBridge.scanNearbyJars(mc.theWorld, mat, feet);
        Map<String, Integer> deficit = InfusionPlanner.computeEssentiaDeficit(recipe.aspects, jars);
        if (deficit.isEmpty()) {
            return RtsI18n.zhEn("源质罐状态：附近罐子已足够，无需蒸馏", "Essentia jars: sufficient nearby");
        }
        var alembics = ThaumcraftMagicBridge.scanPermittedAlembics(mc.theWorld, mat, feet, 32);
        var furnaces = ThaumcraftMagicBridge.scanPermittedAlchemyFurnaces(mc.theWorld, mat, feet, 32);
        var demand = DistillationDemand.from(deficit, StationRegistry.get().getAvailableStockReadOnly(mc.thePlayer),
                Set.of(), alembics);
        if (demand.toDistill().isEmpty()) {
            return RtsI18n.zhEn("已有源质足够，将取罐或收取蒸馏器", "Enough essentia in jars or alembics");
        }
        if (furnaces.isEmpty() || alembics.isEmpty()) {
            return RtsI18n.zhEn("缺少可用的炼金炉或蒸馏器", "No available alchemical furnace or alembic");
        }
        List<ItemKey> feed = planDistillation(mc, recipe, demand, Set.of(), furnaces, alembics);
        if (feed.isEmpty()) {
            return RtsI18n.zhEn("检查「要素用料」和蒸馏器：", "Check Aspect Sources and alembics: ") + demand.toDistill();
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (ItemKey k : feed) counts.merge(k.displayName, 1, Integer::sum);
        StringBuilder sb = new StringBuilder(RtsI18n.zhEn("预计蒸馏料：", "Distill feed: "));
        boolean first = true;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (!first) sb.append(", ");
            first = false;
            sb.append(e.getKey()).append("×").append(e.getValue());
        }
        return sb.toString();
    }

    private static int countStrictOutputInPlayerInv(Minecraft mc, InfusionRecipeInfo recipe) {
        if (recipe == null || recipe.output == null) return 0;
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0) continue;
            ItemKey k = ItemKeyAdapter.fromStack(st);
            String nbt = ThaumcraftMagicBridge.stackNbtSignature(st);
            if (InfusionPlanner.matchesInfusionOutput(k, nbt, recipe.output, recipe.outputNbt)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    private boolean walkToBlock(Minecraft mc, BlockPos3 target) {
        if (InputOverrideHandler.findReachableBlockHit(mc, target) != null
                && mc.thePlayer.getDistanceSq(target.x + 0.5D, target.y + 0.5D, target.z + 0.5D) <= 18.0D) {
            NavigationEngine.get().cancel();
            pathStarted = false;
            walkTicks = 0;
            return true;
        }
        walkTicks++;
        if (walkTicks > 600) {
            abortSafe(mc, RtsI18n.zhEn("无法到达目标方块 ", "Cannot reach block ") + target);
            return false;
        }
        if (!pathStarted || !NavigationEngine.get().isBusy()) {
            BlockPos3 stand = InputOverrideHandler.findBestLineOfSightStandPos(mc, target);
            pathStarted = true;
            if (stand != null) {
                NavigationEngine.get().setGoalAndPath(Goals.block(stand));
            } else {
                NavigationEngine.get().setGoalAndPath(Goals.near(target.x, target.y, target.z, 2));
            }
        }
        return false;
    }

    private boolean canPlaceJarAt(Minecraft mc, BlockPos3 pos, BlockPos3 feet) {
        BlockPos3 support = pos.down();
        if (!StorageAccessConfig.get().isStationPermitted(pos, feet)
                || !StorageAccessConfig.get().isStationPermitted(support, feet)) {
            return false;
        }
        if (!mc.theWorld.isAirBlock(pos.x, pos.y, pos.z)) return false;
        if (mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) != null) return false;
        if (mc.theWorld.getTileEntity(support.x, support.y, support.z) != null) return false;
        Block below = mc.theWorld.getBlock(support.x, support.y, support.z);
        return below != null && below.isOpaqueCube();
    }

    private boolean selectHotbarSlot(Minecraft mc, int slot) {
        if (slot < 0) return false;
        if (slot >= 9) {
            int targetHotbar = findEmptyHotbarSlot(mc);
            if (targetHotbar < 0) targetHotbar = 8;
            HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slot, targetHotbar, false);
            cooldownTicks = 4;
            return false;
        }
        mc.thePlayer.inventory.currentItem = slot;
        mc.playerController.updateController();
        return true;
    }

    private static int findWandSlot(Minecraft mc) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < inv.length; i++) {
            if (ThaumcraftMagicBridge.isWand(inv[i])) return i;
        }
        return -1;
    }

    public static ItemKey findBestFilledJarKeyInStock(Map<ItemKey, Integer> stock,
                                                      String wantedAspect,
                                                      int wantedAmount) {
        return findBestFilledJarKeyInStock(stock, wantedAspect, wantedAmount, Collections.emptySet());
    }

    /**
     * 在仓储汇总中查找精确包含 {@code wantedAspect} 的满源质罐键（优先一次满足缺口量，其次存量最高），
     * 跳过本次已尝试失败的键，绝不选取错误源质的罐子，也不在失败箱子上无限循环。
     */
    public static ItemKey findBestFilledJarKeyInStock(Map<ItemKey, Integer> stock,
                                                      String wantedAspect,
                                                      int wantedAmount,
                                                      Set<ItemKey> excludedKeys) {
        if (stock == null || stock.isEmpty() || wantedAspect == null || wantedAspect.isEmpty()) return null;
        String target = wantedAspect.toLowerCase(java.util.Locale.ROOT);
        ItemKey bestExactOrEnough = null;
        int bestEnoughAmt = Integer.MAX_VALUE;
        ItemKey bestPartial = null;
        int bestPartialAmt = 0;
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            ItemKey k = e.getKey();
            Integer cnt = e.getValue();
            if (k == null || cnt == null || cnt <= 0) continue;
            if (excludedKeys != null && excludedKeys.contains(k)) continue;
            if (!ItemKeyAdapter.MatchLogic.hasMatchingBaseRegistry(ThaumcraftMagicBridge.FILLED_JAR_ID, k.registryId)) {
                continue;
            }
            Map<String, Integer> jarAsp = ThaumcraftMagicBridge.parseFilledJarKeySuffix(k.registryId);
            if (jarAsp.isEmpty()) {
                ItemStack sample = ItemKeyAdapter.toStack(k, 1);
                jarAsp = ThaumcraftMagicBridge.readFilledJarItemAspects(sample);
            }
            int amt = jarAsp.getOrDefault(target, 0);
            if (amt <= 0) continue;
            if (amt >= wantedAmount) {
                if (amt < bestEnoughAmt) {
                    bestEnoughAmt = amt;
                    bestExactOrEnough = k;
                }
            } else if (amt > bestPartialAmt) {
                bestPartialAmt = amt;
                bestPartial = k;
            }
        }
        return bestExactOrEnough != null ? bestExactOrEnough : bestPartial;
    }

    private static int findFilledJarSlotForAspect(Minecraft mc, String aspectTag) {
        if (aspectTag == null || aspectTag.isEmpty()) return -1;
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < inv.length; i++) {
            if (!ThaumcraftMagicBridge.isFilledJarItem(inv[i])) continue;
            Map<String, Integer> map = ThaumcraftMagicBridge.readFilledJarItemAspects(inv[i]);
            if (map.getOrDefault(aspectTag, 0) > 0) return i;
        }
        return -1;
    }

    private static int findSafeFeedSlot(Minecraft mc, ItemKey key) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < inv.length; i++) {
            if (inv[i] != null
                    && !Tc4CrucibleAutoController.CruciblePlanner.isProtectedFeedStack(inv[i])
                    && key.equals(ItemKeyAdapter.fromStack(inv[i]))) {
                return i;
            }
        }
        return -1;
    }

    private static int findOreEquivalentSlot(Minecraft mc, ItemKey key) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < inv.length; i++) {
            if (inv[i] == null) continue;
            ItemKey k = ItemKeyAdapter.fromStack(inv[i]);
            if (ThaumcraftMagicBridge.itemsOreEquivalent(k, key)) return i;
        }
        return -1;
    }

    private static int countOreEquivalentInPlayerInv(Minecraft mc, ItemKey target) {
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0) continue;
            ItemKey k = ItemKeyAdapter.fromStack(st);
            if (ThaumcraftMagicBridge.itemsOreEquivalent(k, target)) sum += st.stackSize;
        }
        return sum;
    }

    private static int findEmptyHotbarSlot(Minecraft mc) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < 9; i++) {
            if (inv[i] == null) return i;
        }
        return -1;
    }

    private boolean isSpareFuel(ItemKey key) {
        if (key == null || !"minecraft:coal".equals(key.registryId) || key.meta < 0 || key.meta > 1) return false;
        return !ThaumcraftMagicBridge.itemsOreEquivalent(key, activeRecipe.centralInput)
                && !ThaumcraftMagicBridge.itemsOreEquivalent(key, activeRecipe.output)
                && !Tc4CrucibleAutoController.CruciblePlanner.isProtectedFeedItem(key, activeRecipe.components);
    }

    private Slot findDistillationFuel(Minecraft mc, Container c, Slot feed) {
        for (int i = 2; i < c.inventorySlots.size(); i++) {
            Slot candidate = c.getSlot(i);
            if (candidate.inventory != mc.thePlayer.inventory || !candidate.getHasStack()
                    || (candidate == feed && candidate.getStack().stackSize < 2)) continue;
            ItemStack stack = candidate.getStack();
            if (!Tc4CrucibleAutoController.CruciblePlanner.isProtectedFeedStack(stack)
                    && isSpareFuel(ItemKeyAdapter.fromStack(stack))) return candidate;
        }
        return null;
    }

    private boolean fetchDistillationFuel(Minecraft mc) {
        for (ItemKey key : StationRegistry.get().collectAvailableStock(mc.thePlayer).keySet()) {
            if (!isSpareFuel(key) || failedStorageFetchKeys.contains(key)) continue;
            DirectFetchAction action = new DirectFetchAction(key, 1);
            if (action.start(mc)) {
                fetchAction = action;
                activeFetchKey = key;
                phase = Phase.PREPARE_ESSENTIA;
                statusText = RtsI18n.zhEn("正在取炼金炉燃料：", "Fetching furnace fuel: ") + key.displayName;
                return true;
            }
        }
        return false;
    }
}
