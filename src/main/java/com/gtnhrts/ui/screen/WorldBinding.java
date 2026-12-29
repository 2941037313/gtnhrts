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
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.world.BlockPos3;

import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.InputEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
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
    private boolean fromBuilder;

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
            var result = pick(Minecraft.getMinecraft(), pos);
            if (!result.ok || unified == null) return result.message;
        }
        return unified.summaryLine();
    }

    private UiActionResult pick(Minecraft mc, BlockPos3 pos) {
        var draft = unified;
        var result = draft.pick(mc.theWorld, pos);
        if (result.ok && draft.openOnPick()) finish(mc, true, result.message);
        return result;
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
        if (!worldView(mc) || selection == null || !valid(mc)) return null;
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
        if (!worldView(mc)) return null;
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

    /** 直接从任一设置面板进入，两种视角切换时保留同一个选区。 */
    String beginFlightZone(UnifiedBindDraft draft, boolean above) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null || mc.theWorld == null) return zhEn("进入世界后可框选", "Join a world first");
        if (AutoInputGuard.watchLocked || TaskManager.get().isAutoControlActive() || active())
            return zhEn("请先暂停自动化并解除视角锁定", "Pause automation and unlock the camera first");
        if (mc.currentScreen instanceof LiquidCommanderScreen screen) {
            beginUnified(screen, draft);
            if (unified == draft && above) toggleView();
        } else if (mc.currentScreen instanceof BuilderScreen builder) {
            var hud = builder.getBuilder3dHud();
            hud.closeSettings();
            fromBuilder = overhead = true;
            world = mc.theWorld;
            player = mc.thePlayer;
            dimension = player.dimension;
            unified = draft;
            hud.selectTool(Builder3DHud.Tool.REGION);
            if (!above) toggleView();
        } else return zhEn("请在指挥台中框选", "Open the commander first");
        return "";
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
        fromBuilder = false;
        world = null;
        player = null;
        source = null;
        error = "";
    }

    private void finish(Minecraft mc, boolean saved, String message) {
        LiquidCommanderScreen screen = source;
        boolean closeCamera = overhead;
        boolean zone = unified != null && unified.flightZone();
        boolean reopenBuilder = fromBuilder;
        discard();
        if (reopenBuilder) {
            if (!closeCamera) ClientRtsController.get().setLocalCameraEnabled(true, false);
            if (mc.currentScreen instanceof BuilderScreen builder) builder.getBuilder3dHud().returnToFlightZones(message);
            return;
        }
        if (closeCamera) ClientRtsController.get().setLocalCameraEnabled(false, false);
        if (screen != null) {
            if (zone) screen.returnToFlightZones(message);
            else screen.bindingFinished(saved, message);
            mc.displayGuiScreen(screen);
        }
    }

    @SubscribeEvent
    public void onTick(TickEvent.ClientTickEvent event) {
        if (!active() || event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (!valid(mc) || (overhead ? !(mc.currentScreen instanceof BuilderScreen) : !worldView(mc))) discard();
    }

    @SubscribeEvent
    public void onGuiOpen(GuiOpenEvent event) {
        if (!active() || event.gui == null || event.gui instanceof HeightScreen || overhead && event.gui instanceof BuilderScreen) return;
        // 1.7.10 在 fireKeyInput 前先打开暂停菜单，Esc 由同一轮键盘回调处理。
        if (event.gui instanceof GuiIngameMenu && Keyboard.getEventKey() == Keyboard.KEY_ESCAPE
                && Keyboard.getEventKeyState()) return;
        discard();
    }

    static boolean altHeld() {
        return Keyboard.isKeyDown(Keyboard.KEY_LMENU) || Keyboard.isKeyDown(Keyboard.KEY_RMENU);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onMouse(MouseEvent event) {
        if (!active()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.currentScreen != null) return;
        if (event.button == 2 && heightBox() != null) {
            event.setCanceled(true);
            if (event.buttonstate && valid(mc) && mc.inGameHasFocus) mc.displayGuiScreen(new HeightScreen());
            return;
        }
        if (event.dwheel != 0 && heightBox() != null) {
            event.setCanceled(true);
            if (valid(mc) && mc.inGameHasFocus) scrollHeight(event.dwheel);
            return;
        }
        if (unified != null) {
            boolean wheel = event.dwheel != 0;
            if (!wheel && event.button != 0 && event.button != 1) return;
            event.setCanceled(true);
            if (!valid(mc) || !mc.inGameHasFocus) return;
            if (wheel) {
                if (unified.availableModes().size() < 2) return;
                unified.cycleWheel(event.dwheel);
                error = "";
            } else if (event.buttonstate) {
                error = "";
                if (event.button == 1) unified.undo();
                else {
                    UiActionResult result = pick(mc, RtsUiApi.world().getLookedBlockPos());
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
        UiScaleFrame.begin(mc);
        try {
            BindingHud.draw(unified, selection, error, event.resolution.getScaledHeight());
        } finally {
            UiScaleFrame.end();
        }
    }

    private boolean worldView(Minecraft mc) {
        return mc.currentScreen == null || mc.currentScreen instanceof HeightScreen;
    }

    private AreaBoxSelection heightBox() {
        var box = unified != null ? unified.area : selection == null || selection.draft.machineIo != null
                || selection.draft.kind == RegionDrawDraft.TargetKind.CROP_FARM ? null : selection.area;
        return box != null && box.isReady() ? box : null;
    }

    private void scrollHeight(int raw) {
        double step = AreaBoxSelection.normalizeWheelScrollNotches(raw);
        boolean bottom = net.minecraft.client.gui.GuiScreen.isShiftKeyDown();
        if (unified != null) unified.scrollHeight(step, bottom, altHeld());
        else selection.area.adjustHeightFromScroll(step, bottom, altHeld());
        error = "";
    }

    /** A focused screen keeps number keys away from the hotbar while the world preview stays live. */
    private final class HeightScreen extends net.minecraft.client.gui.GuiScreen {
        private net.minecraft.client.gui.GuiTextField field;
        private int original, floor;

        @Override public boolean doesGuiPauseGame() { return false; }

        @Override public void initGui() {
            if (heightBox() == null) return;
            if (field == null) {
                original = value();
                floor = heightBox().getMinY();
            }
            field = new net.minecraft.client.gui.GuiTextField(fontRendererObj, width / 2 - 32, height * 3 / 4, 64, 18);
            field.setText(String.valueOf(value()));
            field.setFocused(true);
            field.setSelectionPos(0);
        }

        private int value() { return unified == null ? selection.area.getHeight() : unified.height(); }

        private void apply(String text) {
            if (unified == null) selection.area.setHeight(text);
            else unified.setHeight(text);
        }

        @Override public void updateScreen() {
            if (!active() || !valid(mc) || heightBox() == null) mc.displayGuiScreen(null);
            else field.updateCursorCounter();
        }

        @Override public void handleMouseInput() {
            super.handleMouseInput();
            int wheel = org.lwjgl.input.Mouse.getEventDWheel();
            if (wheel != 0 && heightBox() != null) {
                scrollHeight(wheel);
                field.setText(String.valueOf(value()));
                field.setSelectionPos(0);
            }
        }

        @Override protected void keyTyped(char c, int key) {
            if (heightBox() == null) return;
            if (key == Keyboard.KEY_ESCAPE || key == Keyboard.KEY_RETURN || key == Keyboard.KEY_NUMPADENTER) {
                if (key == Keyboard.KEY_ESCAPE) {
                    // Restore the floor as well when Shift+wheel was used in the editor.
                    var box = heightBox();
                    int delta = floor - box.getMinY();
                    if (delta > 0) apply("256");
                    if (unified == null) box.adjustHeight(delta, true);
                    else if (delta != 0) unified.scrollHeight(delta, true, false);
                    apply(String.valueOf(original));
                } else if (AreaBoxSelection.parseHeight(field.getText()) == 0) return;
                mc.displayGuiScreen(null);
                return;
            }
            if (field.textboxKeyTyped(c, key)) apply(field.getText());
        }

        @Override public void drawScreen(int x, int y, float partial) {
            if (field == null || heightBox() == null) return;
            int cy = height * 3 / 4;
            drawRect(width / 2 - 98, cy - 18, width / 2 + 98, cy + 36, 0xDA101820);
            drawCenteredString(fontRendererObj, zhEn("高度 ", "Height ") + value() + "   Y "
                    + heightBox().getMinY() + " – " + heightBox().getMaxY(), width / 2, cy - 13, 0xffffff);
            field.drawTextBox();
            drawCenteredString(fontRendererObj, zhEn("Enter 应用 · Esc 还原", "Enter apply · Esc restore"),
                    width / 2, cy + 23, 0xffffff);
        }
    }
}
