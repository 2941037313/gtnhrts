package com.gtnhrts.rts.api.build;

/**
 * Sources that can protect a cell. Workspace and storage whitelists/blacklists are automation scope
 * rules, not protection sources.
 */
public enum ProtectionSource {
    PASSIVE,
    CLAIM,
    SERVER_EVENT,
    SPAWN,
    IN_PROGRESS,
    PASSIVE_LINE
}
