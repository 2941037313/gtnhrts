package com.gtnhrts.rts.autocore.plan.service;

import java.util.Objects;

/** Read-only source of the currently live planning generation/world revision. */
@FunctionalInterface
public interface PlanRevisionGuard {
    record Revision(long generation, long worldRevision) {
        public Revision {
            if (generation < 0L || worldRevision < 0L) throw new IllegalArgumentException("negative revision");
        }
    }

    Revision current();

    static PlanRevisionGuard fixed(long generation, long worldRevision) {
        Revision value = new Revision(generation, worldRevision);
        return () -> value;
    }
}
