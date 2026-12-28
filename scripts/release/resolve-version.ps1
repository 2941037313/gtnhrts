param([string]$Version, [string]$Tag, [string]$VersionFile = (Join-Path $PSScriptRoot '..\..\VERSION'))
$ErrorActionPreference = 'Stop'
if ($Tag) { if ($Tag -notmatch '^v\d+\.\d+\.\d+(?:\.\d+)?$') { throw 'tag must be vA.B.C or vA.B.C.D' }; $Version = $Tag.Substring(1) }
if (-not $Version -and (Test-Path -LiteralPath $VersionFile)) { $Version = (Get-Content -LiteralPath $VersionFile -Raw).Trim() }
if ($Version -match '^[vV]') { $Version = $Version.Substring(1) }
if ($Version -notmatch '^\d+\.\d+\.\d+(?:\.\d+)?$') { throw 'version must be A.B.C or A.B.C.D' }
$p = $Version.Split('.') | ForEach-Object { [int]$_ }
if ($p.Count -eq 3) { $p += 0 }
if (($p | Where-Object { $_ -gt [int]::MaxValue }).Count -gt 0) { throw 'version overflow' }
$canonical = ($p -join '.')
Write-Output $canonical
