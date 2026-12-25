package com.gtnhrts.rts.test.archcore.safety;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.archcore.safety.*;
import org.junit.jupiter.api.Test;

class ToolGuardTest {
    static final GridPos TARGET=new GridPos(2,0,0),FEET=new GridPos(0,0,0),HEAD=new GridPos(0,1,0);
    static final BlockIdentity EXPECTED=new BlockIdentity("gt:machine",7,"gt:machine:modelA");
    static ToolFacts safe(GridPos target,BlockIdentity observed){
        return new ToolFacts("pickaxe","minecraft:diamond_pickaxe",false,100,1,5.0d,100.0d,true,true,
                new DemolitionTarget(target,EXPECTED,"test"),observed,FEET,HEAD,false,1L);
    }
    static ToolFacts with(ToolFacts b,boolean aoe,boolean canBreak,int durability,int slots,double range,boolean energy,boolean liquid,GridPos feet,GridPos head,BlockIdentity observed){
        return new ToolFacts(b.toolKind(),b.heldItemId(),aoe,durability,slots,range,b.energy(),energy,canBreak,b.target(),observed,feet,head,liquid,b.observedRevision());
    }
    @Test void safeFactsAllowAndEveryCallIsStatelessFresh(){
        ToolFacts f=safe(TARGET,EXPECTED); assertTrue(ToolGuard.check(f).allowed());
        ToolFacts unsafe=with(f,true,true,100,1,5,true,false,FEET,HEAD,EXPECTED);
        assertEquals("RTS-BLD-021",ToolGuard.check(unsafe).code()); assertTrue(ToolGuard.check(f).allowed(),"previous allow was not cached; safe facts remain safe");
    }
    @Test void identityMismatchIncludingSameBlockDifferentMachineIdIs019Stale(){
        SafetyVerdict block=ToolGuard.check(safe(TARGET,new BlockIdentity("gt:other",7,"gt:machine:modelA"))); assertEquals("RTS-BLD-019",block.code()); assertEquals(ProtectionDecision.DENY,block.decision());
        SafetyVerdict meta=ToolGuard.check(safe(TARGET,new BlockIdentity("gt:machine",8,"gt:machine:modelA"))); assertEquals("RTS-BLD-019",meta.code());
        SafetyVerdict model=ToolGuard.check(safe(TARGET,new BlockIdentity("gt:machine",7,"gt:machine:modelB"))); assertEquals("RTS-BLD-019",model.code());
    }
    @Test void aoeFootHeadLiquidUnbreakableDurabilitySlotEnergyAndRangeAreUnsafe021(){
        ToolFacts base=safe(TARGET,EXPECTED);
        ToolFacts[] unsafe={
            with(base,true,true,100,1,5,true,false,FEET,HEAD,EXPECTED),
            with(base,false,false,100,1,5,true,false,FEET,HEAD,EXPECTED),
            with(base,false,true,100,1,5,true,true,FEET,HEAD,EXPECTED),
            with(base,false,true,0,1,5,true,false,FEET,HEAD,EXPECTED),
            with(base,false,true,100,0,5,true,false,FEET,HEAD,EXPECTED),
            with(base,false,true,100,1,5,false,false,FEET,HEAD,EXPECTED),
            with(base,false,true,100,1,0.5,true,false,FEET,HEAD,EXPECTED),
            with(base,false,true,100,1,5,true,false,TARGET,HEAD,EXPECTED),
            with(base,false,true,100,1,5,true,false,FEET,TARGET,EXPECTED)
        };
        for(ToolFacts f:unsafe){SafetyVerdict v=ToolGuard.check(f); assertEquals(ProtectionDecision.DENY,v.decision()); assertEquals("RTS-BLD-021",v.code(),v.detail());}
        assertEquals("RTS-BLD-021",ToolGuard.check(null).code()); assertEquals(ProtectionDecision.UNKNOWN,ToolGuard.check(null).decision());
    }
}
