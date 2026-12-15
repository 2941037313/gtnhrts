package com.gtnhrts.compat.muonium;

import com.gtnewhorizon.gtnhmixins.ILateMixinLoader;
import com.gtnewhorizon.gtnhmixins.LateMixin;
import cpw.mods.fml.relauncher.FMLLaunchHandler;
import cpw.mods.fml.relauncher.Side;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 用于与 MuoniumPlayer v2.7.1-gtnh.3 灵动岛无缝集成的可选 GTNH Late Mixin 加载器。
 *
 * <p>特意放置在 {@code com.gtnhrts.mixins.*} 包之外，以便 SpongePowered Mixin 在 FML 后期 Mixin 发现阶段允许直接类加载。
 * 仅当客户端 mods 目录中存在 MuoniumPlayer（{@code modid = "muonium"}）时才会加载 {@code MixinMuoniumIslandAmbientStatus}。</p>
 */
@LateMixin
public final class GtnhRtsLateMixinLoader implements ILateMixinLoader {

    @Override
    public String getMixinConfig() {
        return "mixins.gtnhrts_late.json";
    }

    @Override
    public List<String> getMixins(Set<String> loadedMods) {
        List<String> mixins = new ArrayList<>();
        if (loadedMods == null || loadedMods.isEmpty()) return mixins;
        if (loadedMods.contains("muonium")) {
            mixins.add("muonium.MixinMuoniumIslandAmbientStatus");
        }
        // 启动环境尚未确定时，不加载依赖客户端类的库存与配方钩子。
        if (FMLLaunchHandler.side() != Side.CLIENT) return mixins;
        if (loadedMods.contains("appliedenergistics2")) {
            mixins.add("ae2.MixinPacketMEInventoryUpdate");
        }
        if (loadedMods.contains("NotEnoughItems")) {
            mixins.add("nei.MixinFavoriteRecipes");
        }
        if (loadedMods.contains("IC2")) {
            mixins.add("ic2.MixinKeyboardClient");
        }
        return mixins;
    }
}
