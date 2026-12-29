package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.building.projection.GhostProjection;
import com.rtsforeman.legacy.building.projection.ProjectionManager;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 排式建设工序流 —— 「一排做完再做下一排」的唯一顺序来源。
 *
 * <pre>
 *   SCAFFOLD  供能设备的临时支撑（机器不预垫：LINES 阶段的线/管就是它的相邻支撑）
 *   SUPPLY    供能设备（电池箱，最左，facing = 线方向）
 *   LINES     这一排预留槽的线缆（每台机器背后一格）
 *   MACHINES  这一排预留槽的机器
 *   → 本排预留槽都建好后就轮到下一条有预留槽的排
 * </pre>
 *
 * <p>排/槽来自 {@link RowRegistry}（work_rows / work_row_slots）。这里不另存工序进度 ——
 * 每个阶段都从「库里预留了哪些槽 + 世界里这些格现在是空还是已有方块」现算，重启/重登不会卡死。</p>
 *
 * <p>「可达最近 / 步行代价」只在同一阶段内决定候选先后（由调用方对允许集合算），
 * 不允许跨阶段插队：{@link #allowsProjection} 给 TaskManager 的投影派发做门控，
 * {@link #filterSites} 给 BuildOrderManager 的机器选址做门控。</p>
 */
public final class RowBuildFlow {
    public enum Stage { NONE, SCAFFOLD, SUPPLY, LINES, MACHINES }

    /** 一块临时支撑：{@code at} 是支撑块位置，{@code above} 是它托着的格（放好后撤支撑）。 */
    public static final class Scaffold {
        public final int[] at;
        public final int[] above;

        Scaffold(int[] at, int[] above) {
            this.at = at;
            this.above = above;
        }
    }

    /** 当前正在做的那条排 + 阶段 + 本阶段被允许的目标格（只读快照）。 */
    public static final class Active {
        public RowRegistry.RowRecord row;
        public Stage stage = Stage.NONE;
        public final List<Scaffold> scaffolds = new ArrayList<>();
        public final List<int[]> lines = new ArrayList<>();
        public final List<int[]> machines = new ArrayList<>();
        public int[] supply;
    }

    private static final String LABEL_SUPPLY = "建设供能:";
    private static final String LABEL_LINE = "建设管线:";
    private static final String LABEL_POWER_SUPPORT = "建设供能支撑:";
    private static final String LABEL_SUPPORT = "建设支撑:";

    private static Active cache;
    private static Object cacheWorld;
    private static int cacheDim = Integer.MIN_VALUE;
    private static long cacheAtMs;

    private RowBuildFlow() {}

    /** 只读缓存（200ms）：compute 会查库 + 扫世界，多个调用方同一 tick 不重复算。 */
    public static Active compute(Minecraft mc) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) return null;
        long now = System.currentTimeMillis();
        int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        if (cache != null && cacheWorld == mc.theWorld && cacheDim == dim && now - cacheAtMs < 200L) return cache;
        Active a;
        try {
            a = computeNow(mc);
        } catch (Throwable t) {
            a = null;
        }
        cache = a;
        cacheWorld = mc.theWorld;
        cacheDim = dim;
        cacheAtMs = now;
        return a;
    }

    public static void invalidate() {
        cache = null;
        cacheWorld = null;
        cacheDim = Integer.MIN_VALUE;
        cacheAtMs = 0L;
    }

    private static Active computeNow(Minecraft mc) throws Exception {
        RowRegistry reg = RowRegistry.forGame();
        if (reg == null) return null;
        String worldKey = BuildOrderStore.currentWorldKey(mc);
        int dim = mc.theWorld.provider.dimensionId;
        World w = mc.theWorld;
        BuildOrderManager mgr = BuildOrderManager.get();
        for (RowRegistry.RowRecord r : reg.list(worldKey, dim)) {
            if (r == null || RowRegistry.STATUS_CANCELLED.equals(r.status)) continue;
            List<RowRegistry.Slot> reserved = new ArrayList<>();
            for (RowRegistry.Slot s : r.slots) {
                if (RowRegistry.SLOT_RESERVED.equals(s.state)) reserved.add(s);
            }
            if (reserved.isEmpty()) continue;

            Active a = new Active();
            a.row = r;
            Set<String> orderIds = new HashSet<>();
            if (r.orderId != null && !r.orderId.isEmpty()) orderIds.add(r.orderId);
            for (RowRegistry.Slot s : reserved) if (s.orderId != null && !s.orderId.isEmpty()) orderIds.add(s.orderId);
            boolean building = false;
            for (String oid : orderIds) {
                BuildOrder o = mgr.findOrder(oid);
                if (o != null && !o.getState().isTerminal() && o.getStage() == BuildOrder.Stage.BUILD) {
                    building = true;
                    break;
                }
            }
            if (!building) {
                // 工单还在整平（还没轮到建设）→ 排式投影全部压住，等它进入 BUILD 阶段再开工。
                return a;
            }

            List<RowRegistry.Slot> pendingSlots = new ArrayList<>();
            for (RowRegistry.Slot s : reserved) {
                if (isEmpty(w, s.machine)) pendingSlots.add(s);
            }
            if (pendingSlots.isEmpty()) {
                // 这条排预留的槽都建好了 → 看下一条排
                continue;
            }

            boolean supplyEmpty = r.supply != null && isEmpty(w, r.supply);
            if (supplyEmpty) addScaffoldIfNeeded(w, a, r.supply);
            // 机器下面不再预垫一排脚手架：LINES 阶段会先把背面的线/管放好，线缆/管道方块本身就是
            // 相邻支撑（hasAdjacentSupport 只要求非空气/非液体/不可替换），机器直接贴着它放。
            // 只有供能设备（最左）还需要垫一块（放完就撤）。
            if (!a.scaffolds.isEmpty()) {
                a.stage = Stage.SCAFFOLD;
                return a;
            }
            if (supplyEmpty) {
                a.stage = Stage.SUPPLY;
                a.supply = r.supply;
                return a;
            }
            // 没有线缆的策略（熔炉 / 箱子 / 默认单方块：Row.lines 为空）不走进 LINES 阶段：
            // 这种排的槽位 line 只是占位（= machine），不能拿去当线缆格。
            if (!r.lines.isEmpty()) {
                for (RowRegistry.Slot s : pendingSlots) {
                    if (isEmpty(w, s.line)) a.lines.add(s.line);
                }
            }
            if (!a.lines.isEmpty()) {
                a.stage = Stage.LINES;
                return a;
            }
            // 多层堆叠（熔炉 / 箱子 3 层）：**整层先下后上**。
            // 只放「最低的、还有空槽的那一层」；这一层的槽全部放完（不再在 pendingSlots 里）才轮到上一层。
            // （以前只要求「这一列的下面那台已放」→ 会先放了几台底层就跳去上层同一列，用户：先建上面后建下面。）
            // GT 单方块全部同层 → 行为不变。
            int lowestY = Integer.MAX_VALUE;
            for (RowRegistry.Slot s : pendingSlots) lowestY = Math.min(lowestY, s.machine[1]);
            for (RowRegistry.Slot s : pendingSlots) {
                if (s.machine[1] == lowestY) a.machines.add(s.machine);
            }
            a.stage = Stage.MACHINES;
            return a;
        }
        return null;
    }

    private static void addScaffoldIfNeeded(World w, Active a, int[] p) {
        if (!ProjectionManager.hasAdjacentSupport(w, new BlockPos3(p[0], p[1], p[2]))) {
            int[] below = {p[0], p[1] - 1, p[2]};
            if (isEmpty(w, below)) a.scaffolds.add(new Scaffold(below, p));
        }
    }

    private static boolean isEmpty(World w, int[] p) {
        if (w == null || p == null || p.length < 3) return false;
        Block b = w.getBlock(p[0], p[1], p[2]);
        if (b == null || b.isAir(w, p[0], p[1], p[2])) return true;
        return b.isReplaceable(w, p[0], p[1], p[2]);
    }

    private static boolean isRowLabel(String label) {
        if (label == null) return false;
        return label.startsWith(LABEL_SUPPLY) || label.startsWith(LABEL_LINE)
                || label.startsWith(LABEL_POWER_SUPPORT) || label.startsWith(LABEL_SUPPORT);
    }

    /**
     * 投影门控：排式投影只在「当前排的当前阶段」被允许派发；不是排式投影的一律放行。
     * 返回 null = 这个世界没有排式工单（不做任何限制）。
     */
    public static java.util.function.Predicate<GhostProjection> projectionGate(Minecraft mc) {
        final Active a = compute(mc);
        if (a == null) return null;
        final Set<Long> allowed = new HashSet<>();
        if (a.stage == Stage.SCAFFOLD) {
            for (Scaffold s : a.scaffolds) allowed.add(pack(s.at));
        } else if (a.stage == Stage.SUPPLY) {
            if (a.supply != null) allowed.add(pack(a.supply));
        } else if (a.stage == Stage.LINES) {
            for (int[] l : a.lines) allowed.add(pack(l));
        }
        return g -> {
            if (g == null || g.pos == null) return true;
            if (!isRowLabel(g.groupLabel)) return true;
            return allowed.contains(pack(g.pos.x, g.pos.y, g.pos.z));
        };
    }

    /**
     * 机器选址门控：排里的机器格只在 MACHINES 阶段（且属于当前排的待建槽）才可选；
     * 不是排机器格的站点（普通订单）不受限制。返回 null = 没有排式工单（不做任何限制）。
     */
    public static List<BuildOrder.Site> filterSites(Minecraft mc, List<BuildOrder.Site> sites) {
        if (sites == null || sites.isEmpty()) return sites;
        Active a = compute(mc);
        if (a == null) return sites;
        Set<Long> allowed = new HashSet<>();
        if (a.stage == Stage.MACHINES) {
            for (int[] m : a.machines) allowed.add(pack(m));
        }
        Set<Long> managed = managedMachinePositions(mc, a);
        List<BuildOrder.Site> out = new ArrayList<>(sites.size());
        for (BuildOrder.Site s : sites) {
            if (s == null || s.pos == null) continue;
            long k = pack(s.pos.x, s.pos.y, s.pos.z);
            if (!managed.contains(k) || allowed.contains(k)) out.add(s);
        }
        return out;
    }

    private static Set<Long> managedMachinePositions(Minecraft mc, Active a) {
        Set<Long> out = new HashSet<>();
        try {
            RowRegistry reg = RowRegistry.forGame();
            if (reg == null) return out;
            String worldKey = BuildOrderStore.currentWorldKey(mc);
            int dim = mc.theWorld.provider.dimensionId;
            for (RowRegistry.RowRecord r : reg.list(worldKey, dim)) {
                if (r == null || RowRegistry.STATUS_CANCELLED.equals(r.status)) continue;
                for (RowRegistry.Slot s : r.slots) out.add(pack(s.machine));
                for (int[] m : r.machines) out.add(pack(m));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static long pack(int[] p) {
        return pack(p[0], p[1], p[2]);
    }

    private static long pack(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (y & 0xFFF) << 26) | (long) (z & 0x3FFFFFF);
    }

    /**
     * 每 tick：把当前阶段还缺的排式投影补上（支撑块 / 供能设备 / 线缆）。机器由 BuildOrderManager 走订单放置。
     */
    public static void tick(Minecraft mc) {
        try {
            ensureRowFacings(mc);
        } catch (Throwable ignored) {
        }
        Active a = compute(mc);
        if (a == null || a.stage == null || a.stage == Stage.NONE) return;
        try {
            ProjectionManager pm = ProjectionManager.get();
            if (pm == null) return;
            int dim = mc.theWorld.provider.dimensionId;
            String worldKey = BuildOrderStore.currentWorldKey(mc);
            String tag = a.row.id != null && a.row.id.length() > 8 ? a.row.id.substring(0, 8) : a.row.id;
            if (a.stage == Stage.SCAFFOLD) {
                ItemKey key = ItemKey.fromCanonicalKey(StorageAccessConfig.get().getRowSupportItem());
                ItemStack proto = key == null ? null : ItemKeyAdapter.toStack(key);
                if (proto == null) return;
                for (Scaffold s : a.scaffolds) {
                    BlockPos3 at = new BlockPos3(s.at[0], s.at[1], s.at[2]);
                    if (pm.getProjection(dim, at) != null) continue;
                    GhostProjection gp = pm.addProjection(mc.theWorld, at, proto, ForgeDirection.UNKNOWN,
                            LABEL_SUPPORT + tag, false);
                    if (gp != null) {
                        RowSupplyScaffolds.watch(worldKey, dim, at,
                                new BlockPos3(s.above[0], s.above[1], s.above[2]));
                    }
                }
            } else if (a.stage == Stage.SUPPLY && a.supply != null) {
                BlockPos3 sp = new BlockPos3(a.supply[0], a.supply[1], a.supply[2]);
                if (pm.getProjection(dim, sp) == null) {
                    ItemKey key = ItemKey.fromCanonicalKey(StorageAccessConfig.get().getRowSupplyItem());
                    ItemStack proto = key == null ? null : ItemKeyAdapter.toStack(key);
                    if (proto == null) return;
                    // 供能设备（燃煤锅炉）的「正面」不输出蒸汽（MTEBoiler.pushSteamToInventories 跳过 front 和 DOWN）
                    // → 正面朝 lineDirection 的反方向（背对管线），管线那一侧才是普通可输出面。
                    pm.addProjection(mc.theWorld, sp, proto, lineDirection(a.row.facing).getOpposite(),
                            LABEL_SUPPLY + tag, false);
                }
            } else if (a.stage == Stage.LINES) {
                ItemKey key = ItemKey.fromCanonicalKey(StorageAccessConfig.get().getRowCableItem());
                ItemStack proto = key == null ? null : ItemKeyAdapter.toStack(key);
                if (proto == null) return;
                for (int[] l : a.lines) {
                    BlockPos3 p = new BlockPos3(l[0], l[1], l[2]);
                    if (pm.getProjection(dim, p) != null) continue;
                    pm.addProjection(mc.theWorld, p, proto, ForgeDirection.UNKNOWN, LABEL_LINE + tag, false);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static ForgeDirection lineDirection(String facing) {
        try {
            return RowLayoutPlanner.lineDirection(ForgeDirection.valueOf(facing));
        } catch (Throwable t) {
            return ForgeDirection.EAST;
        }
    }

    /** 这张工单是不是占过排里的槽（排式工单）。是的话，待建槽缺失时绝不能退回「普通排布」乱放。 */
    public static boolean isRowOrder(Minecraft mc, String orderId) {
        if (mc == null || mc.theWorld == null || orderId == null || orderId.isEmpty()) return false;
        try {
            RowRegistry reg = RowRegistry.forGame();
            if (reg == null) return false;
            int dim = mc.theWorld.provider.dimensionId;
            for (RowRegistry.RowRecord r : reg.list(BuildOrderStore.currentWorldKey(mc), dim)) {
                if (r == null || r.slots.isEmpty()) continue;
                for (RowRegistry.Slot s : r.slots) {
                    if (orderId.equals(s.orderId)) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 诊断用：当前工序列一行文字（没有排式工单 → null）。 */
    public static String describe(Minecraft mc) {
        Active a = compute(mc);
        if (a == null) return null;
        StringBuilder sb = new StringBuilder();
        sb.append(a.stage).append(" row=").append(a.row.id);
        if (a.stage == Stage.SCAFFOLD) sb.append(" scaffolds=").append(a.scaffolds.size());
        if (a.stage == Stage.SUPPLY && a.supply != null) {
            sb.append(" supply=").append(a.supply[0]).append(',').append(a.supply[1]).append(',').append(a.supply[2]);
        }
        if (a.stage == Stage.LINES) sb.append(" lines=").append(a.lines.size());
        if (a.stage == Stage.MACHINES) sb.append(" machines=").append(a.machines.size());
        return sb.toString();
    }

    // ---------------------------------------------------------------------
    //  排式机器 / 供能设备的朝向修正（2026-12-24）
    // ---------------------------------------------------------------------

    private static long facingFixAtMs;

    /**
     * 排式布局的朝向修正（2 秒节流；由 WorkflowRuntime 每 tick 调，不受工单门控影响）：
     *
     * <ul>
     *   <li><b>蒸汽单方块机器</b>：GT5U 的 MTEBasicMachine 有两个面——
     *       正面 {@code mMainFacing}（Shift+扳手改，任何物流/流体都不能进出）；
     *       输出面 {@code IGregTechTileEntity.getFrontFacing()}（扳手右键改；蒸汽机器的「排气口」，
     *       MTEBasicMachineBronze.allowToCheckRecipe 会用 getFrontFacing() 去查前方方块，被堵则不出下一配方）。
     *       → 正面 = 排的 facing（朝通道）；排气口若被堵（或正好是正面）→ 换到一个空气侧（优先上）。</li>
     *   <li><b>燃煤锅炉（供能设备）</b>：MTEBoiler.pushSteamToInventories 跳过 front 和 DOWN（正面不出蒸汽）
     *       → 锅炉 front 设为 lineDirection 的反方向（背对管线；管线侧才是普通面，能输出蒸汽）。</li>
     * </ul>
     */
    public static void ensureRowFacings(Minecraft mc) {
        long now = System.currentTimeMillis();
        if (now - facingFixAtMs < 2000L) return;
        facingFixAtMs = now;
        if (mc == null || mc.theWorld == null) return;
        try {
            RowRegistry reg = RowRegistry.forGame();
            if (reg == null) return;
            String wk = BuildOrderStore.currentWorldKey(mc);
            int dim = mc.theWorld.provider.dimensionId;
            // 关键（2026-12-24 事故）：mc.theWorld 是**客户端**世界，集成服务器有自己的一份 TileEntity。
            // 只改客户端 TE 的 facing 会被服务端同步值覆盖回来（日志里 排气口 NORTH→UP 每 2 秒重复出现），
            // 服务端机器仍是旧朝向 ⇒ 排气口仍被堵 ⇒ stalled。这里改走服务端世界的 TE（单人集成服同 JVM 可直接改）。
            World w = mc.theWorld;
            try {
                net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
                if (srv != null) {
                    World sw = srv.worldServerForDimension(dim);
                    if (sw != null && sw != mc.theWorld) w = sw;
                }
            } catch (Throwable ignored) {
            }
            for (RowRegistry.RowRecord rr : reg.list(wk, dim)) {
                if (rr == null || rr.slots == null || RowRegistry.STATUS_CANCELLED.equals(rr.status)) continue;
                ForgeDirection f;
                try { f = ForgeDirection.valueOf(rr.facing); } catch (Throwable ignored) { continue; }
                if (f == null || f == ForgeDirection.UNKNOWN) continue;
                for (RowRegistry.Slot s : rr.slots) {
                    if (s == null || s.machine == null || s.machine.length < 3) continue;
                    // 只修正仍属本排的机器位；FREE 槽（已被释放/待复用）或旧状态不动，避免误改用户新放的方块。
                    if (!RowRegistry.SLOT_RESERVED.equals(s.state) && !RowRegistry.SLOT_BUILT.equals(s.state)) continue;
                    orientRowMachine(w, s.machine[0], s.machine[1], s.machine[2], f);
                }
                if (rr.supply != null && rr.supply.length >= 3) {
                    ForgeDirection away = RowLayoutPlanner.lineDirection(f).getOpposite();
                    setGtFront(w, rr.supply[0], rr.supply[1], rr.supply[2], away);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 排里一台机器的朝向：正面=rowFacing；排气口(output face)被堵/等于正面时换到空气侧。 */
    private static void orientRowMachine(World world, int x, int y, int z, ForgeDirection rowFacing) {
        try {
            net.minecraft.tileentity.TileEntity te = world.getTileEntity(x, y, z);
            if (!(te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity)) return;
            gregtech.api.interfaces.tileentity.IGregTechTileEntity gt =
                    (gregtech.api.interfaces.tileentity.IGregTechTileEntity) te;
            Object m = gt.getMetaTileEntity();
            if (m instanceof gregtech.api.metatileentity.implementations.MTEBasicMachine) {
                gregtech.api.metatileentity.implementations.MTEBasicMachine bm =
                        (gregtech.api.metatileentity.implementations.MTEBasicMachine) m;
                if (bm.mMainFacing != rowFacing) {
                    try { bm.setMainFacing(rowFacing); } catch (Throwable ignored) {}
                }
            }
            ForgeDirection cur = gt.getFrontFacing();
            boolean curOk = cur != null && cur != ForgeDirection.UNKNOWN && cur != rowFacing
                    && world.isAirBlock(x + cur.offsetX, y + cur.offsetY, z + cur.offsetZ);
            if (curOk) return;
            ForgeDirection[] cands = {ForgeDirection.UP, rowFacing.getOpposite(),
                    ForgeDirection.NORTH, ForgeDirection.EAST, ForgeDirection.SOUTH, ForgeDirection.WEST};
            for (ForgeDirection c : cands) {
                if (c == null || c == rowFacing || c == ForgeDirection.UNKNOWN) continue;
                if (!world.isAirBlock(x + c.offsetX, y + c.offsetY, z + c.offsetZ)) continue;
                if (!gt.isValidFacing(c)) continue;
                gt.setFrontFacing(c);
                try { world.markBlockForUpdate(x, y, z); } catch (Throwable ignored) {}
                try {
                    com.rtsforeman.legacy.GtnhRtsMod.LOG.info("[RowBuildFlow] 排气口 @({},{},{}) {} → {}", x, y, z, cur, c);
                } catch (Throwable ignored) {}
                return;
            }
        } catch (Throwable ignored) {
        }
    }

    /** 供能设备（锅炉）的正面朝向（MTEBoiler：正面和底面不出蒸汽）。 */
    private static void setGtFront(World world, int x, int y, int z, ForgeDirection want) {
        if (world == null || want == null || want == ForgeDirection.UNKNOWN) return;
        try {
            net.minecraft.tileentity.TileEntity te = world.getTileEntity(x, y, z);
            if (!(te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity)) return;
            gregtech.api.interfaces.tileentity.IGregTechTileEntity gt =
                    (gregtech.api.interfaces.tileentity.IGregTechTileEntity) te;
            if (gt.getFrontFacing() == want) return;
            if (!gt.isValidFacing(want)) return;
            ForgeDirection old = gt.getFrontFacing();
            gt.setFrontFacing(want);
            try { world.markBlockForUpdate(x, y, z); } catch (Throwable ignored) {}
            try {
                com.rtsforeman.legacy.GtnhRtsMod.LOG.info("[RowBuildFlow] 锅炉正面 @({},{},{}) {} → {}", x, y, z, old, want);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }
}
