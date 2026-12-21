package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.RegionDrawDraft;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.building.projection.AreaBoxSelection;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.client.AutoInputGuard;
import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.world.BlockPos3;

import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.InputEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiIngameMenu;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;
import net.minecraftforge.client.event.GuiOpenEvent;
import net.minecraftforge.client.event.MouseEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import org.lwjgl.input.Keyboard;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 临时接管世界内的点选，保留原版的行走、视角和准星。由 ClientEventRegistrar 注册。 */
public final class WorldBinding {
    private static final WorldBinding INSTANCE = new WorldBinding();

    private BindingSelection selection;
    private LiquidCommanderScreen source;
    private World world;
    private EntityPlayer player;
    private int dimension;
    private String error = "";

    private WorldBinding() {}

    public static WorldBinding get() { return INSTANCE; }

    /** 与 3D 工具共用选区渲染。准星只预览终点，不修改需要按 Enter 确认的草稿。 */
    public record Preview(RegionDrawDraft draft, AreaBoxSelection area, BlockPos3 hover) {}

    public Preview preview(Minecraft mc) {
        if (mc.currentScreen != null || !valid(mc)) return null;
        var io = selection.draft.machineIo;
        BlockPos3 hover = selection.area.isReady() || (io != null && io.ready())
                ? null : RtsUiApi.world().getLookedBlockPos();
        return new Preview(selection.draft, selection.area, hover);
    }

    private boolean busy() {
        return AutoInputGuard.watchLocked || TaskManager.get().isAutoControlActive()
                || ClientRtsController.get().isEnabled();
    }

    void begin(LiquidCommanderScreen screen) {
        Minecraft mc = Minecraft.getMinecraft();
        RegionDrawDraft draft = RegionDrawDraft.getActive();
        if (draft == null) return;
        if (mc.thePlayer == null || mc.theWorld == null || busy()) {
            RegionDrawDraft.clear();
            screen.bindingFinished(false, AutoInputGuard.watchLocked
                    ? zhEn("请先按 Ctrl+Shift+U 解除视角锁定", "Press Ctrl+Shift+U to unlock the camera")
                    : zhEn("请先暂停自动化再绑定", "Pause automation before binding") + " [" + RtsKeyHandler.stopAllKeyLabel() + "]");
            return;
        }
        source = screen;
        world = mc.theWorld;
        player = mc.thePlayer;
        dimension = player.dimension;
        selection = new BindingSelection(draft);
        mc.displayGuiScreen(null);
        if (mc.currentScreen != null) discard();
    }

    private boolean valid(Minecraft mc) {
        return selection != null && selection.current() && mc.theWorld == world && mc.thePlayer == player
                && player.dimension == dimension && player.isEntityAlive() && !busy();
    }

    private void discard() {
        if (selection != null) selection.cancel();
        selection = null;
        world = null;
        player = null;
        source = null;
        error = "";
    }

    private void finish(Minecraft mc, boolean saved, String message) {
        LiquidCommanderScreen screen = source;
        discard();
        screen.bindingFinished(saved, message);
        mc.displayGuiScreen(screen);
    }

    @SubscribeEvent
    public void onTick(TickEvent.ClientTickEvent event) {
        if (selection == null || event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.currentScreen != null || !valid(mc)) discard();
    }

    @SubscribeEvent
    public void onGuiOpen(GuiOpenEvent event) {
        if (selection == null || event.gui == null) return;
        // 1.7.10 在 fireKeyInput 前先打开暂停菜单，Esc 由同一轮键盘回调处理。
        if (event.gui instanceof GuiIngameMenu && Keyboard.getEventKey() == Keyboard.KEY_ESCAPE
                && Keyboard.getEventKeyState()) return;
        discard();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onMouse(MouseEvent event) {
        if (selection == null) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.currentScreen != null) return;
        boolean wheel = event.dwheel != 0 && selection.draft.machineIo != null;
        if (!wheel && event.button != 0 && event.button != 1) return;
        // Forge 在更新原版按键状态前派发。按下和松开都拦截，长按只选一次。
        event.setCanceled(true);
        if (!valid(mc) || !mc.inGameHasFocus) return;
        if (wheel) {
            selection.cyclePort(event.dwheel);
            error = "";
        } else if (event.buttonstate) {
            error = "";
            if (event.button == 1) selection.undo();
            else {
                UiActionResult result = selection.pick(RtsUiApi.world().getLookedBlockPos());
                if (!result.ok) error = result.message;
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onKey(InputEvent.KeyInputEvent event) {
        if (selection == null || !Keyboard.getEventKeyState() || Keyboard.isRepeatEvent()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (!valid(mc)) {
            discard();
            return;
        }
        int key = Keyboard.getEventKey();
        if (key == Keyboard.KEY_ESCAPE && (mc.currentScreen == null || mc.currentScreen instanceof GuiIngameMenu)) {
            mc.getSoundHandler().resumeSounds();
            finish(mc, false, zhEn("已取消绑定", "Binding cancelled"));
        } else if (mc.currentScreen == null && (key == Keyboard.KEY_RETURN || key == Keyboard.KEY_NUMPADENTER)) {
            UiActionResult result = selection.save();
            if (result.ok) finish(mc, true, result.message);
            else error = result.message;
        }
    }

    @SubscribeEvent
    public void onOverlay(RenderGameOverlayEvent.Post event) {
        if (selection == null || event.type != RenderGameOverlayEvent.ElementType.ALL) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.currentScreen != null || !valid(mc)) return;
        FontRenderer font = mc.fontRenderer;
        int center = event.resolution.getScaledWidth() / 2;
        int width = Math.min(440, center * 2 - 20);
        int y = event.resolution.getScaledHeight() / 2 + 15;
        String help = zhEn("左键选择   右键撤回   Enter 保存   Esc 取消", "LMB pick   RMB undo   Enter save   Esc cancel");
        if (selection.draft.machineIo != null) help += zhEn("   滚轮换点", "   Wheel switch");
        String prompt = selection.prompt();
        String label = font.trimStringToWidth(selection.draft.label, Math.max(0, width - font.getStringWidth(prompt) - 18));
        String[] lines = { label.isEmpty() ? prompt : label + "  ·  " + prompt, selection.positions(), help, error };
        int count = error.isEmpty() ? 3 : 4;
        int row = font.FONT_HEIGHT + 3;
        Gui.drawRect(center - width / 2 - 4, y - 4, center + width / 2 + 4, y + row * count + 1, 0xB0121922);
        for (int i = 0; i < count; i++) {
            String line = font.trimStringToWidth(lines[i], width);
            int color = i == 3 ? 0xFFFF867A : i == 1 ? 0xFF94D6FF : 0xFFFFFFFF;
            font.drawStringWithShadow(line, center - font.getStringWidth(line) / 2, y + i * row, color);
        }
    }
}
