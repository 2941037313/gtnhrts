package com.gtnhrts.rts.test.archcore.safety;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.archcore.safety.*;
import com.gtnhrts.rts.core.perm.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ProtectionPolicyTest {
    static final GridPos P=new GridPos(2,3,4);
    static final UUID ACTOR=new UUID(1,1);
    static final ScopeId SCOPE=ScopeId.global();
    static PermissionService perms(boolean allow){
        return new PermissionService(){
            public PermissionDecision checkPlayer(PlayerCheck r){return allow?PermissionDecision.allow(r.capability(),"player:"+r.playerId(),1):PermissionDecision.deny(PermissionCodes.NOT_GRANTED,r.capability(),"player:"+r.playerId(),1);}
            public PermissionDecision checkCommand(CommandCheck r){throw new UnsupportedOperationException();}
            public PermissionDecision checkModule(ModuleCheck r){throw new UnsupportedOperationException();}
            public PermissionPolicy snapshot(){throw new UnsupportedOperationException();}
        };
    }
    static WorkInProgressGuard idleWip(){return new WorkInProgressGuard((p,r)->Optional.of(new WorkFacts(p,WorkFacts.WorkState.IDLE_EMPTY,r,"test")));}
    static ProtectionSourceProvider provider(ProtectionDecision d,ProtectionSource s,String reason){return (p,a,r)->new ProtectionVerdict(d,s,reason);}
    static ProtectionSourceProvider passiveAllow(){return provider(ProtectionDecision.ALLOW,ProtectionSource.PASSIVE,"air/replaceable");}
    static SafetyRequest req(SafetyAction a){return new SafetyRequest(ACTOR,CommandOrigin.PLAYER_UI,SCOPE,0,7L,a,P,null);}
    static SafetyPolicy policy(List<ProtectionSourceProvider> ps,WorkInProgressGuard wip,OccupancyLedger ledger){return new SafetyPolicy(perms(true),ps,wip,ledger);}

    @Test void passiveAndPassiveLineDenyAndWorkspaceScopeCannotOverrideProtection(){
        ProtectionSourceProvider passive=(p,a,r)->new ProtectionVerdict(ProtectionDecision.DENY,ProtectionSource.PASSIVE,"existing building");
        SafetyPolicy policy=policy(List.of(passive),idleWip(),null);
        for(SafetyAction a:List.of(SafetyAction.PLACE,SafetyAction.REPLACE,SafetyAction.CONFIGURE,SafetyAction.REMOVE)){
            SafetyVerdict v=policy.evaluate(req(a)); assertEquals(ProtectionDecision.DENY,v.decision()); assertEquals(ProtectionSource.PASSIVE,v.source()); assertEquals("RTS-BLD-017",v.code()); assertFalse(v.allowed());
        }
        ScopeGuard scopeAllow=new ScopeGuard(r->ScopeVerdict.allow(),perms(true));
        assertEquals(ProtectionDecision.ALLOW,scopeAllow.check(new ScopeRequest(ACTOR,CommandOrigin.PLAYER_UI,SCOPE,0,7L,SafetyAction.PLACE,P)).decision());
        assertEquals(ProtectionDecision.DENY,policy.evaluate(req(SafetyAction.PLACE)).decision(),"scope allow cannot grant protection");
        SafetyPolicy line=policy(List.of(provider(ProtectionDecision.DENY,ProtectionSource.PASSIVE_LINE,"passive line")),idleWip(),null);
        SafetyVerdict lv=line.evaluate(req(SafetyAction.PLACE)); assertEquals(ProtectionDecision.DENY,lv.decision()); assertEquals(ProtectionSource.PASSIVE_LINE,lv.source()); assertEquals("RTS-BLD-017",lv.code());
    }
    @Test void unknownFaultsAndMissingPassiveAreNeverAllowAndVerdictIsRecomputedByRevision(){
        AtomicInteger calls=new AtomicInteger();
        ProtectionSourceProvider dynamic=(p,a,r)->{
            calls.incrementAndGet(); if(r==1L)return new ProtectionVerdict(ProtectionDecision.ALLOW,ProtectionSource.PASSIVE,"air");
            if(r==2L)return new ProtectionVerdict(ProtectionDecision.UNKNOWN,ProtectionSource.PASSIVE,"unreadable");
            return new ProtectionVerdict(ProtectionDecision.DENY,ProtectionSource.PASSIVE,"changed");
        };
        SafetyPolicy p=policy(List.of(dynamic),idleWip(),null);
        assertTrue(p.evaluate(new SafetyRequest(ACTOR,CommandOrigin.PLAYER_UI,SCOPE,0,1L,SafetyAction.PLACE,P,null)).allowed());
        SafetyVerdict unknown=p.evaluate(new SafetyRequest(ACTOR,CommandOrigin.PLAYER_UI,SCOPE,0,2L,SafetyAction.PLACE,P,null));
        assertEquals(ProtectionDecision.UNKNOWN,unknown.decision()); assertEquals("RTS-BLD-018",unknown.code()); assertFalse(unknown.allowed());
        SafetyVerdict deny=p.evaluate(new SafetyRequest(ACTOR,CommandOrigin.PLAYER_UI,SCOPE,0,3L,SafetyAction.PLACE,P,null));
        assertEquals(ProtectionDecision.DENY,deny.decision()); assertEquals(3,calls.get(),"no revision cache");
        SafetyPolicy fault=policy(List.of((pos,a,r)->{throw new IllegalStateException("provider down");}),idleWip(),null);
        SafetyVerdict fv=fault.evaluate(req(SafetyAction.PLACE)); assertEquals(ProtectionDecision.UNKNOWN,fv.decision()); assertEquals("RTS-BLD-018",fv.code());
        assertFalse(policy(List.of(),idleWip(),null).evaluate(req(SafetyAction.PLACE)).allowed(),"missing passive source is not allow");
        ProtectionVerdict unknownAction=p.check(P,"NOT_AN_ACTION",1L); assertEquals(ProtectionDecision.UNKNOWN,unknownAction.decision());
        ProtectionVerdict unknownReturn=policy(List.of((pos,a,r)->null),idleWip(),null).check(P,"PLACE",1L);
        assertEquals(ProtectionDecision.UNKNOWN,unknownReturn.decision());
    }
    @Test void denyDominatesUnknownWhichDominatesAllowAndAllBlockersAreAggregated(){
        SafetyPolicy p=policy(List.of(passiveAllow(),provider(ProtectionDecision.UNKNOWN,ProtectionSource.CLAIM,"claim unreadable"),provider(ProtectionDecision.DENY,ProtectionSource.SPAWN,"spawn")),idleWip(),null);
        SafetyVerdict v=p.evaluate(req(SafetyAction.PLACE));
        assertEquals(ProtectionDecision.DENY,v.decision()); assertEquals(ProtectionSource.SPAWN,v.source()); assertEquals("RTS-BLD-017",v.code());
        assertTrue(v.conflicts().stream().anyMatch(s->s.startsWith("CLAIM:"))); assertTrue(v.conflicts().stream().anyMatch(s->s.startsWith("SPAWN:")));
        SafetyPolicy u=policy(List.of(passiveAllow(),provider(ProtectionDecision.UNKNOWN,ProtectionSource.CLAIM,"claim unreadable")),idleWip(),null);
        SafetyVerdict uv=u.evaluate(req(SafetyAction.PLACE)); assertEquals(ProtectionDecision.UNKNOWN,uv.decision()); assertEquals(ProtectionSource.CLAIM,uv.source()); assertEquals("RTS-BLD-018",uv.code());
        assertTrue(policy(List.of(passiveAllow()),idleWip(),null).evaluate(req(SafetyAction.PLACE)).allowed());
    }
    @Test void existingBuildingIsProtectedByPassiveButAirReplaceableAndExplicitReplaceCanPass(){
        ProtectionSourceProvider site=(pos,a,r)->new ProtectionVerdict(a==SafetyAction.REPLACE?ProtectionDecision.ALLOW:ProtectionDecision.DENY,ProtectionSource.PASSIVE,a==SafetyAction.REPLACE?"explicit replace":"existing building");
        SafetyPolicy strict=policy(List.of(site),idleWip(),null);
        assertEquals(ProtectionDecision.DENY,strict.evaluate(req(SafetyAction.CONFIGURE)).decision());
        assertEquals(ProtectionDecision.ALLOW,strict.evaluate(req(SafetyAction.REPLACE)).decision(),"explicit replace is allowed only when injected passive source permits it");
        SafetyPolicy open=policy(List.of(passiveAllow()),idleWip(),null); assertTrue(open.evaluate(req(SafetyAction.PLACE)).allowed());
    }
    @Test void wipActiveDenyUnknownStaleAndPermissionGateOrder(){
        WorkInProgressGuard active=new WorkInProgressGuard((p,r)->Optional.of(new WorkFacts(p,WorkFacts.WorkState.RUNNING,r,"test")));
        SafetyPolicy p=policy(List.of(passiveAllow()),active,null);
        SafetyVerdict v=p.evaluate(req(SafetyAction.REMOVE)); assertEquals(ProtectionDecision.DENY,v.decision()); assertEquals(ProtectionSource.IN_PROGRESS,v.source()); assertEquals("RTS-BLD-017",v.code());
        assertEquals(ProtectionDecision.ALLOW,p.evaluate(req(SafetyAction.CANCEL)).decision(),"cancel only stops new actions");
        AtomicInteger providerCalls=new AtomicInteger();
        SafetyPolicy noPerm=new SafetyPolicy(perms(false),List.of((pos,a,r)->{providerCalls.incrementAndGet();return new ProtectionVerdict(ProtectionDecision.ALLOW,ProtectionSource.PASSIVE,"x");}),idleWip(),null);
        SafetyVerdict denied=noPerm.evaluate(req(SafetyAction.PLACE));
        assertEquals(ProtectionDecision.DENY,denied.decision()); assertEquals("RTS-CORE-015",denied.code()); assertFalse(denied.messageKey().isEmpty()); assertEquals(0,providerCalls.get(),"permission is first");
        WorkInProgressGuard stale=new WorkInProgressGuard((pos,r)->Optional.of(new WorkFacts(pos,WorkFacts.WorkState.IDLE_EMPTY,r-1,"test")));
        SafetyVerdict sv=policy(List.of(passiveAllow()),stale,null).evaluate(req(SafetyAction.PLACE)); assertEquals(ProtectionDecision.UNKNOWN,sv.decision()); assertEquals("RTS-BLD-018",sv.code());
    }
    @Test void claimSpawnAndServerFactsDistinguishNotInstalledUnreadableAllowAndDeny(){
        assertEquals(ProtectionDecision.ALLOW,ClaimFacts.notInstalled().check(P,SafetyAction.PLACE,1).decision());
        assertEquals(ProtectionDecision.UNKNOWN,ClaimFacts.unreadable().check(P,SafetyAction.PLACE,1).decision());
        Bounds area=new Bounds(new GridPos(0,0,0),new GridPos(10,10,10));
        assertEquals(ProtectionDecision.DENY,ClaimFacts.readable(List.of(area)).check(P,SafetyAction.PLACE,1).decision());
        assertEquals(ProtectionDecision.ALLOW,ClaimFacts.readable(List.of(area)).check(new GridPos(20,0,0),SafetyAction.PLACE,1).decision());
        assertEquals(ProtectionDecision.ALLOW,ServerEventFacts.none().check(P,SafetyAction.PLACE,1).decision());
        assertEquals(ProtectionDecision.UNKNOWN,ServerEventFacts.fault().check(P,SafetyAction.PLACE,1).decision());
        assertEquals(ProtectionDecision.DENY,ServerEventFacts.active().check(P,SafetyAction.PLACE,1).decision());
        assertEquals(ProtectionDecision.DENY,SpawnRegion.readable(new GridPos(0,0,0),new GridPos(5,5,5)).check(P,SafetyAction.PLACE,1).decision());
        assertEquals(ProtectionDecision.ALLOW,SpawnRegion.readable(new GridPos(0,0,0),new GridPos(1,1,1)).check(P,SafetyAction.PLACE,1).decision());
        assertEquals(ProtectionDecision.UNKNOWN,SpawnRegion.unreadable().check(P,SafetyAction.PLACE,1).decision());
    }
}
