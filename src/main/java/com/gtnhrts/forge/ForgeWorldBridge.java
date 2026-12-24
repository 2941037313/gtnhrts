package com.gtnhrts.forge;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraftforge.event.world.WorldEvent;

/**
 * Maps client world loads/unloads to canonical P009 scopes. Only hashed/canonical keys are passed
 * to the runtime; raw server addresses and player names never enter logs or diagnostics.
 */
public final class ForgeWorldBridge {

    private final R2Runtime runtime;

    public ForgeWorldBridge(R2Runtime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    @SubscribeEvent
    public void onWorldLoad(WorldEvent.Load event) {
        if (event == null || event.world == null || !event.world.isRemote) {
            return;
        }
        try {
            WorldScope scope = resolveScope();
            if (scope == null) {
                runtime.activateScope("global");
                runtime.reportScopeFailure("worldScope");
                return;
            }
            runtime.activateScope(scope.base(), scope.key());
        } catch (RuntimeException failure) {
            runtime.activateScope("global");
            runtime.reportScopeFailure("worldScope");
        }
    }

    @SubscribeEvent
    public void onWorldUnload(WorldEvent.Unload event) {
        if (event == null || event.world == null || !event.world.isRemote) {
            return;
        }
        runtime.onWorldUnload();
    }

    private static WorldScope resolveScope() {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft == null) {
            return null;
        }
        ScopeId base;
        if (minecraft.isSingleplayer()) {
            IntegratedServer server = minecraft.getIntegratedServer();
            if (server == null) {
                return null;
            }
            String folder = server.getFolderName();
            if (folder == null || folder.trim().isEmpty()) {
                return null;
            }
            base = ScopeId.solo(folder);
        } else {
            ServerData data = minecraft.func_147104_D();
            if (data == null || data.serverIP == null || data.serverIP.trim().isEmpty()
                    || data.field_82821_f < 1 || data.field_82821_f > 65535) {
                return null;
            }
            base = ScopeId.multiplayer(data.serverIP, data.field_82821_f);
        }
        return new WorldScope(base, ScopeKey.of(base).value());
    }

    private record WorldScope(ScopeId base, String key) {
    }
}
