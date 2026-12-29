package com.rtsforeman.legacy.building.topdown.client.plugin;

import com.rtsforeman.legacy.building.topdown.BuildingModule;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 用于识别内置 RTS 插件物品的客户端显示辅助类。
 *
 * <p>此类并非权限判定入口，仅用于让背包界面高亮显示疑似插件物品并发送安装请求。
 * 请求是否合法仍完全由服务端插件服务唯一裁决。
 */
public final class RtsClientPluginCatalog {
    private static final Set<ResourceLocation> PLUGIN_ITEMS = new HashSet<ResourceLocation>(Arrays.asList(
            id("rts_control_core"),
            id("remote_control_plugin"),
            id("storage_integration_plugin"),
            id("craft_terminal_plugin"),
            id("chain_break_plugin"),
            id("area_destroy_plugin"),
            id("blueprint_plugin"),
            id("range_culling_plugin"),
            id("field_deployment_plugin"),
            id("range_extension_i"),
            id("range_extension_ii"),
            id("range_extension_iii"),
            id("range_extension_max"),
            id("harvest_tier_stone"),
            id("harvest_tier_iron"),
            id("harvest_tier_diamond"),
            id("harvest_tier_unlimited")));

    private RtsClientPluginCatalog() {
    }

    public static boolean isPluginItem(ItemStack stack) {
        if (stack == null || com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(stack)) {
            return false;
        }
        ResourceLocation itemId = com.rtsforeman.legacy.building.topdown.platform.registry.RtsRegistries.ITEMS
                .getKey(stack.getItem());
        return itemId != null && PLUGIN_ITEMS.contains(itemId);
    }

    private static ResourceLocation id(String path) {
        return new ResourceLocation(BuildingModule.MODID, path);
    }
}
