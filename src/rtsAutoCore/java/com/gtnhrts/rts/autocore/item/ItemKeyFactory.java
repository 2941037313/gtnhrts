package com.gtnhrts.rts.autocore.item;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Objects;
import java.util.regex.Pattern;

/** Stateless validated ItemKey construction; normalized NBT is the only identity text. */
public final class ItemKeyFactory {

    private static final Pattern ITEM_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    public static ItemKey item(String itemId, int meta, NbtNode rawNbt) {
        if (itemId == null || !ITEM_ID.matcher(itemId).matches()) {
            throw new ItemIdentityException(ItemIdentityException.UNKNOWN_OR_INVALID, "unknown-item-id");
        }
        if (meta < 0 || meta > 32767) {
            throw new ItemIdentityException(ItemIdentityException.UNKNOWN_OR_INVALID, "bad-meta");
        }
        String normalized = rawNbt == null ? "" : new CanonicalNbtText().write(new NbtNormalizer().normalize(rawNbt));
        return ItemKey.of(itemId, meta, normalized);
    }

    public static ItemKey item(String itemId, int meta, CanonicalNbt normalizedNbt) {
        if (itemId == null || !ITEM_ID.matcher(itemId).matches()) {
            throw new ItemIdentityException(ItemIdentityException.UNKNOWN_OR_INVALID, "unknown-item-id");
        }
        if (meta < 0 || meta > 32767) {
            throw new ItemIdentityException(ItemIdentityException.UNKNOWN_OR_INVALID, "bad-meta");
        }
        return ItemKey.of(itemId, meta, normalizedNbt == null ? "" : new CanonicalNbtText().write(normalizedNbt));
    }
}
