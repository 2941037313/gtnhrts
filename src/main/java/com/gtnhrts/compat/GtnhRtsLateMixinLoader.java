package com.gtnhrts.compat;

import com.gtnewhorizon.gtnhmixins.ILateMixinLoader;
import com.gtnewhorizon.gtnhmixins.LateMixin;
import cpw.mods.fml.relauncher.FMLLaunchHandler;
import cpw.mods.fml.relauncher.Side;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 按已加载的模组选择后期注入项。加载器本身必须放在 Mixin 配置指定的包之外，
 * 否则 Mixin 会阻止 Forge 直接加载这个类。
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
        if (loadedMods == null) return mixins;
        if (loadedMods.contains("muonium")) {
            mixins.add("muonium.MixinMuoniumIslandAmbientStatus");
        }
        // 无头环境没有游戏端信息，不能加载只适用于客户端的交互钩子。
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
