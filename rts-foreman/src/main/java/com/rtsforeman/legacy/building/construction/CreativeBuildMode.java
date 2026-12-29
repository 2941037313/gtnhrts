package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.RtsConfig;
import com.rtsforeman.legacy.building.projection.GhostProjection;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.client.C10PacketCreativeInventoryAction;

/**
 * S6 创造模式免材料建造（creative-only free build）。
 *
 * <p>设计约束：<b>只在玩家确实是创造模式时生效</b>——同时要求
 * {@code mc.thePlayer.capabilities.isCreativeMode} 与 {@code mc.playerController.isInCreativeMode()}
 * （前者是同步的能力标志，后者是 PlayerController 的当前 GameType），并且配置
 * {@link RtsConfig#creativeFreeBuild} 为 true（默认 true）。任何一项不满足 → 返回 false，走原有
 * 生存取料/自动合成/工具流程，不改任何既有语义。</p>
 *
 * <p>机制：创造模式玩家放方块本来就不消耗物品，只是背包里必须先有那个物品。原版 1.7.10 的服务端
 * （{@code NetHandlerPlayServer.processPlayerBlockPlacement}）用<b>服务端自己的</b>
 * {@code inventory.getCurrentItem()} 放置，所以只在客户端临时改槽位不够。这里对“创造模式快捷栏槽位”
 * 发送 {@link C10PacketCreativeInventoryAction}（容器槽位 36..44 = 快捷栏 0..8，与
 * {@code Minecraft.func_147112_ai} / {@code GuiContainerCreative} 同编号）把原型物品同步到服务端，再用
 * 普通 {@code PlayerControllerMP.onPlayerRightClick} 右键放置；放完在同一个 tick 的 finally 里把
 * 客户端槽位和服务端槽位一起还原为原物品。服务端只接受创造模式下的该包（
 * {@code processCreativeInventoryAction} 先检查 {@code theItemInWorldManager.isCreative()}），
 * 非创造时这个临时槽位不会生效，不会凭空获得物品。</p>
 *
 * <p>安全：只借用当前选中的快捷栏槽位且不改 currentItem；还原时只在槽位仍是我们借出的那个
 * {@link ItemStack} 对象时才写回（否则不覆盖）。临时原型 {@code stackSize=1}，创造模式下放置不扣减；
 * 不写任何持久化数据，不修改世界方块/不掉落物品。</p>
 */
public final class CreativeBuildMode {
    /** ContainerPlayer 中快捷栏槽位 0..8 的容器索引（C10PacketCreativeInventoryAction 的 slot 口径）。 */
    public static final int CREATIVE_HOTBAR_CONTAINER_BASE = 36;
    public static final int HOTBAR_SIZE = 9;

    private CreativeBuildMode() {}

    /**
     * 纯 Java 判定：客户端能力标志、PlayerController 的 GameType 都为创造，且配置开关打开。
     * 任何一项缺失都不启用（保守；不会在生存/冒险里生效）。
     */
    public static boolean shouldApply(boolean creativeCapability, boolean controllerCreative, boolean configEnabled) {
        return creativeCapability && controllerCreative && configEnabled;
    }

    /**
     * 当前本地玩家是否处在创造模式（只看能力标志 + PlayerController GameType，不看配置开关）。
     * 外部页面/遥测用它区分「开关没开」和「当前不是创造模式」。
     */
    public static boolean isCreativeClient(Minecraft mc) {
        if (mc == null) return false;
        try {
            EntityPlayerSP player = mc.thePlayer;
            if (player == null || player.capabilities == null) return false;
            // 两个来源都必须明确是创造：能力标志（服务端同步的 abilities）+ PlayerController 当前 GameType。
            if (mc.playerController == null) return false;
            return player.capabilities.isCreativeMode && mc.playerController.isInCreativeMode();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 当前客户端是否处于“创造模式免材料建造”状态。任何异常都返回 false（回退原有生存流程）。 */
    public static boolean isActive(Minecraft mc) {
        return isCreativeClient(mc) && RtsConfig.creativeFreeBuild;
    }

    /** 创造模式快捷栏槽位 i（0..8）对应的创造物品栏容器槽位号（36..44）。 */
    public static int creativeContainerSlot(int hotbarSlot) {
        return CREATIVE_HOTBAR_CONTAINER_BASE + hotbarSlot;
    }

    /**
     * 可借用的原型物品：优先 {@link GhostProjection#prototype} 的副本（保留 GT meta/NBT），
     * 否则由 {@code itemKey} 还原；没有可用原型返回 null。
     */
    public static ItemStack prototypeFor(GhostProjection projection) {
        if (projection == null) return null;
        ItemStack proto = null;
        try {
            if (projection.prototype != null) proto = projection.prototype.copy();
        } catch (Throwable ignored) {
            proto = null;
        }
        if (proto == null && projection.itemKey != null) {
            try {
                proto = ItemKeyAdapter.toStack(projection.itemKey, 1);
            } catch (Throwable ignored) {
                proto = null;
            }
        }
        if (proto == null || proto.getItem() == null || proto.stackSize <= 0) return null;
        proto.stackSize = 1;
        return proto;
    }

    /**
     * 临时借用当前选中的快捷栏槽位放一个原型物品。返回的 {@link Borrow} 必须马上在本 tick 的 finally 里
     * {@link Borrow#restore(Minecraft)}；不是创造模式 / 没有原型时返回 null（调用方走原有缺料失败）。
     */
    public static Borrow borrowForPlacement(Minecraft mc, GhostProjection projection) {
        if (!isActive(mc) || projection == null) return null;
        try {
            EntityPlayerSP player = mc.thePlayer;
            if (player == null || player.inventory == null || player.inventory.mainInventory == null) return null;
            int slot = player.inventory.currentItem;
            if (slot < 0 || slot >= HOTBAR_SIZE) return null;
            ItemStack proto = prototypeFor(projection);
            if (proto == null) return null;
            ItemStack original = player.inventory.mainInventory[slot];
            player.inventory.mainInventory[slot] = proto;
            sendCreativeSlot(mc, creativeContainerSlot(slot), proto);
            return new Borrow(slot, original, proto);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[CreativeBuild] borrow hotbar slot failed: {}", t.toString());
            return null;
        }
    }

    private static void sendCreativeSlot(Minecraft mc, int containerSlot, ItemStack stack) {
        try {
            if (mc != null && mc.getNetHandler() != null) {
                mc.getNetHandler().addToSendQueue(new C10PacketCreativeInventoryAction(containerSlot, stack));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 一次临时借用的凭据（restore 幂等）：还原客户端槽位并发送同样的创造物品栏槽位包给服务端。 */
    public static final class Borrow {
        public final int hotbarSlot;
        private final ItemStack original;
        private final ItemStack borrowed;
        private boolean restored;

        Borrow(int hotbarSlot, ItemStack original, ItemStack borrowed) {
            this.hotbarSlot = hotbarSlot;
            this.original = original;
            this.borrowed = borrowed;
        }

        public boolean isRestored() {
            return restored;
        }

        /**
         * 还原槽位。仅当槽位里仍是本次借出的那个 ItemStack 对象时才写回原物（避免覆盖这段时间里
         * 别人对槽位的修改）；随后向服务端发送原物的创造槽位包。幂等、异常安全。
         */
        public boolean restore(Minecraft mc) {
            if (restored) return true;
            restored = true;
            try {
                if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return false;
                ItemStack[] main = mc.thePlayer.inventory.mainInventory;
                if (main == null || hotbarSlot < 0 || hotbarSlot >= HOTBAR_SIZE) return false;
                if (main[hotbarSlot] != borrowed) {
                    GtnhRtsMod.LOG.warn("[CreativeBuild] borrowed slot {} changed before restore; leaving it alone",
                            hotbarSlot);
                    return false;
                }
                main[hotbarSlot] = original;
                sendCreativeSlot(mc, creativeContainerSlot(hotbarSlot), original);
                if (mc.playerController != null) mc.playerController.updateController();
                return true;
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[CreativeBuild] restore hotbar slot failed: {}", t.toString());
                return false;
            }
        }
    }
}
