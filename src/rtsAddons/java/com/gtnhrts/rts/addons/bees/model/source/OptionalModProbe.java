package com.gtnhrts.rts.addons.bees.model.source;

import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.SourceStatus;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * Lazy, whitelisted optional-mod probe. It only tries to load the presence classes with
 * {@code initialize=false}; it never instantiates, initializes, reads a field or invokes anything
 * from an optional mod. Missing classes or an unsupported reported version are UNAVAILABLE +101.
 * A refused class load or a non-main-thread probe is refused with 110.
 *
 * <p>Version strings come from the injected lookup (P014/P147 wires the Forge mod list); a null or
 * blank version is treated as unknown and does not fail presence. The supported prefixes in
 * {@link OptionalMod} are the frozen planning targets for GTNH Forestry 4/5, Gendustry 1,
 * CropsNH 2 and are recorded as unverified on real machines in the handoff.</p>
 */
public final class OptionalModProbe {

    public enum OptionalMod {
        FORESTRY("forestry", List.of("forestry.Forestry"), List.of("4.", "5.")),
        GENDUSTRY("gendustry", List.of("net.bdew.gendustry.Gendustry"), List.of("1.")),
        CROPSNH("cropsnh", List.of("com.gtnewhorizons.cropsnh.CropsNH"), List.of("2."));

        private final String modId;
        private final List<String> presenceClasses;
        private final List<String> supportedVersionPrefixes;

        OptionalMod(String modId, List<String> presenceClasses, List<String> supportedVersionPrefixes) {
            this.modId = modId;
            this.presenceClasses = List.copyOf(presenceClasses);
            this.supportedVersionPrefixes = List.copyOf(supportedVersionPrefixes);
        }

        public String modId() {
            return modId;
        }

        public List<String> presenceClasses() {
            return presenceClasses;
        }

        public List<String> supportedVersionPrefixes() {
            return supportedVersionPrefixes;
        }
    }

    public record ProbeResult(OptionalMod mod, SourceStatus status, String version,
            List<BeeDiagnostic> diagnostics) {

        public ProbeResult {
            Objects.requireNonNull(mod, "mod");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(version, "version");
            diagnostics = diagnostics == null ? List.of() : BeeDiagnostics.normalize(diagnostics);
        }

        public String modId() {
            return mod.modId();
        }

        public boolean usable() {
            return status.usable();
        }
    }

    private final ClassLoader loader;
    private final Function<String, String> versionLookup;
    private final BooleanSupplier mainThread;

    public OptionalModProbe(ClassLoader loader, Function<String, String> versionLookup,
            BooleanSupplier mainThread) {
        this.loader = Objects.requireNonNull(loader, "loader");
        this.versionLookup = versionLookup;
        this.mainThread = mainThread == null ? () -> true : mainThread;
    }

    public static OptionalModProbe platform(Function<String, String> versionLookup, BooleanSupplier mainThread) {
        ClassLoader loader = OptionalModProbe.class.getClassLoader();
        if (loader == null) {
            loader = ClassLoader.getSystemClassLoader();
        }
        return new OptionalModProbe(loader, versionLookup, mainThread);
    }

    public ProbeResult probe(OptionalMod mod) {
        Objects.requireNonNull(mod, "mod");
        List<BeeDiagnostic> diagnostics = new ArrayList<>();
        if (!onMainThread()) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_REFUSED,
                    "probeOffMainThread:" + mod.modId()));
            return new ProbeResult(mod, SourceStatus.UNAVAILABLE, "unknown", diagnostics);
        }
        String version = "unknown";
        if (versionLookup != null) {
            try {
                String reported = versionLookup.apply(mod.modId());
                if (reported != null && !reported.isBlank()) {
                    version = sanitizeVersion(reported);
                }
            } catch (Throwable failure) {
                diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.OPTIONAL_MOD_UNAVAILABLE,
                        "versionLookupFailed:" + mod.modId()));
                return new ProbeResult(mod, SourceStatus.UNAVAILABLE, "unknown", diagnostics);
            }
        }

        boolean present = false;
        boolean refused = false;
        for (String className : mod.presenceClasses()) {
            try {
                Class.forName(className, false, loader);
                present = true;
                break;
            } catch (ClassNotFoundException | LinkageError absent) {
                // Try the next whitelisted presence class.
            } catch (SecurityException denied) {
                refused = true;
            } catch (Throwable failure) {
                refused = true;
            }
        }
        if (!present) {
            diagnostics.add(refused
                    ? BeeDiagnostics.of(BeeDiagnostics.REFLECTION_REFUSED, "probeClassRefused:" + mod.modId())
                    : BeeDiagnostics.of(BeeDiagnostics.OPTIONAL_MOD_UNAVAILABLE, "optionalModAbsent:" + mod.modId()));
            return new ProbeResult(mod, SourceStatus.UNAVAILABLE, version, diagnostics);
        }
        if (!"unknown".equals(version) && !versionSupported(version, mod.supportedVersionPrefixes())) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.OPTIONAL_MOD_UNAVAILABLE,
                    "versionUnsupported:" + mod.modId() + "@" + version));
            return new ProbeResult(mod, SourceStatus.UNAVAILABLE, version, diagnostics);
        }
        return new ProbeResult(mod, SourceStatus.READY, version, diagnostics);
    }

    public Map<OptionalMod, ProbeResult> probeAll() {
        EnumMap<OptionalMod, ProbeResult> results = new EnumMap<>(OptionalMod.class);
        for (OptionalMod mod : OptionalMod.values()) {
            results.put(mod, probe(mod));
        }
        return Collections.unmodifiableMap(results);
    }

    public static boolean versionSupported(String version, List<String> prefixes) {
        if (version == null || version.isBlank() || "unknown".equals(version)) {
            return true;
        }
        Objects.requireNonNull(prefixes, "prefixes");
        for (String prefix : prefixes) {
            if (prefix != null && !prefix.isEmpty() && version.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private boolean onMainThread() {
        try {
            return mainThread.getAsBoolean();
        } catch (Throwable failure) {
            return false;
        }
    }

    private static String sanitizeVersion(String raw) {
        String trimmed = raw.trim();
        if (trimmed.length() > 48) {
            trimmed = trimmed.substring(0, 48);
        }
        StringBuilder safe = new StringBuilder();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c >= 0x21 && c <= 0x7e) {
                safe.append(c);
            }
        }
        String value = safe.toString();
        return value.isEmpty() ? "unknown" : value;
    }
}
