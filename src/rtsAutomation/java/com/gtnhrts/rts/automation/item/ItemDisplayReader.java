package com.gtnhrts.rts.automation.item;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.autocore.item.ItemDisplay;
import com.gtnhrts.rts.autocore.item.ItemDisplayKeys;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

/**
 * Main-thread display-only reader with per-instance bounded diagnostic deduplication and no
 * static cache. Display fallback text never feeds ItemKey construction.
 */
public final class ItemDisplayReader {

    private static final int MAX_REMEMBERED = 256;
    private final DiagnosticSink diagnostics;
    private final LinkedHashSet<String> emitted = new LinkedHashSet<>();

    public ItemDisplayReader(DiagnosticSink diagnostics) {
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    public ItemDisplayReader() {
        this(event -> { });
    }

    public ItemDisplay read(ItemStack stack) {
        if (stack == null || stack.getItem() == null) {
            return unknown(0);
        }
        int meta = Math.max(0, Math.min(32767, stack.getItemDamage()));
        String itemId = null;
        try {
            itemId = Item.itemRegistry.getNameForObject(stack.getItem());
        } catch (RuntimeException ignored) {
        }
        if (itemId == null || itemId.isEmpty()) {
            emitOnce("RTS-RES-003", "unknown-item-id", "unknown", ItemDisplayKeys.UNKNOWN_ITEM, "unknownItem");
            return unknown(meta);
        }
        String modId = itemId.contains(":") ? itemId.substring(0, itemId.indexOf(':')) : "minecraft";
        String custom = "";
        String display;
        try {
            custom = stack.hasDisplayName() ? stack.getDisplayName() : "";
            if (custom == null) {
                custom = "";
            }
            display = stack.getDisplayName();
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath) {
                throw (ThreadDeath) failure;
            }
            emitMod011(itemId, "displayReadFailed");
            return fallback(itemId, meta, modId, custom);
        }
        if (display == null || display.trim().isEmpty() || ItemDisplay.plain(display).trim().isEmpty()) {
            emitMod011(itemId, "emptyDisplayName");
            return fallback(itemId, meta, modId, custom);
        }
        return new ItemDisplay(itemId, meta, display, ItemDisplay.plain(display), itemId + ":" + meta,
                modId, custom, true, "");
    }

    private static ItemDisplay unknown(int meta) {
        return new ItemDisplay("unknown", meta, "unknown", "unknown", "unknown:" + meta,
                "unknown", "", false, ItemDisplayKeys.UNKNOWN_ITEM);
    }

    private static ItemDisplay fallback(String itemId, int meta, String modId, String custom) {
        return new ItemDisplay(itemId, meta, itemId, itemId, itemId + ":" + meta, modId, custom,
                false, ItemDisplayKeys.FALLBACK);
    }

    private void emitMod011(String itemId, String reason) {
        emitOnce("RTS-MOD-011", reason, itemId, ItemDisplayKeys.FALLBACK, "mod011");
    }

    private void emitOnce(String code, String reason, String itemId, String messageKey, String stage) {
        String dedup = code + "|" + itemId + "|" + reason;
        if (!emitted.add(dedup)) {
            return;
        }
        if (emitted.size() > MAX_REMEMBERED) {
            Iterator<String> iterator = emitted.iterator();
            iterator.next();
            iterator.remove();
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("item_id", itemId);
        fields.put("reason", reason);
        fields.put("message_key", messageKey);
        try {
            diagnostics.emit(new DiagnosticEvent(0L, 0L, "automation.item", code, Severity.WARN, null,
                    "rts", fields, "display".equals(stage) ? null : null, null));
        } catch (RuntimeException ignored) {
        }
    }
}
