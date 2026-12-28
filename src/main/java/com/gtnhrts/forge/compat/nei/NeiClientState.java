package com.gtnhrts.forge.compat.nei;

import com.gtnhrts.rts.ui.compat.nei.NeiBridge;
import com.gtnhrts.rts.ui.compat.nei.NeiInputPolicy;
import java.lang.reflect.Method;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

/**
 * Optional read-only sampler for the NEI input state, used by P116's {@link NeiInputPolicy}.
 * Only called when the bridge reports a supported NEI. Reflection failures degrade to "NEI not
 * claiming input" and never crash. This sampler is not wired by P116 (host wiring is owned by
 * P014/P107); pointer position and IME composition require host signals that NEI does not expose.
 */
public final class NeiClientState {
    private final NeiBridge bridge;
    private Class<?> layoutManager;
    private Method getInputFocused;

    public NeiClientState(NeiBridge bridge) {
        this.bridge = bridge;
    }

    public NeiInputPolicy.Focus snapshot() {
        if (bridge == null || !bridge.available()) {
            return NeiInputPolicy.Focus.none();
        }
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null) {
                return NeiInputPolicy.Focus.none();
            }
            GuiScreen screen = mc.currentScreen;
            String screenName = screen == null ? "" : screen.getClass().getName();
            boolean recipePage = screenName.startsWith("codechicken.nei.recipe.GuiRecipe")
                    || screenName.equals("codechicken.nei.recipe.GuiCraftingRecipe")
                    || screenName.equals("codechicken.nei.recipe.GuiUsageRecipe");
            Object focused = focusedWidget();
            String focusedName = focused == null ? "" : focused.getClass().getName();
            boolean searchFocused = focused != null && focusedName.contains("SearchField");
            boolean neiScreenOpen = recipePage || searchFocused || screenName.startsWith("codechicken.nei.");
            if (!neiScreenOpen) {
                return new NeiInputPolicy.Focus(true, false, false, false, false, false);
            }
            // Pointer-over-NEI and real IME composition are not exposed by this optional sampler;
            // a host that knows them must pass its own richer Focus snapshot.
            return new NeiInputPolicy.Focus(true, true, searchFocused, recipePage, false, false);
        } catch (Throwable failure) {
            return NeiInputPolicy.Focus.none();
        }
    }

    private Object focusedWidget() {
        try {
            if (layoutManager == null) {
                layoutManager = Class.forName("codechicken.nei.LayoutManager", false,
                        getClass().getClassLoader());
                getInputFocused = layoutManager.getMethod("getInputFocused");
            }
            return getInputFocused == null ? null : getInputFocused.invoke(null);
        } catch (Throwable failure) {
            return null;
        }
    }
}
