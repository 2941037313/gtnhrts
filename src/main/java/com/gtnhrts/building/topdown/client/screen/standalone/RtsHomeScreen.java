package com.gtnhrts.building.topdown.client.screen.standalone;

import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.ui.glass.CommanderButton;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;
import com.gtnhrts.building.topdown.platform.math.BlockPos;
import org.lwjgl.input.Keyboard;

import java.util.List;

/** RTS 家园信息页。页面只发起客户端命令，不持有服务端实现类。 */
public final class RtsHomeScreen extends GuiScreen {
    private static final int HOME_BUTTON = 0;
    private static final int BACK_BUTTON = 1;
    private static final int CONTENT_MAX_W = 560;
    private static final int HEADER_H = 30;
    private static final int FOOTER_H = 36;
    private static final long TICKS_PER_GAME_DAY = 24000L;

    private final GuiScreen parent;
    private final ClientRtsController controller = ClientRtsController.get();
    private GuiButton homeButton;
    private int refreshTicks;
    private int top, rowHeight, panelHeight;
    private List<String> warning;

    public RtsHomeScreen(GuiScreen parent) {
        this.parent = parent;
    }

    @Override
    public void initGui() {
        this.buttonList.clear();
        this.controller.requestProgressionState();
        int actionW = footerActionWidth();
        int footerX = footerX(actionW);
        warning = RtsTrueTypeFont.regular(9.5f).wrap(I18n.format("screen.rtsbuilding.home.warning"), contentWidth() - 31, 16);
        int fixed = HEADER_H + 8 + warning.size() * 12 + 12 + FOOTER_H;
        rowHeight = Math.max(16, Math.min(30, (height - fixed - 10) / 4));
        panelHeight = fixed + rowHeight * 4;
        top = (height - panelHeight) / 2;
        int footerY = top + panelHeight - 28;
        this.homeButton = new CommanderButton(HOME_BUTTON, footerX, footerY, actionW, 20, homeButtonLabel(), Icon.HOME, true);
        this.homeButton.enabled = canUseHomeButton();
        this.buttonList.add(this.homeButton);
        this.buttonList.add(new CommanderButton(BACK_BUTTON, footerX + actionW + 8, footerY, 80, 20,
                I18n.format("gui.rtsbuilding.back"), Icon.CHEVRON_LEFT, false));
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        if (button.id == HOME_BUTTON && button.enabled) {
            this.mc.displayGuiScreen(null);
            this.controller.beginHomeSelection();
        } else if (button.id == BACK_BUTTON) {
            this.mc.displayGuiScreen(this.parent);
        }
    }

    @Override
    public void updateScreen() {
        if (++this.refreshTicks >= 20) {
            this.refreshTicks = 0;
            this.controller.requestProgressionState();
        }
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawDefaultBackground();
        var p = CommanderSkin.palette();
        if (this.homeButton != null) {
            this.homeButton.displayString = homeButtonLabel();
            this.homeButton.enabled = canUseHomeButton();
        }
        int contentW = contentWidth();
        int x = (this.width - contentW) / 2;
        int y = top + HEADER_H + 8;
        CommanderSkin.window(p, x - 9, top, contentW + 18, panelHeight, HEADER_H);
        CommanderSkin.centeredLabel(RtsTrueTypeFont.bold(12), Icon.HOME, I18n.format("screen.rtsbuilding.home"),
                width / 2.0, top + HEADER_H / 2.0, contentW, p.ink);
        drawInfoRow(x, y, contentW, I18n.format("screen.rtsbuilding.progression.title"),
                I18n.format(this.controller.isProgressionEnabled()
                        ? "config.rtsbuilding.enabled"
                        : "config.rtsbuilding.disabled"),
                this.controller.isProgressionEnabled() ? p.trmOk() : p.muted);
        y += rowHeight;
        if (this.controller.isProgressionHomeSet()) {
            BlockPos pos = this.controller.getProgressionHomePos();
            long cooldownDays = remainingHomeCooldownDays();
            drawInfoRow(x, y, contentW, I18n.format("screen.rtsbuilding.home"),
                    I18n.format("screen.rtsbuilding.home.current_with_cooldown",
                            pos.getX(), pos.getY(), pos.getZ(), cooldownDays),
                    cooldownDays > 0L ? p.trmWarn() : p.trmOk());
            y += rowHeight;
            drawInfoRow(x, y, contentW, I18n.format("screen.rtsbuilding.home.dimension_label"),
                    String.valueOf(this.controller.getProgressionHomeDimension()),
                    p.ink);
        } else {
            drawInfoRow(x, y, contentW, I18n.format("screen.rtsbuilding.home"),
                    I18n.format("screen.rtsbuilding.home.not_set"), p.trmWarn());
            y += rowHeight;
            drawInfoRow(x, y, contentW, I18n.format("screen.rtsbuilding.home.dimension_label"), "-",
                    p.muted);
        }
        y += rowHeight;
        drawInfoRow(x, y, contentW, I18n.format("screen.rtsbuilding.home.radius_label"),
                I18n.format("screen.rtsbuilding.home.radius", this.controller.getProgressionRadiusBlocks()),
                p.ink);
        y += rowHeight;
        LiquidGlassRenderer.drawRoundedRect(x, y, contentW, warning.size() * 12 + 12, 4, p.trmWarnSoft());
        RtsIcons.draw(Icon.WARNING, x + 12, y + 12, 12, p.trmWarn());
        var font = RtsTrueTypeFont.regular(9.5f);
        for (var line : warning) {
            font.draw(line, x + 23, y + 12 - font.height() / 2, p.ink);
            y += 12;
        }
        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    @Override public boolean doesGuiPauseGame() { return false; }

    @Override
    protected void keyTyped(char typedChar, int keyCode) {
        if (keyCode == Keyboard.KEY_ESCAPE) this.mc.displayGuiScreen(this.parent);
        else super.keyTyped(typedChar, keyCode);
    }

    private boolean canUseHomeButton() {
        return this.controller.isProgressionEnabled()
                && (!this.controller.isProgressionHomeSet()
                || this.controller.getProgressionHomeCooldownTicks() <= 0L);
    }

    private String homeButtonLabel() {
        return I18n.format(this.controller.isProgressionHomeSet()
                ? "screen.rtsbuilding.home.change" : "screen.rtsbuilding.home.set");
    }

    private int contentWidth() { return Math.min(CONTENT_MAX_W, this.width - 32); }

    private long remainingHomeCooldownDays() {
        long ticks = Math.max(0L, this.controller.getProgressionHomeCooldownTicks());
        return ticks <= 0L ? 0L : (ticks + TICKS_PER_GAME_DAY - 1L) / TICKS_PER_GAME_DAY;
    }

    private void drawInfoRow(int x, int y, int width, String label, String value, int valueColor) {
        var p = CommanderSkin.palette();
        var font = RtsTrueTypeFont.regular(10);
        int labelW = Math.min(132, Math.max(92, width / 3));
        CommanderSkin.tile(p, x, y, width, rowHeight - 2, false, false);
        double textY = y + (rowHeight - 2 - font.height()) / 2;
        font.draw(font.trim(label, labelW - 16), x + 8, textY, p.muted);
        font.draw(font.trim(value, width - labelW - 8), x + labelW, textY, valueColor);
    }

    private int footerActionWidth() { return Math.min(170, Math.max(118, this.width / 2 - 28)); }
    private int footerX(int actionW) { return (this.width - actionW - 8 - 80) / 2; }
}
