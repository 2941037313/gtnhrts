package com.rtsforeman.legacy.mixin.late.nei;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 点爱心或取消收藏时就保存，沿用 NEI 自己的世界选择和文件格式。 */
@Pseudo
@Mixin(targets = "codechicken.nei.FavoriteRecipes", remap = false)
public abstract class MixinFavoriteRecipes {
    @Shadow public static void save() { throw new AssertionError(); }

    @Inject(method = "setFavorite", at = @At("RETURN"), require = 0)
    private static void gtnhrts$saveFavoriteChange(CallbackInfo ci) {
        save();
    }
}
