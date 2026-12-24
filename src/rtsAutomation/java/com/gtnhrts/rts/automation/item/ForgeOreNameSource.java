package com.gtnhrts.rts.automation.item;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import net.minecraft.item.ItemStack;
import net.minecraftforge.oredict.OreDictionary;

/** Injectable read-only ore-name evidence source; the default reads OreDictionary without mutation. */
@FunctionalInterface
public interface ForgeOreNameSource {

    Set<String> oreNames(ItemStack stack);

    static ForgeOreNameSource oreDictionary() {
        return stack -> {
            LinkedHashSet<String> result = new LinkedHashSet<>();
            int[] ids = OreDictionary.getOreIDs(stack);
            if (ids != null) {
                for (int id : ids) {
                    String name = OreDictionary.getOreName(id);
                    if (name != null && !name.isEmpty()) {
                        result.add(name);
                    }
                }
            }
            return Collections.unmodifiableSet(result);
        };
    }
}
