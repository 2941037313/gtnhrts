package com.gtnhrts.navigation.control;

/**
 * 供 UniMixins 钩子调用的桥接类，避免在早期 Mixin 初始化阶段提前加载仅限客户端的类。
 */
public final class NavigationInputBridge {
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

    private NavigationInputBridge() {}

    public static boolean isActive() {
        return active;
    }

    /**
     * 判断当前 tick 结束后 {@link NavigationInputBridge} 是否必须保持激活态：
     * 除移动键与模拟左右键外，当 {@link com.gtnhrts.production.execution.actions.MineBlockAction} 在
     * {@code directControllerMode}（后台失焦 / 打开界面 / 锁定视角）下置位了 {@code breakingBlock == true}
     * 且未强制按住 {@code CLICK_LEFT} 时，同 tick 随后执行的 {@code InputOverrideHandler.tick(mc, false)}
     * 绝不可调用 {@code setActive(false)} 清零 {@code breakingBlock}，否则原版 {@code Minecraft.func_147115_a(false)}
     * 会在每 tick 末尾调用 {@code resetBlockRemoving()} 清空挖掘进度导致 400-tick 超时！
     */
    public static boolean shouldStayActive(boolean keepControl,
                                           boolean hasMoveKey,
                                           boolean clickLeft,
                                           boolean clickRight,
                                           boolean breakingBlockNow) {
        return keepControl || hasMoveKey || clickLeft || clickRight || breakingBlockNow;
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
     * 在不导入客户端类的前提下，对 Minecraft 移动类 {@code KeyBinding}（以及 IC2/GraviSuite 的 {@code boostKey}）
     * 进行 O(1) 引用匹配；对于其他按键绑定一律返回 {@code null}。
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

    public static boolean isBoostForced() {
        return active && Boolean.TRUE.equals(forcedBoost);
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
