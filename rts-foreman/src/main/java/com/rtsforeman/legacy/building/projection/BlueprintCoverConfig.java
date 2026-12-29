package com.rtsforeman.legacy.building.projection;

import com.rtsforeman.legacy.production.execution.actions.IExecutionStep;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.BlockPos3;
import gregtech.api.covers.CoverRegistry;
import gregtech.api.interfaces.tileentity.ICoverable;
import gregtech.common.covers.Cover;
import gregtech.common.covers.CoverArm;
import gregtech.common.covers.CoverControlsWork;
import gregtech.common.covers.CoverFluidfilter;
import gregtech.common.covers.CoverIOBase;
import gregtech.common.covers.CoverItemFilter;
import gregtech.common.covers.CoverShutter;
import gregtech.common.covers.conditions.RedstoneCondition;
import gregtech.common.covers.modes.BlockMode;
import gregtech.common.covers.modes.FilterDirectionMode;
import gregtech.common.covers.modes.FilterType;
import gregtech.common.covers.modes.MachineProcessingCondition;
import gregtech.common.covers.modes.ShutterMode;
import gregtech.common.covers.modes.TransferMode;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.common.util.Constants.NBT;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;

/** 蓝图只保存 GT 界面上的选项。绝不把整个覆盖板的 NBT、库存或玩家数据复制到另一台机器。 */
public final class BlueprintCoverConfig {
    private BlueprintCoverConfig() {}

    enum Kind { PLAIN, ITEM_FILTER, FLUID_FILTER, TRANSFER, ARM, SHUTTER, CONTROLLER }

    public static boolean needsGui(TileEntity te, ForgeDirection side) {
        Cover cover = ((ICoverable) te).getCoverAtSide(side);
        return cover.isValid() && kind(cover) != Kind.PLAIN;
    }

    private static Kind kind(Cover cover) {
        if (cover instanceof CoverItemFilter) return Kind.ITEM_FILTER;
        if (cover instanceof CoverFluidfilter) return Kind.FLUID_FILTER;
        if (cover instanceof CoverIOBase) return Kind.TRANSFER;
        if (cover instanceof CoverArm) return Kind.ARM;
        if (cover.getClass() == CoverShutter.class) return Kind.SHUTTER;
        if (cover.getClass() == CoverControlsWork.class) return Kind.CONTROLLER;
        if (cover.hasCoverGUI()) {
            throw new IllegalArgumentException("暂不支持复制此覆盖板的配置 " + cover.asItemStack().getDisplayName());
        }
        return Kind.PLAIN;
    }

    static boolean hasTimer(Cover cover) {
        return cover.getMinimumTickRate() > 0 && cover.allowsTickRateAddition();
    }

    public static NBTTagCompound capture(TileEntity te, ForgeDirection side) {
        Cover cover = ((ICoverable) te).getCoverAtSide(side);
        if (!cover.isValid()) throw new IllegalArgumentException("没有覆盖板 " + side);
        // 客户端通常只同步了板的型号。配置必须等 read 打开正确的服务端界面后再填。
        if (te.getWorldObj() != null && te.getWorldObj().isRemote && kind(cover) != Kind.PLAIN) return new NBTTagCompound();
        ItemStack sample = cover instanceof CoverItemFilter ? ((CoverItemFilter) cover).getFilter().getStackInSlot(0) : null;
        return snapshot(cover, sample);
    }

    static NBTTagCompound snapshot(Cover cover, ItemStack sample) {
        NBTTagCompound out = new NBTTagCompound();
        if (kind(cover) == Kind.PLAIN) return out;
        if (hasTimer(cover)) out.setInteger("tick", cover.getTickRateAddition());
        if (cover instanceof CoverItemFilter) {
            CoverItemFilter filter = (CoverItemFilter) cover;
            // GT 的 isWhitelist() 布尔值与名称含义相反，直接沿用 GUI 的枚举。
            out.setString("filter", filter.getFilterType().name());
            if (sample != null && sample.hasTagCompound() && !sample.getTagCompound().hasNoTags()) {
                throw new IllegalArgumentException("过滤样品含额外 NBT，无法完整复制 " + sample.getDisplayName());
            }
            out.setString("item", sample == null ? "" : ItemKeyAdapter.getCachedRegistryId(sample.getItem()));
            out.setInteger("meta", sample == null ? 0 : sample.getItemDamage());
        } else if (cover instanceof CoverFluidfilter) {
            CoverFluidfilter filter = (CoverFluidfilter) cover;
            out.setString("filter", filter.getFilterType().name());
            out.setString("direction", filter.getFilterDirection().name());
            out.setString("block", filter.getBlockMode().name());
            Fluid fluid = FluidRegistry.getFluid(filter.getFluidId());
            if (fluid == null && filter.getFluidId() != -1) throw new IllegalArgumentException("无法识别过滤流体");
            out.setString("fluid", fluid == null ? "" : fluid.getName());
        } else if (cover instanceof CoverIOBase) {
            CoverIOBase io = (CoverIOBase) cover;
            out.setString("direction", io.getIOMode().name());
            out.setString("condition", io.getMachineProcessingCondition().name());
            out.setString("block", io.getBlockMode().name());
        } else if (cover instanceof CoverArm) {
            CoverArm arm = (CoverArm) cover;
            out.setBoolean("export", arm.isExport());
            // 与 GT 界面一致，-1 表示任意槽，实际槽从 0 开始。
            out.setInteger("internal", arm.getInternalSlotId() - 1);
            out.setInteger("external", arm.getExternalSlotId() - 1);
        } else if (cover instanceof CoverShutter) {
            out.setString("mode", ((CoverShutter) cover).getShutterMode().name());
        } else if (cover instanceof CoverControlsWork) {
            CoverControlsWork controller = (CoverControlsWork) cover;
            out.setString("condition", controller.getRedstoneCondition().name());
            out.setBoolean("safe", controller.isSafeMode());
        }
        return out;
    }

    /** 按注册表中真实的覆盖板类型校验，禁止蓝图指定任意 GUI 控件、脚本或物品 NBT。 */
    public static void validate(ItemStack stack, NBTTagCompound config) {
        if (config == null || stack == null || !CoverRegistry.isCover(stack)) {
            throw new IllegalArgumentException("无效的覆盖板物品或配置");
        }
        Cover type = CoverRegistry.buildCover(stack, ForgeDirection.UP, null);
        if (!type.isValid()) throw new IllegalArgumentException("未注册的覆盖板");
        validateSettings(kind(type), hasTimer(type), config);
    }

    static void validateSettings(Kind type, boolean timer, NBTTagCompound config) {
        int fields = 0;
        if (type != Kind.PLAIN) {
            if (type == Kind.ITEM_FILTER) {
                choice(config, "filter", FilterType.class);
                sample(config);
                fields = 3;
            } else if (type == Kind.FLUID_FILTER) {
                choice(config, "filter", FilterType.class);
                choice(config, "direction", FilterDirectionMode.class);
                choice(config, "block", BlockMode.class);
                String fluid = requiredString(config, "fluid");
                if (!fluid.isEmpty() && FluidRegistry.getFluid(fluid) == null) {
                    throw new IllegalArgumentException("未注册的过滤流体 " + fluid);
                }
                fields = 4;
            } else if (type == Kind.TRANSFER) {
                choice(config, "direction", TransferMode.class);
                choice(config, "condition", MachineProcessingCondition.class);
                choice(config, "block", BlockMode.class);
                fields = 3;
            } else if (type == Kind.ARM) {
                if (!config.hasKey("export", NBT.TAG_BYTE) || (config.getByte("export") & ~1) != 0) {
                    throw new IllegalArgumentException("机械臂传输方向无效");
                }
                bounded(config, "internal", -1, CoverArm.SLOT_ID_MASK - 1);
                bounded(config, "external", -1, CoverArm.SLOT_ID_MASK - 1);
                fields = 3;
            } else if (type == Kind.SHUTTER) {
                choice(config, "mode", ShutterMode.class);
                fields = 1;
            } else if (type == Kind.CONTROLLER) {
                choice(config, "condition", RedstoneCondition.class);
                if (!config.hasKey("safe", NBT.TAG_BYTE) || (config.getByte("safe") & ~1) != 0) {
                    throw new IllegalArgumentException("机器控制器安全模式无效");
                }
                fields = 2;
            }
            if (timer) {
                bounded(config, "tick", 0, Cover.MAX_TICK_RATE_ADDITION);
                fields++;
            }
        }
        if (config.func_150296_c().size() != fields) throw new IllegalArgumentException("覆盖板存在无法识别的设置");
    }

    static <E extends Enum<E>> E choice(NBTTagCompound config, String key, Class<E> type) {
        String value = requiredString(config, key);
        for (E option : type.getEnumConstants()) if (option.name().equals(value)) return option;
        throw new IllegalArgumentException("覆盖板选项无效 " + key);
    }

    private static String requiredString(NBTTagCompound config, String key) {
        if (!config.hasKey(key, NBT.TAG_STRING)) throw new IllegalArgumentException("缺少覆盖板选项 " + key);
        return config.getString(key);
    }

    private static int bounded(NBTTagCompound tag, String key, int min, int max) {
        int value = tag.getInteger(key);
        if (!tag.hasKey(key, NBT.TAG_INT) || value < min || value > max) {
            throw new IllegalArgumentException("覆盖板数值无效 " + key);
        }
        return value;
    }

    static ItemStack sample(NBTTagCompound config) {
        String name = requiredString(config, "item");
        int meta = bounded(config, "meta", 0, ItemKey.WILDCARD_META);
        if (name.isEmpty() && meta == 0) return null;
        Item item = (Item) Item.itemRegistry.getObject(name);
        if (item == null || !name.equals(ItemKeyAdapter.getCachedRegistryId(item))) {
            throw new IllegalArgumentException("未注册的过滤物品 " + name);
        }
        return new ItemStack(item, 1, meta);
    }

    public static IExecutionStep read(BlockPos3 pos, BlueprintCover cover) {
        return new BlueprintCoverAction(pos, cover, true);
    }

    public static IExecutionStep apply(BlockPos3 pos, BlueprintCover cover) {
        validate(cover.stack, cover.config);
        return cover.config.hasNoTags() ? null : new BlueprintCoverAction(pos, cover, false);
    }
}
