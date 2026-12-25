package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;
import java.util.Optional;

/** Admission rules: unknown/unloaded/machine/avoid fail closed; only safe same-wire reuse. */
public final class WireSiteRules {

    private WireSiteRules() {
    }

    /** Exact cableId + block identity decide SAME_WIRE; wire presence beats the base site class. */
    public static WireSiteClass classify(WireObservedView view, GridPos pos, WireTypeSpec spec) {
        Objects.requireNonNull(spec, "spec");
        if (view == null || pos == null || !view.loaded(pos)) {
            return WireSiteClass.UNLOADED;
        }
        Optional<WireObservedCell> found = view.wireAt(pos);
        if (found != null && found.isPresent()) {
            WireObservedCell cell = found.get();
            if (cell == null || !cell.loaded()) {
                return WireSiteClass.UNLOADED;
            }
            if (cell.cableId() != null) {
                return cell.cableId().equals(spec.cableId()) && cell.blockId().equals(spec.blockId())
                        && cell.meta() == spec.meta() ? WireSiteClass.SAME_WIRE : WireSiteClass.OTHER_WIRE;
            }
        }
        WireSiteClass declared = view.siteAt(pos);
        return declared == null ? WireSiteClass.UNKNOWN : declared;
    }

    /** New wire/piece may only enter free or replaceable cells. */
    public static boolean mayPlaceNew(WireSiteClass siteClass) {
        return siteClass == WireSiteClass.FREE || siteClass == WireSiteClass.REPLACEABLE;
    }

    /** Only an exactly matching existing wire may be inherited by the reuse rule. */
    public static boolean mayReuse(WireSiteClass siteClass) {
        return siteClass == WireSiteClass.SAME_WIRE;
    }

    public static boolean isBlocked(WireSiteClass siteClass) {
        return siteClass == WireSiteClass.MACHINE || siteClass == WireSiteClass.AVOID
                || siteClass == WireSiteClass.UNLOADED || siteClass == WireSiteClass.UNKNOWN;
    }

    /** A machine cell can only be crossed by reusing the same wire and explicit permission. */
    public static boolean mayPassThroughMachine(boolean canPassThroughMachines, boolean sameWireReused) {
        return canPassThroughMachines && sameWireReused;
    }
}
