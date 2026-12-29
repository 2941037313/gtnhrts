package com.gtnhrts.building.projection;

import com.gtnhrts.building.topdown.platform.math.EnumFacing;
import com.gtnhrts.world.BlockPos3;

/**
 * 纯 Java（零 Minecraft / LWJGL 运行时依赖）的三维长方体框选
 * 与六面拖动、滚轮调高状态机，由所有 3D 区域工具共同复用
 * （包括 {@code DEMOLISH} 拆除、{@code BLUEPRINT} 蓝图采样、{@code CULLING} 剖切以及 {@code REGION} / 产线框选）。
 *
 * <p>生命周期：{@link State#IDLE} -&gt; {@link State#CORNER_A_SET}（点击第一个角点）
 * -&gt; {@link State#READY}（点击第二个角点；支持滚轮调节高度、按住 Shift 调节底面高度、按 Enter 确认）。</p>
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
     * 当 {@link #isReady()} 为 true 时调节长方体的垂直高度范围。
     * <ul>
     *   <li>默认（{@code adjustBottom == false}）：将 {@code maxY} 偏移 {@code deltaY}，
     *       并钳制在 {@code [minY, 255]} 内。</li>
     *   <li>按住 Shift（{@code adjustBottom == true}）：将 {@code minY} 偏移 {@code deltaY}，
     *       并钳制在 {@code [0, maxY]} 内。</li>
     * </ul>
     *
     * @return 若选区已就绪并成功消费本次高度滚轮事件，返回 {@code true}
     */
    public boolean adjustHeight(int deltaY, boolean adjustBottom) {
        if (this.state != State.READY) {
            return false;
        }
        if (deltaY == 0) {
            return true;
        }
        EnumFacing face = adjustBottom ? EnumFacing.DOWN : EnumFacing.UP;
        moveFaceTo(face, facePosition(face) + Math.max(-256, Math.min(256, deltaY)));
        return true;
    }

    /** Inclusive block count. Ignore empty or invalid intermediate edits. */
    public boolean setHeight(String text) {
        int height = parseHeight(text);
        if (!isReady() || height == 0) return false;
        moveFaceTo(EnumFacing.UP, minY + height - 1);
        return true;
    }

    public static int parseHeight(String text) {
        if (text == null || text.isEmpty()) return 0;
        int value = 0;
        for (int i = 0; i < text.length(); i++) {
            int digit = text.charAt(i) - '0';
            if (digit < 0 || digit > 9) return 0;
            value = Math.min(256, value * 10 + digit);
        }
        return value;
    }

    /** 面坐标按所选方块计，包含两端。拖动时固定对面，最少保留一格。 */
    public int facePosition(EnumFacing face) {
        return switch (face) {
            case WEST -> minX;
            case EAST -> maxX;
            case DOWN -> minY;
            case UP -> maxY;
            case NORTH -> minZ;
            case SOUTH -> maxZ;
        };
    }

    public void moveFaceTo(EnumFacing face, int position) {
        if (!isReady()) return;
        switch (face) {
            case WEST -> minX = Math.min(position, maxX);
            case EAST -> maxX = Math.max(position, minX);
            case DOWN -> minY = Math.min(clampY(position), maxY);
            case UP -> maxY = Math.max(clampY(position), minY);
            case NORTH -> minZ = Math.min(position, maxZ);
            case SOUTH -> maxZ = Math.max(position, minZ);
        }
    }

    public static final int ALT_WHEEL_STEP = 4;

    /**
     * 将原始 {@code Mouse.getEventDWheel()} 数值统一转换为带符号的滚轮刻度数，
     * 同时兼容旧版 Win32 LWJGL2（每格 {@code ±120}）与 GTNH 2.9.0 {@code lwjgl3ify}/GLFW/X11
     * （每格 {@code ±1}），绝不会把 {@code ±1} 衰减成 {@code 1/120 = 0.0083}！
     */
    public static double normalizeWheelScrollNotches(int rawWheel) {
        if (rawWheel == 0) {
            return 0.0D;
        }
        int abs = Math.abs(rawWheel);
        double notches;
        if (abs >= 120) {
            notches = abs / 120.0D;
        } else if (abs <= 15) {
            notches = (double) abs;
        } else {
            notches = Math.max(1.0D, abs / 120.0D);
        }
        return rawWheel > 0 ? notches : -notches;
    }

    /**
     * 根据鼠标滚轮滚动量计算带符号的垂直方块高度增量，保留连续多格滚动突发量，
     * 并在按住 {@code altDown} 时按 {@link #ALT_WHEEL_STEP}（每格滚轮 {@code ±4} 格方块）放大步长。
     */
    public static int computeWheelStep(double scrollY, boolean altDown) {
        if (!Double.isFinite(scrollY) || scrollY == 0.0D) {
            return 0;
        }
        int sign = scrollY > 0.0D ? 1 : -1;
        int notches = Math.max(1, (int) Math.round(Math.abs(scrollY)));
        int perNotch = altDown ? ALT_WHEEL_STEP : 1;
        return sign * notches * perNotch;
    }

    /**
     * 直接根据原始滚轮值 {@code scrollY} 调节选区高度，保留多格连续滚动增量，
     * 并支持 {@code Shift}（调节底面）+ {@code Alt}（每格 {@code ±4} 格方块）。
     */
    public boolean adjustHeightFromScroll(double scrollY, boolean adjustBottom, boolean altDown) {
        if (this.state != State.READY) {
            return false;
        }
        int step = computeWheelStep(scrollY, altDown);
        if (step == 0) {
            return false;
        }
        return adjustHeight(step, adjustBottom);
    }

    /** 若当前选区处于非空闲状态（{@code CORNER_A_SET} 或 {@code READY}），则取消并重置选区。 */
    public boolean cancelIfActive() {
        if (isIdle()) {
            return false;
        }
        reset();
        return true;
    }

    /** 右键点击（{@code button == 1}）取消并重置当前活动选区；若成功取消则返回 {@code true}。 */
    public boolean cancelOnRightClick(int button) {
        return button == 1 && cancelIfActive();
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
