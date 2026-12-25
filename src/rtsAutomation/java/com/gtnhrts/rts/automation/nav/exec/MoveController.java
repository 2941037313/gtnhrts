package com.gtnhrts.rts.automation.nav.exec;

import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputKind;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.SyntheticInputPort;
import com.gtnhrts.rts.automation.input.PressedInputRegistry;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Sends only KEY (P044 sign convention: positive press, negative release) and MOUSE_MOVE
 * (cursorX/Y yaw/pitch degrees). Never sends mouse buttons, text, scroll or game actions.
 */
public final class MoveController {
    private final PathExecutionConfig config;
    private final SyntheticInputPort input;
    private final PressedInputRegistry pressed = new PressedInputRegistry();

    public MoveController(PathExecutionConfig config, SyntheticInputPort input) {
        this.config = Objects.requireNonNull(config, "config");
        this.input = Objects.requireNonNull(input, "input");
    }

    public PressedInputRegistry pressed() {
        return pressed;
    }

    public boolean apply(MoveInputPlanner.MoveIntent intent, long tick, PlayerControl control) {
        Objects.requireNonNull(intent, "intent");
        List<InputEvent> events = new ArrayList<>();
        Set<Integer> desired = new LinkedHashSet<>(intent.keys());
        for (int key : pressed.pressedKeys()) {
            if (!desired.contains(key) && events.size() < config.maxEventsPerTick()) {
                events.add(keyEvent(tick, -key));
            }
        }
        Set<Integer> additions = new LinkedHashSet<>(desired);
        additions.removeAll(pressed.pressedKeys());
        for (int key : additions) {
            if (events.size() < config.maxEventsPerTick()) {
                events.add(keyEvent(tick, key));
            }
        }
        if ((intent.yawDelta() != 0.0d || intent.pitchDelta() != 0.0d)
                && events.size() < config.maxEventsPerTick()) {
            events.add(new InputEvent(tick, InputKind.MOUSE_MOVE, InputOwner.WORLD, 0, 0, intent.yawDelta(),
                    intent.pitchDelta(), true));
        }
        for (InputEvent event : events) {
            if (!input.send(event, control)) {
                return false;
            }
            applyToRegistry(event);
        }
        return true;
    }

    public void releaseAll(String reason) {
        input.releaseAll(reason);
        pressed.drainKeys();
    }

    public Set<Integer> pressedKeys() {
        return pressed.pressedKeys();
    }

    private static InputEvent keyEvent(long tick, int signedKeyCode) {
        return new InputEvent(tick, InputKind.KEY, InputOwner.WORLD, signedKeyCode, 0, 0.0d, 0.0d, true);
    }

    private void applyToRegistry(InputEvent event) {
        if (event.kind() == InputKind.KEY) {
            int key = Math.abs(event.keyCode());
            if (event.keyCode() > 0) {
                pressed.pressKey(key);
            } else {
                pressed.releaseKey(key);
            }
        }
    }
}
