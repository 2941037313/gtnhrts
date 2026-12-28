[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$Instance,
    [Parameter(Mandatory = $true)][string]$Jar,
    [string]$ExpectedSha256 = '',
    [string]$BackupRoot = '',
    [int]$WaitForExitSeconds = 0,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem

# Explicit invocation only. Never called from package.ps1/package-r2.ps1/CI; never kills Java.
if (-not (Test-Path -LiteralPath $Instance -PathType Container)) { throw "install-r2: instance directory not found: $Instance" }
$instanceFull = (Resolve-Path -LiteralPath $Instance).Path.TrimEnd('\')
$mods = Join-Path $instanceFull 'mods'
if (-not (Test-Path -LiteralPath $mods -PathType Container)) { throw "install-r2: mods directory not found: $mods" }
if (-not (Test-Path -LiteralPath $Jar -PathType Leaf)) { throw "install-r2: JAR not found: $Jar" }
$jarInfo = Get-Item -LiteralPath ((Resolve-Path -LiteralPath $Jar).Path)
$verify = & (Join-Path $PSScriptRoot 'verify-jar.ps1') -Jar $jarInfo.FullName -Sha256 $ExpectedSha256
if ($null -eq $verify -or $verify.Sha256 -notmatch '^[0-9a-f]{64}$') { throw 'install-r2: verify-jar did not return a valid SHA-256' }

function Get-TargetJavaProcesses {
    param([string]$InstancePath)
    $needleBackslash = [regex]::Escape($InstancePath)
    $needleSlash = [regex]::Escape($InstancePath.Replace('\', '/'))
    $processes = $null
    try {
        $processes = Get-CimInstance Win32_Process -Filter "Name = 'java.exe' OR Name = 'javaw.exe'" -ErrorAction Stop
    } catch {
        throw "install-r2: cannot inspect Java processes safely: $($_.Exception.Message)"
    }
    return @($processes | Where-Object {
        $_.CommandLine -and ($_.CommandLine -match $needleBackslash -or $_.CommandLine -match $needleSlash)
    })
}

function Test-OwnOrLegacyJar {
    param([string]$Path)
    $leaf = Split-Path -Leaf $Path
    if ($leaf -match '^(?i)(gtnhrts|rtsbuilding).*\.jar$') { return $true }
    try {
        $zip = [System.IO.Compression.ZipFile]::OpenRead($Path)
        try {
            $entry = $zip.GetEntry('mcmod.info')
            if ($null -eq $entry) { return $false }
            $reader = New-Object System.IO.StreamReader($entry.Open(), [System.Text.Encoding]::UTF8)
            try { $json = $reader.ReadToEnd() | ConvertFrom-Json } finally { $reader.Dispose() }
            foreach ($mod in @($json.modList)) {
                if ([string]$mod.modid -in @('gtnhrts', 'rtsbuilding')) { return $true }
            }
        } finally { $zip.Dispose() }
    } catch { return $false }
    return $false
}

$deadline = [DateTime]::UtcNow.AddSeconds([Math]::Max(0, $WaitForExitSeconds))
while ($true) {
    $running = @(Get-TargetJavaProcesses -InstancePath $instanceFull)
    if ($running.Count -eq 0) { break }
    if ([DateTime]::UtcNow -ge $deadline) {
        throw "install-r2: target instance Java process is running (PID $($running.ProcessId -join ',')); close the game yourself and rerun (never kills processes, WaitForExitSeconds=$WaitForExitSeconds)"
    }
    Start-Sleep -Seconds 2
}

$existing = @(Get-ChildItem -LiteralPath $mods -Filter '*.jar' -File | Where-Object { Test-OwnOrLegacyJar -Path $_.FullName })
if ($BackupRoot) {
    $backupRootFull = [IO.Path]::GetFullPath($BackupRoot)
    if ($backupRootFull.StartsWith($mods.TrimEnd('\') + '\', [StringComparison]::OrdinalIgnoreCase)) {
        throw 'install-r2: BackupRoot must be outside the mods directory'
    }
} else {
    $backupRootFull = Join-Path $instanceFull ("gtnhrts-backups\" + (Get-Date -Format 'yyyyMMdd-HHmmss'))
}
$dest = Join-Path $mods $jarInfo.Name
if ($DryRun) {
    Write-Output "DRY-RUN install-r2: would move [$($existing.Name -join ', ')] to $backupRootFull and install $dest (sha256 $($verify.Sha256)); no files changed"
    return
}

$backupDirCreated = $false
$moved = @()
$installed = $false
$tmpDest = $null
try {
    if ($existing.Count -gt 0) {
        if (-not (Test-Path -LiteralPath $backupRootFull)) { New-Item -ItemType Directory -Path $backupRootFull -Force | Out-Null; $backupDirCreated = $true }
        $manifestLines = New-Object System.Collections.Generic.List[string]
        foreach ($old in $existing) {
            $oldHash = (Get-FileHash -LiteralPath $old.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
            $target = Join-Path $backupRootFull $old.Name
            if (Test-Path -LiteralPath $target) { throw "install-r2: backup target already exists: $target" }
            Move-Item -LiteralPath $old.FullName -Destination $target
            $moved += [pscustomobject]@{ Original = $old.FullName; Backup = $target }
            $manifestLines.Add("$($old.Name)|$oldHash|$target") | Out-Null
        }
        [IO.File]::WriteAllLines((Join-Path $backupRootFull 'backup-manifest.txt'), $manifestLines, [Text.UTF8Encoding]::new($false))
    }
    if (Test-Path -LiteralPath $dest) { throw "install-r2: destination already exists after moving old JARs: $dest" }
    $tmpDest = Join-Path $mods (".$($jarInfo.Name).$([guid]::NewGuid()).tmp")
    Copy-Item -LiteralPath $jarInfo.FullName -Destination $tmpDest -Force
    $tmpHash = (Get-FileHash -LiteralPath $tmpDest -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($tmpHash -ne $verify.Sha256) { throw "install-r2: copied staging JAR SHA-256 mismatch ($tmpHash != $($verify.Sha256))" }
    Move-Item -LiteralPath $tmpDest -Destination $dest
    $tmpDest = $null
    $installed = $true
    $installedHash = (Get-FileHash -LiteralPath $dest -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($installedHash -ne $verify.Sha256) { throw "install-r2: installed JAR SHA-256 mismatch ($installedHash != $($verify.Sha256))" }
    $ownAfter = @(Get-ChildItem -LiteralPath $mods -Filter '*.jar' -File | Where-Object { Test-OwnOrLegacyJar -Path $_.FullName })
    if ($ownAfter.Count -ne 1 -or $ownAfter[0].FullName -ne $dest) {
        throw "install-r2: expected exactly one enabled gtnhrts JAR in mods after install; found $($ownAfter.Name -join ', ')"
    }
    Write-Output "installed: $dest"
    Write-Output "sha256: $installedHash"
    Write-Output "version: $($verify.Version)"
    if ($existing.Count -gt 0) { Write-Output "backup: $backupRootFull" }
} catch {
    if ($installed -and (Test-Path -LiteralPath $dest)) { Remove-Item -LiteralPath $dest -Force -ErrorAction SilentlyContinue }
    if ($tmpDest -and (Test-Path -LiteralPath $tmpDest)) { Remove-Item -LiteralPath $tmpDest -Force -ErrorAction SilentlyContinue }
    foreach ($entry in $moved) {
        if ((Test-Path -LiteralPath $entry.Backup) -and -not (Test-Path -LiteralPath $entry.Original)) {
            Move-Item -LiteralPath $entry.Backup -Destination $entry.Original -Force -ErrorAction SilentlyContinue
        }
    }
    throw
}
