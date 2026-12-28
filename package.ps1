[CmdletBinding()]
param(
    [string]$Series = '',
    [string]$RtsPackageVersion = '',
    [string]$ReleaseTag = '',
    [switch]$NoVersionBump,
    [switch]$AllowDirty,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'

function ConvertTo-FourPartVersion {
    param([string]$Text, [string]$Name)
    if ($null -eq $Text) { throw "$Name is missing" }
    $value = $Text.Trim()
    if ($value -match '^[vV]') { $value = $value.Substring(1) }
    if ($value -notmatch '^\d+\.\d+\.\d+(?:\.\d+)?$') { throw "$Name must be A.B.C or A.B.C.D (found '$Text')" }
    $parts = @($value.Split('.') | ForEach-Object { [int]$_ })
    if ($parts.Count -eq 3) { $parts += 0 }
    if (($parts | Where-Object { $_ -lt 0 }).Count -gt 0) { throw "$Name must be non-negative" }
    return ($parts -join '.')
}

function Get-NextRevisionVersion {
    param([string]$Version)
    $parts = @($Version.Split('.') | ForEach-Object { [int]$_ })
    if ($parts[3] -ge [int]::MaxValue) { throw 'VERSION fourth part overflow' }
    return "$($parts[0]).$($parts[1]).$($parts[2]).$($parts[3] + 1)"
}

function Write-AtomicText {
    param([string]$Path, [string]$Text)
    $tmp = "$Path.$([guid]::NewGuid()).tmp"
    try {
        [IO.File]::WriteAllText($tmp, $Text, [Text.UTF8Encoding]::new($false))
        if (Test-Path -LiteralPath $Path) {
            [IO.File]::Replace($tmp, $Path, [System.Management.Automation.Language.NullString]::Value)
        } else {
            Move-Item -LiteralPath $tmp -Destination $Path
        }
    } finally {
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Force }
    }
}

Push-Location -LiteralPath $PSScriptRoot
try {
    $root = $PSScriptRoot
    $versionFile = Join-Path $root 'VERSION'
    if (-not (Test-Path -LiteralPath $versionFile -PathType Leaf)) { throw 'VERSION missing' }
    $current = ConvertTo-FourPartVersion -Text (Get-Content -LiteralPath $versionFile -Raw -Encoding UTF8) -Name 'VERSION'
    $version = $current
    if ($Series) {
        $seriesBase = ConvertTo-FourPartVersion -Text $Series -Name 'Series'
        if ([version]$current -lt [version]$seriesBase) { $version = $seriesBase }
    }
    if ($RtsPackageVersion) {
        if (-not $NoVersionBump) { throw '-RtsPackageVersion is for explicit release/tag builds and requires -NoVersionBump' }
        $explicit = ConvertTo-FourPartVersion -Text $RtsPackageVersion -Name 'RtsPackageVersion'
        if ($explicit -ne $version) { throw "RtsPackageVersion $explicit must equal VERSION/series target $version" }
        $version = $explicit
    }
    $releaseTag = $ReleaseTag
    if (-not $releaseTag -and $env:GITHUB_REF_NAME -like 'v*') { $releaseTag = $env:GITHUB_REF_NAME }
    if ($releaseTag) {
        if ($releaseTag -ne "v$version") { throw "ReleaseTag $releaseTag must equal v$version" }
        if (-not $NoVersionBump) { throw '-ReleaseTag release builds require -NoVersionBump' }
        $inGit = $false
        try { & git -C $root rev-parse --is-inside-work-tree *> $null; $inGit = ($LASTEXITCODE -eq 0) } catch { $inGit = $false }
        if (-not $inGit) { throw 'ReleaseTag validation requires a git checkout' }
        & git -C $root rev-parse -q --verify "refs/tags/$releaseTag^{commit}" *> $null
        if ($LASTEXITCODE -ne 0) { throw "Release tag $releaseTag does not exist" }
    }

    $notesRelative = "docs/releases/v$version.md"
    $notesPath = Join-Path $root $notesRelative
    if (-not (Test-Path -LiteralPath $notesPath -PathType Leaf) -or (Get-Item -LiteralPath $notesPath).Length -eq 0) {
        throw "Release notes missing or empty: $notesRelative (VERSION target $version)"
    }
    $notes = Get-Content -LiteralPath $notesPath -Raw -Encoding UTF8
    foreach ($section in @('新增', '修复', '已知限制', '未实机', '数据升级', '回滚')) {
        if ($notes -notmatch $section) { throw "Release notes $notesRelative missing section $section" }
    }

    $jar = Join-Path $root "build/libs/gtnhrts-$version.jar"
    if ($DryRun) {
        Write-Output "DRY-RUN package.ps1 version=$version current=$current noVersionBump=$([bool]$NoVersionBump) jar=$jar"
        Write-Output "DRY-RUN would run: gradlew.bat -PrtsPackageVersion=$version reobfJar --console=plain"
        return
    }

    if (-not $AllowDirty) {
        $gitCheck = $null
        try { $gitCheck = & git -C $root status --porcelain 2>$null } catch { $gitCheck = $null }
        if ($LASTEXITCODE -eq 0 -and $gitCheck) { throw 'Working tree is dirty; commit/stash first or pass -AllowDirty for a local non-release package' }
    }

    $lockDir = [IO.Directory]::CreateDirectory((Join-Path $root '.gradle'))
    $lockPath = Join-Path $lockDir.FullName 'rts-package.lock'
    $lock = [IO.File]::Open($lockPath, 'OpenOrCreate', 'ReadWrite', 'None')
    try {
        & .\gradlew.bat "-PrtsPackageVersion=$version" reobfJar --console=plain
        if ($LASTEXITCODE -ne 0) { throw "Gradle failed to package $version (exit $LASTEXITCODE)" }

        $libs = Join-Path $root 'build/libs'
        $candidates = @(Get-ChildItem -LiteralPath $libs -Filter 'gtnhrts-*.jar' -File |
            Where-Object { $_.Name -match '^gtnhrts-\d+\.\d+\.\d+\.\d+\.jar$' })
        if ($candidates.Count -ne 1 -or $candidates[0].Name -ne "gtnhrts-$version.jar") {
            throw "Expected exactly one candidate build/libs/gtnhrts-$version.jar; found $($candidates.Name -join ', ')"
        }
        $jar = $candidates[0]
        $verify = & (Join-Path $root 'scripts\verify-jar.ps1') -Jar $jar.FullName -Version $version -Root $root
        if ($null -eq $verify -or $verify.Version -ne $version -or $verify.Sha256 -notmatch '^[0-9a-f]{64}$') {
            throw "verify-jar did not return a valid result for $($jar.Name)"
        }
        $shaPath = "$($jar.FullName).sha256"
        Write-AtomicText -Path $shaPath -Text ("$($verify.Sha256)  $($jar.Name)`n")

        if (-not $NoVersionBump) {
            $next = Get-NextRevisionVersion -Version $version
            Write-AtomicText -Path $versionFile -Text ($next + [Environment]::NewLine)
        }
        Write-Output $jar.FullName
        Write-Output $shaPath
    } finally {
        if ($null -ne $lock) { $lock.Dispose() }
    }
} finally {
    Pop-Location
}
