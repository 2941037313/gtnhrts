package com.gtnhrts.rts.automation.storage.ae2;

import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The single AE2-facing bridge class. It owns no world/terminal/network handles and never opens,
 * clicks, closes, extracts, submits requests or writes patterns. AE2 public API presence is
 * detected only through public class names (string reflection) in this class; missing/exception
 * degrades to UNAVAILABLE/RTS-RES-003. A read-only {@link TerminalSource} supplied by the MC
 * integration supplies neutral facts from the already server-confirmed terminal window; this class
 * implements the tick-based OPENING/SYNCING/STABLE/EMPTY_CONFIRMED/timeout state machine.
 */
public final class Ae2TerminalBridge implements Ae2TerminalGateway {

    public static final int SYNC_MIN_TICKS = 25;
    public static final int SYNC_STABLE_TICKS = 16;
    public static final int SYNC_TIMEOUT_TICKS = 40;

    @FunctionalInterface
    public interface ApiProbe {
        boolean available();
    }

    @FunctionalInterface
    public interface TerminalSource {
        /**
         * Read-only main-thread observation from a server-confirmed terminal view. Must not open/
         * close windows, force-load chunks, write NBT or mutate AE2; return null when unavailable.
         */
        TerminalRead read(StorageRef ref, long tick);
    }

    /**
     * Neutral raw read. {@code faultState} is null for a healthy read, otherwise one of UNBOUND/
     * PERMISSION_DENIED/OUT_OF_RANGE/WINDOW_INTERRUPTED/UNAVAILABLE. Healthy reads require
     * serverConfirmed=true and a real window identity; openedAtTick may be -1 when the confirmation
     * tick was not exposed (the bridge then counts conservatively from first observation).
     */
    public record TerminalRead(boolean serverConfirmed, Ae2SyncState faultState, String worldKey,
            String gridIdentity, WorldPos target, String containerType, int windowId, long openSeq,
            int slotCount, String layoutDigest, long openedAtTick, long contentRevision, List<Ae2Entry> entries) {

        public TerminalRead {
            Objects.requireNonNull(worldKey, "worldKey");
            Objects.requireNonNull(gridIdentity, "gridIdentity");
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(containerType, "containerType");
            Objects.requireNonNull(layoutDigest, "layoutDigest");
            Objects.requireNonNull(entries, "entries");
            if (contentRevision < 0 || windowId < 0 || openSeq < 0 || slotCount < 0) {
                throw new IllegalArgumentException("window/revision fields must be non-negative");
            }
            entries = List.copyOf(entries);
            if (faultState != null && !(faultState == Ae2SyncState.UNBOUND
                    || faultState == Ae2SyncState.PERMISSION_DENIED || faultState == Ae2SyncState.OUT_OF_RANGE
                    || faultState == Ae2SyncState.WINDOW_INTERRUPTED || faultState == Ae2SyncState.UNAVAILABLE)) {
                throw new IllegalArgumentException("invalid terminal fault state");
            }
        }

        public static TerminalRead fault(Ae2SyncState state) {
            return new TerminalRead(false, Objects.requireNonNull(state, "state"), "", "", new WorldPos(0,
                    new BlockPos(0, 0, 0)), "", 0, 0L, 0, "", -1L, 0L, List.of());
        }

        public static TerminalRead healthy(String worldKey, String gridIdentity, WorldPos target,
                String containerType, int windowId, long openSeq, int slotCount, String layoutDigest,
                long openedAtTick, long contentRevision, List<Ae2Entry> entries) {
            return new TerminalRead(true, null, worldKey, gridIdentity, target, containerType, windowId, openSeq,
                    slotCount, layoutDigest, openedAtTick, contentRevision, entries);
        }
    }

    private static final class Session {
        final long openSeq;
        final long openedAtTick;
        long contentRevision;
        long stableSinceTick;

        Session(long openSeq, long openedAtTick, long contentRevision, long stableSinceTick) {
            this.openSeq = openSeq;
            this.openedAtTick = openedAtTick;
            this.contentRevision = contentRevision;
            this.stableSinceTick = stableSinceTick;
        }
    }

    private final Ae2TerminalCatalog catalog;
    private final TerminalSource source;
    private final ApiProbe apiProbe;
    private final Map<StorageId, Session> sessions = new HashMap<>();

    public Ae2TerminalBridge(Ae2TerminalCatalog catalog, TerminalSource source) {
        this(catalog, source, Ae2TerminalBridge::detectPublicApi);
    }

    public Ae2TerminalBridge(Ae2TerminalCatalog catalog, TerminalSource source, ApiProbe apiProbe) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.source = Objects.requireNonNull(source, "source");
        this.apiProbe = Objects.requireNonNull(apiProbe, "apiProbe");
    }

    /**
     * Public AE2 API presence/version probe; no internal class is referenced. Unknown API versions
     * fail closed as unavailable rather than guessing a layout.
     */
    public static boolean detectPublicApi() {
        String[] publicTypes = {"appeng.api.AEApi", "appeng.api.networking.IGrid",
                "appeng.api.storage.ITerminalHost"};
        try {
            ClassLoader loader = Ae2TerminalBridge.class.getClassLoader();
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
    public Optional<Ae2TerminalObservation> observe(StorageRef ref, long tick) {
        if (ref == null || ref.id() == null || !Ae2Codes.PROVIDER_ID.equals(ref.providerId())) {
            return Optional.of(Ae2TerminalObservation.unknown(Ae2SyncState.UNBOUND, Math.max(tick, 0L), 0L,
                    Ae2Codes.RTS_RES_003));
        }
        StorageId id = ref.id();
        if (tick < 0L) {
            return Optional.of(Ae2TerminalObservation.unknown(Ae2SyncState.UNBOUND, 0L, 0L, Ae2Codes.RTS_RES_013));
        }
        boolean apiAvailable;
        try {
            apiAvailable = apiProbe.available();
        } catch (Throwable failure) {
            if (failure instanceof VirtualMachineError || failure instanceof ThreadDeath) {
                if (failure instanceof Error error) {
                    throw error;
                }
            }
            apiAvailable = false;
        }
        if (!apiAvailable) {
            sessions.remove(id);
            return Optional.of(Ae2TerminalObservation.unknown(Ae2SyncState.UNAVAILABLE, tick, 0L,
                    Ae2Codes.RTS_RES_003));
        }
        TerminalRead read;
        try {
            read = source.read(ref, tick);
        } catch (Throwable failure) {
            if (failure instanceof VirtualMachineError || failure instanceof ThreadDeath) {
                if (failure instanceof Error error) {
                    throw error;
                }
            }
            sessions.remove(id);
            return Optional.of(Ae2TerminalObservation.unknown(Ae2SyncState.UNAVAILABLE, tick, 0L,
                    Ae2Codes.RTS_RES_003));
        }
        if (read == null) {
            sessions.remove(id);
            return Optional.of(Ae2TerminalObservation.unknown(Ae2SyncState.UNAVAILABLE, tick, 0L,
                    Ae2Codes.RTS_RES_003));
        }
        long revision = read.contentRevision();
        if (read.faultState() != null) {
            sessions.remove(id);
            return Optional.of(Ae2TerminalObservation.unknown(read.faultState(), tick, revision,
                    Ae2Codes.defaultDiagnostic(read.faultState())));
        }
        if (!Ae2Codes.isSupportedTerminalType(read.containerType())) {
            sessions.remove(id);
            return Optional.of(Ae2TerminalObservation.unknown(Ae2SyncState.UNAVAILABLE, tick, revision,
                    Ae2Codes.RTS_RES_003));
        }
        if (!read.serverConfirmed() || read.windowId() <= 0 || read.openSeq() <= 0 || read.slotCount() <= 0
                || read.layoutDigest().isBlank() || read.layoutDigest().length() > 256
                || read.layoutDigest().chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
            sessions.remove(id);
            return Optional.of(Ae2TerminalObservation.unknown(Ae2SyncState.UNBOUND, tick, revision,
                    Ae2Codes.RTS_RES_005));
        }
        Optional<Ae2GridKey> maybeGrid = Ae2GridKey.confirmed(read.worldKey(), read.gridIdentity());
        if (maybeGrid.isEmpty()) {
            sessions.remove(id);
            return Optional.of(Ae2TerminalObservation.unknown(Ae2SyncState.UNBOUND, tick, revision,
                    Ae2Codes.RTS_RES_013));
        }
        Ae2GridKey grid = maybeGrid.get();
        Ae2TerminalRef terminal = new Ae2TerminalRef(read.containerType(), read.target());
        if (!terminal.supported()) {
            sessions.remove(id);
            return Optional.of(Ae2TerminalObservation.unknown(Ae2SyncState.UNAVAILABLE, tick, revision,
                    Ae2Codes.RTS_RES_003));
        }
        StorageId expectedId = Ae2TerminalIdentity.storageIdFor(grid, terminal.terminalType());
        if (!expectedId.equals(id)) {
            sessions.remove(id);
            return Optional.of(Ae2TerminalObservation.unknown(Ae2SyncState.UNBOUND, tick, revision,
                    Ae2Codes.RTS_RES_005));
        }
        WindowIdentity window = new WindowIdentity(read.target(), read.containerType(), read.windowId(),
                read.openSeq(), read.slotCount(), read.layoutDigest());
        Ae2TerminalCatalog.BindResult bound = catalog.bind(terminal, grid, read.openSeq(), window);
        if (!bound.success()) {
            sessions.remove(id);
            return Optional.of(Ae2TerminalObservation.unknown(Ae2SyncState.UNBOUND, tick, revision,
                    bound.diagnosticCode()));
        }
        Ae2TerminalIdentity identity = bound.identity().orElseThrow();
        Session session = sessions.get(id);
        if (session == null || session.openSeq != read.openSeq()) {
            long opened = read.openedAtTick() >= 0L ? read.openedAtTick() : tick;
            session = new Session(read.openSeq(), opened, read.contentRevision(), tick);
            sessions.put(id, session);
        } else if (read.contentRevision() != session.contentRevision) {
            session.contentRevision = read.contentRevision();
            session.stableSinceTick = tick;
        }
        if (tick - session.openedAtTick > SYNC_TIMEOUT_TICKS) {
            return Optional.of(new Ae2TerminalObservation(identity, Ae2SyncState.WINDOW_INTERRUPTED, tick,
                    revision, List.of(), false, false, Ae2Codes.RTS_EXEC_020));
        }
        boolean minOpenElapsed = tick - session.openedAtTick >= SYNC_MIN_TICKS;
        boolean stableElapsed = tick - session.stableSinceTick >= SYNC_STABLE_TICKS;
        if (minOpenElapsed && stableElapsed) {
            boolean empty = read.entries().stream().allMatch(entry -> entry == null || entry.count() == 0L);
            if (empty) {
                return Optional.of(Ae2TerminalObservation.emptyConfirmed(identity, tick, revision));
            }
            return Optional.of(Ae2TerminalObservation.confirmed(identity, tick, revision, read.entries()));
        }
        Ae2SyncState state = tick - session.openedAtTick <= 0L ? Ae2SyncState.OPENING : Ae2SyncState.SYNCING;
        return Optional.of(new Ae2TerminalObservation(identity, state, tick, revision, List.of(), false, false,
                Ae2Codes.RTS_RES_013));
    }

    @Override
    public boolean matches(StorageRef ref, Ae2TerminalIdentity identity) {
        if (ref == null || ref.id() == null || identity == null
                || !Ae2Codes.PROVIDER_ID.equals(ref.providerId())
                || !ref.id().equals(identity.storageId()) || !identity.terminal().supported()) {
            return false;
        }
        Optional<Ae2TerminalIdentity> bound = catalog.find(ref.id());
        if (bound.isEmpty()) {
            return false;
        }
        Ae2TerminalIdentity expected = bound.get();
        return expected.grid().equals(identity.grid())
                && expected.terminal().terminalType().equals(identity.terminal().terminalType())
                && identity.bindingSeq() >= expected.bindingSeq();
    }
}
