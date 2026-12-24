package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.GridPos;

/**
 * Sole protection decision boundary. Plans, dispatch and every side-effecting action re-check it
 * against the current revision; a decision of {@code DENY} or {@code UNKNOWN} blocks the action with
 * {@code RTS-BLD-017/018}. Workspace scope rules are not consulted here.
 */
public interface ProtectionPolicy {

    ProtectionVerdict check(GridPos pos, String action, long revision);
}
