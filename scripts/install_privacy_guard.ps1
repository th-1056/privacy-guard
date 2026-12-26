#requires -Version 5.1
<#
.SYNOPSIS
  编译、安装 PrivacyGuard v1.0.0，自动卸载两个旧原型模块并同步 Vector 作用域与 HMA-OSS hide_root
#>
param(
    [string]$Serial = "",
    [switch]$SkipBuild,
    [switch]$RestartSystemUI
)

$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
$apkPath  = Join-Path $repoRoot "app\build\outputs\apk\release\app-release.apk"
$modPkg   = "com.th1056.privacyguard"
$oldPkgs  = @(
    "io.github.rootedxiaomi.privacydotunleashed",
    "io.github.rootedxiaomi.clipboardguard"
)

function Invoke-Adb {
    param([string[]]$AdbArgs)
    if ($Serial) { & adb -s $Serial @AdbArgs } else { & adb @AdbArgs }
}

function Invoke-AdbSu {
    param([string]$Script)
    $clean = ($Script -replace "`r", "") + "`nexit`n"
    if ($Serial) { $clean | & adb -s $Serial shell su } else { $clean | & adb shell su }
}

if (-not $SkipBuild) {
    Write-Host "[0/6] 使用 Gradle 编译 PrivacyGuard Release APK..." -ForegroundColor Cyan
    Push-Location $repoRoot
    try {
        & .\gradlew.bat assembleRelease
        if ($LASTEXITCODE -ne 0) { throw "Gradle assembleRelease 失败" }
    } finally {
        Pop-Location
    }
}
if (-not (Test-Path $apkPath)) {
    throw "未找到 APK：$apkPath"
}

Write-Host "[1/6] 校验 ADB 设备连接..." -ForegroundColor Cyan
$devOut = Invoke-Adb @("get-state") 2>&1
if ($LASTEXITCODE -ne 0 -or ($devOut -notmatch "device")) {
    throw "ADB 设备未就绪：$devOut"
}

Write-Host "[2/6] 停用并卸载两个旧版独立原型模块（避免 Hook 重复叠加）..." -ForegroundColor Cyan
$cleanupOldSh = @"
for p in $($oldPkgs -join ' '); do
  /data/adb/lspd/cli modules disable "`$p" 2>/dev/null || true
  /data/adb/lspd/cli scope set "`$p" 2>/dev/null || true
  if pm list packages </dev/null 2>/dev/null | grep -qx "package:`$p"; then
    pm uninstall "`$p" </dev/null 2>&1 || true
  fi
done
"@
Invoke-AdbSu $cleanupOldSh

Write-Host "[3/6] 通过 Root 静默安装 PrivacyGuard APK..." -ForegroundColor Cyan
$remoteApk = "/data/local/tmp/PrivacyGuard.apk"
Invoke-Adb @("push", $apkPath, $remoteApk)
if ($LASTEXITCODE -ne 0) { throw "APK 推送失败" }
$installSh = @"
pm install -r $remoteApk
rc=`$?
rm -f $remoteApk
exit `$rc
"@
Invoke-AdbSu $installSh
if ($LASTEXITCODE -ne 0) { throw "APK 安装失败" }

Write-Host "[4/6] 更新 HMA-OSS hide_root（移除旧两包、写入 $modPkg，自动备份）..." -ForegroundColor Cyan
$hmaPath = (Invoke-AdbSu 'ls -1 /data/misc/hide_my_applist_*/config.json 2>/dev/null | head -n 1' | Out-String).Trim()
if ($hmaPath -and $hmaPath.StartsWith("/data/misc/hide_my_applist_")) {
    $tmpLocal = Join-Path $env:TEMP "hma_config_privacyguard.json"
    $tmpRemote = "/data/local/tmp/hma_config_privacyguard.json"
    Invoke-AdbSu @"
mkdir -p /data/adb/hma-backup-20261226
if [ ! -f /data/adb/hma-backup-20261226/config.json.before_privacyguard.bak ]; then
  cp -a "$hmaPath" /data/adb/hma-backup-20261226/config.json.before_privacyguard.bak
fi
cp "$hmaPath" "$tmpRemote"
chmod 644 "$tmpRemote"
"@
    Invoke-Adb @("pull", $tmpRemote, $tmpLocal) | Out-Null
    $cfg = Get-Content -Raw -Encoding UTF8 $tmpLocal | ConvertFrom-Json
    if ($cfg.templates.hide_root) {
        $list = @($cfg.templates.hide_root.appList | Where-Object { $oldPkgs -notcontains $_ })
        if ($list -notcontains $modPkg) { $list = $list + @($modPkg) }
        $cfg.templates.hide_root.appList = $list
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
        Write-Host "已同步 HMA-OSS hide_root（备份于 /data/adb/hma-backup-20261226/config.json.before_privacyguard.bak）" -ForegroundColor Green
    } else {
        Invoke-AdbSu "rm -f `"$tmpRemote`""
    }
    Remove-Item -Force -ErrorAction SilentlyContinue $tmpLocal
}

Write-Host "[5/6] 在 Vector (LSPosed) 中启用 $modPkg 并配置三项系统作用域..." -ForegroundColor Cyan
$setupSh = @"
/data/adb/lspd/cli modules enable $modPkg
/data/adb/lspd/cli scope set $modPkg system/0 com.miui.securitycenter/0 com.android.systemui/0
echo "=== MODULE STATUS ==="
/data/adb/lspd/cli modules ls | grep -E "$modPkg|PACKAGE" || true
echo "=== MODULE SCOPE ==="
/data/adb/lspd/cli scope ls $modPkg || true
"@
Invoke-AdbSu $setupSh
if ($LASTEXITCODE -ne 0) { throw "Vector CLI 配置失败" }

Write-Host "[6/6] 重启安全中心以立即触发蓝点引擎注入（system/0 需重启手机一次生效）..." -ForegroundColor Cyan
$restartSh = @'
am force-stop com.miui.securitycenter
sleep 1
am startservice com.miui.securitycenter/.service.RemoteService >/dev/null 2>&1 || true
sleep 2
'@
if ($RestartSystemUI) {
    $restartSh += "`npkill -f '^com.android.systemui$' || true`nsleep 2`n"
}
Invoke-AdbSu $restartSh

Write-Host "`nPrivacyGuard 部署完成！" -ForegroundColor Green
Write-Host "注意：因包含 system/0（剪贴板守卫），重启手机一次即可全链路 16/16 Hook 亮绿灯！" -ForegroundColor Yellow
