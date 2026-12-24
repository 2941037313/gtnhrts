package com.gtnhrts.rts.test.core.module.health.testkit;

import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.module.health.ModuleDataInventory;
import com.gtnhrts.rts.core.module.health.ModuleDataRef;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class FakeDataInventory implements ModuleDataInventory {
    private final Map<ModuleId, List<ModuleDataRef>> refs = new LinkedHashMap<>();
    public boolean failScan;
    public FakeDataInventory put(ModuleId id, ModuleDataRef... values) { refs.put(id, List.of(values)); return this; }
    @Override public List<ModuleDataRef> scan(ModuleId id) {
        if (failScan) throw new IllegalStateException("inventory unreadable");
        return refs.getOrDefault(id, List.of());
    }
}
