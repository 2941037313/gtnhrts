package com.gtnhrts.ui.island;

import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.screen.LiquidWidgets;
import com.gtnhrts.ui.screen.SlotBadge;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.util.Arrays;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Read the player's own inventory, never the suppressed container's slot numbering. */
final class TaskInventory {
    static final int MIN_PITCH = 14;
    static final int MIN_HEIGHT = 4 * MIN_PITCH + 12;
    private static final int SMALL_PITCH = 11;
    static final int SMALL_HEIGHT = 4 * SMALL_PITCH + 12;
    static final int MAX_HEIGHT = 4 * 26 + 12;
    private final ItemStack[] previous = new ItemStack[36];
    private final long[] changedUntil = new long[36];
    private boolean sampled;
    private int sampledTick;
    private int occupied;
    private int pitch;
    private boolean production;
    static final int KEYS = 14;
    private final String[] amounts = new String[36];

    private static String amount(ItemStack stack) {
        if (stack == null) return "";
        var fluid = com.gtnhrts.production.recipe.ItemKeyAdapter.getContainedFluid(stack);
        if (fluid != null && fluid.amount > 0)
            return (long) fluid.amount * stack.stackSize + "L";
        return stack.stackSize > 1 ? Integer.toString(stack.stackSize) : "";
    }

    static int inventoryIndex(int cell) { return cell < 27 ? cell + 9 : cell - 27; }

    int fit(double width, double available) {
        production = false;
        int label = width >= 320 ? 96 : width >= 225 ? 61 : 36;
        pitch = Math.min(26, (int) Math.min((width - label - 16) / 9, (available - 12) / 4));
        if (pitch < MIN_PITCH) pitch = 0;
        return pitch > 0 ? pitch * 4 + 12 : 0;
    }

    int fitProduction(double width, double available) {
        int normal = fit(width, available);
        if (width >= 285) normal = 0;
        production = true;
        if (normal > 0) return normal;
        pitch = (int) Math.min(26, Math.min((width - 58) / 9, (available - 12) / 4));
        if (pitch < SMALL_PITCH) pitch = 0;
        return pitch > 0 ? pitch * 4 + 12 : 0;
    }

    void reset() {
        if (!sampled) return;
        Arrays.fill(previous, null);
        Arrays.fill(changedUntil, 0);
        sampled = false;
    }

    private void sample(ItemStack[] bag, int tick, long now) {
        if (sampled && tick == sampledTick) return;
        sampledTick = tick;
        occupied = 0;
        for (int i = 0; i < 36; i++) {
            if (bag[i] != null) occupied++;
            if (ItemStack.areItemStacksEqual(previous[i], bag[i])) continue;
            if (sampled) changedUntil[i] = now + 850_000_000L;
            previous[i] = ItemStack.copyItemStack(bag[i]);
            amounts[i] = amount(bag[i]);
        }
        sampled = true;
    }

    void draw(RtsTheme.Palette p, double left, double top, double width) {
        var mc = Minecraft.getMinecraft();
        if (pitch == 0 || mc == null || mc.thePlayer == null) return;
        var inv = mc.thePlayer.inventory;
        long now = System.nanoTime();
        sample(inv.mainInventory, mc.thePlayer.ticksExisted, now);
        int start = (int) Math.round(left + width - 8) - 9 * pitch, y = (int) Math.round(top) + 4;
        int x = (int) Math.round(left) + 10, room = start - x - 4;
        var font = RtsTrueTypeFont.bold(10.5f);
        var small = RtsTrueTypeFont.regular(10);
        CommanderSkin.divider(p, left + 10, top, width - 20, true);
        font.draw(font.trim(zhEn("背包", "Inventory"), room), x, y, p.ink);
        small.draw(small.trim(occupied + "/36", room), x, y + 14, p.muted);
        ItemStack cursor = inv.getItemStack();
        if (cursor != null) {
            int cy = y + 2 * pitch + 2;
            if (room >= pitch + 37) small.draw(zhEn("光标", "Held"), x + pitch + 3, cy + (pitch - small.height()) / 2, p.muted);
            drawSlot(mc, p, cursor, x, cy, false, true, amount(cursor));
        }
        if (room >= (production ? 32 : 45)) {
            small.draw(small.trim(zhEn("快捷栏", "Hotbar"), room), x, y + 3 * pitch + 4 + (pitch - small.height()) / 2, p.muted);
        }
        for (int i = 0; i < 36; i++) {
            int index = inventoryIndex(i);
            drawSlot(mc, p, inv.mainInventory[index], start + i % 9 * pitch,
                    y + i / 9 * pitch + (i >= 27 ? 4 : 0), index == inv.currentItem, changedUntil[index] > now, amounts[index]);
        }
    }

    private void drawSlot(Minecraft mc, RtsTheme.Palette p, ItemStack stack, int x, int y, boolean selected, boolean changed, String amount) {
        CommanderSkin.backpackSlot(p, x + 1, y + 1, pitch - 2, pitch - 2, false, selected, false);
        if (stack != null) {
            LiquidWidgets.drawItemStack(mc, mc.fontRenderer, stack, x + 2, y + 2, pitch - 4);
            if (production && !amount.isEmpty()) SlotBadge.draw(amount, x, y, pitch);
            else if (stack.stackSize > 1) SlotBadge.draw(Integer.toString(stack.stackSize), x, y, pitch);
        }
        if (changed) LiquidGlassRenderer.drawRoundedOutline(x, y, pitch, pitch, 3, 1.5f, production ? p.trmAccentText() : p.trmOk());
    }
}
