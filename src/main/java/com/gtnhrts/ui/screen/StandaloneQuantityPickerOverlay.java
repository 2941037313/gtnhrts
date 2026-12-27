package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.UiScaleFrame;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.item.ItemStack;
import net.minecraftforge.client.event.GuiScreenEvent;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import java.util.function.Consumer;

/**
 * 直接叠加渲染在 NEI（{@code GuiRecipe}）或任意已打开容器界面最上方的轻量级独立数量选择模态窗，
 * 无需打开完整的 {@link LiquidCommanderScreen}，也不会关闭底层容器界面。
 */
public final class StandaloneQuantityPickerOverlay {
    private static final StandaloneQuantityPickerOverlay INSTANCE = new StandaloneQuantityPickerOverlay();

    private final LiquidWidgets ui = new LiquidWidgets();
    private final LiquidOverlays overlays = new LiquidOverlays();
    private GuiScreen ownerScreen;
    private long lastKeyEventNanos = Long.MIN_VALUE;

    private final Consumer<String> toastConsumer = new Consumer<String>() {
        @Override
        public void accept(String msg) {
            if (msg != null && !msg.isEmpty()) {
                Builder3DHud.GlobalToastBus.postWithMeta(msg, "ok", true);
            }
        }
    };

    private StandaloneQuantityPickerOverlay() {}


    public static StandaloneQuantityPickerOverlay get() {
        return INSTANCE;
    }

    public static boolean isOpen() {
        Minecraft mc = null;
        try { mc = Minecraft.getMinecraft(); } catch (Throwable ignored) {}
        if (mc == null || mc.currentScreen == null) return false;
        return INSTANCE.overlays.isOpen() && INSTANCE.ownerScreen == mc.currentScreen;
    }

    public void open(ItemKey key, ItemStack stack, String recipePin) {
        open(key, stack, recipePin, 0);
    }

    public void open(ItemKey key, ItemStack stack, String recipePin, int initialQuantity) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.currentScreen == null || key == null) return;
        this.ownerScreen = mc.currentScreen;
        this.overlays.openQuantityPicker(this.ui, key, stack, recipePin, null);
        this.overlays.prefillQuantity(initialQuantity);
    }

    public int[] avoidRect(GuiScreen owner) {
        return ownerScreen == owner && overlays.isOpen() ? overlays.avoidRect(owner) : null;
    }

    public void close() {
        this.overlays.close(this.ui);
        this.overlays.dispose();
        this.ui.releaseImeFocus();
        this.ownerScreen = null;
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onDrawScreenPost(GuiScreenEvent.DrawScreenEvent.Post event) {
        if (!overlays.isOpen()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || event == null || event.gui == null || event.gui != ownerScreen) {
            close();
            return;
        }
        UiScaleFrame.begin(mc);
        try {
            int vw = UiScaleFrame.widthInt();
            int vh = UiScaleFrame.heightInt();
            int vmx = UiScaleFrame.fromMcGuiX(event.mouseX, event.gui.width);
            int vmy = UiScaleFrame.fromMcGuiY(event.mouseY, event.gui.height);
            ui.beginFrame();
            overlays.render(mc.fontRenderer, ui, vw, vh, vmx, vmy, toastConsumer);
            ui.renderPopups(vw, vh, vmx, vmy);
            ui.renderDeferredTooltip(vw, vh);
            LiquidGlassRenderer.renderThemeWave(vw, vh);
        } finally {
            UiScaleFrame.end();
        }
        if (!overlays.isOpen()) close();
    }

    public boolean handleGuiMouseInput(GuiScreen gui) {
        if (!overlays.isOpen()) return false;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || gui == null || gui != ownerScreen) {
            close();
            return false;
        }
        UiScaleFrame.update(mc);
        int vmx = (int) Math.round(Mouse.getEventX() / UiScaleFrame.dpr());
        int vmy = (int) Math.round((Math.max(1, mc.displayHeight) - Mouse.getEventY()) / UiScaleFrame.dpr());
        int btn = Mouse.getEventButton();
        boolean pressed = Mouse.getEventButtonState();
        int wheel = Mouse.getEventDWheel();
        if (wheel != 0) {
            overlays.scrollAt(vmx, vmy, wheel);
            if (!overlays.isQuantityPickerOpen()) {
                ui.handleMouseWheel(vmx, vmy, wheel);
            }
        }
        if (btn >= 0) {
            if (pressed) {
                overlays.click(ui, vmx, vmy, btn);
            } else {
                overlays.release(vmx, vmy, btn);
                ui.handleMouseReleased();
            }
        } else if (Mouse.isButtonDown(0)) {
            if (!overlays.drag(vmx, vmy, 0, 0)) ui.handleMouseDragged(vmx);
        }
        if (!overlays.isOpen()) close();
        return true;
    }

    public boolean handleGuiKeyboardInput(GuiScreen gui) {
        if (!overlays.isOpen()) return false;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || gui == null || gui != ownerScreen) {
            close();
            return false;
        }
        int code = Keyboard.getEventKey();
        char ch = Keyboard.getEventCharacter();
        boolean pressed = Keyboard.getEventKeyState()
                || (code == Keyboard.KEY_NONE && Character.isDefined(ch) && ch != '\0');
        if (pressed) {
            handleKeyTyped(ch, code);
        }
        return true;
    }

    /**
     * 供 {@link com.gtnhrts.compat.nei.NeiBridge} 直接调用的键盘输入入口（因为 GTNH NEI 的
     * {@code GuiContainer.handleKeyboardInput()} 不会回调 {@code super.handleKeyboardInput()}）。
     * 内部基于 {@link Keyboard#getEventNanoseconds()} 去重，确保即便在非 NEI 容器中单次物理按键也绝不会被重复处理两次。
     */
    public boolean handleKeyTyped(char ch, int code) {
        if (!overlays.isOpen()) return false;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.currentScreen == null || mc.currentScreen != ownerScreen) {
            close();
            return false;
        }
        try {
            if (Keyboard.isCreated()) {
                long nanos = Keyboard.getEventNanoseconds();
                if (nanos != 0L && nanos == lastKeyEventNanos) {
                    return true;
                }
                lastKeyEventNanos = nanos;
            }
        } catch (Throwable ignored) {}
        return handleKeyTyped(ch, code, GuiScreen.isShiftKeyDown(), GuiScreen.isCtrlKeyDown());
    }

    public boolean handleKeyTyped(char ch, int code, boolean shift, boolean ctrl) {
        if (!isOpen()) return false;
        overlays.handleKeyTyped(ui, ch, code, shift, ctrl, toastConsumer);
        if (!overlays.isOpen()) close();
        return true;
    }
}
