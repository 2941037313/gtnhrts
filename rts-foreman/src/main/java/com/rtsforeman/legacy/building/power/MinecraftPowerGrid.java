package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.building.construction.AreaBox;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.world.World;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * S4 P1：从真实（客户端同步）世界构建只读的 {@link PowerGrid}。
 *
 * <p>边界 = {@link AreaBox} 向水平各扩 {@code horizontalMargin}、垂直 ±{@code verticalMargin}；
 * 再向外扩 1 格以纳入所有来源/用电端的「端口邻格」（框外的源/汇也会因此进入网格，匹配设计 5.3
 * 「若源在框外，把框扩到源 + 1」）。</p>
 *
 * <p>每格分类 → {@link PowerGrid} kind：<br>
 * {@code AIR → OPEN}（唯一可布线）；{@code DEVICE/OBSTACLE → BLOCKED}；
 * {@code OUR_CABLE/OTHER_CABLE → EXISTING_CABLE}（P1 不路由既有线缆）；{@code OTHER_PIPE → EXISTING_PIPE}
 * （既有 GT 流体管，S4 蒸汽不路由/不并网）；{@code UNLOADED → UNLOADED}。<br>
 * 传入的 {@code sources}/{@code sinks} 位置强制标为 {@code SOURCE}/{@code SINK}（即使世界同步异常）。
 * {@code friendlyMachines}（以及所有 sources/sinks）不与「外来机器邻接禁区」冲突：例如目标能源仓的正面邻格
 * 不会被 {@code HAZARD_FOREIGN_MACHINE} 误封；其它 GT 机器（{@code DEVICE}）、任何既有线缆的 6-邻 OPEN 格
 * 分别标 {@code HAZARD_FOREIGN_MACHINE}/{@code HAZARD_FOREIGN_CABLE}（硬禁区）。
 * 机器正面朝向的相邻 OPEN 格加软代价 {@code COST_FRONT}。</p>
 *
 * <p>只读、不加载区块、不改世界。</p>
 */
public final class MinecraftPowerGrid {
    public static final int DEFAULT_HORIZONTAL_MARGIN = 8;
    public static final int DEFAULT_VERTICAL_MARGIN = 4;

    private MinecraftPowerGrid() {}

    /** 以默认边距（横 8、竖 4）从真实世界建网格。 */
    public static PowerGrid build(World world, AreaBox box, Collection<BlockPos3> sources,
                                  Collection<BlockPos3> sinks) {
        return build(world, box, DEFAULT_HORIZONTAL_MARGIN, DEFAULT_VERTICAL_MARGIN, sources, sinks,
                Collections.<BlockPos3>emptyList());
    }

    public static PowerGrid build(World world, AreaBox box, int horizontalMargin, int verticalMargin,
                                  Collection<BlockPos3> sources, Collection<BlockPos3> sinks) {
        return build(world, box, horizontalMargin, verticalMargin, sources, sinks,
                Collections.<BlockPos3>emptyList());
    }

    /** 从真实世界建网格；{@code friendlyMachines} 是额外允许被线缆邻接的 GT 机器位置（如整座多方块）。 */
    public static PowerGrid build(World world, AreaBox box, int horizontalMargin, int verticalMargin,
                                  Collection<BlockPos3> sources, Collection<BlockPos3> sinks,
                                  Collection<BlockPos3> friendlyMachines) {
        if (world == null) throw new IllegalArgumentException("world must not be null");
        return build(new MinecraftPowerGridView(world), box, horizontalMargin, verticalMargin,
                sources, sinks, friendlyMachines);
    }

    /** 纯逻辑入口（无头测试用假 {@link PowerGridView} 即可）。 */
    public static PowerGrid build(PowerGridView view, AreaBox box, int horizontalMargin, int verticalMargin,
                                  Collection<BlockPos3> sources, Collection<BlockPos3> sinks,
                                  Collection<BlockPos3> friendlyMachines) {
        if (view == null) throw new IllegalArgumentException("view must not be null");
        if (box == null) throw new IllegalArgumentException("box must not be null");
        final int hm = Math.max(0, horizontalMargin);
        final int vm = Math.max(0, verticalMargin);
        Set<BlockPos3> src = copy(sources);
        Set<BlockPos3> snk = copy(sinks);
        Set<BlockPos3> allowed = copy(friendlyMachines);
        allowed.addAll(src);
        allowed.addAll(snk);

        long minX = (long) box.minX - hm, maxX = (long) box.maxX + hm;
        long minY = (long) box.minY - vm, maxY = (long) box.maxY + vm;
        long minZ = (long) box.minZ - hm, maxZ = (long) box.maxZ + hm;
        // 端口邻格：把每个端点（含框外的源/汇）四周 1 格纳入网格。
        for (BlockPos3 p : allowed) {
            minX = Math.min(minX, (long) p.x - 1L);
            maxX = Math.max(maxX, (long) p.x + 1L);
            minY = Math.min(minY, (long) p.y - 1L);
            maxY = Math.max(maxY, (long) p.y + 1L);
            minZ = Math.min(minZ, (long) p.z - 1L);
            maxZ = Math.max(maxZ, (long) p.z + 1L);
        }
        if (minX < Integer.MIN_VALUE || maxX > Integer.MAX_VALUE
                || minY < Integer.MIN_VALUE || maxY > Integer.MAX_VALUE
                || minZ < Integer.MIN_VALUE || maxZ > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("grid bounds overflow int");
        }
        int x0 = (int) minX, y0 = (int) minY, z0 = (int) minZ;
        int sx = (int) (maxX - minX + 1L), sy = (int) (maxY - minY + 1L), sz = (int) (maxZ - minZ + 1L);
        long volumeLong = (long) sx * (long) sy * (long) sz;
        if (volumeLong > Integer.MAX_VALUE - 8) throw new IllegalArgumentException("grid too large: " + volumeLong);
        int volume = (int) volumeLong;

        PowerGrid.Builder b = PowerGrid.builder(x0, y0, z0, sx, sy, sz).fill(PowerGrid.UNLOADED);
        PowerGridView.Cell[] cells = new PowerGridView.Cell[volume];
        byte[] fronts = new byte[volume];
        for (int idx = 0; idx < volume; idx++) fronts[idx] = -1;
        for (int y = y0; y <= (int) maxY; y++) {
            for (int z = z0; z <= (int) maxZ; z++) {
                for (int x = x0; x <= (int) maxX; x++) {
                    int idx = index(x - x0, y - y0, z - z0, sx, sy, sz);
                    PowerGridView.Cell cell = view.cellAt(x, y, z);
                    if (cell == null) cell = PowerGridView.Cell.UNLOADED;
                    cells[idx] = cell;
                    b.set(x, y, z, kindOf(cell));
                    if (cell == PowerGridView.Cell.DEVICE) {
                        int f = view.frontFacing(x, y, z);
                        if (f >= 0 && f < PowerDirs.COUNT) fronts[idx] = (byte) f;
                    }
                }
            }
        }
        // 端点覆盖：源/汇格本身不是可布线格，即使同步为空气/未知也不允许路径穿过。
        for (BlockPos3 p : src) b.set(p.x, p.y, p.z, PowerGrid.SOURCE);
        for (BlockPos3 p : snk) b.set(p.x, p.y, p.z, PowerGrid.SINK);

        // 邻接禁区/软代价：只看可布线的空气格。
        for (int idx = 0; idx < volume; idx++) {
            if (cells[idx] != PowerGridView.Cell.AIR) continue;
            int lx = idx % sx;
            int layer = idx / sx;
            int lz = layer % sz;
            int ly = layer / sz;
            int x = x0 + lx, y = y0 + ly, z = z0 + lz;
            if (src.contains(new BlockPos3(x, y, z)) || snk.contains(new BlockPos3(x, y, z))) continue;
            int hz = 0;
            for (int d = 0; d < PowerDirs.COUNT; d++) {
                int nx = x + PowerDirs.DX[d], ny = y + PowerDirs.DY[d], nz = z + PowerDirs.DZ[d];
                PowerGridView.Cell nc;
                int front;
                boolean inside = nx >= x0 && nx <= (int) maxX && ny >= y0 && ny <= (int) maxY
                        && nz >= z0 && nz <= (int) maxZ;
                if (inside) {
                    int ni = index(nx - x0, ny - y0, nz - z0, sx, sy, sz);
                    nc = cells[ni];
                    front = fronts[ni];
                } else {
                    nc = view.cellAt(nx, ny, nz);
                    front = nc == PowerGridView.Cell.DEVICE ? view.frontFacing(nx, ny, nz) : -1;
                }
                if (nc == null) continue;
                if (nc == PowerGridView.Cell.OTHER_CABLE || nc == PowerGridView.Cell.OUR_CABLE) {
                    hz |= PowerGrid.HAZARD_FOREIGN_CABLE;
                } else if (nc == PowerGridView.Cell.OTHER_PIPE) {
                    // S4 蒸汽：既有流体管会被相邻的新管自动并网 → 硬禁区（对供电同样保守地避开）。
                    hz |= PowerGrid.HAZARD_FOREIGN_PIPE;
                } else if (nc == PowerGridView.Cell.DEVICE) {
                    BlockPos3 np = new BlockPos3(nx, ny, nz);
                    if (!allowed.contains(np)) hz |= PowerGrid.HAZARD_FOREIGN_MACHINE;
                    // 邻格设备的正面指向当前格 → 加软代价（不要挡机器的交互/输出面）。
                    if (front == PowerDirs.OPPOSITE[d]) hz |= PowerGrid.COST_FRONT;
                }
            }
            if (hz != 0) b.hazard(x, y, z, hz);
        }
        return b.build();
    }

    private static int index(int lx, int ly, int lz, int sx, int sy, int sz) {
        return (ly * sz + lz) * sx + lx;
    }

    private static byte kindOf(PowerGridView.Cell cell) {
        switch (cell) {
            case AIR:
                return PowerGrid.OPEN;
            case OUR_CABLE:
            case OTHER_CABLE:
                return PowerGrid.EXISTING_CABLE;
            case OTHER_PIPE:
                return PowerGrid.EXISTING_PIPE;
            case DEVICE:
            case OBSTACLE:
                return PowerGrid.BLOCKED;
            case UNLOADED:
            default:
                return PowerGrid.UNLOADED;
        }
    }

    private static Set<BlockPos3> copy(Collection<BlockPos3> in) {
        Set<BlockPos3> out = new HashSet<>();
        if (in != null) for (BlockPos3 p : in) if (p != null) out.add(p);
        return out;
    }
}
