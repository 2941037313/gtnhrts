package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.features.MagicTaskGuards;
import com.gtnhrts.features.thaumcraft.Tc4EssentiaRecovery.Status;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.actions.DirectFetchAction;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.util.Map;
import java.util.function.IntPredicate;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.features.thaumcraft.EssentiaContainers.*;

/** 一次补给。先查背包和许可仓储，只有缺少的部分才下单。不接管玩家原有的同名订单。 */
final class Tc4EssentiaSupply {
    private final ItemKey target;
    private final int required;
    private final boolean jarAlternative;
    private final int reservedJars;
    private DirectFetchAction fetch;
    private Tc4EssentiaJarCraft arcane;
    private String orderId;
    private int settleTicks, syncTicks;
    private boolean checkedStorage, ordered;
    private String status = "";

    Tc4EssentiaSupply(ItemKey target, int required, boolean jarAlternative) {
        this(target, required, jarAlternative, 0);
    }

    Tc4EssentiaSupply(ItemKey target, int required, boolean jarAlternative, int reservedJars) {
        this.target = target;
        this.required = required;
        this.jarAlternative = jarAlternative;
        this.reservedJars = reservedJars;
    }

    boolean enough(int missing, int emptyJars) {
        return missing <= 0 || jarAlternative && (missing < required || emptyJars > reservedJars);
    }

    String statusText() { return status; }

    boolean waitingForOrder() {
        return orderId != null || arcane != null && arcane.waitingForOrder();
    }

    static int readableStock(ItemKey target, int limit) {
        int found = 0;
        for (Map<ItemKey, Integer> stock : StationRegistry.get().getStorageContentsSnapshot().values()) {
            found += Math.min(limit - found, Math.max(0, stock.getOrDefault(target, 0)));
            if (found >= limit) break;
        }
        return found;
    }

    private boolean startFetch(Minecraft mc, ItemKey key, int amount) {
        DirectFetchAction action = new DirectFetchAction(key, amount);
        if (!action.start(mc)) return false;
        fetch = action;
        status = action.getStatusText();
        return true;
    }

    static String addIndependent(ProductionQueue queue, ItemKey key, ItemStack stack, int count) {
        if (count <= 0 || queue.hasQueuedTarget(key)) return null;
        int previous = queue.getSelectedIndex();
        ItemKey visible = stack == null ? null : ItemKeyAdapter.fromStack(stack);
        int index = queue.addNewEntryWithPinnedRecipe(key.equals(visible) ? visible : key, stack, count, null);
        if (index < 0) return null;
        if (previous >= 0) queue.setSelectedIndex(previous);
        return queue.getEntries().get(index).entryId;
    }

    boolean startOrder(ProductionQueue queue, ItemStack icon, int missing, IntPredicate start) {
        if (ordered || orderId != null) return false;
        orderId = addIndependent(queue, target, icon, missing);
        if (orderId == null) return false;
        // 调度器检查互斥时就必须看见等待状态。拒绝启动只撤销刚新增的那一项。
        try {
            ordered = start.test(queue.indexOfEntryId(orderId));
            return ordered;
        } finally {
            if (!ordered) {
                queue.removeByEntryId(orderId);
                orderId = null;
            }
        }
    }

    /** 订单消失也可能是被取消。等一秒背包回执，再核对一次许可仓储，绝不据此重发。 */
    Status checkDelivery(ProductionQueue queue, boolean received) {
        if (queue.findByEntryId(orderId) != null) {
            orderId = null;
            return Status.FAILED;
        }
        if (!received && ++settleTicks < 20) return Status.BUSY;
        orderId = null;
        checkedStorage = false;
        return received ? Status.READY : Status.BUSY;
    }

    private Status failed(String reason) {
        status = reason;
        return Status.FAILED;
    }

    Status tick(Minecraft mc) {
        if (syncTicks > 0) {
            syncTicks--;
            return Status.BUSY;
        }
        if (arcane != null) {
            Status result = arcane.tick(mc);
            status = arcane.statusText();
            return result;
        }
        if (fetch != null) {
            IExecutionStep.Status result = fetch.tick(mc);
            status = fetch.getStatusText();
            if (result == IExecutionStep.Status.RUNNING) return Status.BUSY;
            String why = fetch.getFailureReason();
            fetch = null;
            if (result == IExecutionStep.Status.FAILED) return failed(why);
            syncTicks = MagicTaskGuards.AFTER_CONTAINER_TICKS;
            return Status.BUSY;
        }

        ProductionQueue queue = ProductionQueue.get();
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        int missing = required - count(inv, target);
        boolean enough = enough(missing, jarAlternative ? count(inv, JAR) : 0);
        if (orderId != null) {
            Status settled = checkDelivery(queue, enough);
            if (settled == Status.FAILED)
                return failed(zhEn("补给订单未完成，请查看队列 ", "Supply order still pending in queue ") + target.displayName);
            if (settled == Status.READY) syncTicks = MagicTaskGuards.AFTER_CONTAINER_TICKS;
            return Status.BUSY;
        }
        if (enough) return Status.READY;
        if (!checkedStorage) {
            checkedStorage = true;
            int amount = readableStock(target, missing);
            if (startFetch(mc, target, amount > 0 ? amount : 1)) return Status.BUSY;
            if (jarAlternative && startFetch(mc, JAR, 1)) return Status.BUSY;
        }
        if (ordered) return failed(zhEn("未收到补给订单的成品 ", "Missing supply delivery ") + target.displayName);
        if (queue.hasQueuedTarget(target)) return failed(zhEn("已有同类补给订单，请先完成 ", "Existing supply order pending ") + target.displayName);
        if (JAR.equals(target)) {
            var recipe = Tc4EssentiaJarCraft.findRecipe();
            if (recipe != null) {
                arcane = new Tc4EssentiaJarCraft(recipe);
                return Status.BUSY;
            }
        }

        ItemStack icon = ItemKeyAdapter.toStack(target, 1);
        if (!ordinary(icon, target)) return failed(zhEn("未找到补给物品 ", "Missing supply item ") + target.displayName);
        if (!startOrder(queue, icon, missing, TaskManager.get()::startEssentiaContainerOrder))
            return failed(zhEn("已有其他任务占用生产队列", "The production queue is busy"));
        status = zhEn("正在补做 ", "Crafting supplies ") + icon.getDisplayName() + " ×" + missing;
        return Status.BUSY;
    }

    void pause(Minecraft mc) {
        if (fetch != null) {
            fetch.cancel(mc);
            fetch = null;
            checkedStorage = false;
        }
        if (arcane != null) arcane.pause(mc);
    }

    void cancel(Minecraft mc) {
        if (arcane != null) arcane.cancel(mc);
    }
}
