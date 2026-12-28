[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$Jar,
    [string]$Version = '',
    [string]$Sha256 = '',
    [string]$Root = ''
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem

if (-not (Test-Path -LiteralPath $Jar -PathType Leaf)) {
    throw "verify-jar: JAR not found: $Jar"
}
$resolvedJar = (Resolve-Path -LiteralPath $Jar).Path
$actualSha = (Get-FileHash -LiteralPath $resolvedJar -Algorithm SHA256).Hash.ToLowerInvariant()
if ($Sha256) {
    if ($Sha256 -notmatch '^[0-9a-fA-F]{64}$') { throw 'verify-jar: Sha256 must be 64 hex characters' }
    if ($actualSha -ne $Sha256.ToLowerInvariant()) {
        throw "verify-jar: SHA-256 mismatch for $resolvedJar (expected $($Sha256.ToLowerInvariant()), actual $actualSha)"
    }
}

function Read-JarEntryText {
    param($Archive, [string]$Name)
    $entry = $Archive.GetEntry($Name)
    if ($null -eq $entry) { return $null }
    $reader = New-Object System.IO.StreamReader($entry.Open(), [System.Text.Encoding]::UTF8)
    try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
}

$archive = [System.IO.Compression.ZipFile]::OpenRead($resolvedJar)
try {
    $entryNames = @{}
    foreach ($entry in $archive.Entries) {
        if (-not $entry.FullName.EndsWith('/')) { $entryNames[$entry.FullName] = $true }
    }
    if ($entryNames.Count -eq 0) { throw 'verify-jar: archive is empty' }

    $mcmod = Read-JarEntryText -Archive $archive -Name 'mcmod.info'
    if ($null -eq $mcmod -or $mcmod.Trim().Length -eq 0) { throw 'verify-jar: mcmod.info is missing or empty' }
    try { $mods = $mcmod | ConvertFrom-Json } catch { throw "verify-jar: mcmod.info is not valid JSON: $($_.Exception.Message)" }
    $modList = @($mods.modList)
    if ($modList.Count -ne 1) { throw "verify-jar: mcmod.info must contain exactly one mod entry (found $($modList.Count))" }
    if ([string]$modList[0].modid -cne 'gtnhrts') {
        throw "verify-jar: mcmod.info modid must be exactly gtnhrts (found $([string]$modList[0].modid))"
    }
    $detectedVersion = [string]$modList[0].version
    if ($Version -and $detectedVersion -cne $Version) {
        throw "verify-jar: mcmod.info version $detectedVersion does not match expected $Version"
    }
    if ($detectedVersion -notmatch '^\d+\.\d+\.\d+\.\d+$') {
        throw "verify-jar: mcmod.info version must be four-part (found $detectedVersion)"
    }

    $classNames = @($entryNames.Keys | Where-Object { $_ -like '*.class' })
    if (@($classNames | Where-Object { $_ -like 'com/gtnhrts/rts/*' }).Count -eq 0) {
        throw 'verify-jar: no com/gtnhrts/rts/** classes found in JAR'
    }
    if (@($classNames | Where-Object { $_ -like 'com/gtnhrts/forge/*' }).Count -eq 0) {
        throw 'verify-jar: no com/gtnhrts/forge/** classes found in JAR'
    }
    $legacyClasses = @($classNames | Where-Object {
        $_ -like 'com/gtnhrts/*' -and
        $_ -notlike 'com/gtnhrts/rts/*' -and
        $_ -notlike 'com/gtnhrts/forge/*' -and
        # Gradle injectTags generates this version constant for GtnhRtsMod.
        $_ -cne 'com/gtnhrts/Tags.class' -and
        $_ -ne 'com/gtnhrts/GtnhRtsMod.class'
    })
    if ($legacyClasses.Count -gt 0) {
        throw "verify-jar: legacy/out-of-scope com/gtnhrts classes found (P146 must clean them): $($legacyClasses[0..([Math]::Min(4, $legacyClasses.Count - 1))] -join ', ')"
    }

    $legacyMixins = @($entryNames.Keys | Where-Object {
        $_ -match '(?i)^mixins\.(gtnhrts\.json|rtsbuilding[^/]*\.json|gtnhrts_late\.json)$'
    })
    if ($legacyMixins.Count -gt 0) {
        throw "verify-jar: legacy mixin config resources present: $($legacyMixins -join ', ')"
    }
    $manifestText = Read-JarEntryText -Archive $archive -Name 'META-INF/MANIFEST.MF'
    if ($null -eq $manifestText) { throw 'verify-jar: META-INF/MANIFEST.MF is missing' }
    $attrs = @{}
    $currentKey = $null
    foreach ($rawLine in [regex]::Split($manifestText, "\r?\n")) {
        if ($rawLine.Length -eq 0) { $currentKey = $null; continue }
        if ($rawLine.StartsWith(' ') -and $currentKey) { $attrs[$currentKey] = [string]$attrs[$currentKey] + $rawLine.Substring(1); continue }
        $colon = $rawLine.IndexOf(':')
        if ($colon -gt 0) {
            $currentKey = $rawLine.Substring(0, $colon).Trim()
            $attrs[$currentKey] = $rawLine.Substring($colon + 1).Trim()
        } else { $currentKey = $null }
    }
    $mixinKeys = @($attrs.Keys | Where-Object { $_ -ieq 'MixinConfigs' })
    $mixinConfigs = @()
    if ($mixinKeys.Count -gt 0) {
        $rawMixins = [string]$attrs[$mixinKeys[0]]
        if ($rawMixins.Trim().Length -gt 0) {
            foreach ($token in ($rawMixins -split ',')) {
                $name = $token.Trim()
                if ($name.Length -eq 0) { continue }
                $mixinConfigs += $name
                if ($name -notmatch '^mixins\.gtnhrts\.rts\.[A-Za-z0-9_.-]+\.json$') {
                    throw "verify-jar: MixinConfigs entry is not an R2 rts mixin config: $name"
                }
                if (-not $entryNames.ContainsKey($name)) {
                    throw "verify-jar: MixinConfigs entry is missing from JAR: $name"
                }
            }
        }
    }
    $result = [pscustomobject]@{
        Path = $resolvedJar
        Version = $detectedVersion
        Sha256 = $actualSha
        Entries = $entryNames.Count
        MixinConfigs = @($mixinConfigs)
    }
    Write-Output $result
} finally {
    $archive.Dispose()
}
