package com.gtnhrts.core;

import com.gtnhrts.core.ClientEventRegistrar.Bus;
import cpw.mods.fml.common.discovery.ASMDataTable;
import cpw.mods.fml.common.discovery.ContainerType;
import cpw.mods.fml.common.discovery.ModCandidate;
import cpw.mods.fml.common.discovery.asm.ASMModParser;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import net.minecraftforge.client.event.GuiOpenEvent;
import net.minecraftforge.event.entity.EntityJoinWorldEvent;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.ByteArrayInputStream;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class ClientEventRegistrarTest {
    public static class Hello {
        @SubscribeEvent public void hello(EntityJoinWorldEvent event) {}
    }

    public static class Shared {
        private static final Shared INSTANCE = new Shared();
        private Shared() {}
        public static Shared get() { return INSTANCE; }
        @SubscribeEvent public void tick(TickEvent.ClientTickEvent event) {}
        @SubscribeEvent public void connect(FMLNetworkEvent.ClientConnectedToServerEvent event) {}
        @SubscribeEvent public void gui(GuiOpenEvent event) {}
    }

    public static class BadSignature {
        @SubscribeEvent public static void invalid(GuiOpenEvent event) {}
    }

    @Test void discoversMethodsAndRegistersTheSameSingletonOncePerBus() throws Exception {
        File source = new File("gtnhrts.jar");
        ModCandidate mod = new ModCandidate(source, source, ContainerType.JAR);
        ASMDataTable table = new ASMDataTable();
        for (Class<?> type : List.of(Hello.class, Shared.class)) {
            // 无头环境没有 GTNH 对 Java 17 嵌套类的兼容补丁。只把测试监听方法的签名与注解
            // 写成旧版 Forge 能扫描的 Java 8 字节码，注册时仍实例化上面的真实测试类。
            ClassWriter writer = new ClassWriter(0);
            writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, Type.getInternalName(type), null, "java/lang/Object", null);
            for (java.lang.reflect.Method method : type.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(SubscribeEvent.class)) continue;
                MethodVisitor visitor = writer.visitMethod(Opcodes.ACC_PUBLIC, method.getName(),
                        Type.getMethodDescriptor(method), null, null);
                visitor.visitAnnotation(Type.getDescriptor(SubscribeEvent.class), true).visitEnd();
                visitor.visitCode();
                visitor.visitInsn(Opcodes.RETURN);
                visitor.visitMaxs(0, 2);
                visitor.visitEnd();
            }
            writer.visitEnd();
            new ASMModParser(new ByteArrayInputStream(writer.toByteArray())).sendToTable(table, mod);
        }
        for (String skip : List.of("com.gtnhrts.dev.Disabled", "com.gtnhrts.nei.RtsRecipeButtonHandler", "other.Listener")) {
            table.addASMData(mod, SubscribeEvent.class.getName(), skip, "callback", java.util.Map.of());
        }
        File other = new File("other.jar");
        table.addASMData(new ModCandidate(other, other, ContainerType.JAR), SubscribeEvent.class.getName(),
                "com.gtnhrts.OtherMod", "callback", java.util.Map.of());
        ClientEventRegistrar registrar = new ClientEventRegistrar();
        List<Object> fml = new ArrayList<>(), forge = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            registrar.discover(table, source);
            registrar.registerAll((bus, listener) -> (bus == Bus.FML ? fml : forge).add(listener));
        }
        assertEquals(List.of(Shared.get()), fml);
        assertEquals(2, forge.size());
        assertTrue(forge.stream().anyMatch(Hello.class::isInstance));
        assertTrue(forge.contains(Shared.get()));
    }

    @Test void routesOriginalClientListenersToTheirExistingBuses() throws Exception {
        // 只读方法签名，不调用会初始化游戏的构造器。
        for (String name : List.of("client.RtsKeyHandler", "execution.TaskManager", "oresim.OreSimManager",
                "core.ClientWarmupManager", "ai.AiAgentController")) {
            assertEquals(java.util.EnumSet.of(Bus.FML), routes(name), name);
        }
        for (String name : List.of("execution.HeadlessContainerHelper", "baritone.render.PathRenderer",
                "projection.ProjectionRenderer", "oresim.render.OreSimOverlayRenderer", "hud.RtsHudOverlay",
                "ui.screen.StandaloneQuantityPickerOverlay")) {
            assertEquals(java.util.EnumSet.of(Bus.FORGE), routes(name), name);
        }
        for (String name : List.of("client.AutoInputGuard", "features.thaumcraft.Tc4ResearchAutoController")) {
            assertEquals(java.util.EnumSet.allOf(Bus.class), routes(name), name);
        }
    }

    private java.util.EnumSet<Bus> routes(String name) throws Exception {
        return ClientEventRegistrar.busesFor(Class.forName("com.gtnhrts." + name, false, getClass().getClassLoader()));
    }

    @Test void rejectsStaticHandlersBeforeForgeBuildsItsInvoker() {
        assertThrows(IllegalArgumentException.class, () -> ClientEventRegistrar.busesFor(BadSignature.class));
    }
}
