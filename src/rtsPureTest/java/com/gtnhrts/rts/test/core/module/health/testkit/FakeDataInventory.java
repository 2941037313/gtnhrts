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
    public boolean returnNull;
    public FakeDataInventory put(ModuleId id, ModuleDataRef... values) { refs.put(id, java.util.Arrays.asList(values)); return this; }
    @Override public List<ModuleDataRef> scan(ModuleId id) {
        if (failScan) throw new IllegalStateException("inventory unreadable");
        if (returnNull) return null;
        return refs.getOrDefault(id, List.of());
    }
}
