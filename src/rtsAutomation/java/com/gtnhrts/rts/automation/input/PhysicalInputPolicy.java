package com.gtnhrts.rts.automation.input;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Movement-key policy shared by the P044 bridge and the Forge host. It answers two questions with
 * separate allow-lists so a key can never be synthesized or treated as manual input just because it
 * is close to the movement keys:
 *
 * <ul>
 *   <li>{@link #syntheticKeyCodes()} - resolved movement bindings that P044 may press/release
 *       (forward/back/left/right/jump/sneak/sprint). RTS bindings and blocked menu keys are always
 *       removed, even if the player rebinds them onto a movement key.</li>
 *   <li>{@link #physicalKeyCodes()} - the subset of the movement bindings whose physical presses
 *       are forwarded to {@link PlayerTakeoverController}. Raw modifier keys (default sneak/sprint
 *       are Shift/Control) are excluded so that Shift+P/Control chords keep their own semantics
 *       and a lone modifier press never triggers a takeover.</li>
 * </ul>
 *
 * <p>Allow-lists are snapshots taken at install time; rebinding movement keys while a client is
 * running requires reinstalling the host. No Minecraft/Forge type is referenced here so the policy
 * stays headless-testable and reusable.</p>
 */
public final class PhysicalInputPolicy {
    /** LWJGL modifier key codes: Shift 42/54, Control 29/157, Alt 56/184, Meta 219/220. */
    public static final Set<Integer> MODIFIER_KEY_CODES = Set.of(42, 54, 29, 157, 56, 184, 219, 220);
    /**
     * Default RTS bindings: key.gtnhrts.commander (B=48), key.gtnhrts.build (G=34),
     * key.gtnhrts.pause (P=25). The Forge host passes the live binding codes so rebinding is
     * honored; these defaults cover headless/tests and an unconfigured caller.
     */
    public static final Set<Integer> DEFAULT_RTS_KEY_CODES = Set.of(48, 34, 25);
    private static final int ESCAPE_KEY = 1;

    private final Set<Integer> syntheticKeyCodes;
    private final Set<Integer> physicalKeyCodes;
    private final Set<Integer> rtsKeyCodes;
    private final Set<Integer> blockedKeyCodes;
    private final boolean mouseMotionTakeover;

    private PhysicalInputPolicy(Set<Integer> syntheticKeyCodes, Set<Integer> physicalKeyCodes,
            Set<Integer> rtsKeyCodes, Set<Integer> blockedKeyCodes, boolean mouseMotionTakeover) {
        this.syntheticKeyCodes = syntheticKeyCodes;
        this.physicalKeyCodes = physicalKeyCodes;
        this.rtsKeyCodes = rtsKeyCodes;
        this.blockedKeyCodes = blockedKeyCodes;
        this.mouseMotionTakeover = mouseMotionTakeover;
    }

    /**
     * Builds the policy from resolved positive keyboard codes. {@code rtsKeyCodes} null/empty means
     * {@link #DEFAULT_RTS_KEY_CODES}; the Escape key is always blocked. At least one movement code
     * must remain after exclusions - a policy with no allowed synthetic key would make P044's
     * fail-closed config invalid, so it is rejected eagerly at install time.
     */
    public static PhysicalInputPolicy of(Set<Integer> movementKeyCodes, Set<Integer> rtsKeyCodes,
            Set<Integer> blockedKeyCodes) {
        return of(movementKeyCodes, rtsKeyCodes, blockedKeyCodes, false);
    }

    public static PhysicalInputPolicy of(Set<Integer> movementKeyCodes, Set<Integer> rtsKeyCodes,
            Set<Integer> blockedKeyCodes, boolean mouseMotionTakeover) {
        Set<Integer> movement = positive(movementKeyCodes);
        Set<Integer> rts = positive(rtsKeyCodes);
        if (rts.isEmpty()) {
            rts = DEFAULT_RTS_KEY_CODES;
        }
        Set<Integer> blocked = new LinkedHashSet<>(positive(blockedKeyCodes));
        blocked.add(ESCAPE_KEY);
        Set<Integer> synthetic = new LinkedHashSet<>(movement);
        synthetic.removeAll(rts);
        synthetic.removeAll(blocked);
        if (synthetic.isEmpty()) {
            throw new IllegalArgumentException("no movement key codes remain after RTS/blocked exclusions");
        }
        Set<Integer> physical = new LinkedHashSet<>(synthetic);
        physical.removeAll(MODIFIER_KEY_CODES);
        return new PhysicalInputPolicy(Set.copyOf(synthetic), Set.copyOf(physical), Set.copyOf(rts),
                Set.copyOf(blocked), mouseMotionTakeover);
    }

    public PhysicalInputPolicy withMouseMotionTakeover(boolean value) {
        return new PhysicalInputPolicy(syntheticKeyCodes, physicalKeyCodes, rtsKeyCodes, blockedKeyCodes, value);
    }

    /** Movement bindings that synthetic input may press; drives {@link InputBridgeConfig}. */
    public Set<Integer> syntheticKeyCodes() {
        return syntheticKeyCodes;
    }

    /** Movement bindings whose physical presses the host forwards to P044 for takeover. */
    public Set<Integer> physicalKeyCodes() {
        return physicalKeyCodes;
    }

    public Set<Integer> rtsKeyCodes() {
        return rtsKeyCodes;
    }

    public Set<Integer> blockedKeyCodes() {
        return blockedKeyCodes;
    }

    /** Whether physical mouse motion counts as manual input (off by default: camera nudges). */
    public boolean mouseMotionTakeover() {
        return mouseMotionTakeover;
    }

    public boolean isForwardablePhysicalKey(int keyCode) {
        return keyCode > 0 && physicalKeyCodes.contains(keyCode);
    }

    public boolean isRtsKey(int keyCode) {
        return rtsKeyCodes.contains(keyCode);
    }

    public boolean isBlockedKey(int keyCode) {
        return blockedKeyCodes.contains(keyCode);
    }

    public static boolean isModifierKey(int keyCode) {
        return MODIFIER_KEY_CODES.contains(keyCode);
    }

    /** P044 bridge config: movement-only synthetic codes, 2-tick owner freshness, standard limits. */
    public InputBridgeConfig bridgeConfig(BooleanSupplier mainThreadCheck) {
        return InputBridgeConfig.standard(syntheticKeyCodes, mainThreadCheck);
    }

    private static Set<Integer> positive(Set<Integer> codes) {
        Set<Integer> result = new LinkedHashSet<>();
        if (codes != null) {
            for (Integer code : codes) {
                if (Objects.requireNonNull(code, "key code") > 0) {
                    result.add(code);
                }
            }
        }
        return result;
    }
}
