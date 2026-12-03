package com.gtnhrts.baritone.control;

/**
 * Bridge invoked from UniMixins hooks without loading client-only classes during early mixin setup.
 */
public final class BaritoneHookBridge {
    private static volatile boolean active;
    private static volatile boolean breakingBlock;
    private static volatile Boolean forcedSprint;
    private static volatile Boolean forcedJump;
    private static volatile Boolean forcedSneak;
    private static volatile Boolean forcedForward;
    private static volatile Boolean forcedBack;
    private static volatile Boolean forcedLeft;
    private static volatile Boolean forcedRight;
    private static volatile Object keyBindJump;
    private static volatile Object keyBindSneak;
    private static volatile Object keyBindForward;
    private static volatile Object keyBindBack;
    private static volatile Object keyBindLeft;
    private static volatile Object keyBindRight;
    private static volatile Object keyBindSprint;
    private static volatile Object keyBindBoost;
    private static volatile Boolean forcedBoost;
    private static volatile Float overrideMoveYaw;
    private static volatile Runnable prePlayerUpdate;
    private static volatile Runnable postPlayerUpdate;

    private BaritoneHookBridge() {}

    public static boolean isActive() {
        return active;
    }

    public static void setActive(boolean value) {
        active = value;
        if (!value) {
            breakingBlock = false;
            clearForcedKeys();
            overrideMoveYaw = null;
        }
    }

    public static void registerMovementKeyBindings(Object jump, Object sneak,
                                                   Object forward, Object back,
                                                   Object left, Object right,
                                                   Object sprint) {
        keyBindJump = jump;
        keyBindSneak = sneak;
        keyBindForward = forward;
        keyBindBack = back;
        keyBindLeft = left;
        keyBindRight = right;
        keyBindSprint = sprint;
    }

    public static void registerBoostKeyBinding(Object boostKey) {
        keyBindBoost = boostKey;
    }

    public static void setForcedMovementKeys(boolean jump, boolean sneak,
                                             boolean forward, boolean back,
                                             boolean left, boolean right,
                                             boolean sprint, boolean boost) {
        forcedJump = jump;
        forcedSneak = sneak;
        forcedForward = forward;
        forcedBack = back;
        forcedLeft = left;
        forcedRight = right;
        forcedSprint = sprint;
        forcedBoost = boost;
    }

    public static void clearForcedKeys() {
        forcedSprint = null;
        forcedBoost = null;
        forcedJump = null;
        forcedSneak = null;
        forcedForward = null;
        forcedBack = null;
        forcedLeft = null;
        forcedRight = null;
    }

    /**
     * O(1) pointer match against Minecraft's movement {@code KeyBinding}s (plus IC2/GraviSuite {@code boostKey})
     * without importing client classes here. Returns {@code null} for all other key bindings.
     */
    public static Boolean getForcedKeyBinding(Object keyBinding) {
        if (!active || keyBinding == null) {
            return null;
        }
        if (keyBinding == keyBindJump) return forcedJump;
        if (keyBinding == keyBindSneak) return forcedSneak;
        if (keyBinding == keyBindForward) return forcedForward;
        if (keyBinding == keyBindBack) return forcedBack;
        if (keyBinding == keyBindLeft) return forcedLeft;
        if (keyBinding == keyBindRight) return forcedRight;
        if (keyBinding == keyBindSprint) return forcedSprint;
        if (keyBinding == keyBindBoost) return forcedBoost;
        return null;
    }

    public static boolean isBreakingBlock() {
        return breakingBlock;
    }

    public static void setBreakingBlock(boolean value) {
        breakingBlock = value;
    }

    public static Boolean getForcedSprint() {
        return forcedSprint;
    }

    public static void setForcedSprint(Boolean value) {
        forcedSprint = value;
    }

    public static Float getOverrideMoveYaw() {
        return overrideMoveYaw;
    }

    public static void setOverrideMoveYaw(Float yaw) {
        overrideMoveYaw = yaw;
    }

    public static void setPlayerUpdateCallbacks(Runnable pre, Runnable post) {
        prePlayerUpdate = pre;
        postPlayerUpdate = post;
    }

    public static void onPrePlayerUpdate() {
        Runnable r = prePlayerUpdate;
        if (r != null) {
            r.run();
        }
    }

    public static void onPostPlayerUpdate() {
        Runnable r = postPlayerUpdate;
        if (r != null) {
            r.run();
        }
    }
}
