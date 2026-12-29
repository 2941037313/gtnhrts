package com.gtnhrts.forge.input;

import com.gtnhrts.rts.automation.input.AdditiveInputSinks;
import com.gtnhrts.rts.automation.input.SyntheticKeySender;
import com.gtnhrts.rts.automation.input.SyntheticLookSender;
import com.gtnhrts.rts.automation.input.SyntheticMouseSender;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.settings.KeyBinding;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * Real Forge/LWJGL binding for the P044 input sinks.
 *
 * <ul>
 *   <li>Keys: {@code KeyBinding.setKeyBindState(code, down || Keyboard.isKeyDown(code))}. The
 *       additive rule means a synthetic release never clears a physically held movement key; vanilla
 *       clears the state when the physical key is released.</li>
 *   <li>Mouse: left/right buttons map onto the vanilla attack/use bindings (-100/-99) with the same
 *       additive rule over {@code Mouse.isButtonDown}; no {@code windowClick} or GUI click is ever
 *       sent from here.</li>
 *   <li>Look: bounded P044 deltas are added to the local player's yaw/pitch with yaw wrap and pitch
 *       clamp; the system mouse is never moved.</li>
 * </ul>
 */
public final class ForgeInputSinks {

    private ForgeInputSinks() {
    }

    /** Client thread predicate for the P044 guard. */
    public static boolean mainThreadCheck() {
        Minecraft minecraft = Minecraft.getMinecraft();
        return minecraft != null && minecraft.func_152345_ab();
    }

    public static SyntheticKeySender.KeySink liveKeySink() {
        return AdditiveInputSinks.keySink(KeyBinding::setKeyBindState, ForgeInputSinks::physicalKeyDown);
    }

    public static SyntheticMouseSender.MouseSink liveMouseSink() {
        return AdditiveInputSinks.mouseSink(KeyBinding::setKeyBindState, ForgeInputSinks::physicalButtonDown);
    }

    public static SyntheticLookSender.LookSink liveLookSink() {
        return AdditiveInputSinks.lookSink(new AdditiveInputSinks.LookTarget() {
            @Override
            public double yaw() {
                EntityPlayerSP player = localPlayer();
                return player == null ? 0.0d : player.rotationYaw;
            }

            @Override
            public double pitch() {
                EntityPlayerSP player = localPlayer();
                return player == null ? 0.0d : player.rotationPitch;
            }

            @Override
            public void set(double yaw, double pitch) {
                EntityPlayerSP player = localPlayer();
                if (player == null) {
                    return;
                }
                player.rotationYaw = (float) yaw;
                player.rotationPitch = (float) pitch;
            }
        });
    }

    static boolean physicalKeyDown(int keyCode) {
        return keyCode > 0 && Keyboard.isCreated() && Keyboard.isKeyDown(keyCode);
    }

    static boolean physicalButtonDown(int button) {
        return (button == 0 || button == 1) && Mouse.isCreated() && Mouse.isButtonDown(button);
    }

    private static EntityPlayerSP localPlayer() {
        Minecraft minecraft = Minecraft.getMinecraft();
        return minecraft == null ? null : minecraft.thePlayer;
    }
}
