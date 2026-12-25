package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.archcore.wire.model.WireTypeCatalog;
import com.gtnhrts.rts.archcore.wire.model.WireTypeSpec;
import com.gtnhrts.rts.archcore.wire.router.WireRouter;
import com.gtnhrts.rts.api.wire.WiringFamily;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Architect-visible catalog facade. It only holds explicit P030/P096 WireTypeSpec rows supplied by
 * a host; no Minecraft registry lookup, NBT or guessed cable identity is performed in this slice.
 */
public final class ForgeWireTypeCatalog {
    private final WireTypeCatalog catalog;
    private ForgeWireTypeCatalog(WireTypeCatalog catalog) { this.catalog = catalog; }
    public static ForgeWireTypeCatalog of(List<WireTypeSpec> explicitSpecs) {
        return new ForgeWireTypeCatalog(WireTypeCatalog.of(explicitSpecs));
    }
    public static ForgeWireTypeCatalog empty() { return new ForgeWireTypeCatalog(WireTypeCatalog.EMPTY); }
    public WireTypeCatalog catalog() { return catalog; }
    public Optional<WireTypeSpec> find(WiringFamily family, String cableId) { return catalog.find(family, cableId); }
    public WireRouter router() { return new WireRouter(catalog); }
}
