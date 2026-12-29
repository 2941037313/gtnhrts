package com.rtsforeman.legacy.workflow;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.client.settings.KeyBinding;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * 全局工单执行门控的客户端接线（所有工单共用）：
 * <ul>
 *   <li>每 tick 从 {@code StorageAccessConfig.workflowMode} 同步档位（自动 / 开 / 关）；</li>
 *   <li>轮询物理输入：任意键盘键 / 鼠标按键 / 滚轮算「操作」，重置空闲计时；鼠标位移（视角）不算；</li>
 *   <li>自动档下、有自动化工序在跑（{@code TaskManager.isAutoControlActive()}）时按下 WASD / 空格
 *       → {@code onUserInterrupt}：空闲门槛升到 15 秒 / 1 分钟（封顶），门控随之关闭、所有工单执行暂停。</li>
 * </ul>
 * 由 {@code TaskManager.onClientTick} 每 tick 最前面调用一次。
 */
public final class WorkOrderGateRuntime {
    private WorkOrderGateRuntime() {}

    public static void poll(Minecraft mc, long nowMs) {
        if (mc == null) return;
        WorkflowGate gate = WorkflowGate.get();
        syncMode(gate, nowMs);
        boolean activity;
        boolean movementOrJump;
        try {
            activity = anyUserActivity();
            movementOrJump = movementOrJumpDown(mc);
        } catch (Throwable t) {
            return;
        }
        TaskManager tm = TaskManager.get();
        if (activity) {
            gate.noteActivity(nowMs);
            if (!gate.playerControl() && gate.mode() == WorkflowGate.Mode.AUTO && movementOrJump && tm.isAutoControlActive()) {
                gate.onUserInterrupt(nowMs);
                GtnhRtsMod.LOG.info("[WorkOrderGate] 自动档被 WASD/空格 打断：空闲门槛 → {} 秒",
                        gate.requiredIdleMs() / 1000L);
            }
        }
        // 退避归零：门控已放行且当前没有自动化工序在跑（上一轮工单已恢复完成，或已经不需要继续）。
        if (gate.interruptLevel() > 0 && gate.allows(nowMs) && !tm.isAutoControlActive()) {
            gate.onRequirementSatisfied(nowMs);
        }
    }

    private static void syncMode(WorkflowGate gate, long nowMs) {
        try {
            StorageAccessConfig cfg = StorageAccessConfig.get();
            cfg.ensureLoadedCurrent();
            WorkflowGate.Mode configured = WorkflowGate.parseMode(cfg.getWorkflowMode(), WorkflowGate.Mode.AUTO);
            WorkflowGate.Mode before = gate.mode();
            gate.syncMode(configured, nowMs);
            if (before != gate.mode()) {
                GtnhRtsMod.LOG.info("[WorkOrderGate] 工单执行档位 → {}（{}）", gate.mode().wire, gate.mode().label);
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[WorkOrderGate] read workflow.mode failed: {}", t.toString());
        }
    }

    /** 任意物理键盘按键 / 鼠标按键 / 滚轮。鼠标位移（视角）刻意不在此列。 */
    private static boolean anyUserActivity() {
        if (Keyboard.isCreated()) {
            for (int code = 0; code < Keyboard.KEYBOARD_SIZE; code++) {
                if (Keyboard.isKeyDown(code)) return true;
            }
        }
        if (Mouse.isCreated()) {
            int buttons = Math.max(0, Math.min(32, Mouse.getButtonCount()));
            for (int b = 0; b < buttons; b++) {
                if (Mouse.isButtonDown(b)) return true;
            }
            // LWJGL2 的 getDWheel() 返回累计的滚轮量并清零（原版只有成就界面用过它）。
            if (Mouse.getDWheel() != 0) return true;
        }
        return false;
    }

    /** WASD（移动）或空格（跳跃）——按当前键位绑定取键码；也支持绑到鼠标键。 */
    public static boolean movementOrJumpDown(Minecraft mc) {
        if (mc == null || mc.gameSettings == null) return false;
        GameSettings keys = mc.gameSettings;
        return physicalBindingDown(keys.keyBindForward) || physicalBindingDown(keys.keyBindBack)
                || physicalBindingDown(keys.keyBindLeft) || physicalBindingDown(keys.keyBindRight)
                || physicalBindingDown(keys.keyBindJump);
    }

    private static boolean physicalBindingDown(KeyBinding binding) {
        if (binding == null) return false;
        int code = binding.getKeyCode();
        if (code > 0) return Keyboard.isCreated() && Keyboard.isKeyDown(code);
        if (code < 0) {
            int button = code + 100;
            return Mouse.isCreated() && button >= 0 && button < Mouse.getButtonCount() && Mouse.isButtonDown(button);
        }
        return false;
    }
}
