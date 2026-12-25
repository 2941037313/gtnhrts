package com.gtnhrts.rts.test.archcore.safety;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.StructureRole;
import com.gtnhrts.rts.api.build.DemolitionOrder;
import com.gtnhrts.rts.archcore.safety.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class DependencyOrderTest {
    static DependencyNode node(int x,int y,int z,StructureRole role,int phase,GridPos...deps){return new DependencyNode(new GridPos(x,y,z),role,phase,Set.of(deps));}
    static List<DependencyNode> sample(){
        GridPos base=new GridPos(0,0,0),casing=new GridPos(0,1,0),hatch=new GridPos(0,2,0),controller=new GridPos(1,1,0);
        return List.of(node(0,0,0,StructureRole.ANY,0),node(0,1,0,StructureRole.CASING,1,base),node(0,2,0,StructureRole.HATCH,2,casing),
                node(1,1,0,StructureRole.CONTROLLER,3),node(2,2,0,StructureRole.OPTIONAL,4,controller));
    }
    @Test void buildOrdersBottomUpStructureControllerWireAndDemolitionReversesEdges(){
        List<DependencyNode> nodes=sample();
        DependencyOrder build=DependencyPlanner.build(nodes); assertTrue(build.valid()); assertFalse(build.truncated());
        assertEquals(List.of(new GridPos(0,0,0),new GridPos(0,1,0),new GridPos(0,2,0),new GridPos(1,1,0),new GridPos(2,2,0)),build.ordered().stream().map(DependencyNode::cell).toList());
        DependencyOrder demo=DependencyPlanner.demolish(nodes); assertTrue(demo.valid());
        assertEquals(List.of(new GridPos(2,2,0),new GridPos(1,1,0),new GridPos(0,2,0),new GridPos(0,1,0),new GridPos(0,0,0)),demo.ordered().stream().map(DependencyNode::cell).toList());
        assertEquals(nodes.get(0).dependsOn(),demo.ordered().get(4).dependsOn(),"input nodes/semantics unchanged");
    }
    @Test void stableTieBreakByNamePhaseThenYThenXThenZ(){
        List<DependencyNode> nodes=List.of(node(2,0,0,StructureRole.ANY,0),node(0,0,5,StructureRole.ANY,0),node(1,1,0,StructureRole.ANY,0),node(0,0,0,StructureRole.ANY,1));
        DependencyOrder b=DependencyPlanner.build(nodes); assertEquals(List.of(new GridPos(0,0,5),new GridPos(2,0,0),new GridPos(1,1,0),new GridPos(0,0,0)),b.ordered().stream().map(DependencyNode::cell).toList());
        DependencyOrder b2=DependencyPlanner.build(List.of(nodes.get(3),nodes.get(1),nodes.get(2),nodes.get(0))); assertEquals(b,b2);
    }
    @Test void unknownDependencySelfDependencyDuplicateAndCycleReject032WithNoPartialOrder(){
        DependencyNode a=node(0,0,0,StructureRole.ANY,0),b=node(1,0,0,StructureRole.ANY,0);
        DependencyOrder unknown=DependencyPlanner.build(List.of(a,node(1,0,0,StructureRole.ANY,0,new GridPos(9,9,9)))); assertFalse(unknown.valid()); assertEquals("RTS-BLD-032",unknown.code()); assertTrue(unknown.ordered().isEmpty());
        DependencyOrder self=DependencyPlanner.build(List.of(node(0,0,0,StructureRole.ANY,0,new GridPos(0,0,0)))); assertFalse(self.valid()); assertEquals("RTS-BLD-032",self.code());
        DependencyOrder dup=DependencyPlanner.build(List.of(a,a)); assertFalse(dup.valid()); assertTrue(dup.ordered().isEmpty());
        DependencyNode cycA=node(0,0,0,StructureRole.ANY,0,new GridPos(1,0,0)),cycB=node(1,0,0,StructureRole.ANY,0,new GridPos(0,0,0));
        for(DependencyOrder d:new DependencyOrder[]{DependencyPlanner.build(List.of(cycA,cycB)),DependencyPlanner.demolish(List.of(cycA,cycB))}){assertFalse(d.valid());assertEquals("RTS-BLD-032",d.code());assertTrue(d.ordered().isEmpty());}
    }
    @Test void atomicGroupsMustSharePhaseAndDemolitionChainTruncatesAt512WithExplicitList(){
        GridPos p0=new GridPos(0,0,0),p1=new GridPos(1,0,0); List<DependencyNode> pair=List.of(node(0,0,0,StructureRole.ANY,0),node(1,0,0,StructureRole.ANY,1));
        DependencyOrder good=DependencyPlanner.build(pair,List.of(Set.of(p0))); assertTrue(good.valid()); assertEquals(1,good.atomicGroups().size());
        DependencyOrder mixed=DependencyPlanner.build(pair,List.of(Set.of(p0,p1))); assertFalse(mixed.valid()); assertEquals("RTS-BLD-032",mixed.code()); assertTrue(mixed.ordered().isEmpty());
        List<DependencyNode> many=new ArrayList<>(); for(int x=0;x<513;x++)many.add(node(x,0,0,StructureRole.ANY,0));
        DependencyOrder fullBuild=DependencyPlanner.build(many); assertTrue(fullBuild.valid()); assertEquals(513,fullBuild.ordered().size()); assertFalse(fullBuild.truncated());
        DependencyOrder capped=DependencyPlanner.demolish(many); assertTrue(capped.valid()); assertTrue(capped.truncated()); assertTrue(capped.requiresConfirmation()); assertEquals(DemolitionOrder.MAX_CHAIN_REMOVE,capped.ordered().size());
        assertEquals(List.of(new GridPos(512,0,0)),capped.truncatedCells()); assertEquals("RTS-BLD-007",capped.code()); assertTrue(capped.ordered().stream().noneMatch(n->n.cell().equals(new GridPos(512,0,0))));
    }
}
