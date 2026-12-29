package com.rtsforeman.view;

/**
 * Immutable read-only snapshot of everything the demo UI needs to draw one frame.
 *
 * <p>Stage A has no real RTS data yet: {@link #demo()} returns placeholder values so the HUD and
 * the ModularUI2 preview window can show meaningful text without touching the world or any
 * station ledger. Everything here is plain data; nothing in this class performs I/O or holds a
 * reference to Minecraft.</p>
 */
public final class UiViewModel {

    /** Whether the cursor orbit camera is currently active. */
    public final boolean cameraActive;
    /** Short operation hint shown at the bottom of the HUD and in the preview window. */
    public final String hint;
    /** Number of stations bound in the current dimension (demo value). */
    public final int stationCount;
    /** Human-readable label of the current target (demo value). */
    public final String targetLabel;
    /** Formatted target block coordinates, e.g. {@code "376, 4, 280"} (demo value). */
    public final String targetPos;

    public UiViewModel(boolean cameraActive, String hint, int stationCount, String targetLabel, String targetPos) {
        this.cameraActive = cameraActive;
        this.hint = hint == null ? "" : hint;
        this.stationCount = Math.max(0, stationCount);
        this.targetLabel = targetLabel == null ? "" : targetLabel;
        this.targetPos = targetPos == null ? "" : targetPos;
    }

    /** Placeholder data for Stage A. Deterministic: no random values and no world access. */
    public static UiViewModel demo() {
        return new UiViewModel(true, "中键拖动旋转 · 滚轮缩放 · 右键行走", 3, "蒸汽涡轮机 #1", "376, 4, 280");
    }

    @Override
    public String toString() {
        return "UiViewModel[cameraActive=" + cameraActive
            + ", stationCount=" + stationCount
            + ", targetLabel=" + targetLabel
            + ", targetPos=" + targetPos
            + ", hint=" + hint
            + "]";
    }
}
