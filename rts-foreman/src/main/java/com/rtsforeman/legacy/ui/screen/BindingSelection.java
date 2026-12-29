package com.rtsforeman.legacy.ui.screen;

import com.rtsforeman.legacy.api.ui.MachineIoDraft;
import com.rtsforeman.legacy.api.ui.RegionDrawDraft;
import com.rtsforeman.legacy.api.ui.RtsUiApi;
import com.rtsforeman.legacy.api.ui.UiActionResult;
import com.rtsforeman.legacy.building.projection.AreaBoxSelection;
import com.rtsforeman.legacy.world.BlockPos3;

import static com.rtsforeman.legacy.client.RtsI18n.zhEn;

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

    private boolean singleMark() {
        return switch (draft.kind) {
            case WORK_AREA, PRODUCTION_LINE, CROP_FARM -> false;
            default -> area.hasCornerA() && !area.isReady();
        };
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
        return RegionDrawDraft.commitActive(area.getCornerA(), singleMark() ? area.getCornerA() : area.getCornerB());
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
        if (singleMark()) return zhEn("Enter 绑定单格，或左键选对角", "Enter for one block or click the opposite corner");
        if (draft.kind == RegionDrawDraft.TargetKind.CROP_FARM) {
            return area.isIdle() ? zhEn("左键选农田地面起点", "Click the first ground block")
                    : zhEn("左键选同高度对角，至少 3×3", "Click opposite corner at the same height, at least 3×3");
        }
        return area.isIdle() ? zhEn("左键选起点", "Click the first corner")
                : zhEn("左键选对角", "Click the opposite corner");
    }

    String positions() {
        MachineIoDraft io = draft.machineIo;
        if (io != null) {
            StringBuilder line = new StringBuilder();
            for (MachineIoDraft.Point point : MachineIoDraft.Point.values()) {
                if (line.length() > 0) line.append("  ");
                if (point == io.next()) line.append("> ");
                line.append(point.label()).append(' ').append(coords(io.pos(point)));
            }
            return line.toString();
        }
        String size = area.isReady() ? "    " + area.getWidth() + "×" + area.getHeight() + "×" + area.getDepth() : "";
        return "A " + coords(area.getCornerA()) + "    B " + coords(area.getCornerB()) + size;
    }

    private static String coords(BlockPos3 pos) {
        return pos == null ? "—" : pos.x + "," + pos.y + "," + pos.z;
    }
}
