package com.rtsforeman.legacy.building.topdown.mixin;

import com.rtsforeman.legacy.building.topdown.client.screen.culling.RtsCullingClientState;
import net.minecraft.block.Block;
import net.minecraft.client.renderer.RenderBlocks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 客户端范围剔除（兼容原版与 GTNH 2.9.0 Angelica / Celeritas 区块网格线程）：
 * <ol>
 *   <li>零分配快速检查 {@link RtsCullingClientState#hasAnyActiveCulling()}；无裁剪盒时零开销。</li>
 *   <li>若目标坐标位于激活裁剪盒内，直接取消渲染（返回 {@code false}），使方块在 3D 世界中真实消失。</li>
 *   <li>若紧邻裁剪盒边界，临时开启 {@code renderAllFaces} 并在返回时按调用深度精确还原，
 *       避免暴露切面因邻块不透明判定而出现透视空洞/X-Ray 黑洞。</li>
 * </ol>
 */
@Mixin(RenderBlocks.class)
public abstract class BlockRenderDispatcherMixin {
    @Shadow
    public boolean renderAllFaces;

    @Unique
    private boolean rtsbuilding$savedRenderAllFaces;

    @Unique
    private int rtsbuilding$callDepth;

    @Unique
    private long rtsbuilding$overrideMask;

    @Inject(method = "renderBlockByRenderType", at = @At("HEAD"), cancellable = true)
    private void rtsbuilding$skipCulledBlock(Block block, int x, int y, int z,
            CallbackInfoReturnable<Boolean> cir) {
        if (!RtsCullingClientState.hasAnyActiveCulling()) {
            if (this.rtsbuilding$callDepth > 0) {
                this.rtsbuilding$callDepth++;
            }
            return;
        }
        if (RtsCullingClientState.shouldCull(x, y, z)) {
            cir.setReturnValue(false);
            return;
        }
        int depth = this.rtsbuilding$callDepth++;
        if (depth < 64 && RtsCullingClientState.hasCulledNeighbor(x, y, z)) {
            if (this.rtsbuilding$overrideMask == 0L) {
                this.rtsbuilding$savedRenderAllFaces = this.renderAllFaces;
            }
            this.rtsbuilding$overrideMask |= (1L << depth);
            this.renderAllFaces = true;
        }
    }

    @Inject(method = "renderBlockByRenderType", at = @At("RETURN"))
    private void rtsbuilding$restoreRenderAllFaces(Block block, int x, int y, int z,
            CallbackInfoReturnable<Boolean> cir) {
        if (this.rtsbuilding$callDepth > 0) {
            int depth = --this.rtsbuilding$callDepth;
            if (depth < 64 && (this.rtsbuilding$overrideMask & (1L << depth)) != 0L) {
                this.rtsbuilding$overrideMask &= ~(1L << depth);
                if (this.rtsbuilding$overrideMask == 0L) {
                    this.renderAllFaces = this.rtsbuilding$savedRenderAllFaces;
                }
            }
        }
    }
}
