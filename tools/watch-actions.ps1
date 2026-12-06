<#
.SYNOPSIS
    监视 GitHub Actions 的构建进度（不保存任何凭据）。

.DESCRIPTION
    用公开 API 轮询指定仓库的最新 workflow run。未认证时 GitHub 限制 60 次/小时，
    所以默认 5 分钟一次（3 小时的构建约消耗 36 次）。

    私有仓库未认证会返回 404 —— 这种情况请直接在网页看，或先 `gh auth login`。

.EXAMPLE
    .\watch-actions.ps1 -Owner yourname -Repo deeptutor-android
    .\watch-actions.ps1 -Owner yourname -Repo deeptutor-android -PollMinutes 5 -MaxMinutes 200
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$Owner,
    [Parameter(Mandatory = $true)][string]$Repo,
    [int]$PollMinutes = 5,
    [int]$MaxMinutes = 200
)

$headers = @{ "User-Agent" = "deep-tutor-mobile-watch"; "Accept" = "application/vnd.github+json" }
$api = "https://api.github.com/repos/$Owner/$Repo/actions/runs?per_page=5"
$deadline = (Get-Date).AddMinutes($MaxMinutes)
$lastKey = ""

Write-Host "监视 https://github.com/$Owner/$Repo/actions （每 $PollMinutes 分钟一次）" -ForegroundColor Cyan

while ((Get-Date) -lt $deadline) {
    try {
        $resp = Invoke-RestMethod -Uri $api -Headers $headers -TimeoutSec 30
    } catch {
        $msg = $_.Exception.Message
        if ($msg -match "404") {
            Write-Host "404：仓库不存在、是私有仓库（未认证看不到），或 Actions 尚未产生运行记录。" -ForegroundColor Yellow
            return
        }
        Write-Host "请求失败：$msg（稍后重试）" -ForegroundColor Yellow
        Start-Sleep -Seconds ($PollMinutes * 60)
        continue
    }

    if (-not $resp.workflow_runs -or $resp.workflow_runs.Count -eq 0) {
        Write-Host "还没有任何运行记录（tag 可能还没推上去）…"
        Start-Sleep -Seconds ($PollMinutes * 60)
        continue
    }

    $run = $resp.workflow_runs[0]
    $key = "$($run.id):$($run.status):$($run.conclusion)"
    if ($key -ne $lastKey) {
        $lastKey = $key
        $stamp = Get-Date -Format "HH:mm:ss"
        $line = "[$stamp] #$($run.run_number) $($run.name)  status=$($run.status)  conclusion=$($run.conclusion)"
        switch ($run.conclusion) {
            "success" { Write-Host $line -ForegroundColor Green }
            "failure" { Write-Host $line -ForegroundColor Red }
            "cancelled" { Write-Host $line -ForegroundColor Yellow }
            default { Write-Host $line }
        }
        Write-Host "    $($run.html_url)"
        Write-Host "    分支/标签: $($run.head_branch)  创建: $($run.created_at)"
    }

    if ($run.status -eq "completed") {
        Write-Host ""
        if ($run.conclusion -eq "success") {
            Write-Host "构建成功。产物在 run 页面底部的 Artifacts：DeepTutor-Mobile-single-apk" -ForegroundColor Green
        } else {
            Write-Host "构建未成功（$($run.conclusion)）。把失败步骤的日志贴给我，我据此改脚本。" -ForegroundColor Red
        }
        return
    }

    Start-Sleep -Seconds ($PollMinutes * 60)
}

Write-Host "超过 $MaxMinutes 分钟仍未结束，停止监视（构建可能仍在跑）。" -ForegroundColor Yellow
