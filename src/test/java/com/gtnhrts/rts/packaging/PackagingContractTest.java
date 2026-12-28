package com.gtnhrts.rts.packaging;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * P149 static contract tests only: no Gradle packaging task, no install script, no VERSION write,
 * no player directory, no game launch. Runtime script behavior is covered by the P149 mock-JAR
 * verify-jar checks; real packaging/install/rollback remains blocked on P146/controlled release.
 */
final class PackagingContractTest {
    private static String read(String relative) {
        try {
            return Files.readString(Path.of(relative), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException failure) {
            throw new IllegalStateException("missing packaging file " + relative, failure);
        }
    }

    @Test
    void packageScriptReadsVersionAndHasNoHardcodedOldSeriesOrAutomaticInstall() {
        String script = read("package.ps1");
        assertFalse(script.contains("0.1.8"), "old hardcoded series must stay removed");
        assertFalse(script.contains("0.2.0.0"), "no release version may be hardcoded in the packaging script");
        for (String needle : new String[]{"param(", "$Series", "$RtsPackageVersion", "$ReleaseTag", "-NoVersionBump",
                "-DryRun", "VERSION", "docs/releases/v$version.md", "reobfJar", "verify-jar.ps1", ".sha256",
                "ReleaseTag", "missing", "Write-Atomic"}) {
            assertTrue(script.contains(needle) || script.contains(needle.replace("-", "$")),
                    "package.ps1 missing " + needle);
        }
        assertFalse(script.contains("install-r2.ps1"), "package.ps1 must never auto-install");
        assertFalse(script.contains("rtsPureTest") || script.contains("r2Test") || script.contains(" --tests "),
                "package.ps1 must not rerun test suites; CI/P148 own those gates");
        assertFalse(script.contains("Get-Content -LiteralPath $versionFile -Raw).Trim()\n        # hardcoded"));
    }

    @Test
    void versionBumpHappensOnlyAfterVerifiedJarAndSiblingSha() {
        String script = read("package.ps1");
        int verify = script.indexOf("verify-jar.ps1");
        int sha = script.indexOf(".sha256");
        int bump = script.lastIndexOf("Get-NextRevisionVersion");
        assertTrue(verify >= 0 && sha > verify && bump > sha, "verify -> sha256 -> VERSION bump order");
        assertTrue(script.contains("if (-not $NoVersionBump)"), "bump is guarded by -NoVersionBump");
        assertTrue(script.contains("Get-ChildItem") && script.contains("$candidates.Count -ne 1"),
                "must require one unique candidate JAR and reject ambiguity");
        assertTrue(script.contains("ConvertTo-FourPartVersion"), "four-part VERSION validation");
        assertTrue(script.contains("revision") || script.contains("Get-NextRevisionVersion"), "bump fourth part");
    }

    @Test
    void verifyJarCoversModIdVersionClassesMixinsAndSha() {
        String script = read("scripts/verify-jar.ps1");
        for (String needle : new String[]{"mcmod.info", "modList", "gtnhrts", "com/gtnhrts/rts/",
                "com/gtnhrts/forge/", "MixinConfigs", "mixins\\.gtnhrts\\.rts\\.", "Get-FileHash", "SHA256",
                "legacy", "GtnhRtsMod.class"}) {
            assertTrue(script.contains(needle), "verify-jar.ps1 missing check token " + needle);
        }
        assertTrue(script.contains("modList.Count -ne 1"), "mcmod.info must expose exactly one mod entry");
        assertTrue(script.contains("version must be four-part"), "version validation must be explicit");
    }

    @Test
    void installScriptIsExplicitGuardedAndNeverKillsOrTouchesSaves() {
        String script = read("scripts/install-r2.ps1");
        for (String needle : new String[]{"-Instance", "-Jar", "ExpectedSha256", "DryRun",
                "Get-CimInstance", "java.exe", "javaw.exe", "WaitForExitSeconds", "Start-Sleep",
                "Move-Item", "Copy-Item", "Get-FileHash", "backup-manifest.txt", "gtnhrts", "rtsbuilding",
                "remove", "Remove-Item"}) {
            String lowerScript = script.toLowerCase();
            assertTrue(lowerScript.contains(needle.toLowerCase()) || script.contains(needle),
                    "install-r2.ps1 missing " + needle);
        }
        assertFalse(script.contains("Stop-Process") || script.contains("taskkill") || script.contains("Kill("),
                "installer must never kill Java processes");
        assertFalse(script.contains("config/gtnhrts") || script.contains("config\\gtnhrts")
                        || script.contains("rtsbuilding-blueprints") || script.contains("saves"),
                "installer must not mutate/delete player data or saves");
        assertTrue(script.contains("BackupRoot must be outside the mods directory"));
    }

    @Test
    void packageEntryAndVerifyDoNotBecomeInstallOrTestRunners() {
        String packageScript = read("package.ps1");
        String packageR2 = read("scripts/package-r2.ps1");
        String workflow = read(".github/workflows/release.yml");
        assertFalse(packageScript.contains("install-r2.ps1"));
        assertFalse(packageR2.contains("install-r2.ps1"));
        assertFalse(workflow.contains("install-r2.ps1"), "release workflow must never install into a player");
        assertFalse(packageR2.contains("Set-Content -LiteralPath (Join-Path $root 'VERSION')"));
        assertTrue(packageR2.contains("-Version") && packageR2.contains("verify-jar.ps1")
                && packageR2.contains(".sha256") && packageR2.contains("DryRun"));
        assertTrue(packageR2.contains("ValidateSet('jar', 'reobfJar')"));
    }

    @Test
    void operationsDocsGiveRunbookAndKeepHonestNotExecutedStatus() {
        String install = read("docs/r2/operations/install-uninstall-rollback.md");
        String backup = read("docs/r2/operations/backup-and-restore.md");
        String checklist = read("docs/r2/operations/release-checklist.md");
        for (String term : new String[]{"install-r2.ps1", "verify-jar.ps1", "SHA-256", "Java", "mods",
                "备份", "卸载", "回退", "P147", "S18", "NOT_RUN", "未执行", "不杀"}) {
            assertTrue(install.contains(term), "install-uninstall-rollback.md missing " + term);
        }
        for (String term : new String[]{"SecretStore", "config/gtnhrts", "r2", "backup-manifest.txt",
                "不覆盖", "权限"}) {
            assertTrue(backup.contains(term), "backup-and-restore.md missing " + term);
        }
        for (String term : new String[]{"DONE_WITH_CAVEAT", "BLOCKED", "package.ps1", "package-r2.ps1",
                "install-r2.ps1", "verify-jar.ps1", "P146", "P147", "P148", "P150", "VERSION", "NoVersionBump",
                "DryRun", "未运行", "NOT_RUN", "未执行"}) {
            assertTrue(checklist.contains(term), "release-checklist.md missing " + term);
        }
        assertFalse(checklist.contains("演练通过") || checklist.contains("已实机通过"),
                "handoff must not claim unperformed package/install/rollback passed");
        assertTrue(checklist.contains("未执行真实打包") || checklist.contains("未运行 `package.ps1` 正式路径"));
    }
}
