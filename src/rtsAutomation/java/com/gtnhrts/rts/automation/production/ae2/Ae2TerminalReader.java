package com.gtnhrts.rts.automation.production.ae2;

import com.gtnhrts.rts.api.plan.Ae2Request;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.autocore.production.ae2.Ae2CraftGate;
import com.gtnhrts.rts.autocore.production.ae2.Ae2NetworkGate;
import java.util.Objects;

/**
 * Read-only terminal/craftability observation seam. It reads only injected facts; it never opens
 * or clicks a terminal, extracts items, writes a pattern/CPU or mutates AE2/P036 state. A missing,
 * throwing or malformed source yields an explicit unknown/unconfirmed observation, never zero.
 */
public final class Ae2TerminalReader {
    public record TerminalRead(
            boolean terminalPresent,
            boolean fullySynced,
            boolean observationCurrent,
            String gridIdentity,
            String terminalRef,
            boolean gridIdentityAmbiguous,
            boolean permissionAllowed,
            boolean inRange,
            boolean powerAvailable,
            boolean accessPointReady,
            long stableSyncTicks,
            long sinceSyncTicks,
            StorageSnapshot snapshot) {
        public TerminalRead {
            Objects.requireNonNull(gridIdentity, "gridIdentity");
            Objects.requireNonNull(terminalRef, "terminalRef");
            if (stableSyncTicks < 0L || sinceSyncTicks < 0L)
                throw new IllegalArgumentException("sync ticks must be >= 0");
        }

        public static TerminalRead unavailable() {
            return new TerminalRead(false, false, false, "", "", false, false, false, false, false,
                    0L, 0L, null);
        }
    }

    @FunctionalInterface
    public interface TerminalSource {
        TerminalRead read(Ae2Request request, long tick);
    }

    @FunctionalInterface
    public interface CraftabilitySource {
        Ae2CraftGate.CraftObservation read(Ae2Request request, long tick);
    }

    private final TerminalSource terminalSource;
    private final CraftabilitySource craftabilitySource;

    public Ae2TerminalReader(TerminalSource terminalSource, CraftabilitySource craftabilitySource) {
        this.terminalSource = Objects.requireNonNull(terminalSource, "terminalSource");
        this.craftabilitySource = Objects.requireNonNull(craftabilitySource, "craftabilitySource");
    }

    public TerminalRead read(Ae2Request request, long tick) {
        Objects.requireNonNull(request, "request");
        if (tick < 0L) throw new IllegalArgumentException("tick must be >= 0");
        try {
            TerminalRead read = terminalSource.read(request, tick);
            return read == null ? TerminalRead.unavailable() : read;
        } catch (RuntimeException unavailable) {
            return TerminalRead.unavailable();
        }
    }

    public Ae2CraftGate.CraftObservation craftable(Ae2Request request, long tick) {
        Objects.requireNonNull(request, "request");
        if (tick < 0L) throw new IllegalArgumentException("tick must be >= 0");
        try {
            Ae2CraftGate.CraftObservation crafted = craftabilitySource.read(request, tick);
            return crafted == null
                    ? Ae2CraftGate.CraftObservation.unconfirmed("craft.reader", Ae2NetworkGate.NETWORK_UNKNOWN, "craftSourceUnavailable")
                    : crafted;
        } catch (RuntimeException unavailable) {
            return Ae2CraftGate.CraftObservation.unconfirmed("craft.reader", Ae2NetworkGate.NETWORK_UNKNOWN, "craftSourceUnavailable");
        }
    }

    public static Ae2NetworkGate.TerminalView view(TerminalRead read) {
        Objects.requireNonNull(read, "read");
        return new Ae2NetworkGate.TerminalView(read.terminalPresent(), read.fullySynced(),
                read.observationCurrent(), read.gridIdentity(), read.gridIdentityAmbiguous(),
                read.permissionAllowed(), read.inRange(), read.powerAvailable(), read.accessPointReady(),
                read.stableSyncTicks(), read.sinceSyncTicks(), read.snapshot());
    }

    public static boolean matchesRequest(TerminalRead read, Ae2Request request) {
        Objects.requireNonNull(request, "request");
        return read != null && read.terminalPresent()
                && request.gridIdentity().equals(Ae2NetworkGate.confirmedGrid(read.gridIdentity()))
                && request.terminalRef().equals(read.terminalRef());
    }
}
