package com.gtnhrts.compat;

import com.gtnhrts.client.RtsI18n;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraftforge.client.event.GuiScreenEvent;
import org.lwjgl.opengl.GL11;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;

/** LP 直接把枚举名写进按钮。仅在补给界面翻译显示文字，不改模块模式或网络包。 */
public final class LpSupplierLabels {
    private static final String SUPPLIER = "logisticspipes.gui.GuiSupplierPipe";
    private static final Map<String, String> LABELS = Map.of(
            "Partial", "部分补货", "Full", "整批补齐", "Bulk50", "半量补货",
            "Bulk100", "用完再补", "Infinite", "持续补货",
            "Limited", "限量", "Unlimited", "不限量", "Set", "设");
    private static final Map<String, String> HELP = Map.of(
            "半量补货", "库存剩一半或更少时补货。设 16 个，剩 8 个就补。",
            "用完再补", "库存用完后才请求补货。",
            "部分补货", "低于目标就补货，货源不足时先送现有的。",
            "整批补齐", "低于目标就请求补货，能一次补齐时才发货。",
            "持续补货", "持续请求指定物品，直到没有可用空间。");

    private WeakReference<GuiScreen> screen = new WeakReference<>(null);
    private WeakReference<List<?>> buttons = new WeakReference<>(null);

    @SubscribeEvent
    public void init(GuiScreenEvent.InitGuiEvent.Post event) {
        if (!SUPPLIER.equals(event.gui.getClass().getName())) return;
        screen = new WeakReference<>(event.gui);
        buttons = new WeakReference<>(event.buttonList);
    }

    static String label(int id, String text) {
        if (text == null || id < 0 || id > 10) return text;
        if (id == 0 && HELP.containsKey(LABELS.getOrDefault(text, text))) return LABELS.getOrDefault(text, text);
        if (id == 1 && ("Limited".equals(text) || "Unlimited".equals(text))) return LABELS.get(text);
        return id >= 2 && "Set".equals(text) ? LABELS.get(text) : text;
    }

    @SubscribeEvent
    public void beforeDraw(GuiScreenEvent.DrawScreenEvent.Pre event) {
        if (event.gui != screen.get() || !RtsI18n.isChinese()) return;
        List<?> list = buttons.get();
        if (list == null) return;
        // 点击和服务端同步都可能恢复枚举名，下一帧绘制前重新核对。
        for (Object entry : list) {
            if (entry instanceof GuiButton b) b.displayString = label(b.id, b.displayString);
        }
    }

    @SubscribeEvent
    public void afterDraw(GuiScreenEvent.DrawScreenEvent.Post event) {
        if (event.gui != screen.get() || !RtsI18n.isChinese()) return;
        List<?> list = buttons.get();
        if (list == null) return;
        for (Object entry : list) {
            if (!(entry instanceof GuiButton b) || b.id != 0 || !b.visible || b.displayString == null) continue;
            if (event.mouseX < b.xPosition || event.mouseX >= b.xPosition + b.width
                    || event.mouseY < b.yPosition || event.mouseY >= b.yPosition + b.height) continue;
            String hint = HELP.get(b.displayString);
            if (hint == null) return;
            var font = Minecraft.getMinecraft().fontRenderer;
            int width = font.getStringWidth(hint);
            int x = Math.max(5, Math.min(event.mouseX + 10, event.gui.width - width - 5));
            int y = b.yPosition > 21 ? b.yPosition - 17 : b.yPosition + b.height + 5;
            GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_COLOR_BUFFER_BIT);
            try {
                GL11.glDisable(GL11.GL_DEPTH_TEST);
                GL11.glDisable(GL11.GL_LIGHTING);
                Gui.drawRect(x - 4, y - 3, x + width + 4, y + font.FONT_HEIGHT + 3, 0xF0100010);
                font.drawStringWithShadow(hint, x, y, 0xFFFFFF);
            } finally {
                GL11.glPopAttrib();
            }
            return;
        }
    }
}
