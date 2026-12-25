package com.gtnhrts.rts.autocore.storage.registry;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Read-only access evaluation: live descriptor, declared capabilities, network facts, then vetoes. */
public final class StorageAccessEvaluator {

    public static final String RESOURCE_DENIED = "RTS-RES-003";
    public static final String NETWORK_UNKNOWN = "RTS-RES-013";
    private final DiagnosticSink diagnostics;

    public StorageAccessEvaluator(DiagnosticSink diagnostics) {
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    public StorageAccessEvaluator() {
        this(event -> { });
    }

    public StorageAccessDecision evaluate(StorageCatalogEntry entry, StorageIntent intent,
            ProviderDescriptorRegistry descriptors, List<? extends StorageAccessVeto> vetoes, long tick) {
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(intent, "intent");
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        StorageProviderDescriptor descriptor = descriptors == null ? null
                : descriptors.find(entry.providerId()).orElse(null);
        StorageAccessDecision base = baseDecision(entry, intent, descriptor);
        if (!base.allowed()) {
            return base;
        }
        if (vetoes == null) {
            return base;
        }
        for (StorageAccessVeto veto : vetoes) {
            if (veto == null) {
                continue;
            }
            Optional<StorageAccessDecision> outcome;
            try {
                outcome = veto.veto(entry, intent, tick);
            } catch (Throwable failure) {
                if (failure instanceof ThreadDeath) {
                    throw (ThreadDeath) failure;
                }
                diagnostic(entry, "vetoFailed");
                return StorageAccessDecision.deny(StorageAccessMode.DENIED, RESOURCE_DENIED,
                        "rts.core.storage.vetoFailed");
            }
            if (outcome == null) {
                diagnostic(entry, "vetoReturnedNull");
                return StorageAccessDecision.deny(StorageAccessMode.DENIED, RESOURCE_DENIED,
                        "rts.core.storage.vetoFailed");
            }
            if (outcome.isEmpty()) {
                continue;
            }
            StorageAccessDecision decision = outcome.get();
            StorageAccessMode effective = base.effectiveMode().min(decision.effectiveMode());
            boolean enough = intent == StorageIntent.READ
                    ? effective != StorageAccessMode.DENIED : effective == StorageAccessMode.READ_WRITE;
            if (!decision.allowed() || !enough) {
                String code = decision.reasonCode().trim().isEmpty() ? RESOURCE_DENIED : decision.reasonCode();
                String key = decision.messageKey().trim().isEmpty() ? "rts.core.storage.denied" : decision.messageKey();
                if (effective == StorageAccessMode.DENIED) {
                    effective = StorageAccessMode.DENIED;
                }
                return StorageAccessDecision.deny(effective, code, key);
            }
            if (!decision.reasonCode().isEmpty() || !decision.messageKey().isEmpty()) {
                return new StorageAccessDecision(true, effective, decision.reasonCode(), decision.messageKey());
            }
            return StorageAccessDecision.allow(effective);
        }
        return base;
    }

    private StorageAccessDecision baseDecision(StorageCatalogEntry entry, StorageIntent intent,
            StorageProviderDescriptor descriptor) {
        if (!entry.providerRegistered() || descriptor == null) {
            return deny(StorageAccessMode.DENIED, "unregisteredProvider");
        }
        if (descriptor.category() != entry.category() && entry.category() != StorageCategory.UNKNOWN) {
            return deny(StorageAccessMode.READ_ONLY, "categoryMismatch");
        }
        StorageAccessMode effective = entry.accessMode().min(descriptor.maxAccess());
        if (effective == StorageAccessMode.DENIED) {
            return deny(StorageAccessMode.DENIED, "accessDenied");
        }
        if (intent == StorageIntent.READ) {
            if (!entry.capabilities().contains(StorageCapability.READ)
                    || !descriptor.capabilities().contains(StorageCapability.READ)) {
                return deny(effective, "readCapabilityMissing");
            }
            return StorageAccessDecision.allow(effective);
        }
        if (entry.category() == StorageCategory.UNKNOWN) {
            return deny(StorageAccessMode.READ_ONLY, "unknownStorage");
        }
        if (descriptor.maxAccess() != StorageAccessMode.READ_WRITE) {
            return deny(descriptor.maxAccess(), "writeRequiresReadWrite");
        }
        boolean networkRequired = descriptor.networkScoped() || descriptor.requiresNetworkIdentity();
        if (networkRequired && !entry.networkKnown()) {
            return new StorageAccessDecision(false, StorageAccessMode.READ_ONLY, NETWORK_UNKNOWN,
                    "rts.core.storage.networkUnknown");
        }
        StorageCapability required = intent.requiredCapability();
        if (!entry.capabilities().contains(required) || !descriptor.capabilities().contains(required)) {
            return deny(StorageAccessMode.READ_ONLY, "missingCapability");
        }
        if (entry.accessMode() != StorageAccessMode.READ_WRITE) {
            return deny(effective == StorageAccessMode.READ_ONLY ? StorageAccessMode.READ_ONLY
                    : StorageAccessMode.DENIED, "writeRequiresReadWrite");
        }
        return StorageAccessDecision.allow(StorageAccessMode.READ_WRITE);
    }

    private StorageAccessDecision deny(StorageAccessMode mode, String reason) {
        return StorageAccessDecision.deny(mode, RESOURCE_DENIED, "rts.core.storage." + reason);
    }

    private void diagnostic(StorageCatalogEntry entry, String reason) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("storage_id", entry.id().value());
        fields.put("provider_id", entry.providerId());
        fields.put("reason", reason);
        try {
            diagnostics.emit(new DiagnosticEvent(0L, 0L, "core.storage.registry", RESOURCE_DENIED,
                    Severity.WARN, null, "rts", fields, null, null));
        } catch (RuntimeException ignored) {
        }
    }
}
