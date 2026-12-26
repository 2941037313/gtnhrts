package com.gtnhrts.rts.addons.research.thaum;

import java.util.Optional;

/**
 * Caller-injected draft persistence seam. The real adapter must use P009 with the provided
 * scope and must never touch team/server/seed data. This package contains no file store;
 * a missing adapter simply means no draft is written and existing data is left untouched.
 */
public interface ResearchDraftStore {
    Optional<ResearchDraft> load(String scope);

    void save(ResearchDraft draft);
}
