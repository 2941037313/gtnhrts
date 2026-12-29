package com.rtsforeman.legacy.navigation.api;

public final class Rotation {
    public final float yaw;
    public final float pitch;

    public Rotation(float yaw, float pitch) {
        this.yaw = normalizeYaw(yaw);
        this.pitch = clampPitch(pitch);
    }

    public static float normalizeYaw(float yaw) {
        float y = yaw % 360.0F;
        if (y >= 180.0F) y -= 360.0F;
        if (y < -180.0F) y += 360.0F;
        return y;
    }

    public static float clampPitch(float pitch) {
        if (pitch > 90.0F) return 90.0F;
        if (pitch < -90.0F) return -90.0F;
        return pitch;
    }

    public static Rotation lookAt(double fromX, double fromY, double fromZ, double toX, double toY, double toZ) {
        double dx = toX - fromX;
        double dy = toY - fromY;
        double dz = toZ - fromZ;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.max(horiz, 1e-6)));
        return new Rotation(yaw, pitch);
    }

    public boolean isCloseTo(Rotation other, float maxDegrees) {
        float dyaw = Math.abs(normalizeYaw(this.yaw - other.yaw));
        float dpitch = Math.abs(this.pitch - other.pitch);
        return dyaw <= maxDegrees && dpitch <= maxDegrees;
    }

    @Override
    public String toString() {
        return String.format("Rot(yaw=%.1f, pitch=%.1f)", yaw, pitch);
    }
}
