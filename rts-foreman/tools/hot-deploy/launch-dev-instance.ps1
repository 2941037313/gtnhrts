#requires -Version 5.1
<#
.SYNOPSIS
Start the ISOLATED hot-deploy dev instance through the existing Prism launcher
binary, using the dev data root under .work/hot-deploy/prism-dev.

.DESCRIPTION
Never touches the formal instance or its saves. The real prismlauncher.exe is
only used as a program; '-d <prism-dev>' makes Prism use the isolated data root
where instances/RTS-Foreman-HotDev lives.

  * default        : prismlauncher.exe -d <prism-dev> --launch RTS-Foreman-HotDev
  * -OpenLauncher  : just open the dev Prism GUI (first login, or manual launch)

First run with a fresh dev root: use -OpenLauncher, sign in once in that dev
Prism window, then launch "RTS Foreman HotDev" from its instance list (or use
the default mode afterwards). Accounts are not copied by default.

.PARAMETER DryRun
Validate and print the exact command; launch nothing.

.PARAMETER Force
Launch even if a formal/dev game Java process seems to be running. The check is
best-effort (Win32_Process may be denied); it is your responsibility not to run
two Minecraft windows at once.
#>
[CmdletBinding()]
param(
    [string]$WorkRoot,
    [switch]$OpenLauncher,
    [switch]$Wait,
    [switch]$Force,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'hot-deploy-common.ps1')

$d = Get-HotDeployDefaults -WorkRoot $WorkRoot
$workRoot = $d.WorkRoot
$layout = Read-HotDeployLayout -WorkRoot $workRoot
if (-not $layout) {
    throw "No dev layout found ($(Join-Path $workRoot 'conf\dev-layout.json')). Run tools\hot-deploy\setup-dev-instance.ps1 first."
}

Write-Host 'RTS Foreman hot-deploy: launch-dev-instance'
Write-Host "  prism dev root : $($layout.prismDevRoot)"
Write-Host "  dev instance   : $($layout.devInstance)"
Write-Host "  mode           : $(if ($DryRun) { 'DRY RUN (nothing launched)' } else { 'launch' })"

# ---------------------------------------------------------------------------
# Validate generated state
# ---------------------------------------------------------------------------
$errors = New-Object System.Collections.Generic.List[string]
if (-not $layout.devInstanceReady) { $errors.Add('dev instance was not prepared (setup was run with -SkipDevInstance); re-run setup-dev-instance.ps1') }
foreach ($f in @($layout.prismExe, $layout.jbrJavaw, $layout.hotswapAgentJar, $layout.hotswapProperties, $layout.unimixinsJar)) {
    if (-not (Test-Path -LiteralPath $f)) { $errors.Add("missing file: $f") }
}
if (-not (Test-Path -LiteralPath $layout.devInstanceDir)) { $errors.Add("missing dev instance dir: $($layout.devInstanceDir)") }
if (-not (Test-Path -LiteralPath (Join-Path $layout.devInstanceDir 'instance.cfg'))) { $errors.Add("missing dev instance.cfg: $($layout.devInstanceDir)\instance.cfg") }
if (-not (Test-Path -LiteralPath $layout.devMinecraftDir)) { $errors.Add("missing dev .minecraft dir: $($layout.devMinecraftDir)") }
if (-not (Test-Path -LiteralPath (Join-Path $layout.devMinecraftDir 'mods'))) { $errors.Add("missing dev mods dir: $($layout.devMinecraftDir)\mods") }
if (-not (Test-Path -LiteralPath $layout.hotClassesDir)) { $errors.Add("missing hot classes dir: $($layout.hotClassesDir); run sync-hot-classes.ps1") }
elseif (@(Get-ChildItem -LiteralPath $layout.hotClassesDir -Recurse -File -Filter '*.class' -ErrorAction SilentlyContinue).Count -eq 0) {
    $errors.Add("hot/classes is empty; run sync-hot-classes.ps1 before launching (first sync must happen before the game starts)")
}
if (-not (Test-Path -LiteralPath $layout.prismDevRoot)) { $errors.Add("missing dev prism data root: $($layout.prismDevRoot)") }

$devAccounts = Join-Path $layout.prismDevRoot 'accounts.json'
$needsLogin = -not (Test-Path -LiteralPath $devAccounts)
if ($errors.Count -gt 0) {
    Write-Host ''
    Write-Host 'Preflight FAILED:'
    $errors | ForEach-Object { Write-Host "  - $_" }
    throw 'Fix the items above first (setup-dev-instance.ps1 / sync-hot-classes.ps1 / build the mod).'
}
if ($needsLogin -and -not $OpenLauncher) {
    Write-Host ''
    Write-Host 'The dev Prism data root has no accounts.json yet (account content is never copied).'
    Write-Host 'First run this once, log in in the DEV Prism window, then launch the dev instance:'
    Write-Host "  .\tools\hot-deploy\launch-dev-instance.ps1 -OpenLauncher"
    Write-Host 'Alternatively re-run setup-dev-instance.ps1 -ShareAccounts (hardlinks accounts.json; opt-in).'
    throw 'No account configured in the dev Prism root.'
}

# Show the generated instance config lines that matter (sanity check).
$cfgPath = Join-Path $layout.devInstanceDir 'instance.cfg'
$cfg = Get-Content -LiteralPath $cfgPath
foreach ($k in @('name', 'JavaPath', 'OverrideJavaLocation', 'AutomaticJava', 'OverrideJavaArgs')) {
    $line = @($cfg | Where-Object { $_ -match ('^' + $k + '=') }) | Select-Object -First 1
    if ($line) { Write-Host "  cfg $line" }
}
$jvmLine = @($cfg | Where-Object { $_ -match '^JvmArgs=' }) | Select-Object -First 1
if (-not $jvmLine) { throw "dev instance.cfg has no JvmArgs= line; re-run setup-dev-instance.ps1" }
if ($jvmLine -notmatch '^JvmArgs="[^"]+"$') {
    throw "dev instance.cfg JvmArgs is not ONE double-quoted INI string. QSettings reads unquoted commas as a list, Prism's get(...).toString() returns empty and NO JVM args are passed. Re-run setup-dev-instance.ps1 (or wrap the whole value in one pair of double quotes)."
}
if ($jvmLine -notmatch 'AllowEnhancedClassRedefinition' -or $jvmLine -notmatch 'autoHotswap=true' -or $jvmLine -notmatch '\+unimixins') {
    throw "dev instance.cfg JvmArgs does not look like the generated hot-swap args. Re-run setup-dev-instance.ps1 -Force to recreate the dev instance and its config (discards dev saves), or fix the JvmArgs line manually."
}

# ---------------------------------------------------------------------------
# Best-effort running-process guard (read-only)
# ---------------------------------------------------------------------------
$ps = Get-HotDeployProcessState -SourceInstanceName $layout.sourceInstance
if (-not $OpenLauncher) {
    if ($ps.DevRunning) {
        if (-not $Force) { throw "A dev game process already appears to be running (PID $($ps.DevPids -join ', ')). Refusing to start a second one (use -Force to override)." }
        Write-Host "  WARN: dev game already running (PID $($ps.DevPids -join ', ')); launching anyway because -Force."
    }
    if ($ps.FormalRunning) {
        if (-not $Force) {
            throw "The formal game appears to be running (PID $($ps.FormalPids -join ', ')). Fully quit it before starting the dev instance so only one Minecraft runs at a time (use -Force only if you really mean it)."
        }
        Write-Host "  WARN: formal game appears to be running (PID $($ps.FormalPids -join ', ')); launching anyway because -Force."
    }
    if (-not $ps.Inspectable) {
        Write-Host '  NOTE: could not inspect process command lines (access denied); the script cannot verify that the formal game is closed. Make sure it is before launching.'
    } elseif (-not $ps.DevRunning -and -not $ps.FormalRunning) {
        Write-Host '  [ok] no formal/dev game Java process detected.'
    }
}

# ---------------------------------------------------------------------------
# Build and run the Prism command
# ---------------------------------------------------------------------------
if ($OpenLauncher) {
    $argList = @('-d', $layout.prismDevRoot)
    $action = 'open the DEV Prism launcher GUI'
} else {
    $argList = @('-d', $layout.prismDevRoot, '--launch', $layout.devInstance)
    $action = "launch dev instance '$($layout.devInstance)' through the DEV Prism data root"
}
$quoted = @($argList | ForEach-Object { Quote-HotDeployArg $_ })
$display = (Quote-HotDeployArg $layout.prismExe) + ' ' + ($quoted -join ' ')
Write-Host ''
Write-Host "Command: $display"
Write-Host "Effect : $action (formal instance is not used)"
if ($needsLogin -and $OpenLauncher) {
    Write-Host 'First run: in the DEV Prism window sign in, then launch "RTS Foreman HotDev". The formal launcher/instance/saves are untouched.'
}

if ($DryRun) {
    Write-Host ''
    Write-Host 'DRY RUN: no process was started. Re-run without -DryRun to launch.'
    exit 0
}

$startParams = @{
    FilePath         = $layout.prismExe
    ArgumentList     = $argList
    WorkingDirectory = $layout.prismRoot
}
if ($Wait) { $startParams.Wait = $true }
$proc = Start-Process @startParams -PassThru
Write-Host "Started Prism process PID $($proc.Id)."
Write-Host "HSA log: $(Join-Path $layout.logsDir 'hotswap-agent.log')"
Write-Host 'Wait for the game window; the first sync must already be in hot/classes. Then edit code, rebuild and run sync-hot-classes.ps1.'
exit 0
