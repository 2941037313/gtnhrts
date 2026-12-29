package com.gtnhrts.forge.input;

import com.gtnhrts.rts.automation.input.PhysicalInputPolicy;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.client.settings.KeyBinding;
import org.lwjgl.input.Keyboard;

/**
 * Resolves the player's current Forge key bindings into a neutral {@link PhysicalInputPolicy}.
 *
 * <p>Movement bindings become the only synthetic allow-list. Menu/inventory/chat/drop/hotbar keys
 * are added to the blocked set so a custom binding cannot turn them into movement input, and the
 * live RTS binding codes (commander/build/pause) are always excluded - defaults B/G/P are used only
 * when W7 does not supply the live codes. The snapshot is taken once at install; rebinding while
 * the client is running requires reinstalling the host.</p>
 */
public final class ForgeInputConfig {

    private ForgeInputConfig() {
    }

    /** Default RTS binding codes: key.gtnhrts.commander (B), key.gtnhrts.build (G), key.gtnhrts.pause (P). */
    public static Set<Integer> defaultRtsKeyCodes() {
        return Set.of(Keyboard.KEY_B, Keyboard.KEY_G, Keyboard.KEY_P);
    }

    /**
     * Builds the movement/RTS/blocked policy from the current game settings.
     *
     * @param rtsKeyCodes live key codes of the RTS bindings (Window/commander/build/pause); null or
     *        empty falls back to {@link #defaultRtsKeyCodes()}
     * @throws IllegalArgumentException when no usable movement binding remains
     */
    public static PhysicalInputPolicy resolve(GameSettings settings, Set<Integer> rtsKeyCodes) {
        Objects.requireNonNull(settings, "settings");
        Set<Integer> movement = new LinkedHashSet<>();
        addAll(movement, settings.keyBindForward, settings.keyBindBack, settings.keyBindLeft,
                settings.keyBindRight, settings.keyBindJump, settings.keyBindSneak, settings.keyBindSprint);
        Set<Integer> blocked = new LinkedHashSet<>();
        addAll(blocked, settings.keyBindInventory, settings.keyBindChat, settings.keyBindCommand,
                settings.keyBindPlayerList, settings.keyBindDrop, settings.keyBindPickBlock,
                settings.keyBindScreenshot, settings.keyBindTogglePerspective, settings.keyBindSmoothCamera,
                settings.keyBindAttack, settings.keyBindUseItem);
        if (settings.keyBindsHotbar != null) {
            for (KeyBinding hotbar : settings.keyBindsHotbar) {
                add(blocked, hotbar);
            }
        }
        Set<Integer> rts = rtsKeyCodes == null || rtsKeyCodes.isEmpty() ? defaultRtsKeyCodes() : rtsKeyCodes;
        return PhysicalInputPolicy.of(movement, rts, blocked);
    }

    private static void addAll(Set<Integer> target, KeyBinding... bindings) {
        if (bindings == null) {
            return;
        }
        for (KeyBinding binding : bindings) {
            add(target, binding);
        }
    }

    private static void add(Set<Integer> target, KeyBinding binding) {
        if (binding == null) {
            return;
        }
        int code = binding.getKeyCode();
        if (code > 0) {
            target.add(code);
        }
    }
}
