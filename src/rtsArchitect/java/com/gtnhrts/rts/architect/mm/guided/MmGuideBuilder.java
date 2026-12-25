package com.gtnhrts.rts.architect.mm.guided;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Transform;
import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.BuildStep;
import com.gtnhrts.rts.api.build.MmGuide;
import com.gtnhrts.rts.api.build.PlacementCell;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

/** Pure text/command builder; produces instructions for the player and never performs them. */
public final class MmGuideBuilder {
    private MmGuideBuilder() { }
    public static List<MmConfirmation> defaultConfirmations() { return List.of(MmConfirmation.values()); }
    public static MmGuide build(BuildPlan plan, String placeMode, GridPos coordA, GridPos coordB,
            GridPos coordC, GridPos arraySpan, Transform transform, List<MmConfirmation> confirmations) {
        Objects.requireNonNull(plan); Objects.requireNonNull(placeMode); Objects.requireNonNull(coordA);
        Objects.requireNonNull(coordB); Objects.requireNonNull(coordC); Objects.requireNonNull(arraySpan);
        Objects.requireNonNull(transform); List<MmConfirmation> confirm = confirmations == null || confirmations.isEmpty()
                ? defaultConfirmations() : List.copyOf(confirmations);
        List<String> steps = new ArrayList<>();
        steps.add("Native Matter Manipulator guidance only: the player operates the MM menu; RTS does not click, inject input, write MM NBT or drive a native plan.");
        steps.add("Set place mode " + placeMode + " and explicit source region A=" + coordA + " B=" + coordB + " in dimension " + plan.dimension() + ".");
        steps.add("Set target origin C=" + coordC + "; array span=" + arraySpan + " (count-1, signed by step); transform forward="
                + transform.forward() + " up=" + transform.up() + " mirrorMask=" + transform.mirrorMask()
                + ("MOVING".equals(placeMode) ? "; MOVING ignores transform semantics (recorded only)." : "."));
        TreeMap<ItemKey,Integer> materials = new TreeMap<>(Comparator.comparing(ItemKey::canonical));
        materials.putAll(plan.materialCost());
        StringBuilder mb = new StringBuilder("Required materials: ");
        if (materials.isEmpty()) mb.append("none");
        else { boolean first=true; for (var e:materials.entrySet()) { if(!first)mb.append(", "); first=false; mb.append(e.getKey().canonical()).append(" x").append(e.getValue()); } }
        steps.add(mb.toString());
        for (BuildStep s:plan.steps()) {
            StringBuilder line = new StringBuilder("Step " + s.index() + " " + s.kind() + " dependsOn=" + s.dependsOn() + " atomic=" + s.atomic() + ": ");
            if (s.cells().isEmpty()) line.append("no world cells");
            else {
                boolean first=true;
                for (PlacementCell c:s.cells()) {
                    if(!first)line.append("; "); first=false;
                    line.append("target=").append(c.target()).append(" sourceLocal=").append(c.sourceLocal())
                            .append(" copy=").append(c.copyIndex()).append(" action=").append(c.action())
                            .append(" expected=").append(c.expectedBlockId()).append("@").append(c.expectedMeta())
                            .append(" config=").append(c.expectedConfig()).append(" role=").append(c.role());
                }
            }
            steps.add(line.toString());
        }
        steps.add("After native completion, read back every target cell (world + MM state) and require formation confirmation; native completion alone is not an RTS receipt.");
        List<String> confirmationsText = new ArrayList<>();
        for (MmConfirmation c:confirm) confirmationsText.add(c.name());
        return new MmGuide(placeMode, coordA, coordB, coordC, arraySpan, transform, steps, confirmationsText);
    }
}
