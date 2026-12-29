package com.gtnhrts.rts.step1.order;

import com.gtnhrts.rts.api.interact.ClickKind;
import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.ClickReceipt;
import com.gtnhrts.rts.api.interact.ClickStatus;
import com.gtnhrts.rts.api.interact.CloseReason;
import com.gtnhrts.rts.api.interact.CloseReceipt;
import com.gtnhrts.rts.api.interact.CloseStatus;
import com.gtnhrts.rts.api.interact.CursorView;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.interact.SlotRole;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.interact.WindowSlot;
import com.gtnhrts.rts.api.interact.WindowSnapshot;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.automation.step1.order.CraftWorkbenchPort;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Deterministic in-memory double of a vanilla 1.7.10 crafting-table window.
 *
 * <p>It models the 46-slot layout (0 output, 1..9 crafting grid, 10..36 main inventory, 37..45
 * hotbar), cursor, left/right click semantics, shift-click (QUICK_MOVE) for grid/result, crafting
 * rule matching and result refill, open/confirm delay, per-click provisional receipts, scripted
 * click outcomes (REJECTED/TIMEOUT/UNKNOWN/PARTIAL/UNCERTAIN), and close with non-empty cursor.
 * It never contacts Minecraft; it exists to prove the W5 driver's protocol handling.
 */
final class FakeWorkbenchPort implements CraftWorkbenchPort {

    /** One vanilla-shaped crafting rule: required token per grid cell (0..8), output token/count. */
    record RecipeRule(String outputToken, int outputCount, Map<Integer, String> requiredCells) {
    }

    static final class Stack {
        String token;
        int count;

        Stack(String token, int count) {
            this.token = token;
            this.count = count;
        }
    }

    static final int MAX_STACK = 64;
    private static final int SLOT_COUNT = 46;

    private RecipeRule rule;
    private final Stack[] slots = new Stack[SLOT_COUNT];
    private Stack cursor;

    private State state = State.NONE;
    private WindowIdentity identity;
    private InteractionTarget target;
    private long openSeq;
    private long openAtTick;
    private long lastPollTick;
    private long pendingAtTick;
    private int windowId = 7;

    private int openCount;
    private int closeCount;
    private int clickCount;

    boolean failOpen;
    boolean failConfirm;
    /** Fault injection: report ACCEPTED for the next valid click without changing the scene. */
    boolean swallowNextAccepted;
    int openDelayTicks = 1;
    int receiptDelayTicks = 0;

    private final Deque<ClickStatus> scripted = new ArrayDeque<>();
    private final List<ClickOp> clicks = new ArrayList<>();
    private final Map<String, ClickReceipt> receipts = new LinkedHashMap<>();
    private final Set<String> provisional = new LinkedHashSet<>();
    private ClickOp pending;

    FakeWorkbenchPort(RecipeRule rule) {
        this.rule = Objects.requireNonNull(rule, "rule");
    }

    void setRule(RecipeRule rule) {
        this.rule = Objects.requireNonNull(rule, "rule");
    }

    /** Standard 8 cobblestone (cells 0,1,2,3,5,6,7,8) -> 1 furnace. */
    static FakeWorkbenchPort furnace() {
        LinkedHashMap<Integer, String> cells = new LinkedHashMap<>();
        for (int cell = 0; cell < 9; cell++) {
            if (cell != 4) cells.put(cell, OrderFakes.COBBLE.canonical());
        }
        return new FakeWorkbenchPort(new RecipeRule(OrderFakes.FURNACE.canonical(), 1, cells));
    }

    // ------------------------------------------------------------------
    // CraftWorkbenchPort.

    @Override
    public OpenResult open(InteractionTarget target, long openSeq) {
        if (target == null || !"vanilla.crafting_table".equals(target.expectedType())) {
            return new OpenResult(State.FAILED, "RTS-INT-005");
        }
        this.target = target;
        this.openSeq = openSeq;
        this.openAtTick = lastPollTick;
        this.openCount++;
        this.pending = null;
        this.provisional.clear();
        this.windowId = 7 + (openCount % 20);
        this.identity = new WindowIdentity(target.pos(), "vanilla.crafting_table", windowId, openSeq,
                SLOT_COUNT, "fake-layout-digest");
        if (failOpen) {
            state = State.FAILED;
            return new OpenResult(State.FAILED, "RTS-INT-001");
        }
        state = State.OPENING;
        if (failConfirm) {
            // Confirm failure is observed on the first poll.
            state = State.OPENING;
        }
        return new OpenResult(state, "");
    }

    @Override
    public State state() {
        return state;
    }

    @Override
    public State poll(long tick) {
        lastPollTick = Math.max(0L, tick);
        if (state == State.OPENING) {
            if (failConfirm) {
                if (lastPollTick - openAtTick >= openDelayTicks) {
                    state = State.FAILED;
                }
            } else if (lastPollTick - openAtTick >= openDelayTicks) {
                state = State.CONFIRMED;
                recomputeResult();
            }
        }
        if (state == State.CONFIRMED && pending != null
                && lastPollTick - pendingAtTick >= receiptDelayTicks) {
            ClickOp op = pending;
            pending = null;
            int accepted = apply(op);
            ClickReceipt receipt = accepted < 0
                    ? new ClickReceipt(op.opId(), ClickStatus.REJECTED, 0, identity,
                            observation(), "RTS-INT-008")
                    : new ClickReceipt(op.opId(), ClickStatus.ACCEPTED, accepted, identity,
                            observation(), null);
            receipts.put(op.opId(), receipt);
            provisional.remove(op.opId());
        }
        return state;
    }

    @Override
    public WindowSnapshot read() {
        if (identity == null) return null;
        List<WindowSlot> view = new ArrayList<>();
        for (int index = 0; index < SLOT_COUNT; index++) {
            Stack stack = slots[index];
            String token = stack == null ? "" : stack.token;
            int count = stack == null ? 0 : stack.count;
            view.add(new WindowSlot(index, role(index), token, count, MAX_STACK));
        }
        CursorView cursorView = cursor == null ? new CursorView("", 0)
                : new CursorView(cursor.token, cursor.count);
        Observation observation = observation();
        return new WindowSnapshot(identity, view, cursorView, state == State.CONFIRMED, observation);
    }

    @Override
    public ClickReceipt click(ClickOp op) {
        Objects.requireNonNull(op, "op");
        clicks.add(op);
        clickCount++;
        if (state != State.CONFIRMED || identity == null) {
            return storeFinal(op, ClickStatus.NOT_SENT, 0, "RTS-INT-007");
        }
        if (!op.expectedWindow().equals(identity)) {
            return storeFinal(op, ClickStatus.NOT_SENT, 0, "RTS-INT-005");
        }
        if (op.slot() < 0 || op.slot() >= SLOT_COUNT) {
            return storeFinal(op, ClickStatus.REJECTED, 0, "RTS-INT-005");
        }
        Stack current = slots[op.slot()];
        String currentToken = current == null ? "" : current.token;
        int currentCount = current == null ? 0 : current.count;
        String expectedToken = op.expectedItemToken() == null ? "" : op.expectedItemToken();
        if (currentCount != op.expectedCount() || !currentToken.equals(expectedToken)) {
            return storeFinal(op, ClickStatus.NOT_SENT, 0, "RTS-INT-007");
        }
        int validation = validate(op, current);
        if (validation < 0) {
            return storeFinal(op, ClickStatus.REJECTED, 0, "RTS-INT-008");
        }
        ClickStatus forced = scripted.pollFirst();
        if (forced != null && forced != ClickStatus.ACCEPTED) {
            int count = forced == ClickStatus.PARTIAL ? 1 : 0;
            // A scripted non-accepted outcome never changes the scene; the driver must stop.
            return storeFinal(op, forced, count, "RTS-INT-008");
        }
        if (receiptDelayTicks > 0) {
            pending = op;
            pendingAtTick = lastPollTick;
            provisional.add(op.opId());
            ClickReceipt provisionalReceipt = new ClickReceipt(op.opId(), ClickStatus.UNKNOWN, 0,
                    identity, observation(), "RTS-INT-009");
            receipts.put(op.opId(), provisionalReceipt);
            return provisionalReceipt;
        }
        if (swallowNextAccepted) {
            swallowNextAccepted = false;
            return storeFinal(op, ClickStatus.ACCEPTED, 1, null);
        }
        int accepted = apply(op);
        if (accepted < 0) {
            return storeFinal(op, ClickStatus.REJECTED, 0, "RTS-INT-008");
        }
        return storeFinal(op, ClickStatus.ACCEPTED, accepted, null);
    }

    @Override
    public ClickReceipt finalReceipt(String opId) {
        if (opId == null || provisional.contains(opId)) return null;
        return receipts.get(opId);
    }

    @Override
    public CloseReceipt close(CloseReason reason) {
        Objects.requireNonNull(reason, "reason");
        closeCount++;
        if (state == State.CLOSED) {
            return new CloseReceipt(sessionId(), CloseStatus.ALREADY_CLOSED, new CursorView("", 0),
                    observation(), null);
        }
        if (state != State.CONFIRMED) {
            return new CloseReceipt(sessionId(), CloseStatus.NOT_OWNED, cursorView(), observation(),
                    "RTS-INT-011");
        }
        if (cursor != null && cursor.count > 0) {
            return new CloseReceipt(sessionId(), CloseStatus.CURSOR_PENDING, cursorView(),
                    observation(), "RTS-INT-010");
        }
        state = State.CLOSED;
        return new CloseReceipt(sessionId(), CloseStatus.CLOSED, new CursorView("", 0), observation(),
                null);
    }

    @Override
    public void abortPending(String reason) {
        if (state == State.OPENING || state == State.CONFIRMED) {
            state = State.YIELDED;
            pending = null;
        }
    }

    @Override
    public boolean windowOpen() {
        return state == State.OPENING || state == State.CONFIRMED;
    }

    @Override
    public WindowIdentity identity() {
        return state == State.CONFIRMED ? identity : null;
    }

    @Override
    public String sessionId() {
        return identity == null ? "" : "fake-win-" + windowId + "-" + openSeq;
    }

    // ------------------------------------------------------------------
    // Minecraft-like click semantics.

    private int validate(ClickOp op, Stack current) {
        ClickKind kind = op.kind();
        int button = op.button();
        switch (kind) {
            case PICKUP -> {
                return current != null && current.count > 0 && (button == 0 || button == 1) ? 0 : -1;
            }
            case PLACE -> {
                if (cursor == null || cursor.count <= 0) return -1;
                if (button != 0 && button != 1) return -1;
                SlotRole role = role(op.slot());
                if (role != SlotRole.PLAYER && role != SlotRole.HOTBAR && role != SlotRole.CRAFT_IN
                        && role != SlotRole.NORMAL) {
                    return -1;
                }
                if (current != null) {
                    if (!cursor.token.equals(current.token) || current.count >= MAX_STACK) return -1;
                }
                return 0;
            }
            case QUICK_MOVE -> {
                return button == 0 && current != null && current.count > 0 ? 0 : -1;
            }
            case SWAP_HOTBAR -> {
                return button >= 0 && button <= 8 ? 0 : -1;
            }
            default -> {
                return -1;
            }
        }
    }

    /** Applies an accepted click; returns the accepted count, or -1 when the server would reject. */
    private int apply(ClickOp op) {
        int slot = op.slot();
        switch (op.kind()) {
            case PICKUP -> {
                Stack picked = slots[slot];
                if (picked == null || picked.count <= 0) return -1;
                int count = picked.count;
                Stack previousCursor = cursor;
                cursor = picked;
                slots[slot] = previousCursor;
                if (isGrid(slot)) recomputeResult();
                return count;
            }
            case PLACE -> {
                if (cursor == null || cursor.count <= 0) return -1;
                Stack target = slots[slot];
                if (target != null && (!cursor.token.equals(target.token) || target.count >= MAX_STACK)) {
                    return -1;
                }
                int moved;
                if (op.button() == 1) {
                    moved = 1;
                    if (target == null) slots[slot] = new Stack(cursor.token, 1);
                    else target.count += 1;
                } else {
                    if (target == null) {
                        moved = cursor.count;
                        slots[slot] = new Stack(cursor.token, moved);
                    } else {
                        int room = MAX_STACK - target.count;
                        if (room <= 0) return -1;
                        moved = Math.min(cursor.count, room);
                        target.count += moved;
                    }
                }
                cursor.count -= moved;
                if (cursor.count <= 0) cursor = null;
                if (isGrid(slot)) recomputeResult();
                return moved;
            }
            case QUICK_MOVE -> {
                Stack source = slots[slot];
                if (source == null || source.count <= 0) return -1;
                if (slot == 0) {
                    int moved = moveToInventory(source.token, source.count);
                    if (moved < 0) return -1;
                    consumeGrid();
                    recomputeResult();
                    return moved;
                }
                if (isGrid(slot)) {
                    int moved = moveToInventory(source.token, source.count);
                    if (moved < 0) return -1;
                    slots[slot] = null;
                    recomputeResult();
                    return moved;
                }
                return -1;
            }
            default -> {
                return -1;
            }
        }
    }

    private void consumeGrid() {
        for (int index = 1; index <= 9; index++) {
            Stack stack = slots[index];
            if (stack == null) continue;
            stack.count--;
            if (stack.count <= 0) slots[index] = null;
        }
    }

    private int moveToInventory(String token, int count) {
        if (count <= 0) return -1;
        if (capacityFor(token) < count) return -1;
        int remaining = count;
        for (int index = 10; index <= 45 && remaining > 0; index++) {
            Stack stack = slots[index];
            if (stack == null || !stack.token.equals(token) || stack.count >= MAX_STACK) continue;
            int moved = Math.min(remaining, MAX_STACK - stack.count);
            stack.count += moved;
            remaining -= moved;
        }
        for (int index = 10; index <= 45 && remaining > 0; index++) {
            if (slots[index] != null) continue;
            int moved = Math.min(remaining, MAX_STACK);
            slots[index] = new Stack(token, moved);
            remaining -= moved;
        }
        return remaining == 0 ? count : -1;
    }

    private int capacityFor(String token) {
        int free = 0;
        for (int index = 10; index <= 45; index++) {
            Stack stack = slots[index];
            if (stack == null) free += MAX_STACK;
            else if (stack.token.equals(token)) free += Math.max(0, MAX_STACK - stack.count);
        }
        return free;
    }

    private void recomputeResult() {
        boolean matches = true;
        for (int cell = 0; cell < 9; cell++) {
            Stack stack = slots[1 + cell];
            String required = rule.requiredCells().get(cell);
            if (required == null) {
                if (stack != null) matches = false;
            } else {
                if (stack == null || !required.equals(stack.token) || stack.count < 1) matches = false;
            }
        }
        slots[0] = matches ? new Stack(rule.outputToken(), rule.outputCount()) : null;
    }

    // ------------------------------------------------------------------
    // Test-only helpers.

    boolean addPlayer(ItemKey token, int count) {
        int moved = moveToInventory(token.canonical(), count);
        return moved == count;
    }

    boolean canAddPlayer(ItemKey token, int count) {
        return capacityFor(token.canonical()) >= count;
    }

    int playerCount(ItemKey token) {
        int total = 0;
        for (int index = 10; index <= 45; index++) {
            Stack stack = slots[index];
            if (stack != null && token.canonical().equals(stack.token)) total += stack.count;
        }
        return total;
    }

    int gridCount(ItemKey token) {
        int total = 0;
        for (int index = 1; index <= 9; index++) {
            Stack stack = slots[index];
            if (stack != null && token.canonical().equals(stack.token)) total += stack.count;
        }
        return total;
    }

    int gridStackCount() {
        int occupied = 0;
        for (int index = 1; index <= 9; index++) {
            if (slots[index] != null && slots[index].count > 0) occupied++;
        }
        return occupied;
    }

    int cursorCount() {
        return cursor == null ? 0 : cursor.count;
    }

    String cursorToken() {
        return cursor == null ? "" : cursor.token;
    }

    int playerStackCount() {
        int occupied = 0;
        for (int index = 10; index <= 45; index++) {
            if (slots[index] != null && slots[index].count > 0) occupied++;
        }
        return occupied;
    }

    void putPlayerStack(int slot, ItemKey token, int count) {
        if (slot < 10 || slot > 45) throw new IllegalArgumentException("player slot 10..45");
        slots[slot] = count <= 0 ? null : new Stack(token.canonical(), count);
    }

    void putGridStack(int cell, ItemKey token, int count) {
        if (cell < 0 || cell > 8) throw new IllegalArgumentException("grid cell 0..8");
        slots[1 + cell] = count <= 0 ? null : new Stack(token.canonical(), count);
    }

    void putResult(ItemKey token, int count) {
        slots[0] = count <= 0 ? null : new Stack(token.canonical(), count);
    }

    void setCursor(ItemKey token, int count) {
        cursor = count <= 0 ? null : new Stack(token.canonical(), count);
    }

    Map<ItemKey, Integer> playerCounts() {
        Map<String, Integer> byToken = new LinkedHashMap<>();
        for (int index = 10; index <= 45; index++) {
            Stack stack = slots[index];
            if (stack != null && stack.count > 0) byToken.merge(stack.token, stack.count, Integer::sum);
        }
        LinkedHashMap<ItemKey, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : byToken.entrySet()) {
            out.put(tokenOf(entry.getKey()), entry.getValue());
        }
        return out;
    }

    private static ItemKey tokenOf(String canonical) {
        // Tests only use simple item ids with meta 0 and empty NBT; decode that canonical form.
        // canonical = "i:<len>:<itemId>:<meta>:<nbtLen>:<nbt>"
        int first = canonical.indexOf(':', 2);
        if (first < 0) throw new IllegalArgumentException("bad canonical key: " + canonical);
        int len = Integer.parseInt(canonical.substring(2, first));
        String itemId = canonical.substring(first + 1, first + 1 + len);
        int metaStart = first + 1 + len + 1;
        int metaEnd = canonical.indexOf(':', metaStart);
        int meta = Integer.parseInt(canonical.substring(metaStart, metaEnd));
        int nbtLenStart = metaEnd + 1;
        int nbtLenEnd = canonical.indexOf(':', nbtLenStart);
        int nbtLen = Integer.parseInt(canonical.substring(nbtLenStart, nbtLenEnd));
        String nbt = canonical.substring(nbtLenEnd + 1, nbtLenEnd + 1 + nbtLen);
        return ItemKey.of(itemId, meta, nbt);
    }

    void script(ClickStatus... statuses) {
        for (ClickStatus status : statuses) scripted.addLast(status);
    }

    List<ClickOp> clicks() {
        return List.copyOf(clicks);
    }

    int clickCount() {
        return clickCount;
    }

    int openCount() {
        return openCount;
    }

    int closeCount() {
        return closeCount;
    }

    /** Simulates the player closing/replacing the window behind automation's back. */
    void forceLost() {
        state = State.FAILED;
    }

    /** Simulates the player/control taking the window (yielded). */
    void forceYielded() {
        state = State.YIELDED;
    }

    void setOpenDelayTicks(int ticks) {
        openDelayTicks = ticks;
    }

    void setReceiptDelayTicks(int ticks) {
        receiptDelayTicks = ticks;
    }

    // ------------------------------------------------------------------

    private Observation observation() {
        return new Observation(lastPollTick, 1L, "fake-workbench", Confidence.OBSERVED);
    }

    private CursorView cursorView() {
        return cursor == null ? new CursorView("", 0) : new CursorView(cursor.token, cursor.count);
    }

    private ClickReceipt storeFinal(ClickOp op, ClickStatus status, int accepted, String code) {
        ClickReceipt receipt = new ClickReceipt(op.opId(), status, accepted,
                identity == null ? new WindowIdentity(target == null ? OrderFakes.TABLE_POS : target.pos(),
                        "vanilla.crafting_table", 0, 0L, 0, "") : identity,
                observation(), code);
        receipts.put(op.opId(), receipt);
        provisional.remove(op.opId());
        return receipt;
    }

    private static boolean isGrid(int slot) {
        return slot >= 1 && slot <= 9;
    }

    private static SlotRole role(int index) {
        if (index == 0) return SlotRole.OUTPUT;
        if (index >= 1 && index <= 9) return SlotRole.CRAFT_IN;
        if (index >= 10 && index <= 36) return SlotRole.PLAYER;
        if (index >= 37 && index <= 45) return SlotRole.HOTBAR;
        return SlotRole.UNKNOWN;
    }
}
