package com.gtnhrts.rts.automation.tinkers;

import java.util.List;
import java.util.Objects;

/**
 * Optional-mod presence probe. It uses only read-only {@link Class#forName(String, boolean,
 * ClassLoader)} lookups (no initialization, no compile-time TConstruct imports, no reflective
 * writes, no NBT, no registry/config mutation). When TConstruct is absent or incompatible the
 * rest of RTS keeps working and P075 reports {@link TinkersStatus#ABSENT}/{@link
 * TinkersStatus#UNSUPPORTED} instead of fabricating recipes.
 */
public final class TinkersReflectiveProbe {
    static final List<String> REQUIRED_CLASSES = List.of(
            "tconstruct.library.TConstructRegistry",
            "tconstruct.library.tools.ToolCore");

    private final ClassLoader loader;

    public TinkersReflectiveProbe() {
        this(TinkersReflectiveProbe.class.getClassLoader());
    }

    public TinkersReflectiveProbe(ClassLoader loader) {
        this.loader = Objects.requireNonNull(loader, "loader");
    }

    /** Member/field-level definitions are not verified in this headless build; see handoff caveat. */
    public ProbeResult probe() {
        for (String className : REQUIRED_CLASSES) {
            try {
                Class.forName(className, false, loader);
            } catch (ClassNotFoundException absent) {
                return new ProbeResult(TinkersStatus.ABSENT, className, false,
                        TinkersDiagnostics.D_ABSENT);
            } catch (LinkageError | SecurityException incompatible) {
                return new ProbeResult(TinkersStatus.UNSUPPORTED, className, false,
                        TinkersDiagnostics.D_UNSUPPORTED);
            }
        }
        return new ProbeResult(TinkersStatus.AVAILABLE, "tconstruct", false,
                TinkersDiagnostics.D_DEFINITIONS_UNVERIFIED);
    }

    public record ProbeResult(TinkersStatus status, String target, boolean definitionsVerified,
            String diagnosticKey) {
        public ProbeResult {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(diagnosticKey, "diagnosticKey");
        }

        public boolean available() {
            return status == TinkersStatus.AVAILABLE;
        }
    }
}
