package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.MachineIoDraft;
import com.gtnhrts.api.ui.RegionDrawDraft;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.building.projection.AreaBoxSelection;
import com.gtnhrts.world.BlockPos3;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 普通视角的点选进度。按 Enter 前只修改草稿，不写入工作区或产线。 */
final class BindingSelection {
    final RegionDrawDraft draft;
    final AreaBoxSelection area = new AreaBoxSelection();

    BindingSelection(RegionDrawDraft draft) {
        this.draft = draft;
    }

    boolean current() {
        return RegionDrawDraft.getActive() == draft;
    }

    UiActionResult pick(BlockPos3 hit) {
        if (!current()) return expired();
        if (hit == null) return UiActionResult.fail(zhEn("请对准一个方块", "Aim at a block"));
        if (draft.machineIo != null) return RtsUiApi.lines().pickMachineIo(hit);
        if (area.isIdle()) area.setCornerA(hit.x, hit.y, hit.z);
        else area.setCornerB(hit.x, hit.y, hit.z);
        return UiActionResult.ok(prompt());
    }

    void undo() {
        if (draft.machineIo != null) draft.machineIo.undo();
        else if (area.isReady()) {
            BlockPos3 a = area.getCornerA();
            area.setCornerA(a.x, a.y, a.z);
        } else area.reset();
    }

    void cyclePort(int wheel) {
        MachineIoDraft io = draft.machineIo;
        if (io == null || wheel == 0) return;
        MachineIoDraft.Point[] points = MachineIoDraft.Point.values();
        int start = io.next() == null ? (wheel < 0 ? -1 : 0) : io.next().ordinal();
        io.select(points[Math.floorMod(start - Integer.signum(wheel), points.length)]);
    }

    UiActionResult save() {
        if (!current()) return expired();
        return area.isReady() ? RegionDrawDraft.commitActive(area.getMinPos(), area.getMaxPos())
                : RegionDrawDraft.commitActive(area.getCornerA(), null);
    }

    void cancel() {
        if (current()) RegionDrawDraft.clear();
    }

    private static UiActionResult expired() {
        return UiActionResult.fail("NO_DRAFT", zhEn("绑定已失效", "Binding expired"));
    }

    String prompt() {
        if (draft.machineIo != null) return draft.machineIo.prompt();
        if (area.isReady()) return zhEn("核对范围，左键可重选终点", "Check bounds or click to replace corner B");
        if (draft.kind == RegionDrawDraft.TargetKind.CROP_FARM) {
            return area.isIdle() ? zhEn("左键选农田地面起点", "Click the first ground block")
                    : zhEn("左键选同高度对角，至少 3×3", "Click opposite corner at the same height, at least 3×3");
        }
        return area.isIdle() ? zhEn("左键选起点", "Click the first corner")
                : zhEn("左键选对角", "Click the opposite corner");
    }

    String areaPositions() {
        String size = area.isReady() ? "    " + area.getWidth() + "×" + area.getHeight() + "×" + area.getDepth() : "";
        return "A " + coords(area.isReady() ? area.getMinPos() : area.getCornerA())
                + "    B " + coords(area.isReady() ? area.getMaxPos() : area.getCornerB()) + size;
    }

    static String coords(BlockPos3 pos) {
        return pos == null ? "—" : pos.x + "," + pos.y + "," + pos.z;
    }
}
