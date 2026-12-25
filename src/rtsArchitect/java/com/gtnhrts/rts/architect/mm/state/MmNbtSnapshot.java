package com.gtnhrts.rts.architect.mm.state;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Transform;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;

/**
 * Immutable whitelist-only projection of MM item NBT. It retains value copies (never a compound
 * handle and never a write API); absent fields stay empty and are never filled with defaults.
 */
public record MmNbtSnapshot(
        Optional<String> placeMode,
        Optional<GridPos> coordA,
        Optional<GridPos> coordB,
        Optional<GridPos> coordC,
        Optional<GridPos> arraySpan,
        Optional<Transform> transform,
        Optional<String> cable,
        OptionalLong charge,
        Optional<Set<String>> installedUpgrades) {

    public MmNbtSnapshot {
        Objects.requireNonNull(placeMode, "placeMode");
        Objects.requireNonNull(coordA, "coordA");
        Objects.requireNonNull(coordB, "coordB");
        Objects.requireNonNull(coordC, "coordC");
        Objects.requireNonNull(arraySpan, "arraySpan");
        Objects.requireNonNull(transform, "transform");
        Objects.requireNonNull(cable, "cable");
        Objects.requireNonNull(charge, "charge");
        Objects.requireNonNull(installedUpgrades, "installedUpgrades");
        if (placeMode.isPresent()) {
            checkToken(placeMode.get(), "placeMode");
        }
        if (cable.isPresent()) {
            checkToken(cable.get(), "cable");
        }
        if (transform.isPresent() && !MmTransformReader.isValid(transform.get())) {
            throw new IllegalArgumentException("snapshot transform is not a valid 24x8 descriptor");
        }
        if (charge.isPresent() && charge.getAsLong() < 0) {
            throw new IllegalArgumentException("charge must be >= 0");
        }
        if (installedUpgrades.isPresent()) {
            Set<String> copy = new TreeSet<>();
            for (String upgrade : installedUpgrades.get()) {
                String present = Objects.requireNonNull(upgrade, "upgrade");
                checkToken(present, "upgrade");
                copy.add(present);
            }
            installedUpgrades = Optional.of(Collections.unmodifiableSet(new LinkedHashSet<>(copy)));
        }
    }

    private static void checkToken(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isEmpty() || value.length() > 128) {
            throw new IllegalArgumentException(name + " must be 1..128 characters");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                throw new IllegalArgumentException(name + " must not contain control characters");
            }
        }
    }

    public static MmNbtSnapshot empty() {
        return new MmNbtSnapshot(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty(), OptionalLong.empty(), Optional.empty());
    }
}
