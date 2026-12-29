package com.rtsforeman.legacy.building.projection;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import gregtech.api.interfaces.tileentity.ICoverable;
import java.util.Map;
import net.minecraftforge.common.util.ForgeDirection;

/**
 * 世界中的单个客户端虚影方块/机器投影。
 * 绝不在服务端凭空刷出方块；而是告知合规自动化系统
 * 需要自动合成（若缺失）并由导航系统走过去亲手放置的物品或机器。
 */
public final class GhostProjection {
    public enum Status {
        PENDING,
        CRAFTING,
        FETCHING,
        PLACING,
        DONE,
        FAILED
    }

    private static final ForgeDirection[] CLOCKWISE_HORIZONTALS = {
            ForgeDirection.NORTH,
            ForgeDirection.EAST,
            ForgeDirection.SOUTH,
            ForgeDirection.WEST
    };

    public final BlockPos3 pos;
    public final ItemKey itemKey;
    public final ItemStack prototype;
    private ForgeDirection desiredFacing;
    public final String groupLabel;
    public final int dimensionId;
    public final long createdAtMs;
    public BlueprintSetup setup;
    private boolean placedForSetup;
    private int occupiedSides;
    private int finishedSides;
    private boolean machineConfigured;

    /** 机器本体、安装覆盖板、设置过滤条件分开记进度。重试时以世界中已经装好的板为准。 */
    void reconcileSetup(boolean placed, TileEntity te) {
        placedForSetup = placed;
        if (setup == null) return;
        occupiedSides = 0;
        if (!placed) {
            finishedSides = 0;
            machineConfigured = false;
            return;
        }
        for (BlueprintCover c : setup.covers) {
            if (te instanceof ICoverable && ((ICoverable) te).getCoverAtSide(c.side).isValid()) {
                occupiedSides |= c.side.flag;
                if ((finishedSides & c.side.flag) != 0 && !c.matches(((ICoverable) te).getCoverItemAtSide(c.side))) {
                    finishedSides &= ~c.side.flag;
                }
            }
        }
        finishedSides &= occupiedSides;
    }

    public boolean needsBaseConfig() {
        return !machineConfigured && setup != null && (setup.outputFacing != null || !setup.sides.isEmpty());
    }

    public BlueprintCover nextCover() {
        if (setup != null) {
            for (BlueprintCover c : setup.covers) if ((finishedSides & c.side.flag) == 0) return c;
        }
        return null;
    }

    public void confirmConfiguration(BlueprintCover cover) {
        if (cover == null) machineConfigured = true;
        else {
            occupiedSides |= cover.side.flag;
            finishedSides |= cover.side.flag;
        }
    }

    public boolean setupComplete() { return !needsBaseConfig() && nextCover() == null; }

    public ItemKey nextMaterial() {
        if (!placedForSetup) return itemKey;
        if (needsBaseConfig()) return null;
        BlueprintCover c = nextCover();
        return c != null && (occupiedSides & c.side.flag) == 0 ? c.key : null;
    }

    public int requiredCount(ItemKey key) {
        int count = needsMaterial() && itemKey.matches(key) ? 1 : 0;
        if (setup != null && status != Status.DONE) {
            for (BlueprintCover c : setup.covers) {
                if ((occupiedSides & c.side.flag) == 0 && c.key.matches(key)) count++;
            }
        }
        return count;
    }

    public void addMaterials(Map<ItemKey, Integer> counts) {
        if (needsMaterial()) counts.merge(itemKey, 1, Integer::sum);
        if (setup != null && status != Status.DONE) {
            for (BlueprintCover c : setup.covers) {
                if ((occupiedSides & c.side.flag) == 0) counts.merge(c.key, 1, Integer::sum);
            }
        }
    }

    public boolean needsMaterial() {
        return !placedForSetup && status != Status.DONE;
    }

    private Status status = Status.PENDING;
    private String statusDetail = "";
    private int failCount;
    private long retryAfterMs;

    public GhostProjection(BlockPos3 pos, ItemKey itemKey, ItemStack prototype,
                           ForgeDirection desiredFacing, String groupLabel) {
        this(pos, itemKey, prototype, desiredFacing, groupLabel, 0);
    }

    public GhostProjection(BlockPos3 pos, ItemKey itemKey, String groupLabel, int dimensionId) {
        this(pos, itemKey, null, null, groupLabel, dimensionId);
    }

    public GhostProjection(BlockPos3 pos, ItemKey itemKey, ItemStack prototype,
                           ForgeDirection desiredFacing, String groupLabel, int dimensionId) {
        this.pos = pos;
        this.itemKey = itemKey;
        this.prototype = prototype != null ? copySingle(prototype) : null;
        this.desiredFacing = desiredFacing != null ? desiredFacing : ForgeDirection.UNKNOWN;
        this.groupLabel = groupLabel != null ? groupLabel : "";
        this.dimensionId = dimensionId;
        this.createdAtMs = System.currentTimeMillis();
    }

    public GhostProjection withDimension(int targetDimensionId) {
        if (this.dimensionId == targetDimensionId) {
            return this;
        }
        GhostProjection copy = new GhostProjection(
                this.pos, this.itemKey, this.prototype, this.desiredFacing, this.groupLabel, targetDimensionId);
        copy.setup = setup;
        copy.status = this.status;
        copy.statusDetail = this.statusDetail;
        copy.failCount = this.failCount;
        copy.retryAfterMs = this.retryAfterMs;
        return copy;
    }

    private static ItemStack copySingle(ItemStack stack) {
        ItemStack copy = stack.copy();
        copy.stackSize = 1;
        return copy;
    }

    public ForgeDirection getDesiredFacing() {
        return desiredFacing != null ? desiredFacing : ForgeDirection.UNKNOWN;
    }

    public void setDesiredFacing(ForgeDirection facing) {
        this.desiredFacing = facing != null ? facing : ForgeDirection.UNKNOWN;
    }

    /**
     * 将当前投影期望的水平朝向旋转 {@code quarterTurns} 个 90 度
     * （+1 = 顺时针 90 度，-1 = 逆时针 90 度），并返回新朝向。
     */
    public ForgeDirection rotateFacing(int quarterTurns) {
        this.desiredFacing = rotateClockwise(this.desiredFacing, quarterTurns);
        return this.desiredFacing;
    }

    public Status getStatus() {
        return status;
    }

    public void setStatus(Status status, String detail) {
        this.status = status != null ? status : Status.PENDING;
        this.statusDetail = detail != null ? detail : "";
    }

    public String getStatusDetail() {
        return statusDetail;
    }

    public int getFailCount() {
        return failCount;
    }

    public long getRetryAfterMs() {
        return retryAfterMs;
    }

    public void recordFailure(String reason, long retryDelayMs) {
        this.failCount++;
        this.status = Status.FAILED;
        this.statusDetail = reason != null ? reason : "";
        this.retryAfterMs = retryDelayMs > 0L ? System.currentTimeMillis() + retryDelayMs : Long.MAX_VALUE;
    }

    public void resetForRetry() {
        this.failCount = 0;
        this.retryAfterMs = 0L;
        this.status = Status.PENDING;
        this.statusDetail = "";
    }

    public boolean isAutoRetryDue(long nowMs, int maxAutoRetries) {
        return status == Status.FAILED && failCount < maxAutoRetries && nowMs >= retryAfterMs;
    }

    /**
     * 将 RTS 建造视角下相对于镜头偏航角的 90 度旋转步数（0..3）
     * 转换为机器正面应当朝向的水平方向。
     */
    public static ForgeDirection facingFromRotateSteps(int rotateSteps, float cameraYawDeg) {
        // MC 偏航角：0=南(SOUTH)，90=西(WEST)，180=北(NORTH)，270=东(EAST)；机器正面朝向镜头则取反方向：
        // 0 -> 北(NORTH)，1 -> 东(EAST)，2 -> 南(SOUTH)，3 -> 西(WEST)
        int baseIdx = Math.floorMod(Math.round(cameraYawDeg / 90.0F), 4);
        int idx = Math.floorMod(baseIdx + rotateSteps, 4);
        return CLOCKWISE_HORIZONTALS[idx];
    }

    /**
     * 返回放置朝向敏感方块（例如正面默认朝向放置玩家的格雷科技机器）时，
     * 能使其正面朝向 {@code desiredFacing} 所需的 Minecraft 玩家偏航角（度）。
     */
    public static float playerYawForMachineFacing(ForgeDirection desiredFacing) {
        if (desiredFacing == null) return 0.0F;
        switch (desiredFacing) {
            case NORTH: return 0.0F;    // 玩家朝南看 (+Z) -> 机器正面朝北 (-Z)
            case EAST:  return 90.0F;   // 玩家朝西看 (-X) -> 机器正面朝东 (+X)
            case SOUTH: return 180.0F;  // 玩家朝北看 (-Z) -> 机器正面朝南 (+Z)
            case WEST:  return -90.0F;  // 玩家朝东看 (+X) -> 机器正面朝西 (-X)
            default:    return 0.0F;
        }
    }

    public static ForgeDirection rotateClockwise(ForgeDirection dir, int quarterTurns) {
        int base = 0; // 若当前朝向为 UNKNOWN 或垂直方向，默认回退到 NORTH，确保旋转后始终得到合法的水平朝向
        if (dir != null && dir.offsetY == 0 && dir != ForgeDirection.UNKNOWN) {
            for (int i = 0; i < CLOCKWISE_HORIZONTALS.length; i++) {
                if (CLOCKWISE_HORIZONTALS[i] == dir) {
                    base = i;
                    break;
                }
            }
        }
        return CLOCKWISE_HORIZONTALS[Math.floorMod(base + quarterTurns, 4)];
    }

    @Override
    public String toString() {
        return "GhostProjection{" + itemKey.displayName + " @" + pos + " facing=" + desiredFacing + " " + status + "}";
    }
}
