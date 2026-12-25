package com.gtnhrts.building.topdown.client.screen.standalone;

import com.gtnhrts.building.topdown.Config;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.server.service.mining.RangeMiningHarvestTier;
import com.gtnhrts.ui.core.geometry.UiRect;
import com.gtnhrts.ui.glass.CommanderButton;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.resources.I18n;
import com.gtnhrts.building.topdown.platform.math.MathHelper;
import net.minecraft.util.ChatComponentText;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;

/** 建造设置。所有修改先留在草稿中，只有“保存”才写配置。 */
public final class RtsModConfigScreen extends GuiScreen {
    private static final int CONTENT_MAX_W = 720, HEADER_H = 40, FOOTER_H = 40;
    private static final int OPTION_ROW_H = 38, SECTION_H = 18, SCROLL_STEP = 24;
    private static final int SAVE = 1, BACK = 2, SURVIVAL = 10, TEAMS = 11, BLUEPRINTS = 12;
    private static final int INVENTORY_BUTTON = 13, HARVEST_TIER = 14, DEVELOPER = 15;

    private final GuiScreen parent;
    private boolean survivalEnabled = Config.ENABLE_SURVIVAL_PROGRESSION.getAsBoolean();
    private boolean shareWithTeams = Config.SHARE_SURVIVAL_PROGRESSION_WITH_TEAMS.getAsBoolean();
    private boolean blueprintsEnabled = Config.ENABLE_BLUEPRINTS.getAsBoolean();
    private boolean developerMode = Config.isDeveloperModeEnabled();
    private boolean inventoryRtsButtonEnabled = Config.isInventoryRtsButtonEnabled();
    private String draftMaxRadius = Integer.toString(Config.maxActionRadiusBlocks());
    private String draftMaxBlueprintBlocks = Integer.toString(Config.maxBlueprintBlocks());
    private String draftAreaMineMaxWidth = Integer.toString(Config.areaMineMaxWidth());
    private String draftAreaMineMaxHeight = Integer.toString(Config.areaMineMaxHeight());
    private String draftAreaMineMaxDepth = Integer.toString(Config.areaMineMaxDepth());
    private String draftAreaMineMaxVolume = Integer.toString(Config.areaMineMaxVolume());
    private String draftAreaDestroyMaxTargets = Integer.toString(Config.areaDestroyMaxTargets());
    private RangeMiningHarvestTier areaMineMaxHarvestTier = Config.areaMineMaxHarvestTier();
    private final List<GuiTextField> visibleFields = new ArrayList<GuiTextField>();
    private GuiTextField maxRadiusBox, maxBlueprintBlocksBox, areaMineMaxWidthBox, areaMineMaxHeightBox;
    private GuiTextField areaMineMaxDepthBox, areaMineMaxVolumeBox, areaDestroyMaxTargetsBox;
    private int scroll;

    public RtsModConfigScreen(GuiScreen parent) { this.parent = parent; }

    @Override public void initGui() { rebuildConfigWidgets(false); }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawDefaultBackground();
        var p = CommanderSkin.palette();
        CommanderSkin.window(p, contentX() - 10, 5, contentWidth() + 20, height - 10, HEADER_H - 5);
        CommanderSkin.centeredLabel(RtsTrueTypeFont.bold(12), Icon.SETTINGS, I18n.format("config.rtsbuilding.title"),
                width / 2.0, (HEADER_H + 5) / 2.0, contentWidth(), p.ink);
        drawRect(contentX(), height - FOOTER_H, contentX() + contentWidth(), height - FOOTER_H + 1, p.border);
        drawGeneralPage();
        for (GuiTextField field : this.visibleFields) field.drawTextBox();
        drawScrollbar();
        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    @Override protected void actionPerformed(GuiButton button) {
        switch (button.id) {
            case SAVE: saveAndClose(); return;
            case BACK: this.mc.displayGuiScreen(this.parent); return;
            case SURVIVAL: this.survivalEnabled = !this.survivalEnabled; break;
            case TEAMS: this.shareWithTeams = !this.shareWithTeams; break;
            case BLUEPRINTS: this.blueprintsEnabled = !this.blueprintsEnabled; break;
            case INVENTORY_BUTTON: this.inventoryRtsButtonEnabled = !this.inventoryRtsButtonEnabled; break;
            case HARVEST_TIER: this.areaMineMaxHarvestTier = this.areaMineMaxHarvestTier.next(); break;
            case DEVELOPER: this.developerMode = !this.developerMode; break;
            default: return;
        }
        rebuildConfigWidgets(true);
    }

    @Override public void handleMouseInput() {
        super.handleMouseInput();
        int delta = Mouse.getEventDWheel();
        if (delta != 0) {
            ScaledResolution scaled = new ScaledResolution(this.mc, this.mc.displayWidth, this.mc.displayHeight);
            double x = Mouse.getEventX() * scaled.getScaledWidth() / (double) this.mc.displayWidth;
            double y = scaled.getScaledHeight() - Mouse.getEventY() * scaled.getScaledHeight() / (double) this.mc.displayHeight - 1;
            mouseScrolled(x, y, delta > 0 ? 1.0D : -1.0D);
        }
    }

    boolean mouseScrolled(double mouseX, double mouseY, double wheel) {
        if (!insideViewport(mouseX, mouseY)) return false;
        int next = MathHelper.clamp(this.scroll - (int) Math.signum(wheel) * SCROLL_STEP, 0, maxScroll());
        if (next == this.scroll) return true;
        captureVisibleDrafts();
        this.scroll = next;
        rebuildConfigWidgets(false);
        return true;
    }

    @Override protected void mouseClicked(int mouseX, int mouseY, int mouseButton) {
        for (GuiTextField field : this.visibleFields) field.mouseClicked(mouseX, mouseY, mouseButton);
        super.mouseClicked(mouseX, mouseY, mouseButton);
    }

    @Override protected void keyTyped(char typedChar, int keyCode) {
        for (GuiTextField field : this.visibleFields) {
            if (field.isFocused()) {
                if (keyCode == Keyboard.KEY_ESCAPE) { field.setFocused(false); return; }
                field.textboxKeyTyped(typedChar, keyCode);
                return;
            }
        }
        if (keyCode == Keyboard.KEY_ESCAPE) this.mc.displayGuiScreen(this.parent);
        else super.keyTyped(typedChar, keyCode);
    }

    @Override public boolean doesGuiPauseGame() { return false; }

    private void rebuildConfigWidgets(boolean captureDrafts) {
        if (captureDrafts) captureVisibleDrafts();
        this.buttonList.clear();
        this.visibleFields.clear();
        this.maxRadiusBox = this.maxBlueprintBlocksBox = null;
        this.areaMineMaxWidthBox = this.areaMineMaxHeightBox = this.areaMineMaxDepthBox = null;
        this.areaMineMaxVolumeBox = this.areaDestroyMaxTargetsBox = null;
        this.scroll = MathHelper.clamp(this.scroll, 0, maxScroll());
        addGeneralWidgets();
        int buttonW = Math.min(96, Math.max(72, this.width / 4));
        int startX = (this.width - buttonW * 2 - 8) / 2;
        this.buttonList.add(new CommanderButton(SAVE, startX, this.height - 28, buttonW, 20,
                I18n.format("config.rtsbuilding.save"), Icon.SAVE, true));
        this.buttonList.add(new CommanderButton(BACK, startX + buttonW + 8, this.height - 28, buttonW, 20,
                I18n.format("gui.rtsbuilding.back"), Icon.CHEVRON_LEFT, false));
    }

    private void addGeneralWidgets() {
        int width = contentWidth(), controlW = controlWidth(width);
        int controlX = contentX() + width - controlW - 10;
        int y = viewportTop() - this.scroll + SECTION_H;
        addToggleIfVisible(SURVIVAL, controlX, y, controlW, this.survivalEnabled); y += OPTION_ROW_H;
        addToggleIfVisible(TEAMS, controlX, y, controlW, this.shareWithTeams); y += OPTION_ROW_H;
        if (fullyVisible(y, OPTION_ROW_H)) this.maxRadiusBox = addIntegerBox(controlX, y, controlW, draftMaxRadius, 4);
        y += OPTION_ROW_H + 6 + SECTION_H;
        addToggleIfVisible(BLUEPRINTS, controlX, y, controlW, this.blueprintsEnabled); y += OPTION_ROW_H;
        if (fullyVisible(y, OPTION_ROW_H)) this.maxBlueprintBlocksBox = addIntegerBox(controlX, y, controlW, draftMaxBlueprintBlocks, 6);
        y += OPTION_ROW_H + 6 + SECTION_H;
        addToggleIfVisible(INVENTORY_BUTTON, controlX, y, controlW, this.inventoryRtsButtonEnabled);
        y += OPTION_ROW_H + 6 + SECTION_H;
        if (fullyVisible(y, OPTION_ROW_H)) this.areaMineMaxWidthBox = addIntegerBox(controlX, y, controlW, draftAreaMineMaxWidth, 3); y += OPTION_ROW_H;
        if (fullyVisible(y, OPTION_ROW_H)) this.areaMineMaxHeightBox = addIntegerBox(controlX, y, controlW, draftAreaMineMaxHeight, 3); y += OPTION_ROW_H;
        if (fullyVisible(y, OPTION_ROW_H)) this.areaMineMaxDepthBox = addIntegerBox(controlX, y, controlW, draftAreaMineMaxDepth, 3); y += OPTION_ROW_H;
        if (fullyVisible(y, OPTION_ROW_H)) this.areaMineMaxVolumeBox = addIntegerBox(controlX, y, controlW, draftAreaMineMaxVolume, 6); y += OPTION_ROW_H;
        if (fullyVisible(y, OPTION_ROW_H)) this.areaDestroyMaxTargetsBox = addIntegerBox(controlX, y, controlW, draftAreaDestroyMaxTargets, 6); y += OPTION_ROW_H;
        if (fullyVisible(y, OPTION_ROW_H)) this.buttonList.add(new CommanderButton(HARVEST_TIER, controlX, y + 9, controlW, 20,
                I18n.format("config.rtsbuilding.harvest_tier." + this.areaMineMaxHarvestTier.name().toLowerCase()), Icon.CHEVRON_RIGHT, false));
        y += OPTION_ROW_H + 6 + SECTION_H;
        addToggleIfVisible(DEVELOPER, controlX, y, controlW, this.developerMode);
    }

    private void addToggleIfVisible(int id, int x, int y, int width, boolean enabled) {
        if (fullyVisible(y, OPTION_ROW_H)) this.buttonList.add(new CommanderButton(id, x, y + 9, width, 20,
                I18n.format(enabled ? "config.rtsbuilding.enabled" : "config.rtsbuilding.disabled"),
                enabled ? Icon.CHECK : Icon.MINUS, enabled));
    }

    private GuiTextField addIntegerBox(int x, int y, int width, String value, int maxLength) {
        GuiTextField box = new NoShadowTextField(100 + this.visibleFields.size(), this.fontRendererObj,
                x, y + 10, width, 18);
        box.setMaxStringLength(maxLength);
        box.setText(value);
        this.visibleFields.add(box);
        return box;
    }

    private void saveAndClose() {
        captureVisibleDrafts();
        try {
            Config.saveGeneralSettings(survivalEnabled, shareWithTeams, parseMaxRadius(), blueprintsEnabled, parseMaxBlueprintBlocks());
            Config.saveAreaMineLimitSettings(parseAreaMineMaxWidth(), parseAreaMineMaxHeight(), parseAreaMineMaxDepth(),
                    parseAreaMineMaxVolume(), parseAreaDestroyMaxTargets(), areaMineMaxHarvestTier);
            Config.setInventoryRtsButtonEnabled(inventoryRtsButtonEnabled);
            Config.setDeveloperModeEnabled(developerMode);
        } catch (RuntimeException ex) {
            if (this.mc != null && this.mc.thePlayer != null)
                this.mc.thePlayer.addChatMessage(new ChatComponentText("RTSBuilding config save failed: " + ex.getClass().getSimpleName()));
            return;
        }
        ClientRtsController.get().setSurvivalProgressionEnabled(survivalEnabled);
        this.mc.displayGuiScreen(this.parent);
    }

    private void captureVisibleDrafts() {
        if (maxRadiusBox != null) draftMaxRadius = maxRadiusBox.getText();
        if (maxBlueprintBlocksBox != null) draftMaxBlueprintBlocks = maxBlueprintBlocksBox.getText();
        if (areaMineMaxWidthBox != null) draftAreaMineMaxWidth = areaMineMaxWidthBox.getText();
        if (areaMineMaxHeightBox != null) draftAreaMineMaxHeight = areaMineMaxHeightBox.getText();
        if (areaMineMaxDepthBox != null) draftAreaMineMaxDepth = areaMineMaxDepthBox.getText();
        if (areaMineMaxVolumeBox != null) draftAreaMineMaxVolume = areaMineMaxVolumeBox.getText();
        if (areaDestroyMaxTargetsBox != null) draftAreaDestroyMaxTargets = areaDestroyMaxTargetsBox.getText();
    }

    private int parseMaxRadius() { return parseClampedInt(draftMaxRadius, 48, 512, Config.maxActionRadiusBlocks()); }
    private int parseMaxBlueprintBlocks() { return parseClampedInt(draftMaxBlueprintBlocks, 1, 200000, Config.maxBlueprintBlocks()); }
    private int parseAreaMineMaxWidth() { return parseClampedInt(draftAreaMineMaxWidth, 1, 256, Config.areaMineMaxWidth()); }
    private int parseAreaMineMaxHeight() { return parseClampedInt(draftAreaMineMaxHeight, 1, 256, Config.areaMineMaxHeight()); }
    private int parseAreaMineMaxDepth() { return parseClampedInt(draftAreaMineMaxDepth, 1, 256, Config.areaMineMaxDepth()); }
    private int parseAreaMineMaxVolume() { return parseClampedInt(draftAreaMineMaxVolume, 1, 262144, Config.areaMineMaxVolume()); }
    private int parseAreaDestroyMaxTargets() { return parseClampedInt(draftAreaDestroyMaxTargets, 1, 262144, Config.areaDestroyMaxTargets()); }
    private int parseClampedInt(String raw, int min, int max, int fallback) {
        try { return MathHelper.clamp(Integer.parseInt(raw.trim()), min, max); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    private void drawGeneralPage() {
        int x = contentX(), y = viewportTop() - scroll, width = contentWidth();
        enableViewportScissor();
        drawSection(x, y, "config.rtsbuilding.section.gameplay"); y += SECTION_H;
        drawOptionRow(x, y, width, "config.rtsbuilding.option.survival", "config.rtsbuilding.option.survival.hint"); y += OPTION_ROW_H;
        drawOptionRow(x, y, width, "config.rtsbuilding.option.teams", "config.rtsbuilding.option.teams.hint"); y += OPTION_ROW_H;
        drawOptionRow(x, y, width, "config.rtsbuilding.max_radius", "config.rtsbuilding.max_radius.hint"); y += OPTION_ROW_H + 6;
        drawSection(x, y, "config.rtsbuilding.section.blueprints"); y += SECTION_H;
        drawOptionRow(x, y, width, "config.rtsbuilding.option.blueprints", "config.rtsbuilding.option.blueprints.hint"); y += OPTION_ROW_H;
        drawOptionRow(x, y, width, "config.rtsbuilding.max_blueprint_blocks", "config.rtsbuilding.max_blueprint_blocks.hint"); y += OPTION_ROW_H + 6;
        drawSection(x, y, "config.rtsbuilding.section.compat"); y += SECTION_H;
        drawOptionRow(x, y, width, "rtsbuilding.configuration.showInventoryRtsButton", "rtsbuilding.configuration.showInventoryRtsButton.tooltip"); y += OPTION_ROW_H + 6;
        drawSection(x, y, "config.rtsbuilding.section.area_mining"); y += SECTION_H;
        String[] mining = {"area_mine_max_width", "area_mine_max_height", "area_mine_max_depth", "area_mine_max_volume", "area_destroy_max_targets", "area_mine_max_harvest_tier"};
        for (String key : mining) { drawOptionRow(x, y, width, "config.rtsbuilding." + key, "config.rtsbuilding." + key + ".hint"); y += OPTION_ROW_H; }
        y += 6; drawSection(x, y, "config.rtsbuilding.section.developer"); y += SECTION_H;
        drawOptionRow(x, y, width, "config.rtsbuilding.option.developer_mode", "config.rtsbuilding.option.developer_mode.hint");
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
    }

    private void enableViewportScissor() {
        ScaledResolution sr = new ScaledResolution(this.mc, this.mc.displayWidth, this.mc.displayHeight); int factor = sr.getScaleFactor();
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        GL11.glScissor(contentX() * factor, this.mc.displayHeight - viewportBottom() * factor,
                contentWidth() * factor, viewportHeight() * factor);
    }

    private void drawSection(int x, int y, String key) {
        var p = CommanderSkin.palette();
        var font = RtsTrueTypeFont.bold(10.5f);
        font.draw(I18n.format(key), x + 4, y + (SECTION_H - font.height()) / 2, p.trmAccentText());
    }

    private void drawOptionRow(int x, int y, int width, String labelKey, String hintKey) {
        var p = CommanderSkin.palette();
        var title = RtsTrueTypeFont.bold(10);
        var body = RtsTrueTypeFont.regular(9);
        int room = Math.max(24, width - controlWidth(width) - 34);
        CommanderSkin.tile(p, x, y, width - 7, OPTION_ROW_H - 2, false, false);
        title.draw(title.trim(I18n.format(labelKey), room), x + 10, y + 11 - title.height() / 2, p.ink);
        body.draw(body.trim(I18n.format(hintKey), room), x + 10, y + 25 - body.height() / 2, p.muted);
    }

    private void drawScrollbar() {
        int max = maxScroll(), viewportH = viewportHeight(), contentH = contentHeight();
        if (max <= 0 || viewportH <= 0 || contentH <= 0) return;
        int x = contentX() + contentWidth() - 4, y = viewportTop();
        int thumbH = Math.max(18, viewportH * viewportH / contentH);
        int thumbY = y + (viewportH - thumbH) * scroll / max;
        var p = CommanderSkin.palette();
        LiquidGlassRenderer.drawRoundedRect(x, y, 3, viewportH, 1.5, p.border);
        LiquidGlassRenderer.drawRoundedRect(x, thumbY, 3, thumbH, 1.5, p.accent);
    }

    private int contentHeight() { return SECTION_H * 5 + OPTION_ROW_H * 13 + 24; }
    private int maxScroll() { return Math.max(0, contentHeight() - viewportHeight()); }
    private int contentWidth() { return Math.max(0, Math.min(CONTENT_MAX_W, width - 32)); }
    private int contentX() { return (width - contentWidth()) / 2; }
    private int viewportTop() { return HEADER_H + 10; }
    private int viewportBottom() { return Math.max(viewportTop(), height - FOOTER_H - 8); }
    private int viewportHeight() { return Math.max(0, viewportBottom() - viewportTop()); }
    private int controlWidth(int width) { return Math.min(150, Math.max(92, width / 3)); }
    private boolean fullyVisible(int y, int h) { return y >= viewportTop() && y + h <= viewportBottom(); }
    private boolean insideViewport(double x, double y) { return UiRect.contains(contentX(), viewportTop(), contentWidth(), viewportHeight(), x, y); }

    /** 数字输入仍由 GuiTextField 处理，保留原版光标宽度。 */
    private static final class NoShadowTextField extends GuiTextField {
        private final net.minecraft.client.gui.FontRenderer font;
        private final int drawX, drawY, drawW, drawH;
        private NoShadowTextField(int id, net.minecraft.client.gui.FontRenderer font, int x, int y, int w, int h) {
            super(font, x, y, w, h); this.font = font; this.drawX = x; this.drawY = y; this.drawW = w; this.drawH = h;
        }
        @Override public void drawTextBox() {
            if (!getVisible()) return;
            var p = CommanderSkin.palette();
            LiquidGlassRenderer.drawRoundedRect(drawX, drawY, drawW, drawH, 4, isFocused() ? p.accent : p.border);
            LiquidGlassRenderer.drawRoundedRect(drawX + 1, drawY + 1, drawW - 2, drawH - 2, 3, p.input);
            String visible = font.trimStringToWidth(getText(), Math.max(1, drawW - 6), true);
            int textX = drawX + 3, textY = drawY + (drawH - 8) / 2;
            font.drawString(visible, textX, textY, p.ink, false);
            if (isFocused()) Gui.drawRect(textX + font.getStringWidth(visible) + 1, textY - 1,
                    textX + font.getStringWidth(visible) + 2, textY + 9,
                    p.accent);
        }
    }
}
