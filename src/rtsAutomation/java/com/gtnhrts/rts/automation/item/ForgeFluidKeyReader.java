package com.gtnhrts.rts.automation.item;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.autocore.item.FluidKeyFactory;
import com.gtnhrts.rts.autocore.item.ItemIdentityException;
import com.gtnhrts.rts.autocore.item.NbtNode;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidStack;

/** Read-only FluidStack to exact FluidKey adapter; amount and container are ignored. */
public final class ForgeFluidKeyReader {

    private final DiagnosticSink diagnostics;
    private final ForgeNbtReader nbt = new ForgeNbtReader();

    public ForgeFluidKeyReader(DiagnosticSink diagnostics) {
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    public ForgeFluidKeyReader() {
        this(event -> { });
    }

    public Optional<FluidKey> keyOf(FluidStack stack) {
        if (stack == null || stack.getFluid() == null) {
            return Optional.empty();
        }
        Fluid fluid = stack.getFluid();
        String name;
        try {
            name = fluid.getName();
        } catch (RuntimeException failure) {
            name = null;
        }
        if (name == null || name.isEmpty()) {
            fail(ItemIdentityException.UNKNOWN_OR_INVALID, "unknown-fluid", null, 0L);
            return Optional.empty();
        }
        try {
            NbtNode raw = stack.tag == null ? (NbtNode) null : nbt.read(stack.tag);
            return Optional.of(FluidKeyFactory.fluid(name, raw));
        } catch (ItemIdentityException failure) {
            fail(failure.code(), failure.reason(), name, failure.limit());
            return Optional.empty();
        } catch (RuntimeException failure) {
            fail(ItemIdentityException.INVALID_NBT, "unsupported-nbt-tag", name, 0L);
            return Optional.empty();
        }
    }

    private void fail(String code, String reason, String name, long limit) {
        Map<String, String> fields = new LinkedHashMap<>();
        if (name != null) {
            fields.put("fluid_name", name);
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
        }
    }
}
