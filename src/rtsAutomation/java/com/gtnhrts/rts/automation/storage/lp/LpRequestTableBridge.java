package com.gtnhrts.rts.automation.storage.lp;

import com.gtnhrts.rts.api.storage.StorageRef;
import java.util.Objects;
import java.util.Optional;

/**
 * The single LP/MC-facing class. No direct LP import: only public class-name strings are probed
 * for presence (unknown version/missing → no observation). Real LP request-table/window/pipe/
 * workspace facts must be supplied read-only through {@link Source} by the MC integration; this
 * class never sends LP packets, clicks, opens/closes windows, extracts items or writes files/NBT.
 */
public final class LpRequestTableBridge implements LpRequestTableGateway {

    @FunctionalInterface
    public interface ApiProbe {
        boolean available();
    }

    @FunctionalInterface
    public interface Source {
        /** Read-only main-thread observation; return empty for unloaded/no pipe/disallowed/unconfirmed. */
        Optional<LpTableObservation> observe(StorageRef ref, long tick);
    }

    private final Source source;
    private final ApiProbe apiProbe;

    public LpRequestTableBridge(Source source) {
        this(source, LpRequestTableBridge::detectLpApi);
    }

    public LpRequestTableBridge(Source source, ApiProbe apiProbe) {
        this.source = Objects.requireNonNull(source, "source");
        this.apiProbe = Objects.requireNonNull(apiProbe, "apiProbe");
    }

    /** Public LP type-name presence probe only; never links LP internals or reads LP state. */
    public static boolean detectLpApi() {
        String[] publicTypes = {"logisticspipes.LPConstants", "logisticspipes.blocks.LogisticsSolidTileEntity",
                "logisticspipes.interfaces.IGuiOpenControler"};
        try {
            ClassLoader loader = LpRequestTableBridge.class.getClassLoader();
            for (String type : publicTypes) {
                Class.forName(type, false, loader);
            }
            return true;
        } catch (Throwable missingOrUnsupported) {
            if (missingOrUnsupported instanceof VirtualMachineError || missingOrUnsupported instanceof ThreadDeath) {
                if (missingOrUnsupported instanceof Error error) {
                    throw error;
                }
            }
            return false;
        }
    }

    @Override
    public Optional<LpTableObservation> observe(StorageRef ref, long tick) {
        if (ref == null || ref.id() == null || !LpCodes.PROVIDER_ID.equals(ref.providerId()) || tick < 0L) {
            return Optional.empty();
        }
        boolean available;
        try {
            available = apiProbe.available();
        } catch (Throwable failure) {
            if (failure instanceof VirtualMachineError || failure instanceof ThreadDeath) {
                if (failure instanceof Error error) {
                    throw error;
                }
            }
            available = false;
        }
        if (!available) {
            return Optional.empty();
        }
        try {
            Optional<LpTableObservation> observed = source.observe(ref, tick);
            return observed == null ? Optional.empty() : observed;
        } catch (Throwable failure) {
            if (failure instanceof VirtualMachineError || failure instanceof ThreadDeath) {
                if (failure instanceof Error error) {
                    throw error;
                }
            }
            return Optional.empty();
        }
    }
}
