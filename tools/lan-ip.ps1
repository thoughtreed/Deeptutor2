<#
.SYNOPSIS
    打印本机可用于手机访问的局域网地址，便于填进 DeepTutor 移动端。

.DESCRIPTION
    只读脚本：列出所有已启用网卡的 IPv4 地址，并拼出 http://<IP>:<端口>。
    默认端口 3782（DeepTutor Web 前端默认端口）。

.EXAMPLE
    .\lan-ip.ps1
    .\lan-ip.ps1 -Port 3782
#>
[CmdletBinding()]
param(
    [int]$Port = 3782
)

$addresses = Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
    Where-Object {
        $_.IPAddress -notlike "127.*" -and
        $_.IPAddress -notlike "169.254.*" -and
        $_.PrefixOrigin -ne "WellKnown"
    }

if (-not $addresses) {
    Write-Host "没有找到可用的局域网地址。" -ForegroundColor Yellow
    exit 1
}

Write-Host "在手机上填入以下任一地址（手机需与电脑同一 Wi-Fi / 局域网）：" -ForegroundColor Cyan
foreach ($a in $addresses) {
    $alias = (Get-NetAdapter -InterfaceIndex $a.InterfaceIndex -ErrorAction SilentlyContinue).Name
    $hint = if ($alias) { " [$alias]" } else { "" }
    Write-Host ("  http://{0}:{1}{2}" -f $a.IPAddress, $Port, $hint) -ForegroundColor Green
}

$listening = Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue | Select-Object -First 1
Write-Host ""
if ($listening) {
    Write-Host "端口 $Port 已在监听（DeepTutor 看起来正在运行）。" -ForegroundColor Green
} else {
    Write-Host "端口 $Port 当前没有监听：请先在电脑上运行 deeptutor start。" -ForegroundColor Yellow
}

$rule = Get-NetFirewallRule -DisplayName "*DeepTutor*" -ErrorAction SilentlyContinue | Select-Object -First 1
Write-Host ""
if ($rule) {
    Write-Host "已存在防火墙规则：$($rule.DisplayName)" -ForegroundColor Green
} else {
    Write-Host "未发现 DeepTutor 专用防火墙规则。若手机连不上，用管理员身份执行：" -ForegroundColor Yellow
    Write-Host ('  netsh advfirewall firewall add rule name="DeepTutor 3782" dir=in action=allow protocol=TCP localport=' + $Port + ' profile=private') -ForegroundColor Gray
}
