package com.gtnhrts.rts.automation.interact.diag;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.world.*;
import java.util.*;

/** Stateless deterministic attribution and report assembly; never guesses an unknown failure code. */
public final class InteractionDiagFactory {
    private static final Set<String> TARGET_PATH_EXPLICIT = Set.of(InteractionDiagCodes.TARGET_NOT_FOUND,
            InteractionDiagCodes.TARGET_UNREACHABLE, InteractionDiagCodes.AIM_BLOCKED, InteractionDiagCodes.NO_PATH,
            InteractionDiagCodes.STUCK);
    private static final Set<String> EXPLICIT_ONLY = Set.of(InteractionDiagCodes.INPUT_OWNERSHIP_CONFLICT,
            InteractionDiagCodes.UNSUPPORTED, InteractionDiagCodes.CANCELLED, InteractionDiagCodes.REPLAY_FORBIDDEN);
    private static final Set<String> EVENT_KEYS = Set.of("phase", "window.confirmed", "window.id", "window.expectedId",
            "window.openSeq", "window.slotCount", "window.synced", "window.mismatch", "click.status", "click.accepted",
            "cursor.present", "cursor.count", "control.owner", "snapshot.confidence", "stage", "code", "attempt");
    private InteractionDiagFactory() { }
    public static String classify(InteractionDiagFacts facts) {
        return resolve(facts, InteractionDiagPolicy.standard());
    }
    public static InteractionDiagReport report(InteractionDiagFacts facts, InteractionDiagPolicy policy) {
        Objects.requireNonNull(policy, "policy");
        String code = resolve(facts, policy);
        Severity severity = InteractionDiagCodes.severity(code);
        String titleKey = InteractionDiagCodes.titleKey(code);
        List<DiagnosticField> viewFields = viewFields(facts, policy);
        boolean sensitive = viewFields.stream().anyMatch(DiagnosticField::sensitive);
        InteractionDiagEntry entry = new InteractionDiagEntry(code, facts.phase(), severity, titleKey, viewFields, sensitive,
                facts.observedAtTick());
        String reportId = "interact:" + facts.sessionId() + ":" + code + ":" + facts.observedAtTick();
        DiagnosticView view = new DiagnosticView("interactdiag:" + reportId, code, null, severity, titleKey, viewFields,
                List.of(), sensitive, null);
        Map<String, String> eventFields = eventFields(facts, policy);
        InteractionDiagEvent event = new InteractionDiagEvent(facts.sessionId(), facts.operationId(), code, severity,
                eventFields, facts.observedAtTick());
        return new InteractionDiagReport(reportId, facts.sessionId(), facts.operationId(), entry, facts.window(), view, event);
    }
    private static String resolve(InteractionDiagFacts facts, InteractionDiagPolicy policy) {
        Objects.requireNonNull(facts, "facts"); Objects.requireNonNull(policy, "policy");
        for (String value : facts.extra().values()) if (value.length() > policy.maxValueChars())
            throw new IllegalArgumentException("extra diagnostic field exceeds policy value length");
        String natural = natural(facts);
        String explicit = facts.reasonCode();
        if (explicit == null) {
            if (natural == null) throw new IllegalArgumentException("interaction facts cannot be classified without an explicit code");
            return natural;
        }
        if (!InteractionDiagCodes.isKnown(explicit)) throw new IllegalArgumentException("unknown interaction diagnostic code");
        if (TARGET_PATH_EXPLICIT.contains(explicit) && !isStale(facts)) return explicit;
        if (natural != null) {
            if (natural.equals(explicit)) return explicit;
            throw new IllegalArgumentException("explicit diagnostic code contradicts interaction facts");
        }
        if (TARGET_PATH_EXPLICIT.contains(explicit) || EXPLICIT_ONLY.contains(explicit)) return explicit;
        throw new IllegalArgumentException("explicit diagnostic code is not supported by interaction facts");
    }
    private static boolean usable(Observation o) {
        return o != null && (o.confidence() == Confidence.OBSERVED || o.confidence() == Confidence.CONFIRMED);
    }
    private static String natural(InteractionDiagFacts f) {
        if (isStale(f)) return InteractionDiagCodes.SNAPSHOT_STALE;
        WindowEvidence w = f.window();
        if (w != null && w.state() == SessionState.FAILED && (w.actual() == null || !w.mismatches().isEmpty()))
            return InteractionDiagCodes.WINDOW_LOST;
        if (w == null || w.actual() == null || w.actual().windowId() == 0 || !w.fullySynced()
                || w.state() == SessionState.OPENING || w.state() == SessionState.FAILED || w.state() == SessionState.CLOSED)
            return InteractionDiagCodes.WINDOW_NOT_CONFIRMED;
        if (!w.mismatches().isEmpty()) return InteractionDiagCodes.WRONG_WINDOW;
        ClickReceipt click = f.click();
        if (click != null && click.status() != null) {
            switch (click.status()) {
                case REJECTED -> { return InteractionDiagCodes.CLICK_REJECTED; }
                case TIMEOUT, UNKNOWN -> { return InteractionDiagCodes.CLICK_TIMEOUT_UNKNOWN; }
                case PARTIAL -> { return InteractionDiagCodes.PARTIAL; }
                case NOT_SENT -> {
                    return f.controlOwner() != null && f.controlOwner() != ControlOwner.AUTO ? InteractionDiagCodes.YIELDED
                            : InteractionDiagCodes.CANCELLED;
                }
                case ACCEPTED -> { }
                default -> throw new IllegalArgumentException("unknown click status");
            }
        }
        CursorView cursor = w.cursor() != null ? w.cursor() : f.close() == null ? null : f.close().cursor();
        if ((f.close() != null && f.close().status() == CloseStatus.CURSOR_PENDING) || (cursor != null && cursor.count() > 0))
            return InteractionDiagCodes.CURSOR_BLOCKED;
        if ((f.controlOwner() != null && f.controlOwner() != ControlOwner.AUTO) || w.state() == SessionState.YIELDED)
            return InteractionDiagCodes.YIELDED;
        return null;
    }
    private static boolean isStale(InteractionDiagFacts f) {
        boolean stale = f.observation() == null || !usable(f.observation());
        WindowEvidence w = f.window();
        if (w != null && w.observation() != null)
            stale |= !usable(w.observation()) || w.observation().observedAtTick() != f.observedAtTick();
        if (f.click() != null && f.click().observed() != null)
            stale |= !usable(f.click().observed()) || f.click().observed().observedAtTick() != f.observedAtTick();
        if (f.close() != null && f.close().observed() != null)
            stale |= !usable(f.close().observed()) || f.close().observed().observedAtTick() != f.observedAtTick();
        return stale;
    }
    private static String clip(String value, InteractionDiagPolicy policy) {
        if (value == null) return "";
        return value.length() <= policy.maxValueChars() ? value : value.substring(0, policy.maxValueChars());
    }
    private static DiagnosticField field(String key, String value, boolean sensitive, InteractionDiagPolicy policy) {
        return new DiagnosticField(key, "rts.automation.interact.diag.field." + key, clip(value, policy), sensitive);
    }
    private static String bool(boolean value) { return Boolean.toString(value); }
    private static List<DiagnosticField> viewFields(InteractionDiagFacts f, InteractionDiagPolicy policy) {
        List<DiagnosticField> out = new ArrayList<>();
        WindowEvidence w = f.window();
        out.add(field("phase", f.phase().name(), false, policy));
        if (w != null) {
            WindowIdentity actual = w.actual(), expected = w.expected();
            out.add(field("window.confirmed", bool(w.confirmed()), false, policy));
            out.add(field("window.id", actual == null ? "0" : Integer.toString(actual.windowId()), false, policy));
            out.add(field("window.expectedId", expected == null ? "0" : Integer.toString(expected.windowId()), false, policy));
            out.add(field("window.openSeq", actual == null ? Long.toString(expected == null ? 0L : expected.openSeq()) : Long.toString(actual.openSeq()), false, policy));
            out.add(field("window.slotCount", Integer.toString(w.observedSlotCount()), false, policy));
            out.add(field("window.layoutDigest", actual == null ? "" : actual.layoutDigest(), false, policy));
            out.add(field("window.synced", bool(w.fullySynced()), false, policy));
            List<IdentityCheck> mm = w.mismatches();
            StringBuilder mismatch = new StringBuilder();
            for (IdentityCheck check : mm) { if (mismatch.length() > 0) mismatch.append(','); mismatch.append(check.name()); }
            out.add(field("window.mismatch", mm.isEmpty() ? "none" : mismatch.toString(), false, policy));
        }
        if (f.click() != null) {
            out.add(field("click.status", f.click().status().name(), false, policy));
            out.add(field("click.accepted", Integer.toString(f.click().acceptedCount()), false, policy));
        }
        CursorView cursor = w != null && w.cursor() != null ? w.cursor() : f.close() == null ? null : f.close().cursor();
        if (cursor != null) {
            out.add(field("cursor.present", bool(cursor.count() > 0), false, policy));
            out.add(field("cursor.count", Integer.toString(cursor.count()), false, policy));
        }
        if (f.controlOwner() != null) out.add(field("control.owner", f.controlOwner().name(), false, policy));
        if (f.observation() != null) out.add(field("snapshot.confidence", f.observation().confidence().name(), false, policy));
        out.add(field("snapshot.tick", Long.toString(f.observedAtTick()), false, policy));
        if (w != null && w.target() != null) {
            if (policy.includeTargetPosition()) {
                WorldPos pos = w.target().pos();
                out.add(field("target.pos", "d" + pos.dimension() + ":" + pos.pos().x() + "," + pos.pos().y() + "," + pos.pos().z(), true, policy));
            }
            if (!w.target().expectedType().isBlank()) out.add(field("target.type", w.target().expectedType(), false, policy));
        }
        for (Map.Entry<String, String> e : f.extra().entrySet()) out.add(field(e.getKey(), e.getValue(), false, policy));
        if (out.size() > policy.maxFields()) out = new ArrayList<>(out.subList(0, policy.maxFields()));
        return Collections.unmodifiableList(out);
    }
    private static Map<String, String> eventFields(InteractionDiagFacts f, InteractionDiagPolicy policy) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        WindowEvidence w = f.window();
        out.put("phase", clip(f.phase().name(), policy));
        if (w != null) {
            WindowIdentity actual = w.actual(), expected = w.expected();
            out.put("window.confirmed", bool(w.confirmed()));
            out.put("window.id", actual == null ? "0" : Integer.toString(actual.windowId()));
            out.put("window.expectedId", expected == null ? "0" : Integer.toString(expected.windowId()));
            out.put("window.openSeq", actual == null ? Long.toString(expected == null ? 0L : expected.openSeq()) : Long.toString(actual.openSeq()));
            out.put("window.slotCount", Integer.toString(w.observedSlotCount()));
            out.put("window.synced", bool(w.fullySynced()));
            StringBuilder mismatch = new StringBuilder();
            for (IdentityCheck check : w.mismatches()) { if (mismatch.length() > 0) mismatch.append(','); mismatch.append(check.name()); }
            out.put("window.mismatch", mismatch.length() == 0 ? "none" : mismatch.toString());
        }
        if (f.click() != null) {
            out.put("click.status", clip(f.click().status().name(), policy));
            out.put("click.accepted", bool(f.click().status() == ClickStatus.ACCEPTED));
        }
        CursorView cursor = w != null && w.cursor() != null ? w.cursor() : f.close() == null ? null : f.close().cursor();
        if (cursor != null) { out.put("cursor.present", bool(cursor.count() > 0)); out.put("cursor.count", Integer.toString(cursor.count())); }
        if (f.controlOwner() != null) out.put("control.owner", clip(f.controlOwner().name(), policy));
        if (f.observation() != null) out.put("snapshot.confidence", clip(f.observation().confidence().name(), policy));
        for (Map.Entry<String, String> e : f.extra().entrySet()) if (EVENT_KEYS.contains(e.getKey())) out.put(e.getKey(), clip(e.getValue(), policy));
        LinkedHashMap<String, String> bounded = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : out.entrySet()) {
            if (!EVENT_KEYS.contains(e.getKey())) continue;
            if (bounded.size() >= 14) break;
            bounded.put(e.getKey(), clip(e.getValue(), policy));
        }
        return Collections.unmodifiableMap(bounded);
    }
}
