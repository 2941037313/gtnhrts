package com.rtsforeman.legacy.building.topdown.client.screen.interaction;

import com.rtsforeman.legacy.building.topdown.platform.math.RayTraceResult;
import com.rtsforeman.legacy.building.topdown.platform.math.Vec3d;

import java.util.Objects;

/**
 * 当前仍在使用的 RTS 屏幕交互流程共享数据记录。
 *
 * <p>旧版环形交互轮盘虽已退役，但屏幕仍需紧凑的目标记录来承载常规方块/实体交互，
 * 以及用于撤销的放置重放类型定义。
 */
public final class InteractionTypes {

    private InteractionTypes() {}

    /**
     * 从当前 RTS 光标射线拾取到的目标。
     *
     * @param entityId    目标实体 ID；目标为方块时为 -1
     * @param hitLocation 精确命中坐标
     * @param blockHit    方块命中结果；实体目标时为 {@code null}
     * @param rayOrigin   射线投射起点
     * @param rayDir      射线投射方向
     */
    public static final class InteractionTarget {
        private final int entityId;
        private final Vec3d hitLocation;
        private final RayTraceResult blockHit;
        private final Vec3d rayOrigin;
        private final Vec3d rayDir;

        public InteractionTarget(int entityId, Vec3d hitLocation, RayTraceResult blockHit,
                Vec3d rayOrigin, Vec3d rayDir) {
            this.entityId = entityId;
            this.hitLocation = hitLocation;
            this.blockHit = blockHit;
            this.rayOrigin = rayOrigin;
            this.rayDir = rayDir;
        }

        public int entityId() { return entityId; }
        public Vec3d hitLocation() { return hitLocation; }
        public RayTraceResult blockHit() { return blockHit; }
        public Vec3d rayOrigin() { return rayOrigin; }
        public Vec3d rayDir() { return rayDir; }

        public boolean isEntityTarget() {
            return this.entityId >= 0;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof InteractionTarget)) return false;
            InteractionTarget that = (InteractionTarget) other;
            return entityId == that.entityId
                    && Objects.equals(hitLocation, that.hitLocation)
                    && Objects.equals(blockHit, that.blockHit)
                    && Objects.equals(rayOrigin, that.rayOrigin)
                    && Objects.equals(rayDir, that.rayDir);
        }

        @Override
        public int hashCode() {
            return Objects.hash(entityId, hitLocation, blockHit, rayOrigin, rayDir);
        }

        @Override
        public String toString() {
            return "InteractionTarget[entityId=" + entityId + ", hitLocation=" + hitLocation
                    + ", blockHit=" + blockHit + ", rayOrigin=" + rayOrigin + ", rayDir=" + rayDir + "]";
        }
    }

    /** 用于重放或撤销形状放置批次的来源类型。 */
    public enum PlacementReplayKind {
        PIN_ITEM,
        TOOL_SLOT
    }
}
