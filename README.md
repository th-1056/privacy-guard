# PrivacyGuard（隐私守卫）

面向小米 HyperOS 4（Android 17）的**零后台常驻**一体化隐私守卫 App（Jetpack Compose Material 3 + Vector/LSPosed 系统级钩子）。

## 核心能力

1. **仿 iOS 剪贴板读前 2 键询问**（`system/0` 锁外无死锁拦截）：
   - 跨 App 读取剪贴板前弹出「拒绝 / 允许本次」原生系统确认窗（前 42 字预览，敏感/密码自动脱敏遮罩）；
   - 独立三态应用名单：**白名单始终放行**（默认预置 Gboard、Fcitx5、小米安全键盘、系统核心）/ **每次询问** / **黑名单静默给空**；
   - 同 App 自复制自粘贴自动放行、同一剪贴板代次允许后免重复询问、超时自动拒绝与拒绝冷却滑块可调。
2. **隐私蓝点与胶囊无豁免**（`com.miui.securitycenter/0` + `com.android.systemui/0`）：
   - 撕掉安全中心系统包豁免、57 条 AES 加密白名单与 SystemUI 历史过滤；
   - 经 `StatusBarManager.setStatus` 免内联边界强制恢复纯定位蓝色胶囊动画，并自定义快闪留存时长（1.5s–6.0s）；
   - 独立开关 `WIFI_SCAN` / `BLUETOOTH_SCAN` 侧信道蓝点，以及**独立定位蓝点白名单**（默认放行 7 个底层射频/定位底座，仅过滤定位与扫描，相机/麦克风仍全量曝光）。
3. **2 秒热加载、健康体检灯、审计时间线与控制中心磁贴**：
   - 配置通过 `Settings.Global`（`privacy_guard_config_v1`）下发，改完白名单或滑块 2 秒内跨 3 个系统进程热生效，无需重启；
   - 首页实时展示 `system_server`（2/2）、安全中心（13/13）、SystemUI（1/1）三路 Hook 健康绿灯与 JSON 导入/导出；
   - 审计页提供时间线与偷窥排行，点击记录一键加入白名单/黑名单或跳转系统详情；
   - 附带两个零常驻控制中心磁贴：「清空剪贴板」与「剪贴板免问 5 分钟」。

## 环境要求与作用域

- **系统**：小米 HyperOS 4（Android 17）已 Root 设备（KernelSU / BakaSU / Magisk + Zygisk + Vector / LSPosed）。
- **LSPosed 作用域（仅 3 项系统组件，不注入第三方应用）**：
  - `system`（系统框架 — 剪贴板读前询问）
  - `com.miui.securitycenter`（安全中心 — 蓝点与胶囊无豁免）
  - `com.android.systemui`（系统界面 — 隐私历史过滤解除）
- **Root 权限**：App 界面写入 `Settings.Global` 热配置与拉取结构化审计日志时需要授予一次 `su` 权限；无任何后台常驻 Service。

## 构建、部署与回滚

```powershell
# 直接构建（未设置自定义签名时自动使用默认 debug 签名）
.\gradlew.bat assembleRelease

# 可选：通过环境变量指定自有发布签名
$env:PRIVACYGUARD_KEYSTORE_PATH = "path\to\release.keystore"
$env:PRIVACYGUARD_STORE_PASSWORD = "your_store_password"
$env:PRIVACYGUARD_KEY_ALIAS = "your_alias"
$env:PRIVACYGUARD_KEY_PASSWORD = "your_key_password"

# 编译、安装、配置 Vector 作用域（多设备时可附加 -Serial <ADB序列号>）
pwsh -File scripts/install_privacy_guard.ps1 -RestartSystemUI

# 一键完整回滚
pwsh -File scripts/rollback_privacy_guard.ps1
```

## License

[MIT](LICENSE)
