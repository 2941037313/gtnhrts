#requires -Version 5.1
<#
.SYNOPSIS
One-time (idempotent) preparation of an isolated RTS Foreman hot-deploy dev copy.

.DESCRIPTION
* Verifies the already-downloaded JBR 25.0.4.1 zip and HotSwapAgent 2.0.3 jar.
* Extracts JBR 25 under .work/hot-deploy/jbr-25.0.4.1 and installs the agent
  into JBR's lib/hotswap directory.
* Writes conf/hotswap-agent.properties and initialises hot/classes.
* Creates an isolated Prism data root at .work/hot-deploy/prism-dev and an
  instance named RTS-Foreman-HotDev. The REAL Prism root and the REAL instance
  are only read, never written.
* Copies the instance's mutable data (config, saves, JourneyMap, ...), shares
  the huge read-only mods directory through a junction, and junctions Prism's
  libraries/assets. Saves are real copies, so the real saves are never touched.
* Accounts are NOT copied or read. By default you log in once in the dev
  launcher (-OpenLauncher); -ShareAccounts optionally creates a hardlink to the
  existing accounts.json (content is still never read by this script).

This script NEVER starts Minecraft or Prism.

.PARAMETER DryRun
Print what would be done; create/modify nothing.

.PARAMETER Force
Recreate an existing dev instance directory from the source instance (the
source instance itself is never modified). Junction entries are unlinked
safely; copy-junction targets are not followed.

.PARAMETER SkipDevInstance
Only prepare JBR/HSA/conf/hot directories; do not create the Prism dev copy.

.PARAMETER ShareAccounts
Create a hardlink <prism-dev>/accounts.json -> <formal prism>/accounts.json
(no content is read or copied). Off by default; when off the dev launcher has
its own account list and needs one login.

.PARAMETER NoSaves
Do not copy saves/; the dev instance starts with an empty saves directory.

.PARAMETER CopyMods
Copy mods/ instead of sharing it with a junction (uses ~555 MB more).

.PARAMETER NoInitialSync
Do not invoke sync-hot-classes.ps1 at the end.
#>
[CmdletBinding()]
param(
    [string]$WorkRoot,
    [string]$PrismRoot,
    [string]$SourceInstance = 'GT_New_Horizons_2.9.3_Java_17-26',
    [string]$DevInstance = 'RTS-Foreman-HotDev',
    [string]$UniMixinsJar,
    [switch]$Force,
    [switch]$SkipDevInstance,
    [switch]$NoInitialSync,
    [switch]$ShareAccounts,
    [switch]$NoSaves,
    [switch]$CopyMods,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'hot-deploy-common.ps1')

$d = Get-HotDeployDefaults -WorkRoot $WorkRoot -PrismRoot $PrismRoot -SourceInstance $SourceInstance -DevInstance $DevInstance
$workRoot = $d.WorkRoot
$prismRoot = $d.PrismRoot
$repoRoot = $d.RepoRoot

$jbrZip = Join-Path $workRoot ('downloads\' + $script:HotDeployJbrZipName)
$hsaJar = Join-Path $workRoot ('downloads\' + $script:HotDeployHsaJarName)
$jbrRoot = Join-Path $workRoot ('jbr-' + $script:HotDeployJbrVersion)
$jbrHome = Join-Path $jbrRoot ('jbr-' + $script:HotDeployJbrVersion + '-windows-x64-b' + $script:HotDeployJbrBuild)
$jbrJava = Join-Path $jbrHome 'bin\java.exe'
$jbrJavaw = Join-Path $jbrHome 'bin\javaw.exe'
$installedHsa = Join-Path $jbrHome 'lib\hotswap\hotswap-agent.jar'
$prismDevRoot = Join-Path $workRoot 'prism-dev'
$devDir = Join-Path $prismDevRoot ('instances\' + $DevInstance)
$devMc = Join-Path $devDir '.minecraft'
$srcInstanceDir = Join-Path $prismRoot ('instances\' + $SourceInstance)
$srcMc = Join-Path $srcInstanceDir '.minecraft'
$srcMods = Join-Path $srcMc 'mods'
$prismExe = Join-Path $prismRoot 'prismlauncher.exe'
$propsFile = Join-Path $workRoot 'conf\hotswap-agent.properties'
$layoutFile = Join-Path $workRoot 'conf\dev-layout.json'
$logDir = Join-Path $workRoot 'logs'
$hotClasses = Join-Path $workRoot 'hot\classes'
$hotStaging = Join-Path $workRoot 'hot\.staging'

function Write-Step([string]$Text) { Write-Host ''; Write-Host "== $Text" }
function Write-Info([string]$Text) { Write-Host "  $Text" }
function Fwd([string]$Path) { return ($Path -replace '\\', '/') }

Write-Host 'RTS Foreman hot-deploy: setup-dev-instance'
Write-Host "  repo   : $repoRoot"
Write-Host "  work   : $workRoot"
Write-Host "  prism  : $prismRoot"
Write-Host "  mode   : $(if ($DryRun) { 'DRY RUN (no changes)' } else { 'apply' })"
if ($DryRun) {
    Write-Host '  NOTE: this script never launches Minecraft or Prism, in any mode.'
}

# ---------------------------------------------------------------------------
# 0. Sanity checks on the inputs (read-only)
# ---------------------------------------------------------------------------
Write-Step 'Preflight'
foreach ($required in @($prismRoot, $prismExe, $srcInstanceDir, $srcMc, $srcMods)) {
    if (-not (Test-Path -LiteralPath $required)) { throw "Required source path is missing: $required" }
}
Write-Info "source instance: $srcInstanceDir"

# UniMixins jar (the instance's MixinAgent is used as -javaagent for Mixin hot swap)
$uni = $UniMixinsJar
if (-not $uni) {
    $candidates = @(Get-ChildItem -LiteralPath $srcMods -File -Filter '+unimixins-all-*.jar' -ErrorAction SilentlyContinue | Sort-Object Name -Descending)
    if ($candidates.Count -eq 0) {
        throw "UniMixins jar not found in $srcMods (+unimixins-all-*.jar). Pass -UniMixinsJar <path>."
    }
    if ($candidates.Count -gt 1) {
        Write-Host "  WARN: several UniMixins jars found; using newest by name: $($candidates[0].Name)"
    }
    $uni = $candidates[0].FullName
}
if (-not (Test-Path -LiteralPath $uni)) { throw "UniMixins jar does not exist: $uni" }
$uni = [IO.Path]::GetFullPath($uni)
$uniSha = Get-HotDeployFileSha256 -Path $uni
Write-Info "UniMixins agent jar: $uni"
Write-Info "  sha256=$uniSha"

# Source mods must contain exactly one rtsforeman jar (sanity only; never modified).
$rtsJars = @(Get-ChildItem -LiteralPath $srcMods -File -Filter 'rtsforeman-*.jar' -ErrorAction SilentlyContinue)
if ($rtsJars.Count -eq 0) {
    Write-Host '  WARN: no rtsforeman-*.jar found in source mods. The hot-swap loop only replaces classes of the running mod; the dev instance still needs a base rtsforeman jar.'
} else {
    Write-Info ("source rtsforeman jars: " + (($rtsJars | ForEach-Object { $_.Name }) -join ', '))
}

# ---------------------------------------------------------------------------
# 1. JBR + HotSwapAgent (verified downloads already in .work/hot-deploy/downloads)
# ---------------------------------------------------------------------------
Write-Step 'JBR 25 + HotSwapAgent 2.0.3'

function Assert-FileHash {
    param([string]$Path, [string]$Expected, [string]$Label)
    if (-not (Test-Path -LiteralPath $Path)) { return $false }
    $actual = Get-HotDeployFileSha256 -Path $Path
    if ($actual -ne $Expected.ToUpperInvariant()) {
        throw "$Label hash mismatch for '$Path': expected $($Expected.ToUpperInvariant()) but got $actual"
    }
    Write-Info "[ok] $Label sha256 verified: $actual"
    return $true
}

$hsaOk = $false
if (Test-Path -LiteralPath $hsaJar) {
    $hsaOk = Assert-FileHash -Path $hsaJar -Expected $script:HotDeployHsaSha256 -Label 'HotSwapAgent 2.0.3 jar'
} else {
    Write-Host "  WARN: HotSwapAgent jar not found: $hsaJar"
    Write-Host "  Download it manually to that path (expected sha256 $($script:HotDeployHsaSha256)):"
    Write-Host "    $($script:HotDeployHsaUrl)"
    Write-Host '  On this machine curl/Invoke-WebRequest failed TLS (Schannel); any working downloader is fine.'
}

$jbrPresent = Test-Path -LiteralPath $jbrJava
if (-not $jbrPresent) {
    if (-not (Test-Path -LiteralPath $jbrZip)) {
        Write-Host "  WARN: JBR zip not found: $jbrZip"
        Write-Host "  Download it manually to that path (expected sha256 $($script:HotDeployJbrZipSha256)):"
        Write-Host "    $($script:HotDeployJbrUrl)"
        Write-Host '  Then re-run this script.'
        throw 'JBR 25 is not available yet. See README "一次性准备" for the exact URL and hashes.'
    }
    [void](Assert-FileHash -Path $jbrZip -Expected $script:HotDeployJbrZipSha256 -Label 'JBR 25.0.4.1 zip')
    if ($DryRun) {
        Write-Info "[dry-run] would extract $jbrZip -> $jbrRoot"
    } else {
        Ensure-HotDeployDirectory -Path $jbrRoot
        Write-Info "extracting JBR zip -> $jbrRoot ..."
        & tar.exe -xf $jbrZip -C $jbrRoot
        if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $jbrJava)) {
            Write-Host '  tar.exe extraction failed or incomplete; falling back to Expand-Archive...'
            Expand-Archive -LiteralPath $jbrZip -DestinationPath $jbrRoot -Force
        }
        if (-not (Test-Path -LiteralPath $jbrJava)) { throw "JBR extraction did not produce $jbrJava" }
        Write-Info "[ok] extracted JBR: $jbrHome"
    }
} else {
    Write-Info "[ok] JBR already extracted: $jbrHome"
}

if (-not $DryRun) {
    Ensure-HotDeployDirectory -Path (Split-Path -Parent $installedHsa)
    if ($hsaOk) {
        if (-not (Test-Path -LiteralPath $installedHsa) -or (Get-HotDeployFileSha256 -Path $installedHsa) -ne $script:HotDeployHsaSha256) {
            Copy-Item -LiteralPath $hsaJar -Destination $installedHsa -Force
            Write-Info "[new] installed HotSwapAgent -> $installedHsa"
        } else {
            Write-Info "[ok] HotSwapAgent already installed in JBR: $installedHsa"
        }
        [void](Assert-FileHash -Path $installedHsa -Expected $script:HotDeployHsaSha256 -Label 'installed HotSwapAgent')
    } else {
        Write-Host '  WARN: no verified HotSwapAgent jar, so lib/hotswap was not installed. The dev instance uses -javaagent explicitly, so this is optional; fix the download to also support -XX:HotswapAgent=fatjar.'
    }
} else {
    Write-Info "[dry-run] would install HotSwapAgent -> $installedHsa"
}

# ---------------------------------------------------------------------------
# 2. Generated HotSwapAgent properties (ASCII, absolute forward-slash paths)
# ---------------------------------------------------------------------------
Write-Step 'Agent configuration'
$hotFwd = Fwd $hotClasses
$logFwd = Fwd (Join-Path $logDir 'hotswap-agent.log')
$propLines = @(
    '# Generated by tools/hot-deploy/setup-dev-instance.ps1.',
    '# ASCII, no BOM, forward slashes: java.util.Properties reads ISO-8859-1.',
    '# The dev instance passes this file as propertiesFilePath=... in the -javaagent argument.',
    ('extraClasspath=' + (ConvertTo-HotDeployPropertyValue $hotFwd)),
    'autoHotswap=true',
    'LOGGER=info',
    ('LOGFILE=' + (ConvertTo-HotDeployPropertyValue $logFwd)),
    'LOGFILE.append=true',
    '# For verbose reload diagnostics uncomment:',
    '# LOGGER.org.hotswap.agent.plugin.hotswapper=debug',
    '# LOGGER.org.hotswap.agent.config.PluginConfiguration=debug'
)
if ($DryRun) {
    Write-Info "[dry-run] would write $propsFile :"
    $propLines | ForEach-Object { Write-Host "      $_" }
} else {
    Ensure-HotDeployDirectory -Path (Join-Path $workRoot 'conf')
    Write-HotDeployAsciiFile -Path $propsFile -Lines $propLines
    Ensure-HotDeployDirectory -Path $logDir
    Ensure-HotDeployDirectory -Path $hotClasses
    Write-Info "[ok] wrote $propsFile"
    Write-Info "[ok] logs directory: $logDir"
}

# ---------------------------------------------------------------------------
# 3. Isolated Prism data root (.work/hot-deploy/prism-dev)
# ---------------------------------------------------------------------------
Write-Step 'Isolated Prism data root'
if ($DryRun) {
    Write-Info "[dry-run] would create $prismDevRoot (instances, logs, ...)"
} else {
    Ensure-HotDeployDirectory -Path $prismDevRoot
    Ensure-HotDeployDirectory -Path (Join-Path $prismDevRoot 'instances')
    Ensure-HotDeployDirectory -Path (Join-Path $prismDevRoot 'logs')
}
# Share huge read-only Prism data through junctions; never link the java dir so
# any download stays inside the dev root.
foreach ($name in @('libraries', 'assets')) {
    $src = Join-Path $prismRoot $name
    if (Test-Path -LiteralPath $src) {
        Ensure-HotDeployJunction -LinkPath (Join-Path $prismDevRoot $name) -TargetPath $src -DryRun:$DryRun
    } else {
        Write-Host "  WARN: $src not found; Prism may try to download $name into the dev root."
    }
}

# Small config/metadata files: copy only when missing so dev-launcher settings
# (e.g. the account chosen during first login) survive re-running setup.
foreach ($name in @('prismlauncher.cfg', 'instgroups.json', 'metacache')) {
    $src = Join-Path $prismRoot $name
    $dst = Join-Path $prismDevRoot $name
    if ((Test-Path -LiteralPath $src) -and -not (Test-Path -LiteralPath $dst)) {
        if ($DryRun) { Write-Info "[dry-run] would copy $name -> $dst" }
        else { Copy-Item -LiteralPath $src -Destination $dst -Force; Write-Info "[new] copied $name -> $dst" }
    }
}
foreach ($name in @('icons', 'meta', 'themes', 'translations', 'styles')) {
    $src = Join-Path $prismRoot $name
    $dst = Join-Path $prismDevRoot $name
    if ((Test-Path -LiteralPath $src) -and -not (Test-Path -LiteralPath $dst)) {
        if ($DryRun) { Write-Info "[dry-run] would copy directory $name -> $dst" }
        else { Copy-Item -LiteralPath $src -Destination $dst -Recurse -Force; Write-Info "[new] copied directory $name -> $dst" }
    }
}

# Accounts: never read or copy their content. Optional hardlink only.
$srcAccounts = Join-Path $prismRoot 'accounts.json'
$devAccounts = Join-Path $prismDevRoot 'accounts.json'
if ($ShareAccounts) {
    if (Test-Path -LiteralPath $devAccounts) {
        Write-Info '[ok] dev accounts.json already exists (left untouched)'
    } elseif (Test-Path -LiteralPath $srcAccounts) {
        if ($DryRun) {
            Write-Info "[dry-run] would hardlink $devAccounts -> $srcAccounts (content not read)"
        } else {
            try {
                New-Item -ItemType HardLink -Path $devAccounts -Target $srcAccounts -ErrorAction Stop | Out-Null
                Write-Info "[new] hardlinked accounts.json (content was not read): $devAccounts"
                Write-Host '  WARN: token refresh in the dev launcher updates the shared accounts.json in place. Use this only while the formal launcher is closed.'
            } catch {
                Write-Host "  WARN: could not hardlink accounts.json ($($_.Exception.Message)). You can log in once in the dev launcher with -OpenLauncher."
            }
        }
    } else {
        Write-Host "  WARN: -ShareAccounts given but $srcAccounts does not exist."
    }
} else {
    Write-Info 'accounts: not copied (first run: launch-dev-instance.ps1 -OpenLauncher and log in once in the dev Prism).'
}

# ---------------------------------------------------------------------------
# 4. Dev instance copy (separate UUID, separate saves/config, shared mods)
# ---------------------------------------------------------------------------
Write-Step 'Dev instance'
$devInstanceReady = $false
if ($SkipDevInstance) {
    Write-Info '-SkipDevInstance: no dev instance created.'
} else {
    $devExisting = Test-Path -LiteralPath (Join-Path $devDir 'instance.cfg')
    $ps = Get-HotDeployProcessState
    if ($ps.DevRunning -and $Force) {
        throw "The dev instance appears to be running (PID $($ps.DevPids -join ', ')). Close it before using -Force."
    }
    if ($ps.FormalRunning) {
        Write-Host "  WARN: the formal instance appears to be running (PID $($ps.FormalPids -join ', ')). Copying saves read-only while it runs can produce a slightly inconsistent dev snapshot; the formal files are not modified. Close the game for a clean snapshot."
    } elseif (-not $ps.Inspectable) {
        Write-Info 'process check unavailable (no permission to read process command lines); read-only copy still does not modify the source.'
    }

    if ($devExisting -and -not $Force) {
        Write-Info "[ok] dev instance already exists, keeping its saves/config: $devDir"
        Write-Info '  (use -Force to discard the dev copy and re-copy from the formal instance)'
        $devInstanceReady = $true
    } elseif ($DryRun) {
        Write-Info "[dry-run] would copy instance skeleton: $srcInstanceDir -> $devDir"
        Write-Info "[dry-run] would copy .minecraft except mods/logs$(if ($NoSaves) { '/saves' }) (real copies; saves keep independent)"
        if ($CopyMods) { Write-Info "[dry-run] would copy mods/ (~555 MB)" } else { Write-Info "[dry-run] would junction mods -> $srcMods" }
        Write-Info "[dry-run] would write generated instance.cfg (new UUID, JBR 25, hot-swap JVM args)"
        $devInstanceReady = $true
    } else {
        $oldUuid = $null
        $oldCfg = Join-Path $devDir 'instance.cfg'
        if (Test-Path -LiteralPath $oldCfg) {
            foreach ($line in [IO.File]::ReadAllLines($oldCfg)) {
                if ($line -match '^uuid=(.+)$') { $oldUuid = $Matches[1].Trim() }
            }
        }
        if (Test-Path -LiteralPath $devDir) {
            Write-Info "removing existing dev instance copy (junctions unlinked first): $devDir"
            Remove-HotDeployTreeSafely -Path $devDir
        }
        Ensure-HotDeployDirectory -Path $devDir
        Write-Info "copying instance files (without .minecraft) ..."
        $null = Invoke-HotDeployRobocopy -Source $srcInstanceDir -Destination $devDir -ExtraArgs @('/XD', (Join-Path $srcInstanceDir '.minecraft'))

        Ensure-HotDeployDirectory -Path $devMc
        $xd = @('/XD', (Join-Path $srcMc 'mods'), (Join-Path $srcMc 'logs'))
        if ($NoSaves) { $xd += @((Join-Path $srcMc 'saves')) }
        Write-Info 'copying mutable .minecraft data (config, saves, journeymap, ...); this can take a while ...'
        $null = Invoke-HotDeployRobocopy -Source $srcMc -Destination $devMc -ExtraArgs $xd
        Ensure-HotDeployDirectory -Path (Join-Path $devMc 'logs')
        if ($NoSaves) {
            Ensure-HotDeployDirectory -Path (Join-Path $devMc 'saves')
            Write-Info 'saves: not copied (-NoSaves); dev instance starts with an empty saves/ directory.'
        } else {
            $saveCount = @(Get-ChildItem -LiteralPath (Join-Path $devMc 'saves') -Directory -ErrorAction SilentlyContinue).Count
            Write-Info "saves: copied as real directories (independent from the formal saves): $saveCount world(s)."
            if ($saveCount -eq 0) { Write-Host '  WARN: no world directories were found in the copied saves/ folder.' }
        }
        if ($CopyMods) {
            Write-Info 'copying mods/ (large, ~555 MB) ...'
            $null = Invoke-HotDeployRobocopy -Source $srcMods -Destination (Join-Path $devMc 'mods')
        } else {
            Ensure-HotDeployJunction -LinkPath (Join-Path $devMc 'mods') -TargetPath $srcMods
        }
        $devInstanceReady = $true

        # Build generated instance.cfg from the source config, preserving unknown keys.
        $cfgLines = New-Object System.Collections.Generic.List[string]
        foreach ($line in [IO.File]::ReadAllLines((Join-Path $srcInstanceDir 'instance.cfg'))) { $cfgLines.Add($line) }

        $uuid = $oldUuid
        if (-not $uuid) { $uuid = [Guid]::NewGuid().ToString('N') }

        $jvmArgs = @(
            '-XX:+AllowEnhancedClassRedefinition',
            ('-javaagent:' + (Fwd $hsaJar) + '=autoHotswap=true,propertiesFilePath=' + (Fwd $propsFile) + ',LOGGER=info'),
            '--add-exports=java.base/jdk.internal.loader=ALL-UNNAMED',
            '--add-opens=java.base/jdk.internal.loader=ALL-UNNAMED',
            '--add-opens=java.base/java.net=ALL-UNNAMED',
            '--add-opens=java.base/java.lang=ALL-UNNAMED',
            ('-javaagent:' + (Fwd $uni))
        )
        # IMPORTANT (QSettings INI): an UNQUOTED value containing commas is read back as a
        # QStringList. Prism then does settings()->get("JvmArgs").toString() -> "" and passes
        # NO JVM arguments at all (the agent silently never loads). Store the whole argument
        # string as ONE double-quoted INI value so QSettings returns a single QString;
        # Prism's Commandline::splitArgs() then splits it on spaces into the 7 tokens.
        $jvmJoined = (@($jvmArgs | ForEach-Object { Quote-HotDeployArg $_ }) -join ' ')
        if ($jvmJoined -match '["\\\r\n]') {
            throw 'JvmArgs contains a quote, backslash or newline; hot-deploy paths must use forward slashes. Extra QSettings INI escaping would be required.'
        }
        $jvmLine = '"' + $jvmJoined + '"'

        $overrides = [ordered]@{
            name                = $DevInstance
            uuid                = $uuid
            notes               = 'Isolated hot-deploy dev copy generated by tools/hot-deploy. Saves are copies; mods/ is a junction to the formal mods. Do not use for real saves.'
            JavaPath            = (Fwd $jbrJavaw)
            AutomaticJava       = 'false'
            OverrideJavaLocation = 'true'
            OverrideJavaArgs    = 'true'
            JvmArgs             = $jvmLine
            ShowConsole         = 'true'
            JoinServerOnLaunch  = 'false'
            lastLaunchTime      = '0'
            lastTimePlayed      = '0'
            totalTimePlayed     = '0'
        }
        foreach ($key in $overrides.Keys) {
            $found = $false
            for ($i = 0; $i -lt $cfgLines.Count; $i++) {
                if ($cfgLines[$i] -match ('^' + [regex]::Escape($key) + '=')) {
                    $cfgLines[$i] = $key + '=' + $overrides[$key]
                    $found = $true
                    break
                }
            }
            if (-not $found) { $cfgLines.Add($key + '=' + $overrides[$key]) }
        }
        Write-HotDeployUtf8File -Path (Join-Path $devDir 'instance.cfg') -Text (($cfgLines -join "`r`n") + "`r`n")
        Write-Info "[new] generated instance.cfg (uuid=$uuid, JavaPath=$jbrJavaw, hot-swap JVM args)"
    }
}

# ---------------------------------------------------------------------------
# 5. Layout file for the other scripts
# ---------------------------------------------------------------------------
Write-Step 'Layout'
$layout = [ordered]@{
    schema                   = 1
    generatedAt              = (Get-Date).ToString('o')
    generatedBy              = 'tools/hot-deploy/setup-dev-instance.ps1'
    repoRoot                 = $repoRoot
    handoffRoot              = $d.HandoffRoot
    workRoot                 = $workRoot
    prismRoot                = $prismRoot
    prismExe                 = $prismExe
    prismDevRoot             = $prismDevRoot
    sourceInstance           = $SourceInstance
    sourceInstanceDir        = $srcInstanceDir
    sourceMinecraftDir       = $srcMc
    sourceModsDir            = $srcMods
    devInstance              = $DevInstance
    devInstanceDir           = $devDir
    devMinecraftDir          = $devMc
    devInstanceReady         = $devInstanceReady
    copyMods                 = [bool]$CopyMods
    savesCopied              = (-not $NoSaves)
    shareAccounts            = [bool]$ShareAccounts
    jbrVersion               = $script:HotDeployJbrVersion
    jbrHome                  = $jbrHome
    jbrJava                  = $jbrJava
    jbrJavaw                 = $jbrJavaw
    jbrZip                   = $jbrZip
    jbrZipSha256             = $script:HotDeployJbrZipSha256
    hotswapAgentVersion      = $script:HotDeployHsaVersion
    hotswapAgentJar          = $hsaJar
    hotswapAgentJarSha256    = $script:HotDeployHsaSha256
    hotswapAgentInstalledJar = $installedHsa
    hotswapProperties        = $propsFile
    hotClassesDir            = $hotClasses
    hotStagingDir            = $hotStaging
    logsDir                  = $logDir
    hotswapAgentLog          = (Join-Path $logDir 'hotswap-agent.log')
    unimixinsJar             = $uni
    unimixinsJarSha256       = $uniSha
    jvmArgs                  = @(
        '-XX:+AllowEnhancedClassRedefinition',
        ('-javaagent:' + (Fwd $hsaJar) + '=autoHotswap=true,propertiesFilePath=' + (Fwd $propsFile) + ',LOGGER=info'),
        '--add-exports=java.base/jdk.internal.loader=ALL-UNNAMED',
        '--add-opens=java.base/jdk.internal.loader=ALL-UNNAMED',
        '--add-opens=java.base/java.net=ALL-UNNAMED',
        '--add-opens=java.base/java.lang=ALL-UNNAMED',
        ('-javaagent:' + (Fwd $uni))
    )
}
if ($DryRun) {
    Write-Info "[dry-run] would write $layoutFile"
} else {
    Ensure-HotDeployDirectory -Path (Join-Path $workRoot 'conf')
    Write-HotDeployUtf8File -Path $layoutFile -Text (($layout | ConvertTo-Json -Depth 6) + "`r`n")
    Write-Info "[ok] wrote $layoutFile"
}

# ---------------------------------------------------------------------------
# 6. Initial sync (extract the reobf jar to hot/classes)
# ---------------------------------------------------------------------------
$jar = Join-Path $repoRoot 'build\libs\rtsforeman-0.0.3.jar'
if ($DryRun) {
    Write-Step 'Result (dry run)'
    Write-Info 'No files were created or modified. Re-run without -DryRun to apply.'
    Write-Info "next: build the mod, run sync-hot-classes.ps1, then launch-dev-instance.ps1 -OpenLauncher"
} else {
    if (-not $NoInitialSync) {
        if (Test-Path -LiteralPath $jar) {
            Write-Step 'Initial hot-class sync'
            & (Join-Path $PSScriptRoot 'sync-hot-classes.ps1') -WorkRoot $workRoot
            if ($LASTEXITCODE -ne 0) { throw "Initial sync-hot-classes.ps1 failed with exit code $LASTEXITCODE" }
        } else {
            Write-Host "  WARN: $jar not found; hot/classes is empty. Build first, then run tools\hot-deploy\sync-hot-classes.ps1."
        }
    } else {
        Write-Info '-NoInitialSync: hot/classes was not populated.'
    }

    Write-Step 'Done'
    Write-Host "  work root      : $workRoot"
    Write-Host "  dev instance   : $devDir"
    Write-Host "  dev launcher   : $prismDevRoot"
    Write-Host "  hot classes    : $hotClasses"
    Write-Host "  agent log      : $(Join-Path $logDir 'hotswap-agent.log')"
    Write-Host ''
    Write-Host 'Next steps:'
    if ($ShareAccounts) {
        Write-Host '  1) .\tools\hot-deploy\launch-dev-instance.ps1            (launch the dev instance)'
        Write-Host '     If the dev launcher asks for an account, use -OpenLauncher instead and log in once.'
    } else {
        Write-Host '  1) .\tools\hot-deploy\launch-dev-instance.ps1 -OpenLauncher   (first time only: opens the DEV Prism; log in there, then launch "RTS Foreman HotDev")'
        Write-Host '  2) .\tools\hot-deploy\launch-dev-instance.ps1            (later launches: Prism --launch)'
    }
    Write-Host '  Daily: edit -> gradlew build -> sync-hot-classes.ps1 -> watch logs\hotswap-agent.log'
    Write-Host '  The formal Prism root, formal instance and formal saves were NOT modified.'
}
