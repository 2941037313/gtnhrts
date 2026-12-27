package com.gtnhrts.features.bees;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.ServerUtilitiesClaims;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.WalkAndOpenAction;
import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.GuiClickDriver;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.world.World;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * GTNH 2.9.0 实时自动蜜蜂培育控制器（第 10 项功能）。
 *
 * <p>通过对 {@code forestry.api.apiculture.BeeManager.beeRoot} 的软反射兼容 Forestry 蜂箱、
 * 大型蜂箱（Alveary）、蜂房（Bee House）以及 Gendustry 工业蜂箱。自动寻路前往未拉黑的蜂箱，
 * 收集产出的蜂窝与后代，借助 {@link BeeBreedingPlanner} 配对最优公主蜂 + 雄蜂，
 * 并逐步推进多代突变树直至培育出纯种目标公主蜂 + 雄蜂。</p>
 */
public final class BeeBreedingAutoController {
    private static final BeeBreedingAutoController INSTANCE = new BeeBreedingAutoController();
    private static final long PER_APIARY_COOLDOWN_MS = 4000L;

    private enum Phase {
        IDLE,
        SCAN_AND_PICK_APIARY,
        WALK_AND_OPEN,
        OPERATE_APIARY,
        CLOSING
    }

    private static final Object REFLECT_LOCK = new Object();
    private static volatile boolean reflectInit;
    private static volatile boolean available;
    private static Object beeRoot;
    private static Method mIsMember;
    private static Method mGetMember;
    private static Method mGetType;
    private static Method mGetMutations;
    private static Method mBeeIsAnalyzed;
    private static Method mBeeGetGenome;
    private static Method mGenomeGetPrimary;
    private static Method mGenomeGetSecondary;
    private static Method mGenomeGetFertility;
    private static Method mAlleleGetUid;
    private static Method mAlleleGetName;
    private static Method mMutGetAllele0;
    private static Method mMutGetAllele1;
    private static Method mMutGetTemplate;
    private static Method mMutGetBaseChance;
    private static Method mMutGetSpecialConditions;
    private static Object alleleRegistryInst;
    private static Method mGetRegisteredAlleles;
    private static Class<?> clsBeeSpecies;
    private static Method mBeeSpeciesGetName;

    private static final Object CACHE_LOCK = new Object();
    private static volatile BeesCacheSnapshot cacheSnapshot;

    private static final class BeesCacheSnapshot {
        final String languageCode;
        final List<BeeBreedingPlanner.BeeMutationEdge> liveMutations;
        final List<BeeSpeciesRecord> registeredSpecies;

        BeesCacheSnapshot(String languageCode,
                          List<BeeBreedingPlanner.BeeMutationEdge> liveMutations,
                          List<BeeSpeciesRecord> registeredSpecies) {
            this.languageCode = languageCode != null ? languageCode : "";
            this.liveMutations = liveMutations;
            this.registeredSpecies = registeredSpecies;
        }
    }

    private Phase phase = Phase.IDLE;
    private String targetSpecies = "";
    private BlockPos3 homeAnchor;
    private BlockPos3 activeApiaryPos;
    private final Map<BlockPos3, Long> apiaryCooldownUntilMs = new HashMap<>();
    private final Set<Integer> attemptedOutputSlots = new HashSet<>();
    private WalkAndOpenAction walkAction;
    private final GuiClickDriver clicker = new GuiClickDriver();
    private int scanCooldown;
    private int generationsCompleted;
    private String statusText = "__IDLE__";

    public int getGenerationsCompleted() {
        return generationsCompleted;
    }

    private BeeBreedingAutoController() {}

    public static BeeBreedingAutoController get() {
        return INSTANCE;
    }

    public boolean isActive() {
        return phase != Phase.IDLE;
    }

    public String diagnosticContext() {
        return "目标=" + targetSpecies + " home=" + homeAnchor + " apiary=" + activeApiaryPos
                + " generation=" + generationsCompleted + " phase=" + phase + " " + getStatusText();
    }

    public String getStatusText() {
        if ("__IDLE__".equals(statusText)) return RtsI18n.zhEn("未启动", "Not started");
        if ("__STOPPED__".equals(statusText)) return RtsI18n.zhEn("已停止", "Stopped");
        return statusText;
    }

    private static void initReflection() {
        if (reflectInit) return;
        synchronized (REFLECT_LOCK) {
            if (reflectInit) return;
            try {
                Class<?> mgrCls = Class.forName("forestry.api.apiculture.BeeManager");
                beeRoot = mgrCls.getField("beeRoot").get(null);
                if (beeRoot != null) {
                    Class<?> rootCls = beeRoot.getClass();
                    mIsMember = rootCls.getMethod("isMember", ItemStack.class);
                    mGetMember = rootCls.getMethod("getMember", ItemStack.class);
                    mGetType = rootCls.getMethod("getType", ItemStack.class);
                    mGetMutations = rootCls.getMethod("getMutations", boolean.class);
                    try {
                        Class<?> clsBee = Class.forName("forestry.api.apiculture.IBee");
                        mBeeIsAnalyzed = clsBee.getMethod("isAnalyzed");
                        mBeeGetGenome = clsBee.getMethod("getGenome");
                    } catch (Throwable ignored) {}
                    try {
                        Class<?> clsGenome = Class.forName("forestry.api.apiculture.IBeeGenome");
                        mGenomeGetPrimary = clsGenome.getMethod("getPrimary");
                        mGenomeGetSecondary = clsGenome.getMethod("getSecondary");
                        mGenomeGetFertility = clsGenome.getMethod("getFertility");
                    } catch (Throwable ignored) {}
                    try {
                        Class<?> clsAllele = Class.forName("forestry.api.genetics.IAllele");
                        mAlleleGetUid = clsAllele.getMethod("getUID");
                        mAlleleGetName = clsAllele.getMethod("getName");
                    } catch (Throwable ignored) {}
                    try {
                        Class<?> clsMut = Class.forName("forestry.api.genetics.IMutation");
                        mMutGetAllele0 = clsMut.getMethod("getAllele0");
                        mMutGetAllele1 = clsMut.getMethod("getAllele1");
                        mMutGetTemplate = clsMut.getMethod("getTemplate");
                        mMutGetBaseChance = clsMut.getMethod("getBaseChance");
                        mMutGetSpecialConditions = clsMut.getMethod("getSpecialConditions");
                    } catch (Throwable ignored) {}
                    try {
                        Class<?> clsAlleleMgr = Class.forName("forestry.api.genetics.AlleleManager");
                        alleleRegistryInst = clsAlleleMgr.getField("alleleRegistry").get(null);
                        if (alleleRegistryInst != null) {
                            mGetRegisteredAlleles = alleleRegistryInst.getClass().getMethod("getRegisteredAlleles");
                        }
                        clsBeeSpecies = Class.forName("forestry.api.apiculture.IAlleleBeeSpecies");
                        mBeeSpeciesGetName = clsBeeSpecies.getMethod("getName");
                    } catch (Throwable ignored) {}
                    available = true;
                }
            } catch (Throwable ignored) {
                available = false;
            } finally {
                reflectInit = true;
            }
        }
    }

    public static boolean isAvailable() {
        initReflection();
        return available;
    }

    public boolean startBreeding(String speciesName) {
        initReflection();
        Minecraft mc = Minecraft.getMinecraft();
        if (!available || mc == null || mc.thePlayer == null || speciesName == null || speciesName.trim().isEmpty()) {
            return false;
        }
        stop();
        String blocked = ServerUtilitiesClaims.blockedReason();
        if (!blocked.isEmpty()) {
            statusText = blocked;
            return false;
        }
        this.targetSpecies = speciesName.trim();
        this.homeAnchor = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        this.apiaryCooldownUntilMs.clear();
        this.attemptedOutputSlots.clear();
        this.phase = Phase.SCAN_AND_PICK_APIARY;
        this.scanCooldown = 0;
        this.statusText = RtsI18n.zhEn(
                "自动养蜂育种启动：目标 [" + targetSpecies + "]",
                "Auto bee breeding started: target [" + targetSpecies + "]");
        TaskManager.sendChat(EnumChatFormatting.GOLD + "[GTNH-RTS] " + statusText);
        return true;
    }

    public void stop() {
        boolean wasActive = isActive();
        phase = Phase.IDLE;
        activeApiaryPos = null;
        apiaryCooldownUntilMs.clear();
        attemptedOutputSlots.clear();
        if (walkAction != null) {
            walkAction.cancel(Minecraft.getMinecraft());
            walkAction = null;
        }
        clicker.clear();
        if (wasActive) {
            HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
            HeadlessContainerHelper.closeServerContainerSafely(Minecraft.getMinecraft());
        }
        statusText = "__STOPPED__";
    }

    public void tick(Minecraft mc) {
        if (phase == Phase.IDLE || mc == null || mc.thePlayer == null || mc.theWorld == null) return;
        // 关窗只处理已发生的操作。其他阶段若失去领地，先撤销寻路、待发点击及本次自动窗口。
        if (phase != Phase.CLOSING) {
            var access = StorageAccessConfig.get();
            var range = access.workChunks();
            if (range.usesClaims() && (range.size() == 0 || phase != Phase.SCAN_AND_PICK_APIARY
                    && !access.isStationPermitted(activeApiaryPos, InputOverrideHandler.getPlayerFeet(mc.thePlayer)))) {
                stop();
                String blocked = ServerUtilitiesClaims.blockedReason();
                statusText = blocked.isEmpty() ? RtsI18n.zhEn("蜂箱已不在允许范围内，已停止养蜂",
                        "Apiary access changed. Bee breeding stopped.") : blocked;
                return;
            }
        }

        switch (phase) {
            case SCAN_AND_PICK_APIARY: {
                if (scanCooldown > 0) {
                    scanCooldown--;
                    return;
                }
                BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                List<BlockPos3> apiaries = findNearbyApiaries(mc.theWorld, homeAnchor, 20, feet);
                if (apiaries.isEmpty()) {
                    statusText = RtsI18n.zhEn(
                            "养蜂育种: 附近未找到蜂箱/工业蜂箱/蜂房",
                            "Bee breeding: no Apiary / Industrial Apiary / Alveary found nearby");
                    scanCooldown = 40;
                    return;
                }
                long nowMs = System.currentTimeMillis();
                BlockPos3 nextPos = BeeBreedingPlanner.selectNearestReadyApiary(
                        apiaries, apiaryCooldownUntilMs, nowMs, feet);
                if (nextPos == null) {
                    scanCooldown = 20;
                    return;
                }
                activeApiaryPos = nextPos;
                // 预计算前往下一个最近就绪蜂箱的前瞻提示，以实现共享站位点寻路优化！
                BlockPos3 nextHint = null;
                double bestHintDistSq = Double.MAX_VALUE;
                for (BlockPos3 cand : apiaries) {
                    if (cand.equals(nextPos)) continue;
                    if (nowMs < apiaryCooldownUntilMs.getOrDefault(cand, 0L)) continue;
                    double dSq = cand.distSq(nextPos);
                    if (dSq < bestHintDistSq) {
                        bestHintDistSq = dSq;
                        nextHint = cand;
                    }
                }
                walkAction = WalkAndOpenAction.automatic(activeApiaryPos, "Apiary", nextHint);
                attemptedOutputSlots.clear();
                phase = Phase.WALK_AND_OPEN;
                statusText = RtsI18n.zhEn("前往蜂箱 @", "Walking to Apiary @") + activeApiaryPos;
                break;
            }

            case WALK_AND_OPEN: {
                IExecutionStep.Status st = walkAction.tick(mc);
                if (st == IExecutionStep.Status.FAILED) {
                    com.gtnhrts.FailureLog.record(mc, "养蜂", "蜂箱=" + activeApiaryPos,
                            walkAction.getFailureReason(), null, () -> diagnosticContext() + " " + walkAction.diagnosticDetail());
                    if (activeApiaryPos != null) {
                        apiaryCooldownUntilMs.put(activeApiaryPos, System.currentTimeMillis() + PER_APIARY_COOLDOWN_MS);
                    }
                    scanCooldown = 10;
                    phase = Phase.SCAN_AND_PICK_APIARY;
                } else if (st == IExecutionStep.Status.DONE) {
                    attemptedOutputSlots.clear();
                    phase = Phase.OPERATE_APIARY;
                }
                break;
            }

            case OPERATE_APIARY: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    phase = Phase.SCAN_AND_PICK_APIARY;
                    scanCooldown = 20;
                    return;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return;
                }

                // 按 slotIndex 正确解析非玩家背包的蜂箱槽位（注意 Forestry 会将玩家槽位 0..35 排在最前面！）：
                // Forestry 蜂箱/大型蜂箱/蜂房：0=蜂后/公主蜂, 1=雄蜂, 2..8=产出槽, 9..11=巢框槽
                // Gendustry 工业蜂箱：        0=蜂后/公主蜂, 1=雄蜂, 2..5=升级槽（严禁触碰！）, 6..14=产出槽
                boolean isGendustry = open.getClass().getName().toLowerCase().contains("gendustry");
                int outMin = isGendustry ? 6 : 2;
                int outMax = isGendustry ? 14 : 8;
                Slot queenSlot = null;
                Slot droneSlot = null;
                List<Slot> outputSlots = new ArrayList<>();
                for (Object obj : open.inventorySlots) {
                    if (!(obj instanceof Slot)) continue;
                    Slot s = (Slot) obj;
                    if (ContainerSlotAdapter.isPlayerInventorySlot(s)) continue;
                    int idx = s.getSlotIndex();
                    if (idx == 0 && queenSlot == null) {
                        queenSlot = s;
                    } else if (idx == 1 && droneSlot == null) {
                        droneSlot = s;
                    } else if (idx >= outMin && idx <= outMax) {
                        outputSlots.add(s);
                    }
                }
                if (queenSlot == null || droneSlot == null) {
                    phase = Phase.CLOSING;
                    return;
                }

                // 1. 每个槽位仅尝试一次将产物收入玩家背包（防止满背包时以 20Hz 高频狂点刷屏！）
                for (Slot outSlot : outputSlots) {
                    if (outSlot != null
                            && outSlot.getHasStack()
                            && !isFrameItem(outSlot.getStack())
                            && !attemptedOutputSlots.contains(outSlot.slotNumber)) {
                        attemptedOutputSlots.add(outSlot.slotNumber);
                        if (canPlayerInventoryAcceptAny(open, outSlot.getStack())) {
                            clicker.enqueueShiftClick(open, outSlot.slotNumber);
                            return;
                        }
                    }
                }

                // 2. 若蜂箱当前为空（无在位蜂后/公主蜂），则挑选最优公主蜂 + 雄蜂配对放入！
                if (!queenSlot.getHasStack()) {
                    List<BeeBreedingPlanner.BeeCandidate> invBees = collectBeesFromOpenContainer(open);
                    Set<String> owned = BeeBreedingPlanner.collectOwnedSpeciesFromPool(invBees);
                    // 检查是否已经成功培育出纯种目标公主蜂 + 雄蜂！
                    boolean hasPureP = false, hasPureD = false;
                    for (BeeBreedingPlanner.BeeCandidate b : invBees) {
                        if (b.isPure(targetSpecies)) {
                            if (b.princess) hasPureP = true;
                            else if (!b.queen) hasPureD = true;
                        }
                    }
                    if (hasPureP && hasPureD) {
                        statusText = RtsI18n.zhEn(
                                "育种完成！已获得纯种 [" + targetSpecies + "] 公主蜂与雄蜂！",
                                "Breeding complete! Obtained purebred [" + targetSpecies + "] Princess & Drone!");
                        TaskManager.sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + statusText);
                        HeadlessContainerHelper.closeServerContainerSafely(mc);
                        phase = Phase.IDLE;
                        return;
                    }

                    String stepTarget = targetSpecies;
                    String pA = null, pB = null;
                    List<BeeBreedingPlanner.BeeMutationEdge> path = BeeBreedingPlanner.planBreedingPath(
                            owned, targetSpecies, loadLiveMutations());
                    if (!path.isEmpty()) {
                        BeeBreedingPlanner.BeeMutationEdge nextStep = path.get(0);
                        stepTarget = nextStep.resultSpecies;
                        pA = nextStep.parentA;
                        pB = nextStep.parentB;
                    }

                    BeeBreedingPlanner.PairChoice choice = BeeBreedingPlanner.chooseBestPair(invBees, pA, pB, stepTarget);
                    if (choice != null) {
                        Slot srcP = findSlotByNumber(open, choice.princess.slotIndex);
                        if (srcP != null) {
                            clicker.enqueueMoveExact(open, srcP, queenSlot, 1);
                            statusText = RtsI18n.zhEn("装入育种组合: ", "Loading breeding pair: ")
                                    + choice.princess.primarySpecies + " × " + choice.drone.primarySpecies
                                    + " -> " + stepTarget;
                            return;
                        }
                    }
                } else if (!droneSlot.getHasStack()) {
                    // 公主蜂已装入 queenSlot -> 将已打开容器中的候选池严格过滤为仅雄蜂，
                    // 以 loadedP 作为池中唯一公主蜂，并将隐性基因 secondarySpecies 一并纳入已拥有物种集合！
                    BeeBreedingPlanner.BeeCandidate loadedP = inspectBee(queenSlot.getStack(), queenSlot.slotNumber);
                    if (loadedP != null && loadedP.princess && !loadedP.queen) {
                        List<BeeBreedingPlanner.BeeCandidate> pool = BeeBreedingPlanner.buildDroneOnlyPoolForLoadedPrincess(
                                loadedP, collectBeesFromOpenContainer(open));
                        Set<String> owned = BeeBreedingPlanner.collectOwnedSpeciesFromPool(pool);
                        List<BeeBreedingPlanner.BeeMutationEdge> path = BeeBreedingPlanner.planBreedingPath(
                                owned, targetSpecies, loadLiveMutations());
                        String stepTarget = !path.isEmpty() ? path.get(0).resultSpecies : targetSpecies;
                        String pA = !path.isEmpty() ? path.get(0).parentA : null;
                        String pB = !path.isEmpty() ? path.get(0).parentB : null;
                        BeeBreedingPlanner.PairChoice choice = BeeBreedingPlanner.chooseBestPair(
                                pool, pA, pB, stepTarget);
                        if (choice != null && choice.drone != null) {
                            Slot srcD = findSlotByNumber(open, choice.drone.slotIndex);
                            if (srcD != null) {
                                clicker.enqueueMoveExact(open, srcD, droneSlot, 1);
                                generationsCompleted++;
                                return;
                            }
                        }
                    }
                }

                phase = Phase.CLOSING;
                break;
            }

            case CLOSING: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null) {
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return;
                    }
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                if (activeApiaryPos != null) {
                    apiaryCooldownUntilMs.put(activeApiaryPos, System.currentTimeMillis() + PER_APIARY_COOLDOWN_MS);
                }
                attemptedOutputSlots.clear();
                scanCooldown = 2;
                phase = Phase.SCAN_AND_PICK_APIARY;
                break;
            }

            default:
                break;
        }
    }

    private static boolean canPlayerInventoryAcceptAny(Container open, ItemStack stack) {
        if (open == null || stack == null || stack.stackSize <= 0) return false;
        int maxStack = stack.getMaxStackSize();
        for (Object obj : open.inventorySlots) {
            if (!(obj instanceof Slot)) continue;
            Slot s = (Slot) obj;
            if (!ContainerSlotAdapter.isPlayerInventorySlot(s)) continue;
            if (!s.getHasStack()) return true;
            ItemStack ex = s.getStack();
            if (ex != null
                    && ex.stackSize < maxStack
                    && ex.isItemEqual(stack)
                    && ItemStack.areItemStackTagsEqual(ex, stack)) {
                return true;
            }
        }
        return false;
    }

    public static List<BlockPos3> findNearbyApiaries(World world, BlockPos3 center, int radius) {
        return findNearbyApiaries(world, center, radius, center);
    }

    public static List<BlockPos3> findNearbyApiaries(World world, BlockPos3 center, int radius, BlockPos3 referenceFeet) {
        if (world == null || center == null || world.getChunkProvider() == null) return Collections.emptyList();
        var access = StorageAccessConfig.get();
        var range = access.workChunks();
        if (range.size() == 0) return Collections.emptyList();
        List<BlockPos3> singleApiaries = new ArrayList<>();
        List<BlockPos3> alvearyBlocks = new ArrayList<>();
        int minCx = (center.x - radius) >> 4;
        int maxCx = (center.x + radius) >> 4;
        int minCz = (center.z - radius) >> 4;
        int maxCz = (center.z + radius) >> 4;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (range.usesClaims() && !range.contains(null, new BlockPos3(cx << 4, center.y, cz << 4))) continue;
                if (!world.getChunkProvider().chunkExists(cx, cz)) continue;
                net.minecraft.world.chunk.Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
                if (chunk == null || !chunk.isChunkLoaded || chunk.chunkTileEntityMap == null) continue;
                @SuppressWarnings("unchecked")
                Collection<TileEntity> tes = chunk.chunkTileEntityMap.values();
                for (TileEntity te : tes) {
                    if (te == null || te.isInvalid()) continue;
                    if (Math.abs(te.xCoord - center.x) > radius
                            || Math.abs(te.yCoord - center.y) > 4
                            || Math.abs(te.zCoord - center.z) > radius) {
                        continue;
                    }
                    String cn = te.getClass().getName();
                    boolean alveary = cn.contains("TileAlveary");
                    if (!alveary && !cn.contains("TileApiary") && !cn.contains("TileBeeHouse")
                            && !cn.contains("gendustry.machines.apiary")) continue;
                    BlockPos3 p = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
                    if (range.usesClaims() ? !access.isStationPermitted(p, referenceFeet)
                            : PassiveBlacklistStore.get().isBlacklisted(p)) continue;
                    (alveary ? alvearyBlocks : singleApiaries).add(p);
                }
            }
        }
        List<BlockPos3> out = new ArrayList<>(singleApiaries);
        out.addAll(BeeBreedingPlanner.deduplicateAlvearyClusters(alvearyBlocks, referenceFeet != null ? referenceFeet : center));
        BlockPos3 sortRef = referenceFeet != null ? referenceFeet : center;
        out.sort(Comparator.comparingDouble((BlockPos3 p) -> p.distSq(sortRef))
                .thenComparingInt(p -> p.x)
                .thenComparingInt(p -> p.y)
                .thenComparingInt(p -> p.z));
        return out;
    }

    private static Slot findSlotByNumber(Container open, int slotNumber) {
        if (open == null || open.inventorySlots == null) return null;
        for (Object obj : open.inventorySlots) {
            if (obj instanceof Slot && ((Slot) obj).slotNumber == slotNumber) {
                return (Slot) obj;
            }
        }
        return null;
    }

    private static List<BeeBreedingPlanner.BeeCandidate> collectBeesFromOpenContainer(Container open) {
        List<BeeBreedingPlanner.BeeCandidate> out = new ArrayList<>();
        for (Object obj : open.inventorySlots) {
            if (!(obj instanceof Slot)) continue;
            Slot s = (Slot) obj;
            if (!ContainerSlotAdapter.isPlayerInventorySlot(s)) continue;
            if (!s.getHasStack()) continue;
            BeeBreedingPlanner.BeeCandidate bc = inspectBee(s.getStack(), s.slotNumber);
            if (bc != null) out.add(bc);
        }
        return out;
    }

    public static BeeBreedingPlanner.BeeCandidate inspectBee(ItemStack stack, int slotIndex) {
        initReflection();
        if (!available || stack == null || beeRoot == null) return null;
        try {
            if (!Boolean.TRUE.equals(mIsMember.invoke(beeRoot, stack))) return null;
            Object bee = mGetMember.invoke(beeRoot, stack);
            Object typeEnum = mGetType.invoke(beeRoot, stack);
            if (bee == null || typeEnum == null) return null;
            String tName = typeEnum.toString().toUpperCase();
            boolean isPrincess = tName.contains("PRINCESS");
            boolean isQueen = tName.contains("QUEEN");
            Method isAnalyzedM = mBeeIsAnalyzed != null ? mBeeIsAnalyzed : (mBeeIsAnalyzed = bee.getClass().getMethod("isAnalyzed"));
            Method getGenomeM = mBeeGetGenome != null ? mBeeGetGenome : (mBeeGetGenome = bee.getClass().getMethod("getGenome"));
            boolean analyzed = Boolean.TRUE.equals(isAnalyzedM.invoke(bee));
            Object genome = getGenomeM.invoke(bee);
            if (genome == null) return null;
            Method getPrimM = mGenomeGetPrimary != null ? mGenomeGetPrimary : (mGenomeGetPrimary = genome.getClass().getMethod("getPrimary"));
            Method getSecM = mGenomeGetSecondary != null ? mGenomeGetSecondary : (mGenomeGetSecondary = genome.getClass().getMethod("getSecondary"));
            Method getFertM = mGenomeGetFertility != null ? mGenomeGetFertility : (mGenomeGetFertility = genome.getClass().getMethod("getFertility"));
            Object prim = getPrimM.invoke(genome);
            Object sec = getSecM.invoke(genome);
            String primName = canonicalSpeciesName(prim);
            String secName = canonicalSpeciesName(sec);
            int fertility = ((Number) getFertM.invoke(genome)).intValue();
            return new BeeBreedingPlanner.BeeCandidate(slotIndex, isPrincess, isQueen, primName, secName, analyzed, fertility);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 从 Forestry/ExtraBees/MagicBees 的 {@code IAlleleSpecies} 提取与语言无关的规范物种名称：
     * 优先截取 UID 后缀（例如 {@code "forestry.speciesImperial"} -&gt; {@code "Imperial"}、{@code "extrabees.species.copper"} -&gt; {@code "copper"}），
     * 确保繁育图在 zh_CN、en_US 及其他任意语言环境下表现完全一致！
     */
    public static String canonicalSpeciesName(Object allele) {
        if (allele == null) return "";
        try {
            Method mUid = mAlleleGetUid != null ? mAlleleGetUid : allele.getClass().getMethod("getUID");
            Object uidObj = mUid.invoke(allele);
            if (uidObj != null) {
                String uid = uidObj.toString().trim();
                int idx = uid.indexOf("species.");
                if (idx >= 0 && idx + 8 < uid.length()) {
                    return uid.substring(idx + 8);
                }
                idx = uid.indexOf("species");
                if (idx >= 0 && idx + 7 < uid.length()) {
                    String tail = uid.substring(idx + 7);
                    if (tail.startsWith(".") || tail.startsWith("_")) tail = tail.substring(1);
                    if (!tail.isEmpty()) return tail;
                }
                int dot = uid.lastIndexOf('.');
                if (dot >= 0 && dot + 1 < uid.length()) {
                    return uid.substring(dot + 1);
                }
                if (!uid.isEmpty()) return uid;
            }
        } catch (Throwable ignored) {}
        try {
            Method mName = mAlleleGetName != null ? mAlleleGetName : allele.getClass().getMethod("getName");
            Object nameObj = mName.invoke(allele);
            return nameObj != null ? nameObj.toString() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static BeesCacheSnapshot getOrBuildCacheSnapshot() {
        String lang = RtsI18n.activeLanguageCode();
        BeesCacheSnapshot snap = cacheSnapshot;
        if (snap != null && lang.equals(snap.languageCode)) return snap;
        synchronized (CACHE_LOCK) {
            lang = RtsI18n.activeLanguageCode();
            snap = cacheSnapshot;
            if (snap != null && lang.equals(snap.languageCode)) return snap;
            initReflection();
            if (!available || beeRoot == null) {
                snap = new BeesCacheSnapshot(lang, Collections.emptyList(), Collections.emptyList());
                cacheSnapshot = snap;
                return snap;
            }
            long t0 = System.currentTimeMillis();
            List<BeeBreedingPlanner.BeeMutationEdge> muts = loadLiveMutationsUncached();
            List<BeeSpeciesRecord> species = loadAllRegisteredSpeciesUncached();
            snap = new BeesCacheSnapshot(
                    lang,
                    Collections.unmodifiableList(muts),
                    Collections.unmodifiableList(species));
            cacheSnapshot = snap;
            com.gtnhrts.client.lifecycle.ClientWarmupManager.logPerf("bees_registry_cache",
                    System.currentTimeMillis() - t0,
                    "species=" + species.size() + ", mutations=" + muts.size());
            return snap;
        }
    }

    public static List<BeeBreedingPlanner.BeeMutationEdge> loadLiveMutations() {
        return getOrBuildCacheSnapshot().liveMutations;
    }

    @SuppressWarnings("unchecked")
    private static List<BeeBreedingPlanner.BeeMutationEdge> loadLiveMutationsUncached() {
        if (!available || beeRoot == null) return Collections.emptyList();
        List<BeeBreedingPlanner.BeeMutationEdge> out = new ArrayList<>();
        try {
            Collection<?> muts = (Collection<?>) mGetMutations.invoke(beeRoot, false);
            for (Object m : muts) {
                if (m == null) continue;
                Object a0 = (mMutGetAllele0 != null ? mMutGetAllele0 : m.getClass().getMethod("getAllele0")).invoke(m);
                Object a1 = (mMutGetAllele1 != null ? mMutGetAllele1 : m.getClass().getMethod("getAllele1")).invoke(m);
                Object[] tmpl = (Object[]) (mMutGetTemplate != null ? mMutGetTemplate : m.getClass().getMethod("getTemplate")).invoke(m);
                float chance = ((Number) (mMutGetBaseChance != null ? mMutGetBaseChance : m.getClass().getMethod("getBaseChance")).invoke(m)).floatValue();
                Collection<String> conds = (Collection<String>) (mMutGetSpecialConditions != null
                        ? mMutGetSpecialConditions : m.getClass().getMethod("getSpecialConditions")).invoke(m);
                if (a0 == null || a1 == null || tmpl == null || tmpl.length == 0 || tmpl[0] == null) continue;
                String pA = canonicalSpeciesName(a0);
                String pB = canonicalSpeciesName(a1);
                String res = canonicalSpeciesName(tmpl[0]);
                out.add(new BeeBreedingPlanner.BeeMutationEdge(pA, pB, res, chance,
                        conds != null ? new ArrayList<>(conds) : Collections.emptyList()));
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[BeeBreeding] Failed to load live bee mutations: {}", t.getMessage());
        }
        return out;
    }

    /** 适用于任意已注册 Forestry / ExtraBees / MagicBees / GregTech / Gendustry 蜜蜂物种的完整目录描述符。 */
    public static final class BeeSpeciesRecord {
        public final String uid;
        public final String canonicalName;
        public final String displayName;
        public final String modName;

        public BeeSpeciesRecord(String uid, String canonicalName, String displayName, String modName) {
            this.uid = uid;
            this.canonicalName = canonicalName;
            this.displayName = displayName;
            this.modName = modName;
        }
    }

    /** 从 Forestry 的 {@code AlleleManager.alleleRegistry} 列出所有已注册的实时蜜蜂物种。 */
    public static List<BeeSpeciesRecord> loadAllRegisteredSpecies() {
        return getOrBuildCacheSnapshot().registeredSpecies;
    }

    @SuppressWarnings("unchecked")
    private static List<BeeSpeciesRecord> loadAllRegisteredSpeciesUncached() {
        List<BeeSpeciesRecord> out = new ArrayList<>();
        if (!available || alleleRegistryInst == null || mGetRegisteredAlleles == null || clsBeeSpecies == null) return out;
        try {
            java.util.Map<String, Object> all = (java.util.Map<String, Object>) mGetRegisteredAlleles.invoke(alleleRegistryInst);
            if (all != null) {
                Method mGetName = mBeeSpeciesGetName != null ? mBeeSpeciesGetName : clsBeeSpecies.getMethod("getName");
                for (java.util.Map.Entry<String, Object> e : all.entrySet()) {
                    Object al = e.getValue();
                    if (al == null || !clsBeeSpecies.isInstance(al)) continue;
                    String uid = e.getKey() != null ? e.getKey() : "";
                    String canon = canonicalSpeciesName(al);
                    String disp = "";
                    try {
                        Object n = mGetName.invoke(al);
                        if (n != null) disp = n.toString().trim();
                    } catch (Throwable ignored) {}
                    if (disp.isEmpty()) disp = canon;
                    out.add(new BeeSpeciesRecord(uid, canon, disp, inferBeeModName(uid)));
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[BeeBreeding] Failed to enumerate all bee species: {}", t.getMessage());
        }
        return out;
    }

    private static String inferBeeModName(String uid) {
        String u = uid != null ? uid.toLowerCase(java.util.Locale.ROOT) : "";
        if (u.startsWith("gregtech.") || u.contains("gt.bee") || u.contains("gtnh")) return "GregTech";
        if (u.startsWith("magicbees.") || u.contains("magicbees")) return "MagicBees";
        if (u.startsWith("extrabees.") || u.contains("extrabees") || u.contains("binnie")) return "ExtraBees";
        if (u.startsWith("gendustry.")) return "Gendustry";
        if (u.startsWith("computronics.")) return "Computronics";
        if (u.startsWith("forestry.")) return "Forestry";
        return RtsI18n.zhEn("其他模组", "Other Mods");
    }

    private static boolean isFrameItem(ItemStack st) {
        if (st == null || st.getItem() == null) return false;
        String unloc = st.getItem().getUnlocalizedName(st);
        return unloc != null && unloc.toLowerCase().contains("frame");
    }
}
