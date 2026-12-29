package com.rtsforeman.legacy.building.topdown.client.screen.overlay;

import com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen;
import com.rtsforeman.legacy.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.rtsforeman.legacy.building.topdown.client.screen.canvas.MinecraftUiCanvas;
import com.rtsforeman.legacy.ui.core.geometry.UiRect;
import com.rtsforeman.legacy.ui.kit.canvas.PlayerStatusChromeRenderer;
import com.rtsforeman.legacy.ui.kit.layout.PlayerStatusLayout;
import com.rtsforeman.legacy.ui.kit.theme.PlayerStatusStyle;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import com.rtsforeman.legacy.building.topdown.platform.math.MathHelper;

import static com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreenConstants.TOP_H;

/**
 * 采用紧凑的 RTS 风格设计，在 RTS 建造屏幕右上角渲染玩家的生命值、饥饿值、护甲值与伤害吸收状态条。
 *
 * <p>本类特意保持无状态——每帧直接从本地玩家读取最新数据并立即绘制，
 * 不保存任何动画状态或缓存数值，因此可按需安全共享或重建。
 */
public final class PlayerStatusRenderer {

    private final BuilderScreen screen;

    public PlayerStatusRenderer(BuilderScreen screen) {
        this.screen = screen;
    }

    /**
     * 在屏幕右上角渲染所有玩家状态条（生命、饥饿、护甲、伤害吸收）。
     * 伤害吸收条仅在处于激活状态时绘制。
     */
    public void render(LegacyGuiGraphics g) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || !mc.thePlayer.isEntityAlive()) return;

        EntityPlayer player = mc.thePlayer;
        float health = player.getHealth();
        float maxHealth = player.getMaxHealth();
        int food = player.getFoodStats().getFoodLevel();
        int armor = player.getTotalArmorValue();
        float absorption = player.getAbsorptionAmount();

        MinecraftUiCanvas canvas = new MinecraftUiCanvas(g, this.screen.font(), this.screen);
        int rightEdge = this.screen.centerRightX();
        int row = 0;

        // ---- 生命值条（红色） ----
        float healthRatio = MathHelper.clamp(health / maxHealth, 0.0F, 1.0F);
        UiRect bounds = PlayerStatusLayout.bar(rightEdge, TOP_H, row++);
        PlayerStatusChromeRenderer.renderBar(
                canvas, bounds, healthRatio, PlayerStatusStyle.health(healthRatio));
        g.drawString(this.screen.font(), String.format("HP %.0f/%.0f", health, maxHealth),
                (int) bounds.getX() + 4, (int) bounds.getY() + 1,
                PlayerStatusStyle.TEXT.toArgb(), false);

        // ---- 饥饿值条（金色） ----
        float foodRatio = MathHelper.clamp(food / 20.0F, 0.0F, 1.0F);
        bounds = PlayerStatusLayout.bar(rightEdge, TOP_H, row++);
        PlayerStatusChromeRenderer.renderBar(
                canvas, bounds, foodRatio, PlayerStatusStyle.food(foodRatio));
        g.drawString(this.screen.font(), String.format("FD %d/20", food),
                (int) bounds.getX() + 4, (int) bounds.getY() + 1,
                PlayerStatusStyle.TEXT.toArgb(), false);

        // ---- 护甲值条（钢蓝色） ----
        float armorMax = Math.max(20, armor);
        float armorRatio = MathHelper.clamp(armor / armorMax, 0.0F, 1.0F);
        bounds = PlayerStatusLayout.bar(rightEdge, TOP_H, row++);
        PlayerStatusChromeRenderer.renderBar(
                canvas, bounds, armorRatio, PlayerStatusStyle.ARMOR);
        g.drawString(this.screen.font(), String.format("AD %d", armor),
                (int) bounds.getX() + 4, (int) bounds.getY() + 1,
                PlayerStatusStyle.TEXT.toArgb(), false);

        // ---- 伤害吸收条（金黄色，仅在生效时绘制） ----
        if (absorption > 0.0F) {
            float absMax = Math.max(maxHealth, absorption);
            float absorptionRatio = MathHelper.clamp(absorption / absMax, 0.0F, 1.0F);
            bounds = PlayerStatusLayout.bar(rightEdge, TOP_H, row);
            PlayerStatusChromeRenderer.renderBar(
                    canvas, bounds, absorptionRatio, PlayerStatusStyle.ABSORPTION);
            g.drawString(this.screen.font(), String.format("AB %.0f", absorption),
                    (int) bounds.getX() + 4, (int) bounds.getY() + 1,
                    PlayerStatusStyle.TEXT.toArgb(), false);
        }
    }
}
