package com.gtnhrts.rts.autocore.machine;

import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** One frozen catalog entry: the advertised spec plus recognition and planning metadata. */
public record MachineCatalogEntry(
        MachineSpec spec,
        MachinePowerKind powerKind,
        Set<ItemKey> controllerItemKeys,
        Set<MachineSignature> signatures,
        boolean requiresStructure,
        MaintenanceMode maintenanceMode,
        CircuitRange circuitRange) {

    public enum MaintenanceMode {
        NONE,
        REQUIRED
    }

    public record CircuitRange(int minConfig, int maxConfig) {
        public CircuitRange {
            if (minConfig < 1 || maxConfig > 24 || minConfig > maxConfig) {
                throw new IllegalArgumentException("circuit range must be within 1..24 and ordered");
            }
        }

        public boolean contains(int config) {
            return config >= minConfig && config <= maxConfig;
        }
    }

    public MachineCatalogEntry {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(powerKind, "powerKind");
        controllerItemKeys = copyControllers(controllerItemKeys);
        signatures = copySignatures(signatures);
        Objects.requireNonNull(maintenanceMode, "maintenanceMode");
        if (!spec.circuitCapable() && circuitRange != null) {
            throw new IllegalArgumentException("non-circuit machine must not carry a circuit range");
        }
        if (spec.circuitCapable() && circuitRange == null) {
            throw new IllegalArgumentException("circuit-capable machine needs a circuit range");
        }
        if (!requiresStructure && maintenanceMode != MaintenanceMode.NONE) {
            throw new IllegalArgumentException("machines without a structure cannot require maintenance");
        }
    }

    public String machineId() {
        return spec.machineId();
    }

    public boolean matches(String blockId, String stateKey, String typeId) {
        for (MachineSignature signature : signatures) {
            if (signature.matches(blockId, stateKey, typeId)) {
                return true;
            }
        }
        return false;
    }

    private static Set<ItemKey> copyControllers(Set<ItemKey> source) {
        Objects.requireNonNull(source, "controllerItemKeys");
        LinkedHashSet<ItemKey> copy = new LinkedHashSet<>();
        for (ItemKey key : source) {
            copy.add(Objects.requireNonNull(key, "controller item key"));
        }
        return Collections.unmodifiableSet(copy);
    }

    private static Set<MachineSignature> copySignatures(Set<MachineSignature> source) {
        Objects.requireNonNull(source, "signatures");
        if (source.isEmpty()) {
            throw new IllegalArgumentException("signatures must not be empty");
        }
        LinkedHashSet<MachineSignature> copy = new LinkedHashSet<>();
        for (MachineSignature signature : source) {
            copy.add(Objects.requireNonNull(signature, "signature"));
        }
        return Collections.unmodifiableSet(copy);
    }
}
