# 指挥官主题接入

在 **设置 → 外观 → 主题** 切换风格。切换只改变指挥官界面，不会下载资源包或改动 Minecraft 的资源包列表。默认使用 **经典暗色**。已有配色继续按原主题 ID 保存。

从旧版升级时，使用 STONEBORN 且没有保存该主题自定义颜色的玩家会切换到经典暗色。此处理只执行一次。之后可以选回 STONEBORN，重新进入游戏时仍会记住该选择。CozyUI+ 和已保存的自定义配色不受影响。

| 风格 | 配置 ID | 控件与图标 |
| --- | --- | --- |
| 经典暗色 | `classic-dark` | 原版蓝灰面板和冰蓝强调色。 |
| STONEBORN | `trm-dark` | 深铁面板和铜金线条图标。可选用下方的原包贴图。 |
| CozyUI+ | `trm-light` | 从内置的 [CozyUI+ v1.11](https://modrinth.com/version/rHjmKyke) 面板、按钮和标签取材，使用浅灰与淡紫配色。 |
| 晴空 | `trm-clear` | 浅灰底、白色圆角面板和蓝色选中标记。顶部的明暗按钮可以快速切换。 |

四套风格共用 [LineIcons](../src/main/java/com/gtnhrts/ui/glass/LineIcons.java) 绘制的线条图标。左侧分类、顶部工具栏、底部任务栏、空状态和 NEI 选方按钮按界面比例选择图集大小。图标颜色跟随当前主题和按钮状态。

四套风格共用 [CozyGlyphs](../src/main/java/com/gtnhrts/ui/glass/CozyGlyphs.java) 读取的 CozyUI+ 字形。中文、英文、正文数字和数量单位沿用原包的字形表，格子数字使用原包为 Overflowing Bars 绘制的 `tiny_numbers.png`。[SlotBadge](../src/main/java/com/gtnhrts/ui/screen/SlotBadge.java) 将数量和阴影对齐到格子右下角。字形表未覆盖的字符保留系统字体和游戏 Unicode 字库回退。

## 启用 STONEBORN 原包

玩家可自行下载 [STONEBORN 1.7.10 V2.1.1](https://www.curseforge.com/minecraft/texture-packs/stoneborn/files/3457771)，将原 ZIP 放入客户端的 `resourcepacks` 并在游戏里启用。保留文件名里的 `STONEBORN`，让它优先于其他覆盖相同 GUI 贴图的包。游戏本身也会应用这个资源包。

[StonebornPack](../src/main/java/com/gtnhrts/ui/glass/StonebornPack.java) 检查已启用包的名称、描述和实际生效的四张图集。窗口、按钮、背包和信标图集均匹配时，设置显示「原包生效」。缺图、版本不符或有其他包覆盖时，整套控件回退到 [SkinSprite](../src/main/java/com/gtnhrts/ui/glass/SkinSprite.java) 绘制的「内置风格」。资源重载后重新检测。模组不分发 STONEBORN 原图。

## 接入下一套风格

1. **确认来源与授权。** 先核对版本和许可。允许随模组分发的素材放在独立目录，保留作者、许可、原始路径和 SHA-256，参见 [CozyUI+ 清单](../src/main/resources/META-INF/licenses/cozyui/SOURCES.tsv) 与[许可说明](../src/main/resources/META-INF/licenses/cozyui/NOTICE.md)。仅供玩家自行启用的素材沿用外部检测和内置回退流程。
2. **注册风格和配色。** 在 [RtsTheme](../src/main/java/com/gtnhrts/ui/theme/RtsTheme.java) 扩展 `UiStyle`，用新 ID 和对应的 ModularUI 主题 ID 注册 `ThemeDef`。同步更新 `RtsConfig.knownTheme`、[themes.json](../src/main/resources/assets/gtnhrts/themes.json)、`NameplateTokens` 和 [UiTone](../src/uiKit/java/com/gtnhrts/ui/kit/theme/UiTone.java)。设置从 `RtsTheme.all()` 读取列表，保留已发布的 ID 和已保存的配色。
3. **复用图集。** 在 `SkinSprite.Finish` 指定面板、压边、槽位和标签的颜色，在 [SkinAtlas](../src/main/java/com/gtnhrts/ui/glass/SkinAtlas.java) 接入原图。选取不含边框的区域，生成 `Surface` 供共用图块取样。缺图时仍使用该主题的底色。批量库存格和单个槽位共用 `SLOT`，选中标记与勾号由共用模板绘制。
4. **检查状态。** 在 [LineIcons](../src/main/java/com/gtnhrts/ui/glass/LineIcons.java) 中用 24 单位画布定义图形，检查常用缩放下的线宽以及启用、悬停、选中、禁用和警告时的对比度。字形与数量仍走共用入口。

## 验收

- 运行 `./gradlew test`，Windows 使用 `.\gradlew.bat test`。检查 `ThemeMigrationTest`、`PackThemeTest`、`CozyTexturesTest`、`LineIconsTest`、`ForgeIconsTest` 和 `StonebornPackTest` 中的迁移、配色、图块边界、图标覆盖和回退。
- 按[开发指南](../DEVELOPMENT.md#界面和测试)运行 `ui_themes_e2e` 检查总览、库存、样板、设置和实时切换。再运行 `ui_e2e` 检查合成树、设置和 NEI 入口。核对中英文、数量、单位与点击位置。
- 在宽屏和窄屏各切换一轮，确认按钮、徽章和空状态图标同步更新。外部资源包分别验证已启用、未启用、图集被覆盖和资源重载。
