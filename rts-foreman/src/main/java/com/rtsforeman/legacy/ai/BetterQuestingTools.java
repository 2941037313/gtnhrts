package com.rtsforeman.legacy.ai;

import betterquesting.api.api.QuestingAPI;
import betterquesting.api.properties.NativeProps;
import betterquesting.api.questing.IQuest;
import betterquesting.api.questing.IQuestLine;
import betterquesting.api.questing.tasks.ITask;
import betterquesting.api.utils.BigItemStack;
import betterquesting.api2.storage.DBEntry;
import betterquesting.network.handlers.NetQuestAction;
import betterquesting.questing.QuestDatabase;
import betterquesting.questing.QuestLineDatabase;
import bq_standard.network.handlers.NetTaskCheckbox;
import bq_standard.tasks.ITaskItemInput;
import bq_standard.tasks.TaskCheckbox;
import bq_standard.tasks.TaskCrafting;
import bq_standard.tasks.TaskFluid;
import bq_standard.tasks.TaskRetrieval;
import bq_standard.tasks.TaskXP;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;

import java.util.Collections;
import java.util.Map;
import java.util.UUID;

/** 在客户端线程读取当前玩家的任务副本，操作由 BetterQuesting 服务端验收。 */
final class BetterQuestingTools {
    private BetterQuestingTools() {}

    static JsonObject execute(EntityPlayer player, String tool, JsonObject args) {
        UUID user = QuestingAPI.getQuestingUUID(player);
        JsonObject result = new JsonObject();
        result.addProperty("ok", true);
        if ("quest_status".equals(tool) && !args.has("questId")) {
            if (args.has("chapterId")) {
                UUID id = UUID.fromString(args.get("chapterId").getAsString());
                IQuestLine line = QuestLineDatabase.INSTANCE.get(id);
                if (line == null) return error("章节不存在");
                JsonArray quests = new JsonArray();
                for (UUID questId : line.keySet()) {
                    IQuest quest = QuestDatabase.INSTANCE.get(questId);
                    if (quest != null) quests.add(summary(questId, quest, user));
                }
                result.add("quests", quests);
            } else {
                JsonArray chapters = new JsonArray();
                for (Map.Entry<UUID, IQuestLine> entry : QuestLineDatabase.INSTANCE.getOrderedEntries()) {
                    JsonObject chapter = new JsonObject();
                    chapter.addProperty("chapterId", entry.getKey().toString());
                    chapter.addProperty("name", entry.getValue().getProperty(NativeProps.NAME));
                    chapters.add(chapter);
                }
                result.add("chapters", chapters);
            }
            return result;
        }

        if (!args.has("questId")) return error("需要 questId");
        UUID id = UUID.fromString(args.get("questId").getAsString());
        IQuest quest = QuestDatabase.INSTANCE.get(id);
        if (quest == null) return error("任务不存在");
        if ("quest_status".equals(tool)) {
            result.add("quest", summary(id, quest, user));
            JsonArray tasks = new JsonArray();
            for (DBEntry<ITask> entry : quest.getTasks().getEntries()) {
                tasks.add(taskStatus(entry, user));
            }
            result.add("tasks", tasks);
            return result;
        }
        if (quest.isComplete(user)) return error("任务已完成");
        if (!quest.isUnlocked(user)) return error("任务未解锁");
        if ("quest_checkbox".equals(tool)) {
            if (!args.has("taskId")) return error("需要复选框的 taskId");
            int taskId = Integer.parseInt(args.get("taskId").getAsString());
            ITask task = quest.getTasks().getValue(taskId);
            if (!(task instanceof TaskCheckbox)) return error("指定的子任务不是复选框");
            if (task.isComplete(user)) return error("复选框已勾选");
            NetTaskCheckbox.requestClick(id, taskId);
            result.addProperty("taskId", taskId);
        } else {
            boolean pendingConsumption = quest.getTasks().getEntries().stream()
                    .map(DBEntry::getValue).anyMatch(task -> !task.isComplete(user) && consumes(task));
            if (pendingConsumption && "quest_detect".equals(tool)) return error("检测会提交材料，请使用 quest_submit");
            if (!pendingConsumption && "quest_submit".equals(tool)) return error("没有待提交的消耗项，请使用 quest_detect");
            NetQuestAction.requestDetect(Collections.singletonList(id));
        }
        result.addProperty("questId", id.toString());
        result.addProperty("sent", true);
        return result;
    }

    private static boolean consumes(ITask task) {
        return (task instanceof TaskRetrieval && ((TaskRetrieval) task).consume)
                || (task instanceof TaskFluid && ((TaskFluid) task).consume)
                || (task instanceof TaskXP && ((TaskXP) task).consume);
    }

    private static JsonObject summary(UUID id, IQuest quest, UUID user) {
        JsonObject out = new JsonObject();
        out.addProperty("questId", id.toString());
        out.addProperty("name", quest.getProperty(NativeProps.NAME));
        out.addProperty("unlocked", quest.isUnlocked(user));
        out.addProperty("complete", quest.isComplete(user));
        return out;
    }

    private static JsonObject taskStatus(DBEntry<ITask> entry, UUID user) {
        ITask task = entry.getValue();
        JsonObject out = new JsonObject();
        out.addProperty("taskId", entry.getID());
        out.addProperty("type", task.getFactoryID().toString());
        out.addProperty("complete", task.isComplete(user));
        out.addProperty("consumes", consumes(task));
        if (task instanceof ITaskItemInput) {
            int[] progress = null;
            if (task instanceof TaskRetrieval) progress = ((TaskRetrieval) task).getUsersProgress(user);
            if (task instanceof TaskCrafting) progress = ((TaskCrafting) task).getUsersProgress(user);
            JsonArray items = new JsonArray();
            for (BigItemStack requirement : ((ITaskItemInput) task).getItemInputs()) {
                JsonObject item = new JsonObject();
                ItemStack stack = requirement.getBaseStack();
                if (stack != null && stack.getItem() != null) {
                    item.addProperty("registryId", GameData.getItemRegistry().getNameForObject(stack.getItem()));
                    item.addProperty("meta", stack.getItemDamage());
                }
                item.addProperty("oreDict", requirement.getOreDict());
                item.addProperty("required", requirement.stackSize);
                if (progress != null && items.size() < progress.length) item.addProperty("progress", progress[items.size()]);
                items.add(item);
            }
            out.add("items", items);
        }
        return out;
    }

    private static JsonObject error(String message) {
        JsonObject out = new JsonObject();
        out.addProperty("ok", false);
        out.addProperty("error", message);
        return out;
    }
}
