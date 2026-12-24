package com.gtnhrts.rts.autocore.item;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.resource.Unit;
import java.util.Optional;
import java.util.regex.Pattern;

/** Validates resource key kind/unit/name/meta and recomputes canonical NBT from its text. */
public final class ResourceKeyValidator {

    private static final Pattern ITEM_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Pattern FLUID_NAME = Pattern.compile("[a-z0-9_.-]+(:[a-z0-9_./-]+)?");

    public static Optional<String> problem(ResourceKey key) {
        if (key == null) {
            return Optional.of("unknown-item-id");
        }
        if (key instanceof ItemKey item) {
            if (item.unit() != Unit.COUNT) {
                return Optional.of("unit-mismatch");
            }
            if (!ITEM_ID.matcher(item.itemId()).matches()) {
                return Optional.of("unknown-item-id");
            }
            if (item.meta() < 0 || item.meta() > 32767) {
                return Optional.of("bad-meta");
            }
            if (!canonical(item.normalizedNbt())) {
                return Optional.of("non-canonical-nbt");
            }
            return Optional.empty();
        }
        if (key instanceof FluidKey fluid) {
            if (fluid.unit() != Unit.MB) {
                return Optional.of("unit-mismatch");
            }
            if (!FLUID_NAME.matcher(fluid.fluidName()).matches()) {
                return Optional.of("unknown-fluid");
            }
            if (!canonical(fluid.normalizedNbt())) {
                return Optional.of("non-canonical-nbt");
            }
            return Optional.empty();
        }
        return Optional.of("unit-mismatch");
    }

    public static void requireValid(ResourceKey key) {
        Optional<String> problem = problem(key);
        if (problem.isPresent()) {
            String reason = problem.get();
            String code = reason.equals("non-canonical-nbt")
                    ? ItemIdentityException.INVALID_NBT : ItemIdentityException.UNKNOWN_OR_INVALID;
            throw new ItemIdentityException(code, reason);
        }
    }

    private static boolean canonical(String text) {
        try {
            CanonicalNbt parsed = new CanonicalNbtText().read(text);
            return new CanonicalNbtText().write(parsed).equals(text);
        } catch (ItemIdentityException invalid) {
            return false;
        }
    }
}
