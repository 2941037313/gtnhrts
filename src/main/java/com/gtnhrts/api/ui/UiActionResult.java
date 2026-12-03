package com.gtnhrts.api.ui;

/**
 * Uniform immutable action result returned by GTNH-RTS UI API operations,
 * suitable for displaying toasts, status banners, or form validation feedback.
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
        return new UiActionResult(false, "NOT_IN_WORLD", "玩家当前未进入世界，无法执行此操作。");
    }

    @Override
    public String toString() {
        return (ok ? "[OK]" : "[" + code + "]") + " " + message;
    }
}
