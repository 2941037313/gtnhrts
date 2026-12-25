package com.gtnhrts.rts.architect.mm.nativeplan;

import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.MmState;
import com.gtnhrts.rts.api.build.ToolCapability;
import com.gtnhrts.rts.api.build.ToolKind;
import com.gtnhrts.rts.architect.mm.state.MmStateValidator;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Neutral read-only feature observation port over P100 MmState/ToolCapability. No NBT/MM internal
 * calls live here; an absent/unreadable observation never infers features from a version string.
 */
public final class MmNativeAdapter {
    public static final String BASELINE_VERSION = "0.1.77";
    @FunctionalInterface public interface FeatureReader { Optional<Observation> read(MmState state, ToolCapability capability); }
    public record Observation(boolean readable, String source, Set<MmNativeFeature> confirmed, Set<String> observedModes, String detail) {
        public Observation {
            Objects.requireNonNull(source); Objects.requireNonNull(detail);
            confirmed = Set.copyOf(Objects.requireNonNull(confirmed)); observedModes = Set.copyOf(Objects.requireNonNull(observedModes));
        }
    }
    public record CapabilityReport(boolean valid, MmDegradeReason reason, Set<MmNativeFeature> confirmed,
            String modVersion, String placeMode, String source, String detail) {
        public CapabilityReport {
            confirmed = Set.copyOf(Objects.requireNonNull(confirmed));
            Objects.requireNonNull(modVersion); Objects.requireNonNull(placeMode); Objects.requireNonNull(source); Objects.requireNonNull(detail);
            if (valid && (reason != null || confirmed.isEmpty())) throw new IllegalArgumentException("valid capability needs non-empty confirmed features and no reason");
            if (!valid && reason == null) throw new IllegalArgumentException("invalid capability needs a reason");
        }
        public String code() { return reason == null ? "" : reason.code(); }
        public String messageKey() { return reason == null ? "" : reason.messageKey(); }
    }
    public record Evidence(String planId, String planHash, String modVersion, String placeMode,
            Set<MmNativeFeature> features, long worldRevision, long observedAtTick, String source, String detail) {
        public Evidence {
            Objects.requireNonNull(planId); Objects.requireNonNull(planHash); Objects.requireNonNull(modVersion);
            Objects.requireNonNull(placeMode); Objects.requireNonNull(source); Objects.requireNonNull(detail);
            features = Set.copyOf(Objects.requireNonNull(features));
            if (worldRevision < 0 || observedAtTick < 0) throw new IllegalArgumentException("negative evidence revision/tick");
        }
        public static Evidence of(BuildPlan plan, MmState state, Set<MmNativeFeature> features, long worldRevision, String source, String detail) {
            Objects.requireNonNull(plan);
            return new Evidence(plan.planId(), plan.planHash(), state == null ? "" : state.modVersion(), state == null ? "" : state.placeMode(),
                    features == null ? Set.of() : features, worldRevision, state == null ? 0L : state.observedAtTick(),
                    source == null ? "" : source, detail == null ? "" : detail);
        }
    }
    private final FeatureReader reader; private final Set<String> supportedVersions;
    public MmNativeAdapter(FeatureReader reader, Set<String> supportedVersions) {
        this.reader = Objects.requireNonNull(reader); this.supportedVersions = Set.copyOf(Objects.requireNonNull(supportedVersions));
    }
    public MmNativeAdapter(FeatureReader reader) { this(reader, Set.of(BASELINE_VERSION)); }
    public static MmNativeAdapter observed(Set<MmNativeFeature> features, Set<String> observedModes, String source) {
        Set<MmNativeFeature> f = Set.copyOf(features); Set<String> m = Set.copyOf(observedModes); String s = source == null ? "readonly-probe" : source;
        return new MmNativeAdapter((state, cap) -> Optional.of(new Observation(true, s, f, m, "explicit read-only feature observation")));
    }
    public static MmNativeAdapter unreadable() { return new MmNativeAdapter((state, cap) -> Optional.empty()); }
    public CapabilityReport inspect(MmState state, ToolCapability capability) {
        if (state == null || !state.detected() || state.modVersion().isEmpty()) return invalid(MmDegradeReason.MM_UNAVAILABLE, state, "MM unavailable or undetected");
        if (!supportedVersions.contains(state.modVersion())) return invalid(MmDegradeReason.VERSION_UNSUPPORTED, state, "MM version is not in the verified read-only set");
        if (capability == null || capability.kind() != ToolKind.MATTER_MANIPULATOR || !capability.canExecute()
                || !MmStateValidator.isValid(state, capability) || state.placeMode().isEmpty()
                || !capability.modes().contains(state.placeMode())) return invalid(MmDegradeReason.CAPABILITY_UNSUPPORTED, state, "MM capability/mode is not executable or inconsistent");
        Optional<Observation> observed;
        try { observed = reader.read(state, capability); } catch (RuntimeException failure) { observed = Optional.empty(); }
        if (observed == null || observed.isEmpty() || observed.get() == null || !observed.get().readable())
            return invalid(MmDegradeReason.MM_UNAVAILABLE, state, "native feature observation is unreadable");
        Observation o = observed.get();
        if (o.confirmed().isEmpty() || !o.observedModes().contains(state.placeMode()))
            return invalid(MmDegradeReason.ALIGNMENT_UNSUPPORTED, state, "native feature or mode was not observed; no version-based guess");
        return new CapabilityReport(true, null, o.confirmed(), state.modVersion(), state.placeMode(), o.source(), o.detail());
    }
    private static CapabilityReport invalid(MmDegradeReason reason, MmState state, String detail) {
        return new CapabilityReport(false, reason, Set.of(), state == null ? "" : state.modVersion(), state == null ? "" : state.placeMode(), state == null ? "" : state.source(), detail);
    }
}
