package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.ItemKey;

import java.util.LinkedHashSet;

/** The built-in group covers non-consumed recipe inputs. Extra entries only match exact ids, never display names. */
public final class StorageReturnPolicy {
    private StorageReturnPolicy() {}

    public static String normalize(String value) {
        var ids = new LinkedHashSet<String>();
        for (var token : value.trim().split("[,，;；\\s]+")) {
            if (token.isEmpty()) continue;
            if (!token.equals("tools") && !token.matches("[\\w.-]+:[\\w./-]+(?:@\\d{1,5})?")) return null;
            int meta = token.lastIndexOf('@');
            if (meta >= 0 && Integer.parseInt(token.substring(meta + 1)) > ItemKey.WILDCARD_META) return null;
            ids.add(token);
        }
        return String.join(", ", ids);
    }

    public static boolean toolForStorage(ItemKey item) {
        String list = com.gtnhrts.RtsConfig.toolReturnList;
        return applies("tools", item, false) || !"tools".equals(list) && applies(list, item, false);
    }

    static boolean applies(String list, ItemKey item, boolean reusable) {
        if (item == null || item.isFluid() || item.isSmelteryFluid() || list == null) return false;
        if ("tools".equals(list)) return reusable || builtinTool(item);
        for (var token : list.split("[,，;；\\s]+")) {
            if ("tools".equals(token)) {
                if (reusable || builtinTool(item)) return true;
            } else if (token.equals(item.registryId) || token.equals(item.canonicalKey())
                    || token.startsWith("ore:") && item.hasOreTag(token.substring(4))) return true;
        }
        return false;
    }

    private static boolean builtinTool(ItemKey item) {
        return GtCraftTools.role(item) != null
                || com.gtnhrts.production.execution.actions.MachineToolLoans.lens(item)
                || item.oreTags.stream().anyMatch(tag ->
                        tag.startsWith("craftingTool") || tag.startsWith("craftingMold")
                                || tag.startsWith("craftingShape") || tag.startsWith("craftingDie"));
    }

    static boolean allowedDestination(boolean loanToOriginalSource, boolean supported, boolean automationBuffer) {
        return supported && (loanToOriginalSource || !automationBuffer);
    }

    /** Never move material already present before the receipt, even if a tool broke or an earlier extra was consumed. */
    static int available(int confirmed, int inBag, int protectedCount, int inSlot, int protectedInSlot) {
        return Math.max(0, Math.min(confirmed, Math.min(inBag - protectedCount, inSlot - protectedInSlot)));
    }
}
