package com.rtsforeman.ui.hud;

import com.rtsforeman.input.CursorTracker;
import com.rtsforeman.legacy.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.rtsforeman.ui.core.*;
import com.rtsforeman.ui.theme.UiTheme;
import net.minecraft.item.ItemStack;
import org.lwjgl.opengl.GL11;

/** Selection belongs to the HUD. No slot clicks or held-item changes are sent to Minecraft. */
final class InventoryWidget extends UiWidget {
    private UiMetrics screen;
    private int cell;
    private int selected = -1;
    private int owner;

    InventoryWidget() {
        super(UiAnchor.BOTTOM_LEFT, 6, 6, 0, 0);
    }

    @Override public void layout(UiMetrics m) {
        screen = m;
        cell = HudLayout.cell(m.width, m.height);
        setBounds(new UiRect(6, HudLayout.inventoryTop(m.width, m.height), 9 * cell + 8, 4 * cell + 20));
    }

    private int hit(int x, int y) {
        x -= bounds.x + 4;
        y -= bounds.y + 14;
        if (x < 0 || x >= cell * 9 || y < 0) return -1;
        if (y >= cell * 3) {
            if (y < cell * 3 + 2) return -1;
            y -= 2;
        }
        return y < cell * 4 ? (y / cell * 9 + 9) % 36 + x / cell : -1;
    }

    @Override public boolean onPointerDown(int x, int y, int button) {
        if (button == 0) {
            int slot = hit(x, y);
            selected = slot == selected ? -1 : slot;
        }
        return true;
    }

    @Override public void render(UiDraw d) {
        if (d.mc.thePlayer == null) return;
        int playerId = System.identityHashCode(d.mc.thePlayer);
        if (owner != playerId) {
            owner = playerId;
            selected = -1;
        }
        var inventory = d.mc.thePlayer.inventory;
        ItemStack[] items = inventory.mainInventory;
        int used = 0;
        for (int i = 0; i < 36; i++) if (items[i] != null && items[i].stackSize > 0) used++;
        int color = used == 36 ? 0xFFFF7979 : used >= 32 ? UiTheme.ACCENT : UiTheme.BORDER;
        int mx = CursorTracker.guiX(d.mc), my = CursorTracker.guiY(d.mc);
        int hover = CursorTracker.hasPosition() ? hit(mx, my) : -1;
        var g = new LegacyGuiGraphics(d.mc, screen.width, screen.height);
        d.nineSlice(bounds.x, bounds.y, bounds.w, bounds.h, UiTheme.BG, color);
        d.text("背包", bounds.x + 5, bounds.y + 4, UiTheme.TEXT);
        d.textRight(used + " / 36", bounds.right() - 5, bounds.y + 4, color);
        for (int i = 0; i < 36; i++) {
            int index = (i + 9) % 36;
            int x = bounds.x + 4 + i % 9 * cell;
            int y = bounds.y + 14 + i / 9 * cell + (i >= 27 ? 2 : 0);
            int edge = selected == index ? UiTheme.ACCENT : hover == index ? UiTheme.TEXT :
                    inventory.currentItem == index ? UiTheme.BORDER : 0x80507980;
            d.nineSlice(x, y, cell, cell, hover == index ? UiTheme.HOVER_BG : 0x99071920, edge);
            if (items[index] == null) continue;
            if (cell == 18) {
                g.renderItem(items[index], x + 1, y + 1);
            } else {
                GL11.glPushMatrix();
                try {
                    GL11.glTranslatef(x + 1, y + 1, 0);
                    GL11.glScalef(0.75f, 0.75f, 1);
                    g.renderItem(items[index], 0, 0);
                } finally {
                    GL11.glPopMatrix();
                }
            }
        }
        if (hover >= 0 && items[hover] != null) g.renderTooltip(items[hover], mx, my);
    }
}
