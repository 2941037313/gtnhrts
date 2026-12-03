## 改动说明 / Summary

- 简要说明本次 PR 修复了什么 Bug 或新增了什么功能：
- 关联 Issue（例如 `Fixes #12`）：

## 验证方式 / Verification

- [ ] 已在本地运行 `./gradlew test build --no-daemon`（全部通过）
- [ ] 如修复核心逻辑，已在 `src/test/java` 补充无头 JUnit 5 回归测试
- [ ] 已检查无 `net.minecraft.server` / `EntityPlayerMP` / `WorldServer` 服务端依赖引入
- [ ] 若新增文本/UI Key，已同步更新 `en_US.lang` 与 `zh_CN.lang`
- [ ] （可选）已在 GTNH 2.9.0 实机测试并确认 `fml-client-latest.log` 无新增异常
