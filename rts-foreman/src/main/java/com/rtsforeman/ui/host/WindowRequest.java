package com.rtsforeman.ui.host;

/**
 * Immutable description of a window the UI wants to open. A request says <em>what</em> to show;
 * {@link UiHost} decides how to show it (currently a ModularUI2 {@code ModularScreen}).
 *
 * <p>Stage A only has one window kind, {@link Kind#PREVIEW}, a demo panel that exercises the
 * ModularUI2 integration, the {@code UiHost} lifecycle and the input-mode hand-off.</p>
 */
public final class WindowRequest {

    /** What kind of window is being requested. */
    public enum Kind {
        /** Demo / placeholder panel showing the UI theme and fake view-model data. */
        PREVIEW
    }

    /** Default title used when a caller passes a blank one. */
    public static final String DEFAULT_PREVIEW_TITLE = "RTS Foreman · UI 预览";
    /** Default preview size in GUI-scaled pixels. */
    public static final int DEFAULT_PREVIEW_WIDTH = 360;
    public static final int DEFAULT_PREVIEW_HEIGHT = 220;
    /** Smallest preview this fixed layout tolerates (the standard request is 360x220). */
    private static final int MIN_PREVIEW_WIDTH = 300;
    private static final int MIN_PREVIEW_HEIGHT = 220;

    /** Window kind; never null. */
    public final Kind kind;
    /** Stable window / main panel id, e.g. {@code "rtsforeman_preview"}; never null. */
    public final String id;
    /** Window title shown in the header; never null. */
    public final String title;
    /** Requested width in GUI-scaled pixels. */
    public final int width;
    /** Requested height in GUI-scaled pixels. */
    public final int height;
    /** Optional formatted target position (e.g. {@code "376, 4, 280"}); null for the preview. */
    public final String targetPos;

    private WindowRequest(Kind kind, String id, String title, int width, int height, String targetPos) {
        this.kind = kind == null ? Kind.PREVIEW : kind;
        this.id = id == null || id.isEmpty() ? "rtsforeman_preview" : id;
        this.title = title == null || title.isEmpty() ? DEFAULT_PREVIEW_TITLE : title;
        this.width = width;
        this.height = height;
        this.targetPos = targetPos;
    }

    /** Request for the demo preview window: {@code width x height}, clamped to the layout minimum. */
    public static WindowRequest preview(String title, int width, int height) {
        String safeTitle = title == null || title.trim()
            .isEmpty() ? DEFAULT_PREVIEW_TITLE : title;
        return new WindowRequest(
            Kind.PREVIEW,
            "rtsforeman_preview",
            safeTitle,
            Math.max(MIN_PREVIEW_WIDTH, width),
            Math.max(MIN_PREVIEW_HEIGHT, height),
            null);
    }

    public Kind kind() {
        return kind;
    }

    public String id() {
        return id;
    }

    public String title() {
        return title;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public String targetPos() {
        return targetPos;
    }

    @Override
    public String toString() {
        return "WindowRequest[" + kind + " id=" + id + " title=" + title + " " + width + "x" + height + "]";
    }
}
