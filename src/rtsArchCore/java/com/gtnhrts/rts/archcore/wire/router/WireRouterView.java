package com.gtnhrts.rts.archcore.wire.router;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.build.BuildWorldView;
import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.archcore.wire.model.WireObservedCell;
import com.gtnhrts.rts.archcore.wire.model.WireObservedView;
import com.gtnhrts.rts.archcore.wire.model.WireSiteClass;
import com.gtnhrts.rts.archcore.wire.model.WireSiteRules;
import com.gtnhrts.rts.archcore.wire.model.WireTypeCatalog;
import com.gtnhrts.rts.archcore.wire.model.WireTypeSpec;
import java.util.Optional;

/**
 * Read-only adapter: full P098 view keeps 6-bit masks; a generic P029 BuildWorldView degrades
 * to cable id/count/site facts (no directions/protection), never loads chunks or writes.
 */
public final class WireRouterView {
    private final WireObservedView full;
    private final BuildWorldView world;

    private WireRouterView(WireObservedView full, BuildWorldView world) {
        this.full = full;
        this.world = world;
    }

    public static WireRouterView of(WireObservedView view) {
        return new WireRouterView(java.util.Objects.requireNonNull(view, "view"), null);
    }

    public static WireRouterView of(BuildWorldView world) {
        return new WireRouterView(null, java.util.Objects.requireNonNull(world, "world"));
    }

    public boolean isFull() {
        return full != null;
    }

    public long revision() {
        return full != null ? full.revision() : world.revision();
    }

    public WireObservedView fullObserved() {
        return full;
    }

    public boolean loaded(GridPos pos) {
        return full != null ? full.loaded(pos) : world.chunkLoaded(pos);
    }

    public Optional<WireObservedCell> wire(GridPos pos) {
        if (full != null) {
            return full.wireAt(pos);
        }
        String cable = world.cableIdAt(pos);
        if (cable == null || cable.isBlank()) {
            return Optional.empty();
        }
        BlockIdentity block = world.blockAt(pos);
        return Optional.of(new WireObservedCell(pos, block == null ? "unknown:cable" : block.blockId(),
                block == null ? 0 : block.meta(), cable, 0, false, true));
    }

    public String cableIdAt(GridPos pos) {
        if (full != null) {
            Optional<WireObservedCell> cell = full.wireAt(pos);
            return cell == null || cell.isEmpty() ? null : cell.get().cableId();
        }
        return world.cableIdAt(pos);
    }

    public int connectionsAt(GridPos pos) {
        if (full != null) {
            Optional<WireObservedCell> cell = full.wireAt(pos);
            return cell == null || cell.isEmpty() ? 0 : Integer.bitCount(cell.get().connectionMask());
        }
        return world.connectionsAt(pos);
    }

    public WireSiteClass site(GridPos pos, WiringSpec spec, WireTypeSpec type) {
        if (!loaded(pos)) {
            return WireSiteClass.UNLOADED;
        }
        if (full != null) {
            return WireSiteRules.classify(full, pos, type);
        }
        String cable = world.cableIdAt(pos);
        if (cable != null && !cable.isBlank()) {
            return cable.equals(spec.cableId()) ? WireSiteClass.SAME_WIRE : WireSiteClass.OTHER_WIRE;
        }
        BlockIdentity block = world.blockAt(pos);
        if (block == null) {
            return WireSiteClass.UNKNOWN;
        }
        if (block.machineId() != null && !block.machineId().isBlank()) {
            return WireSiteClass.MACHINE;
        }
        if (block.blockId().equals("minecraft:air") || block.blockId().endsWith(":air")) {
            return WireSiteClass.FREE;
        }
        if (world.isReplaceable(pos)) {
            return WireSiteClass.REPLACEABLE;
        }
        return WireSiteClass.AVOID;
    }

    /** Full mask view or a typed best-effort projection for degraded world views. */
    public WireObservedView observedFor(WiringSpec spec, WireTypeCatalog catalog) {
        if (full != null) {
            return full;
        }
        WireTypeSpec type = catalog.find(spec.family(), spec.cableId()).orElse(null);
        final WireRouterView self = this;
        return new WireObservedView() {
            @Override public boolean loaded(GridPos pos) { return self.loaded(pos); }
            @Override public Optional<WireObservedCell> wireAt(GridPos pos) {
                if (!self.loaded(pos)) {
                    return Optional.empty();
                }
                String cable = self.cableIdAt(pos);
                if (cable == null || cable.isBlank()) {
                    return Optional.empty();
                }
                BlockIdentity block = world.blockAt(pos);
                String blockId = block != null && type != null && cable.equals(type.cableId())
                        ? type.blockId() : block == null ? "unknown:cable" : block.blockId();
                int meta = block != null && type != null && cable.equals(type.cableId()) ? type.meta()
                        : block == null ? 0 : block.meta();
                return Optional.of(new WireObservedCell(pos, blockId, meta, cable, 0, false, true));
            }
            @Override public WireSiteClass siteAt(GridPos pos) {
                return self.site(pos, spec, type);
            }
            @Override public long revision() { return self.revision(); }
        };
    }
}
