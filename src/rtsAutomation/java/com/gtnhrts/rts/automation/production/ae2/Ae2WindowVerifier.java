package com.gtnhrts.rts.automation.production.ae2;

import com.gtnhrts.rts.api.plan.Ae2Request;
import java.util.Objects;

/**
 * Read-only window identity/interruption verifier. Window loss, theft by another session or player
 * close is explicit (RTS-EXEC-020); security denial/range is explicit (018). It never clicks or
 * reopens/switches a terminal and never fabricates an OPEN window from a missing observation.
 */
public final class Ae2WindowVerifier {
    public enum State { OPEN, INTERRUPTED, PERMISSION_DENIED, OUT_OF_RANGE, UNAVAILABLE }

    public record WindowFact(State state, String windowRef, String terminalRef, long observedAtTick) {
        public WindowFact {
            Objects.requireNonNull(state, "state");
            windowRef = windowRef == null ? "" : windowRef;
            terminalRef = terminalRef == null ? "" : terminalRef;
            if (windowRef.length() > 160 || terminalRef.length() > 256)
                throw new IllegalArgumentException("window reference too long");
            if (windowRef.chars().anyMatch(c -> c < 0x20 || c == 0x7f)
                    || terminalRef.chars().anyMatch(c -> c < 0x20 || c == 0x7f))
                throw new IllegalArgumentException("window reference contains control characters");
            if (observedAtTick < 0L) throw new IllegalArgumentException("observedAtTick must be >= 0");
            if (state == State.OPEN && (windowRef.isBlank() || terminalRef.isBlank()))
                throw new IllegalArgumentException("OPEN window needs non-blank references");
        }

        public static WindowFact open(String windowRef, String terminalRef, long tick) {
            return new WindowFact(State.OPEN, windowRef, terminalRef, tick);
        }

        public static WindowFact interrupted(String terminalRef, long tick) {
            return new WindowFact(State.INTERRUPTED, "", terminalRef, tick);
        }

        public static WindowFact denied(State state, String windowRef, String terminalRef, long tick) {
            if (state != State.PERMISSION_DENIED && state != State.OUT_OF_RANGE)
                throw new IllegalArgumentException("denied requires permission/range state");
            return new WindowFact(state, windowRef, terminalRef, tick);
        }

        public static WindowFact unavailable(String terminalRef, long tick) {
            return new WindowFact(State.UNAVAILABLE, "", terminalRef, tick);
        }
    }

    public record Result(WindowFact fact, boolean openConfirmed, String code, String detail) {
        public Result {
            Objects.requireNonNull(fact, "fact");
            Objects.requireNonNull(code, "code");
            if (detail == null || detail.isBlank() || detail.length() > 96)
                throw new IllegalArgumentException("detail must be a bounded stable token");
            if (openConfirmed != code.isEmpty())
                throw new IllegalArgumentException("confirmed result carries no failure code");
        }
    }

    @FunctionalInterface
    public interface WindowSource {
        WindowFact read(Ae2Request request, long tick);
    }

    private final WindowSource source;

    public Ae2WindowVerifier(WindowSource source) {
        this.source = Objects.requireNonNull(source, "source");
    }

    public WindowFact read(Ae2Request request, long tick) {
        Objects.requireNonNull(request, "request");
        if (tick < 0L) throw new IllegalArgumentException("tick must be >= 0");
        try {
            WindowFact fact = source.read(request, tick);
            return fact == null ? WindowFact.unavailable(request.terminalRef(), tick) : fact;
        } catch (RuntimeException unavailable) {
            return WindowFact.unavailable(request.terminalRef(), tick);
        }
    }

    public Result verify(Ae2Request request, long tick) {
        Objects.requireNonNull(request, "request");
        WindowFact fact = read(request, tick);
        if (fact.state() == State.PERMISSION_DENIED || fact.state() == State.OUT_OF_RANGE)
            return new Result(fact, false, "RTS-EXEC-018", "windowPermissionOrRange");
        if (fact.state() == State.INTERRUPTED)
            return new Result(fact, false, "RTS-EXEC-020", "windowInterrupted");
        if (fact.state() == State.UNAVAILABLE)
            return new Result(fact, false, "RTS-EXEC-020", "windowUnavailable");
        if (!fact.terminalRef().equals(request.terminalRef()))
            return new Result(fact, false, "RTS-EXEC-020", "windowTerminalMismatch");
        if (fact.observedAtTick() > tick)
            return new Result(fact, false, "RTS-EXEC-020", "windowObservationFuture");
        return new Result(fact, true, "", "windowConfirmed");
    }
}
