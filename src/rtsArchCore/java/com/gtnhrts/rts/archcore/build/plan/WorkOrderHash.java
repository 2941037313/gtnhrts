package com.gtnhrts.rts.archcore.build.plan;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.StructurePart;
import com.gtnhrts.rts.api.build.StructureSpec;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Length-prefixed SHA-256 work-order hash. Covers plan id/hash, revision, stages, deferred steps,
 * material maps/known flag, gaps, production needs and structures. It never includes orderId,
 * taskId or observedAtTick. The orderHash field itself is not an input.
 */
public final class WorkOrderHash {
    private WorkOrderHash() { }

    public static String orderHash(WorkOrder order) {
        if (order == null) throw new IllegalArgumentException("order required");
        StringBuilder out = new StringBuilder("r2-build-order-v1|");
        field(out, order.blueprintId());
        field(out, order.sourceHash());
        field(out, order.planId());
        field(out, order.planHash());
        field(out, Long.toString(order.worldRevision()));
        field(out, Integer.toString(order.dimension()));
        coords(out, order.anchorCell());
        field(out, Integer.toString(order.stages().size()));
        for (BuildStage stage : order.stages()) {
            field(out, Integer.toString(stage.index()));
            field(out, stage.stageId());
            field(out, stage.kind().name());
            field(out, Integer.toString(stage.stepIndexes().size()));
            for (Integer step : stage.stepIndexes()) field(out, Integer.toString(step));
            field(out, Integer.toString(stage.dependsOn().size()));
            for (Integer dep : stage.dependsOn()) field(out, Integer.toString(dep));
            field(out, Integer.toString(stage.cellCount()));
            field(out, Integer.toString(stage.blockedCells()));
            itemMap(out, stage.materialCost());
        }
        field(out, Integer.toString(order.deferredSteps().size()));
        for (Integer step : order.deferredSteps()) field(out, Integer.toString(step));
        itemMap(out, order.required());
        itemMap(out, order.available());
        itemMap(out, order.missing());
        field(out, Boolean.toString(order.materialKnown()));
        field(out, Integer.toString(order.gaps().size()));
        for (MaterialGap gap : order.gaps()) {
            field(out, gap.key().canonical());
            field(out, Integer.toString(gap.required()));
            field(out, Integer.toString(gap.available()));
            field(out, Integer.toString(gap.missing()));
            field(out, Integer.toString(gap.stageIndexes().size()));
            for (Integer index : gap.stageIndexes()) field(out, Integer.toString(index));
        }
        field(out, Integer.toString(order.productionNeeds().size()));
        for (ProductionNeed need : order.productionNeeds()) {
            field(out, need.key().canonical());
            field(out, Integer.toString(need.amount()));
            field(out, need.goal().key().canonical());
            field(out, Integer.toString(need.goal().amount()));
            field(out, Integer.toString(need.stageIndexes().size()));
            for (Integer index : need.stageIndexes()) field(out, Integer.toString(index));
        }
        structureList(out, order.structures());
        return hex(out.toString());
    }

    private static void structureList(StringBuilder out, List<StructureSpec> structures) {
        field(out, Integer.toString(structures.size()));
        for (StructureSpec spec : structures) {
            field(out, spec.structureId());
            field(out, spec.displayName());
            coords(out, spec.size());
            field(out, Integer.toString(spec.parts().size()));
            List<Map.Entry<GridPos, StructurePart>> parts = new ArrayList<>(spec.parts().entrySet());
            parts.sort(Comparator.comparing(Map.Entry::getKey, GP_ORDER));
            for (Map.Entry<GridPos, StructurePart> entry : parts) {
                coords(out, entry.getKey());
                StructurePart part = entry.getValue();
                field(out, part.role().name());
                field(out, Boolean.toString(part.required()));
                List<String> accepted = new ArrayList<>(part.acceptedBlockIds());
                accepted.sort(String::compareTo);
                field(out, Integer.toString(accepted.size()));
                for (String id : accepted) field(out, id);
            }
            if (spec.controllerCell().isPresent()) {
                field(out, "1");
                coords(out, spec.controllerCell().get());
            } else {
                field(out, "0");
            }
            coords(out, spec.pivot().local());
            field(out, Boolean.toString(spec.mirrorAllowed()));
            List<String> mods = new ArrayList<>(spec.requiredMods());
            mods.sort(String::compareTo);
            field(out, Integer.toString(mods.size()));
            for (String mod : mods) field(out, mod);
        }
    }

    private static final Comparator<GridPos> GP_ORDER = Comparator.comparingInt(GridPos::x)
            .thenComparingInt(GridPos::y).thenComparingInt(GridPos::z);

    private static void itemMap(StringBuilder out, Map<ItemKey, Integer> map) {
        List<ItemKey> keys = new ArrayList<>(map.keySet());
        keys.sort(Comparator.comparing(ItemKey::canonical));
        field(out, Integer.toString(keys.size()));
        for (ItemKey key : keys) {
            field(out, key.canonical());
            field(out, Integer.toString(map.get(key)));
        }
    }

    private static void coords(StringBuilder out, GridPos pos) {
        field(out, pos.x() + "," + pos.y() + "," + pos.z());
    }

    private static void field(StringBuilder out, String value) {
        String safe = value == null ? "" : value;
        out.append(safe.length()).append(':').append(safe).append('|');
    }

    private static String hex(String canonical) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
