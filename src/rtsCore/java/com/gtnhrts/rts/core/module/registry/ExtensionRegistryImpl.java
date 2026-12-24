package com.gtnhrts.rts.core.module.registry;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.ext.Contribution;
import com.gtnhrts.rts.api.ext.ExtensionPoint;
import com.gtnhrts.rts.api.ext.ExtensionRegistry;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/** Ordered, owner-checked contribution registry. Higher priority sorts first; ties keep contribution order. */
public final class ExtensionRegistryImpl implements ExtensionRegistry {

    private final List<Stored> contributions;
    private final ModuleId caller;
    private final DiagnosticSink diagnostics;
    private final AtomicLong seq;

    public ExtensionRegistryImpl(DiagnosticSink diagnostics) {
        this(new ArrayList<>(), null, diagnostics, new AtomicLong());
    }

    ExtensionRegistryImpl(DiagnosticSink diagnostics, AtomicLong seq) {
        this(new ArrayList<>(), null, diagnostics, seq);
    }

    private ExtensionRegistryImpl(List<Stored> contributions, ModuleId caller,
            DiagnosticSink diagnostics, AtomicLong seq) {
        this.contributions = contributions;
        this.caller = caller;
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.seq = seq;
    }

    ExtensionRegistryImpl forModule(ModuleId owner) {
        return new ExtensionRegistryImpl(contributions, Objects.requireNonNull(owner, "owner"), diagnostics, seq);
    }

    @Override
    public <T> void contribute(Contribution<T> contribution) {
        Objects.requireNonNull(contribution, "contribution");
        ModuleId owner = contribution.owner();
        if (caller != null && !caller.equals(owner)) {
            deny(owner, contribution.point().id(), "owner-mismatch");
            return;
        }
        synchronized (contributions) {
            for (Stored existing : contributions) {
                if (existing.pointId().equals(contribution.point().id())
                        && existing.owner().equals(owner)
                        && Objects.equals(existing.value(), contribution.value())) {
                    deny(owner, contribution.point().id(), "duplicate-contribution");
                    return;
                }
            }
            contributions.add(new Stored(contribution.point().id(), owner, contribution));
        }
    }

    @Override
    public <T> List<Contribution<T>> contributions(ExtensionPoint<T> point) {
        Objects.requireNonNull(point, "point");
        List<Contribution<T>> result = new ArrayList<>();
        synchronized (contributions) {
            for (Stored stored : contributions) {
                if (stored.pointId().equals(point.id()) && point.type().isInstance(stored.contribution().value())) {
                    result.add(cast(stored.contribution()));
                }
            }
        }
        result.sort(Comparator.comparingInt((Contribution<T> c) -> c.priority()).reversed());
        return Collections.unmodifiableList(result);
    }

    /** Removes every contribution owned by a stopped/failed module. */
    public void removeOwner(ModuleId owner) {
        Objects.requireNonNull(owner, "owner");
        synchronized (contributions) {
            contributions.removeIf(stored -> stored.owner().equals(owner));
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> Contribution<T> cast(Contribution<?> contribution) {
        return (Contribution<T>) contribution;
    }

    private void deny(ModuleId owner, String pointId, String detail) {
        String safePoint = pointId == null ? "" : pointId;
        diagnostic(owner, "RTS-MOD-010", "rts.core.module.registrationDenied", detail + ":" + safePoint);
    }

    private void diagnostic(ModuleId owner, String code, String messageKey, String detail) {
        java.util.Map<String, String> fields = new java.util.LinkedHashMap<>();
        fields.put("detail", detail == null ? "" : detail);
        fields.put("messageKey", messageKey);
        diagnostics.emit(new DiagnosticEvent(seq.incrementAndGet(), 0L, owner.value(), code,
                Severity.WARN, null, "module", fields, null, null));
    }

    private record Stored(String pointId, ModuleId owner, Contribution<?> contribution) {
        Object value() {
            return contribution.value();
        }
    }
}
