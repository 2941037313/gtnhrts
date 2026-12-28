[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$Version,
    [ValidateSet('jar', 'reobfJar')][string]$Task = 'jar',
    [string]$ReleaseTag = '',
    [switch]$AllowDirty,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if ($Version -notmatch '^\d+\.\d+\.\d+\.\d+$') { throw 'package-r2: Version must be four-part A.B.C.D' }
$versionFile = Join-Path $root 'VERSION'
if (-not (Test-Path -LiteralPath $versionFile -PathType Leaf)) { throw 'package-r2: VERSION missing' }
$current = (Get-Content -LiteralPath $versionFile -Raw -Encoding UTF8).Trim()
if ($current -ne $Version) { throw "package-r2: VERSION $current must equal -Version $Version; update release version through P148 flow first" }
$notesPath = Join-Path $root "docs/releases/v$Version.md"
if (-not (Test-Path -LiteralPath $notesPath -PathType Leaf) -or (Get-Item -LiteralPath $notesPath).Length -eq 0) {
    throw "package-r2: release notes missing or empty: docs/releases/v$Version.md"
}
$notes = Get-Content -LiteralPath $notesPath -Raw -Encoding UTF8
foreach ($section in @('新增', '修复', '已知限制', '未实机', '数据升级', '回滚')) {
    if ($notes -notmatch $section) { throw "package-r2: release notes missing section $section" }
}
$tag = $ReleaseTag
if (-not $tag -and $env:GITHUB_REF_NAME -like 'v*') { $tag = $env:GITHUB_REF_NAME }
if ($tag) {
    if ($tag -ne "v$Version") { throw "package-r2: ReleaseTag $tag must equal v$Version" }
    & git -C $root rev-parse -q --verify "refs/tags/$tag^{commit}" *> $null
    if ($LASTEXITCODE -ne 0) { throw "package-r2: Release tag $tag does not exist" }
}
$jarPath = Join-Path $root "build/libs/gtnhrts-$Version.jar"
if ($DryRun) {
    Write-Output "DRY-RUN package-r2.ps1 version=$Version task=$Task jar=$jarPath"
    Write-Output "DRY-RUN would run: gradlew.bat -PrtsPackageVersion=$Version $Task --console=plain"
    return
}
if (-not $AllowDirty) {
    $dirty = $null
    try { $dirty = & git -C $root status --porcelain 2>$null } catch { $dirty = $null }
    if ($LASTEXITCODE -eq 0 -and $dirty) { throw 'package-r2: working tree is dirty; commit/stash first or pass -AllowDirty' }
}
Push-Location -LiteralPath $root
try {
    & .\gradlew.bat "-PrtsPackageVersion=$Version" $Task --console=plain
    if ($LASTEXITCODE -ne 0) { throw "package-r2: Gradle $Task failed for $Version (exit $LASTEXITCODE)" }
    $candidates = @(Get-ChildItem -LiteralPath (Join-Path $root 'build/libs') -Filter 'gtnhrts-*.jar' -File |
        Where-Object { $_.Name -match '^gtnhrts-\d+\.\d+\.\d+\.\d+\.jar$' })
    if ($candidates.Count -ne 1 -or $candidates[0].Name -ne "gtnhrts-$Version.jar") {
        throw "package-r2: expected exactly one candidate build/libs/gtnhrts-$Version.jar; found $($candidates.Name -join ', ')"
    }
    $jar = $candidates[0]
    $verify = & (Join-Path $root 'scripts/verify-jar.ps1') -Jar $jar.FullName -Version $Version -Root $root
    if ($null -eq $verify -or $verify.Version -ne $Version -or $verify.Sha256 -notmatch '^[0-9a-f]{64}$') {
        throw "package-r2: verify-jar did not return a valid result for $($jar.Name)"
    }
    $shaPath = "$($jar.FullName).sha256"
    $tmp = "$shaPath.$([guid]::NewGuid()).tmp"
    try {
        [IO.File]::WriteAllText($tmp, ("$($verify.Sha256)  $($jar.Name)`n"), [Text.UTF8Encoding]::new($false))
        Move-Item -LiteralPath $tmp -Destination $shaPath -Force
    } finally {
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Force }
    }
    Write-Output $jar.FullName
    Write-Output $shaPath
} finally {
    Pop-Location
}
