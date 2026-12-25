package com.gtnhrts.rts.architect.mm.nativeplan;

import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.BuildSite;
import com.gtnhrts.rts.api.build.BuildWorldView;
import com.gtnhrts.rts.api.build.FormationVerifier;
import com.gtnhrts.rts.api.build.MmState;
import com.gtnhrts.rts.api.build.StructureSpec;
import com.gtnhrts.rts.architect.mm.guided.MmAcceptanceOutcome;
import com.gtnhrts.rts.architect.mm.guided.MmAcceptanceVerifier;
import com.gtnhrts.rts.architect.mm.guided.MmReadback;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** P102 wrapper over the single P101 readback/acceptance path; no second reader or acceptance rule. */
public record MmNativeReadback(MmReadback readback, MmAcceptanceVerifier.Result acceptance) {
    public MmNativeReadback {
        Objects.requireNonNull(readback); Objects.requireNonNull(acceptance);
    }
    public static MmNativeReadback capture(BuildPlan plan, BuildWorldView world, MmState mmState, long tick,
            MmReadback.ConfigReader configReader, FormationVerifier formation, StructureSpec structure, BuildSite site,
            BuildWorldView view) {
        MmReadback rb=MmReadback.capture(plan,world,mmState,tick,configReader);
        return new MmNativeReadback(rb,MmAcceptanceVerifier.verify(plan,rb,formation,structure,site,view));
    }
    public List<com.gtnhrts.rts.api.blueprint.GridPos> matched(){return acceptance.acceptance().matched();}
    public List<com.gtnhrts.rts.api.blueprint.GridPos> remaining(){return acceptance.acceptance().remaining();}
    public List<com.gtnhrts.rts.api.blueprint.GridPos> unknown(){
        return readback.cells().stream().filter(c->!c.readable()).map(MmReadback.CellReading::pos)
                .sorted(Comparator.comparingInt(com.gtnhrts.rts.api.blueprint.GridPos::x).thenComparingInt(com.gtnhrts.rts.api.blueprint.GridPos::y).thenComparingInt(com.gtnhrts.rts.api.blueprint.GridPos::z)).toList();
    }
    public MmAcceptanceOutcome outcome(){return acceptance.outcome();}
    public String code(){return acceptance.code();}
    public String messageKey(){return acceptance.messageKey();}
    public String evidence(){return acceptance.acceptance().evidence();}
    /** Smart-copy config/orientation/array content is verified only by every cell matching this readback. */
    public boolean contentVerified(){return !readback.interrupted()&&!readback.cells().isEmpty()&&readback.cells().stream().allMatch(MmReadback.CellReading::matched);}
    public boolean contentMismatch(){return readback.cells().stream().anyMatch(c->c.status()==MmReadback.Status.MISMATCHED);}
    public boolean requiresDegrade(){return !contentVerified()||acceptance.outcome()!=MmAcceptanceOutcome.COMPLETE;}
}
