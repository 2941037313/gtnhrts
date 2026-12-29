package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.building.projection.DemolitionManager;
import com.rtsforeman.legacy.building.projection.ProjectionManager;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 排式布局的两件收尾事（由 {@link BuildOrderManager#onClientTick} 每 tick 调一次）：
 *
 * <ol>
 *   <li><b>供能设备的临时支撑块</b>：供能设备在管线排最左、和机器一样抬到第二格 → 下面也是空气。
 *       给它的正下方垫一块 row.supportItem（圆石）的投影；等供能设备落地的方块出现后，把支撑块交给
 *       自动拆除（DemolitionManager）。列表只在内存里（重启后会丢，最多留一块原石）。</li>
 *   <li><b>工作排状态回写</b>：work_rows 的 status 原来只写 PLANNED 就不会动了。
 *       现在按它 orderId 对应的 BuildOrder 状态每 2 秒同步一次：
 *       DONE → BUILT；其它终态（FAILED/CANCELLED）→ CANCELLED；否则 → BUILDING。</li>
 * </ol>
 */
public final class RowSupplyScaffolds {
    private static final class Entry {
        final int dim;
        final BlockPos3 scaffold;
        final BlockPos3 supply;

        Entry(int dim, BlockPos3 scaffold, BlockPos3 supply) {
            this.dim = dim;
            this.scaffold = scaffold;
            this.supply = supply;
        }
    }

    private static final List<Entry> ENTRIES = new ArrayList<>();
    /** rowId → 已经对过链接的「已分配槽位数」（续用新槽后要再对一次）。 */
    private static final java.util.Map<String, Integer> REWIRED_COUNTS = new java.util.HashMap<>();
    private static long lastStatusSyncMs;
    private static long lastCableSyncMs;
    /** 槽位失效对账的节流时间。 */
    private static long lastReclaimMs;

    private RowSupplyScaffolds() {}

    /** 登记一块「供能设备下面的临时支撑块」。 */
    public static synchronized void watch(String worldKey, int dim, BlockPos3 scaffold, BlockPos3 supply) {
        if (scaffold == null || supply == null) return;
        for (Entry e : ENTRIES) {
            if (e.dim == dim && e.scaffold.x == scaffold.x && e.scaffold.y == scaffold.y
                    && e.scaffold.z == scaffold.z) return;
        }
        ENTRIES.add(new Entry(dim, scaffold, supply));
    }

    /** 这个位置是不是我们垫的临时支撑块（还挂着等待撤除的）。 */
    public static synchronized boolean isWatched(int dim, int x, int y, int z) {
        for (Entry e : ENTRIES) {
            if (e.dim == dim && e.scaffold.x == x && e.scaffold.y == y && e.scaffold.z == z) return true;
        }
        return false;
    }

    public static synchronized void tick(Minecraft mc) {
        if (mc == null || mc.theWorld == null) return;
        int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        try {
            Iterator<Entry> it = ENTRIES.iterator();
            while (it.hasNext()) {
                Entry e = it.next();
                if (e.dim != dim) continue;
                try {
                    // 还没放下去（空气）→ 继续等。不要在这里移除记录：刚 watch 时支撑块还没落地，
                    // 一看到空气就删 = 记录没了，支撑块永远不会被撤（实测踩过这个坑）。
                    if (mc.theWorld.isAirBlock(e.scaffold.x, e.scaffold.y, e.scaffold.z)) continue;
                    Block above = mc.theWorld.getBlock(e.supply.x, e.supply.y, e.supply.z);
                    if (above == null || above.isAir(mc.theWorld, e.supply.x, e.supply.y, e.supply.z)
                            || above.isReplaceable(mc.theWorld, e.supply.x, e.supply.y, e.supply.z)) continue;
                    // 供能设备已放下 → 支撑块交自动拆除
                    if (!DemolitionManager.get().isAutoDemolishEnabled()) continue;
                    java.util.List<BlockPos3> one = new java.util.ArrayList<>();
                    one.add(e.scaffold);
                    DemolitionManager.get().addTargetsBatch(mc.theWorld, one, "建设：撤供能支撑块", false);
                    it.remove();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        syncRowStatuses(mc, dim);
        ensureCableLinks(mc, dim);
    }

    /**
     * 线缆连好之后要「对一下链接」：GT 的 gt6 风格电缆（GTProxy.gt6Cable）下，checkConnections 只会重试
     * 本来就连着的边 → 放置顺序造成的半连（实测 8x锡线缆只连了 8/16/40 这些残缺掩码）不会自己长好。
     *
     * <p>一行 BUILT 且线格的线缆都放齐了 → 就在服务端世界对该行每根线缆：
     * 六个方向都 connect()（能连的连上），再把没有邻居的边 disconnect()（不要朝天/朝地冒口），
     * 最后 markBlockForUpdate 同步给客户端。每行只做一次（REWIRED_ROWS）。</p>
     */
    private static synchronized void ensureCableLinks(Minecraft mc, int dim) {
        long now = System.currentTimeMillis();
        if (now - lastCableSyncMs < 2000L) return;
        lastCableSyncMs = now;
        try {
            RowRegistry reg = RowRegistry.forGame();
            if (reg == null) return;
            net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
            if (srv == null) return;
            net.minecraft.world.World sw = srv.worldServerForDimension(dim);
            if (sw == null) return;
            for (RowRegistry.RowRecord r : reg.list(BuildOrderStore.currentWorldKey(mc), dim)) {
                if (r == null || RowRegistry.STATUS_CANCELLED.equals(r.status)) continue;
                if (r.slots.isEmpty()) continue;
                // 只对「已经建成的槽」对链接，并且要等这一批 RESERVED 都建完。
                // （提前在「线刚放好、机器还没放」时对链接会把只连了供能设备的状态记成已对完 → 机器来了不再连。）
                int built = 0, reserved = 0;
                for (RowRegistry.Slot s : r.slots) {
                    if (RowRegistry.SLOT_BUILT.equals(s.state)) built++;
                    else if (RowRegistry.SLOT_RESERVED.equals(s.state)) reserved++;
                }
                if (reserved > 0 || built <= 0) continue;
                Integer done = REWIRED_COUNTS.get(r.id);
                if (done != null && done >= built) continue;
                boolean allCables = true;
                java.util.List<int[]> allocLines = new java.util.ArrayList<>();
                for (RowRegistry.Slot s : r.slots) {
                    if (RowRegistry.SLOT_BUILT.equals(s.state)) allocLines.add(s.line);
                }
                for (int[] c : allocLines) {
                    if (!(sw.getTileEntity(c[0], c[1], c[2])
                            instanceof gregtech.api.metatileentity.BaseMetaPipeEntity)) {
                        allCables = false;
                        break;
                    }
                }
                if (!allCables || allocLines.isEmpty()) continue; // 线缆还没放齐 → 2 秒后再看
                REWIRED_COUNTS.put(r.id, built);
                for (int[] c : allocLines) {
                    try {
                        net.minecraft.tileentity.TileEntity te = sw.getTileEntity(c[0], c[1], c[2]);
                        if (!(te instanceof gregtech.api.metatileentity.BaseMetaPipeEntity)) continue;
                        gregtech.api.metatileentity.BaseMetaPipeEntity bp =
                                (gregtech.api.metatileentity.BaseMetaPipeEntity) te;
                        if (!(bp.getMetaTileEntity() instanceof gregtech.api.metatileentity.MetaPipeEntity)) continue;
                        gregtech.api.metatileentity.MetaPipeEntity mp =
                                (gregtech.api.metatileentity.MetaPipeEntity) bp.getMetaTileEntity();
                        // 六个方向都 connect()（能连的连上），再把没有邻居的边 disconnect()（不要 GT6 的朝天/朝地开放口）。
                        for (net.minecraftforge.common.util.ForgeDirection dir
                                : net.minecraftforge.common.util.ForgeDirection.VALID_DIRECTIONS) {
                            if (mp.connect(dir) == 0) mp.disconnect(dir);
                        }
                        for (net.minecraftforge.common.util.ForgeDirection dir
                                : net.minecraftforge.common.util.ForgeDirection.VALID_DIRECTIONS) {
                            if (sw.getTileEntity(c[0] + dir.offsetX, c[1] + dir.offsetY, c[2] + dir.offsetZ) == null) {
                                mp.disconnect(dir);
                            }
                        }
                        sw.markBlockForUpdate(c[0], c[1], c[2]);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 槽位状态监测 / 失效槽位重置（2026-12-24 用户口径）：
     *
     * <p><b>台账以世界为准</b>：{@code BUILT} 槽的机器格在已加载区块里是空气（被拆）→ 槽失效；
     * 有管线的排，管线格空（机器在、管子没了）也算失效。失效 → 清空记录：{@code state=FREE}、
     * {@code order_id=NULL}、{@code device_id=NULL}（{@link RowRegistry#clearSlot}），写日志
     * {@code [RowReclaim]}，并把「管道状态」一起重置：</p>
     * <ul>
     *   <li>行级重连缓存 {@link #REWIRED_COUNTS} 清掉（否则重建后 done&gt;=built 会跳过重连）；</li>
     *   <li>该槽 machine / line 格上的旧投影（含 FAILED 的「建设管线/建设供能」）清掉，
     *       否则 {@code getProjection != null} 会挡住新投影；</li>
     *   <li>line 格若残留旧管线不动 —— 仍是这条线的资源，重建后重连逻辑会把连接重算。</li>
     * </ul>
     * <p>只对已加载区块判定（{@code blockExists}），未加载不误清。结果：该槽回到
     * 「未占用」 → 由分配策略按 行→槽 全序重新选中它（不跳过、不另开排）。</p>
     *
     * @param force true = 不等 2 秒节流（分配前立即对账用）
     */
    public static synchronized void reconcileInvalidSlots(Minecraft mc, boolean force) {
        if (mc == null || mc.theWorld == null) return;
        long now = System.currentTimeMillis();
        if (!force && now - lastReclaimMs < 2000L) return;
        lastReclaimMs = now;
        try {
            RowRegistry reg = RowRegistry.forGame();
            if (reg == null) return;
            String worldKey = BuildOrderStore.currentWorldKey(mc);
            int dim = mc.theWorld.provider.dimensionId;
            World w = mc.theWorld;
            boolean changedAny = false;
            for (RowRegistry.RowRecord r : reg.list(worldKey, dim)) {
                if (r == null || r.slots == null || r.slots.isEmpty()) continue;
                if (RowRegistry.STATUS_CANCELLED.equals(r.status)) continue;
                boolean hasLine = r.lines != null && !r.lines.isEmpty();
                boolean rowChanged = false;
                for (RowRegistry.Slot s : r.slots) {
                    if (s == null || !RowRegistry.SLOT_BUILT.equals(s.state)) continue;
                    if (s.machine == null || s.machine.length < 3) continue;
                    if (!w.blockExists(s.machine[0], s.machine[1], s.machine[2])) continue; // 未加载：不判
                    String why = "";
                    if (w.isAirBlock(s.machine[0], s.machine[1], s.machine[2])) {
                        why = "机器格已空";
                    } else if (hasLine && s.line != null && s.line.length >= 3
                            && !sameCell(s.line, s.machine)
                            && w.blockExists(s.line[0], s.line[1], s.line[2])
                            && w.isAirBlock(s.line[0], s.line[1], s.line[2])) {
                        why = "管线格已空";
                    }
                    if (why.isEmpty()) continue;
                    try {
                        reg.clearSlot(r.id, s.index);
                    } catch (Throwable ignored) {
                        continue;
                    }
                    rowChanged = true;
                    changedAny = true;
                    REWIRED_COUNTS.remove(r.id);
                    resetSlotProjections(mc, dim, s);
                    try {
                        com.rtsforeman.legacy.GtnhRtsMod.LOG.info(
                                "[RowReclaim] 排 {} 槽 #{} @({},{},{}) {} → 清空记录回 FREE（state=FREE, order/device 清空；重连缓存+旧投影已重置）",
                                r.id, s.index, s.machine[0], s.machine[1], s.machine[2], why);
                    } catch (Throwable ignored) {
                    }
                }
                if (rowChanged) {
                    try {
                        int built = 0, reserved = 0;
                        for (RowRegistry.Slot s : r.slots) {
                            if (RowRegistry.SLOT_BUILT.equals(s.state)) built++;
                            else if (RowRegistry.SLOT_RESERVED.equals(s.state)) reserved++;
                        }
                        String want;
                        if (built + reserved == 0) want = RowRegistry.STATUS_PLANNED;
                        else if (built + reserved == r.slots.size()) want = RowRegistry.STATUS_BUILT;
                        else want = RowRegistry.STATUS_BUILDING;
                        if (!want.equals(r.status)) reg.updateStatus(r.id, want);
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (changedAny) RowBuildFlow.invalidate();
        } catch (Throwable ignored) {
        }
    }

    private static boolean sameCell(int[] a, int[] b) {
        return a != null && b != null && a.length >= 3 && b.length >= 3
                && a[0] == b[0] && a[1] == b[1] && a[2] == b[2];
    }

    /** 清掉该槽 machine / line 格上的旧投影（含 FAILED）—— 重置「管道状态」的一部分。 */
    private static void resetSlotProjections(Minecraft mc, int dim, RowRegistry.Slot s) {
        try {
            ProjectionManager pm = ProjectionManager.get();
            if (pm == null) return;
            java.util.List<BlockPos3> cells = new java.util.ArrayList<>();
            if (s.machine != null && s.machine.length >= 3) {
                cells.add(new BlockPos3(s.machine[0], s.machine[1], s.machine[2]));
            }
            if (s.line != null && s.line.length >= 3 && !sameCell(s.line, s.machine)) {
                cells.add(new BlockPos3(s.line[0], s.line[1], s.line[2]));
            }
            if (!cells.isEmpty()) pm.removeProjectionsIn(cells, false);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 每 2 秒按槽回写 work_rows 的状态（排=共享资源，不再跟某一个工单的状态生死绑定）：
     * <ul>
     *   <li>槽的机器格已有方块 → 槽 RESERVED→BUILT；</li>
     *   <li>槽的工单已终结（失败/取消）→ 该槽 RESERVED→FREE（让下个工单能续用）；</li>
     *   <li>排状态：所有槽 BUILT → BUILT；有任何 BUILT/RESERVED → BUILDING；否则 PLANNED。</li>
     * </ul>
     */
    private static synchronized void syncRowStatuses(Minecraft mc, int dim) {
        long now = System.currentTimeMillis();
        if (now - lastStatusSyncMs < 2000L) return;
        lastStatusSyncMs = now;
        try {
            RowRegistry reg = RowRegistry.forGame();
            if (reg == null) return;
            String worldKey = BuildOrderStore.currentWorldKey(mc);
            BuildOrderManager mgr = BuildOrderManager.get();
            for (RowRegistry.RowRecord r : reg.list(worldKey, dim)) {
                if (r == null || r.slots.isEmpty()) continue;
                if (RowRegistry.STATUS_CANCELLED.equals(r.status)) continue;
                boolean changed = false;
                int built = 0, reserved = 0;
                for (RowRegistry.Slot s : r.slots) {
                    if (RowRegistry.SLOT_RESERVED.equals(s.state)) {
                        if (!mc.theWorld.isAirBlock(s.machine[0], s.machine[1], s.machine[2])) {
                            reg.setSlotState(r.id, s.index, RowRegistry.SLOT_BUILT);
                            changed = true;
                            built++;
                            continue;
                        }
                        BuildOrder o = s.orderId == null || s.orderId.isEmpty() ? null : mgr.findOrder(s.orderId);
                        boolean dead = o == null || o.getState().isTerminal();
                        if (dead) {
                            reg.setSlotState(r.id, s.index, RowRegistry.SLOT_FREE);
                            changed = true;
                            continue;
                        }
                        reserved++;
                    } else if (RowRegistry.SLOT_BUILT.equals(s.state)) {
                        built++;
                    }
                }
                String want;
                if (built + reserved == 0) want = RowRegistry.STATUS_PLANNED;
                else if (built + reserved == r.slots.size()) want = RowRegistry.STATUS_BUILT;
                else want = RowRegistry.STATUS_BUILDING;
                if (!want.equals(r.status)) reg.updateStatus(r.id, want);
                if (changed) RowBuildFlow.invalidate();
            }
        } catch (Throwable ignored) {
        }
    }
}
