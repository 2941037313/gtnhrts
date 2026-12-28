# P148 · 版本、更新清单、发布与回滚流水线 — 交接（实现候选）

- 状态：**候选实现；定向/编译/整树待回填**。分支 `pkg/P148-release-version` @ `.agents/worktrees/P148-release-version`，基线 `61720d10`（代码 e5635a03，138/144包，2879/0）；未push/未合main。**VERSION 未改，保持0.1.15.1；未打包/未安装/未递增版本/未打tag/未上传/未运行release**。
- 写集：§3 20源路径+handoff=21。无新增r2测试路径；不改package.ps1/build.gradle.kts/旧码/API/他包/P146文件。
- 实现：`Version`四段整数比较/严格解析/v前缀与三段补0；`VersionRange`半开；`UpdateManifest`严格HTTPS/64hex SHA/gtnhRange/字段/旧Gson兼容解析；`UpdatePolicy` default enabled=false/manual/ignored空/autoDownload恒false（true拒绝）；`UpdateState`七态；`UpdateCheckResult` offersUpdate仅AVAILABLE且有manifest；`UpdateService`注入Environment/Fetch，只读校验network/manifest/MC/GTNH/coreApi/ignored/available/upToDate，日检查每service实例最多一次，不下载；`httpsGet` JDK HttpClient仅HTTPS/超时/限64KiB/失败静默Fetch；内部reasonCode `RTS-UPD-001/002/004/006`仅为P148内部未冻结提议，不作外部冻结码表。
- main：`ForgeUpdateEnvironment`只读Loader/Minecraft版本事实；`UpdateCheckTrigger`手动/启动检查入口、无@Mod/@SubscribeEvent、不改R2Boot/UI；默认不自动下载；真实宿主/UI/P107/P115未接 NEED_SHARED_CHANGE。
- scripts/release三脚本与release.yml：静态/负向/干跑验证；需要P147/P150/P149证据文档存在、rtsPureTest/r2Test/test build/reobfJar、JAR mcmod.info校验、SHA/update.json同源；未真实tag/upload/build。
- 测试：待运行回填。Caveats：RTS-UPD-*内部未冻结；§3无r2测试→仅pure3+compile；Forge main仅编译；未实机/未发布/未打包/无reviewer；真实GitHub/回滚演练归P147/P149/P150。
