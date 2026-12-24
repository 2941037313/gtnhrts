package com.gtnhrts.rts.automation.item;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.item.ItemIdentityException;
import com.gtnhrts.rts.autocore.item.ItemKeyFactory;
import com.gtnhrts.rts.autocore.item.NbtNode;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

/** Read-only ItemStack to exact ItemKey adapter; stack size and display names are ignored. */
public final class ForgeItemKeyReader {

    private final DiagnosticSink diagnostics;
    private final ForgeNbtReader nbt = new ForgeNbtReader();

    public ForgeItemKeyReader(DiagnosticSink diagnostics) {
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    public ForgeItemKeyReader() {
        this(event -> { });
    }

    public Optional<ItemKey> keyOf(ItemStack stack) {
        if (stack == null || stack.getItem() == null) {
            return Optional.empty();
        }
        String itemId;
        try {
            itemId = Item.itemRegistry.getNameForObject(stack.getItem());
        } catch (RuntimeException failure) {
            itemId = null;
        }
        if (itemId == null || itemId.isEmpty()) {
            fail(ItemIdentityException.UNKNOWN_OR_INVALID, "unknown-item-id", null, 0L);
            return Optional.empty();
        }
        try {
            NbtNode raw = stack.getTagCompound() == null ? (NbtNode) null : nbt.read(stack.getTagCompound());
            return Optional.of(ItemKeyFactory.item(itemId, stack.getItemDamage(), raw));
        } catch (ItemIdentityException failure) {
            fail(failure.code(), failure.reason(), itemId, failure.limit());
            return Optional.empty();
        } catch (RuntimeException failure) {
            fail(ItemIdentityException.INVALID_NBT, "unsupported-nbt-tag", itemId, 0L);
            return Optional.empty();
        }
    }

    private void fail(String code, String reason, String itemId, long limit) {
        Map<String, String> fields = new LinkedHashMap<>();
        if (itemId != null) {
            fields.put("item_id", itemId);
        }
        fields.put("reason", reason);
        if (limit > 0L) {
            fields.put("limit", Long.toString(limit));
        }
        try {
            diagnostics.emit(new DiagnosticEvent(0L, 0L, "automation.item", code,
                    Severity.WARN, null, "rts", fields,
                    code.equals(ItemIdentityException.INVALID_NBT) ? ItemIdentityException.class.getName() : null,
                    null));
        } catch (RuntimeException ignored) {
            // A rejected sink must not turn an invalid stack into a guessed key.
        }
    }
}
