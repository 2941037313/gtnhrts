# 指挥官主题接入

在 **设置 → 外观 → 主题** 切换风格。切换只改变指挥官界面，不会下载资源包或改动 Minecraft 的资源包列表。已有配色继续按原主题 ID 保存。

| 风格 | 配置 ID | 控件与图标 |
| --- | --- | --- |
| STONEBORN | `trm-dark` | 深铁面板和铜金像素图标。可选用下方的原包贴图。 |
| CozyUI+ | `trm-light` | 内置 [CozyUI+ v1.11](https://modrinth.com/version/rHjmKyke) 的控件、图集和图标，包含 Fluent Emoji。 |

两套风格共用 [CozyGlyphs](../src/main/java/com/gtnhrts/ui/glass/CozyGlyphs.java) 读取的 CozyUI+ 字形。中文、英文、正文数字和数量单位沿用原包的字形表，格子数字使用原包为 Overflowing Bars 绘制的 `tiny_numbers.png`。[SlotBadge](../src/main/java/com/gtnhrts/ui/screen/SlotBadge.java) 将数量和阴影对齐到格子右下角。字形表未覆盖的字符保留系统字体和游戏 Unicode 字库回退。

## 启用 STONEBORN 原包

玩家可自行下载 [STONEBORN 1.7.10 V2.1.1](https://www.curseforge.com/minecraft/texture-packs/stoneborn/files/3457771)，将原 ZIP 放入客户端的 `resourcepacks` 并在游戏里启用。保留文件名里的 `STONEBORN`，让它优先于其他覆盖相同 GUI 贴图的包。游戏本身也会应用这个资源包。

[StonebornPack](../src/main/java/com/gtnhrts/ui/glass/StonebornPack.java) 检查已启用包的名称、描述和实际生效的四张图集。窗口、按钮、背包和信标图集均匹配时，设置显示「原包生效」。缺图、版本不符或有其他包覆盖时，整套控件回退到 [SkinSprite](../src/main/java/com/gtnhrts/ui/glass/SkinSprite.java) 绘制的「内置风格」。资源重载后重新检测。模组不分发 STONEBORN 原图。

## 接入下一套风格

1. **确认来源与授权。** 先核对版本和许可。允许随模组分发的素材放在独立目录，保留作者、许可、原始路径和 SHA-256，参见 [CozyUI+ 清单](../src/main/resources/META-INF/licenses/cozyui/SOURCES.tsv) 与[许可说明](../src/main/resources/META-INF/licenses/cozyui/NOTICE.md)。仅供玩家自行启用的素材沿用外部检测和内置回退流程。
2. **注册风格和配色。** 在 [RtsTheme](../src/main/java/com/gtnhrts/ui/theme/RtsTheme.java) 扩展 `UiStyle`，用显式指定风格的 `ThemeDef` 和新 ID 追加到 `THEMES`。补齐 [UiTone](../src/uiKit/java/com/gtnhrts/ui/kit/theme/UiTone.java) 的颜色映射。设置从 `RtsTheme.all()` 读取列表。若需独立的 ModularUI2 配色，同时更新 [themes.json](../src/main/resources/assets/gtnhrts/themes.json)、`CommanderSkin.themeId()` 和 `NameplateTokens` 的资源选择。
3. **接入贴图和图标。** 在 [CommanderSkin](../src/main/java/com/gtnhrts/ui/glass/CommanderSkin.java)、`RtsIcons`、`RtsPixelIcons`、`RtsBadges` 和预热逻辑中检查现有的 `isStoneborn()` 分支，按 `RtsTheme.style()` 显式分派新风格。优先复用该包原图，缺少的图案按同一像素尺寸、轮廓和色板补齐。保留共用的字形与数量绘制入口。

## 验收

- 扩充 `PackThemeTest` 的 ID、配色、切换与自定义色断言。参照 `CozyTexturesTest`、`CozyIconsTest`、`ForgeIconsTest` 和 `StonebornPackTest` 检查取图边界、图标覆盖和回退。运行 `./gradlew test`，Windows 使用 `.\gradlew.bat test`。
- 按[开发指南](../DEVELOPMENT.md#界面和测试)运行 `ui_e2e`。比较库存、样板、合成树、设置和 NEI 入口，检查中英文、数量与单位在宽松、标准、紧凑三档下的对齐和遮挡。
- 切换后再切回，确认按钮、徽章和空状态图标同步更新。对外部资源包分别验证已启用、未启用、图集被覆盖和资源重载后的显示。
