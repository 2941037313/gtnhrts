package com.gtnhrts.features.bloodmagic;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.bloodmagic.BloodMagicBridge;
import com.gtnhrts.compat.bloodmagic.BloodMagicBridge.AltarRecipeInfo;
import com.gtnhrts.compat.bloodmagic.BloodMagicBridge.AltarSnapshot;
import com.gtnhrts.features.MagicTaskGuards;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.api.Rotation;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.actions.DirectFetchAction;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.monster.IMob;
import net.minecraft.item.ItemStack;
import net.minecraft.potion.Potion;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 血魔法（Blood Magic）血祭坛自动献血、回血等待、投料合成与收取控制器（Issue #36）。
 *
 * <p>严格安全守则：
 * <ul>
 *   <li>自动献血必须由玩家在界面显式开启（默认关闭），绝不在后台私自扣血。</li>
 *   <li>严守安全血量底线（最低 >= 4.0 HP = 2 心），血量触底后必须等待回满再继续献血。</li>
 *   <li>检测到异常掉血、附近敌对生物、无法安全进食、灵魂磨损（Soul Fray）、祭坛失联或越权时立即安全中止。</li>
 *   <li>献血前按 {@code SacrificialDagger.getAltar} 真实枚举顺序校验首个命中祭坛必为目标祭坛，防空挥扣血或误献邻坛。</li>
 *   <li>以祭坛真实槽位与玩家背包变化作为合成完成和收取的最终依据，不盲信客户端延迟同步的 progress/tier。</li>
 * </ul>
 * </p>
 */
public final class BloodMagicAutoController {
    private static final BloodMagicAutoController INSTANCE = new BloodMagicAutoController();

    public static final float HARD_MIN_HEALTH_FLOOR = 4.0f;
    public static final float DEFAULT_SAFE_HEALTH_FLOOR = 6.0f;
    public static final float SACRIFICE_HP_COST = 2.0f;
    private static final int SACRIFICE_COOLDOWN_TICKS = 8;
    private static final int CLICK_COOLDOWN_TICKS = 10;
    private static final int PICKUP_DELAY_WAIT_TICKS = 40;
    private static final double HOSTILE_ABORT_RANGE = 8.0D;

    public enum Phase {
        IDLE,
        PAUSED,
        FETCH_INPUT,
        WALK_ALTAR,
        SACRIFICE,
        WAIT_HEAL,
        INSERT_INPUT,
        WAIT_CRAFT,
        COLLECT_OUTPUT,
        WAIT_OUTPUT_PICKUP
    }

    public enum AltarSlotVerdict {
        OK_EMPTY,
        OWN_INPUT_CRAFTING,
        OWN_OUTPUT_READY,
        MISSING_OWN_ITEM,
        UNEXPECTED_FOREIGN_ITEM
    }

    public enum SafetyAction {
        ALLOW_CUT,
        WAIT_FOR_HEAL,
        SKIP_DISABLED,
        ABORT_UNEXPECTED_DAMAGE,
        ABORT_HOSTILE_NEARBY,
        ABORT_LOW_FOOD,
        ABORT_SOUL_FRAY,
        ABORT_NO_TARGET_ALTAR
    }

    /** 纯 Java 可测的献血安全判定策略。 */
    public static final class SafetyPolicy {
        private SafetyPolicy() {}

        public static float clampSafeFloor(float requestedFloor, float maxHealth) {
            float maxAllowed = Math.max(HARD_MIN_HEALTH_FLOOR, maxHealth - SACRIFICE_HP_COST);
            return Math.max(HARD_MIN_HEALTH_FLOOR, Math.min(maxAllowed, requestedFloor));
        }

        public static SafetyAction evaluate(boolean allowSelfSacrifice,
                                            boolean waitingForHeal,
                                            boolean waitForFullHealth,
                                            float currentHp,
                                            float maxHp,
                                            float previousHp,
                                            boolean expectedRecentCut,
                                            float safeHealthFloor,
                                            int foodLevel,
                                            boolean hasRegenPotion,
                                            boolean hasSoulFray,
                                            boolean hostileNearby,
                                            boolean altarResolvesTarget) {
            if (hostileNearby) return SafetyAction.ABORT_HOSTILE_NEARBY;
            if (previousHp > 0f && currentHp < previousHp - 0.1f) {
                float drop = previousHp - currentHp;
                if (!expectedRecentCut || drop > SACRIFICE_HP_COST + 0.6f) {
                    return SafetyAction.ABORT_UNEXPECTED_DAMAGE;
                }
            }
            if (!allowSelfSacrifice) return SafetyAction.SKIP_DISABLED;
            if (hasSoulFray) return SafetyAction.ABORT_SOUL_FRAY;
            if (!altarResolvesTarget) return SafetyAction.ABORT_NO_TARGET_ALTAR;

            float floor = clampSafeFloor(safeHealthFloor, maxHp);
            if (waitingForHeal) {
                float resumeThreshold = waitForFullHealth
                        ? (maxHp - 0.1f)
                        : Math.min(maxHp - 0.1f, floor + SACRIFICE_HP_COST);
                if (currentHp >= resumeThreshold && currentHp - SACRIFICE_HP_COST >= floor) {
                    return SafetyAction.ALLOW_CUT;
                }
                if (foodLevel < 18 && !hasRegenPotion) {
                    return SafetyAction.ABORT_LOW_FOOD;
                }
                return SafetyAction.WAIT_FOR_HEAL;
            }
            if (currentHp - SACRIFICE_HP_COST < floor) {
                if (foodLevel < 18 && !hasRegenPotion) {
                    return SafetyAction.ABORT_LOW_FOOD;
                }
                return SafetyAction.WAIT_FOR_HEAL;
            }
            return SafetyAction.ALLOW_CUT;
        }

        /** 计算启动或持续一次血祭坛合成的目标充血阈值（不高于祭坛容量）。 */
        public static int targetLpBeforeInsert(int liquidRequired, int altarCapacity) {
            if (liquidRequired <= 0) return 0;
            int cap = Math.max(1, altarCapacity);
            if (liquidRequired <= cap) {
                return liquidRequired;
            }
            return Math.max(200, (int) (cap * 0.85D));
        }

        /**
         * 合成进行中触发少量补血的低 LP 风险阈值：
         * 按实际消耗速率给约 12 tick 安全余量（如石板 5 LP/t -> 60 LP），
         * 绝不在 LP 仍充裕（如 180 LP）时无故补血。
         */
        public static int inCraftLowLpTrigger(int consumptionRate, int altarCapacity) {
            int rate = Math.max(1, consumptionRate);
            int cap = Math.max(1, altarCapacity);
            return Math.min(Math.max(40, cap / 4), Math.max(40, Math.min(200, rate * 12)));
        }

        public static boolean shouldTopUpDuringCraft(int currentBlood, int consumptionRate, int altarCapacity) {
            return currentBlood < inCraftLowLpTrigger(consumptionRate, altarCapacity);
        }

        /**
         * 合成进行中触发补血后的单次少量恢复目标：
         * 比触发阈值高出约 16 tick 消耗（如石板 60+80=140 LP），一刀（+200 LP）即可立即回到等待合成，
         * 绝不凭空连切两刀硬补到 400 LP。
         */
        public static int inCraftResumeLp(int consumptionRate, int altarCapacity) {
            int trigger = inCraftLowLpTrigger(consumptionRate, altarCapacity);
            int step = Math.max(60, Math.min(180, Math.max(1, consumptionRate) * 16));
            return Math.min(Math.max(1, altarCapacity), trigger + step);
        }

        /** 严格按背包实增核算成品收取数量，绝不允许 0 实增被强行记为 1。 */
        public static int confirmedOutputGain(int invBefore, int invNow) {
            return Math.max(0, invNow - invBefore);
        }

        /**
         * 结合客户端同步等级与只读结构检测结果计算当前祭坛有效等级：
         * 当结构区块完整加载且 {@code structureTier >= 1} 时以实时结构为准（可立即发现高阶符文被破坏）；
         * 否则回退到已同步的 {@code reportedTier}；T1 祭坛未同步（0）时默认视为 1。
         */
        public static int effectiveAltarTier(int reportedTier, int structureTier, boolean structureChunksLoaded) {
            if (structureTier >= 1 && structureChunksLoaded) {
                return structureTier;
            }
            if (reportedTier >= 1) {
                return reportedTier;
            }
            if (structureTier >= 1) {
                return structureTier;
            }
            return 1;
        }

        /**
         * 校验血祭坛等级是否满足配方要求：
         * <ul>
         *   <li>{@code requiredTier <= 1}：任何存在的血祭坛至少为 T1，即便客户端尚未同步（{@code reportedTier == 0}）也照常放行。</li>
         *   <li>{@code requiredTier > 1}：优先以 {@code UpgradedAltars.isAltarValid} 实时已加载结构结果为准；
         *       既能在首次挥刀/取料/投料前拦截低阶祭坛，也能在运行中升级符文被破坏时立即中止，且绝不误拒真实高阶祭坛。</li>
         * </ul>
         */
        public static boolean isAltarTierSufficient(int requiredTier, int reportedTier,
                                                    int structureTier, boolean structureChunksLoaded) {
            if (requiredTier <= 1) return true;
            if (structureTier >= 1) {
                if (structureTier >= requiredTier) return true;
                if (structureChunksLoaded) return false;
            }
            if (reportedTier >= 1) {
                return reportedTier >= requiredTier;
            }
            return true;
        }

        /** 校验当前血量/LP 状态下是否需要玩家背包携带献祭匕首（已有足够本次合成 LP 时无刀也可正常制作）。 */
        public static boolean requiresKnifeAtStart(boolean allowSelfSacrifice, int currentBlood,
                                                   int liquidRequired, int altarCapacity) {
            if (!allowSelfSacrifice) return false;
            return currentBlood < targetLpBeforeInsert(liquidRequired, altarCapacity);
        }

        /** 校验祭坛当前槽位是否符合本任务预期，保护玩家早已放在祭坛上的其他物品或成品。 */
        public static AltarSlotVerdict validateAltarSlot(boolean ownItemOnAltar,
                                                         ItemKey slotItem,
                                                         ItemKey expectedInput,
                                                         ItemKey expectedOutput) {
            if (!ownItemOnAltar) {
                return slotItem == null ? AltarSlotVerdict.OK_EMPTY : AltarSlotVerdict.UNEXPECTED_FOREIGN_ITEM;
            }
            if (slotItem == null) return AltarSlotVerdict.MISSING_OWN_ITEM;
            if (expectedOutput != null && slotItem.matches(expectedOutput)) return AltarSlotVerdict.OWN_OUTPUT_READY;
            if (expectedInput != null && slotItem.matches(expectedInput)) return AltarSlotVerdict.OWN_INPUT_CRAFTING;
            return AltarSlotVerdict.UNEXPECTED_FOREIGN_ITEM;
        }
    }

    private final AltarMeal meal = new AltarMeal();

    public boolean holdingFood(Minecraft mc) {
        return isActive() && allowSelfSacrifice && meal.holding(mc);
    }

    private Phase phase = Phase.IDLE;
    private Phase pausedFromPhase = Phase.IDLE;
    private AltarRecipeInfo activeRecipe;
    private BlockPos3 altarPos;
    private int targetCount = 1;
    private int completedCount;
    private boolean allowSelfSacrifice;
    private float minSafeHealth = DEFAULT_SAFE_HEALTH_FLOOR;
    private boolean waitForFullHealth = true;
    private boolean waitingForHeal;

    private DirectFetchAction fetchAction;
    private BlockPos3 walkTarget;
    private boolean pathStarted;
    private int walkTicks;
    private int cooldownTicks;
    private int recentCutGraceTicks;
    private int pendingCutVerifyTicks;
    private float hpBeforeCut = -1f;
    private int lpBeforeCut = -1;
    private float lastObservedHp = -1f;
    private World startedWorld;
    private int startedDim = Integer.MIN_VALUE;
    private int waitCraftTicks;
    private int waitPickupTicks;
    private int invCountBeforeAction;
    private int retryClicks;
    private boolean ownItemOnAltar;
    private String statusText = "__IDLE__";
    private String lastActionError = "";

    private BloodMagicAutoController() {}

    public static BloodMagicAutoController get() {
        return INSTANCE;
    }

    public boolean isActive() {
        return phase != Phase.IDLE && phase != Phase.PAUSED;
    }

    public boolean isPaused() {
        return phase == Phase.PAUSED;
    }

    public Phase getPhase() {
        return phase;
    }

    public AltarRecipeInfo getActiveRecipe() {
        return activeRecipe;
    }

    public BlockPos3 getAltarPos() {
        return altarPos;
    }

    public int getTargetCount() {
        return targetCount;
    }

    public int getCompletedCount() {
        return completedCount;
    }

    public boolean isAllowSelfSacrifice() {
        return allowSelfSacrifice;
    }

    /** Applies to the current order, even while paused. Keep checking any click already sent. */
    public boolean disableSelfSacrifice() {
        if (phase == Phase.IDLE || !allowSelfSacrifice) return false;
        allowSelfSacrifice = false;
        waitingForHeal = false;
        return true;
    }

    public float getMinSafeHealth() {
        return minSafeHealth;
    }

    public boolean isWaitForFullHealth() {
        return waitForFullHealth;
    }

    public String getStatusText() {
        if ("__IDLE__".equals(statusText)) return RtsI18n.zhEn("未启动", "Idle");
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
                + " altar=" + altarPos
                + " progress=" + completedCount + "/" + targetCount
                + " selfSacrifice=" + allowSelfSacrifice
                + " phase=" + phase
                + " " + getStatusText();
    }

    /**
     * 启动血祭坛自动合成任务。{@code allowSelfSacrifice} 必须由玩家在界面显式勾选才会扣血献祭。
     */
    public boolean start(Minecraft mc, AltarRecipeInfo recipe, int count, BlockPos3 preferredAltar,
                         boolean allowSelfSacrifice, float minSafeHealth, boolean waitForFullHealth) {
        MagicTaskGuards.ConcurrencyDecision conc = MagicTaskGuards.checkStart(
                isActive(), TaskManager.get().isAutoControlActive());
        if (conc == MagicTaskGuards.ConcurrencyDecision.REJECT_SELF_ALREADY_ACTIVE) {
            return rejectAction(RtsI18n.zhEn("血祭坛任务正在运行，请先暂停或停止后再重新启动",
                    "Blood Altar task is already running; pause or stop it before restarting"));
        }
        if (conc == MagicTaskGuards.ConcurrencyDecision.REJECT_OTHER_TASK_ACTIVE) {
            return rejectAction(RtsI18n.zhEn("已有其他自动化任务正在运行，请先暂停或停止",
                    "Another automation task is already running; stop or pause it first"));
        }
        if (!BloodMagicBridge.isAvailable()) {
            return rejectAction(RtsI18n.zhEn("未检测到血魔法（Blood Magic）模组", "Blood Magic mod not installed"));
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            return rejectAction(RtsI18n.zhEn("请先进入世界", "Must be in a world"));
        }
        if (recipe == null || recipe.input == null || recipe.output == null) {
            return rejectAction(RtsI18n.zhEn("请先选择有效的血祭坛配方", "Select a valid Blood Altar recipe first"));
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        boolean prefPerm = preferredAltar != null && StorageAccessConfig.get().isStationPermitted(preferredAltar, feet);
        boolean prefExists = preferredAltar != null && BloodMagicBridge.readAltar(mc.theWorld, preferredAltar) != null;
        List<BlockPos3> autoCandidates = Collections.emptyList();
        if (preferredAltar == null) {
            List<AltarSnapshot> altars = BloodMagicBridge.scanPermittedAltars(mc, feet, 48);
            autoCandidates = new ArrayList<>(altars.size());
            for (AltarSnapshot a : altars) autoCandidates.add(a.pos);
        }
        MagicTaskGuards.TargetResolution res = MagicTaskGuards.resolveTarget(
                preferredAltar, prefPerm, prefExists, autoCandidates);
        if (!res.isOk()) {
            if (res.error == MagicTaskGuards.TargetError.PREFERRED_DENIED) {
                return rejectAction(RtsI18n.zhEn("指定的血祭坛超出工作区或已被禁止访问：",
                        "Selected Blood Altar is outside work area or denied: ") + preferredAltar);
            }
            if (res.error == MagicTaskGuards.TargetError.PREFERRED_MISSING) {
                return rejectAction(RtsI18n.zhEn("指定的血祭坛已失效、不存在或未加载：",
                        "Selected Blood Altar is missing or unloaded: ") + preferredAltar);
            }
            return rejectAction(RtsI18n.zhEn("工作区与权限范围内未找到可用血祭坛", "No permitted Blood Altar found in range"));
        }
        BlockPos3 chosen = res.target;
        AltarSnapshot snap = BloodMagicBridge.readAltar(mc.theWorld, chosen);
        if (snap == null) {
            return rejectAction(RtsI18n.zhEn("指定的血祭坛已失效或未加载：", "Target Blood Altar missing: ") + chosen);
        }
        // 在第一刀、取料、投料前先校验祭坛真实等级，防止低阶祭坛白扣血或卡等待
        boolean startChunksLoaded = BloodMagicBridge.areAltarStructureChunksLoaded(mc.theWorld, chosen, recipe.minTier);
        if (!SafetyPolicy.isAltarTierSufficient(recipe.minTier, snap.reportedTier, snap.structureTier, startChunksLoaded)) {
            int effTier = SafetyPolicy.effectiveAltarTier(snap.reportedTier, snap.structureTier, startChunksLoaded);
            return rejectAction(RtsI18n.zhEn("血祭坛等级不足：当前 T", "Blood Altar tier too low: current T")
                    + effTier + RtsI18n.zhEn("，该配方需要 T", ", recipe requires T") + recipe.minTier);
        }
        // 绝不接管或收走玩家早已放在祭坛上的任何物品（即使恰好与目标原料或成品同名）
        if (snap.slotItem != null) {
            return rejectAction(RtsI18n.zhEn("血祭坛上已有物品，为保护原有物品请先清空后再启动：",
                    "Blood Altar already holds an item (protected): ") + snap.slotItem.displayName);
        }
        if (SafetyPolicy.requiresKnifeAtStart(allowSelfSacrifice, snap.currentBlood, recipe.liquidRequired, snap.capacity)
                && findKnifeSlot(mc) < 0) {
            return rejectAction(RtsI18n.zhEn("已勾选自动献血且祭坛 LP 不足，但背包未找到献祭匕首（Sacrificial Knife）",
                    "Self-sacrifice enabled and LP insufficient, but Sacrificial Knife not found in inventory"));
        }

        clearOwnTransientStateOnly();
        this.lastActionError = "";
        this.activeRecipe = recipe;
        this.altarPos = chosen;
        this.targetCount = Math.max(1, Math.min(512, count));
        this.completedCount = 0;
        this.ownItemOnAltar = false;
        this.allowSelfSacrifice = allowSelfSacrifice;
        this.minSafeHealth = SafetyPolicy.clampSafeFloor(minSafeHealth, mc.thePlayer.getMaxHealth());
        this.waitForFullHealth = waitForFullHealth;
        this.waitingForHeal = waitForFullHealth && mc.thePlayer.getHealth() < mc.thePlayer.getMaxHealth() - 0.1f;
        this.lastObservedHp = mc.thePlayer.getHealth();
        this.startedWorld = mc.theWorld;
        this.startedDim = mc.thePlayer.dimension;
        this.recentCutGraceTicks = 0;
        this.pendingCutVerifyTicks = 0;
        this.hpBeforeCut = -1f;
        this.lpBeforeCut = -1;
        this.cooldownTicks = 0;
        this.waitCraftTicks = 0;
        this.waitPickupTicks = 0;
        this.retryClicks = 0;
        this.phase = Phase.WALK_ALTAR;
        this.statusText = RtsI18n.zhEn("正在前往血祭坛 ", "Heading to Blood Altar ") + chosen
                + " · " + recipe.output.displayName + " (0/" + this.targetCount + ")";
        GtnhRtsMod.LOG.info("[BloodMagic] Started {} x{} at {} (selfSacrifice={})",
                recipe.output.displayName, this.targetCount, chosen, allowSelfSacrifice);
        return true;
    }

    public void pause() {
        if (!isActive()) return;
        pausedFromPhase = phase;
        phase = Phase.PAUSED;
        cancelTransientActions(Minecraft.getMinecraft());
        lastActionError = "";
        statusText = RtsI18n.zhEn("已暂停 (", "Paused (") + completedCount + "/" + targetCount + ")";
    }

    public boolean resume(Minecraft mc) {
        MagicTaskGuards.ConcurrencyDecision conc = MagicTaskGuards.checkResume(
                phase == Phase.PAUSED, TaskManager.get().isAutoControlActive());
        if (conc == MagicTaskGuards.ConcurrencyDecision.REJECT_NOT_PAUSED) {
            return rejectAction(RtsI18n.zhEn("当前血祭坛任务未处于暂停状态", "Blood Altar task is not paused"));
        }
        if (conc == MagicTaskGuards.ConcurrencyDecision.REJECT_OTHER_TASK_ACTIVE) {
            return rejectAction(RtsI18n.zhEn("已有其他自动化任务正在运行，请先停止或暂停当前任务后再恢复",
                    "Another automation task is active; stop or pause it before resuming"));
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || activeRecipe == null || altarPos == null) {
            return rejectAction(RtsI18n.zhEn("无法恢复血祭坛任务（上下文无效）", "Cannot resume Blood Altar task"));
        }
        if (startedWorld != null && (mc.theWorld != startedWorld || mc.thePlayer.dimension != startedDim)) {
            return rejectAction(RtsI18n.zhEn("已切换世界或维度，无法恢复原血祭坛任务",
                    "World or dimension changed; cannot resume previous Blood Altar task"));
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!StorageAccessConfig.get().isStationPermitted(altarPos, feet)) {
            return rejectAction(RtsI18n.zhEn("目标血祭坛超出工作区或已被禁止访问：",
                    "Target Blood Altar is outside work area or denied: ") + altarPos);
        }
        AltarSnapshot altar = BloodMagicBridge.readAltar(mc.theWorld, altarPos);
        if (altar == null) {
            return rejectAction(RtsI18n.zhEn("目标血祭坛已消失或未加载：",
                    "Target Blood Altar missing or unloaded: ") + altarPos);
        }
        AltarSlotVerdict verdict = SafetyPolicy.validateAltarSlot(
                ownItemOnAltar, altar.slotItem, activeRecipe.input, activeRecipe.output);
        if (verdict == AltarSlotVerdict.UNEXPECTED_FOREIGN_ITEM || verdict == AltarSlotVerdict.MISSING_OWN_ITEM) {
            return rejectAction(RtsI18n.zhEn("血祭坛物品状态已变化，为保护现场已拒绝恢复",
                    "Blood Altar contents changed; refused to resume for safety"));
        }
        if (verdict != AltarSlotVerdict.OWN_OUTPUT_READY) {
            boolean resumeChunksLoaded = BloodMagicBridge.areAltarStructureChunksLoaded(
                    mc.theWorld, altarPos, activeRecipe.minTier);
            if (!SafetyPolicy.isAltarTierSufficient(
                    activeRecipe.minTier, altar.reportedTier, altar.structureTier, resumeChunksLoaded)) {
                int effTier = SafetyPolicy.effectiveAltarTier(
                        altar.reportedTier, altar.structureTier, resumeChunksLoaded);
                return rejectAction(RtsI18n.zhEn("血祭坛等级不足：当前 T", "Blood Altar tier too low: current T")
                        + effTier + RtsI18n.zhEn("，配方需要 T", ", recipe requires T") + activeRecipe.minTier);
            }
        }
        lastObservedHp = mc.thePlayer.getHealth();
        recentCutGraceTicks = 0;
        pendingCutVerifyTicks = 0;
        cooldownTicks = 0;
        lastActionError = "";
        if (verdict == AltarSlotVerdict.OWN_OUTPUT_READY) {
            phase = Phase.COLLECT_OUTPUT;
            retryClicks = 0;
        } else {
            phase = (pausedFromPhase == Phase.IDLE || pausedFromPhase == Phase.PAUSED)
                    ? Phase.WALK_ALTAR : pausedFromPhase;
        }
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
        phase = Phase.IDLE;
        pausedFromPhase = Phase.IDLE;
        ownItemOnAltar = false;
        waitingForHeal = false;
        recentCutGraceTicks = 0;
        pendingCutVerifyTicks = 0;
        cooldownTicks = 0;
        lastObservedHp = -1f;
        lastActionError = "";
        statusText = "__STOPPED__";
    }

    private void abortSafe(Minecraft mc, String reason) {
        cancelTransientActions(mc);
        phase = Phase.IDLE;
        pausedFromPhase = Phase.IDLE;
        ownItemOnAltar = false;
        waitingForHeal = false;
        pendingCutVerifyTicks = 0;
        lastActionError = reason;
        statusText = reason;
        GtnhRtsMod.LOG.warn("[BloodMagic] Aborted safely: {}", reason);
    }

    private void clearOwnTransientStateOnly() {
        fetchAction = null;
        pathStarted = false;
        walkTarget = null;
        walkTicks = 0;
    }

    private void cancelTransientActions(Minecraft mc) {
        meal.stop(mc);
        if (fetchAction != null) {
            try { fetchAction.cancel(mc); } catch (Throwable ignored) {}
            fetchAction = null;
        }
        NavigationEngine.get().cancel();
        pathStarted = false;
        walkTarget = null;
        walkTicks = 0;
    }

    public void tick(Minecraft mc) {
        if (!isActive()) return;
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || activeRecipe == null || altarPos == null
                || (startedWorld != null && (mc.theWorld != startedWorld || mc.thePlayer.dimension != startedDim))) {
            stop();
            return;
        }
        if (completedCount >= targetCount) {
            cancelTransientActions(mc);
            phase = Phase.IDLE;
            statusText = RtsI18n.zhEn("已完成 ", "Completed ") + activeRecipe.output.displayName
                    + " ×" + completedCount;
            return;
        }

        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!StorageAccessConfig.get().isStationPermitted(altarPos, feet)) {
            abortSafe(mc, RtsI18n.zhEn("血祭坛超出工作区或已被禁止访问，已安全停止",
                    "Blood Altar is outside work area or denied; stopped safely"));
            return;
        }
        AltarSnapshot altar = BloodMagicBridge.readAltar(mc.theWorld, altarPos);
        if (altar == null) {
            abortSafe(mc, RtsI18n.zhEn("目标血祭坛已消失或未加载", "Target Blood Altar missing or unloaded"));
            return;
        }
        // 运行中每步复核祭坛等级（升级结构被破坏或客户端同步降级时立即安全中止，收成品阶段除外）
        if (phase != Phase.COLLECT_OUTPUT && phase != Phase.WAIT_OUTPUT_PICKUP) {
            boolean chunksLoaded = BloodMagicBridge.areAltarStructureChunksLoaded(
                    mc.theWorld, altarPos, activeRecipe.minTier);
            if (!SafetyPolicy.isAltarTierSufficient(
                    activeRecipe.minTier, altar.reportedTier, altar.structureTier, chunksLoaded)) {
                int effTier = SafetyPolicy.effectiveAltarTier(
                        altar.reportedTier, altar.structureTier, chunksLoaded);
                abortSafe(mc, RtsI18n.zhEn("血祭坛等级不足（当前 T", "Blood Altar tier too low (current T")
                        + effTier + RtsI18n.zhEn(" < 配方需要 T", " < required T") + activeRecipe.minTier
                        + RtsI18n.zhEn("），请检查祭坛结构，已安全停止", "); check altar upgrades, stopped safely"));
                return;
            }
        }

        // 实时危险监控（非预期掉血 / 周围敌对生物）
        float hp = mc.thePlayer.getHealth();
        boolean hostile = hasNearbyHostile(mc);
        if (hostile) {
            abortSafe(mc, RtsI18n.zhEn("检测到附近存在敌对生物，已中止血魔法操作",
                    "Hostile mob nearby; Blood Magic automation aborted"));
            return;
        }
        if (lastObservedHp > 0f && hp < lastObservedHp - 0.1f) {
            float drop = lastObservedHp - hp;
            if (recentCutGraceTicks <= 0 || drop > SACRIFICE_HP_COST + 0.6f) {
                abortSafe(mc, RtsI18n.zhEn("检测到意外受伤，为保障安全已立即停止",
                        "Unexpected damage detected; aborted immediately for safety"));
                return;
            }
        }
        lastObservedHp = hp;
        if (recentCutGraceTicks > 0) recentCutGraceTicks--;
        // 献血前后检查祭坛物品/目标是否被外力改变（绝不继续对他人/异常物品献血）
        if (phase == Phase.SACRIFICE || phase == Phase.WAIT_HEAL) {
            AltarSlotVerdict preVerdict = SafetyPolicy.validateAltarSlot(
                    ownItemOnAltar, altar.slotItem, activeRecipe.input, activeRecipe.output);
            if (preVerdict == AltarSlotVerdict.UNEXPECTED_FOREIGN_ITEM) {
                abortSafe(mc, RtsI18n.zhEn("献血期间祭坛上出现非本任务物品，已安全停止：",
                        "Foreign item appeared on Blood Altar during sacrifice; stopped: ")
                        + (altar.slotItem != null ? altar.slotItem.displayName : ""));
                return;
            }
            if (preVerdict == AltarSlotVerdict.MISSING_OWN_ITEM) {
                abortSafe(mc, RtsI18n.zhEn("祭坛上的合成原料已消失，已安全停止献血",
                        "Altar crafting item disappeared; stopped sacrifice safely"));
                return;
            }
            if (preVerdict == AltarSlotVerdict.OWN_OUTPUT_READY) {
                meal.stop(mc);
                pendingCutVerifyTicks = 0;
                waitingForHeal = false;
                phase = Phase.COLLECT_OUTPUT;
                retryClicks = 0;
                return;
            }
        }

        // 献血回执确认：等待 HP/LP 真实同步，若扣血却未增加 LP（且祭坛未满）则立即停刀防空切！
        if (pendingCutVerifyTicks > 0) {
            pendingCutVerifyTicks--;
            boolean lpIncreased = lpBeforeCut >= 0 && altar.currentBlood > lpBeforeCut;
            boolean hpDropped = hpBeforeCut > 0f && hp < hpBeforeCut - 0.5f;
            if (lpIncreased) {
                pendingCutVerifyTicks = 0;
                hpBeforeCut = -1f;
                lpBeforeCut = -1;
            } else if (pendingCutVerifyTicks == 0) {
                if (hpDropped && lpBeforeCut >= 0 && altar.currentBlood <= lpBeforeCut
                        && altar.currentBlood < altar.capacity) {
                    abortSafe(mc, RtsI18n.zhEn("献血扣血但祭坛 LP 未增加（疑似空切或命中其他祭坛），已安全停止",
                            "Sacrifice drained HP without increasing altar LP; aborted safely"));
                    return;
                }
                hpBeforeCut = -1f;
                lpBeforeCut = -1;
            } else {
                return;
            }
        }
        if (cooldownTicks > 0) {
            cooldownTicks--;
            return;
        }

        switch (phase) {
            case FETCH_INPUT:
                tickFetchInput(mc);
                break;
            case WALK_ALTAR:
                tickWalkAltar(mc, altar);
                break;
            case SACRIFICE:
            case WAIT_HEAL:
                tickSacrificeOrHeal(mc, altar);
                break;
            case INSERT_INPUT:
                tickInsertInput(mc, altar);
                break;
            case WAIT_CRAFT:
                tickWaitCraft(mc, altar);
                break;
            case COLLECT_OUTPUT:
                tickCollectOutput(mc, altar);
                break;
            case WAIT_OUTPUT_PICKUP:
                tickWaitOutputPickup(mc, altar);
                break;
            default:
                break;
        }
    }

    private void tickFetchInput(Minecraft mc) {
        if (fetchAction == null) {
            int have = countInPlayerInv(mc, activeRecipe.input);
            int need = Math.max(0, (targetCount - completedCount) - have);
            if (need <= 0) {
                phase = Phase.WALK_ALTAR;
                return;
            }
            fetchAction = new DirectFetchAction(activeRecipe.input, need);
            if (!fetchAction.start(mc)) {
                abortSafe(mc, RtsI18n.zhEn("背包与仓储中缺少原料：", "Missing input in inventory and storage: ")
                        + activeRecipe.input.displayName);
                return;
            }
            statusText = RtsI18n.zhEn("正在取料：", "Fetching input: ") + activeRecipe.input.displayName + " ×" + need;
            return;
        }
        IExecutionStep.Status st = fetchAction.tick(mc);
        if (st == IExecutionStep.Status.DONE) {
            fetchAction = null;
            phase = Phase.WALK_ALTAR;
        } else if (st == IExecutionStep.Status.FAILED) {
            String reason = fetchAction.getFailureReason();
            fetchAction = null;
            if (countInPlayerInv(mc, activeRecipe.input) > 0) {
                phase = Phase.WALK_ALTAR;
            } else {
                abortSafe(mc, RtsI18n.zhEn("取料失败：", "Fetch failed: ") + reason);
            }
        }
    }

    private void tickWalkAltar(Minecraft mc, AltarSnapshot altar) {
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        AltarSlotVerdict verdict = SafetyPolicy.validateAltarSlot(
                ownItemOnAltar, altar.slotItem, activeRecipe.input, activeRecipe.output);
        if (verdict == AltarSlotVerdict.OWN_OUTPUT_READY) {
            if (ensureCloseToAltar(mc, false)) {
                phase = Phase.COLLECT_OUTPUT;
                retryClicks = 0;
            }
            return;
        }
        if (verdict == AltarSlotVerdict.UNEXPECTED_FOREIGN_ITEM) {
            abortSafe(mc, RtsI18n.zhEn("祭坛已有非本任务物品，为保护原有物品已停止：",
                    "Altar occupied by foreign item (protected): ")
                    + (altar.slotItem != null ? altar.slotItem.displayName : ""));
            return;
        }
        if (verdict == AltarSlotVerdict.MISSING_OWN_ITEM) {
            abortSafe(mc, RtsI18n.zhEn("祭坛上的本任务物品已消失，已安全停止",
                    "Expected item on altar disappeared; stopped safely"));
            return;
        }
        // 若祭坛空且背包无原料，先去取料
        if (altar.slotItem == null && countInPlayerInv(mc, activeRecipe.input) <= 0) {
            phase = Phase.FETCH_INPUT;
            return;
        }
        if (!ensureCloseToAltar(mc, allowSelfSacrifice)) {
            return;
        }
        if (verdict == AltarSlotVerdict.OWN_INPUT_CRAFTING) {
            phase = Phase.WAIT_CRAFT;
            waitCraftTicks = 0;
            return;
        }
        int targetLp = SafetyPolicy.targetLpBeforeInsert(activeRecipe.liquidRequired, altar.capacity);
        if (altar.currentBlood < targetLp && allowSelfSacrifice) {
            phase = Phase.SACRIFICE;
        } else if (altar.currentBlood < targetLp) {
            statusText = RtsI18n.zhEn("等待祭坛 LP 充足 (", "Waiting for altar LP (")
                    + altar.currentBlood + "/" + targetLp + ")";
            cooldownTicks = 10;
        } else {
            phase = Phase.INSERT_INPUT;
            retryClicks = 0;
        }
    }

    private static double playerFeetY(Minecraft mc) {
        if (mc.thePlayer.boundingBox != null) return mc.thePlayer.boundingBox.minY;
        return InputOverrideHandler.getPlayerFeet(mc.thePlayer).y;
    }

    private boolean ensureCloseToAltar(Minecraft mc, boolean requireDaggerFirstMatch) {
        Set<BlockPos3> allNearby = new HashSet<>(BloodMagicBridge.scanAllNearbyAltarPositions(mc.theWorld, altarPos, 8));
        boolean daggerOk = !requireDaggerFirstMatch
                || altarPos.equals(BloodMagicBridge.resolveFirstDaggerAltar(
                mc.thePlayer.posX, playerFeetY(mc), mc.thePlayer.posZ, allNearby));
        boolean reachOk = InputOverrideHandler.findReachableBlockHit(mc, altarPos) != null;
        if (daggerOk && reachOk) {
            NavigationEngine.get().cancel();
            pathStarted = false;
            walkTicks = 0;
            return true;
        }
        walkTicks++;
        if (walkTicks > 600) {
            abortSafe(mc, RtsI18n.zhEn("无法到达目标血祭坛附近合适站位", "Cannot reach a valid stand position by Blood Altar"));
            return false;
        }
        if (!pathStarted || !NavigationEngine.get().isBusy()) {
            BlockPos3 stand = findBestAltarStandPos(mc, allNearby, requireDaggerFirstMatch);
            if (stand == null) {
                abortSafe(mc, RtsI18n.zhEn("未找到可精准命中目标血祭坛的安全站位",
                        "No safe stand position uniquely resolves this Blood Altar"));
                return false;
            }
            walkTarget = stand;
            pathStarted = true;
            NavigationEngine.get().setGoalAndPath(Goals.block(stand));
            statusText = RtsI18n.zhEn("正在走向血祭坛 ", "Walking to Blood Altar ") + altarPos;
        }
        return false;
    }

    private BlockPos3 findBestAltarStandPos(Minecraft mc, Set<BlockPos3> allNearby, boolean requireDaggerFirstMatch) {
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        BlockPos3 best = null;
        int bestDist = Integer.MAX_VALUE;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (dx == 0 && dz == 0) continue;
                for (int dy = -1; dy <= 2; dy++) {
                    BlockPos3 cand = new BlockPos3(altarPos.x + dx, altarPos.y + dy, altarPos.z + dz);
                    if (!InputOverrideHandler.isStandableTile(mc.theWorld, cand.x, cand.y, cand.z)) continue;
                    if (requireDaggerFirstMatch && !BloodMagicBridge.standPosResolvesTargetAltar(cand, altarPos, allNearby)) {
                        continue;
                    }
                    int d = (cand.x - feet.x) * (cand.x - feet.x)
                            + (cand.y - feet.y) * (cand.y - feet.y)
                            + (cand.z - feet.z) * (cand.z - feet.z);
                    if (d < bestDist) {
                        bestDist = d;
                        best = cand;
                    }
                }
            }
        }
        if (best != null) return best;
        return requireDaggerFirstMatch ? null : InputOverrideHandler.findBestLineOfSightStandPos(mc, altarPos);
    }

    private void tickSacrificeOrHeal(Minecraft mc, AltarSnapshot altar) {
        AltarSlotVerdict verdict = SafetyPolicy.validateAltarSlot(
                ownItemOnAltar, altar.slotItem, activeRecipe.input, activeRecipe.output);
        if (verdict == AltarSlotVerdict.OWN_OUTPUT_READY) {
            waitingForHeal = false;
            phase = Phase.COLLECT_OUTPUT;
            retryClicks = 0;
            return;
        }
        if (verdict == AltarSlotVerdict.UNEXPECTED_FOREIGN_ITEM || verdict == AltarSlotVerdict.MISSING_OWN_ITEM) {
            abortSafe(mc, RtsI18n.zhEn("祭坛物品状态发生变化，已安全停止献血",
                    "Blood Altar slot changed unexpectedly; stopped sacrifice safely"));
            return;
        }
        boolean craftingInProgress = verdict == AltarSlotVerdict.OWN_INPUT_CRAFTING;
        if (!allowSelfSacrifice) {
            meal.stop(mc);
            phase = craftingInProgress ? Phase.WAIT_CRAFT : Phase.WALK_ALTAR;
            return;
        }
        // 合成中仅按实际消耗速率少量补血（一次少量即可回到等待合成，不凭空连切到 400 LP）
        int targetLp = craftingInProgress
                ? SafetyPolicy.inCraftResumeLp(activeRecipe.consumptionRate, altar.capacity)
                : SafetyPolicy.targetLpBeforeInsert(activeRecipe.liquidRequired, altar.capacity);
        if (altar.currentBlood >= targetLp) {
            meal.stop(mc);
            waitingForHeal = false;
            phase = craftingInProgress ? Phase.WAIT_CRAFT : Phase.INSERT_INPUT;
            retryClicks = 0;
            return;
        }
        if (!meal.active() && !ensureCloseToAltar(mc, true)) return;

        Set<BlockPos3> allNearby = new HashSet<>(BloodMagicBridge.scanAllNearbyAltarPositions(mc.theWorld, altarPos, 8));
        boolean resolvesTarget = altarPos.equals(BloodMagicBridge.resolveFirstDaggerAltar(
                mc.thePlayer.posX, playerFeetY(mc), mc.thePlayer.posZ, allNearby));
        SafetyAction action = SafetyPolicy.evaluate(
                allowSelfSacrifice,
                waitingForHeal,
                waitForFullHealth,
                mc.thePlayer.getHealth(),
                mc.thePlayer.getMaxHealth(),
                lastObservedHp,
                recentCutGraceTicks > 0,
                minSafeHealth,
                mc.thePlayer.getFoodStats().getFoodLevel(),
                mc.thePlayer.isPotionActive(Potion.regeneration),
                BloodMagicBridge.hasSoulFray(mc.thePlayer),
                hasNearbyHostile(mc),
                resolvesTarget);

        // 进食时仍按同一套守卫检查祭坛、伤害和灵魂磨损。禁止吃到一半切回匕首。
        if (meal.active() && (action == SafetyAction.ABORT_LOW_FOOD
                || action == SafetyAction.ALLOW_CUT || action == SafetyAction.WAIT_FOR_HEAL)) {
            var result = meal.tick(mc, activeRecipe.input);
            if (result == AltarMeal.Result.BLOCKED) {
                abortSafe(mc, RtsI18n.zhEn("自动进食受阻，请进食后继续", "Could not eat. Eat before resuming."));
            } else if (result == AltarMeal.Result.ATE) {
                meal.stop(mc);
                cooldownTicks = 5;
            }
            return;
        }
        switch (action) {
            case ALLOW_CUT: {
                waitingForHeal = false;
                int knifeSlot = findKnifeSlot(mc);
                if (knifeSlot < 0) {
                    abortSafe(mc, RtsI18n.zhEn("背包中找不到献祭匕首", "Sacrificial Knife missing from inventory"));
                    return;
                }
                if (!selectHotbarSlot(mc, knifeSlot)) return;
                ItemStack held = mc.thePlayer.inventory.getCurrentItem();
                if (!BloodMagicBridge.isSacrificialKnife(held)) {
                    cooldownTicks = 3;
                    return;
                }
                // 朝向空旷斜上方右键空气，确保触发 SacrificialDagger.onItemRightClick 而非点到祭坛或方块
                if (BloodMagicBridge.readAltar(mc.theWorld, altarPos) == null) {
                    abortSafe(mc, RtsI18n.zhEn("目标血祭坛已消失或未加载，已中止防空挥扣血",
                            "Target Blood Altar missing; aborted before self-sacrifice"));
                    return;
                }
                hpBeforeCut = mc.thePlayer.getHealth();
                lpBeforeCut = altar.currentBlood;
                Rotation airRot = new Rotation(mc.thePlayer.rotationYaw, -45.0f);
                InputOverrideHandler.sendUseItemFacing(mc, held, airRot);
                recentCutGraceTicks = 14;
                pendingCutVerifyTicks = 14;
                cooldownTicks = SACRIFICE_COOLDOWN_TICKS;
                phase = Phase.SACRIFICE;
                statusText = RtsI18n.zhEn("献血充能中 LP ", "Sacrificing LP ")
                        + altar.currentBlood + "/" + targetLp
                        + " · HP " + String.format("%.1f/%.1f", mc.thePlayer.getHealth(), mc.thePlayer.getMaxHealth());
                break;
            }
            case WAIT_FOR_HEAL:
                waitingForHeal = true;
                phase = Phase.WAIT_HEAL;
                statusText = RtsI18n.zhEn("等待回满血量 (", "Waiting for full HP (")
                        + String.format("%.1f/%.1f", mc.thePlayer.getHealth(), mc.thePlayer.getMaxHealth())
                        + ") · LP " + altar.currentBlood + "/" + targetLp;
                cooldownTicks = 6;
                break;
            case SKIP_DISABLED:
                phase = (altar.slotItem != null && altar.slotItem.matches(activeRecipe.input))
                        ? Phase.WAIT_CRAFT : Phase.WALK_ALTAR;
                break;
            case ABORT_HOSTILE_NEARBY:
                abortSafe(mc, RtsI18n.zhEn("附近存在敌对生物，已中止献血", "Hostile mob nearby; aborted self-sacrifice"));
                break;
            case ABORT_UNEXPECTED_DAMAGE:
                abortSafe(mc, RtsI18n.zhEn("检测到非献血掉血，已中止", "Unexpected damage detected; aborted"));
                break;
            case ABORT_LOW_FOOD:
                if (meal.start(mc, activeRecipe.input)) {
                    waitingForHeal = true;
                    phase = Phase.WAIT_HEAL;
                    statusText = RtsI18n.zhEn("正在进食，等待自然回血", "Eating to restore natural regeneration");
                    return;
                }
                abortSafe(mc, RtsI18n.zhEn("饱食度不足无法自然回血（需 >= 18），请进食后继续",
                        "Food too low to regenerate (< 18); eat before resuming"));
                break;
            case ABORT_SOUL_FRAY:
                abortSafe(mc, RtsI18n.zhEn("存在灵魂磨损（Soul Fray）效果，已暂停献血",
                        "Soul Fray active; aborted self-sacrifice"));
                break;
            case ABORT_NO_TARGET_ALTAR:
                abortSafe(mc, RtsI18n.zhEn("当前站位无法唯一命中目标血祭坛，已中止防空挥扣血",
                        "Position does not uniquely target altar; aborted to prevent wasted HP"));
                break;
        }
    }

    private void tickInsertInput(Minecraft mc, AltarSnapshot altar) {
        if (altar.slotItem != null) {
            // 仅在本次点击放料后祭坛变为预期原料或成品时认领为本任务物品；点击前已有物品一律保护停止
            if (retryClicks > 0 && altar.slotItem.matches(activeRecipe.output)) {
                ownItemOnAltar = true;
                phase = Phase.COLLECT_OUTPUT;
                retryClicks = 0;
                return;
            }
            if (retryClicks > 0 && altar.slotItem.matches(activeRecipe.input)) {
                ownItemOnAltar = true;
                phase = Phase.WAIT_CRAFT;
                waitCraftTicks = 0;
                retryClicks = 0;
                return;
            }
            abortSafe(mc, RtsI18n.zhEn("祭坛已被其他物品占用，为保护原有物品已停止：",
                    "Altar occupied by another item (protected): ") + altar.slotItem.displayName);
            return;
        }
        int slot = findMatchingSlot(mc, activeRecipe.input);
        if (slot < 0) {
            phase = Phase.FETCH_INPUT;
            return;
        }
        if (!ensureCloseToAltar(mc, false)) return;
        if (!selectHotbarSlot(mc, slot)) return;
        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, altarPos);
        if (hit == null) {
            phase = Phase.WALK_ALTAR;
            return;
        }
        if (++retryClicks > 8) {
            abortSafe(mc, RtsI18n.zhEn("向血祭坛放入原料超时", "Timed out placing input into Blood Altar"));
            return;
        }
        invCountBeforeAction = countInPlayerInv(mc, activeRecipe.input);
        InputOverrideHandler.rightClickBlockWithSneak(mc, mc.thePlayer.inventory.getCurrentItem(), hit, false);
        cooldownTicks = CLICK_COOLDOWN_TICKS;
        statusText = RtsI18n.zhEn("正在放入原料：", "Inserting input: ") + activeRecipe.input.displayName;
    }

    private void tickWaitCraft(Minecraft mc, AltarSnapshot altar) {
        AltarSlotVerdict verdict = SafetyPolicy.validateAltarSlot(
                ownItemOnAltar, altar.slotItem, activeRecipe.input, activeRecipe.output);
        if (verdict == AltarSlotVerdict.OWN_OUTPUT_READY) {
            phase = Phase.COLLECT_OUTPUT;
            retryClicks = 0;
            return;
        }
        if (verdict == AltarSlotVerdict.MISSING_OWN_ITEM) {
            // 短暂宽限同步延迟后仍为空，说明物品已被外力取走，直接安全停止绝不盲目重投
            if (++waitCraftTicks > 30) {
                abortSafe(mc, RtsI18n.zhEn("血祭坛上的原料已消失（可能被手动取走），已安全停止且未自动重投",
                        "Input disappeared from Blood Altar; stopped safely without re-inserting"));
            }
            return;
        }
        if (verdict != AltarSlotVerdict.OWN_INPUT_CRAFTING) {
            abortSafe(mc, RtsI18n.zhEn("祭坛物品变更为非预期物品，已保护停止", "Unexpected item on altar; stopped"));
            return;
        }
        waitCraftTicks++;
        // 仅在 LP 真正低于消耗不足风险阈值时才少量补血（不凭空补到 400 LP）
        if (allowSelfSacrifice && SafetyPolicy.shouldTopUpDuringCraft(
                altar.currentBlood, activeRecipe.consumptionRate, altar.capacity)) {
            phase = Phase.SACRIFICE;
            return;
        }
        statusText = RtsI18n.zhEn("血祭坛合成中 (", "Altar crafting (")
                + completedCount + "/" + targetCount + ") · LP "
                + altar.currentBlood + "/" + altar.capacity;
        cooldownTicks = 4;
    }

    private void tickCollectOutput(Minecraft mc, AltarSnapshot altar) {
        if (!ownItemOnAltar) {
            abortSafe(mc, RtsI18n.zhEn("未确认祭坛成品归属本任务，为保护原有物品已停止",
                    "Refused to collect unowned altar item"));
            return;
        }
        if (altar.slotItem == null) {
            if (retryClicks <= 0) {
                abortSafe(mc, RtsI18n.zhEn("收取前祭坛成品已消失，已停止（未计完成）",
                        "Output vanished before collection; stopped without counting"));
                return;
            }
            int gained = SafetyPolicy.confirmedOutputGain(invCountBeforeAction, countInPlayerInv(mc, activeRecipe.output));
            if (gained > 0) {
                completedCount += gained;
                ownItemOnAltar = false;
                if (completedCount >= targetCount) {
                    cancelTransientActions(mc);
                    phase = Phase.IDLE;
                    statusText = RtsI18n.zhEn("已完成 ", "Completed ") + activeRecipe.output.displayName
                            + " ×" + completedCount;
                    return;
                }
                phase = Phase.WALK_ALTAR;
                return;
            }
            // 背包尚未看到实增：进入短暂等待，严格以背包实增为准，绝不强行 Math.max(1, ...) 假完成！
            phase = Phase.WAIT_OUTPUT_PICKUP;
            waitPickupTicks = 0;
            statusText = RtsI18n.zhEn("等待确认成品进入背包…", "Confirming output received in inventory…");
            return;
        }
        if (!altar.slotItem.matches(activeRecipe.output)) {
            abortSafe(mc, RtsI18n.zhEn("祭坛槽位物品与目标成品不符，已保护停止：",
                    "Altar item does not match expected output; stopped: ") + altar.slotItem.displayName);
            return;
        }
        if (!ensureCloseToAltar(mc, false)) return;
        // 快捷栏满时沿用普通取料的原子换槽，下一次核对手已空再收取。
        int emptySlot = mc.thePlayer.inventory.getFirstEmptyStack();
        if (emptySlot < 0) {
            statusText = RtsI18n.zhEn("背包已满，腾出一格后自动收取血祭坛成品",
                    "Free one inventory slot to collect the Blood Altar output automatically");
            cooldownTicks = CLICK_COOLDOWN_TICKS;
            return;
        }
        if (!selectHotbarSlot(mc, emptySlot)) return;
        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, altarPos);
        if (hit == null) {
            phase = Phase.WALK_ALTAR;
            return;
        }
        if (++retryClicks > 8) {
            abortSafe(mc, RtsI18n.zhEn("收取血祭坛成品超时", "Timed out collecting Blood Altar output"));
            return;
        }
        if (retryClicks == 1) {
            invCountBeforeAction = countInPlayerInv(mc, activeRecipe.output);
        }
        InputOverrideHandler.rightClickBlockWithSneak(mc, null, hit, false);
        cooldownTicks = CLICK_COOLDOWN_TICKS;
        statusText = RtsI18n.zhEn("正在收取成品：", "Collecting output: ") + activeRecipe.output.displayName;
    }

    private void tickWaitOutputPickup(Minecraft mc, AltarSnapshot altar) {
        int gained = SafetyPolicy.confirmedOutputGain(invCountBeforeAction, countInPlayerInv(mc, activeRecipe.output));
        if (gained > 0) {
            completedCount += gained;
            ownItemOnAltar = false;
            if (completedCount >= targetCount) {
                cancelTransientActions(mc);
                phase = Phase.IDLE;
                statusText = RtsI18n.zhEn("已完成 ", "Completed ") + activeRecipe.output.displayName
                        + " ×" + completedCount;
                return;
            }
            phase = Phase.WALK_ALTAR;
            return;
        }
        if (++waitPickupTicks >= PICKUP_DELAY_WAIT_TICKS) {
            abortSafe(mc, RtsI18n.zhEn("成品拾取超时，背包未确认实增（可能背包已满或掉落未拾取）；已停止且未误报/重投",
                    "Output pickup timed out without inventory gain; stopped safely without miscounting or retrying"));
        }
    }

    private static int countInPlayerInv(Minecraft mc, ItemKey key) {
        if (mc == null || mc.thePlayer == null || key == null) return 0;
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, key)) {
                sum += st.stackSize;
            }
        }
        return sum;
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

    private static int findKnifeSlot(Minecraft mc) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < inv.length; i++) {
            if (BloodMagicBridge.isSacrificialKnife(inv[i])) return i;
        }
        return -1;
    }

    private static int findMatchingSlot(Minecraft mc, ItemKey key) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < inv.length; i++) {
            if (inv[i] != null && ItemKeyAdapter.stackMatches(inv[i], key)) return i;
        }
        return -1;
    }

    private static int findEmptyHotbarSlot(Minecraft mc) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < 9; i++) {
            if (inv[i] == null) return i;
        }
        return -1;
    }

    @SuppressWarnings("unchecked")
    private static boolean hasNearbyHostile(Minecraft mc) {
        if (mc.theWorld == null || mc.thePlayer == null) return false;
        AxisAlignedBB box = AxisAlignedBB.getBoundingBox(
                mc.thePlayer.posX - HOSTILE_ABORT_RANGE, mc.thePlayer.posY - 4.0D, mc.thePlayer.posZ - HOSTILE_ABORT_RANGE,
                mc.thePlayer.posX + HOSTILE_ABORT_RANGE, mc.thePlayer.posY + 4.0D, mc.thePlayer.posZ + HOSTILE_ABORT_RANGE);
        List<Entity> list = mc.theWorld.getEntitiesWithinAABBExcludingEntity(mc.thePlayer, box);
        for (Entity e : list) {
            if (e != null && !e.isDead && e instanceof IMob) {
                return true;
            }
        }
        return false;
    }
}
