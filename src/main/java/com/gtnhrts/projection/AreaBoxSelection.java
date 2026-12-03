package com.gtnhrts.projection;

import com.gtnhrts.baritone.api.BlockPos3;

/**
 * Pure Java (zero Minecraft / LWJGL runtime dependencies) 3D cuboid selection
 * and mouse-wheel height-adjustment state machine shared across all 3D area tools
 * ({@code DEMOLISH}, {@code BLUEPRINT} capture, {@code CULLING}, and {@code REGION} / Production Line drawing).
 *
 * <p>Lifecycle: {@link State#IDLE} -&gt; {@link State#CORNER_A_SET} (first corner clicked)
 * -&gt; {@link State#READY} (second corner clicked; supports scroll-wheel height adjustment
 * with optional Shift for bottom layer and Enter to confirm).</p>
 */
public final class AreaBoxSelection {
    public static final int MIN_WORLD_Y = 0;
    public static final int MAX_WORLD_Y = 255;

    public enum State {
        IDLE,
        CORNER_A_SET,
        READY
    }

    private State state = State.IDLE;
    private BlockPos3 cornerA;
    private BlockPos3 cornerB;
    private int minX;
    private int minY;
    private int minZ;
    private int maxX;
    private int maxY;
    private int maxZ;

    public State getState() {
        return state;
    }

    public void reset() {
        this.state = State.IDLE;
        this.cornerA = null;
        this.cornerB = null;
        this.minX = 0;
        this.minY = 0;
        this.minZ = 0;
        this.maxX = 0;
        this.maxY = 0;
        this.maxZ = 0;
    }

    public void setCornerA(int x, int y, int z) {
        int cy = clampY(y);
        this.cornerA = new BlockPos3(x, cy, z);
        this.cornerB = null;
        this.minX = x;
        this.maxX = x;
        this.minY = cy;
        this.maxY = cy;
        this.minZ = z;
        this.maxZ = z;
        this.state = State.CORNER_A_SET;
    }

    public void setCornerB(int x, int y, int z) {
        int cy = clampY(y);
        if (this.cornerA == null || this.state == State.IDLE) {
            setCornerA(x, cy, z);
            return;
        }
        this.cornerB = new BlockPos3(x, cy, z);
        this.minX = Math.min(this.cornerA.x, x);
        this.maxX = Math.max(this.cornerA.x, x);
        this.minY = Math.min(this.cornerA.y, cy);
        this.maxY = Math.max(this.cornerA.y, cy);
        this.minZ = Math.min(this.cornerA.z, z);
        this.maxZ = Math.max(this.cornerA.z, z);
        this.state = State.READY;
    }

    /**
     * Adjusts the cuboid's vertical span when {@link #isReady()} is true.
     * <ul>
     *   <li>Default ({@code adjustBottom == false}): moves {@code maxY} by {@code deltaY},
     *       clamped to {@code [minY, 255]}.</li>
     *   <li>Shift held ({@code adjustBottom == true}): moves {@code minY} by {@code deltaY},
     *       clamped to {@code [0, maxY]}.</li>
     * </ul>
     *
     * @return {@code true} if the selection is ready and consumed the height scroll event
     */
    public boolean adjustHeight(int deltaY, boolean adjustBottom) {
        if (this.state != State.READY) {
            return false;
        }
        if (deltaY == 0) {
            return true;
        }
        if (adjustBottom) {
            int nextMin = clampY(this.minY + deltaY);
            if (nextMin > this.maxY) {
                nextMin = this.maxY;
            }
            this.minY = nextMin;
        } else {
            int nextMax = clampY(this.maxY + deltaY);
            if (nextMax < this.minY) {
                nextMax = this.minY;
            }
            this.maxY = nextMax;
        }
        return true;
    }

    public boolean isIdle() {
        return this.state == State.IDLE;
    }

    public boolean hasCornerA() {
        return this.state != State.IDLE && this.cornerA != null;
    }

    public boolean isReady() {
        return this.state == State.READY;
    }

    public int getMinX() { return this.minX; }
    public int getMinY() { return this.minY; }
    public int getMinZ() { return this.minZ; }
    public int getMaxX() { return this.maxX; }
    public int getMaxY() { return this.maxY; }
    public int getMaxZ() { return this.maxZ; }

    public int getWidth() {
        return isIdle() ? 0 : (this.maxX - this.minX + 1);
    }

    public int getHeight() {
        return isIdle() ? 0 : (this.maxY - this.minY + 1);
    }

    public int getDepth() {
        return isIdle() ? 0 : (this.maxZ - this.minZ + 1);
    }

    public long getVolume() {
        if (isIdle()) return 0L;
        return (long) getWidth() * (long) getHeight() * (long) getDepth();
    }

    public BlockPos3 getCornerA() {
        return this.cornerA;
    }

    public BlockPos3 getCornerB() {
        return this.cornerB;
    }

    public BlockPos3 getMinPos() {
        return isIdle() ? null : new BlockPos3(this.minX, this.minY, this.minZ);
    }

    public BlockPos3 getMaxPos() {
        return isIdle() ? null : new BlockPos3(this.maxX, this.maxY, this.maxZ);
    }

    private static int clampY(int y) {
        if (y < MIN_WORLD_Y) return MIN_WORLD_Y;
        if (y > MAX_WORLD_Y) return MAX_WORLD_Y;
        return y;
    }
}
