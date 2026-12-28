package com.gtnhrts.rts.autocore.production.lp;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.plan.LpOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Pure .order model. Encoding is RTS-neutral, never a claim that LogisticsPipes can consume it. */
public record LpOrderFile(String orderId, String worldKey, String playerKey, String itemKey, int remaining,
        GridPos tablePos, long createdAtTick) {
    public LpOrderFile {
        requireText(orderId, "orderId", 128); requireText(worldKey, "worldKey", 128); requireText(playerKey, "playerKey", 128);
        requireText(itemKey, "itemKey", 512); Objects.requireNonNull(tablePos, "tablePos");
        if (remaining < 0) throw new IllegalArgumentException("remaining");
        if (createdAtTick < 0L) throw new IllegalArgumentException("createdAtTick");
    }
    private static void requireText(String value, String name, int max) {
        Objects.requireNonNull(value, name);
        if (value.isBlank() || value.length() > max) throw new IllegalArgumentException(name);
        for (int i = 0; i < value.length(); i++) if (Character.isISOControl(value.charAt(i))) throw new IllegalArgumentException(name);
    }
    public static LpOrderFile from(LpOrder order) {
        Objects.requireNonNull(order, "order");
        return new LpOrderFile(order.orderId(), order.worldKey(), order.playerKey(), order.itemKey(), order.remaining(), order.tablePos(), order.createdAtTick());
    }
    public boolean matches(LpOrder order) {
        return order != null && order.orderId().equals(orderId) && order.worldKey().equals(worldKey)
                && order.playerKey().equals(playerKey) && order.itemKey().equals(itemKey)
                && order.remaining() == remaining && order.tablePos().equals(tablePos) && order.createdAtTick() == createdAtTick;
    }
    private static String enc(String value) { return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8)); }
    private static String dec(String value) {
        byte[] bytes = Base64.getUrlDecoder().decode(value);
        return new String(bytes, StandardCharsets.UTF_8);
    }
    public String encode() {
        return "v1|" + enc(orderId) + "|" + enc(worldKey) + "|" + enc(playerKey) + "|" + enc(itemKey) + "|"
                + remaining + "|" + tablePos.x() + "," + tablePos.y() + "," + tablePos.z() + "|" + createdAtTick;
    }
    public static LpOrderFile parse(String text) {
        if (text == null) throw new IllegalArgumentException("order file missing");
        String[] parts = text.split("\\|", -1);
        if (parts.length != 8 || !parts[0].equals("v1")) throw new IllegalArgumentException("order file format");
        try {
            String orderId = dec(parts[1]), world = dec(parts[2]), player = dec(parts[3]), item = dec(parts[4]);
            int remaining = Integer.parseInt(parts[5]);
            String[] xyz = parts[6].split(",", -1);
            if (xyz.length != 3) throw new IllegalArgumentException("table position");
            GridPos pos = new GridPos(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2]));
            long created = Long.parseLong(parts[7]);
            return new LpOrderFile(orderId, world, player, item, remaining, pos, created);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("invalid order file", invalid);
        }
    }
}
