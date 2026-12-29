package com.rtsforeman.legacy.building.topdown.client.rendering.builder;
import com.rtsforeman.legacy.building.topdown.client.screen.shape.ShapeDataRecords;
import com.rtsforeman.legacy.building.topdown.platform.block.BlockState;
import net.minecraft.client.Minecraft;
import com.rtsforeman.legacy.building.topdown.platform.render.BufferBuilder;
import net.minecraft.item.ItemStack;
import com.rtsforeman.legacy.building.topdown.platform.block.EnumBlockRenderType;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import java.util.List;
/** 1.12 建造预览编排入口。 */
public final class BuildGhostRenderer{
 static final float BUILD_GHOST_ALPHA=.8F;private BuildGhostRenderer(){}
 static void render(Minecraft mc,ShapeDataRecords.GhostPreview preview,BufferBuilder lines,BufferBuilder fills,boolean model,boolean wire){
  if(preview==null||preview.blocks()==null||preview.blocks().isEmpty())return;List<BlockPos>b=preview.blocks();BlockState s=BuildGhostBlockStateResolver.resolve(mc,b.get(0));
  if(model){if(s!=null&&s.getRenderType()==EnumBlockRenderType.MODEL)BuildGhostModelRenderer.renderModels(mc,b,fills,s);else{ItemStack egg=BuildGhostBlockStateResolver.resolveSpawnEggStack(mc);if(!com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(egg))EntityGhostRenderer.renderEntities(mc,b,fills,egg);else if(!com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(BuildGhostBlockStateResolver.resolveEndCrystalStack(mc)))EntityGhostRenderer.renderEndCrystals(mc,b,fills);else BuildGhostFillRenderer.renderFill(b,fills,preview.readyConfirm());}}
  if(wire)BuildGhostWireframeRenderer.renderWireframes(b,lines,preview.readyConfirm());
 }
}
