package com.gtnhrts.mixin.late.nei;

import codechicken.nei.Widget;
import codechicken.nei.recipe.GuiRecipeButton;
import codechicken.nei.recipe.RecipeHandlerRef;
import com.gtnhrts.compat.nei.RtsRecipeButton;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** NEI only dispatches left clicks to buttons. Intercept before its usage shortcut. */
@Pseudo
@Mixin(targets = "codechicken.nei.recipe.widget.RecipeWidget", remap = false)
public abstract class MixinRecipeWidget {
    @Shadow public abstract List<GuiRecipeButton> getRecipeButtons();
    @Shadow public abstract RecipeHandlerRef getRecipeHandlerRef();

    @Inject(method = "handleClick(III)Z", at = @At("HEAD"), cancellable = true)
    private void gtnhrts$handleRtsRightClick(int x, int y, int button, CallbackInfoReturnable<Boolean> result) {
        if (button != 1) return;
        Widget card = (Widget) (Object) this;
        for (GuiRecipeButton candidate : getRecipeButtons()) {
            if (candidate instanceof RtsRecipeButton control && control.rightClick(x - card.x, y - card.y, getRecipeHandlerRef())) {
                result.setReturnValue(true);
                return;
            }
        }
    }
}
