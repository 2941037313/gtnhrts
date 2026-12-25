package com.gtnhrts.rts.architect.mm.guided;

import com.gtnhrts.rts.api.blueprint.ArraySpec;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Transform;
import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.BuildStep;
import com.gtnhrts.rts.api.build.BuildStepKind;
import com.gtnhrts.rts.api.build.BuildWorldView;
import com.gtnhrts.rts.api.build.Occupancy;
import com.gtnhrts.rts.api.build.MmGuide;
import com.gtnhrts.rts.api.build.MmState;
import com.gtnhrts.rts.api.build.PlacementCell;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionPolicy;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import com.gtnhrts.rts.api.build.ToolCapability;
import com.gtnhrts.rts.api.build.ToolKind;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintIssues;
import com.gtnhrts.rts.archcore.blueprint.diff.OccupancyView;
import com.gtnhrts.rts.archcore.blueprint.transform.TransformMath;
import com.gtnhrts.rts.architect.mm.state.MmStateValidator;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;

/**
 * Maps P089 BuildPlan + observed P100 MmState into a read-only guide. No world/NBT/input writes.
 * Only P080 TransformMath/ArraySpec constants and API/P100 read-only models are consumed.
 */
public final class MmPlanMapper {
    public record Request(BuildPlan plan, MmState mmState, ToolCapability capability, GridPos sourceA,
            GridPos sourceB, int sourceDimension, long worldRevision, BuildWorldView world,
            ProtectionPolicy protection, GridPos playerEye, OccupancyView occupancy) {
        public Request(BuildPlan plan, MmState mmState, ToolCapability capability, GridPos sourceA,
                GridPos sourceB, int sourceDimension, long worldRevision, BuildWorldView world,
                ProtectionPolicy protection, GridPos playerEye) {
            this(plan, mmState, capability, sourceA, sourceB, sourceDimension, worldRevision, world, protection, playerEye, OccupancyView.none());
        }
    }
    private MmPlanMapper() { }
    public static MmMapping map(Request request) { return map(request, CancelToken.none()); }
    public static MmMapping map(Request request, CancelToken token) {
        Objects.requireNonNull(request, "request"); BuildPlan plan=Objects.requireNonNull(request.plan(), "plan");
        CancelToken cancel=token==null?CancelToken.none():token; checkpoint(cancel);
        List<MmMappingIssue> issues=new ArrayList<>();
        List<MmConfirmation> confirm=MmGuideBuilder.defaultConfirmations();
        MmState mm=request.mmState(); ToolCapability cap=request.capability();
        String mode=mm==null?"":mm.placeMode(); Transform transform=plan.transform();
        GridPos span=expectedArraySpan(plan.array());
        // 1. capability / version
        if (mm==null || !mm.detected() || mm.modVersion().isEmpty()) { issues.add(MmMappingIssue.of("RTS-BLD-027", "MM unavailable or undetected", request.playerEye())); return invalid(request, mode, span, transform, confirm, issues); }
        if (cap==null || !cap.canExecute()) {
            String code=primaryDenied(mm, cap); issues.add(MmMappingIssue.of(code, "MM capability not executable", request.playerEye())); return invalid(request, mode, span, transform, confirm, issues);
        }
        if (!MmStateValidator.isValid(mm, cap) || cap.kind()!=ToolKind.MATTER_MANIPULATOR) { issues.add(MmMappingIssue.of("RTS-BLD-028", "MM state/capability inconsistent", request.playerEye())); return invalid(request, mode, span, transform, confirm, issues); }
        // 2. stale plan/world revision
        if (plan.planId().isEmpty() || plan.sourceHash().isEmpty() || plan.planHash().isEmpty() || plan.steps().isEmpty()
                || plan.worldRevision()!=request.worldRevision() || request.world()==null || request.world().revision()!=request.worldRevision()
                || plan.issues().stream().anyMatch(BlueprintIssues::isBlocking)) {
            issues.add(MmMappingIssue.of("RTS-BLD-035", "plan is stale, malformed or belongs to another world revision", null)); return invalid(request, mode, span, transform, confirm, issues);
        }
        // 3. dimension
        if (plan.dimension()!=request.sourceDimension()) { issues.add(MmMappingIssue.of("RTS-BLD-015", "source and target dimensions differ", request.playerEye())); return invalid(request, mode, span, transform, confirm, issues); }
        // 4. explicit source A/B and per-cell source range
        GridPos a=request.sourceA(), b=request.sourceB();
        if (a==null || b==null || a.x()>b.x() || a.y()>b.y() || a.z()>b.z()) { issues.add(MmMappingIssue.of("RTS-BLD-029", "explicit normalized source A/B required", a)); return invalid(request, mode, span, transform, confirm, issues); }
        for (BuildStep step:plan.steps()) for (PlacementCell cell:step.cells()) {
            checkpoint(cancel); GridPos local=cell.sourceLocal();
            long sx=(long)a.x()+local.x(), sy=(long)a.y()+local.y(), sz=(long)a.z()+local.z();
            if (sx<a.x() || sy<a.y() || sz<a.z() || sx>b.x() || sy>b.y() || sz>b.z()) {
                issues.add(MmMappingIssue.of("RTS-BLD-029", "planned source cell is outside explicit A/B region", cell.target())); return invalid(request, mode, span, transform, confirm, issues);
            }
        }
        // 5. loaded world/source cells & range from player eye
        BuildWorldView world=request.world();
        for (BuildStep step:plan.steps()) for (PlacementCell cell:step.cells()) {
            checkpoint(cancel);
            if (!loaded(world,cell.target())) { issues.add(MmMappingIssue.of("RTS-BLD-016", "target chunk unloaded or unreadable", cell.target())); return invalid(request, mode, span, transform, confirm, issues); }
            GridPos src=addExact(a,cell.sourceLocal());
            if (src==null) { issues.add(MmMappingIssue.of("RTS-BLD-029", "source coordinate overflow", cell.target())); return invalid(request, mode, span, transform, confirm, issues); }
            if (!loaded(world,src)) { issues.add(MmMappingIssue.of("RTS-BLD-016", "source chunk unloaded or unreadable", src)); return invalid(request, mode, span, transform, confirm, issues); }
        }
        if (request.playerEye()==null || cap.rangeBlocks()<=0) { issues.add(MmMappingIssue.of("RTS-BLD-029", "player eye/range unavailable", request.playerEye())); return invalid(request, mode, span, transform, confirm, issues); }
        for (BuildStep step:plan.steps()) for (PlacementCell cell:step.cells()) {
            checkpoint(cancel); GridPos src=addExact(a,cell.sourceLocal());
            if (outOfRange(request.playerEye(),cell.target(),cap.rangeBlocks()) || src==null || outOfRange(request.playerEye(),src,cap.rangeBlocks())) {
                issues.add(MmMappingIssue.of("RTS-BLD-029", "planned cell out of native MM range", cell.target())); return invalid(request, mode, span, transform, confirm, issues);
            }
        }
        // 6. protection; unavailable protection is UNKNOWN, never allow
        if (request.protection()==null) { issues.add(MmMappingIssue.of("RTS-BLD-018", "protection policy unavailable", request.playerEye())); return invalid(request, mode, span, transform, confirm, issues); }
        for (BuildStep step:plan.steps()) {
            if (step.kind()==BuildStepKind.VERIFY) continue;
            for (PlacementCell cell:step.cells()) {
                checkpoint(cancel); ProtectionVerdict v;
                try { v=request.protection().check(cell.target(),step.kind().name(),request.worldRevision()); } catch (RuntimeException failure) { v=null; }
                if (v==null || v.decision()==ProtectionDecision.UNKNOWN) { issues.add(MmMappingIssue.of("RTS-BLD-018", "protection unknown for target", cell.target())); return invalid(request, mode, span, transform, confirm, issues); }
                if (v.decision()!=ProtectionDecision.ALLOW) { issues.add(MmMappingIssue.of("RTS-BLD-017", "target protected: "+v.reason(), cell.target())); return invalid(request, mode, span, transform, confirm, issues); }
            }
        }
        // 6b. only explicit P086/P081 occupancy blocks; projection/protective kinds are filtered by the ledger view.
        if (request.occupancy()!=null) for (BuildStep step:plan.steps()) {
            if (step.kind()==BuildStepKind.VERIFY) continue;
            for (PlacementCell cell:step.cells()) {
                checkpoint(cancel); java.util.List<Occupancy> occupied;
                try { occupied=request.occupancy().at(cell.target()); } catch (RuntimeException failure) { occupied=null; }
                if (occupied==null) { issues.add(MmMappingIssue.of("RTS-BLD-032", "occupancy facts unavailable for target", cell.target())); return invalid(request, mode, span, transform, confirm, issues); }
                if (!occupied.isEmpty()) { issues.add(MmMappingIssue.of("RTS-BLD-032", "target explicitly occupied", cell.target())); return invalid(request, mode, span, transform, confirm, issues); }
            }
        }
        // 7. transform / native mode / array span / wire-material alignment
        if (TransformMath.validate(transform)!=null || mode.isEmpty() || !cap.modes().contains(mode)) { issues.add(MmMappingIssue.of("RTS-BLD-028", "MM mode or transform is not aligned", request.playerEye())); return invalid(request, mode, span, transform, confirm, issues); }
        if (!mode.equals("MOVING")) {
            try { if (TransformMath.validate(mm.transform())!=null || !TransformMath.canonical(mm.transform()).equals(TransformMath.canonical(transform))) { issues.add(MmMappingIssue.of("RTS-BLD-028", "observed MM transform differs from plan transform", request.playerEye())); return invalid(request, mode, span, transform, confirm, issues); } }
            catch (RuntimeException invalid) { issues.add(MmMappingIssue.of("RTS-BLD-028", "observed MM transform invalid", request.playerEye())); return invalid(request, mode, span, transform, confirm, issues); }
        }
        if (!span.equals(mm.arraySpan())) { issues.add(MmMappingIssue.of("RTS-BLD-028", "observed MM array span differs from plan", request.playerEye())); return invalid(request, mode, span, transform, confirm, issues); }
        for (BuildStep step:plan.steps()) if (step.kind()==BuildStepKind.WIRE) { issues.add(MmMappingIssue.of("RTS-BLD-028", "wire material/capability is not observable in MmState; no guessed wire guidance", null)); return invalid(request, mode, span, transform, confirm, issues); }
        // C = W - T(P); int overflow rejects without clamping
        long cX, cY, cZ;
        try {
            long[] tp=TransformMath.applyLong(transform,plan.pivot().local().x(),plan.pivot().local().y(),plan.pivot().local().z());
            cX=(long)plan.anchorCell().x()-tp[0]; cY=(long)plan.anchorCell().y()-tp[1]; cZ=(long)plan.anchorCell().z()-tp[2];
        } catch (RuntimeException overflow) { issues.add(MmMappingIssue.of("RTS-BLD-029", "target origin calculation overflow", plan.anchorCell())); return invalid(request, mode, span, transform, confirm, issues); }
        if (!fits(cX) || !fits(cY) || !fits(cZ)) { issues.add(MmMappingIssue.of("RTS-BLD-029", "target origin C exceeds int", plan.anchorCell())); return invalid(request, mode, span, transform, confirm, issues); }
        GridPos c=new GridPos((int)cX,(int)cY,(int)cZ);
        MmGuide guide;
        try { guide=MmGuideBuilder.build(plan,mode,a,b,c,span,transform,confirm); }
        catch (RuntimeException invalid) { issues.add(MmMappingIssue.of("RTS-BLD-032", "guide could not be built", request.playerEye())); return invalid(request, mode, span, transform, confirm, issues); }
        return new MmMapping(plan,mm,mode,a,b,c,span,transform,request.sourceDimension(),plan.dimension(),request.worldRevision(),confirm,guide,List.of(),true);
    }
    public static GridPos expectedArraySpan(ArraySpec array) {
        Objects.requireNonNull(array,"array");
        return new GridPos(signedSpan(array.countX(),array.step().x()),signedSpan(array.countY(),array.step().y()),signedSpan(array.countZ(),array.step().z()));
    }
    private static int signedSpan(int count,int step) { int n=Math.max(0,count-1); return Integer.signum(step)*n; }
    private static MmMapping invalid(Request r,String mode,GridPos span,Transform transform,List<MmConfirmation> confirm,List<MmMappingIssue> issues) {
        BuildPlan p=r.plan();
        return new MmMapping(p,r.mmState(),mode==null?"":mode,r.sourceA(),r.sourceB(),null,span,transform,r.sourceDimension(),p.dimension(),r.worldRevision(),confirm,null,List.copyOf(issues),false);
    }
    private static String primaryDenied(MmState mm,ToolCapability cap) {
        List<String> all=new ArrayList<>(); if(cap!=null) all.addAll(cap.deniedReasons()); if(mm!=null) all.addAll(mm.deniedReasons());
        for(String s:all) for(String code:new String[]{"RTS-BLD-027","RTS-BLD-029","RTS-BLD-028"}) if(s.startsWith(code)) return code;
        return "RTS-BLD-028";
    }
    private static void checkpoint(CancelToken token) { if(token.isCancelled()) throw new CancellationException("MM planning cancelled"); }
    private static boolean loaded(BuildWorldView world,GridPos pos) { try { return world.chunkLoaded(pos); } catch (RuntimeException e) { return false; } }
    private static GridPos addExact(GridPos a,GridPos local) {
        long x=(long)a.x()+local.x(),y=(long)a.y()+local.y(),z=(long)a.z()+local.z();
        return fits(x)&&fits(y)&&fits(z)?new GridPos((int)x,(int)y,(int)z):null;
    }
    private static boolean fits(long v) { return v>=Integer.MIN_VALUE && v<=Integer.MAX_VALUE; }
    private static boolean outOfRange(GridPos eye,GridPos p,int range) {
        long dx=(long)p.x()-eye.x(),dy=(long)p.y()-eye.y(),dz=(long)p.z()-eye.z();
        if(Math.abs(dx)>range||Math.abs(dy)>range||Math.abs(dz)>range)return true;
        return (double)dx*dx+(double)dy*dy+(double)dz*dz>(double)range*range;
    }
}
