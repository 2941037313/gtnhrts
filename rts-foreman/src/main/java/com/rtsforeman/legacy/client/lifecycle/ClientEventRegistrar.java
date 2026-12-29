package com.rtsforeman.legacy.client.lifecycle;

import com.rtsforeman.legacy.GtnhRtsMod;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.discovery.ASMDataTable;
import cpw.mods.fml.common.eventhandler.Event;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.common.MinecraftForge;

import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;

/**
 * 在 com.rtsforeman.legacy 下新建一个 public 类，写好监听方法即可。普通类提供 public 无参构造器，
 * 单例类提供 public static 本类类型 get()。示例见 RtsKeyHandler.onKeyInput。
 *
 * Forge 1.7.10 的事件总线按对象注册。我们只负责找到对象和总线，事件优先级、
 * 取消状态和方法调用仍交给 Forge 处理。
 */
public final class ClientEventRegistrar {
    enum Bus { FML, FORGE }

    // 同一个 JAR 有两个 Forge 入口，各自在原有的生命周期阶段注册自己的监听器。
    public enum Scope { COMMANDER, BUILDING }

    private static final String BUILDING = "com.rtsforeman.legacy.building.topdown.";
    private final Scope scope;

    public ClientEventRegistrar(Scope scope) {
        this.scope = scope;
    }

    private boolean accepts(String name) {
        if (scope == Scope.BUILDING) return name.startsWith(BUILDING + "client.");
        return name.startsWith("com.rtsforeman.legacy.") && !name.startsWith(BUILDING)
                && !name.startsWith("com.rtsforeman.legacy.dev.")
                // 工作流运行时由 TaskManager.onClientTick 手动注册（热部署时这个类不在启动扫描里）。
                && !name.equals("com.rtsforeman.legacy.workflow.WorkflowRuntime")
                && !name.equals("com.rtsforeman.legacy.compat.nei.RtsRecipeButtonHandler");
    }

    // 旧版同优先级的 Tick 和世界绘制回调依赖登记顺序。新类无需写进这里，默认按完整类名排序。
    private static final List<String> LEGACY_ORDER = Arrays.asList(
            "TaskManager", "MiningManager", "ClientWarmupManager", "Tc4ResearchAutoController", "AiAgentController",
            "ProjectionRenderer", "MiningOverlayRenderer");

    private static int order(String name) {
        int index = LEGACY_ORDER.indexOf(name.substring(name.lastIndexOf('.') + 1));
        return index < 0 ? Integer.MAX_VALUE : index;
    }

    private final Set<String> discovered = new TreeSet<>(
            Comparator.comparingInt(ClientEventRegistrar::order).thenComparing(Comparator.naturalOrder()));
    private final Set<String> registered = new HashSet<>();

    /** preInit 阶段只收集类名，不提前创建界面、任务管理器等对象。 */
    public void discover(ASMDataTable table, File source) {
        for (ASMDataTable.ASMData entry : table.getAll(SubscribeEvent.class.getName())) {
            String name = entry.getClassName();
            if (accepts(name) && source.equals(entry.getCandidate().getModContainer())) discovered.add(name);
        }
    }

    /** 在所属模块的初始化阶段注册。一个类有多个监听方法时，只创建一个对象，每条需要的总线只登记一次。 */
    public void registerAll() {
        if (discovered.isEmpty()) throw new IllegalStateException("未发现 GTNH RTS 客户端事件，请检查 Forge 注解索引");
        registerAll((bus, listener) -> {
            if (bus == Bus.FML) FMLCommonHandler.instance().bus().register(listener);
            else MinecraftForge.EVENT_BUS.register(listener);
        });
        GtnhRtsMod.LOG.info("GTNH RTS {} 已自动注册 {} 个客户端监听类", scope, registered.size());
    }

    void registerAll(BiConsumer<Bus, Object> register) {
        for (String name : discovered) {
            if (registered.contains(name)) continue;
            try {
                Class<?> type = Class.forName(name, false, ClientEventRegistrar.class.getClassLoader());
                EnumSet<Bus> buses = busesFor(type);
                if (buses.isEmpty()) continue;
                Object listener = instanceOf(type);
                for (Bus bus : buses) register.accept(bus, listener);
                registered.add(name);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                throw new IllegalStateException("客户端事件注册失败，请检查 " + name, e);
            }
        }
    }

    static EnumSet<Bus> busesFor(Class<?> type) {
        EnumSet<Bus> buses = EnumSet.noneOf(Bus.class);
        for (Method method : type.getDeclaredMethods()) {
            if (method.isSynthetic() || !method.isAnnotationPresent(SubscribeEvent.class)) continue;
            Class<?>[] args = method.getParameterTypes();
            if (!Modifier.isPublic(type.getModifiers()) || !Modifier.isPublic(method.getModifiers())
                    || Modifier.isStatic(method.getModifiers()) || method.getReturnType() != void.class
                    || args.length != 1 || !Event.class.isAssignableFrom(args[0])) {
                throw new IllegalArgumentException("请在 public 类里写 public void 方法，只接收一个事件参数，不能加 static。请检查 " + method);
            }
            // Tick、按键和网络连接由 FML 派发。普通界面、玩家和渲染事件由 Forge 派发。
            String event = args[0].getName();
            buses.add(event.startsWith("cpw.mods.fml.common.gameevent.")
                    || event.startsWith("cpw.mods.fml.common.network.") ? Bus.FML : Bus.FORGE);
        }
        return buses;
    }

    private static Object instanceOf(Class<?> type) throws ReflectiveOperationException {
        try {
            Method get = type.getMethod("get");
            if (Modifier.isStatic(get.getModifiers()) && type.isAssignableFrom(get.getReturnType())) {
                Object singleton = get.invoke(null);
                if (singleton == null) throw new IllegalStateException(type.getName() + ".get() 返回了 null");
                return singleton;
            }
        } catch (NoSuchMethodException ignored) {
            // 普通监听类没有 get()，由注册器创建实例。
        }
        return type.getConstructor().newInstance();
    }
}
