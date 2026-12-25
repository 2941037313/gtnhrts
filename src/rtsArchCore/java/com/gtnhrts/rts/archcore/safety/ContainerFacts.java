package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.storage.Confidence;
import java.util.Objects;

/** Read-only container facts; contentsKnown/confidence/revision decide whether emptiness is trustworthy. */
public record ContainerFacts(boolean present, boolean contentsKnown, boolean empty, boolean inUse,
        boolean activeProcess, Confidence confidence, long observedRevision) {
    public ContainerFacts {
        Objects.requireNonNull(confidence);
        if (observedRevision < 0) throw new IllegalArgumentException("observedRevision must be >= 0");
    }
    public static ContainerFacts unknown(long revision) { return new ContainerFacts(true,false,false,false,false,Confidence.UNKNOWN,revision); }
    public boolean freshTrusted(long revision) {
        return observedRevision == revision && (confidence == Confidence.CONFIRMED || confidence == Confidence.OBSERVED);
    }
}
