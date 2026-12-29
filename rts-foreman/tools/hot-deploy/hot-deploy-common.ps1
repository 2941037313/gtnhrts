#requires -Version 5.1
<#
Shared helpers for the RTS Foreman hot-deploy scripts.
Dot-source this file from the other scripts. ASCII-only on purpose so that
Windows PowerShell 5.1 (which reads BOM-less files as ANSI) stays happy.
#>

$script:HotDeployScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path

$script:HotDeployJbrVersion = '25.0.4.1'
$script:HotDeployJbrBuild = '635.79'
$script:HotDeployHsaVersion = '2.0.3'
$script:HotDeployJbrZipName = 'jbr-25.0.4.1-windows-x64-b635.79.zip'
$script:HotDeployHsaJarName = 'hotswap-agent-2.0.3.jar'
$script:HotDeployJbrZipSha256 = '01C74E5F1B7AF1F69650F703DDD28E48009CDA5B1BA41E09E43011CE520A98C4'
$script:HotDeployJbrZipSha512 = '170B8FF48B7855CCAAAA2E87CBE832BBA1DF0F1875B46496A74E09777D1969A90B62A01E2B3406DFB9C8470739E126722907187C28A1472FF1D6A395A5607D58'
$script:HotDeployHsaSha256 = '4EF49724B7D8523536D2E2A7310F827F4DB9F4FED3489224E05D7BF87F0594F9'
# sha256 of the published 2.0.3 release jar; its MANIFEST reports Implementation-Version 2.0.4-SNAPSHOT.
# Keep the GPL-2.0 HotSwapAgent jar beside this notice when redistributing it.
$script:HotDeployJbrUrl = 'https://cache-redirector.jetbrains.com/intellij-jbr/jbr-25.0.4.1-windows-x64-b635.79.zip'
$script:HotDeployHsaUrl = 'https://github.com/HotswapProjects/HotswapAgent/releases/download/RELEASE-2.0.3/hotswap-agent-2.0.3.jar'

$script:HotDeployDefaultSourceInstance = 'GT_New_Horizons_2.9.3_Java_17-26'
$script:HotDeployDefaultDevInstance = 'RTS-Foreman-HotDev'

function Get-HotDeployDefaults {
    param(
        [string]$WorkRoot,
        [string]$PrismRoot,
        [string]$SourceInstance,
        [string]$DevInstance
    )

    $repoRoot = [IO.Path]::GetFullPath((Join-Path $script:HotDeployScriptDir '..\..'))
    $handoffRoot = [IO.Path]::GetFullPath((Join-Path $repoRoot '..'))
    $workspaceRoot = [IO.Path]::GetFullPath((Join-Path $handoffRoot '..'))

    if (-not $WorkRoot) { $WorkRoot = Join-Path $workspaceRoot '.work\hot-deploy' }
    if (-not $PrismRoot) { $PrismRoot = Join-Path $handoffRoot 'game\PrismLauncher' }
    if (-not $SourceInstance) { $SourceInstance = $script:HotDeployDefaultSourceInstance }
    if (-not $DevInstance) { $DevInstance = $script:HotDeployDefaultDevInstance }

    return [pscustomobject]@{
        ScriptDir     = $script:HotDeployScriptDir
        RepoRoot      = $repoRoot
        HandoffRoot   = $handoffRoot
        WorkspaceRoot = $workspaceRoot
        WorkRoot      = [IO.Path]::GetFullPath($WorkRoot)
        PrismRoot     = [IO.Path]::GetFullPath($PrismRoot)
        SourceInstance = $SourceInstance
        DevInstance   = $DevInstance
    }
}

function Read-HotDeployLayout {
    param([string]$WorkRoot)
    $layoutFile = Join-Path $WorkRoot 'conf\dev-layout.json'
    if (-not (Test-Path -LiteralPath $layoutFile)) { return $null }
    return (Get-Content -LiteralPath $layoutFile -Raw | ConvertFrom-Json)
}

function Get-HotDeployFileSha256 {
    param([string]$Path)
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToUpperInvariant()
}

function Ensure-HotDeployDirectory {
    param([string]$Path)
    if (-not (Test-Path -LiteralPath $Path)) {
        New-Item -ItemType Directory -Force -Path $Path | Out-Null
    }
}

function Write-HotDeployAsciiFile {
    param([string]$Path, [string[]]$Lines)
    $dir = Split-Path -Parent $Path
    if ($dir -and -not (Test-Path -LiteralPath $dir)) {
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
    }
    $text = (($Lines -join "`r`n") + "`r`n")
    [IO.File]::WriteAllText($Path, $text, [Text.Encoding]::ASCII)
}

function Write-HotDeployUtf8File {
    param([string]$Path, [string]$Text)
    $dir = Split-Path -Parent $Path
    if ($dir -and -not (Test-Path -LiteralPath $dir)) {
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
    }
    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    [IO.File]::WriteAllText($Path, $Text, $utf8NoBom)
}

# Escape a value for a Java .properties file (ISO-8859-1, backslash is an escape).
function ConvertTo-HotDeployPropertyValue {
    param([string]$Value)
    $sb = New-Object System.Text.StringBuilder
    foreach ($ch in $Value.ToCharArray()) {
        $code = [int]$ch
        if ($ch -eq '\') {
            [void]$sb.Append('\\')
        } elseif ($code -lt 32 -or $code -gt 126) {
            [void]$sb.AppendFormat('\u{0:X4}', $code)
        } else {
            [void]$sb.Append($ch)
        }
    }
    return $sb.ToString()
}

function Test-HotDeployReparsePoint {
    param([string]$Path)
    if (-not (Test-Path -LiteralPath $Path)) { return $false }
    $item = Get-Item -LiteralPath $Path -Force
    return (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0)
}

# Create a directory junction, or verify that an existing one points at $TargetPath.
# Never follows a junction and never deletes a target outside the link path.
function Ensure-HotDeployJunction {
    param(
        [string]$LinkPath,
        [string]$TargetPath,
        [switch]$DryRun
    )
    $linkFull = [IO.Path]::GetFullPath($LinkPath)
    $targetFull = [IO.Path]::GetFullPath($TargetPath)
    if (-not (Test-Path -LiteralPath $targetFull)) {
        throw "Junction target does not exist: $targetFull"
    }
    if (Test-Path -LiteralPath $linkFull) {
        $item = Get-Item -LiteralPath $linkFull -Force
        $isReparse = (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0)
        if (-not $isReparse) {
            throw "Refusing to replace '$linkFull': it exists but is not a junction/reparse point (would touch real data)."
        }
        $existingTarget = $null
        try { $existingTarget = @($item.Target)[0] } catch { }
        if ($existingTarget -and ([IO.Path]::GetFullPath($existingTarget).TrimEnd('\') -ieq $targetFull.TrimEnd('\'))) {
            Write-Host "  [ok] junction already present: $linkFull -> $targetFull"
            return
        }
        if ($DryRun) {
            Write-Host "  [dry-run] would retarget junction: $linkFull -> $targetFull"
            return
        }
        # A junction is a reparse point: non-recursive delete removes only the link.
        [IO.Directory]::Delete($linkFull, $false)
        New-Item -ItemType Junction -Path $linkFull -Target $targetFull | Out-Null
        Write-Host "  [new] junction retargeted: $linkFull -> $targetFull"
        return
    }
    if ($DryRun) {
        Write-Host "  [dry-run] would create junction: $linkFull -> $targetFull"
        return
    }
    New-Item -ItemType Junction -Path $linkFull -Target $targetFull | Out-Null
    Write-Host "  [new] junction: $linkFull -> $targetFull"
}

# Remove a directory tree that may contain junctions WITHOUT following junctions.
# Junctions are unlinked first (non-recursive delete), then the remaining real
# directories/files are removed recursively.
function Remove-HotDeployTreeSafely {
    param([string]$Path)
    $full = [IO.Path]::GetFullPath($Path)
    if (-not (Test-Path -LiteralPath $full)) { return }
    if (Test-HotDeployReparsePoint -Path $full) {
        # Deleting a junction path itself must not recurse into its target.
        [IO.Directory]::Delete($full, $false)
        return
    }
    $stack = New-Object System.Collections.Stack
    $stack.Push($full)
    while ($stack.Count -gt 0) {
        $dir = [string]$stack.Pop()
        $children = @(Get-ChildItem -LiteralPath $dir -Force -ErrorAction SilentlyContinue)
        foreach ($child in $children) {
            if (($child.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) {
                if ($child.PSIsContainer) {
                    [IO.Directory]::Delete($child.FullName, $false)
                } else {
                    [IO.File]::Delete($child.FullName)
                }
            } elseif ($child.PSIsContainer) {
                $stack.Push($child.FullName)
            }
        }
    }
    Remove-Item -LiteralPath $full -Recurse -Force
}

function Invoke-HotDeployRobocopy {
    param(
        [string]$Source,
        [string]$Destination,
        [string[]]$ExtraArgs = @(),
        [switch]$DryRun
    )
    $robocopyArgs = @($Source, $Destination, '/E', '/COPY:DAT', '/DCOPY:DAT', '/R:1', '/W:1', '/NFL', '/NDL', '/NP', '/NJH', '/NJS', '/MT:8') + $ExtraArgs
    if ($DryRun) {
        Write-Host ("  [dry-run] robocopy " + ($robocopyArgs -join ' '))
        return 0
    }
    & robocopy.exe @robocopyArgs | Out-Null
    $code = $LASTEXITCODE
    if ($code -ge 8) {
        throw "robocopy failed (exit $code): '$Source' -> '$Destination'"
    }
    return $code
}

function Quote-HotDeployArg {
    param([string]$Arg)
    if ($Arg -match '[\s"]') {
        return '"' + ($Arg -replace '"', '\"') + '"'
    }
    return $Arg
}

# Best-effort, read-only detection of running Java game processes.
# Win32_Process access can be denied in some sandboxes; callers must treat
# Inspectable=$false as "could not check" and continue with a warning.
function Get-HotDeployProcessState {
    param(
        [string]$SourceInstanceName = 'GT_New_Horizons',
        [string]$DevMarker = 'hot-deploy'
    )
    $state = [pscustomobject]@{
        Inspectable   = $false
        FormalRunning = $false
        DevRunning    = $false
        FormalPids    = @()
        DevPids       = @()
        Error         = ''
    }
    try {
        $procs = @(Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" -ErrorAction Stop)
        $state.Inspectable = $true
        foreach ($p in $procs) {
            $cl = [string]$p.CommandLine
            if (-not $cl) { continue }
            if ($cl.IndexOf($DevMarker, [StringComparison]::OrdinalIgnoreCase) -ge 0) {
                $state.DevRunning = $true
                $state.DevPids += [int]$p.ProcessId
            } elseif ($cl.IndexOf($SourceInstanceName, [StringComparison]::OrdinalIgnoreCase) -ge 0 -or
                      $cl.IndexOf('GT_New_Horizons', [StringComparison]::OrdinalIgnoreCase) -ge 0) {
                $state.FormalRunning = $true
                $state.FormalPids += [int]$p.ProcessId
            }
        }
    } catch {
        $state.Inspectable = $false
        $state.Error = $_.Exception.Message
    }
    return $state
}

function Get-HotDeployHotPaths {
    param([string]$WorkRoot)
    return [pscustomobject]@{
        WorkRoot       = $WorkRoot
        HotRoot        = Join-Path $WorkRoot 'hot'
        HotClassesDir  = Join-Path $WorkRoot 'hot\classes'
        HotStagingDir  = Join-Path $WorkRoot 'hot\.staging'
        StagingClasses = Join-Path $WorkRoot 'hot\.staging\classes'
        ManifestFile   = Join-Path $WorkRoot 'hot\sync-manifest.json'
        PropsFile      = Join-Path $WorkRoot 'conf\hotswap-agent.properties'
        LayoutFile     = Join-Path $WorkRoot 'conf\dev-layout.json'
        LogDir         = Join-Path $WorkRoot 'logs'
        HsaLogFile     = Join-Path $WorkRoot 'logs\hotswap-agent.log'
        DownloadsDir   = Join-Path $WorkRoot 'downloads'
    }
}

function Join-HotDeployLogPath {
    param([string]$WorkRoot)
    return (Join-Path $WorkRoot 'logs\hotswap-agent.log')
}

function Get-HotDeployRelativePath {
    param([string]$Base, [string]$Full)
    $b = [IO.Path]::GetFullPath($Base).TrimEnd('\') + '\'
    $f = [IO.Path]::GetFullPath($Full)
    if (-not $f.StartsWith($b, [StringComparison]::OrdinalIgnoreCase)) {
        throw "'$Full' is not inside '$Base'"
    }
    return $f.Substring($b.Length)
}
