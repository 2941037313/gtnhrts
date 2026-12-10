[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
Push-Location -LiteralPath $PSScriptRoot
try {
    $lockDir = [IO.Directory]::CreateDirectory((Join-Path $PSScriptRoot '.gradle'))
    $lockPath = Join-Path $lockDir.FullName 'rts-package.lock'
    # 同一工作区一次只签发一个版本，避免两个构建拿到同一编号。
    $lock = [IO.File]::Open($lockPath, 'OpenOrCreate', 'ReadWrite', 'None')
    try {
        $versionPath = Join-Path $PSScriptRoot 'VERSION'
        $current = [version]([IO.File]::ReadAllText($versionPath).Trim())
        if ($current -eq [version]'0.1.6') {
            $next = '1.6.1'
        } else {
            $next = '{0}.{1}.{2}' -f $current.Major, $current.Minor, ($current.Build + 1)
        }

        & .\gradlew.bat "-PrtsPackageVersion=$next" reobfJar --console=plain
        if ($LASTEXITCODE -ne 0) { throw "Gradle failed to package $next (exit $LASTEXITCODE)" }
        $jar = Get-Item -LiteralPath "build/libs/gtnhrts-$next.jar"
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        $archive = [IO.Compression.ZipFile]::OpenRead($jar.FullName)
        try {
            $reader = [IO.StreamReader]::new($archive.GetEntry('mcmod.info').Open())
            try { $mods = $reader.ReadToEnd() | ConvertFrom-Json } finally { $reader.Dispose() }
            if (-not ($mods.modList | Where-Object { $_.modid -eq 'gtnhrts' -and $_.version -ceq $next })) {
                throw "Unexpected mod version inside $($jar.Name)"
            }
        } finally { $archive.Dispose() }

        $tmp = "$versionPath.$([guid]::NewGuid()).tmp"
        try {
            [IO.File]::WriteAllText($tmp, $next + [Environment]::NewLine, [Text.Encoding]::ASCII)
            [IO.File]::Replace($tmp, $versionPath, [System.Management.Automation.Language.NullString]::Value)
        } finally { if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp } }
        Write-Output $jar.FullName
    } finally { $lock.Dispose() }
} finally { Pop-Location }
