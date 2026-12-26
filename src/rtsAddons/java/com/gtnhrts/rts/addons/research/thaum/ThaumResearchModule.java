package com.gtnhrts.rts.addons.research.thaum;

import java.util.Optional;

/**
 * Neutral availability gate. It has no side effects and can never make TC4 present. The
 * higher module/config layer must pass the real enabled flag (default here is false) and
 * injected adapters; missing adapters/stores remain unavailable while previously saved data
 * is owned elsewhere and is never deleted by this class.
 */
public final class ThaumResearchModule {
    public static final boolean DEFAULT_ENABLED = false;

    public enum Status { DISABLED, UNAVAILABLE, READY }

    private ThaumResearchModule() { }

    public static ResearchReadResult read(boolean enabled, ResearchObservationSource source) {
        if (!enabled) return ResearchReadResult.unavailable(ResearchReadResult.Status.DISABLED,
                "rts.research.thaum.module.disabled");
        if (source == null) return ResearchReadResult.unavailable(ResearchReadResult.Status.UNREADABLE,
                "rts.research.thaum.module.unavailable");
        try {
            ResearchReadResult result = source.read();
            return result != null ? result : ResearchReadResult.unavailable(ResearchReadResult.Status.UNREADABLE,
                    "rts.research.thaum.module.unavailable");
        } catch (RuntimeException unavailable) {
            return ResearchReadResult.unavailable(ResearchReadResult.Status.UNREADABLE,
                    "rts.research.thaum.module.unavailable");
        }
    }

    public static Status status(boolean enabled, ResearchObservationSource source) {
        if (!enabled) return Status.DISABLED;
        ResearchReadResult result = read(true, source);
        return result.status() == ResearchReadResult.Status.READY && result.observation() != null
                ? Status.READY : Status.UNAVAILABLE;
    }

    public static Optional<ResearchDriver> driver(boolean enabled, ResearchObservationSource source,
            ResearchInteractionPort port, ResearchBudget budget) {
        if (!enabled || source == null || port == null || budget == null) return Optional.empty();
        return Optional.of(new ResearchDriver(source, port, budget));
    }
}
