package com.rtsforeman.scan;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.client.Minecraft;
import net.minecraft.world.World;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.rtsforeman.compat.gtnhrts.GtnhrtsStationSync;
import com.rtsforeman.RtsForeman;
import com.rtsforeman.world.BlockPos3;
import com.rtsforeman.world.DoubleChests;
import com.rtsforeman.world.Station;
import com.rtsforeman.world.WorldKey;

/**
 * Foreman's station ledger.
 *
 * <p>Replaces gtnhrts' radius-based automatic station discovery: only stations the player places
 * are recorded. A placed container or device is auto-bound a few ticks after the placement event;
 * walking near existing blocks never binds them. The optional manual bind/unbind command is only a
 * recovery tool. Binding is persisted to {@code config/rtsforeman/stations-<world>.json}, loaded
 * chunks are re-inspected periodically and entries whose block has disappeared are removed.
 * The ledger is the single source of truth: entries are injected into gtnhrts' StationRegistry and
 * any station injected by another gtnhrts path is removed again before the client tick finishes.</p>
 *
 * <p>2026-12-24 P1a: the data model is now rtsforeman's own ({@link BlockPos3}, {@link Station});
 * every gtnhrts access lives in {@link GtnhrtsStationSync} (deleted when the bridge is cut, P2).</p>
 */
public final class ForemanStations {

    private static final ForemanStations INSTANCE = new ForemanStations();
    private static final int LEDGER_VERSION = 2;
    private static final String BINDING_PLACED = "placed";
    private static final String BINDING_MANUAL = "manual";
    /**
     * 已登记站点连续「方块是空气/液体」至少这么久（tick）才确认真的没了并自愈解绑（20 tick = 1s）。
     * 用时间戳而不是「次数」：verifyLoaded 会被 requestVerify / scanAroundPlayer / placed / broken 提前触发，
     * 按次数算会在同一 tick 或 1 tick 内凑满，挡不住客户端瞬时读空。
     */
    private static final long GONE_CONFIRM_TICKS = 20L;
    /** 进世界 / 切世界 / 换维度后多久（tick）内不做 gone 判定（客户端方块/世界数据可能未就绪）。 */
    private static final long DIM_GRACE_TICKS = 100L;

    public static ForemanStations get() {
        return INSTANCE;
    }

    /** Persisted record for one station. Coordinates are world-block coordinates. */
    public static final class Entry {
        public int dim;
        public int x;
        public int y;
        public int z;
        public String type = "";
        public String machineId = "";
        public String name = "";
        public int tier;
        public int metaTileId = -1;
        public int configuredCircuit = -1;
        public int heatCapacity;
        public boolean insideCleanroom;
        public boolean underpowered;
        /** How this entry entered the ledger. Version 2 only accepts explicit manual bindings. */
        public String binding = "";
        /** Epoch milliseconds of the successful manual binding. */
        public long boundAt;
        public List<int[]> inputBuses = new ArrayList<>();
        public List<int[]> outputBuses = new ArrayList<>();
        public List<int[]> inputHatches = new ArrayList<>();
        public List<int[]> outputHatches = new ArrayList<>();
        public long updatedAt;
        /**
         * 非落盘：第一次在 verifyLoaded 看到「方块是空气/液体」的 tick；0 = 还没看到或缺席已恢复。
         * 连续缺席 >= GONE_CONFIRM_TICKS 才自愈解绑（BreakEvent 漏掉/别处拆了时的兜底）。
         */
        public transient long goneSinceTick;

        public String key() {
            return dim + ":" + x + ":" + y + ":" + z;
        }
    }

    private static final class Ledger {
        int version = LEDGER_VERSION;
        String world = "";
        List<Entry> entries = new ArrayList<>();
    }

    private static final class Pending {
        int dim, x, y, z;
        long dueTick;
    }

    private static final class PendingBreak {
        int dim, x, y, z;
        long startTick, dueTick;
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting()
        .create();

    private String worldKey = "";
    private int dim = Integer.MIN_VALUE;
    private boolean inWorld = false;
    private Ledger ledger = new Ledger();
    private File ledgerFile;

    /** live Station objects for current dimension keyed by dim:x:y:z */
    private final Map<String, Station> live = new LinkedHashMap<>();
    /** blocks placed by the player, inspected a few ticks later once the TileEntity is ready */
    private final Deque<Pending> pending = new ArrayDeque<>();
    /** blocks broken by the player; BreakEvent fires before removal, so unbind once the block is gone */
    private Deque<PendingBreak> pendingBreaks = new ArrayDeque<>();

    /**
     * A field added by hot class redefinition is null on the already-live singleton (its field
     * initializer is not re-run), so never touch pendingBreaks directly.
     */
    private Deque<PendingBreak> pendingBreaks() {
        if (pendingBreaks == null) pendingBreaks = new ArrayDeque<>();
        return pendingBreaks;
    }
    /**
     * gtnhrts 适配桥（P1a）。热载旧单例的新字段为 null → lazy getter（沿用 pendingBreaks 的惯例）。
     * P2 拆桥后这个字段连同 GtnhrtsStationSync 一起删。
     */
    private GtnhrtsStationSync gtnhrts;

    private GtnhrtsStationSync gtnhrts() {
        if (gtnhrts == null) gtnhrts = new GtnhrtsStationSync();
        return gtnhrts;
    }
    private long ticks = 0;
    /** 进世界 / 切世界 / 换维度后的宽限截止 tick（本世界 tick 计数）；0 = 未设置。 */
    private long dimGraceUntilTick = 0L;
    private boolean dirty = false;
    private volatile boolean verifyRequested = true;

    private ForemanStations() {}

    // ------------------------------------------------------------------ tick

    /** Called by {@code ClientTickHandler} at the END of every client tick. */
    public synchronized void onClientTick() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
                if (inWorld) leaveWorld();
                return;
            }
            ensureSession(mc);
            if (!inWorld) return;
            // 热载兜底：若 dimGraceUntilTick 是新加的字段（默认 0，本局 ticks 已很大）→ 首 tick 补一个宽限。
            if (dimGraceUntilTick == 0L) dimGraceUntilTick = ticks + DIM_GRACE_TICKS;
            ticks++;
            boolean placed = processPending(mc);
            boolean broken = processPendingBreaks(mc);
            if (verifyRequested || placed || broken || ticks % 20L == 0L) {
                verifyRequested = false;
                verifyLoaded(mc);
                gtnhrts().sync(mc, dim, live);
            }
            if (ticks % 20L == 0L) gtnhrts().refreshBoundStorageContents(mc, ledger.entries, dim);
            saveIfDirty(mc);
        } catch (Throwable t) {
            RtsForeman.LOG.warn("ForemanStations tick failed: " + t);
        }
    }

    private void ensureSession(Minecraft mc) {
        String key = WorldKey.resolveCurrentWorldKey(mc);
        int d = mc.theWorld.provider.dimensionId;
        if (!inWorld) {
            inWorld = true;
            worldKey = key;
            loadLedger(mc, key);
            verifyRequested = true;
            ticks = 0;
            dimGraceUntilTick = DIM_GRACE_TICKS;
            clearGoneMarks();
        } else if (!key.equals(worldKey)) {
            saveNow(mc);
            gtnhrts().clearInjected();
            live.clear();
            pending.clear();
            pendingBreaks().clear();
            worldKey = key;
            loadLedger(mc, key);
            ticks = 0;
            dimGraceUntilTick = DIM_GRACE_TICKS;
            clearGoneMarks();
            verifyRequested = true;
        }
        if (d != dim) {
            if (dim != Integer.MIN_VALUE) gtnhrts().clearInjected();
            dim = d;
            live.clear();
            pending.clear();
            pendingBreaks().clear();
            dimGraceUntilTick = ticks + DIM_GRACE_TICKS;
            clearGoneMarks();
            verifyRequested = true;
        }
        // gtnhrts' storage access config normally gets loaded by its scanner; load it ourselves.
        gtnhrts().ensureAccessLoaded(key, dim);
    }

    private void leaveWorld() {
        Minecraft mc = Minecraft.getMinecraft();
        saveNow(mc);
        gtnhrts().clearInjected();
        live.clear();
        pending.clear();
        pendingBreaks().clear();
        inWorld = false;
        worldKey = "";
        dim = Integer.MIN_VALUE;
        ticks = 0;
        dimGraceUntilTick = 0L;
        dirty = false;
        ledger = new Ledger();
        gtnhrts().resetState();
    }

    /** Replacement for StationRegistry.scanAroundPlayer(): never performs the old radius scan. */
    public synchronized int onScanRequested() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.theWorld != null && mc.thePlayer != null) {
            try {
                if (!inWorld) ensureSession(mc);
                if (inWorld) {
                    verifyLoaded(mc);
                    gtnhrts().sync(mc, dim, live);
                    saveIfDirty(mc);
                }
            } catch (Throwable t) {
                gtnhrts().noteError(t);
                RtsForeman.LOG.warn("onScanRequested sync failed: " + t);
            }
        }
        verifyRequested = true;
        int n = 0;
        for (Entry e : ledger.entries) if (e.dim == dim) n++;
        return n;
    }

    /** Called from gtnhrts' getStations() path; not needed anymore. */
    public void requestVerify() {
        verifyRequested = true;
    }

    /**
     * Player placed a block (Forge PlaceEvent / MultiPlaceEvent on the integrated server
     * thread). The actual station is inspected a few ticks later on the client thread, once the
     * block's TileEntity is ready. Only this placement event binds automatically; walking near an
     * old machine or chest never does.
     */
    public synchronized void onBlockPlaced(int eventDim, int x, int y, int z) {
        if (!inWorld || eventDim != dim) return;
        Pending p = new Pending();
        p.dim = eventDim;
        p.x = x;
        p.y = y;
        p.z = z;
        p.dueTick = ticks + 3L;
        pending.addLast(p);
    }

    /**
     * Player broke a block (Forge BreakEvent on the integrated server thread). The event fires
     * before the block is actually removed, so remember the coordinate and unbind it in
     * {@link #processPendingBreaks(Minecraft)} once the block is really gone (air/liquid).
     * Only an entry whose exact coordinate was broken is removed; if the break is cancelled by
     * another handler the bound station simply stays.
     */
    public synchronized void onBlockBroken(int eventDim, int x, int y, int z) {
        if (!inWorld || eventDim != dim) return;
        PendingBreak b = new PendingBreak();
        b.dim = eventDim;
        b.x = x;
        b.y = y;
        b.z = z;
        b.startTick = ticks;
        b.dueTick = ticks + 2L;
        pendingBreaks().addLast(b);
    }

    /** Process placements due this tick. Returns true when at least one station was bound/updated. */
    private boolean processPending(Minecraft mc) {
        boolean changed = false;
        while (!pending.isEmpty() && pending.peekFirst().dueTick <= ticks) {
            Pending p = pending.pollFirst();
            if (p.dim != dim) continue;
            try {
                if (tryRegisterPlaced(mc, p.x, p.y, p.z)) changed = true;
            } catch (Throwable t) {
                RtsForeman.LOG.warn("Could not auto-bind placed block at " + p.x + "," + p.y + "," + p.z + ": " + t);
            }
        }
        return changed;
    }

    /** Process breaks whose block should be gone by now. Returns true when a ledger entry was removed. */
    private boolean processPendingBreaks(Minecraft mc) {
        boolean changed = false;
        World world = mc.theWorld;
        if (world == null) {
            pendingBreaks().clear();
            return false;
        }
        Deque<PendingBreak> queue = pendingBreaks();
        while (!queue.isEmpty() && queue.peekFirst().dueTick <= ticks) {
            PendingBreak b = queue.pollFirst();
            if (b.dim != dim) continue;
            try {
                Entry e = findEntry(ledger.entries, b.dim, b.x, b.y, b.z);
                if (e == null) continue;
                boolean gone;
                try {
                    gone = world.isAirBlock(b.x, b.y, b.z)
                        || world.getBlock(b.x, b.y, b.z)
                            .getMaterial()
                            .isLiquid();
                } catch (Throwable t) {
                    gone = false;
                }
                if (!gone) {
                    // The break may still be pending (client/server thread timing), or another
                    // protection handler cancelled it. Retry briefly, then give up.
                    if (ticks - b.startTick < 100L) {
                        b.dueTick = ticks + 2L;
                        queue.addLast(b);
                    }
                    continue;
                }
                String key = e.key();
                live.remove(key);
                ledger.entries.remove(e);
                dirty = true;
                changed = true;
                RtsForeman.LOG.info(
                    "Auto-unbound broken station {} [{}] at {},{},{} dim {}",
                    e.name,
                    e.type,
                    e.x,
                    e.y,
                    e.z,
                    e.dim);
            } catch (Throwable t) {
                RtsForeman.LOG.warn(
                    "Could not unbind broken block at " + b.x + "," + b.y + "," + b.z + ": " + t);
            }
        }
        return changed;
    }

    /** Bind a station that the player just placed. Returns true when an entry was created/updated. */
    private boolean tryRegisterPlaced(Minecraft mc, int x, int y, int z) {
        World world = mc.theWorld;
        if (world == null || !world.blockExists(x, y, z)) return false;
        BlockPos3 canonical = DoubleChests.canonical(world, new BlockPos3(x, y, z));
        Station ws = inspectAt(world, canonical.x, canonical.y, canonical.z);
        if (ws == null || ws.pos == null || ws.type == null) return false;
        Entry e = findEntry(ledger.entries, dim, canonical.x, canonical.y, canonical.z);
        boolean created = e == null;
        if (created) {
            e = new Entry();
            e.dim = dim;
            e.x = canonical.x;
            e.y = canonical.y;
            e.z = canonical.z;
            ledger.entries.add(e);
        }
        copyFrom(e, ws);
        if (e.boundAt <= 0L) e.boundAt = System.currentTimeMillis();
        if (!BINDING_MANUAL.equals(e.binding)) e.binding = BINDING_PLACED;
        live.put(e.key(), ws);
        dirty = true;
        // Client-synced storages can report stock immediately. Ordinary chests need a real read.
        gtnhrts().refreshBoundStorageAt(mc, e);
        RtsForeman.LOG.info(
            "Auto-bound placed station {} [{}] at {},{},{} dim {} ({})",
            e.name,
            e.type,
            e.x,
            e.y,
            e.z,
            e.dim,
            e.binding);
        return true;
    }

    // ------------------------------------------------------ manual binding

    /** Result of an explicit bind / unbind request. Safe to show to the player as chat feedback. */
    public static final class BindResult {
        public final boolean ok;
        public final boolean changed;
        public final String message;

        BindResult(boolean ok, boolean changed, String message) {
            this.ok = ok;
            this.changed = changed;
            this.message = message;
        }
    }

    private static BindResult fail(String message) {
        return new BindResult(false, false, message);
    }

    /**
     * Explicitly bind an already placed station. This is the only path that adds a station to the
     * ledger. The binding is persisted first, then injected into gtnhrts and verified there; a
     * failed injection rolls the ledger change back so a "bound" station is never ledger-only.
     */
    public synchronized BindResult bindAt(int targetDim, int x, int y, int z) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            return fail("Not in a world.");
        }
        try {
            if (!inWorld) ensureSession(mc);
            if (!inWorld) return fail("Station ledger is not ready yet.");
            if (targetDim != dim) return fail("Target is not in the current dimension.");
            World world = mc.theWorld;
            if (!world.blockExists(x, y, z)) return fail("Target block is not loaded.");
            BlockPos3 canonical = DoubleChests.canonical(world, new BlockPos3(x, y, z));
            Station ws = inspectAt(world, canonical.x, canonical.y, canonical.z);
            if (ws == null || ws.pos == null || ws.type == null) {
                return fail("Target is not a recognised container or device.");
            }
            final String key = keyOf(targetDim, canonical.x, canonical.y, canonical.z);
            Entry e = findEntry(ledger.entries, targetDim, canonical.x, canonical.y, canonical.z);
            final boolean existed = e != null;
            final Entry rollback = existed ? copyEntry(e) : null;
            final Station previousLive = live.get(key);
            if (existed && e.boundAt > 0L) {
                copyFrom(e, ws);
                e.updatedAt = System.currentTimeMillis();
                live.put(key, ws);
                dirty = true;
                if (!saveNow(mc)) {
                    restoreEntry(e, rollback, previousLive, existed, key);
                    return fail("Could not persist the station ledger.");
                }
                if (!gtnhrts().sync(mc, dim, live) || !gtnhrts().isRegistered(ws.pos)) {
                    restoreEntry(e, rollback, previousLive, existed, key);
                    return fail("RTS registry did not accept the station; binding left unchanged.");
                }
                gtnhrts().refreshBoundStorageAt(mc, e);
                return new BindResult(true, false, "Already bound: " + display(e));
            }
            if (!existed) {
                e = new Entry();
                e.dim = targetDim;
                e.x = canonical.x;
                e.y = canonical.y;
                e.z = canonical.z;
                ledger.entries.add(e);
            }
            copyFrom(e, ws);
            e.binding = BINDING_MANUAL;
            e.boundAt = existed && e.boundAt > 0L ? e.boundAt : System.currentTimeMillis();
            live.put(key, ws);
            dirty = true;
            if (!saveNow(mc)) {
                restoreEntry(e, rollback, previousLive, existed, key);
                return fail("Could not persist the station ledger.");
            }
            if (!gtnhrts().sync(mc, dim, live) || !gtnhrts().isRegistered(ws.pos)) {
                restoreEntry(e, rollback, previousLive, existed, key);
                return fail("RTS registry did not accept the station; binding rolled back.");
            }
            gtnhrts().refreshBoundStorageAt(mc, e);
            RtsForeman.LOG.info("Bound station {} [{}] at {},{},{} dim {}", e.name, e.type, e.x, e.y, e.z, e.dim);
            return new BindResult(true, true, "Bound: " + display(e));
        } catch (Throwable t) {
            gtnhrts().noteError(t);
            RtsForeman.LOG.warn("Manual bind failed: " + t);
            return fail("Binding failed: " + t);
        }
    }

    /** Explicitly unbind a station. The block itself is left untouched. */
    public synchronized BindResult unbindAt(int targetDim, int x, int y, int z) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            return fail("Not in a world.");
        }
        try {
            if (!inWorld) ensureSession(mc);
            if (targetDim != dim) return fail("Target is not in the current dimension.");
            BlockPos3 canonical = DoubleChests.canonical(mc.theWorld, new BlockPos3(x, y, z));
            Entry e = findEntry(ledger.entries, targetDim, canonical.x, canonical.y, canonical.z);
            if (e == null) e = findEntry(ledger.entries, targetDim, x, y, z);
            if (e == null) return fail("That block is not bound.");
            final Entry rollback = copyEntry(e);
            final String key = e.key();
            final Station previousLive = live.get(key);
            final Station old = live.remove(key);
            final BlockPos3 oldPos = old != null ? old.pos : new BlockPos3(e.x, e.y, e.z);
            ledger.entries.remove(e);
            dirty = true;
            if (!saveNow(mc)) {
                ledger.entries.add(rollback);
                if (previousLive != null) live.put(key, previousLive);
                return fail("Could not persist the station ledger; station remains bound.");
            }
            boolean synced = gtnhrts().sync(mc, dim, live);
            if (oldPos != null) gtnhrts().forget(oldPos);
            RtsForeman.LOG.info("Unbound station {} [{}] at {},{},{} dim {}", rollback.name, rollback.type, rollback.x, rollback.y, rollback.z, rollback.dim);
            if (!synced) return fail("Unbound locally, but RTS synchronization reported an error.");
            return new BindResult(true, true, "Unbound: " + display(rollback));
        } catch (Throwable t) {
            gtnhrts().noteError(t);
            RtsForeman.LOG.warn("Manual unbind failed: " + t);
            return fail("Unbinding failed: " + t);
        }
    }

    private void restoreEntry(Entry e, Entry rollback, Station previousLive, boolean existed, String key) {
        if (existed && rollback != null) {
            int index = ledger.entries.indexOf(e);
            if (index < 0) ledger.entries.add(rollback);
            else ledger.entries.set(index, rollback);
        } else {
            ledger.entries.remove(e);
        }
        if (previousLive != null) live.put(key, previousLive);
        else live.remove(key);
        dirty = true;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null) {
            saveNow(mc);
            gtnhrts().sync(mc, dim, live);
        }
    }

    private static String display(Entry e) {
        String name = e.name == null || e.name.isEmpty() ? e.type : e.name;
        return (name == null || name.isEmpty() ? "station" : name) + " @ " + e.x + ", " + e.y + ", " + e.z;
    }

    // refreshBoundStorageAt / refreshBoundStorageContents / canonicalBindingPos
    // 2026-12-24 P1a：整段搬到 com.rtsforeman.compat.gtnhrts.GtnhrtsStationSync（P2 删）。

    private static String keyOf(int dim, int x, int y, int z) {
        return dim + ":" + x + ":" + y + ":" + z;
    }

    /**
     * Write-gate used by the gtnhrts storage hooks. Returns the ledger-bound canonical coordinate
     * for a storage write, or null when the target is not a manually bound storage in this world.
     * Virtual carried backpacks/wireless terminals are deliberately not exempt.
     */
    public synchronized BlockPos3 resolveBoundStorage(World world, BlockPos3 raw) {
        if (!inWorld || world == null || raw == null) return null;
        try {
            if (world.provider == null || world.provider.dimensionId != dim) return null;
            if (Station.isZeroWalkVirtualStorage(raw)) return null;
            BlockPos3 partner = DoubleChests.findPairedDoubleChestPos(world, raw);
            BlockPos3 canonical = raw;
            if (partner != null && !DoubleChests.isCanonicalHalf(raw, partner)) {
                canonical = partner;
            }
            Entry e = findEntry(ledger.entries, dim, canonical.x, canonical.y, canonical.z);
            if (e == null && partner != null) {
                e = findEntry(ledger.entries, dim, partner.x, partner.y, partner.z);
            }
            if (e == null && !canonical.equals(raw)) {
                e = findEntry(ledger.entries, dim, raw.x, raw.y, raw.z);
            }
            if (e != null && "STORAGE".equals(e.type)) return new BlockPos3(e.x, e.y, e.z);
        } catch (Throwable ignored) {}
        return null;
    }

    /** True only for a station coordinate present in the current dimension's manual ledger. */
    public synchronized boolean isBoundStationPos(BlockPos3 raw) {
        if (!inWorld || raw == null) return false;
        return findEntry(ledger.entries, dim, raw.x, raw.y, raw.z) != null;
    }

    /**
     * 明确使用/交互某个已登记站点时，发现方块真的不在（空气/液体）才取消登记。
     * 只在调用方正要用这个站点时调用（轮询扫描不会走这里）；区块未加载/不可读时不作判断。
     * 返回 true 表示确实删除了绑定。
     */
    public synchronized boolean reportMissingOnUse(BlockPos3 raw) {
        if (!inWorld || raw == null) return false;
        Minecraft mc = Minecraft.getMinecraft();
        World world = mc == null ? null : mc.theWorld;
        if (world == null || world.provider == null || world.provider.dimensionId != dim) return false;
        if (!world.blockExists(raw.x, raw.y, raw.z)) return false;
        try {
            boolean gone = world.isAirBlock(raw.x, raw.y, raw.z)
                || world.getBlock(raw.x, raw.y, raw.z)
                    .getMaterial()
                    .isLiquid();
            if (!gone) return false;
        } catch (Throwable ignored) {
            return false;
        }
        if (ticks < dimGraceUntilTick) return false; // 进世界/换维度宽限内不据此删除（扫描/使用都别误杀）
        Entry e = findEntry(ledger.entries, dim, raw.x, raw.y, raw.z);
        if (e == null) return false;
        live.remove(e.key());
        ledger.entries.remove(e);
        dirty = true;
        verifyRequested = true; // 下一个 verify 窗口尽早 sync，把 gtnhrts 侧的同坐标也清掉
        RtsForeman.LOG.info(
            "Unbound missing station on use: {},{},{} dim {} (block is gone)",
            e.x,
            e.y,
            e.z,
            e.dim);
        return true;
    }

    /**
     * 坐标重载：给 gtnhrts 的 {@code RtsForemanBridge} 反射用（它不知道我们换成了自有 BlockPos3）。
     * 原 {@code reportMissingOnUse(BlockPos3)} 仍在——gtnhrts 先找 3-int 重载，找不到时退回旧签名。
     */
    public synchronized boolean reportMissingOnUse(int x, int y, int z) {
        return reportMissingOnUse(new BlockPos3(x, y, z));
    }

    // ------------------------------------------------------------- ledger tick

    /** 清掉所有条目的「连续缺席」计时（切世界/换维度/重新载入账本后）。 */
    private void clearGoneMarks() {
        if (ledger == null || ledger.entries == null) return;
        for (Entry e : ledger.entries) {
            if (e != null) e.goneSinceTick = 0L;
        }
    }

    private void verifyLoaded(Minecraft mc) {
        World world = mc.theWorld;
        if (world == null) return;
        Iterator<Entry> it = ledger.entries.iterator();
        while (it.hasNext()) {
            Entry e = it.next();
            if (e.dim != dim) continue;
            if (!world.blockExists(e.x, e.y, e.z)) {
                e.goneSinceTick = 0L; // chunk unloaded: keep the cached record（缺席不算连续）
                continue;
            }
            String key = e.key();
            // 扫描不到 != 取消登记。客户端世界/区块尚未就绪、或暂时看不到方块时，账本和 live 都保留，
            // 站点继续登记；等方块可见时下面的复制会刷新它。
            // 取消登记三条：1) 玩家主动破坏（onBlockBroken -> processPendingBreaks）；
            // 2) 明确使用/交互它时发现方块已不在（use-time 校验，见 reportMissingOnUse）；
            // 3) 自愈兜底（2026-12-24）：断块已加载且连续 >= GONE_CONFIRM_TICKS 读到空气/液体 → 确认没了，
            //    清账本 + 同一 tick 的 gtnhrts().sync(...) 会把注册表/库存缓存里的同坐标一起清掉。
            boolean gone;
            try {
                gone = world.isAirBlock(e.x, e.y, e.z)
                    || world.getBlock(e.x, e.y, e.z)
                        .getMaterial()
                        .isLiquid();
            } catch (Throwable t) {
                gone = false;
            }
            if (gone) {
                if (ticks < dimGraceUntilTick) {
                    e.goneSinceTick = 0L; // 进世界/换维度宽限内：不算缺席
                    continue;
                }
                if (e.goneSinceTick <= 0L) {
                    e.goneSinceTick = ticks; // 第一次看到缺席：开始计时
                    continue;
                }
                if (ticks - e.goneSinceTick < GONE_CONFIRM_TICKS) continue; // 连续缺席还不够久 → 再等等
                live.remove(key);
                it.remove();
                dirty = true;
                RtsForeman.LOG.info(
                    "Unbound vanished station {} [{}] at {},{},{} dim {} (block gone for >= {} ticks; confirmed)",
                    e.name, e.type, e.x, e.y, e.z, e.dim, GONE_CONFIRM_TICKS);
                continue;
            }
            e.goneSinceTick = 0L; // 方块又可见/可识别：缺席计时清零
            Station ws = inspectAt(world, e.x, e.y, e.z);
            if (ws == null) {
                live.remove(key);
                // A temporarily unrecognisable multiblock/device is only taken offline; its
                // binding is kept while the block is still there.
                continue;
            }
            copyFrom(e, ws);
            live.put(key, ws);
        }
    }

    /**
     * Inspect a block using gtnhrts' full TileEntity classifier. This is deliberately broader than
     * the old Foreman ledger: manual binding also accepts vanilla furnaces and other recognised
     * workstations, not only GT machines and storage.
     */
    static Station inspectAt(World world, int x, int y, int z) {
        // P1a: gtnhrts' full TileEntity classifier via the adapter (P1b swaps this for our own
        // MachineInspector). Returns a rtsforeman.world.Station carrying the native object.
        try {
            return GtnhrtsStationSync.inspect(world, x, y, z);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Deep-copy an entry for snapshots and rollbacks. */
    private static Entry copyEntry(Entry src) {
        Entry c = new Entry();
        c.dim = src.dim;
        c.x = src.x;
        c.y = src.y;
        c.z = src.z;
        c.type = src.type;
        c.machineId = src.machineId;
        c.name = src.name;
        c.tier = src.tier;
        c.metaTileId = src.metaTileId;
        c.configuredCircuit = src.configuredCircuit;
        c.heatCapacity = src.heatCapacity;
        c.insideCleanroom = src.insideCleanroom;
        c.underpowered = src.underpowered;
        c.binding = src.binding;
        c.boundAt = src.boundAt;
        c.inputBuses = copyArrays(src.inputBuses);
        c.outputBuses = copyArrays(src.outputBuses);
        c.inputHatches = copyArrays(src.inputHatches);
        c.outputHatches = copyArrays(src.outputHatches);
        c.updatedAt = src.updatedAt;
        return c;
    }

    private static List<int[]> copyArrays(List<int[]> src) {
        List<int[]> out = new ArrayList<>();
        if (src != null) {
            for (int[] a : src) {
                if (a != null) out.add(new int[] { a.length > 0 ? a[0] : 0, a.length > 1 ? a[1] : 0, a.length > 2 ? a[2] : 0 });
            }
        }
        return out;
    }

    private static void copyFrom(Entry e, Station ws) {
        e.type = ws.type == null ? "" : ws.type.name();
        e.machineId = ws.machineId == null ? "" : ws.machineId;
        e.name = ws.displayName == null ? "" : ws.displayName;
        e.tier = ws.tier;
        e.metaTileId = ws.metaTileId;
        e.configuredCircuit = ws.configuredCircuit;
        e.heatCapacity = ws.heatCapacity;
        e.insideCleanroom = ws.insideCleanroom;
        e.underpowered = ws.isUnderpowered();
        e.inputBuses = toArrays(ws.inputBuses);
        e.outputBuses = toArrays(ws.outputBuses);
        e.inputHatches = toArrays(ws.inputHatches);
        e.outputHatches = toArrays(ws.outputHatches);
        e.updatedAt = System.currentTimeMillis();
    }

    private static List<int[]> toArrays(List<BlockPos3> list) {
        List<int[]> out = new ArrayList<>();
        if (list != null) {
            for (BlockPos3 p : list) {
                if (p != null) out.add(new int[] { p.x, p.y, p.z });
            }
        }
        return out;
    }

    private static Entry findEntry(List<Entry> list, int dim, int x, int y, int z) {
        for (Entry e : list) {
            if (e.dim == dim && e.x == x && e.y == y && e.z == z) return e;
        }
        return null;
    }

    // gtnhrts bridge (syncToGtnhrts / forgetInRts / bumpInRts / flushRtsStorageCache / clearInjected)
    // 2026-12-24 P1a：整段搬到 com.rtsforeman.compat.gtnhrts.GtnhrtsStationSync（P2 删）。

    // ----------------------------------------------------------- persistence

    public void saveIfDirty(Minecraft mc) {
        if (dirty) saveNow(mc);
    }

    public boolean saveNow(Minecraft mc) {
        if (worldKey == null || worldKey.isEmpty()) return false;
        try {
            if (ledgerFile == null) ledgerFile = ledgerFile(mc, worldKey);
            if (ledgerFile == null) return false;
            File parent = ledgerFile.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            ledger.world = worldKey;
            ledger.version = LEDGER_VERSION;
            File tmp = new File(ledgerFile.getAbsolutePath() + ".tmp");
            try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
                GSON.toJson(ledger, w);
            }
            try {
                Files.move(
                    tmp.toPath(),
                    ledgerFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException notAtomic) {
                Files.move(tmp.toPath(), ledgerFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            dirty = false;
            return true;
        } catch (Throwable t) {
            RtsForeman.LOG.warn("Could not save station ledger: " + t);
            return false;
        }
    }

    private static File ledgerFile(Minecraft mc, String worldKey) {
        if (mc == null || mc.mcDataDir == null) return null;
        String safe = worldKey.replaceAll("[^A-Za-z0-9._-]", "_");
        if (safe.length() > 80) safe = safe.substring(0, 80);
        return new File(new File(new File(mc.mcDataDir, "config"), "rtsforeman"), "stations-" + safe + ".json");
    }

    private void loadLedger(Minecraft mc, String key) {
        ledger = new Ledger();
        ledger.world = key;
        gtnhrts().resetState();
        ledgerFile = ledgerFile(mc, key);
        if (ledgerFile == null || !ledgerFile.isFile()) return;
        try (Reader r = new InputStreamReader(new FileInputStream(ledgerFile), StandardCharsets.UTF_8)) {
            Ledger loaded = GSON.fromJson(r, Ledger.class);
            if (loaded != null) {
                final boolean legacy = loaded.version < LEDGER_VERSION;
                File backup = null;
                if (loaded.version < LEDGER_VERSION) {
                    // v1 contained the stations that the player placed (auto-registered on
                    // placement). Keep them! Only make a backup copy and upgrade the schema so
                    // existing placed sites survive without having to be replaced or re-bound.
                    backup = archiveLegacyLedger(ledgerFile);
                }
                ledger = loaded;
                if (ledger.entries == null) ledger.entries = new ArrayList<>();
                if (ledger.world == null || ledger.world.isEmpty()) ledger.world = key;
                ledger.version = LEDGER_VERSION;
                for (Iterator<Entry> it = ledger.entries.iterator(); it.hasNext();) {
                    Entry e = it.next();
                    if (e == null) {
                        it.remove();
                        continue;
                    }
                    if (e.binding == null || e.binding.isEmpty()) e.binding = BINDING_PLACED;
                    if (e.boundAt <= 0L) e.boundAt = e.updatedAt > 0L ? e.updatedAt : System.currentTimeMillis();
                }
                if (legacy) {
                    dirty = true;
                    RtsForeman.LOG.info(
                        "Migrated v{} placed-station ledger ({} entries) to v2; backup at {}",
                        loaded.version,
                        ledger.entries.size(),
                        backup);
                }
            }
        } catch (Throwable t) {
            RtsForeman.LOG.warn("Could not read station ledger " + ledgerFile + ": " + t);
        }
    }

    private static File archiveLegacyLedger(File source) {
        try {
            File parent = source.getParentFile();
            File backup = new File(parent, source.getName() + ".v1.bak");
            int n = 2;
            while (backup.exists()) backup = new File(parent, source.getName() + ".v1.bak." + (n++));
            Files.copy(source.toPath(), backup.toPath(), StandardCopyOption.COPY_ATTRIBUTES);
            return backup;
        } catch (Throwable t) {
            RtsForeman.LOG.warn("Could not archive legacy station ledger " + source + ": " + t);
            return null;
        }
    }

    // --------------------------------------------------------------- access

    /** Copy of the current world's ledger entries for telemetry. */
    public synchronized List<Entry> snapshot() {
        List<Entry> out = new ArrayList<>(ledger.entries.size());
        for (Entry e : ledger.entries) {
            out.add(copyEntry(e));
        }
        return out;
    }

    public synchronized int count() {
        return ledger.entries.size();
    }

    public synchronized boolean isLive(Entry e) {
        return live.containsKey(e.key());
    }

    public synchronized int currentDim() {
        return dim;
    }

    /** True when the ledger entry is present in gtnhrts' discovered-station map. */
    public synchronized boolean isRegisteredInRts(Entry e) {
        // Use the coordinate actually injected for this ledger key (may differ from the ledger
        // coordinate for stations whose classify() pos is a computed interaction point, e.g. coke oven).
        return gtnhrts().isRegistered(gtnhrts().injectedPos(e.key(), e.x, e.y, e.z));
    }

    /** True when the ledger entry is present in gtnhrts' active (planner-visible) station map. */
    public synchronized boolean isActiveInRts(Entry e) {
        return gtnhrts().isActive(gtnhrts().injectedPos(e.key(), e.x, e.y, e.z));
    }

    public synchronized int rtsRegisteredCount() {
        int n = 0;
        for (Entry e : snapshot()) if (e.dim == dim && isRegisteredInRts(e)) n++;
        return n;
    }

    public synchronized long lastSyncAtMs() {
        return gtnhrts().lastSyncAtMs();
    }

    public synchronized long lastSyncAttemptAtMs() {
        return gtnhrts().lastSyncAttemptAtMs();
    }

    public synchronized String lastSyncError() {
        return gtnhrts().lastSyncError();
    }

    /** Whether a bound storage has been read, including a confirmed empty inventory. */
    public synchronized boolean hasStorageContentsEntry(Entry e) {
        return gtnhrts().hasStorageContentsEntry(e);
    }
}
