package com.gtnhrts.rts.addons.bees.model.source;

import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.SourceStatus;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * Optional CropsNH key-alignment probe. CropsNH is never a bee-species source; its absence never
 * affects bee decisions. When present, keys already produced by P030/P050 stay exactly as they
 * are; this class only reports alignment availability and never maps a key by name.
 */
public final class CropsNhKeySource {

    public static final String MOD_ID = "cropsnh";

    /** Result of an alignment query; the amount/key is always returned unchanged. */
    public record Alignment(ResourceAmount amount, boolean aligned, SourceStatus cropsNhStatus,
            List<BeeDiagnostic> diagnostics) {

        public Alignment {
            Objects.requireNonNull(amount, "amount");
            Objects.requireNonNull(cropsNhStatus, "cropsNhStatus");
            diagnostics = diagnostics == null ? List.of() : BeeDiagnostics.normalize(diagnostics);
        }
    }

    private final ClassLoader loader;
    private final Function<String, String> versionLookup;
    private final BooleanSupplier mainThread;
    private final boolean enabled;

    public CropsNhKeySource(ClassLoader loader, Function<String, String> versionLookup,
            BooleanSupplier mainThread, boolean enabled) {
        this.loader = Objects.requireNonNull(loader, "loader");
        this.versionLookup = versionLookup;
        this.mainThread = mainThread == null ? () -> true : mainThread;
        this.enabled = enabled;
    }

    public static CropsNhKeySource disabled() {
        ClassLoader loader = CropsNhKeySource.class.getClassLoader();
        if (loader == null) {
            loader = ClassLoader.getSystemClassLoader();
        }
        return new CropsNhKeySource(loader, null, () -> true, false);
    }

    public static CropsNhKeySource enabled(ClassLoader loader, Function<String, String> versionLookup,
            BooleanSupplier mainThread) {
        return new CropsNhKeySource(loader, versionLookup, mainThread, true);
    }

    public boolean enabled() {
        return enabled;
    }

    public OptionalModProbe.ProbeResult probe() {
        if (!enabled) {
            return new OptionalModProbe.ProbeResult(OptionalModProbe.OptionalMod.CROPSNH,
                    SourceStatus.DISABLED, "unknown", List.of());
        }
        return new OptionalModProbe(loader, versionLookup, mainThread)
                .probe(OptionalModProbe.OptionalMod.CROPSNH);
    }

    /**
     * Missing CropsNH returns the amount unchanged, aligned=false, with no diagnostics and no
     * effect on bee planning. Present CropsNH confirms only that the canonical key is non-empty;
     * it never rewrites it.
     */
    public Alignment align(ResourceAmount amount) {
        Objects.requireNonNull(amount, "amount");
        OptionalModProbe.ProbeResult probe = probe();
        if (probe.status() != SourceStatus.READY) {
            return new Alignment(amount, false, probe.status(), List.of());
        }
        String canonical = amount.key().canonical();
        if (canonical == null || canonical.isBlank()) {
            return new Alignment(amount, false, probe.status(),
                    List.of(BeeDiagnostics.of(BeeDiagnostics.IDENTITY_UNKNOWN, "productKeyUnmapped")));
        }
        return new Alignment(amount, true, probe.status(), List.of());
    }
}
