package com.gtnhrts.projection;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.recipe.ItemKey;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.util.ForgeDirection;

/**
 * A single client-side ghost block / machine projection in the world.
 * Never conjures blocks server-side; instead tells the legit automation system
 * what item/machine needs to be crafted (if missing) and physically placed via Baritone.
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
     * Rotates this projection's desired horizontal facing by {@code quarterTurns}
     * (+1 = 90 deg clockwise, -1 = 90 deg counter-clockwise) and returns the new facing.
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
     * Converts RTS Builder's quarter-turn rotation steps (0..3) relative to camera yaw
     * into the horizontal facing direction the machine's front should face.
     */
    public static ForgeDirection facingFromRotateSteps(int rotateSteps, float cameraYawDeg) {
        // MC yaw: 0=SOUTH, 90=WEST, 180=NORTH, 270=EAST; front toward camera is opposite:
        // 0 -> NORTH, 1 -> EAST, 2 -> SOUTH, 3 -> WEST
        int baseIdx = Math.floorMod(Math.round(cameraYawDeg / 90.0F), 4);
        int idx = Math.floorMod(baseIdx + rotateSteps, 4);
        return CLOCKWISE_HORIZONTALS[idx];
    }

    /**
     * Returns the Minecraft player yaw (degrees) that makes a newly placed directional block
     * (e.g. a GregTech machine whose front faces the placing player) face {@code desiredFacing}.
     */
    public static float playerYawForMachineFacing(ForgeDirection desiredFacing) {
        if (desiredFacing == null) return 0.0F;
        switch (desiredFacing) {
            case NORTH: return 0.0F;    // player looks SOUTH (+Z) -> front faces NORTH (-Z)
            case EAST:  return 90.0F;   // player looks WEST (-X)  -> front faces EAST (+X)
            case SOUTH: return 180.0F;  // player looks NORTH (-Z) -> front faces SOUTH (+Z)
            case WEST:  return -90.0F;  // player looks EAST (+X)  -> front faces WEST (-X)
            default:    return 0.0F;
        }
    }

    public static ForgeDirection rotateClockwise(ForgeDirection dir, int quarterTurns) {
        int base = 0; // Default to NORTH if UNKNOWN or vertical so rotating always yields a valid horizontal facing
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
