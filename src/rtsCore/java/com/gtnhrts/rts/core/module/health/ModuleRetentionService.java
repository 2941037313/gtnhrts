package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Read-only retention inventory projection; never deletes, overwrites, recovers or reads files directly. */
public final class ModuleRetentionService {
    private final ModuleDataInventory inventory;
    private final ModuleHealthDiagnostics diagnostics;

    public ModuleRetentionService(ModuleDataInventory inventory, ModuleHealthDiagnostics diagnostics) {
        this.inventory = Objects.requireNonNull(inventory, "inventory");
        this.diagnostics = diagnostics;
    }

    public ModuleRetentionStatus refresh(ModuleId id, long tick) {
        Objects.requireNonNull(id, "id");
        if (tick < 0) throw new IllegalArgumentException("negative tick");
        List<ModuleDataRef> refs;
        boolean scanFailed = false;
        try {
            List<ModuleDataRef> scanned = inventory.scan(id);
            if (scanned == null) throw new IllegalStateException("inventory returned null");
            refs = List.copyOf(scanned);
        } catch (Throwable failure) {
            scanFailed = true;
            refs = List.of();
        }
        boolean unreadable = scanFailed;
        boolean tooNew = false;
        boolean recovery = false;
        boolean present = scanFailed;
        for (ModuleDataRef ref : refs) {
            if (ref == null) {
                unreadable = true;
                present = true;
                continue;
            }
            if ("UNREADABLE".equalsIgnoreCase(ref.versionState())) unreadable = true;
            if ("TOO_NEW".equalsIgnoreCase(ref.versionState())) tooNew = true;
            if (ref.backupAvailable() || ref.quarantined()) recovery = true;
            if (ref.exists() || ref.backupAvailable() || ref.quarantined()) present = true;
        }
        boolean problem = unreadable || tooNew;
        String reason = problem ? "RTS-MOD-008" : null;
        if (problem && diagnostics != null) {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("moduleId", id.value());
            fields.put("unreadable", String.valueOf(unreadable));
            fields.put("tooNew", String.valueOf(tooNew));
            fields.put("dataRefs", String.valueOf(refs.size()));
            diagnostics.emit(id.value(), "RTS-MOD-008", "rts.core.module.dataUnreadable", Severity.WARN, tick, fields);
        }
        return new ModuleRetentionStatus(id, present, unreadable, tooNew, recovery, true, refs, reason, tick);
    }
}
