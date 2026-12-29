package com.rtsforeman.legacy.ui.screen;

import com.rtsforeman.legacy.api.ui.TinkersUiApi;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.compat.tinkers.TinkersRecipeBridge.ToolSpec;
import com.rtsforeman.legacy.compat.tinkers.TinkersUpgrade;
import com.rtsforeman.legacy.compat.tinkers.TinkersUpgrade.Choice;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.ItemStack;

import java.util.Arrays;
import java.util.List;

/** 工坊只记录玩家选定的原件和目标材质。背包变化后保留原选择，避免误换另一把。 */
final class TinkersWorkshopOrder {
    private ToolSpec tool;
    private List<Choice> candidates = List.of();
    private Choice original;
    private boolean newTool;
    private long nextCheck;
    private int[] edits;
    private int[] lastPreview;
    private TinkersUpgrade.Preview preview;
    private int revision;

    void refresh(TinkersUiApi api, ToolSpec selected, long now) {
        boolean changed = tool != selected;
        if (!changed && now < nextCheck) return;
        nextCheck = now + 250L;
        tool = selected;
        candidates = api.candidates(selected);
        if (changed || (!newTool && original == null && !candidates.isEmpty())) {
            Choice preferred = api.preferred(candidates);
            if (changed || preferred != null) select(preferred, false);
        }
    }

    private void select(Choice choice, boolean fresh) {
        newTool = fresh;
        original = choice;
        edits = choice == null ? null : choice.materials();
        lastPreview = null;
        preview = null;
        revision++;
    }

    boolean upgrading() {
        return original != null;
    }

    boolean choosing() {
        return !newTool && !upgrading() && !candidates.isEmpty();
    }

    int revision() {
        return revision;
    }

    int[] materials(int[] defaults) {
        return edits == null ? defaults : edits;
    }

    void reset() {
        if (original != null) select(original, false);
    }

    void createNew(int[] defaults) {
        if (edits != null) System.arraycopy(edits, 0, defaults, 0, edits.length);
        select(null, true);
    }

    void cycle() {
        if (candidates.isEmpty()) return;
        int next = 0;
        if (original != null) {
            for (int i = 0; i < candidates.size(); i++) {
                if (candidates.get(i).slot() == original.slot()) next = (i + 1) % candidates.size();
            }
        }
        select(candidates.get(next), false);
    }

    ItemStack preview(int[] materials) {
        if (!Arrays.equals(lastPreview, materials)) {
            lastPreview = materials.clone();
            preview = TinkersUpgrade.preview(tool, original, materials);
        }
        return preview.result();
    }

    String label() {
        if (original == null) return RtsI18n.zhEn("选择旧工具", "Select tool");
        return RtsI18n.zhEn("升级 · 格 ", "Upgrade · #") + (original.slot() + 1)
                + (candidates.size() > 1 ? " ›" : "");
    }

    String hint(InventoryPlayer inventory, int[] materials) {
        if (choosing()) return RtsI18n.zhEn("有多把同类工具，点击左侧按钮选择。", "Multiple tools. Click Select tool to choose one.");
        if (original == null) return candidates.isEmpty()
                ? RtsI18n.zhEn("背包里没有同类旧工具，将制作新工具。", "No matching tool in inventory. Crafting a new tool.")
                : RtsI18n.zhEn("保留旧工具，另做一把。", "Craft a new tool and keep the original.");
        if (!original.stillPresent(inventory)) return RtsI18n.zhEn("工具已变化，点击左侧按钮重选。", "Tool changed. Select it again.");
        preview(materials);
        String status = preview.steps().isEmpty() ? preview.error()
                : RtsI18n.zhEn("更换 " + preview.steps().size() + " 个部件，经验按游戏规则重算",
                        "Replace " + preview.steps().size() + " part(s). In-game XP rules apply.");
        return original.tool().getDisplayName() + " · " + status;
    }

    String submit(TinkersUiApi api, int[] materials, int count, boolean now) {
        return api.submit(tool, materials, upgrading() ? 1 : count, original, newTool, now).message;
    }
}
