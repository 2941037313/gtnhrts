package com.rtsforeman.legacy.client.lifecycle;

import betterquesting.api.api.QuestingAPI;
import betterquesting.api.questing.IQuest;
import betterquesting.api.questing.tasks.ITask;
import betterquesting.api.utils.BigItemStack;
import betterquesting.api2.storage.DBEntry;
import betterquesting.questing.QuestDatabase;
import bq_standard.tasks.ITaskItemInput;
import bq_standard.tasks.TaskCrafting;
import bq_standard.tasks.TaskOptionalRetrieval;
import bq_standard.tasks.TaskRetrieval;
import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.QuestRecipeHints;
import net.minecraft.entity.player.EntityPlayer;

import java.util.*;

/** 只读客户端已同步的任务副本。分帧读取，后台规划线程不访问游戏对象。 */
final class QuestRecipeReader {
    private Iterator<UUID> pending;
    private QuestRecipeHints.Builder builder;
    private UUID user;
    private int nextRead;
    private boolean warned;

    void reset() {
        pending = null;
        builder = null;
        user = null;
        warned = false;
        nextRead = 40;
        QuestRecipeHints.reset();
    }

    void tick(EntityPlayer player, int tick) {
        if (tick < nextRead) return;
        try {
            if (pending == null) {
                user = QuestingAPI.getQuestingUUID(player);
                if (user == null || QuestDatabase.INSTANCE.size() == 0) {
                    nextRead = tick + 60;
                    return;
                }
                pending = new ArrayList<>(QuestDatabase.INSTANCE.keySet()).iterator();
                builder = new QuestRecipeHints.Builder();
            }
            long until = System.nanoTime() + 1_000_000L;
            for (int i = 0; i < 40 && pending.hasNext(); i++) {
                IQuest quest = QuestDatabase.INSTANCE.get(pending.next());
                try {
                    if (quest != null) read(quest);
                } catch (RuntimeException badQuest) {
                    warn(badQuest);
                }
                if (System.nanoTime() >= until) break;
            }
            if (!pending.hasNext()) {
                builder.publish();
                pending = null;
                builder = null;
                nextRead = tick + 1200;
            }
        } catch (RuntimeException | LinkageError e) {
            pending = null;
            builder = null;
            nextRead = tick + 1200;
            warn(e);
        }
    }

    private void warn(Throwable e) {
        if (warned) return;
        warned = true;
        GtnhRtsMod.LOG.warn("[GTNH-RTS] Could not read some quest recipe hints", e);
    }

    private void read(IQuest quest) {
        BigItemStack target = null;
        List<BigItemStack> optional = new ArrayList<>();
        for (DBEntry<ITask> entry : quest.getTasks().getEntries()) {
            ITask task = entry.getValue();
            // 可选检索继承普通检索，要先区分，避免把推荐材料当成目标物。
            if (task instanceof TaskOptionalRetrieval) {
                optional.addAll(((TaskOptionalRetrieval) task).getItemInputs());
            } else if (task instanceof TaskRetrieval || task instanceof TaskCrafting) {
                List<BigItemStack> items = ((ITaskItemInput) task).getItemInputs();
                if (target != null || items.size() != 1 || items.get(0) == null) return;
                target = items.get(0);
            }
        }
        if (target == null || optional.isEmpty() || (!quest.isComplete(user) && !quest.isUnlocked(user))) return;
        ItemKey output = exactItem(target);
        if (output == null) return;
        List<ItemKey> materials = new ArrayList<>();
        for (BigItemStack item : optional) {
            ItemKey key = exactItem(item);
            if (key != null) materials.add(key);
        }
        builder.add(output, materials);
    }

    private static ItemKey exactItem(BigItemStack item) {
        if (item == null || (item.getOreDict() != null && !item.getOreDict().isEmpty())) return null;
        return ItemKeyAdapter.fromStack(item.getBaseStack());
    }
}
