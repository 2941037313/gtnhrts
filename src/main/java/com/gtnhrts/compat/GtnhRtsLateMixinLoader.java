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
        return selectMixins(loadedMods, FMLLaunchHandler.side());
    }

    static List<String> selectMixins(Set<String> loadedMods, Side side) {
        List<String> mixins = new ArrayList<>();
        if (loadedMods == null || loadedMods.isEmpty()) return mixins;
        if (loadedMods.contains("muonium")) {
            mixins.add("muonium.MixinMuoniumIslandAmbientStatus");
        }
        // 启动环境尚未确定时，不加载依赖客户端类的库存与配方钩子。
        if (side != Side.CLIENT) return mixins;
        if (loadedMods.contains("serverutilities")) {
            mixins.add("claims.MixinClaimRequest");
            mixins.add("claims.MixinClaimUpdate");
            mixins.add("claims.MixinClaimMarker");
            mixins.add("claims.MixinClaimChange");
        }
        if (loadedMods.contains("gregtech")) {
            mixins.add("gt.MixinControllerStatus");
        }
        if (loadedMods.contains("Waila") || loadedMods.contains("waila")) {
            mixins.add("waila.MixinDataAccessorCommon");
        }
        if (loadedMods.contains("appliedenergistics2")) {
            mixins.add("ae2.MixinPacketMEInventoryUpdate");
            mixins.add("ae2.MixinPacketMonitorableTypeFilter");
        }
        if (loadedMods.contains("NotEnoughItems")) {
            mixins.add("nei.MixinFavoriteRecipes");
            mixins.add("nei.MixinRecipeWidget");
        }
        if (loadedMods.contains("IC2")) {
            mixins.add("ic2.MixinKeyboardClient");
        }
        return mixins;
    }
}
