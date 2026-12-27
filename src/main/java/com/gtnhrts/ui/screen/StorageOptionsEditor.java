package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.screen.DeviceCatalog.Device;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.TransferMode;

import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** One draft for an individual chest, a stack of identical devices, or a selection. */
final class StorageOptionsEditor {
    /** 每一列独立汇总。null 表示有的箱子允许、有的禁止，提交时维持原值。 */
    record Directions(Boolean fetch, Boolean deposit) {
        static Directions common(List<TransferMode> modes) {
            boolean take = modes.get(0).fetch(), put = modes.get(0).deposit();
            return new Directions(modes.stream().allMatch(m -> m.fetch() == take) ? take : null,
                    modes.stream().allMatch(m -> m.deposit() == put) ? put : null);
        }

        Directions changesSince(Directions initial) {
            return new Directions(Objects.equals(fetch, initial.fetch) ? null : fetch,
                    Objects.equals(deposit, initial.deposit) ? null : deposit);
        }

        private static Boolean next(Boolean value, Boolean initial) {
            if (initial == null && Boolean.FALSE.equals(value)) return null;
            return !Boolean.TRUE.equals(value);
        }

        Directions toggle(boolean take, Directions initial) {
            return take ? new Directions(next(fetch, initial.fetch), deposit)
                    : new Directions(fetch, next(deposit, initial.deposit));
        }
    }

    private final String title;
    private final LiquidWidgets.TextInput input;
    private final Runnable cancel;
    private final BiConsumer<Directions, Integer> save;
    private final Consumer<String> toast;
    private final Directions initial;
    private final Integer initialPriority;
    private Directions directions;
    private record Layout(StorageOptionsEditor owner, Directions directions) {}

    StorageOptionsEditor(List<Device> targets, StorageAccessConfig access, LiquidWidgets.TextInput input,
                         Runnable cancel, BiConsumer<Directions, Integer> save, Consumer<String> toast) {
        this.title = targets.size() == 1 ? targets.get(0).name() : zhEn("已选仓储 × ", "Selected storage × ") + targets.size();
        this.input = input;
        this.cancel = cancel;
        this.save = save;
        this.toast = toast;
        var pos = targets.get(0).station().pos;
        initial = Directions.common(targets.stream().map(d -> access.transferMode(d.station().pos)).toList());
        int number = access.depositPriority(pos);
        initialPriority = targets.stream().allMatch(d -> access.depositPriority(d.station().pos) == number) ? number : null;
        directions = initial;
        input.placeholder = initialPriority == null ? zhEn("保持各自数值", "Keep values") : "0";
        input.imeEnabled = false;
        input.onEnter = this::apply;
        value(initialPriority == null ? "" : initialPriority.toString());
    }

    Object key() { return new Layout(this, directions); }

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
        if (directions.equals(initial) && Objects.equals(next, initialPriority)) {
            cancel.run();
            return;
        }
        save.accept(directions.changesSince(initial), Objects.equals(next, initialPriority) ? null : next);
    }

    private String guidance() {
        if (directions.fetch == null || directions.deposit == null)
            return zhEn("横杠表示部分勾选，没改的项保持原样。", "A dash means mixed. Untouched settings stay as they are.");
        if (directions.fetch && directions.deposit) return zhEn("可以从这里取料，也能往这里存货。", "Items can be taken from and stored here.");
        if (directions.fetch) return zhEn("只从这里取料，不往里存。", "Take items without depositing anything.");
        if (directions.deposit) return zhEn("只往这里存货，不从这里取料。", "Store items without taking anything.");
        return zhEn("暂停存取，箱子保留在列表中。", "Transfers paused. This storage stays in the list.");
    }

    private void direction(CommanderWidgets k, CommanderBounds area, boolean take) {
        var p = k.colors;
        Boolean state = take ? directions.fetch : directions.deposit;
        String name = take ? zhEn("可取", "Allow taking") : zhEn("可存", "Allow storing");
        k.hit(area, (w,h,over) -> {
            CommanderSkin.textButton(p, 0, 0, w, h, over, true);
            double cy = h / 2d;
            CommanderSkin.inputBox(p, 9, cy - 9, 18, 18, over, false);
            if (!Boolean.FALSE.equals(state))
                RtsIcons.draw(state == null ? Icon.MINUS : Icon.CHECK, 18, cy, 14, p.accent);
            strong(name, 35, 0, w - 38, h, 13, p.ink);
            if (over && state == null)
                k.tooltip(zhEn("部分勾选，点击全部勾选", "Mixed. Click to check all."));
        }, button -> {
            if (button != 0) return;
            directions = directions.toggle(take, initial);
        });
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
        direction(k, modes.cell(0, 2, 6), true);
        direction(k, modes.cell(1, 2, 6), false);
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
            case DEFAULT -> zhEn("可取可存", "Take and put");
            case FETCH_ONLY -> zhEn("只取", "Take only");
            case DEPOSIT_ONLY -> zhEn("只存", "Put only");
            case DISABLED -> zhEn("暂停存取", "Paused");
        };
    }
}
