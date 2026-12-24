package com.gtnhrts.rts.core.view;

import com.gtnhrts.rts.core.event.EventCodes;

/** Stable view identity: domain plus id, never derived from display text or revision. */
public record ViewKey(String domain, String id) implements Comparable<ViewKey> {

    private static final String DOMAIN_PATTERN = "[a-z][a-z0-9-]{0,31}";
    private static final String ID_PATTERN = "[A-Za-z0-9._:-]{1,128}";

    public ViewKey {
        if (domain == null || !domain.matches(DOMAIN_PATTERN) || id == null || !id.matches(ID_PATTERN)) {
            throw new IllegalArgumentException(EventCodes.INVALID_EVENT + " invalid ViewKey");
        }
    }

    @Override
    public int compareTo(ViewKey other) {
        int byDomain = domain.compareTo(other.domain);
        return byDomain != 0 ? byDomain : id.compareTo(other.id);
    }
}
