package com.rtsforeman.legacy.workflow;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * 全局「工单执行门控」：建设订单 / 供电 / 维护 / 生产队列 / 工作流工单（补水等）共用这一套开关。
 * 只有门控放行时，各工单管理器才会推进 / 派发执行。
 *
 * <p>三档（自动建造页的开关）：</p>
 * <ul>
 *   <li>{@link Mode#OFF} 关：永不执行工单；</li>
 *   <li>{@link Mode#ON} 开：工单优先，不等用户空闲；</li>
 *   <li>{@link Mode#AUTO} 自动（默认）：用户连续空闲达到门槛才执行。</li>
 * </ul>
 *
 * <p>自动档的空闲门槛随「被用户打断」的次数递增：首次 5 秒；第一次被打断后 15 秒；
 * 再次被打断后 1 分钟（封顶）。连续转动视角不算用户操作，不会重置空闲计时，也不会打断。</p>
 *
 * <p>纯 Java（无 Minecraft / LWJGL 依赖），时间由调用方传入，方便单测。</p>
 */
public final class WorkflowGate {
    /**
     * 全局单例：所有工单共用的档位 / 空闲 / 退避状态。
     * 故意不用 static final 初始化器：热部署重定义已有类时静态初始化器不会重跑，
     * 新加的 static final 字段会永远是 null。这里用懒加载，正常启动和热载都能拿到实例。
     */
    private static volatile WorkflowGate global;

    public static WorkflowGate get() {
        WorkflowGate g = global;
        if (g == null) {
            synchronized (WorkflowGate.class) {
                g = global;
                if (g == null) {
                    g = new WorkflowGate();
                    global = g;
                }
            }
        }
        return g;
    }

    /** 三档开关；{@link #wire} 是持久化 / 工具层用的值。 */
    public enum Mode {
        AUTO("auto", "自动"),
        ON("on", "开"),
        OFF("off", "关");

        public final String wire;
        public final String label;

        Mode(String wire, String label) {
            this.wire = wire;
            this.label = label;
        }
    }

    /** 自动档连续被打断后的空闲门槛：5 秒 → 15 秒 → 1 分钟（封顶）。 */
    public static final long[] AUTO_IDLE_STEPS_MS = {5000L, 15000L, 60000L};
    public static final int MAX_INTERRUPT_LEVEL = AUTO_IDLE_STEPS_MS.length - 1;

    private Mode mode = Mode.AUTO;
    private long lastActivityAtMs;
    private int interruptLevel;
    private boolean playerControl;

    public synchronized void setPlayerControl(boolean active) {
        playerControl = active;
    }

    public synchronized boolean playerControl() {
        return playerControl;
    }

    /** 解析持久化 / 工具里的档位字符串；空 / 不认识的值返回 fallback（可为 null）。 */
    public static Mode parseMode(String raw, Mode fallback) {
        if (raw != null) {
            String s = raw.trim().toLowerCase(java.util.Locale.ROOT);
            for (Mode m : Mode.values()) {
                if (m.wire.equals(s) || m.name().equalsIgnoreCase(s)) return m;
            }
        }
        return fallback;
    }

    /**
     * 自动档 + 正在执行工单动作 + 用户按下 WASD/空格 → 打断。
     * 开档 / 关档 / 只是空闲等待时按下 → 不打断（只按普通操作重置空闲计时）。
     */
    public static boolean shouldInterrupt(Mode mode, boolean movementOrJumpDown, boolean workflowActionInFlight) {
        return mode == Mode.AUTO && movementOrJumpDown && workflowActionInFlight;
    }

    public synchronized Mode mode() {
        return mode;
    }

    public synchronized int interruptLevel() {
        return interruptLevel;
    }

    /**
     * 进入世界 / 切换维度：从此刻开始算空闲（自动档要先等满一档门槛）；
     * 打断计数也从零开始。档位本身保持（它是配置，等 {@link #syncMode} 同步）。
     */
    public synchronized void enterWorld(long nowMs) {
        lastActivityAtMs = nowMs;
        interruptLevel = 0;
    }

    /**
     * 同步当前生效的档位。档位真的变了才重置空闲计时与打断计数；
     * 同样值重复同步是 no-op（不能每个 tick 把用户的空等等待清零）。
     */
    public synchronized void syncMode(Mode newMode, long nowMs) {
        if (newMode == null || newMode == mode) return;
        mode = newMode;
        lastActivityAtMs = nowMs;
        interruptLevel = 0;
    }

    /** 用户产生了一次操作（按键 / 鼠标按键 / 滚轮）。转动视角不算。 */
    public synchronized void noteActivity(long nowMs) {
        lastActivityAtMs = nowMs;
    }

    public synchronized long requiredIdleMs() {
        return AUTO_IDLE_STEPS_MS[Math.min(Math.max(0, interruptLevel), MAX_INTERRUPT_LEVEL)];
    }

    public synchronized long idleForMs(long nowMs) {
        return Math.max(0L, nowMs - lastActivityAtMs);
    }

    /** 自动档还剩多久才放行（开 / 关档返回 0）。 */
    public synchronized long waitRemainingMs(long nowMs) {
        if (mode != Mode.AUTO) return 0L;
        return Math.max(0L, requiredIdleMs() - idleForMs(nowMs));
    }

    /** 当前是否允许派发工单动作（只看档位 / 空闲，不看执行器忙不忙）。 */
    public synchronized boolean allows(long nowMs) {
        return !playerControl && allowsAfterRelease(nowMs);
    }

    public synchronized boolean allowsAfterRelease(long nowMs) {
        if (mode == Mode.OFF) return false;
        if (mode == Mode.ON) return true;
        return idleForMs(nowMs) >= requiredIdleMs();
    }

    /** 自动档且正在执行工单动作时，用户按下 WASD / 空格 → 打断并升级下一次的空闲门槛。 */
    public synchronized void onUserInterrupt(long nowMs) {
        interruptLevel = Math.min(MAX_INTERRUPT_LEVEL, interruptLevel + 1);
        lastActivityAtMs = nowMs;
    }

    /** 工单动作成功完成（或不再需要补料）：打断计数归零，下次从 5 秒档重新开始。 */
    public synchronized void onRequirementSatisfied(long nowMs) {
        interruptLevel = 0;
    }

    /** 给 status / 工具层用的门控快照。{@code inFlight} 是当前在途的工单动作数。 */
    public synchronized JsonObject snapshotJson(long nowMs, int inFlight) {
        JsonObject o = new JsonObject();
        o.addProperty("mode", mode.wire);
        o.addProperty("modeLabel", mode.label);
        JsonArray steps = new JsonArray();
        for (long step : AUTO_IDLE_STEPS_MS) steps.add(new JsonPrimitive(step));
        o.add("autoIdleStepsMs", steps);
        o.addProperty("requiredIdleMs", requiredIdleMs());
        o.addProperty("idleForMs", idleForMs(nowMs));
        o.addProperty("waitRemainingMs", waitRemainingMs(nowMs));
        o.addProperty("interruptLevel", interruptLevel);
        o.addProperty("maxInterruptLevel", MAX_INTERRUPT_LEVEL);
        o.addProperty("playerControl", playerControl);
        o.addProperty("allowed", allows(nowMs));
        o.addProperty("inFlight", Math.max(0, inFlight));
        o.addProperty("reason", describe(nowMs));
        return o;
    }

    /** 面向页面 / 日志的一句话说明。 */
    public synchronized String describe(long nowMs) {
        if (playerControl) return "玩家接管移动，工单暂停";
        switch (mode) {
            case OFF:
                return "关：永不执行工单";
            case ON:
                return "开：工单优先执行";
            case AUTO:
            default: {
                long required = requiredIdleMs();
                if (idleForMs(nowMs) >= required) {
                    return "自动：已空闲 " + secs(idleForMs(nowMs)) + " 秒（门槛 " + secs(required) + " 秒），可执行";
                }
                String why = interruptLevel <= 0 ? "" : "（已被 WASD/空格 打断 " + interruptLevel + " 次）";
                return "自动：等待空闲满 " + secs(required) + " 秒" + why
                        + "，已空闲 " + secs(idleForMs(nowMs)) + " 秒，剩 " + secs(waitRemainingMs(nowMs)) + " 秒";
            }
        }
    }

    private static String secs(long ms) {
        if (ms % 1000L == 0L) return Long.toString(ms / 1000L);
        return String.format(java.util.Locale.ROOT, "%.1f", ms / 1000.0);
    }
}
