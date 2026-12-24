package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.api.module.ModuleId;
import java.util.List;

/** Read-only inventory port implemented by P009/P014 adapter; never mutates or lists real files here. */
@FunctionalInterface
public interface ModuleDataInventory {
    List<ModuleDataRef> scan(ModuleId id);
}
