package com.gtnhrts.ui.kit.theme;

/**
 * 玩家生命、饥饿、护甲与吸收条的共享语义色板。
 *
 * <p>颜色选择只依赖已钳制的比例；玩家实体读取、文本格式和显示开关仍由生产 renderer
 * 负责，离屏回放只复用相同视觉规则。</p>
 */
public final class PlayerStatusStyle {
    public static final UiColor BACKGROUND = UiTone.BACKGROUND.color.withAlpha(0xDC);
    public static final UiColor BORDER_LIGHT = UiTone.EDGE.color;
    public static final UiColor BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor TEXT = UiTone.TEXT.color;
    public static final UiColor HEALTH_HIGH = UiTone.DANGER.color;
    public static final UiColor HEALTH_MEDIUM = UiTone.WARN.color;
    public static final UiColor HEALTH_LOW = new UiColor(0xFFC03838);
    public static final UiColor FOOD_HIGH = UiTone.WARN.color;
    public static final UiColor FOOD_MEDIUM = new UiColor(0xFFC48628);
    public static final UiColor FOOD_LOW = new UiColor(0xFFA06418);
    public static final UiColor ARMOR = UiTone.INFO.color;
    public static final UiColor ABSORPTION = UiTone.WARN.color;

    private PlayerStatusStyle() {
    }

    public static UiColor health(double ratio) {
        double value = clamp(ratio);
        return value > 0.5D ? HEALTH_HIGH : value > 0.25D ? HEALTH_MEDIUM : HEALTH_LOW;
    }

    public static UiColor food(double ratio) {
        double value = clamp(ratio);
        return value > 0.5D ? FOOD_HIGH : value > 0.25D ? FOOD_MEDIUM : FOOD_LOW;
    }

    private static double clamp(double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("ratio must be finite");
        }
        return Math.max(0.0D, Math.min(1.0D, value));
    }
}
