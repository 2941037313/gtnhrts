package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.screen.DeviceCatalog.Device;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.TransferMode;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** One draft for an individual chest, a stack of identical devices, or a selection. */
final class StorageOptionsEditor {
    private static final List<TransferMode> PURPOSES =
            List.of(TransferMode.DEFAULT, TransferMode.FETCH_ONLY, TransferMode.DEPOSIT_ONLY);
    private final String title;
    private final LiquidWidgets.TextInput input;
    private final Runnable cancel;
    private final BiConsumer<TransferMode, Integer> save;
    private final Consumer<String> toast;
    private final TransferMode initialMode;
    private final Integer initialPriority;
    private TransferMode mode;
    private record Layout(StorageOptionsEditor owner, TransferMode mode) {}

    StorageOptionsEditor(List<Device> targets, StorageAccessConfig access, LiquidWidgets.TextInput input,
                         Runnable cancel, BiConsumer<TransferMode, Integer> save, Consumer<String> toast) {
        this.title = targets.size() == 1 ? targets.get(0).name() : zhEn("已选仓储 × ", "Selected storage × ") + targets.size();
        this.input = input;
        this.cancel = cancel;
        this.save = save;
        this.toast = toast;
        var pos = targets.get(0).station().pos;
        TransferMode common = access.transferMode(pos);
        int number = access.depositPriority(pos);
        initialMode = targets.stream().allMatch(d -> access.transferMode(d.station().pos) == common) ? common : null;
        initialPriority = targets.stream().allMatch(d -> access.depositPriority(d.station().pos) == number) ? number : null;
        mode = initialMode;
        input.placeholder = initialPriority == null ? zhEn("保持各自数值", "Keep values") : "0";
        input.imeEnabled = false;
        input.onEnter = this::apply;
        value(initialPriority == null ? "" : initialPriority.toString());
    }

    Object key() { return new Layout(this, mode); }

    private void value(String text) {
        input.value = text;
        input.syncCaret();
        input.allSelected = false;
    }

    static Integer parse(String raw) {
        if (raw == null) return null;
        try {
            return Integer.valueOf(raw.trim().replace('−', '-'));
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    static int step(int current, int delta) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(Integer.MIN_VALUE, (long) current + delta));
    }

    private void adjust(int delta) {
        Integer current = input.value.isBlank() ? Integer.valueOf(0) : parse(input.value);
        if (current == null) invalid();
        else value(Integer.toString(step(current, delta)));
    }

    private void invalid() {
        toast.accept(zhEn("请输入整数，范围为 -2147483648 到 2147483647", "Enter a whole number from -2147483648 to 2147483647"));
    }

    private void apply() {
        Integer next = parse(input.value);
        if (next == null && (initialPriority != null || !input.value.isBlank())) {
            invalid();
            return;
        }
        if (mode == initialMode && java.util.Objects.equals(next, initialPriority)) {
            cancel.run();
            return;
        }
        save.accept(mode == initialMode ? null : mode, java.util.Objects.equals(next, initialPriority) ? null : next);
    }

    private String guidance() {
        if (mode == null) return zhEn("各仓储用途不同。未修改的项目保持原样。", "Mixed uses. Unchanged options keep their values.");
        return switch (mode) {
            case DEFAULT -> zhEn("可取出原料，也可存入物品。", "Allow both taking and storing items.");
            case FETCH_ONLY -> zhEn("只从这里取物，不往里存。", "Take items without depositing anything.");
            case DEPOSIT_ONLY -> zhEn("只往这里存物，不取走里面的东西。", "Store items without taking anything.");
            case DISABLED -> zhEn("已禁止存取。选定新用途才会解除。", "Access disabled. Select a use to enable access.");
        };
    }

    void build(CommanderWidgets k) {
        int width = Math.min(402, k.body.w());
        var box = k.body.after((k.body.w() - width) / 2).left(width)
                .below(Math.max(0, (k.body.h() - 231) / 2)).top(231);
        k.section(box);
        var area = box.inset(10);
        var top = area.top(26);
        k.title(top.before(32), title, Icon.STORAGE);
        k.icon(top.right(28), Icon.CLOSE, zhEn("取消", "Cancel"), cancel);
        var modes = area.below(32).top(30);
        k.tabs(modes, new String[]{label(PURPOSES.get(0)), label(PURPOSES.get(1)), label(PURPOSES.get(2))},
                mode == null ? -1 : PURPOSES.indexOf(mode), i -> mode = PURPOSES.get(i));
        k.paint(area.below(65).top(22), (w,h,over) -> text(guidance(), 2, 0, w-4, h, 12, k.colors.muted));
        var row = area.below(97).top(30);
        var number = row.right(Math.min(row.w() - 100, 204));
        k.title(row.before(number.w()+4), zhEn("归仓优先级", "Priority"));
        k.button(number.left(30), "−", Style.OUTLINE, () -> adjust(-1));
        k.content(number.inset(34, 0), (x,y,w,h,mx,my) -> k.ui.drawTextInput(null, input, x, y, w, h));
        k.button(number.right(30), "+", Style.OUTLINE, () -> adjust(1));
        String hint = zhEn("数字越大越先存。默认 0，可输入负数。", "Higher fills first. Default 0. Negatives allowed.");
        k.paint(area.below(131).top(22), (w,h,over) -> text(hint, 2, 0, w-4, h, 12, k.colors.muted));
        var buttons = area.bottom(32);
        k.button(buttons.cell(0, 2, 6), zhEn("取消", "Cancel"), Style.OUTLINE, cancel);
        k.button(buttons.cell(1, 2, 6), zhEn("应用", "Apply"), Icon.CHECK, Style.PRIMARY, null, this::apply);
    }

    static String label(TransferMode mode) {
        return switch (mode) {
            case DEFAULT -> zhEn("自动", "Auto");
            case FETCH_ONLY -> zhEn("只取", "Take only");
            case DEPOSIT_ONLY -> zhEn("只存", "Put only");
            case DISABLED -> zhEn("禁止存取", "Disabled");
        };
    }
}
