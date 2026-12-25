package com.gtnhrts.rts.automation.input;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Tracks only keys/buttons actually pressed through the bridge; insertion order is deterministic. */
public final class PressedInputRegistry {
    private final LinkedHashSet<Integer> keys = new LinkedHashSet<>();
    private final LinkedHashSet<Integer> buttons = new LinkedHashSet<>();

    public boolean pressKey(int keyCode) {
        return keys.add(keyCode);
    }

    public boolean releaseKey(int keyCode) {
        return keys.remove(keyCode);
    }

    public boolean hasKey(int keyCode) {
        return keys.contains(keyCode);
    }

    public boolean pressButton(int button) {
        return buttons.add(button);
    }

    public boolean releaseButton(int button) {
        return buttons.remove(button);
    }

    public boolean hasButton(int button) {
        return buttons.contains(button);
    }

    public Set<Integer> pressedKeys() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(keys));
    }

    public Set<Integer> pressedButtons() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(buttons));
    }

    public List<Integer> drainKeys() {
        List<Integer> copy = new ArrayList<>(keys);
        keys.clear();
        return List.copyOf(copy);
    }

    public List<Integer> drainButtons() {
        List<Integer> copy = new ArrayList<>(buttons);
        buttons.clear();
        return List.copyOf(copy);
    }

    public boolean isEmpty() {
        return keys.isEmpty() && buttons.isEmpty();
    }

    public int size() {
        return keys.size() + buttons.size();
    }
}
