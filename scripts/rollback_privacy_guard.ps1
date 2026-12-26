#requires -Version 5.1
<#
.SYNOPSIS
  一键停用、卸载 PrivacyGuard 并清理 HMA-OSS hide_root 与 Settings.Global 配置键
#>
param(
    [string]$Serial = "",
    [switch]$KeepConfig
)

$ErrorActionPreference = "Stop"

$modPkg = "com.th1056.privacyguard"

function Invoke-Adb {
    param([string[]]$AdbArgs)
    if ($Serial) { & adb -s $Serial @AdbArgs } else { & adb @AdbArgs }
}

function Invoke-AdbSu {
    param([string]$Script)
    $clean = ($Script -replace "`r", "") + "`nexit`n"
    if ($Serial) { $clean | & adb -s $Serial shell su } else { $clean | & adb shell su }
}

Write-Host "[1/4] 在 Vector (LSPosed) 中禁用模块并清空作用域..." -ForegroundColor Cyan
Invoke-AdbSu @"
/data/adb/lspd/cli modules disable $modPkg 2>/dev/null || true
/data/adb/lspd/cli scope set $modPkg 2>/dev/null || true
"@

Write-Host "[2/4] 卸载 $modPkg ..." -ForegroundColor Cyan
Invoke-Adb @("uninstall", $modPkg) 2>&1 | Out-Host

Write-Host "[3/4] 从 HMA-OSS hide_root 移除 $modPkg ..." -ForegroundColor Cyan
$hmaPath = (Invoke-AdbSu 'ls -1 /data/misc/hide_my_applist_*/config.json 2>/dev/null | head -n 1' | Out-String).Trim()
if ($hmaPath -and $hmaPath.StartsWith("/data/misc/hide_my_applist_")) {
    $tmpLocal = Join-Path $env:TEMP "hma_config_pg_rb.json"
    $tmpRemote = "/data/local/tmp/hma_config_pg_rb.json"
    Invoke-AdbSu "cp `"$hmaPath`" `"$tmpRemote`" && chmod 644 `"$tmpRemote`""
    Invoke-Adb @("pull", $tmpRemote, $tmpLocal) | Out-Null
    $cfg = Get-Content -Raw -Encoding UTF8 $tmpLocal | ConvertFrom-Json
    if ($cfg.templates.hide_root -and ($cfg.templates.hide_root.appList -contains $modPkg)) {
        $cfg.templates.hide_root.appList = @($cfg.templates.hide_root.appList | Where-Object { $_ -ne $modPkg })
        $jsonOut = $cfg | ConvertTo-Json -Depth 20
        [System.IO.File]::WriteAllText($tmpLocal, $jsonOut + "`n", (New-Object System.Text.UTF8Encoding($false)))
        Invoke-Adb @("push", $tmpLocal, $tmpRemote) | Out-Null
        Invoke-AdbSu @"
cp "$tmpRemote" "$hmaPath"
chown system:system "$hmaPath"
chmod 600 "$hmaPath"
chcon u:object_r:system_data_file:s0 "$hmaPath"
rm -f "$tmpRemote"
"@
    } else {
        Invoke-AdbSu "rm -f `"$tmpRemote`""
    }
    Remove-Item -Force -ErrorAction SilentlyContinue $tmpLocal
}

Write-Host "[4/4] 清理运行态配置并重启安全中心..." -ForegroundColor Cyan
$cleanCfg = if ($KeepConfig) { "" } else {
    "settings delete global privacy_guard_config_v1 </dev/null 2>/dev/null || true`nsettings delete global privacy_guard_clip_bypass_until </dev/null 2>/dev/null || true"
}
Invoke-AdbSu @"
$cleanCfg
am force-stop com.miui.securitycenter
sleep 1
am startservice com.miui.securitycenter/.service.RemoteService >/dev/null 2>&1 || true
"@

Write-Host "`n已回滚 PrivacyGuard（重启手机后 system_server 内存 Hook 将完全清除）。" -ForegroundColor Green
