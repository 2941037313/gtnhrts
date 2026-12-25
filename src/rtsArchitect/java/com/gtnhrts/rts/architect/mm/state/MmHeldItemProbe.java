package com.gtnhrts.rts.architect.mm.state;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Injected read-only held-item probe. The MC adapter supplies one immutable {@link Facts} value per
 * call; this package never touches inventory/item/NBT handles itself. Every {@link #read()} is
 * expected to observe the current held item again (the adapter never caches a successful read).
 */
@FunctionalInterface
public interface MmHeldItemProbe {

    Facts read();

    /**
     * Observed held-item facts. {@code nbt} is a read-only neutral compound copy containing only
     * data supplied by the probe; this package reads it but never modifies or retains a write
     * handle. {@code tier}/{@code rangeBlocks} are 0 when unreadable; {@code energySufficient} is
     * null when unreadable. {@code modes} are advertised modes observed from the item.
     */
    record Facts(
            boolean itemPresent,
            String registryName,
            String className,
            String tooltip,
            String chat,
            String modVersion,
            int tier,
            int rangeBlocks,
            Boolean energySufficient,
            Set<String> modes,
            Map<String, Object> nbt,
            String source) {

        private static final Pattern SOURCE = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:-]{0,63}");
        private static final Pattern MODE = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:-]{0,63}");

        public Facts {
            registryName = text(registryName, "registryName", 256);
            className = text(className, "className", 256);
            tooltip = text(tooltip, "tooltip", 8192);
            chat = text(chat, "chat", 8192);
            modVersion = text(modVersion, "modVersion", 64);
            if (tier < 0 || tier > 1_000_000) {
                throw new IllegalArgumentException("tier must be in [0, 1000000] (0 means unknown)");
            }
            if (rangeBlocks < 0 || rangeBlocks > 1_000_000) {
                throw new IllegalArgumentException("rangeBlocks must be in [0, 1000000] (0 means unknown)");
            }
            Objects.requireNonNull(modes, "modes");
            if (modes.size() > 64) {
                throw new IllegalArgumentException("modes exceeds 64 entries");
            }
            TreeSet<String> modeCopy = new TreeSet<>();
            for (String mode : modes) {
                String present = Objects.requireNonNull(mode, "mode");
                if (!MODE.matcher(present).matches()) {
                    throw new IllegalArgumentException("invalid mode token");
                }
                modeCopy.add(present);
            }
            modes = Collections.unmodifiableSet(new LinkedHashSet<>(modeCopy));
            Objects.requireNonNull(nbt, "nbt");
            LinkedHashMap<String, Object> nbtCopy = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : nbt.entrySet()) {
                String key = Objects.requireNonNull(entry.getKey(), "nbt key");
                if (key.isEmpty()) {
                    throw new IllegalArgumentException("nbt key must not be empty");
                }
                nbtCopy.put(key, entry.getValue());
            }
            nbt = Collections.unmodifiableMap(nbtCopy);
            if (!SOURCE.matcher(Objects.requireNonNull(source, "source")).matches()) {
                throw new IllegalArgumentException("invalid probe source");
            }
        }

        private static String text(String value, String name, int maxLength) {
            Objects.requireNonNull(value, name);
            if (value.length() > maxLength) {
                throw new IllegalArgumentException(name + " exceeds " + maxLength + " characters");
            }
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c == 0) {
                    throw new IllegalArgumentException(name + " must not contain NUL");
                }
            }
            return value;
        }

        public static Facts absent(String source) {
            return new Facts(false, "", "", "", "", "", 0, 0, null, Set.of(), Map.of(), source);
        }

        public boolean energySufficientObserved() {
            return Boolean.TRUE.equals(energySufficient);
        }
    }

    /** Fixed facts for callers/tests that already hold a read-only observation. */
    static MmHeldItemProbe fixed(Facts facts) {
        Objects.requireNonNull(facts, "facts");
        return () -> facts;
    }

    /** Default probe when no live item source is wired: reports no held Matter Manipulator. */
    static MmHeldItemProbe unavailable() {
        return () -> Facts.absent("held-item");
    }
}
