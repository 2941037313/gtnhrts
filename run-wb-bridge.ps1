# 启动 gtnhrts <-> WorkBuddy MCP 协议桥
# 前置：游戏已启动，且在 gtnhrts UI 里开启了本地 HTTP API（默认端口 25575）
# 本脚本只启动桥接进程，不碰游戏、不打包。

$ErrorActionPreference = 'Stop'
$dir = Split-Path -Parent $MyInvocation.MyCommand.Path
$script = Join-Path $dir 'wb-mcp-bridge.py'

Write-Host "=== gtnhrts MCP bridge ===" -ForegroundColor Cyan
Write-Host "Bridge: http://127.0.0.1:25576/mcp  (WB 连接这个)"
Write-Host "Target: http://127.0.0.1:25575/api/v1  (gtnhrts 游戏内 API)"
Write-Host ""

# 检查 25576 是否已被占用
$busy = Get-NetTCPConnection -LocalPort 25576 -State Listen -ErrorAction SilentlyContinue
if ($busy) {
    Write-Host "[!] 端口 25576 已被占用，桥可能已在运行。" -ForegroundColor Yellow
    Write-Host "    进程 PID: $($busy.OwningProcess -join ', ')" -ForegroundColor Yellow
    exit 1
}

# 检查 gtnhrts 是否在线（仅提醒，不阻断）
try {
    $health = Invoke-RestMethod -Uri 'http://127.0.0.1:25575/api/v1/health' -TimeoutSec 3
    Write-Host "[OK] gtnhrts 在线: mod=$($health.mod) version=$($health.version) inWorld=$($health.inWorld)" -ForegroundColor Green
} catch {
    Write-Host "[!] 当前连不上 gtnhrts (25575)。桥仍会启动，但工具调用会失败。" -ForegroundColor Yellow
    Write-Host "    请先启动游戏，并在 gtnhrts UI 里开启本地 HTTP API。" -ForegroundColor Yellow
}

Write-Host ""
Write-Host "启动桥接服务（Ctrl+C 停止）..." -ForegroundColor Cyan
python $script
