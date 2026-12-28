param(
    [Parameter(Mandatory=$true)][string]$Version,
    [Parameter(Mandatory=$true)][string]$Url,
    [Parameter(Mandatory=$true)][string]$Sha256,
    [Parameter(Mandatory=$true)][string]$McVersion,
    [Parameter(Mandatory=$true)][string]$GtnhRange,
    [Parameter(Mandatory=$true)][string]$NotesUrl,
    [Parameter(Mandatory=$true)][long]$PublishedAt,
    [int]$MinCoreApi = 1,
    [Parameter(Mandatory=$true)][string]$Out
)
$ErrorActionPreference = 'Stop'
if ($Version -notmatch '^\d+\.\d+\.\d+\.\d+$') { throw 'invalid version' }
if ($Url -notmatch '^https://[^@\s]+$' -or $NotesUrl -notmatch '^https://[^@\s]+$') { throw 'manifest URLs must be clean HTTPS' }
if ($Sha256 -notmatch '^[0-9a-f]{64}$') { throw 'sha256 must be 64 lowercase hex' }
if ($GtnhRange -notmatch '^\d+\.\d+\.\d+\.\d+\.\.\d+\.\d+\.\d+\.\d+$') { throw 'gtnhRange must be min..max' }
if ($McVersion -match '[\r\n"]') { throw 'bad mcVersion' }
$manifest = [ordered]@{ version = $Version; mcVersion = $McVersion; gtnhRange = $GtnhRange; url = $Url;
    sha256 = $Sha256; notesUrl = $NotesUrl; publishedAt = $PublishedAt; minCoreApi = $MinCoreApi }
$dir = Split-Path -Parent $Out
if ($dir -and -not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }
$json = $manifest | ConvertTo-Json -Depth 3
Set-Content -LiteralPath $Out -Value $json -Encoding utf8NoBOM
Write-Output $Out
