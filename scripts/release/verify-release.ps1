param([Parameter(Mandatory=$true)][string]$Version, [string]$Root = (Join-Path $PSScriptRoot '..\..'))
$ErrorActionPreference = 'Stop'
if ($Version -notmatch '^\d+\.\d+\.\d+\.\d+$') { throw 'Version must be four-part' }
$root = (Resolve-Path -LiteralPath $Root).Path
$versionFile = Join-Path $root 'VERSION'
$notes = Join-Path $root "docs/releases/v$Version.md"
$workflow = Join-Path $root '.github/workflows/release.yml'
if (-not (Test-Path -LiteralPath $versionFile)) { throw 'VERSION missing' }
$expected = (Get-Content -LiteralPath $versionFile -Raw).Trim()
if ($expected -ne $Version) { throw "VERSION $expected != release $Version" }
if (-not (Test-Path -LiteralPath $notes) -or (Get-Item -LiteralPath $notes).Length -eq 0) { throw 'release notes missing or empty' }
if (-not (Test-Path -LiteralPath $workflow)) { throw 'release.yml missing' }
$text = Get-Content -LiteralPath $notes -Raw
foreach ($section in '新增','修复','已知限制','未实机','数据升级','回滚') { if ($text -notmatch $section) { throw "release notes missing section $section" } }
$wf = Get-Content -LiteralPath $workflow -Raw
if ($wf -notmatch 'v\*' -or $wf -notmatch 'rtsPureTest' -or $wf -notmatch 'r2Test') { throw 'release workflow gates incomplete' }
Write-Output "verified $Version at $root (static check only; no tag/build/upload)"
