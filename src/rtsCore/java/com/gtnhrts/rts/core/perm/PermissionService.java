package com.gtnhrts.rts.core.perm;

/** Thread-safe read-only authorization service over one immutable policy snapshot. */
public interface PermissionService {

    PermissionDecision checkPlayer(PlayerCheck request);

    PermissionDecision checkCommand(CommandCheck request);

    PermissionDecision checkModule(ModuleCheck request);

    PermissionPolicy snapshot();
}
