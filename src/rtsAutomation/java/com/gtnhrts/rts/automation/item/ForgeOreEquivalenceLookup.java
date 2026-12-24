package com.gtnhrts.rts.automation.item;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.item.EquivalenceLookup;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

/**
 * Read-only OreDictionary evidence adapter. Missing/uninitialized/failing ore data is empty
 * evidence plus sanitized RTS-RES-003, never fuzzy matching; recipe groups belong to P050.
 */
public final class ForgeOreEquivalenceLookup implements EquivalenceLookup {

    private final ForgeOreNameSource source;
    private final DiagnosticSink diagnostics;

    public ForgeOreEquivalenceLookup(DiagnosticSink diagnostics) {
        this(ForgeOreNameSource.oreDictionary(), diagnostics);
    }

    public ForgeOreEquivalenceLookup(ForgeOreNameSource source, DiagnosticSink diagnostics) {
        this.source = Objects.requireNonNull(source, "source");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    @Override
    public Set<String> oreNames(ItemKey key) {
        if (key == null) {
            return Set.of();
        }
        try {
            Object registered = Item.itemRegistry.getObject(key.itemId());
            if (!(registered instanceof Item item)) {
                fail(key.itemId(), "unknownItem");
                return Set.of();
            }
            ItemStack stack = new ItemStack(item, 1, key.meta());
            Set<String> names = source.oreNames(stack);
            if (names == null) {
                fail(key.itemId(), "sourceReturnedNull");
                return Set.of();
            }
            LinkedHashSet<String> clean = new LinkedHashSet<>();
            for (String name : names) {
                if (name == null || name.isEmpty()) {
                    fail(key.itemId(), "invalidOreName");
                    return Set.of();
                }
                clean.add(name);
            }
            return Collections.unmodifiableSet(clean);
        } catch (RuntimeException | LinkageError unavailable) {
            fail(key.itemId(), "oreUnavailable");
            return Set.of();
        }
    }

    @Override
    public Set<String> recipeGroups(ItemKey key) {
        return Set.of();
    }

    private void fail(String itemId, String reason) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("area", "ore");
        fields.put("item_id", itemId);
        fields.put("reason", reason);
        try {
            diagnostics.emit(new DiagnosticEvent(0L, 0L, "automation.item",
                    "RTS-RES-003", Severity.WARN, null, "rts", fields, null, null));
        } catch (RuntimeException ignored) {
        }
    }
}
