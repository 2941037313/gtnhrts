package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.RegionDrawDraft;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.api.ui.UnifiedBindDraft;
import com.gtnhrts.building.projection.AreaBoxSelection;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen;
import com.gtnhrts.client.AutoInputGuard;
import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.world.BlockPos3;

import java.util.List;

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
    private UnifiedBindDraft unified;
    private boolean overhead;

    UnifiedBindDraft overheadDraft() { return overhead ? unified : null; }

    private void toggleView() {
        if (unified == null) return;
        overhead = !overhead;
        if (overhead) BuilderScreen.setPendingInitialTool(Builder3DHud.Tool.REGION);
        ClientRtsController.get().setLocalCameraEnabled(overhead, false);
        if (!overhead) {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc.currentScreen instanceof BuilderScreen) mc.displayGuiScreen(null);
            mc.setIngameFocus();
        }
    }

    String pickFromAbove(BlockPos3 pos, boolean undo) {
        if (unified == null || !valid(Minecraft.getMinecraft())) return zhEn("选择已失效", "Selection expired");
        if (undo) unified.undo();
        else {
            var result = unified.pick(Minecraft.getMinecraft().theWorld, pos);
            if (!result.ok) return result.message;
        }
        return unified.summaryLine();
    }

    String finishFromAbove(boolean save) {
        var mc = Minecraft.getMinecraft();
        if (unified == null || !valid(mc)) return zhEn("选择已失效", "Selection expired");
        var result = save ? unified.commit(mc.theWorld) : UiActionResult.ok(zhEn("已取消选择", "Cancelled"));
        if (!result.ok) return result.message;
        finish(mc, save, result.message);
        return "";
    }

    boolean viewKey(int key) {
        if (!overhead || unified == null) return false;
        if (key != Keyboard.KEY_TAB) return false;
        toggleView();
        return true;
    }
    private LiquidCommanderScreen source;
    private World world;
    private EntityPlayer player;
    private int dimension;
    private String error = "";

    private WorldBinding() {}

    public static WorldBinding get() { return INSTANCE; }

    /** 与 3D 工具共用选区渲染。准星只预览终点，不修改需要按 Enter 确认的草稿。 */
    public record Preview(RegionDrawDraft draft, AreaBoxSelection area, BlockPos3 hover) {}

    /** 统一世界内点选（机器/外置 IO/仓储/区域与保护/多方块）的 3D 实时高亮预览。 */
    public record UnifiedPreview(UnifiedBindDraft draft, BlockPos3 hover) {}

    public Preview preview(Minecraft mc) {
        if (mc.currentScreen != null || selection == null || !valid(mc)) return null;
        var io = selection.draft.machineIo;
        BlockPos3 hover = selection.area.isReady() || (io != null && io.ready())
                ? null : RtsUiApi.world().getLookedBlockPos();
        return new Preview(selection.draft, selection.area, hover);
    }

    public UnifiedPreview unifiedPreview(Minecraft mc) {
        if (unified == null || !valid(mc)) return null;
        if (overhead && mc.currentScreen instanceof BuilderScreen builder) {
            var hit = builder.isWorldArea(builder.currentMouseX(), builder.currentMouseY()) ? builder.pickBlockHit() : null;
            var p = hit == null ? null : hit.getBlockPos();
            return new UnifiedPreview(unified, p == null ? null : new BlockPos3(p.getX(), p.getY(), p.getZ()));
        }
        if (mc.currentScreen != null) return null;
        BlockPos3 hover = (unified.context() == UnifiedBindDraft.Context.AREAS && unified.area.isReady())
                ? null : RtsUiApi.world().getLookedBlockPos();
        return new UnifiedPreview(unified, hover);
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
        discard();
        source = screen;
        world = mc.theWorld;
        player = mc.thePlayer;
        dimension = player.dimension;
        selection = new BindingSelection(draft);
        mc.displayGuiScreen(null);
        if (mc.currentScreen != null) discard();
    }

    void beginUnified(LiquidCommanderScreen screen, UnifiedBindDraft draft) {
        if (draft == null) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null || mc.theWorld == null || busy()) {
            screen.bindingFinished(false, AutoInputGuard.watchLocked
                    ? zhEn("请先按 Ctrl+Shift+U 解除视角锁定", "Press Ctrl+Shift+U to unlock the camera")
                    : zhEn("请先暂停自动化再绑定", "Pause automation before binding") + " [" + RtsKeyHandler.stopAllKeyLabel() + "]");
            return;
        }
        discard();
        RegionDrawDraft.clear();
        source = screen;
        world = mc.theWorld;
        player = mc.thePlayer;
        dimension = player.dimension;
        unified = draft;
        mc.displayGuiScreen(null);
        if (mc.currentScreen != null) discard();
    }

    private boolean active() {
        return selection != null || unified != null;
    }

    private boolean valid(Minecraft mc) {
        boolean draftOk = (selection != null && selection.current()) || unified != null;
        return draftOk && mc.theWorld == world && mc.thePlayer == player
                && player.dimension == dimension && player.isEntityAlive() && (overhead
                ? ClientRtsController.get().isEnabled() && !AutoInputGuard.watchLocked && !TaskManager.get().isAutoControlActive()
                : !busy());
    }

    private void discard() {
        if (selection != null) selection.cancel();
        selection = null;
        unified = null;
        overhead = false;
        world = null;
        player = null;
        source = null;
        error = "";
    }

    private void finish(Minecraft mc, boolean saved, String message) {
        LiquidCommanderScreen screen = source;
        boolean closeCamera = overhead;
        discard();
        if (closeCamera) ClientRtsController.get().setLocalCameraEnabled(false, false);
        if (screen != null) {
            screen.bindingFinished(saved, message);
            mc.displayGuiScreen(screen);
        }
    }

    @SubscribeEvent
    public void onTick(TickEvent.ClientTickEvent event) {
        if (!active() || event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (!valid(mc) || (overhead ? !(mc.currentScreen instanceof BuilderScreen) : mc.currentScreen != null)) discard();
    }

    @SubscribeEvent
    public void onGuiOpen(GuiOpenEvent event) {
        if (!active() || event.gui == null || overhead && event.gui instanceof BuilderScreen) return;
        // 1.7.10 在 fireKeyInput 前先打开暂停菜单，Esc 由同一轮键盘回调处理。
        if (event.gui instanceof GuiIngameMenu && Keyboard.getEventKey() == Keyboard.KEY_ESCAPE
                && Keyboard.getEventKeyState()) return;
        discard();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onMouse(MouseEvent event) {
        if (!active()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.currentScreen != null) return;
        if (unified != null) {
            boolean wheel = event.dwheel != 0;
            if (!wheel && event.button != 0 && event.button != 1) return;
            event.setCanceled(true);
            if (!valid(mc) || !mc.inGameHasFocus) return;
            if (wheel) {
                unified.cycleWheel(event.dwheel);
                error = "";
            } else if (event.buttonstate) {
                error = "";
                if (event.button == 1) unified.undo();
                else {
                    UiActionResult result = unified.pick(mc.theWorld, RtsUiApi.world().getLookedBlockPos());
                    if (!result.ok) error = result.message;
                }
            }
            return;
        }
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
        if (!active() || overhead || !Keyboard.getEventKeyState() || Keyboard.isRepeatEvent()) return;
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
            UiActionResult result = unified != null ? unified.commit(mc.theWorld) : selection.save();
            if (result.ok) finish(mc, true, result.message);
            else error = result.message;
        } else if (mc.currentScreen == null && unified != null && key == Keyboard.KEY_TAB) {
            toggleView();
            error = "";
        }
    }

    @SubscribeEvent
    public void onOverlay(RenderGameOverlayEvent.Post event) {
        if (!active() || event.type != RenderGameOverlayEvent.ElementType.ALL) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.currentScreen != null || !valid(mc)) return;
        FontRenderer font = mc.fontRenderer;
        int center = event.resolution.getScaledWidth() / 2;
        int width = Math.min(480, center * 2 - 20);
        int y = event.resolution.getScaledHeight() / 2 + 15;
        if (unified != null) {
            drawUnifiedOverlay(font, center, width, y);
            return;
        }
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

    private void drawUnifiedOverlay(FontRenderer font, int center, int width, int y) {
        List<UnifiedBindDraft.Mode> modes = unified.availableModes();
        UnifiedBindDraft.Mode activeMode = unified.mode();
        int row = font.FONT_HEIGHT + 3;
        boolean hasError = !error.isEmpty();
        int totalRows = 4 + (hasError ? 1 : 0);
        Gui.drawRect(center - width / 2 - 6, y - 5, center + width / 2 + 6, y + row * totalRows + 5, 0xC4101720);
        // 顶部滚轮模式条：高亮当前选中的模式及其对应主题色
        int pillGap = 4;
        int totalPillW = 0;
        int[] pillWs = new int[modes.size()];
        for (int i = 0; i < modes.size(); i++) {
            pillWs[i] = font.getStringWidth(modes.get(i).label()) + 10;
            totalPillW += pillWs[i] + (i > 0 ? pillGap : 0);
        }
        if (totalPillW <= width) {
            int px = center - totalPillW / 2;
            for (int i = 0; i < modes.size(); i++) {
                UnifiedBindDraft.Mode m = modes.get(i);
                boolean sel = m == activeMode;
                int bg = sel ? (0xCC000000 | (m.rgb & 0xFFFFFF)) : 0x55222C3A;
                Gui.drawRect(px, y - 1, px + pillWs[i], y + font.FONT_HEIGHT + 2, bg);
                font.drawStringWithShadow(m.label(), px + 5, y + 1, sel ? 0xFF0A1018 : 0xFFB8C7D9);
                px += pillWs[i] + pillGap;
            }
        } else {
            // 模式较多时（如 9 种区域与保护）只展示当前及左右相邻项
            int idx = Math.max(0, modes.indexOf(activeMode));
            String prev = modes.get(Math.floorMod(idx - 1, modes.size())).label();
            String curr = "[ " + activeMode.label() + " ]";
            String next = modes.get(Math.floorMod(idx + 1, modes.size())).label();
            String strip = prev + "   " + curr + "   " + next;
            int sx = center - font.getStringWidth(strip) / 2;
            int prevW = font.getStringWidth(prev + "   ");
            int currW = font.getStringWidth(curr);
            font.drawStringWithShadow(prev, sx, y + 1, 0xFF8FA3BA);
            Gui.drawRect(sx + prevW - 2, y - 1, sx + prevW + currW + 2, y + font.FONT_HEIGHT + 2,
                    0xCC000000 | (activeMode.rgb & 0xFFFFFF));
            font.drawStringWithShadow(curr, sx + prevW, y + 1, 0xFF0A1018);
            font.drawStringWithShadow(next, sx + prevW + currW + font.getStringWidth("   "), y + 1, 0xFF8FA3BA);
        }

        String help = zhEn("左键选点   右键撤销   滚轮切模式   Enter 保存   Esc 取消",
                "LMB pick   RMB undo   Wheel mode   Enter save   Esc cancel");
        if (unified.selecting()) help = zhEn("左键选点   右键撤销   Enter 确认   Esc 取消", "LMB pick   RMB undo   Enter confirm   Esc cancel");
        help += zhEn("   Tab 俯视", "   Tab overhead");
        String[] lines = { unified.prompt(), unified.summaryLine(), help, error };
        int count = hasError ? 4 : 3;
        for (int i = 0; i < count; i++) {
            String line = font.trimStringToWidth(lines[i], width);
            int color = i == 3 ? 0xFFFF867A : i == 1 ? 0xFF94D6FF : (i == 2 ? 0xFFB5C4D6 : 0xFFFFFFFF);
            font.drawStringWithShadow(line, center - font.getStringWidth(line) / 2, y + (i + 1) * row + 2, color);
        }
    }
}
