package com.gtnhrts.forge.ui;

import java.util.HashSet;
import java.util.Set;
import org.lwjgl.input.Keyboard;

/**
 * Keyboard state helper for Forge entry hooks. It does not create new configuration keys or
 * bindings; the screen path reads raw events and P108 owns the no-screen CommanderEntry policy.
 */
public final class UiKeyBindings {
    public static final int ENTRY_KEY = Keyboard.KEY_B;
    public static final int COMMANDER_PATTERN_KEY = Keyboard.KEY_P;
    private final Set<Integer> held = new HashSet<>();
    public void observe(int keyCode, boolean down) { if (down) held.add(keyCode); else held.remove(keyCode); }
    public boolean isHeld(int keyCode) { return held.contains(keyCode); }
    public boolean isCandidateEntry(int keyCode, int modifiers) { return keyCode == ENTRY_KEY && (modifiers & ~1) == 0; }
    public void reset() { held.clear(); }
}
