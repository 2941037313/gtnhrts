package com.gtnhrts.rts.automation.machine;

import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.autocore.machine.MachineCapabilityResolver;
import com.gtnhrts.rts.autocore.machine.MachineCatalog;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry;
import com.gtnhrts.rts.autocore.machine.MachinePowerKind;
import com.gtnhrts.rts.autocore.machine.MachineReading;
import com.gtnhrts.rts.automation.world.MachineClassifier;
import com.gtnhrts.rts.automation.world.MachineObservation;
import com.gtnhrts.rts.automation.world.RawBlock;
import com.gtnhrts.rts.automation.world.RawTile;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Main-thread P029 classifier backed by the catalog and a read-only probe. It claims a tile
 * only when the catalog or probe identifies a registered machine and a live tier was read;
 * every other case returns empty rather than guessing.
 */
public final class MachineClassifierImpl implements MachineClassifier {

    private final MachineCatalogProvider catalogProvider;
    private final MachineProbe probe;

    public MachineClassifierImpl(MachineCatalogProvider catalogProvider, MachineProbe probe) {
        this.catalogProvider = Objects.requireNonNull(catalogProvider, "catalogProvider");
        this.probe = Objects.requireNonNull(probe, "probe");
    }

    @Override
    public Optional<MachineObservation> classify(RawBlock block, RawTile tile, long tick) {
        try {
            if (block == null || tile == null || tick < 0L) {
                return Optional.empty();
            }
            MachineCatalog catalog = catalogProvider.current();
            if (catalog == null) {
                return Optional.empty();
            }
            ProbeResult result = probe.probe(tile.pos());
            if (result == null || !result.success() || !tile.pos().equals(result.pos())) {
                return Optional.empty();
            }
            MachineReading reading = result.reading();
            if (reading == null || !reading.hasLiveEvidence() || reading.tier() == null) {
                return Optional.empty();
            }

            MachineCatalogEntry entry;
            if (result.machineId() != null) {
                Optional<MachineCatalogEntry> byProbe = catalog.byId(result.machineId());
                if (byProbe.isEmpty()) {
                    return Optional.empty();
                }
                entry = byProbe.get();
            } else {
                List<MachineCatalogEntry> matched = catalog.matching(block.blockId(),
                        block.stateKey(), tile.typeId());
                if (matched.size() != 1) {
                    return Optional.empty();
                }
                entry = matched.get(0);
            }

            TriState formed = MachineCapabilityResolver.structureState(entry, reading);
            TriState maintenanceDue = entry.maintenanceMode()
                    == MachineCatalogEntry.MaintenanceMode.NONE ? TriState.NO : reading.maintenance();
            TriState powered = entry.powerKind() == MachinePowerKind.NONE
                    ? TriState.YES : reading.powered();
            return Optional.of(new MachineObservation(entry.machineId(), reading.tier(), formed,
                    maintenanceDue, powered));
        } catch (Throwable failure) {
            // P029 isolates classifier failures; this classifier is deliberately fail-closed.
            return Optional.empty();
        }
    }
}
