package com.rtsforeman.legacy.api.ui;

import com.rtsforeman.legacy.client.RtsI18n;

/**
 * GTNH-RTS 各 UI API 操作返回的统一不可变结果对象，
 * 适用于展示悬浮提示（Toast）、状态横幅或表单校验反馈。
 */
public final class UiActionResult {
    public final boolean ok;
    public final String code;
    public final String message;

    public UiActionResult(boolean ok, String code, String message) {
        this.ok = ok;
        this.code = code != null ? code : (ok ? "OK" : "ERROR");
        this.message = message != null ? message : "";
    }

    public static UiActionResult ok(String message) {
        return new UiActionResult(true, "OK", message);
    }

    public static UiActionResult fail(String code, String message) {
        return new UiActionResult(false, code, message);
    }

    public static UiActionResult fail(String message) {
        return new UiActionResult(false, "FAILED", message);
    }

    public static UiActionResult notInWorld() {
        return new UiActionResult(false, "NOT_IN_WORLD",
                RtsI18n.zhEn("玩家当前未进入世界，无法执行此操作。", "Player is not currently in a world; cannot perform this action."));
    }

    @Override
    public String toString() {
        return (ok ? "[OK]" : "[" + code + "]") + " " + message;
    }
}
