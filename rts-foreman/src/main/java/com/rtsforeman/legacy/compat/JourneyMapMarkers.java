package com.rtsforeman.legacy.compat;

import java.awt.Color;
import java.util.Collection;
import java.util.function.IntBinaryOperator;

import static com.rtsforeman.legacy.client.RtsI18n.zhEn;

/** JourneyMap 5.2 的公开 API 只能读取和删除航点，保存使用可选的客户端 WaypointStore。 */
public final class JourneyMapMarkers {
    private JourneyMapMarkers() {}

    private static final String PENDING = "RTS ~ ";
    private static final int PLACEHOLDER = 64;

    // JourneyMap 的航点 ID 只含名称和 XYZ，非主世界加上维度，兼容既有主世界航点。
    static String waypointName(int dimension, String label, boolean pending) {
        String scope = dimension == 0 ? "" : " [DIM " + dimension + "]";
        return (pending ? PENDING + (label.startsWith("? ") ? label.substring(2) : label) : "RTS " + label) + scope;
    }

    // 仅校准 RTS 写入且仍保留临时标识的航点。每次最多写一处，高度校准后停止轮询。
    public static boolean resolveSurfaces(int dimId, IntBinaryOperator surface) {
        try {
            Class<?> storeType = Class.forName("journeymap.client.waypoint.WaypointStore");
            Object store = storeType.getMethod("instance").invoke(null);
            if (store == null || !Boolean.TRUE.equals(storeType.getMethod("hasLoaded").invoke(store))) return true;
            Class<?> waypoint = Class.forName("journeymap.client.model.Waypoint");
            var getName = waypoint.getMethod("getName");
            var all = (Collection<?>) storeType.getMethod("getAll").invoke(store);
            boolean pending = false;
            for (Object old : all) {
                String name = (String) getName.invoke(old);
                if (name == null || !name.startsWith(PENDING)
                        || (int) waypoint.getMethod("getY").invoke(old) != PLACEHOLDER
                        || !(boolean) waypoint.getMethod("isInDimension", int.class).invoke(old, dimId)
                        || (boolean) waypoint.getMethod("isReadOnly").invoke(old)) continue;
                pending = true;
                int x = (int) waypoint.getMethod("getX").invoke(old);
                int z = (int) waypoint.getMethod("getZ").invoke(old);
                int y = surface.applyAsInt(x, z);
                if (y <= 0 || y > 255) continue;

                // JourneyMap 的 ID 包含名称和 XYZ。先确认新航点已落盘，再移除原占位。
                Object updated = waypoint.getConstructor(waypoint).newInstance(old);
                waypoint.getMethod("setName", String.class).invoke(updated, "RTS ? " + name.substring(PENDING.length()));
                waypoint.getMethod("setLocation", int.class, int.class, int.class, int.class).invoke(updated, x, y, z, dimId);
                var getId = waypoint.getMethod("getId");
                Object id = getId.invoke(updated);
                boolean exists = false;
                for (Object existing : all) {
                    if (id.equals(getId.invoke(existing))) {
                        updated = existing;
                        exists = true;
                        break;
                    }
                }
                if (!exists) {
                    waypoint.getMethod("setDirty", boolean.class).invoke(updated, true);
                    storeType.getMethod("save", waypoint).invoke(store, updated);
                }
                if (!(boolean) waypoint.getMethod("isDirty").invoke(updated))
                    storeType.getMethod("remove", waypoint).invoke(store, old);
                return true;
            }
            return pending;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            return false;
        }
    }

    public static String save(int dimId, String label, int x, int y, int z, int color) {
        try {
            Class<?> storeType = Class.forName("journeymap.client.waypoint.WaypointStore");
            Object store = storeType.getMethod("instance").invoke(null);
            if (store == null || !Boolean.TRUE.equals(storeType.getMethod("hasLoaded").invoke(store)))
                return zhEn("JourneyMap 尚未载入航点", "JourneyMap is not ready");
            Class<?> waypoint = Class.forName("journeymap.client.model.Waypoint");
            Class<?> type = Class.forName("journeymap.client.model.Waypoint$Type");
            boolean pending = y < 0;
            String name = waypointName(dimId, label, pending);
            if (pending) y = PLACEHOLDER;
            // 同一列可以有不同高度的目标，只跳过完全相同的航点。
            var getName = waypoint.getMethod("getName");
            var getX = waypoint.getMethod("getX");
            var getY = waypoint.getMethod("getY");
            var getZ = waypoint.getMethod("getZ");
            var dimension = waypoint.getMethod("isInDimension", int.class);
            for (Object other : (Collection<?>) storeType.getMethod("getAll").invoke(store)) {
                if ((int) getX.invoke(other) != x || (int) getZ.invoke(other) != z || !(boolean) dimension.invoke(other, dimId)) continue;
                String existing = (String) getName.invoke(other);
                if ((name.equals(existing) && (int) getY.invoke(other) == y) || (pending && waypointName(dimId, label, false).equals(existing)))
                    return zhEn("JourneyMap 已有该航点", "Already saved in JourneyMap");
            }
            Object point = waypoint.getConstructor(String.class, int.class, int.class, int.class,
                    Color.class, type, Integer.class).newInstance(name, x, y, z, new Color(color), type.getField("Normal").get(null), dimId);
            waypoint.getMethod("updateId").invoke(point);
            waypoint.getMethod("setDirty", boolean.class).invoke(point, true);
            storeType.getMethod("save", waypoint).invoke(store, point);
            if ((boolean) waypoint.getMethod("isDirty").invoke(point))
                return zhEn("航点已加入，但未能写入磁盘", "Waypoint added but not saved to disk");
            if (pending) return zhEn("已保存航点，靠近后自动校准地表高度", "Saved. Surface height updates on approach.");
            return zhEn("已保存到 JourneyMap · ", "Saved to JourneyMap · ") + label + " · Y " + y;
        } catch (ClassNotFoundException missing) {
            return zhEn("未安装 JourneyMap，可用图钉在世界中标记", "JourneyMap missing. Use the world pin instead.");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            return zhEn("无法保存 JourneyMap 航点，可改用世界标记", "JourneyMap save failed. Try a world pin.");
        }
    }
}
