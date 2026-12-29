package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.StationType;
import cpw.mods.fml.common.Loader;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * S1 数据驱动的设备发现：不手写机器清单。
 *
 * <p>GT5U 的元机器注册表 {@code GregTechAPI.METATILEENTITIES} 就是全部机器的权威列表：
 * 每个 {@link gregtech.api.metatileentity.implementations.MTEBasicMachine} 自己知道它服务的配方表
 * （{@code getRecipeMap().unlocalizedName}，即规划里 {@code RecipeStep.machineId} / 站点的 machineId）
 * 和它的等级（{@code mTier}，1=LV…），{@code getStackForm(1)} 就是它在物品栏里的样子。
 * 所以「机器 → 物品 / 等级 / 配方表」可以直接从游戏数据读出来，不需要固定目录。</p>
 *
 * <p>只在客户端运行期、GT 已加载时才有数据；无头单测/未装 GT 时返回空表（不抛异常）。</p>
 */
final class GtDeviceDiscovery {
    private GtDeviceDiscovery() {}

    /** 给设备的稳定 ID 前缀（按 METATILEENTITIES 数组下标，跨存档稳定）。 */
    static final String ID_PREFIX = "gt-mte-";
    /** S3：多方块控制器的 ID 前缀（同样是 METATILEENTITIES 数组下标）。 */
    static final String MULTI_ID_PREFIX = "gt-multi-";

    /**
     * S3：从 {@code GregTechAPI.METATILEENTITIES} 发现多方块控制器：
     * {@code MTEMultiBlockBase}（或 {@code IConstructable}/{@code IConstructableProvider}）且
     * {@code getRecipeMap().unlocalizedName} 非空。不手写机器清单、不在发现阶段提取蓝图（反射 + dummy TE 代价大）。
     * machineId 就是 {@code map.unlocalizedName}（与 {@code GtMachineInspector.inspectMultiblock} 一致）。
     * tier 由能源仓决定 → {@code tierFlexible = true}，{@code tier = 0}。
     */
    static List<BuildDevice> discoverMultiblocks() {
        try {
            if (!Loader.isModLoaded("gregtech")) return Collections.emptyList();
        } catch (Throwable unavailable) {
            return Collections.emptyList();
        }
        try {
            gregtech.api.interfaces.metatileentity.IMetaTileEntity[] mtes =
                    gregtech.api.GregTechAPI.METATILEENTITIES;
            if (mtes == null || mtes.length == 0) return Collections.emptyList();
            List<BuildDevice> out = new ArrayList<>();
            for (int i = 0; i < mtes.length; i++) {
                Object raw = mtes[i];
                if (raw == null) continue;
                boolean multi = raw instanceof gregtech.api.metatileentity.implementations.MTEMultiBlockBase;
                boolean constructable;
                try {
                    constructable = raw instanceof com.gtnewhorizon.structurelib.alignment.constructable.IConstructable
                            || raw instanceof com.gtnewhorizon.structurelib.alignment.constructable.IConstructableProvider;
                } catch (LinkageError structureLibMissing) {
                    constructable = false;
                }
                if (!multi && !constructable) continue;
                // 非 MTEMultiBlockBase 的可构造条目必须是 RecipeMapWorkable 才能读 machineId；
                // 普通单方块已经由 discover() 登记，这里只收「多方块/可构造」控制器。
                if (!multi && !(raw instanceof gregtech.api.interfaces.tileentity.RecipeMapWorkable)) continue;
                String machineId;
                ItemStack stack;
                try {
                    gregtech.api.recipe.RecipeMap<?> map = multi
                            ? ((gregtech.api.metatileentity.implementations.MTEMultiBlockBase) raw).getRecipeMap()
                            : ((gregtech.api.interfaces.tileentity.RecipeMapWorkable) raw).getRecipeMap();
                    if (map == null || map.unlocalizedName == null || map.unlocalizedName.isEmpty()) continue;
                    machineId = map.unlocalizedName;
                    stack = ((gregtech.api.interfaces.metatileentity.IMetaTileEntity) raw).getStackForm(1);
                } catch (Throwable broken) {
                    continue; // 单个 MTEMultiBlockBase 的数据异常不影响其它设备的发现
                }
                if (stack == null) continue;
                ItemKey key;
                try {
                    key = ItemKeyAdapter.fromStack(stack);
                } catch (Throwable broken) {
                    continue;
                }
                if (key == null) continue;
                String display;
                try {
                    display = stack.getDisplayName();
                } catch (Throwable broken) {
                    display = RtsI18n.machineName(machineId);
                }
                if (display == null || display.trim().isEmpty()) display = RtsI18n.machineName(machineId);
                String hint = RtsI18n.zhEn(
                        "GT 多方块 · 结构由 StructureLib 读取 · 自动读取（" + machineId + "）",
                        "GT multiblock · structure read via StructureLib · auto-discovered (" + machineId + ")");
                try {
                    out.add(new BuildDevice(MULTI_ID_PREFIX + i, display, key, machineId,
                            StationType.GT_MULTIBLOCK.name(),
                            1, 1, 1, false,
                            BuildDevice.FacingPolicy.PLAYER, ForgeDirection.UNKNOWN,
                            true, hint, 1, 0, true, true));
                } catch (Throwable broken) {
                    // 无效物品/栈数据：跳过这一台
                }
            }
            GtnhRtsMod.LOG.info("[Build] Discovered {} GT multiblock build devices from METATILEENTITIES", out.size());
            return Collections.unmodifiableList(out);
        } catch (Throwable error) {
            GtnhRtsMod.LOG.warn("[Build] GT multiblock discovery failed: {}", error.toString());
            return Collections.emptyList();
        }
    }

    static List<BuildDevice> discover() {
        try {
            if (!Loader.isModLoaded("gregtech")) return Collections.emptyList();
        } catch (Throwable unavailable) {
            return Collections.emptyList();
        }
        try {
            gregtech.api.interfaces.metatileentity.IMetaTileEntity[] mtes =
                    gregtech.api.GregTechAPI.METATILEENTITIES;
            if (mtes == null || mtes.length == 0) return Collections.emptyList();
            List<BuildDevice> out = new ArrayList<>();
            for (int i = 0; i < mtes.length; i++) {
                Object raw = mtes[i];
                // 任何实现 RecipeMapWorkable 的元机器都自己知道配方表（machineId）——不限于 MTEBasicMachine。
                if (!(raw instanceof gregtech.api.interfaces.tileentity.RecipeMapWorkable)) continue;
                // 多方块（S3）不是单方块设备：它们走 StructureLib / 结构模板，不在这里登记。
                if (raw instanceof gregtech.api.metatileentity.implementations.MTEMultiBlockBase) continue;
                String machineId;
                int tier;
                ItemStack stack;
                try {
                    gregtech.api.recipe.RecipeMap<?> map =
                            ((gregtech.api.interfaces.tileentity.RecipeMapWorkable) raw).getRecipeMap();
                    if (map == null || map.unlocalizedName == null || map.unlocalizedName.isEmpty()) continue;
                    machineId = map.unlocalizedName;
                    tier = tierOf(raw);
                    stack = ((gregtech.api.interfaces.metatileentity.IMetaTileEntity) raw).getStackForm(1);
                } catch (Throwable broken) {
                    continue; // 单个元机器数据异常不影响其它设备的发现
                }
                if (stack == null) continue;
                ItemKey key;
                try {
                    key = ItemKeyAdapter.fromStack(stack);
                } catch (Throwable broken) {
                    continue;
                }
                if (key == null) continue;
                String display;
                try {
                    display = stack.getDisplayName();
                } catch (Throwable broken) {
                    display = RtsI18n.machineName(machineId);
                }
                if (display == null || display.trim().isEmpty()) display = RtsI18n.machineName(machineId);
                String hint = RtsI18n.zhEn(
                        "GT 单方块 · T" + tier + " · 自动读取（" + machineId + "）",
                        "GT singleblock · T" + tier + " · auto-discovered (" + machineId + ")");
                try {
                    out.add(new BuildDevice(ID_PREFIX + i, display, key, machineId,
                            StationType.GT_SINGLEBLOCK.name(),
                            1, 1, 1, true,
                            BuildDevice.FacingPolicy.PLAYER, ForgeDirection.UNKNOWN,
                            true, hint, 1, tier));
                } catch (Throwable broken) {
                    // 无效物品/栈数据：跳过这一台
                }
            }
            GtnhRtsMod.LOG.info("[Build] Discovered {} GT singleblock build devices from METATILEENTITIES", out.size());
            return Collections.unmodifiableList(out);
        } catch (Throwable error) {
            GtnhRtsMod.LOG.warn("[Build] GT device discovery failed: {}", error.toString());
            return Collections.emptyList();
        }
    }

    /** 机器等级：单方块机器读 mTier（与 GtMachineInspector 一致），其它元机器读 getInputTier。 */
    private static int tierOf(Object raw) {
        if (raw instanceof gregtech.api.metatileentity.implementations.MTEBasicMachine) {
            return Math.max(1, ((gregtech.api.metatileentity.implementations.MTEBasicMachine) raw).mTier);
        }
        if (raw instanceof gregtech.api.metatileentity.MetaTileEntity) {
            long t = ((gregtech.api.metatileentity.MetaTileEntity) raw).getInputTier();
            return (int) Math.max(1, Math.min(Integer.MAX_VALUE, t));
        }
        return 1;
    }
}
