# P146 legacy-cutover 阶段 handoff（未最终完成）

- 分支 pkg/P146-legacy-cutover，基 rewrite-v2@9b0182b1；清理累计删除1896+4=1900旧路径，保留 GtnhRtsMod.java、com.gtnhrts.forge/**、全部 rts 模块/rtsPureTest/rts测试/rtslang/META-INF及P144 test resources。
- 已完成：gradle.properties usesMixins=true(原值)、mixinsPackage=forge；build.gradle.kts main仅src/main/java、删旧exclude、无旧MixinConfigs(existing empty，仅rts动态glob)；mcmod.info仅gtnhrts保留credits；真实compileJava SUCCESS29s、compileTestJava SUCCESS1m8s；P016 ForgeShellSourceTest最小baseline仅GtnhRtsMod；SourceRulesTest旧main java>1000改为保留GtnhRtsMod/forge/rtsApi及旧legacy目录不存在显式断言；ASCII镜像定向ForgeShellSourceTest/SourceRulesTest/LanguageFragmentTest BUILD SUCCESSFUL2m2s。
- 未完成：ci.yml未更新；整树强制fresh r2Check删后精确读数未跑；handoff最终保留数/读数待补。release.yml旧路径失效=NEED_SHARED_CHANGE(P148/P149/P146)，未改。未打包/未merge/push。