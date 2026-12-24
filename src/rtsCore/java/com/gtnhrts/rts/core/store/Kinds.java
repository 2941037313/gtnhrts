package com.gtnhrts.rts.core.store;

import com.gtnhrts.rts.api.data.ScopeKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Frozen C09 dataset kind registry (16 built-in kinds; additions require a contract revision). */
public final class Kinds {

    private Kinds() {}

    public static List<KindSpec> all() {
        long mib = 1024L * 1024L;
        Set<ScopeKind> world = Set.of(ScopeKind.SOLO, ScopeKind.MULTIPLAYER);
        Set<ScopeKind> player = Set.of(ScopeKind.PLAYER);
        List<KindSpec> list = new ArrayList<>();
        for (String kind : List.of("queue", "routes", "patterns", "pins", "disabled")) {
            list.add(new KindSpec(kind, world, false, FailurePolicy.QUARANTINE, "core", false, 16 * mib, 2));
        }
        for (String kind : List.of("storage-rules", "passive-blacklist", "lines")) {
            list.add(new KindSpec(kind, world, true, FailurePolicy.QUARANTINE, "core", false, 16 * mib, 2));
        }
        list.add(new KindSpec("storage-cache", world, true, FailurePolicy.REBUILDABLE, "core", false, 16 * mib, 0));
        list.add(new KindSpec("tasks", player, false, FailurePolicy.FAIL_CLOSED, "core", false, 4 * mib, 2));
        for (String kind : List.of("recovery", "lp-orders")) {
            list.add(new KindSpec(kind, player, true, FailurePolicy.FAIL_CLOSED, "core", false, 16 * mib, 2));
        }
        for (String kind : List.of("ui-state", "prefs", "blueprint-index")) {
            list.add(new KindSpec(kind, Set.of(ScopeKind.GLOBAL), false, FailurePolicy.QUARANTINE, "core", false, 16 * mib, 2));
        }
        list.add(new KindSpec("blueprints", Set.of(ScopeKind.GLOBAL), false, FailurePolicy.QUARANTINE, "core", false, 32 * mib, 2));
        list.add(new KindSpec("crops", world, true, FailurePolicy.QUARANTINE, "crops", true, 16 * mib, 2));
        return List.copyOf(list);
    }
}
