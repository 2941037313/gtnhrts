package com.gtnhrts;

import com.gtnhrts.network.RtsNetwork;
import com.gtnhrts.world.WorldStation;
import com.rtsbuilding.rtsbuilding.network.RtsPayloadRegistrar;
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
 * Pure-Java architectural guard verifying that gtnhrts &amp; bundled rtsbuilding remain
 * 100% pure client-side (zero custom Forge server channels, zero server-world peeks in gameplay).
 */
class PureClientAndCacheTest {

    @Test
    void networkStubNeverRequiresServerSupport() {
        assertFalse(RtsNetwork.isServerStorageScanSupported(),
                "Pure client mode must never require or advertise a custom server storage scan channel");
        assertFalse(RtsNetwork.requestServerStorageScan(64));
        assertFalse(RtsNetwork.drainClientResponses());
        assertNotNull(WorldStation.AE2_WIRELESS_POS);

        // Pure-client RTSBuilding calls (e.g. BuilderScreen -> RtsCullingClientState) must safely no-op without server channel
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
                Paths.get("src/main/java/com/rtsbuilding/rtsbuilding/RtsbuildingMod.java")), StandardCharsets.UTF_8);
        assertTrue(rtsSrc.contains("acceptableRemoteVersions = \"*\""),
                "RtsbuildingMod must accept any remote server version");
        assertFalse(rtsSrc.contains("RtsPayloadRegistrar.register"),
                "RtsbuildingMod must not register custom server network channels");
        assertFalse(rtsSrc.contains("RtsBlocks.register"),
                "RtsbuildingMod must not register custom server blocks");
    }

    @Test
    void productionGameplayCodeHasZeroServerWorldPeeks() throws Exception {
        Path root = Paths.get("src/main/java/com/gtnhrts");
        String[] forbidden = {"DimensionManager", "WorldServer", "MinecraftServer", "EntityPlayerMP"};
        List<String> violations = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : (Iterable<Path>) walk.filter(f -> f.toString().endsWith(".java"))::iterator) {
                String norm = p.toString().replace('\\', '/');
                if (norm.contains("/dev/")) continue;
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
