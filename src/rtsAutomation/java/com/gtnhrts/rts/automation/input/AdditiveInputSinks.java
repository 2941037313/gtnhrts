package com.gtnhrts.rts.automation.input;

import java.util.Objects;
import java.util.function.IntPredicate;

/**
 * Additive synthetic-state policy for the real input sinks: a synthetic release must never clear a
 * key or mouse button the player is physically holding, and a synthetic press must never override a
 * physical hold. The Forge host injects the real {@code KeyBinding.setKeyBindState} writer and the
 * real physical-state predicates; everything here is plain Java so the release invariants stay
 * headless-testable.
 *
 * <p>Mouse buttons map onto the vanilla attack/use bindings (-100/-99); no GUI click or window
 * action is ever performed here.</p>
 */
public final class AdditiveInputSinks {
    /** Vanilla {@code GameSettings.keyBindAttack} binding code in 1.7.10. */
    public static final int ATTACK_BINDING_CODE = -100;
    /** Vanilla {@code GameSettings.keyBindUseItem} binding code in 1.7.10. */
    public static final int USE_BINDING_CODE = -99;

    /** Writes one key binding's held state; the Forge host binds {@code KeyBinding::setKeyBindState}. */
    @FunctionalInterface
    public interface KeyBindWriter {
        void setKeyDown(int bindingCode, boolean down);
    }

    /** Read/write view on the player's head rotation; the Forge host binds the local player. */
    public interface LookTarget {
        double yaw();

        double pitch();

        void set(double yaw, double pitch);
    }

    private AdditiveInputSinks() {
    }

    /** A synthetic release is only forwarded when the player is not physically holding the input. */
    public static boolean additive(boolean syntheticDown, boolean physicalDown) {
        return syntheticDown || physicalDown;
    }

    /** Wraps yaw into [-180, 180) after adding an increment. */
    public static double normalizeYaw(double yaw) {
        double wrapped = yaw % 360.0d;
        if (wrapped >= 180.0d) {
            wrapped -= 360.0d;
        } else if (wrapped < -180.0d) {
            wrapped += 360.0d;
        }
        return wrapped;
    }

    /** Clamps pitch to vanilla's [-90, 90] range. */
    public static double clampPitch(double pitch) {
        return Math.max(-90.0d, Math.min(90.0d, pitch));
    }

    /** Maps mouse button 0 (attack) / 1 (use) onto its vanilla key binding code. */
    public static int bindingCodeForButton(int button) {
        if (button == 0) {
            return ATTACK_BINDING_CODE;
        }
        if (button == 1) {
            return USE_BINDING_CODE;
        }
        throw new IllegalArgumentException("only mouse buttons 0 and 1 may be synthesized");
    }

    /**
     * Movement key sink. A sink failure in the physical-state probe is treated as "not physically
     * held" so a synthetic release still clears state instead of leaving a stuck key.
     */
    public static SyntheticKeySender.KeySink keySink(KeyBindWriter writer, IntPredicate physicalKeyDown) {
        Objects.requireNonNull(writer, "writer");
        Objects.requireNonNull(physicalKeyDown, "physicalKeyDown");
        return (keyCode, down) -> {
            boolean physical;
            try {
                physical = physicalKeyDown.test(keyCode);
            } catch (RuntimeException unavailable) {
                physical = false;
            }
            writer.setKeyDown(keyCode, additive(down, physical));
        };
    }

    /** Left/right mouse sink; releases stay additive over the physical button state. */
    public static SyntheticMouseSender.MouseSink mouseSink(KeyBindWriter writer, IntPredicate physicalButtonDown) {
        Objects.requireNonNull(writer, "writer");
        Objects.requireNonNull(physicalButtonDown, "physicalButtonDown");
        return (button, down) -> {
            int bindingCode = bindingCodeForButton(button);
            boolean physical;
            try {
                physical = physicalButtonDown.test(button);
            } catch (RuntimeException unavailable) {
                physical = false;
            }
            writer.setKeyDown(bindingCode, additive(down, physical));
        };
    }

    /** Look sink: adds the bounded P044 deltas to rotation with yaw wrap and pitch clamp. */
    public static SyntheticLookSender.LookSink lookSink(LookTarget target) {
        Objects.requireNonNull(target, "target");
        return (yawDelta, pitchDelta) -> {
            double yaw = target.yaw();
            double pitch = target.pitch();
            if (!Double.isFinite(yaw) || !Double.isFinite(pitch)) {
                return;
            }
            target.set(normalizeYaw(yaw + yawDelta), clampPitch(pitch + pitchDelta));
        };
    }
}
