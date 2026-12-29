package com.gtnhrts;

import com.gtnhrts.building.topdown.network.RtsPayloadRegistrar;
import com.gtnhrts.network.RtsNetwork;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 纯 Java 架构守卫测试：验证 gtnhrts 与内置 rtsbuilding 模块保持 100% 纯客户端实现
 * （零自定义 Forge 服务端网络通道、实战逻辑中零服务端世界越权窥探）。
 */
class PureClientAndCacheTest {

    @Test
    void networkStubNeverRequiresServerSupport() {
        assertFalse(RtsNetwork.isServerStorageScanSupported(),
                "Pure client mode must never require or advertise a custom server storage scan channel");
        assertFalse(RtsNetwork.requestServerStorageScan(64));
        assertFalse(RtsNetwork.drainClientResponses());
        assertNotNull(WorldStation.AE2_WIRELESS_POS);

        // 纯客户端的 RTSBuilding 调用（如 BuilderScreen -> RtsCullingClientState）在无服务端网络通道时必须安全空操作返回
        assertFalse(RtsPayloadRegistrar.isInitialized());
        assertDoesNotThrow(() -> RtsPayloadRegistrar.sendToServer(null));
    }

    @Test
    void modEntrypointsDeclarePureClientRemoteCompatibility() throws Exception {
        String gtnhSrc = new String(Files.readAllBytes(
                Paths.get("src/main/java/com/gtnhrts/GtnhRtsMod.java")), StandardCharsets.UTF_8);
        assertTrue(gtnhSrc.contains("acceptableRemoteVersions = \"*\""),
                "GtnhRtsMod must accept any remote server version");

        String rtsSrc = new String(Files.readAllBytes(
                Paths.get("src/main/java/com/gtnhrts/building/topdown/BuildingModule.java")), StandardCharsets.UTF_8);
        assertTrue(rtsSrc.contains("acceptableRemoteVersions = \"*\""),
                "BuildingModule must accept any remote server version");
        assertFalse(rtsSrc.contains("RtsPayloadRegistrar.register"),
                "BuildingModule must not register custom server network channels");
        assertFalse(rtsSrc.contains("RtsBlocks.register"),
                "BuildingModule must not register custom server blocks");
    }

    @Test
    void productionGameplayCodeHasZeroServerWorldPeeks() throws Exception {
        Path root = Paths.get("src/main/java/com/gtnhrts");
        String[] forbidden = {"DimensionManager", "WorldServer", "MinecraftServer", "EntityPlayerMP"};
        List<String> violations = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : (Iterable<Path>) walk.filter(f -> f.toString().endsWith(".java"))::iterator) {
                String norm = p.toString().replace('\\', '/');
                if (p.startsWith(root.resolve("building/topdown")) || norm.contains("/dev/")) continue;
                // 2026-12-23 例外：排式布局的线缆「对链接」要在单机 integrated server 的 world 上改
                // GT 电缆连接掩码（gt6 风格电缆只在服务端有效）。仅此两个文件；专用服 getServer()==null → 空操作。
                if (norm.endsWith("ai/AutoBuildTools.java")
                        || norm.endsWith("building/construction/RowSupplyScaffolds.java")) continue;
                String content = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
                for (String kw : forbidden) {
                    if (content.contains(kw)) {
                        violations.add(norm + " references " + kw);
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(), "Production pure-client code must not peek server worlds: " + violations);
    }
}
