package com.gtnhrts.rts.architect.build.remove;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.StructureRole;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.archcore.safety.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class DemolitionRulesTest {
    static final GridPos P0 = new GridPos(0,64,0), P1 = new GridPos(1,64,0), P2 = new GridPos(2,64,0);
    static final BlockIdentity STONE = new BlockIdentity("minecraft:stone",0,null), DIRT = new BlockIdentity("minecraft:dirt",0,null);
    static final class World implements BuildWorldView {
        long revision = 3L; boolean loaded = true; Map<GridPos,BlockIdentity> blocks = new LinkedHashMap<>();
        World(BlockIdentity b, GridPos... ps) { for (GridPos p : ps) blocks.put(p,b); }
        public boolean chunkLoaded(GridPos p) { return loaded; } public BlockIdentity blockAt(GridPos p) { return blocks.get(p); }
        public boolean isReplaceable(GridPos p) { return false; } public String cableIdAt(GridPos p) { return ""; } public int connectionsAt(GridPos p) { return 0; } public long revision() { return revision; }
    }
    static final class Bridge implements InteractionDemolitionBridge {
        int submits, readbacks; boolean supports = true; Dispatch dispatch = new Dispatch(true,"",Map.of()); Readback readback = new Readback(true,null);
        public boolean supports() { return supports; } public Dispatch submit(DemolitionRequest r) { submits++; return dispatch; } public Readback readback(DemolitionRequest r) { readbacks++; return readback; }
    }
    static DemolitionOrder order(boolean confirmed, GridPos... ps) { List<DemolitionTarget> ts = new ArrayList<>(); for (GridPos p : ps) ts.add(new DemolitionTarget(p,STONE,"test")); return new DemolitionOrder("ord-1",0,ts,confirmed); }
    static DemolitionImpact impact(DemolitionRisk... risks) { return new DemolitionImpact("ord-1",0,List.of(new DemolitionTarget(P0,STONE,"test")),List.of(),List.of(),List.of(),List.of(),List.of(),List.of(),List.of(risks),false,false,false,List.of(),true,false,List.of()); }
    static ToolCapability tool() { return new ToolCapability(ToolKind.PLAYER_CONTROLLER,false,true,1,8,100L,true,Set.of(),List.of()); }
    static List<DemolitionReceipt> run(DemolitionRulesTest_Exec x) { return x.go(); }
    @FunctionalInterface interface DemolitionRulesTest_Exec { List<DemolitionReceipt> go(); }
    static List<DemolitionReceipt> exec(DemolitionOrder o, List<DemolitionTarget> ts, World w, ProtectionPolicy prot, Bridge b, DemolitionImpact imp, ToolCapability t, long tick, CancelToken c, List<DemolitionReceipt> sink) {
        return new DemolitionExecutor(b,List.of()).execute(o,ts,w,prot,DemolitionImpactList.from(imp),t,true,true,true,false,false,false,false,true,0,3L,tick,c,sink::add);
    }
    static ProtectionPolicy allow() { return (p,a,r) -> new ProtectionVerdict(ProtectionDecision.ALLOW,ProtectionSource.PASSIVE,""); }
    @Test void unconfirmedNeverDispatchesAndMismatchProtectionExpiryRevisionsGate() {
        World w = new World(STONE,P0); Bridge b = new Bridge(); List<DemolitionReceipt> sink = new ArrayList<>();
        var un = exec(order(false,P0),List.of(new DemolitionTarget(P0,STONE,"r")),w,allow(),b,impact(),tool(),1L,CancelToken.none(),sink);
        assertEquals(1,un.size()); assertEquals("RTS-BLD-032",un.get(0).errorCode()); assertEquals(0,b.submits); assertEquals(1,sink.size());
        var ok = exec(order(true,P0),List.of(new DemolitionTarget(P0,STONE,"r")),w,allow(),b,impact(),tool(),2L,CancelToken.none(),new ArrayList<>());
        assertEquals(DemolitionOutcome.REMOVED,ok.get(0).outcome(), ok.get(0).toString()); assertEquals("true",ok.get(0).evidence().get("delivered")); assertEquals("",ok.get(0).errorCode()); assertEquals(1,b.submits);
        World wrong = new World(DIRT,P0); Bridge nb = new Bridge(); var mis = exec(order(true,P0),List.of(new DemolitionTarget(P0,STONE,"r")),wrong,allow(),nb,impact(),tool(),3L,CancelToken.none(),new ArrayList<>());
        assertEquals("RTS-BLD-019",mis.get(0).errorCode()); assertEquals(0,nb.submits);
        var deny = exec(order(true,P0),List.of(new DemolitionTarget(P0,STONE,"r")),w,(p,a,r)->new ProtectionVerdict(ProtectionDecision.DENY,ProtectionSource.PASSIVE,""),b,impact(),tool(),4L,CancelToken.none(),new ArrayList<>());
        assertEquals("RTS-BLD-017",deny.get(0).errorCode()); assertEquals(1,b.submits, "no side effect for protected cell");
        var unknown = exec(order(true,P0),List.of(new DemolitionTarget(P0,STONE,"r")),w,(p,a,r)->new ProtectionVerdict(ProtectionDecision.UNKNOWN,ProtectionSource.PASSIVE,""),b,impact(),tool(),4L,CancelToken.none(),new ArrayList<>());
        assertEquals("RTS-BLD-018",unknown.get(0).errorCode()); assertEquals(1,b.submits);
        var stale = new DemolitionExecutor(b,List.of()).execute(order(true,P0),List.of(new DemolitionTarget(P0,STONE,"r")),w,allow(),DemolitionImpactList.from(impact()),tool(),true,true,true,false,false,false,false,true,0,2L,5L,CancelToken.none(),x->{});
        assertEquals("RTS-BLD-035",stale.get(0).errorCode()); assertEquals(DemolitionOutcome.STALE,stale.get(0).outcome());
        var dim = new DemolitionExecutor(b,List.of()).execute(order(true,P0),List.of(new DemolitionTarget(P0,STONE,"r")),w,allow(),DemolitionImpactList.from(impact()),tool(),true,true,true,false,false,false,false,true,-1,3L,5L,CancelToken.none(),x->{});
        assertEquals("RTS-BLD-015",dim.get(0).errorCode());
        w.loaded=false; Bridge cb=new Bridge(); var chunk=exec(order(true,P0),List.of(new DemolitionTarget(P0,STONE,"r")),w,allow(),cb,impact(),tool(),5L,CancelToken.none(),new ArrayList<>()); assertEquals("RTS-BLD-016",chunk.get(0).errorCode()); assertEquals(0,cb.submits);
    }
    @Test void dangerToolsAoeAndUnsafeImpactStopAllFurtherTargets() {
        World w = new World(STONE,P0,P1); Bridge b = new Bridge();
        var foot = exec(order(true,P0,P1),order(true,P0,P1).targets(),w,allow(),b,impact(),tool(),1L,CancelToken.none(),new ArrayList<>());
        assertEquals("", foot.get(0).errorCode()); // both removed
        Bridge b2 = new Bridge(); List<DemolitionReceipt> sink = new ArrayList<>();
        var aoe = new DemolitionExecutor(b2,List.of()).execute(order(true,P0,P1),order(true,P0,P1).targets(),w,allow(),DemolitionImpactList.from(impact()),tool(),true,true,true,false,false,false,true,true,0,3L,2L,CancelToken.none(),sink::add);
        assertEquals("RTS-BLD-021",aoe.get(0).errorCode()); assertEquals(0,b2.submits); assertEquals(2,aoe.size()); assertEquals(DemolitionOutcome.SKIPPED,aoe.get(1).outcome());
        for (DemolitionSafetyGate.Check c : List.of(DemolitionSafetyGate.evaluate(new DemolitionTarget(P0,STONE,"x"),new ProtectionVerdict(ProtectionDecision.ALLOW,ProtectionSource.PASSIVE,""),null,false,false,false,false,true),
                DemolitionSafetyGate.evaluate(new DemolitionTarget(P0,STONE,"x"),new ProtectionVerdict(ProtectionDecision.ALLOW,ProtectionSource.PASSIVE,""),tool(),false,true,false,false,true),
                DemolitionSafetyGate.evaluate(new DemolitionTarget(P0,STONE,"x"),new ProtectionVerdict(ProtectionDecision.ALLOW,ProtectionSource.PASSIVE,""),tool(),false,false,true,false,true))) { assertFalse(c.ok()); assertEquals("RTS-BLD-021",c.code()); }
        var badImpact = exec(order(true,P0),List.of(new DemolitionTarget(P0,STONE,"r")),w,allow(),b2,impact(DemolitionRisk.CONTAINER_UNKNOWN),tool(),3L,CancelToken.none(),new ArrayList<>());
        assertEquals("RTS-BLD-032",badImpact.get(0).errorCode()); assertEquals(0,b2.submits);
        var unknownContent=new Bridge(); List<DemolitionReceipt> s2=new ArrayList<>();
        var blocked = new DemolitionExecutor(unknownContent,List.of()).execute(order(true,P0),List.of(new DemolitionTarget(P0,STONE,"r")),w,allow(),DemolitionImpactList.from(impact(DemolitionRisk.CONTAINER_CONTENTS_PRESENT)),tool(),false,true,true,false,false,false,false,true,0,3L,3L,CancelToken.none(),s2::add);
        assertEquals("RTS-BLD-032",blocked.get(0).errorCode()); assertEquals(0,unknownContent.submits); assertTrue(blocked.get(0).evidence().toString().indexOf("NBT")<0);
    }
    @Test void dependencyGateUsesP086ReverseOrderAndChainPlannerTruncatesAt512() {
        DemolitionOrder o = order(true,P0,P1); DependencyOrder good = new DependencyOrder(List.of(new DependencyNode(P1,StructureRole.CASING,1,Set.of(P0)),new DependencyNode(P0,StructureRole.CONTROLLER,0,Set.of())),List.of(),true,false,false,List.of(),"","");
        var check=DemolitionDependencyGate.plan(o,good); assertTrue(check.ok()); assertEquals(List.of(P1,P0),check.ordered().stream().map(DemolitionTarget::pos).toList());
        assertTrue(DemolitionDependencyGate.isNext(o,good,new DemolitionTarget(P1,STONE,"x"),Set.of()));
        assertFalse(DemolitionDependencyGate.isNext(o,good,new DemolitionTarget(P0,STONE,"x"),Set.of()));
        assertFalse(DemolitionDependencyGate.plan(o,new DependencyOrder(List.of(),List.of(),false,false,false,List.of(),"RTS-STR-001","x")).ok());
        Map<GridPos,BlockIdentity> map = new LinkedHashMap<>(); int n=600; for(int x=0;x<n;x++) map.put(new GridPos(x,64,0),STONE);
        var plan=DemolitionChainPlanner.expand(order(true,P0),map::get,pos->{int x=pos.x(); return x+1<n?List.of(new GridPos(x+1,64,0)):List.of();},p->true);
        assertEquals(512,plan.executable().size()); assertTrue(plan.isTruncated()); assertEquals(88,plan.truncatedCount()); assertEquals(600,plan.executable().size()+plan.truncatedCount());
    }
}
