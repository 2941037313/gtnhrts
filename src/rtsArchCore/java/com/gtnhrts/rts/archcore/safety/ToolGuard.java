package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.build.DemolitionTarget;
import java.util.List;

/** Stateless per-action tool safety; every call requires fresh facts and never caches a previous allow. */
public final class ToolGuard {
    private ToolGuard() { }
    public static SafetyVerdict check(ToolFacts facts) {
        if (facts == null) return SafetyCodes.unknown(SafetyCodes.TOOL_UNSAFE,null,"tool facts unavailable",0L);
        long rev=facts.observedRevision(); DemolitionTarget target=facts.target(); GridPos pos=target.pos();
        BlockIdentity expected=target.expected(), observed=facts.observedIdentity();
        if (!expected.blockId().equals(observed.blockId()) || expected.meta()!=observed.meta()
                || !java.util.Objects.equals(expected.machineId(),observed.machineId()))
            return SafetyCodes.deny(SafetyCodes.TARGET_STALE,null,"target identity changed",List.of("expected="+expected.blockId()+":"+expected.meta()+":"+expected.machineId(),"observed="+observed.blockId()+":"+observed.meta()+":"+observed.machineId()),rev);
        if (!facts.canBreak()) return unsafe("target is unbreakable",rev);
        if (facts.liquidTarget()) return unsafe("liquid target",rev);
        if (facts.aoe()) return unsafe("AoE tools are disabled by default",rev);
        if (pos.equals(facts.playerFeet()) || pos.equals(facts.playerHead())) return unsafe("target is at player feet/head",rev);
        if (facts.durabilityRemaining()<=0) return unsafe("tool durability",rev);
        if (facts.slotCapacity()<=0) return unsafe("no slot capacity",rev);
        if (!facts.energySufficient()) return unsafe("insufficient tool energy",rev);
        long dx=(long)pos.x()-facts.playerFeet().x(), dy=(long)pos.y()-facts.playerFeet().y(), dz=(long)pos.z()-facts.playerFeet().z();
        double distance2=(double)dx*dx+(double)dy*dy+(double)dz*dz, range2=facts.range()*facts.range();
        if (distance2>range2) return unsafe("target out of tool range",rev);
        return SafetyCodes.allow(null,rev);
    }
    private static SafetyVerdict unsafe(String detail,long rev) { return SafetyCodes.deny(SafetyCodes.TOOL_UNSAFE,null,detail,List.of(detail),rev); }
}
