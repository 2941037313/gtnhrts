package com.gtnhrts.rts.test.archcore.blueprint.diff;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.archcore.blueprint.diff.*;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import com.gtnhrts.rts.archcore.blueprint.transform.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class BlueprintDiffTest {
    static final GridPos ORIGIN=new GridPos(0,0,0);
    static final ProtectionPolicy ALLOW=(pos,action,rev)->new ProtectionVerdict(ProtectionDecision.ALLOW,ProtectionSource.PASSIVE,"ok");
    static Blueprint single(String block,int meta,Map<String,String> props,Map<String,String> config){
        return new BlueprintBuilder().sourceName("diff-test").sourceHash("sha256:"+"a".repeat(64)).size(1,1,1)
                .cell(new BlueprintCell(ORIGIN,block,meta,props,config,Map.of(),List.of())).build();
    }
    static Blueprint stone(){return single("gt:stone_block",0,Map.of("facing","NORTH"),Map.of("machineId","gt:stone_block","mode","A"));}
    static WorldSiteView view(int dim,long rev,Map<GridPos,SiteCell> cells,SiteCell fallback){
        return new WorldSiteView(){public int dimension(){return dim;} public long revision(){return rev;} public Optional<SiteCell> read(GridPos p){SiteCell c=cells.get(p);return Optional.of(c==null?fallback:c);}};
    }
    static WorldSiteView airSite(){return view(0,1,Map.of(),SiteCell.emptyAir());}
    static SiteCell sameSite(){ return SiteCell.present("gt:stone_block",0,Map.of("facing","NORTH"),Map.of("machineId","gt:stone_block","mode","A"),false,false); }
    static BlueprintDiff run(Blueprint bp,WorldSiteView site,DiffPolicy policy){return BlueprintDiffer.diff(bp,TransformMath.identity(),ORIGIN,ArraySpecValidator.single(),site,ALLOW,OccupancyView.none(),policy);}

    @Test void exactSameStateIsMatchNoPlacementNoMaterialAndProjectionAlreadyMatched(){
        BlueprintDiff d=run(stone(),view(0,1,Map.of(ORIGIN,sameSite()),SiteCell.emptyAir()),DiffPolicy.standard());
        assertTrue(d.complete()); assertEquals(1,d.summary().count(DiffStatus.MATCH)); CellDiff c=d.cells().get(new CellKey(0,ORIGIN));
        assertEquals(CellAction.ALREADY_MATCHED,c.action()); assertFalse(c.needsMaterial()); assertTrue(d.materials().items().isEmpty()); assertTrue(d.plan().valid()); assertTrue(d.plan().steps().isEmpty());
        assertEquals(ProjectionStatus.ALREADY_MATCHED,d.projection().cells().get(c.key())); assertFalse(d.projection().stale()); assertEquals(c.key(),d.projection().toApiProjection().cells().keySet().stream().map(p->new CellKey(0,p)).findFirst().orElseThrow());
    }
    @Test void sameBlockDifferentPropsOrConfigBecomesConfigOrReplaceOrBlockedByPolicy(){
        SiteCell changed=SiteCell.present("gt:stone_block",0,Map.of("facing","SOUTH"),Map.of("machineId","gt:stone_block","mode","B"),false,false);
        BlueprintDiff config=run(stone(),view(0,1,Map.of(ORIGIN,changed),SiteCell.emptyAir()),DiffPolicy.standard());
        CellDiff c=config.cells().get(new CellKey(0,ORIGIN)); assertEquals(DiffStatus.CONFIG,c.status()); assertEquals(CellAction.CONFIGURE,c.action());
        assertTrue(c.reasons().contains(DiffReason.PROPS_MISMATCH)); assertTrue(c.reasons().contains(DiffReason.CONFIG_MISMATCH)); assertEquals(List.of("props","config"),c.changedFields());
        assertFalse(c.needsMaterial()); assertTrue(config.plan().valid()); assertEquals(1,config.plan().steps().size()); assertEquals(CellAction.CONFIGURE,config.plan().steps().get(0).action());
        DiffPolicy consumes=new DiffPolicy(false,false,true,true,true,100,10); BlueprintDiff cfgMat=run(stone(),view(0,1,Map.of(ORIGIN,changed),SiteCell.emptyAir()),consumes);
        assertTrue(cfgMat.cells().get(new CellKey(0,ORIGIN)).needsMaterial()); assertEquals(1,cfgMat.materials().items().values().iterator().next());
        DiffPolicy noConfig=new DiffPolicy(false,false,false,true,false,100,10); BlueprintDiff blocked=run(stone(),view(0,1,Map.of(ORIGIN,changed),SiteCell.emptyAir()),noConfig);
        assertEquals(DiffStatus.BLOCK,blocked.cells().get(new CellKey(0,ORIGIN)).status()); assertTrue(blocked.cells().get(new CellKey(0,ORIGIN)).reasons().contains(DiffReason.CONFIG_NOT_ALLOWED)); assertNull(blocked.cells().get(new CellKey(0,ORIGIN)).action()); assertFalse(blocked.plan().valid()); assertTrue(blocked.plan().steps().isEmpty());
        DiffPolicy replace=new DiffPolicy(true,false,false,true,false,100,10); BlueprintDiff repl=run(stone(),view(0,1,Map.of(ORIGIN,changed),SiteCell.emptyAir()),replace);
        assertEquals(DiffStatus.REPLACE,repl.cells().get(new CellKey(0,ORIGIN)).status()); assertTrue(repl.cells().get(new CellKey(0,ORIGIN)).needsMaterial()); assertTrue(repl.cells().get(new CellKey(0,ORIGIN)).inRemovals());
    }
    @Test void differentBlockIsBlockedByDefaultAndReplacedOnlyWhenPolicyAllows(){
        SiteCell old=SiteCell.present("minecraft:dirt",0,Map.of(),Map.of(),false,false); WorldSiteView site=view(0,1,Map.of(ORIGIN,old),SiteCell.emptyAir());
        BlueprintDiff strict=run(stone(),site,DiffPolicy.standard()); CellDiff b=strict.cells().get(new CellKey(0,ORIGIN));
        assertEquals(DiffStatus.BLOCK,b.status()); assertTrue(b.reasons().contains(DiffReason.DIFFERENT_BLOCK)); assertTrue(b.reasons().contains(DiffReason.REPLACE_NOT_ALLOWED)); assertFalse(b.needsMaterial()); assertFalse(b.inRemovals()); assertFalse(strict.plan().valid());
        BlueprintDiff perm=run(stone(),site,DiffPolicy.permissive()); CellDiff r=perm.cells().get(new CellKey(0,ORIGIN));
        assertEquals(DiffStatus.REPLACE,r.status()); assertTrue(r.needsMaterial()); assertTrue(r.inRemovals()); assertEquals("minecraft:dirt",r.siteBlockId()); assertEquals("blockId",r.changedFields().get(0));
        assertEquals(1,perm.materials().items().values().iterator().next()); assertEquals("gt:stone_block",perm.materials().items().keySet().iterator().next().itemId()); assertTrue(perm.plan().valid()); assertEquals(CellAction.REPLACE,perm.plan().steps().get(0).action());
    }
    @Test void airOrReplaceableBecomesPlaceAndMaterialsOnlyForNewBlock(){
        BlueprintDiff air=run(stone(),airSite(),DiffPolicy.standard()); CellDiff p=air.cells().get(new CellKey(0,ORIGIN));
        assertEquals(DiffStatus.PLACE,p.status()); assertTrue(p.needsMaterial()); assertFalse(p.inRemovals()); assertEquals(1,air.materials().total());
        SiteCell grass=SiteCell.replaceable("minecraft:tallgrass"); BlueprintDiff repl=run(stone(),view(0,1,Map.of(ORIGIN,grass),SiteCell.emptyAir()),DiffPolicy.standard());
        assertEquals(DiffStatus.PLACE,repl.cells().get(new CellKey(0,ORIGIN)).status()); assertTrue(repl.cells().get(new CellKey(0,ORIGIN)).reasons().contains(DiffReason.REPLACEABLE_AS_AIR));
        DiffPolicy noReplaceable=new DiffPolicy(false,false,true,false,false,100,10); BlueprintDiff blocked=run(stone(),view(0,1,Map.of(ORIGIN,grass),SiteCell.emptyAir()),noReplaceable);
        assertEquals(DiffStatus.BLOCK,blocked.cells().get(new CellKey(0,ORIGIN)).status());
    }
    @Test void unavailableOrUnknownSiteIsNeverAirAndProducesNoExecutableSteps(){
        for(SiteStatus status:new SiteStatus[]{SiteStatus.UNLOADED,SiteStatus.UNREADABLE,SiteStatus.UNKNOWN_BLOCK}){
            BlueprintDiff d=run(stone(),view(0,1,Map.of(),SiteCell.of(status)),DiffPolicy.standard());
            CellDiff c=d.cells().get(new CellKey(0,ORIGIN)); assertEquals(DiffStatus.UNKNOWN,c.status()); assertFalse(c.needsMaterial()); assertTrue(d.materials().items().isEmpty());
            assertFalse(d.plan().valid()); assertTrue(d.plan().steps().isEmpty()); assertTrue(d.projection().stale()); assertEquals(ProjectionStatus.BLOCKED,d.projection().cells().get(c.key()));
            assertTrue(c.reasons().contains(status==SiteStatus.UNLOADED?DiffReason.UNLOADED:status==SiteStatus.UNREADABLE?DiffReason.UNREADABLE:DiffReason.UNKNOWN_BLOCK));
        }
        BlueprintDiff missing=run(stone(),new WorldSiteView(){public int dimension(){return 0;}public long revision(){return 1;}public Optional<SiteCell> read(GridPos p){return Optional.empty();}},DiffPolicy.standard());
        assertEquals(DiffStatus.UNKNOWN,missing.cells().get(new CellKey(0,ORIGIN)).status()); assertTrue(missing.cells().get(new CellKey(0,ORIGIN)).reasons().contains(DiffReason.NO_SITE_DATA));
    }
    @Test void protectionOccupancyInventoryAndBoundaryReasonsAreStructuredAndBlocked(){
        ProtectionPolicy deny=(p,a,r)->new ProtectionVerdict(ProtectionDecision.DENY,ProtectionSource.CLAIM,"protected");
        OccupancyView occupied=p->List.of(new Occupancy(p,OccupancyKind.PLAYER_CLAIM,"owner",1));
        BlueprintDiff pd=BlueprintDiffer.diff(stone(),TransformMath.identity(),ORIGIN,ArraySpecValidator.single(),airSite(),deny,OccupancyView.none(),DiffPolicy.standard());
        CellDiff p=pd.cells().get(new CellKey(0,ORIGIN)); assertEquals(DiffStatus.BLOCK,p.status()); assertTrue(p.reasons().contains(DiffReason.PROTECTED_DENY)); assertFalse(p.needsMaterial());
        ProtectionPolicy unknown=(pos,action,rev)->new ProtectionVerdict(ProtectionDecision.UNKNOWN,ProtectionSource.SERVER_EVENT,"?");
        BlueprintDiff pu=BlueprintDiffer.diff(stone(),TransformMath.identity(),ORIGIN,ArraySpecValidator.single(),airSite(),unknown,OccupancyView.none(),DiffPolicy.standard());
        assertTrue(pu.cells().get(new CellKey(0,ORIGIN)).reasons().contains(DiffReason.PROTECTION_UNKNOWN));
        BlueprintDiff both=BlueprintDiffer.diff(stone(),TransformMath.identity(),ORIGIN,ArraySpecValidator.single(),airSite(),deny,occupied,DiffPolicy.standard());
        CellDiff bo=both.cells().get(new CellKey(0,ORIGIN)); assertTrue(bo.reasons().contains(DiffReason.OCCUPIED)); assertTrue(bo.reasons().contains(DiffReason.PROTECTED_DENY));
        SiteCell inv=SiteCell.present("gt:stone_block",0,Map.of("facing","NORTH"),Map.of("machineId","gt:stone_block","mode","B"),false,true);
        BlueprintDiff bi=run(stone(),view(0,1,Map.of(ORIGIN,inv),SiteCell.emptyAir()),DiffPolicy.standard());
        assertEquals(DiffStatus.BLOCK,bi.cells().get(new CellKey(0,ORIGIN)).status()); assertTrue(bi.cells().get(new CellKey(0,ORIGIN)).reasons().contains(DiffReason.INVENTORY_DEVICE));
        for(SiteStatus s:new SiteStatus[]{SiteStatus.CROSS_DIMENSION,SiteStatus.OUT_OF_BOUNDS}){BlueprintDiff b=run(stone(),view(0,1,Map.of(),SiteCell.of(s)),DiffPolicy.standard());CellDiff c=b.cells().get(new CellKey(0,ORIGIN));assertEquals(DiffStatus.BLOCK,c.status());assertTrue(c.reasons().contains(s==SiteStatus.CROSS_DIMENSION?DiffReason.CROSS_DIMENSION:DiffReason.WORLD_BOUNDARY));}
    }
}
