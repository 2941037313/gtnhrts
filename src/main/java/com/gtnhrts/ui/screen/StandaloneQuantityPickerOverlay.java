package com.gtnhrts.ui.screen;

import com.gtnhrts.recipe.ItemKey;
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
 * Lightweight standalone modal Quantity Picker rendered directly on top of NEI ({@code GuiRecipe})
 * or any open GUI without opening the full {@link LiquidCommanderScreen} or closing the underlying container.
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

    public void open(ItemKey key, ItemStack stack, String pinnedMachineId) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.currentScreen == null || key == null) return;
        this.ownerScreen = mc.currentScreen;
        this.overlays.openQuantityPicker(this.ui, key, stack, pinnedMachineId, null);
    }

    public void close() {
        this.overlays.close(this.ui);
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
            LiquidGlassRenderer.renderThemeWave(vw, vh);
        } finally {
            UiScaleFrame.end();
        }
        if (!overlays.isOpen()) {
            ownerScreen = null;
        }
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
            overlays.scroll(wheel);
            if (!overlays.isQuantityPickerOpen()) {
                ui.handleMouseWheel(vmx, vmy, wheel);
            }
        }
        if (btn >= 0) {
            if (pressed) {
                ui.handleMouseClicked(vmx, vmy, btn);
            } else {
                ui.handleMouseReleased();
            }
        } else if (Mouse.isButtonDown(0)) {
            ui.handleMouseDragged(vmx);
        }
        if (!overlays.isOpen()) {
            ownerScreen = null;
        }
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
     * Direct keyboard entrypoint used by {@link com.gtnhrts.nei.NeiBridge} because GTNH NEI's
     * {@code GuiContainer.handleKeyboardInput()} does not call {@code super.handleKeyboardInput()}.
     * Deduplicates against {@link Keyboard#getEventNanoseconds()} so a single physical keystroke
     * is never processed twice even on non-NEI containers.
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
        overlays.handleKeyTyped(ui, ch, code, toastConsumer);
        if (!overlays.isOpen()) {
            ownerScreen = null;
        }
        return true;
    }
}
