package com.gtnhrts.forge;

import com.gtnhrts.rts.core.text.TextLocale;
import com.gtnhrts.forge.ui.UiModule;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import java.io.File;
import java.nio.file.Path;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraftforge.common.MinecraftForge;

/** Static, stateless entry points used only by the single Forge mod entry. */
public final class R2Boot {

    private static final String MOD_ID = "gtnhrts";

    private R2Boot() {
    }

    /** Starts the client runtime; a dedicated server gets null and no directories, logs or events. */
    public static R2Runtime start(FMLPreInitializationEvent event) {
        Objects.requireNonNull(event, "event");
        if (event.getSide() == null || event.getSide().isServer()) {
            return null;
        }
        File configDirectory = event.getModConfigurationDirectory();
        if (configDirectory == null) {
            throw new IllegalStateException("Forge did not provide a configuration directory");
        }
        Path configPath = configDirectory.toPath().toAbsolutePath().normalize();
        Path gameDir = configPath.getParent();
        if (gameDir == null) {
            throw new IllegalStateException("Forge configuration directory has no game directory");
        }
        R2Runtime runtime = new R2Runtime(gameDir, resolveVersion(), event.getAsmData());
        FMLCommonHandler.instance().bus().register(new ForgeTickBridge(runtime));
        MinecraftForge.EVENT_BUS.register(new ForgeWorldBridge(runtime));
        return runtime;
    }

    public static void init(FMLInitializationEvent event, R2Runtime runtime) {
        if (runtime == null) {
            return;
        }
        String language = "en_US";
        try {
            Minecraft minecraft = Minecraft.getMinecraft();
            if (minecraft != null && minecraft.getLanguageManager() != null
                    && minecraft.getLanguageManager().getCurrentLanguage() != null) {
                language = minecraft.getLanguageManager().getCurrentLanguage().getLanguageCode();
            }
        } catch (RuntimeException ignored) {
            // Keep the safe English fallback.
        }
        runtime.reloadText(TextLocale.fromGameLocale(language));
        java.util.Set<Integer> rtsKeyCodes = java.util.Set.of();
        var ui = runtime.modules().services().find(UiModule.class);
        if (ui.isPresent()) {
            UiModule module = ui.get();
            try {
                module.initialize(runtime.modules());
            } catch (RuntimeException | LinkageError failure) {
                runtime.modules().reportRuntimeFailure(module.descriptor().id(), "RTS-MOD-004", failure);
            }
            try {
                rtsKeyCodes = module.rtsKeyCodes();
            } catch (RuntimeException unavailable) {
                rtsKeyCodes = java.util.Set.of();
            }
        }
        runtime.installInputHost(rtsKeyCodes);
    }

    public static void postInit(FMLPostInitializationEvent event, R2Runtime runtime) {
        if (runtime == null) {
            return;
        }
        runtime.markReady();
    }

    private static String resolveVersion() {
        try {
            ModContainer container = Loader.instance().getIndexedModList().get(MOD_ID);
            return container == null || container.getVersion() == null ? "unknown" : container.getVersion();
        } catch (RuntimeException | LinkageError unavailable) {
            return "unknown";
        }
    }
}
