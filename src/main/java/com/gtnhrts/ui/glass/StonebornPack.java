package com.gtnhrts.ui.glass;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

/** 只读取玩家启用并且四张图集都生效的 STONEBORN 资源。 */
final class StonebornPack {
    private StonebornPack() {}

    /** STONEBORN 1.7.10 V2.1.1 的 UV 依赖这四张原图。高优先级包覆盖其中任意一张时整体回退。 */
    enum Sheet {
        WIDGETS("widgets", 6326, "f86bc548fdd5f7e897bffaa8f903390c70dbef7c5e95c89cfd7174de86d155c2"),
        DEMO("demo_background", 1316, "9154b127924e38485e74077f5c09f0f0056d22a072f4371fd18274f3c56e73b7"),
        INVENTORY("container/inventory", 10005, "dea42d5432ad965965a7b72810967fa398dd734bdc2f9d1627cab8cdde296cc1"),
        BEACON("container/beacon", 6209, "b6f3341153e9af21f8d892feb39353c909166dfcf06ef04e4274d36d017ac064");

        final String path;
        final int bytes;
        private final String digest;

        Sheet(String name, int bytes, String digest) {
            this.path = "textures/gui/" + name + ".png";
            this.bytes = bytes;
            this.digest = digest;
        }

        byte[] readVerified(InputStream stream) throws IOException {
            var raw = stream.readNBytes(bytes + 1);
            if (raw.length != bytes) return null;
            try {
                var hash = MessageDigest.getInstance("SHA-256").digest(raw);
                return digest.equals(HexFormat.of().formatHex(hash)) ? raw : null;
            } catch (NoSuchAlgorithmException ignored) {
                return null;
            }
        }
    }

    static boolean isCandidate(String name, String description) {
        return name != null && name.toLowerCase(Locale.ROOT).contains("stoneborn") && description != null
                && description.contains("Tolkien-inspired Dwarven-Fantasy UI overhaul");
    }

    static Map<SkinSprite, SkinSprite.Surface> materials(IResourceManager resources) {
        try {
            if (Minecraft.getMinecraft().getResourcePackRepository().getRepositoryEntries().stream()
                    .noneMatch(e -> isCandidate(e.getResourcePackName(), e.getTexturePackDescription()))) return Map.of();
            var surfaces = new EnumMap<SkinSprite, SkinSprite.Surface>(SkinSprite.class);
            for (var sheet : Sheet.values()) {
                byte[] bytes;
                try (var in = resources.getResource(new ResourceLocation("minecraft", sheet.path)).getInputStream()) {
                    bytes = sheet.readVerified(in);
                }
                if (bytes == null) return Map.of();
                var image = ImageIO.read(new ByteArrayInputStream(bytes));
                if (image == null || image.getWidth() != 256 || image.getHeight() != 256) return Map.of();
                var pixels = image.getRGB(0, 0, 256, 256, null, 0, 256);
                for (var sprite : SkinSprite.values()) {
                    if (sprite.sheet != sheet || sprite == SkinSprite.SELECTOR || sprite == SkinSprite.CHECK) continue;
                    var r = sprite.external;
                    // 保留青铜、铁板和原生凹槽的材质。避开按钮两侧雕花与窗沿。
                    surfaces.put(sprite, SkinSprite.Surface.from(pixels, 256,
                            r.x() + r.side(), r.y() + r.cap(), r.w() - r.side() * 2, r.h() - r.cap() * 2,
                            sprite == SkinSprite.WINDOW ? .55f : .72f));
                }
            }
            return surfaces;
        } catch (IOException | RuntimeException ignored) {
            return Map.of();
        }
    }
}
