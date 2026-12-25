package com.gtnhrts.rts.autocore.fluid;

import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.SlotRef;
import java.util.ArrayList;
import java.util.List;

/** Empty-shell return permission; actual placement/receipt is P041/P042, never guessed here. */
public record ContainerReturn(
        SlotRef sourceSlot,
        ItemKey emptyShell,
        int shellCount,
        List<SlotRef> allowedDestinations,
        boolean placeable) {
    public ContainerReturn {
        if (sourceSlot == null || emptyShell == null || allowedDestinations == null || shellCount < 0) {
            throw new IllegalArgumentException("container return");
        }
        List<SlotRef> copy = new ArrayList<>();
        for (SlotRef destination : allowedDestinations) {
            if (destination == null) throw new IllegalArgumentException("destination");
            if (!copy.contains(destination)) copy.add(destination);
        }
        allowedDestinations = List.copyOf(copy);
        if (placeable && (shellCount == 0 || allowedDestinations.isEmpty())) {
            throw new IllegalArgumentException("placeable return needs shells and destinations");
        }
    }

    public static ContainerReturn notReturnable(SlotRef source, ItemKey shell, int shells) {
        return new ContainerReturn(source, shell, shells, List.of(), false);
    }
}
