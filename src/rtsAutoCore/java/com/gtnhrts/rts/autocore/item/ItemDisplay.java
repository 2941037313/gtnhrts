package com.gtnhrts.rts.autocore.item;

import java.util.Objects;
import java.util.regex.Pattern;

/** Display-only item projection. None of these fields may be used as an ItemKey identity. */
public record ItemDisplay(
        String itemId,
        int meta,
        String displayName,
        String plainName,
        String iconKey,
        String modId,
        String customName,
        boolean reliable,
        String messageKey) {

    private static final Pattern FORMATTING = Pattern.compile("\\u00a7.");

    public ItemDisplay {
        Objects.requireNonNull(itemId, "itemId");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(plainName, "plainName");
        Objects.requireNonNull(iconKey, "iconKey");
        Objects.requireNonNull(modId, "modId");
        customName = customName == null ? "" : customName;
        messageKey = messageKey == null ? "" : messageKey;
        if (meta < 0 || meta > 32767) {
            throw new IllegalArgumentException("meta must be in [0, 32767]");
        }
    }

    /** Removes only Minecraft section-formatting pairs; display text never affects identity. */
    public static String plain(String formatted) {
        Objects.requireNonNull(formatted, "formatted");
        return FORMATTING.matcher(formatted).replaceAll("");
    }
}
