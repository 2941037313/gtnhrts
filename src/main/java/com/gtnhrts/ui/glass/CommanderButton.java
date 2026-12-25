package com.gtnhrts.ui.glass;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;

/** Theme the existing vanilla button without changing IDs, hit testing or the screen's callbacks. */
public final class CommanderButton extends GuiButton {
    private final RtsIcons.Icon icon;
    private final boolean primary;

    public CommanderButton(int id, int x, int y, int w, int h, String text, RtsIcons.Icon icon, boolean primary) {
        super(id, x, y, w, h, text);
        this.icon = icon;
        this.primary = primary;
    }

    @Override
    public void drawButton(Minecraft mc, int mouseX, int mouseY) {
        if (!visible) return;
        field_146123_n = mouseX >= xPosition && mouseY >= yPosition
                && mouseX < xPosition + width && mouseY < yPosition + height;
        var p = CommanderSkin.palette();
        boolean hover = enabled && field_146123_n;
        if (primary && enabled) CommanderSkin.primary(p, xPosition, yPosition, width, height, hover);
        else CommanderSkin.outline(p, xPosition, yPosition, width, height, hover);
        int color = !enabled ? p.muted : primary ? p.onAccent() : hover ? p.trmAccentText() : p.ink;
        CommanderSkin.centeredLabel(RtsTrueTypeFont.bold(10), icon, displayString,
                xPosition + width * .5, yPosition + height * .5, width - 8, color);
    }
}
