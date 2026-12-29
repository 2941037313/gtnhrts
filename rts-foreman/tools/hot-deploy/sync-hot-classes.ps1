#requires -Version 5.1
<#
.SYNOPSIS
Extract the reobfuscated (SRG) mod jar into the stable hot-swap directory and
apply only the classes that actually changed.

.DESCRIPTION
The production/dev Prism instance loads rtsforeman-<version>.jar built by
`gradlew build` (reobfuscated to SRG names). It does NOT load build/classes.
This script therefore takes build/libs/rtsforeman-0.0.3.jar (never -dev.jar or
-sources.jar), extracts every .class into .work/hot-deploy/hot/.staging/classes,
validates that the bytecode looks SRG-remapped (field_/func_ markers), then:

  * first run / -Clean : populates hot/classes with all classes
  * later runs         : moves only added/changed .class files into hot/classes
                         (atomic same-volume rename; HSA's NIO watcher sees CREATE)
  * removed classes    : deleted from hot/classes (already-loaded classes stay
                         loaded in the JVM; a restart is required to really drop them)

Nothing is ever written into the formal instance. Non-class resources (HTML,
mixin json, lang, ...) are intentionally NOT synced: see README limitations.

.PARAMETER Jar
Path to the reobf mod jar. Default: <repo>/build/libs/rtsforeman-0.0.3.jar
(or the single rtsforeman-*.jar that is neither -dev nor -sources).

.PARAMETER DryRun
Extract + validate + diff into hot/.staging, but do not touch hot/classes and
do not write the manifest. Idempotent and safe while the game is running.

.PARAMETER Clean
Delete hot/classes and repopulate everything from the jar. Use only while the
dev game is NOT running (many classes would be reloaded at once otherwise).
#>
[CmdletBinding()]
param(
    [string]$Jar,
    [string]$WorkRoot,
    [switch]$Clean,
    [switch]$DryRun,
    [switch]$NoSrgCheck,
    [switch]$Force,
    [switch]$ListChanged
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'hot-deploy-common.ps1')
Add-Type -AssemblyName System.IO.Compression.FileSystem

$d = Get-HotDeployDefaults -WorkRoot $WorkRoot
$workRoot = $d.WorkRoot
$repoRoot = $d.RepoRoot
$paths = Get-HotDeployHotPaths -WorkRoot $workRoot

Write-Host 'RTS Foreman hot-deploy: sync-hot-classes'
Write-Host "  work root : $workRoot"
Write-Host "  hot classes: $($paths.HotClassesDir)"
Write-Host "  mode      : $(if ($DryRun) { 'DRY RUN (hot/classes untouched)' } else { 'apply' })"

# ---------------------------------------------------------------------------
# Resolve and inspect the source jar
# ---------------------------------------------------------------------------
if (-not $Jar) {
    $defaultJar = Join-Path $repoRoot 'build\libs\rtsforeman-0.0.3.jar'
    if (Test-Path -LiteralPath $defaultJar) {
        $Jar = $defaultJar
    } else {
        $libs = Join-Path $repoRoot 'build\libs'
        $candidates = @()
        if (Test-Path -LiteralPath $libs) {
            $candidates = @(Get-ChildItem -LiteralPath $libs -File -Filter 'rtsforeman-*.jar' |
                Where-Object { $_.Name -notmatch '-(dev|sources)\.jar$' } | Sort-Object LastWriteTime -Descending)
        }
        if ($candidates.Count -eq 1) {
            $Jar = $candidates[0].FullName
        } else {
            $names = ($candidates | ForEach-Object { $_.Name }) -join ', '
            throw "Default jar not found: $defaultJar. Build with 'gradlew build' first, or pass -Jar <path>. Other candidates: [$names]"
        }
    }
} else {
    if (-not [IO.Path]::IsPathRooted($Jar)) { $Jar = Join-Path (Get-Location).Path $Jar }
    $Jar = [IO.Path]::GetFullPath($Jar)
}
if (-not (Test-Path -LiteralPath $Jar)) { throw "Jar not found: $Jar" }
if ($Jar -match '-(dev|sources)\.jar$') {
    throw "Refusing '$Jar': -dev.jar uses MCP names and -sources.jar is not runnable. Pass the reobfuscated build/libs/rtsforeman-<version>.jar."
}
$jarItem = Get-Item -LiteralPath $Jar
$jarSha = Get-HotDeployFileSha256 -Path $Jar
Write-Host "  jar       : $($jarItem.FullName)"
Write-Host "  jar size  : $($jarItem.Length) bytes, mtime $($jarItem.LastWriteTime.ToString('yyyy-MM-dd HH:mm:ss'))"
Write-Host "  jar sha256: $jarSha"

# Is a dev game using this work root running? (best effort; CIM can be denied)
$ps = Get-HotDeployProcessState
if ($ps.DevRunning) {
    Write-Host "  NOTE: a Java process with 'hot-deploy' in its command line is running (PID $($ps.DevPids -join ', '))."
} elseif (-not $ps.Inspectable) {
    Write-Host '  NOTE: process check unavailable (cannot read process command lines).'
}

# ---------------------------------------------------------------------------
# Extract into staging (outside the watched directory)
# ---------------------------------------------------------------------------
if (Test-Path -LiteralPath $paths.HotStagingDir) {
    Remove-Item -LiteralPath $paths.HotStagingDir -Recurse -Force
}
Ensure-HotDeployDirectory -Path $paths.StagingClasses

$zip = [IO.Compression.ZipFile]::OpenRead($Jar)
$allClassEntries = 0
$extracted = 0
try {
    foreach ($entry in $zip.Entries) {
        if ($entry.FullName -notmatch '\.class$') { continue }
        if ($entry.FullName -match '^META-INF/') { continue }
        $allClassEntries++
        $rel = $entry.FullName -replace '/', '\'
        if ($rel -match '(^|\\)\.\.(\\|$)' -or [IO.Path]::IsPathRooted($rel)) {
            throw "Refusing unsafe zip entry path: $($entry.FullName)"
        }
        $dest = Join-Path $paths.StagingClasses $rel
        $destDir = Split-Path -Parent $dest
        if (-not (Test-Path -LiteralPath $destDir)) { New-Item -ItemType Directory -Force -Path $destDir | Out-Null }
        [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $dest, $true)
        $extracted++
    }
} finally {
    $zip.Dispose()
}
Write-Host "  extracted : $extracted class file(s) from $allClassEntries .class entries (ignoring META-INF/)"

if ($extracted -eq 0) { throw "No classes found in '$Jar'. Is this the right jar?" }

$stagedFiles = @(Get-ChildItem -LiteralPath $paths.StagingClasses -Recurse -File -Filter '*.class' | Sort-Object FullName)
$modClasses = @($stagedFiles | Where-Object { $_.FullName.Substring($paths.StagingClasses.Length + 1) -like 'com\rtsforeman\*' })
if ($modClasses.Count -eq 0) {
    throw "Jar '$Jar' contains no com/rtsforeman/*.class classes; it does not look like the RTS Foreman mod jar."
}

# ---------------------------------------------------------------------------
# Validate that this is the reobfuscated jar, not MCP-named dev output
# ---------------------------------------------------------------------------
$latin = [Text.Encoding]::GetEncoding(28591)
$srgRegex = [regex]'(?:field|func)_\d+_[A-Za-z0-9_]+'
$srgClasses = 0
$srgMatches = 0
$srgExamples = New-Object System.Collections.Generic.List[string]
foreach ($f in $stagedFiles) {
    $text = $latin.GetString([IO.File]::ReadAllBytes($f.FullName))
    $ms = $srgRegex.Matches($text)
    if ($ms.Count -gt 0) {
        $srgClasses++
        $srgMatches += $ms.Count
        if ($srgExamples.Count -lt 6) {
            $seen = @{}
            foreach ($m in $ms) {
                if (-not $seen.ContainsKey($m.Value)) {
                    $seen[$m.Value] = $true
                    if ($srgExamples.Count -lt 6) { $srgExamples.Add($m.Value) }
                }
            }
        }
    }
}
Write-Host "  SRG check : $srgMatches field_/func_ marker(s) in $srgClasses of $($stagedFiles.Count) class(es) (heuristic)"
if ($srgExamples.Count -gt 0) { Write-Host "  examples  : $(($srgExamples | Select-Object -Unique) -join ', ')" }
if ($srgClasses -eq 0) {
    if ($NoSrgCheck) {
        Write-Host '  WARN: no SRG markers found, continuing because -NoSrgCheck was given. The production instance cannot load MCP-named classes.'
    } else {
        throw "No SRG field_/func_ markers were found in '$Jar'. This looks like a dev/MCP jar; the production instance loads SRG names and cannot use it. Use the reobfuscated build/libs/rtsforeman-<version>.jar (or pass -NoSrgCheck if you really know what you are doing)."
    }
}

# ---------------------------------------------------------------------------
# Diff against hot/classes
# ---------------------------------------------------------------------------
$existing = @{}
if (Test-Path -LiteralPath $paths.HotClassesDir) {
    foreach ($f in @(Get-ChildItem -LiteralPath $paths.HotClassesDir -Recurse -File -Filter '*.class' -ErrorAction SilentlyContinue)) {
        $rel = Get-HotDeployRelativePath -Base $paths.HotClassesDir -Full $f.FullName
        $existing[$rel] = Get-HotDeployFileSha256 -Path $f.FullName
    }
}
Write-Host "  hot before: $($existing.Count) class file(s)"

$added = New-Object System.Collections.Generic.List[string]
$changed = New-Object System.Collections.Generic.List[string]
$unchanged = 0
$stagedRel = @{}
foreach ($f in $stagedFiles) {
    $rel = Get-HotDeployRelativePath -Base $paths.StagingClasses -Full $f.FullName
    $stagedRel[$rel] = $true
    $sha = Get-HotDeployFileSha256 -Path $f.FullName
    if (-not $existing.ContainsKey($rel)) {
        $added.Add($rel)
    } elseif ($existing[$rel] -ne $sha) {
        $changed.Add($rel)
    } else {
        $unchanged++
    }
}
$removed = New-Object System.Collections.Generic.List[string]
foreach ($rel in $existing.Keys) {
    if (-not $stagedRel.ContainsKey($rel)) { $removed.Add($rel) }
}
$added = @($added | Sort-Object)
$changed = @($changed | Sort-Object)
$removed = @($removed | Sort-Object)

Write-Host "  diff      : $($added.Count) added, $($changed.Count) changed, $($removed.Count) removed, $unchanged unchanged"

if ($ListChanged) {
    foreach ($r in $changed) { Write-Host "    ~ $r" }
    foreach ($r in $added) { Write-Host "    + $r" }
    foreach ($r in $removed) { Write-Host "    - $r" }
}

if ($Clean -and $existing.Count -eq 0 -and $added.Count -eq 0) {
    Write-Host '  (nothing to clean)'
}

# Guard against repopulating/cleaning while the dev game is running: that would
# emit CREATE events for every class and HSA would try to redefine all loaded ones.
if (-not $DryRun -and $ps.DevRunning) {
    if ($Clean -or $existing.Count -eq 0) {
        if (-not $Force) {
            throw "The dev game appears to be running (PID $($ps.DevPids -join ', ')). Refusing -Clean / first-time sync while it is running (it would emit CREATE for every class). Close the game, or pass -Force if you accept the risk."
        }
        Write-Host '  WARN: -Clean/first-time sync while the dev game appears to be running (-Force). Many classes may be reloaded at once.'
    }
}

# ---------------------------------------------------------------------------
# Apply (or report in DryRun)
# ---------------------------------------------------------------------------
if ($DryRun) {
    Write-Host ''
    Write-Host 'DRY RUN: hot/classes was not modified. Planned actions:'
    if ($Clean) {
        Write-Host "  would delete all $($existing.Count) existing hot class file(s), then copy all $($stagedFiles.Count) extracted class file(s)"
    } else {
        Write-Host "  would copy (same-volume move) $($added.Count + $changed.Count) changed class file(s) into hot/classes"
        Write-Host "  would delete $($removed.Count) obsolete class file(s) from hot/classes"
    }
    Write-Host "  staging kept for inspection at: $($paths.StagingClasses)"
    if ($changed.Count + $added.Count -eq 0 -and -not $Clean) {
        Write-Host '  => already in sync; a real run would write nothing to hot/classes (HSA would not be triggered).'
    }
    Write-Host '  No manifest was written.'
    exit 0
}

$toApply = @()
if ($Clean) {
    # hot/classes contains only real class files/directories (no junctions);
    # remove the .class files so that every class is re-created (CREATE events).
    if (Test-Path -LiteralPath $paths.HotClassesDir) {
        foreach ($f in @(Get-ChildItem -LiteralPath $paths.HotClassesDir -Recurse -File -Filter '*.class' -ErrorAction SilentlyContinue)) {
            Remove-Item -LiteralPath $f.FullName -Force
        }
        # prune empty subdirectories
        Get-ChildItem -LiteralPath $paths.HotClassesDir -Recurse -Directory -ErrorAction SilentlyContinue |
            Sort-Object { $_.FullName.Length } -Descending |
            ForEach-Object { if (@(Get-ChildItem -LiteralPath $_.FullName -Force -ErrorAction SilentlyContinue).Count -eq 0) { Remove-Item -LiteralPath $_.FullName -Force } }
    }
    $toApply = @($stagedFiles | ForEach-Object { Get-HotDeployRelativePath -Base $paths.StagingClasses -Full $_.FullName })
    Ensure-HotDeployDirectory -Path $paths.HotClassesDir
} else {
    $toApply = @($added) + @($changed)
}

if ($toApply.Count -eq 0) {
    Write-Host ''
    Write-Host 'Already in sync: no class file was written to hot/classes (HSA is not triggered).'
} else {
    $applied = 0
    foreach ($rel in $toApply) {
        $src = Join-Path $paths.StagingClasses $rel
        $dst = Join-Path $paths.HotClassesDir $rel
        $dstDir = Split-Path -Parent $dst
        if (-not (Test-Path -LiteralPath $dstDir)) { New-Item -ItemType Directory -Force -Path $dstDir | Out-Null }
        # Files stay on the same volume (.work/hot-deploy): Move-Item -Force is a
        # rename/replace, so HSA never reads a half-written .class file.
        Move-Item -LiteralPath $src -Destination $dst -Force
        if (-not (Test-Path -LiteralPath $dst)) { throw "Failed to place hot class: $dst" }
        $applied++
    }
    foreach ($rel in $removed) {
        $dst = Join-Path $paths.HotClassesDir $rel
        if (Test-Path -LiteralPath $dst) { Remove-Item -LiteralPath $dst -Force }
    }
    Write-Host ''
    Write-Host "Applied: $applied class file(s) written to hot/classes; $($removed.Count) removed."
    if ($applied -gt 0) {
        Write-Host 'If the dev game is running with HSA attached, the NIO watcher should reload the already-loaded classes.'
        Write-Host "Watch: $($paths.HsaLogFile)"
        Write-Host "  expect lines containing 'Reloading classes [com.rtsforeman...] (autoHotswap)' and '... reloaded classes'."
        Write-Host 'If nothing happens (HSA not attached, class not loaded yet, or first-time sync after launch), restart the dev instance.'
    }
}

# ---------------------------------------------------------------------------
# Manifest + cleanup
# ---------------------------------------------------------------------------
$manifest = [ordered]@{
    schema            = 1
    syncedAt          = (Get-Date).ToString('o')
    jar               = $Jar
    jarSize           = $jarItem.Length
    jarLastWriteTime  = $jarItem.LastWriteTime.ToString('o')
    jarSha256         = $jarSha
    hotClassesDir     = $paths.HotClassesDir
    totalClasses      = $stagedFiles.Count
    srgMarkerClasses  = $srgClasses
    srgMarkerMatches  = $srgMatches
    srgExamples       = @($srgExamples | Select-Object -Unique)
    added             = @($added)
    changed           = @($changed)
    removed           = @($removed)
    applied           = @($toApply)
    clean             = [bool]$Clean
    appliedCount      = @($toApply).Count
}
$manifestJson = ($manifest | ConvertTo-Json -Depth 5)
Write-HotDeployUtf8File -Path $paths.ManifestFile -Text ($manifestJson + "`r`n")
Write-Host "  manifest  : $($paths.ManifestFile)"
Write-Host "  jar sha256: $jarSha (kept in the manifest to match logs/builds)"

# Staging is only needed during apply; remove it so no stale class files linger.
try { Remove-Item -LiteralPath $paths.HotStagingDir -Recurse -Force -ErrorAction SilentlyContinue } catch { }
exit 0
