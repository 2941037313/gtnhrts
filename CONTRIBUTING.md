# 贡献指南 / Contributing to GTNH RTS Commander

感谢你参与 **GTNH RTS Commander (`gtnhrts`)** 的 Bug 修复与功能改进！

## 开发环境要求

- **JDK 17**（项目配置 `forceToolchainVersion = 17` 与 Java 17 源码兼容性）
- 构建与运行全部回归测试：

```bash
./gradlew test build --no-daemon
```

> **Windows 中文路径提示**：[addon.gradle](addon.gradle) 已包含非 ASCII 路径临时 staging 处理，可直接在包含中文的目录运行 `.\gradlew.bat test build --no-daemon`。

---

## 提交 PR 前的硬性约束（CI 也会检查）

1. **严格纯客户端架构**
   - `src/main/java`（除独立开发工具目录 `dev/` 及兼容性桥接外）**禁止**引入 `net.minecraft.server`、`EntityPlayerMP` 或 `WorldServer`。
   - 所有容器/机器/世界操作必须走客户端公开交互通道或安全只读状态检测。
2. **无头单元测试（Headless JUnit 5）**
   - `src/test/java` 下的单元测试**禁止**直接 `import net.minecraft.*` 或 `org.lwjgl.*`，纯算法/状态机逻辑应抽离为纯 Java 静态策略类以便无头单测覆盖。
   - 修复 Bug 时，建议在 [BugBatch1FixesTest.java](src/test/java/com/gtnhrts/BugBatch1FixesTest.java) 或对应测试类补充回归测试。
3. **中英双语本地化键一致**
   - `src/main/resources/assets/gtnhrts/lang/en_US.lang` 与 `zh_CN.lang` 必须保持键名完全对称（UTF-8 编码），避免缺失键导致界面显示原始 key。
4. **Mixin 与第三方模组兼容**
   - `Minecraft`、`GuiScreen`、`ItemRenderer` 等核心 Mixin 需兼容 Angelica（含 Iris/SDLGPU）、Backhand、NEI、BogoSorter 与 lwjgl3ify。

---

## 提交流程

1. Fork 本仓库并从 `main` 创建修复分支（如 `fix/partbuilder-consume-race` 或 `fix/3d-projection-preview`）。
2. 完成修改与单元测试后，在本地运行 `./gradlew test build --no-daemon` 确认零报错。
3. 如涉及游戏内行为修改，建议在 GTNH 2.9.0 存档中实机复测并附上日志/截图说明。
4. 按 PR 模板填写改动原因、测试验证方式并提交 Pull Request。
