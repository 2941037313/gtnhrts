package com.rtsforeman.legacy.production.execution;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.production.execution.gui.FluidGuiHelper;
import com.rtsforeman.legacy.production.lines.ProductionLine;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StorageCacheStore;
import com.rtsforeman.legacy.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

/**
 * 按世界/维度持久化被中断的 {@link ProductionJob} 生产进度，以便在手动停止、断线重连、死亡或故障后
 * 玩家能够干净地恢复任务：自动回收运行中机器内的产物、根据实时背包余量重算剩余目标数量，并仅为未完成部分重新规划。
 */
public final class JobRecoveryManager {
    public static final class RecoverySnapshot {
        public final ItemKey target;
        public final int originalCount;
        public final String entryId;
        public final int baselineInvCount;
        public final boolean queueMode;
        public final List<BlockPos3> inFlightMachines;
        public final long savedAtMs;
        /** null 仅供兼容没有保存钉选的旧快照；空表表示本单启动时未钉选。 */
        public final Map<String, String> recipePins;
        public final Map<String, String> confirmedRecipes;

        public RecoverySnapshot(ItemKey target, int originalCount, int baselineInvCount,
                                boolean queueMode, List<BlockPos3> inFlightMachines, long savedAtMs) {
            this(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs, null, Collections.emptyMap());
        }

        public RecoverySnapshot(ItemKey target, int originalCount, int baselineInvCount, boolean queueMode,
                                List<BlockPos3> inFlightMachines, long savedAtMs, Map<String, String> recipePins,
                                Map<String, String> confirmedRecipes) {
            this(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs, recipePins, confirmedRecipes, null);
        }

        private RecoverySnapshot(ItemKey target, int originalCount, int baselineInvCount, boolean queueMode,
                                 List<BlockPos3> inFlightMachines, long savedAtMs, Map<String, String> recipePins,
                                 Map<String, String> confirmedRecipes, String entryId) {
            this.entryId = entryId;
            this.recipePins = recipePins == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(recipePins));
            this.confirmedRecipes = Collections.unmodifiableMap(new LinkedHashMap<>(confirmedRecipes));
            this.target = target;
            this.originalCount = Math.max(1, originalCount);
            this.baselineInvCount = Math.max(0, baselineInvCount);
            this.queueMode = queueMode;
            this.inFlightMachines = inFlightMachines == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(inFlightMachines));
            this.savedAtMs = savedAtMs;
        }

        static RecoverySnapshot beginOrder(Minecraft mc, ItemKey target, int count, boolean queueMode,
                                           Map<String, String> recipePins) {
            return new RecoverySnapshot(target, count, countTargetInInventory(mc, target), queueMode,
                    Collections.emptyList(), System.currentTimeMillis(), recipePins, Collections.emptyMap());
        }

        public RecoverySnapshot bind(String id) {
            return new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines,
                    savedAtMs, recipePins, confirmedRecipes, id);
        }

        RecoverySnapshot withPreviousOutput(int received) {
            if (received <= 0) return this;
            int baseline = (int) Math.min(Integer.MAX_VALUE, (long) baselineInvCount + received);
            return new RecoverySnapshot(target, originalCount, baseline, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, entryId);
        }

        /** 重规划只更新机器清单。初始库存和原订单数量必须始终成对保存。 */
        public RecoverySnapshot checkpoint(boolean queueMode, List<BlockPos3> machines, long savedAtMs) {
            return checkpoint(queueMode, machines, savedAtMs, confirmedRecipes);
        }

        RecoverySnapshot checkpoint(boolean queueMode, List<BlockPos3> machines, long savedAtMs,
                                            Map<String, String> confirmed) {
            return new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, machines, savedAtMs,
                    recipePins, confirmed, entryId);
        }

        RecoverySnapshot forEntry(int requested, Map<String, String> pins) {
            return new RecoverySnapshot(target, requested, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    pins, confirmedRecipes, entryId);
        }

        /** 根据玩家当前实时背包持有量计算仍需生产的剩余目标物品数量。 */
        public int computeRemaining(int currentInvCount) {
            int produced = Math.max(0, currentInvCount - baselineInvCount);
            return Math.max(0, originalCount - produced);
        }

        private boolean hasSameProgress(RecoverySnapshot previous) {
            return previous != null && Objects.equals(entryId, previous.entryId) && Objects.equals(target, previous.target)
                    && originalCount == previous.originalCount && baselineInvCount == previous.baselineInvCount
                    && queueMode == previous.queueMode && inFlightMachines.equals(previous.inFlightMachines)
                    && Objects.equals(recipePins, previous.recipePins) && confirmedRecipes.equals(previous.confirmedRecipes);
        }
    }

    private static final JobRecoveryManager INSTANCE = new JobRecoveryManager();
    private RecoverySnapshot memorySnapshot;
    private String checkedWorldDimKey = "";
    private boolean diskCheckedForKey;
    private boolean snapshotSavedToDisk;

    private JobRecoveryManager() {}

    public static JobRecoveryManager get() {
        return INSTANCE;
    }

    /** 在世界卸载或断开连接时重置内存快照与磁盘未命中缓存。 */
    public void clearMemoryCache() {
        this.memorySnapshot = null;
        this.checkedWorldDimKey = "";
        this.diskCheckedForKey = false;
        this.snapshotSavedToDisk = false;
    }

    public static List<BlockPos3> collectInFlightPositions(List<ActiveMachineRun> runningRuns) {
        Set<BlockPos3> machines = new LinkedHashSet<>();
        if (runningRuns != null) {
            for (ActiveMachineRun r : runningRuns) {
                if (r == null || r.checkingOldOutputs) continue;
                if (r.boundLine != null) {
                    // 被动线没有投料，恢复时由规划器按产物和输出口过滤重新取货，不能整箱清仓。
                    if (r.boundLine.mode == ProductionLine.Mode.PASSIVE) continue;
                    boolean addedPort = false;
                    for (ProductionLine.PortBinding pb : r.boundLine.outputPorts) {
                        if (pb != null && pb.pos != null && !pb.isAe2()) {
                            machines.add(pb.pos);
                            addedPort = true;
                        }
                    }
                    if (!addedPort
                            && r.boundLine.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY
                            && r.assignedStation != null && r.assignedStation.pos != null
                            && !WorldStation.AE2_WIRELESS_POS.equals(r.assignedStation.pos)) {
                        machines.add(r.assignedStation.pos);
                    }
                } else if (r.assignedStation != null && r.assignedStation.pos != null
                        && !WorldStation.AE2_WIRELESS_POS.equals(r.assignedStation.pos)) {
                    machines.add(r.assignedStation.pos);
                    if (r.parallel != null) {
                        for (var member : r.parallel.members) machines.add(member.pos);
                    }
                }
            }
        }
        return new ArrayList<>(machines);
    }

    public void saveActiveProgress(Minecraft mc, ItemKey target, int originalCount,
                                   int baselineInvCount, boolean queueMode,
                                   List<ActiveMachineRun> runningRuns) {
        if (target == null || originalCount <= 0) return;
        saveSnapshotDirect(mc, new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode,
                collectInFlightPositions(runningRuns), System.currentTimeMillis()));
    }

    void saveActiveProgress(Minecraft mc, RecoverySnapshot order, boolean queueMode, ProductionJob job) {
        saveSnapshotDirect(mc, order.checkpoint(queueMode, collectInFlightPositions(job.recoveryRuns()),
                System.currentTimeMillis(), job.getConfirmedRecipes()));
    }

    public void saveSnapshotDirect(Minecraft mc, RecoverySnapshot snap) {
        if (snap == null) return;
        String key = resolveWorldDimKey(mc);
        // 等待同一台机器时，每秒检查仍会触发。仅当恢复所需的数据有变化时重写快照。
        if (snapshotSavedToDisk && key != null && key.equals(checkedWorldDimKey)
                && snap.hasSameProgress(memorySnapshot)) return;
        this.memorySnapshot = snap;
        this.checkedWorldDimKey = key != null ? key : "";
        this.diskCheckedForKey = true;
        File f = resolveFile(mc, true);
        snapshotSavedToDisk = f != null && tryWriteSnapshot(f, snap);
    }

    public RecoverySnapshot load(Minecraft mc) {
        String key = resolveWorldDimKey(mc);
        if (key == null) return null;
        if (key.equals(checkedWorldDimKey)) {
            if (memorySnapshot != null) return memorySnapshot;
            if (diskCheckedForKey) return null;
        }
        File f = resolveFile(mc, false);
        RecoverySnapshot loaded = (f != null && f.isFile()) ? readSnapshot(f) : null;
        this.checkedWorldDimKey = key;
        this.diskCheckedForKey = true;
        this.memorySnapshot = loaded;
        this.snapshotSavedToDisk = loaded != null;
        return loaded;
    }

    public boolean hasRecoverable(Minecraft mc) {
        return load(mc) != null;
    }

    public void clear(Minecraft mc) {
        String key = resolveWorldDimKey(mc);
        this.memorySnapshot = null;
        this.snapshotSavedToDisk = false;
        this.checkedWorldDimKey = key != null ? key : "";
        this.diskCheckedForKey = true;
        File f = resolveFile(mc, false);
        if (f != null && f.exists()) {
            f.delete();
        }
    }

    /**
     * [FIX-062 / DOT-STOP-QUEUE]：仅当当前持久化的恢复快照与被用户显式取消（{@code STOP}）的目标物品匹配时才精准清除该快照，
     * 既彻底防止已取消旧单被误恢复，又绝不误删其他无关快照。
     */
    public boolean clearIfTargetMatches(Minecraft mc, ItemKey cancelledTarget) {
        if (cancelledTarget == null) {
            return false;
        }
        RecoverySnapshot snap = load(mc);
        if (snap != null && snap.target != null
                && (snap.target.matches(cancelledTarget) || cancelledTarget.matches(snap.target))) {
            clear(mc);
            return true;
        }
        return false;
    }

    /** 统计玩家当前主背包中匹配的物品数量（流体目标则统计毫桶 mB 数）。 */
    public static int countTargetInInventory(Minecraft mc, ItemKey target) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null || target == null) return 0;
        if (target.isFluid()) {
            return FluidGuiHelper.countFluidInPlayerInventory(mc, target.getFluidName());
        }
        if (target.isSmelteryFluid()) {
            return com.rtsforeman.legacy.world.StationRegistry.get().countAccessibleMelt(mc, target);
        }
        int sum = 0;
        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
                mc.thePlayer.inventory.mainInventory.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, target)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    private static String resolveWorldDimKey(Minecraft mc) {
        if (mc == null || mc.mcDataDir == null || mc.theWorld == null) return null;
        String worldKey = StorageCacheStore.resolveCurrentWorldKey(mc);
        if (worldKey == null || worldKey.isEmpty()) return null;
        int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        return worldKey + "_d" + dim;
    }

    private static File resolveFile(Minecraft mc, boolean createDir) {
        String key = resolveWorldDimKey(mc);
        if (key == null) return null;
        File dir = new File(new File(mc.mcDataDir, "config/gtnhrts"), "recovery");
        if (createDir && !dir.exists()) dir.mkdirs();
        return new File(dir, key + ".properties");
    }

    public static void writeSnapshot(File file, RecoverySnapshot snap) {
        if (file == null || snap == null) return;
        tryWriteSnapshot(file, snap);
    }

    private static boolean tryWriteSnapshot(File file, RecoverySnapshot snap) {
        Properties p = new Properties();
        if (snap.entryId != null) p.setProperty("entryId", snap.entryId);
        p.setProperty("registryId", snap.target.registryId);
        p.setProperty("meta", Integer.toString(snap.target.meta));
        p.setProperty("displayName", snap.target.displayName);
        p.setProperty("originalCount", Integer.toString(snap.originalCount));
        p.setProperty("baselineInvCount", Integer.toString(snap.baselineInvCount));
        p.setProperty("queueMode", Boolean.toString(snap.queueMode));
        p.setProperty("savedAtMs", Long.toString(snap.savedAtMs));
        if (snap.recipePins != null) {
            p.setProperty("hasRecipePins", "true");
            snap.recipePins.forEach((item, pin) -> p.setProperty("pin." + item, pin));
        }
        snap.confirmedRecipes.forEach((item, pin) -> p.setProperty("confirmed." + item, pin));
        StringBuilder mb = new StringBuilder();
        for (BlockPos3 pos : snap.inFlightMachines) {
            if (mb.length() > 0) mb.append(';');
            mb.append(pos.x).append(',').append(pos.y).append(',').append(pos.z);
        }
        p.setProperty("inFlightMachines", mb.toString());
        try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            p.store(w, "GTNH-RTS Interruption Recovery Snapshot");
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[JobRecovery] Failed to write recovery snapshot: {}", t.toString());
            return false;
        }
    }

    public static RecoverySnapshot readSnapshot(File file) {
        if (file == null || !file.isFile()) return null;
        Properties p = new Properties();
        try (InputStreamReader r = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            p.load(r);
            String reg = p.getProperty("registryId", "").trim();
            if (reg.isEmpty()) return null;
            int meta = Integer.parseInt(p.getProperty("meta", "0").trim());
            String name = p.getProperty("displayName", reg);
            int orig = Integer.parseInt(p.getProperty("originalCount", "1").trim());
            int base = Integer.parseInt(p.getProperty("baselineInvCount", "0").trim());
            boolean qMode = Boolean.parseBoolean(p.getProperty("queueMode", "false").trim());
            long savedAt = Long.parseLong(p.getProperty("savedAtMs", "0").trim());
            List<BlockPos3> machines = new ArrayList<>();
            String rawM = p.getProperty("inFlightMachines", "").trim();
            if (!rawM.isEmpty()) {
                for (String token : rawM.split(";")) {
                    String[] xyz = token.split(",");
                    if (xyz.length == 3) {
                        machines.add(new BlockPos3(
                                Integer.parseInt(xyz[0].trim()),
                                Integer.parseInt(xyz[1].trim()),
                                Integer.parseInt(xyz[2].trim())));
                    }
                }
            }
            Map<String, String> pins = new LinkedHashMap<>();
            Map<String, String> confirmed = new LinkedHashMap<>();
            for (String key : p.stringPropertyNames()) {
                if (key.startsWith("pin.")) pins.put(key.substring("pin.".length()), p.getProperty(key));
                if (key.startsWith("confirmed.")) confirmed.put(key.substring("confirmed.".length()), p.getProperty(key));
            }
            return new RecoverySnapshot(ItemKey.fromSavedTarget(reg, meta, name), orig, base, qMode, machines, savedAt,
                    Boolean.parseBoolean(p.getProperty("hasRecipePins")) ? pins : null, confirmed, p.getProperty("entryId"));
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[JobRecovery] Failed to read recovery snapshot: {}", t.toString());
            return null;
        }
    }
}
