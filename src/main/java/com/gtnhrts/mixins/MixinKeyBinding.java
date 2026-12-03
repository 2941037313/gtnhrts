package com.gtnhrts.mixins;

import com.gtnhrts.baritone.control.BaritoneHookBridge;
import net.minecraft.client.settings.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(KeyBinding.class)
public class MixinKeyBinding {
    /**
     * Allows GTNH flight/mobility mods that poll {@code KeyBinding.getIsKeyPressed()} directly
     * (Adventure Backpack CopterPack, GraviSuite AdvJetpack / AdvNanoChestPlate / GraviChestPlate)
     * to respond cleanly to Baritone movement inputs without touching real OS keyboard state.
     */
    @Inject(method = "getIsKeyPressed", at = @At("HEAD"), cancellable = true, require = 0)
    private void gtnhrts$overrideKeyPressed(CallbackInfoReturnable<Boolean> cir) {
        if (BaritoneHookBridge.isActive()) {
            Boolean forced = BaritoneHookBridge.getForcedKeyBinding(this);
            if (forced != null) {
                cir.setReturnValue(forced);
            }
        }
    }
}
