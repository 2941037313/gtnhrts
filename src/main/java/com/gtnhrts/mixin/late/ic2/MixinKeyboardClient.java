package com.gtnhrts.mixin.late.ic2;

import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.control.NavigationInputBridge;
import ic2.core.util.Keyboard;
import ic2.core.util.KeyboardClient;
import java.util.EnumSet;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** RTS 俯视界面会让 IC2 跳过键盘采样，单独把寻路器的飞行输入交给 IC2 的同步流程。 */
@Mixin(value = KeyboardClient.class, remap = false)
public abstract class MixinKeyboardClient extends Keyboard {
    @ModifyArg(method = "sendKeyUpdate", at = @At(value = "INVOKE",
            target = "Lic2/core/util/Keyboard$Key;toInt(Ljava/lang/Iterable;)I"), index = 0)
    private Iterable<Key> gtnhrts$flightKeys(Iterable<Key> sampled) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.currentScreen == null || mc.currentScreen.allowUserInput || !NavigationInputBridge.isActive()
                || !NavigationEngine.get().controlsFlightInput()) return sampled;
        boolean jump = Boolean.TRUE.equals(NavigationInputBridge.getForcedKeyBinding(mc.gameSettings.keyBindJump));
        boolean forward = Boolean.TRUE.equals(NavigationInputBridge.getForcedKeyBinding(mc.gameSettings.keyBindForward));
        if (!jump && !forward) return sampled;
        EnumSet<Key> keys = EnumSet.noneOf(Key.class);
        for (Key key : sampled) keys.add(key);
        if (jump) keys.add(Key.jump);
        if (forward) keys.add(Key.forward);
        if (forward && NavigationInputBridge.isBoostForced()) keys.add(Key.boost);
        return keys;
    }
}
