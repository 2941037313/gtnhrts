package com.gtnhrts.mixins;

import com.gtnhrts.baritone.control.BaritoneHookBridge;
import com.gtnhrts.client.AutoInputGuard;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.client.settings.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GameSettings.class)
public class MixinGameSettings {
    /**
     * Allows IC2 {@code KeyboardClient.sendKeyUpdate()} (which polls {@code GameSettings.isKeyDown} directly)
     * to observe Baritone's Jump/Forward/Sneak/Sprint states for IC2 Jetpacks, QuantumSuit, and NanoSuit
     * without leaking synthetic Sneak into interactive GUIs (NEI / Inventory).
     */
    @Inject(method = "isKeyDown", at = @At("HEAD"), cancellable = true, require = 0)
    private static void gtnhrts$overrideIsKeyDown(KeyBinding keyBinding, CallbackInfoReturnable<Boolean> cir) {
        if (BaritoneHookBridge.isActive() && keyBinding != null) {
            Boolean forced = BaritoneHookBridge.getForcedKeyBinding(keyBinding);
            if (forced != null && AutoInputGuard.shouldAllowBaritoneKeyOverride(keyBinding)) {
                cir.setReturnValue(forced);
            }
        }
    }
}
