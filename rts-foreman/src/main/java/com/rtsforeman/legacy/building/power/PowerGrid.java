package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

/**
 * 供电规划用的有界 3D 网格快照（纯数据，不可变在 build() 之后）。
 *
 * <p>每个格有一个 {@code kind}（OPEN/BLOCKED/SINK/SOURCE/EXISTING_CABLE/RESERVED/UNLOADED）和一个
 * 邻接风险位图（由 Probe 预计算：相邻不可控 GT 方块/别的网络线缆 = 硬禁区；机器正面/走道 = 软代价）。
 * 只有 {@code OPEN} 的格子可以被布线；源码/汇格本身不是线缆格，线缆格是它们 6-邻格中的 OPEN 格。</p>
 */
public final class PowerGrid {
    public static final byte OPEN = 0;
    public static final byte BLOCKED = 1;
    public static final byte SINK = 2;
    public static final byte SOURCE = 3;
    public static final byte EXISTING_CABLE = 4;
    public static final byte RESERVED = 5;
    /** 未加载 / 未知：不可走，搜索碰到时短缺是 UNLOADED 而不是 NO_ROUTE。 */
    public static final byte UNLOADED = 6;
    /** S4 蒸汽：既有 GT 流体管道（不可走；邻格是 {@link #HAZARD_FOREIGN_PIPE} 硬禁区）。 */
    public static final byte EXISTING_PIPE = 7;

    /** 6-邻接不可控 GT 机器/受电方块：硬禁区（可能被自动连线/炸机）。 */
    public static final int HAZARD_FOREIGN_MACHINE = 1;
    /** 6-邻接别的网络/别的树的已有线缆：硬禁区（会自动并网）。 */
    public static final int HAZARD_FOREIGN_CABLE = 2;
    /** 6-邻接普通机器正面：软代价（避免挡交互面）。 */
    public static final int COST_FRONT = 4;
    /** 6-邻接走道/通道：软代价（可配置）。 */
    public static final int COST_WALKWAY = 8;
    /** S4 蒸汽：6-邻接既有 GT 流体管道（会被自动并网/串汽）→ 硬禁区。 */
    public static final int HAZARD_FOREIGN_PIPE = 16;
    public static final int HARD_HAZARDS = HAZARD_FOREIGN_MACHINE | HAZARD_FOREIGN_CABLE | HAZARD_FOREIGN_PIPE;

    public final int minX, minY, minZ;
    public final int sizeX, sizeY, sizeZ;
    private final byte[] kinds;
    private final byte[] hazards;

    private PowerGrid(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ, byte[] kinds, byte[] hazards) {
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.kinds = kinds;
        this.hazards = hazards;
    }

    /** 以最小角 + 尺寸建一个全 OPEN 的网格。 */
    public static Builder builder(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ) {
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) throw new IllegalArgumentException("grid size must be positive");
        long volume = (long) sizeX * sizeY * sizeZ;
        if (volume > Integer.MAX_VALUE - 8) throw new IllegalArgumentException("grid too large: " + volume);
        return new Builder(minX, minY, minZ, sizeX, sizeY, sizeZ);
    }

    /** 以最小角/最大角（inclusive）建网格。 */
    public static Builder box(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return builder(minX, minY, minZ, maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1);
    }

    public int volume() {
        return kinds.length;
    }

    public boolean inBounds(int x, int y, int z) {
        return x >= minX && x < minX + sizeX && y >= minY && y < minY + sizeY && z >= minZ && z < minZ + sizeZ;
    }

    public boolean inBounds(BlockPos3 pos) {
        return pos != null && inBounds(pos.x, pos.y, pos.z);
    }

    /** 坐标 → 线性下标；越界返回 -1。 */
    public int index(int x, int y, int z) {
        if (!inBounds(x, y, z)) return -1;
        return ((y - minY) * sizeZ + (z - minZ)) * sizeX + (x - minX);
    }

    public int index(BlockPos3 pos) {
        return pos == null ? -1 : index(pos.x, pos.y, pos.z);
    }

    public int xAt(int idx) {
        return minX + (idx % sizeX);
    }

    public int zAt(int idx) {
        int layer = idx / sizeX;
        return minZ + (layer % sizeZ);
    }

    public int yAt(int idx) {
        int layer = idx / sizeX;
        return minY + (layer / sizeZ);
    }

    public BlockPos3 posAt(int idx) {
        return new BlockPos3(xAt(idx), yAt(idx), zAt(idx));
    }

    public byte kindAt(int idx) {
        return idx < 0 || idx >= kinds.length ? UNLOADED : kinds[idx];
    }

    /** 越界按 UNLOADED（未知）处理，不猜。 */
    public byte kindAt(int x, int y, int z) {
        int i = index(x, y, z);
        return i < 0 ? UNLOADED : kinds[i];
    }

    public byte kindAt(BlockPos3 pos) {
        return pos == null ? UNLOADED : kindAt(pos.x, pos.y, pos.z);
    }

    public int hazardAt(int idx) {
        return idx < 0 || idx >= hazards.length ? 0 : (hazards[idx] & 0xFF);
    }

    public int hazardAt(BlockPos3 pos) {
        int i = index(pos);
        return i < 0 ? 0 : hazardAt(i);
    }

    public boolean isOpen(int idx) {
        return idx >= 0 && idx < kinds.length && kinds[idx] == OPEN;
    }

    /** 6-邻格下标；越界返回 -1。 */
    public int neighbor(int idx, int dir) {
        int x = xAt(idx) + PowerDirs.DX[dir];
        int y = yAt(idx) + PowerDirs.DY[dir];
        int z = zAt(idx) + PowerDirs.DZ[dir];
        return index(x, y, z);
    }

    public static final class Builder {
        private final int minX, minY, minZ, sizeX, sizeY, sizeZ;
        private final byte[] kinds;
        private final byte[] hazards;

        private Builder(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ) {
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.sizeX = sizeX;
            this.sizeY = sizeY;
            this.sizeZ = sizeZ;
            this.kinds = new byte[sizeX * sizeY * sizeZ];
            this.hazards = new byte[sizeX * sizeY * sizeZ];
        }

        private int idx(int x, int y, int z) {
            if (x < minX || x >= minX + sizeX || y < minY || y >= minY + sizeY || z < minZ || z >= minZ + sizeZ) {
                throw new IllegalArgumentException("cell out of grid: (" + x + "," + y + "," + z + ")");
            }
            return ((y - minY) * sizeZ + (z - minZ)) * sizeX + (x - minX);
        }

        public Builder fill(byte kind) {
            java.util.Arrays.fill(kinds, kind);
            return this;
        }

        public Builder set(int x, int y, int z, byte kind) {
            kinds[idx(x, y, z)] = kind;
            return this;
        }

        public Builder set(BlockPos3 pos, byte kind) {
            return set(pos.x, pos.y, pos.z, kind);
        }

        public Builder open(int x, int y, int z) {
            return set(x, y, z, OPEN);
        }

        public Builder block(int x, int y, int z) {
            return set(x, y, z, BLOCKED);
        }

        /** 或上邻接风险位（硬禁区 / 软代价）。 */
        public Builder hazard(int x, int y, int z, int flags) {
            hazards[idx(x, y, z)] |= (byte) (flags & 0xFF);
            return this;
        }

        public Builder hazard(BlockPos3 pos, int flags) {
            return hazard(pos.x, pos.y, pos.z, flags);
        }

        /** 把所有格都标记为某一类（例如先 fill(UNLOADED) 再逐块 open）。 */
        public PowerGrid build() {
            return new PowerGrid(minX, minY, minZ, sizeX, sizeY, sizeZ, kinds.clone(), hazards.clone());
        }
    }
}
