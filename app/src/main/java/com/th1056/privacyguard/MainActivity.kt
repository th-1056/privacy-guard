package com.th1056.privacyguard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.th1056.privacyguard.data.AppEntry
import com.th1056.privacyguard.data.AuditEvent
import com.th1056.privacyguard.data.HookHealth
import com.th1056.privacyguard.data.RootBridge
import com.th1056.privacyguard.xposed.GuardConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PrivacyGuardTheme {
                PrivacyGuardApp()
            }
        }
    }
}

@Composable
fun PrivacyGuardTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (dark) darkColorScheme(primary = Color(0xFF8AB4F8)) else lightColorScheme(primary = Color(0xFF1B6EF3))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

private enum class MainTab(val title: String, val icon: ImageVector) {
    OVERVIEW("概览", Icons.Rounded.Shield),
    CLIPBOARD("剪贴板", Icons.Rounded.ContentPaste),
    DOT("隐私蓝点", Icons.Rounded.MyLocation),
    AUDIT("审计", Icons.Rounded.History)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyGuardApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHost = remember { SnackbarHostState() }

    var currentTab by remember { mutableStateOf(MainTab.OVERVIEW) }
    var config by remember { mutableStateOf(RootBridge.loadConfig(context)) }
    var configVersion by remember { mutableIntStateOf(0) }
    var bypassUntilMs by remember { mutableLongStateOf(RootBridge.getBypassUntilMs(context)) }
    var rootReady by remember { mutableStateOf<Boolean?>(null) }
    var healthList by remember { mutableStateOf<List<HookHealth>>(emptyList()) }
    var auditEvents by remember { mutableStateOf<List<AuditEvent>>(emptyList()) }
    var installedApps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var appsLoading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }

    val appLabelMap = remember(installedApps) {
        installedApps.associate { it.packageName to it.label }
    }
    val appIconMap = remember(installedApps) {
        installedApps.associate { it.packageName to it.icon }
    }

    fun showTip(msg: String) {
        scope.launch { snackbarHost.showSnackbar(msg, duration = SnackbarDuration.Short) }
    }

    fun persistConfig(updated: GuardConfig, toastText: String? = null) {
        config = updated
        configVersion++
        scope.launch(Dispatchers.IO) {
            val (ok, err) = RootBridge.saveConfig(updated)
            withContext(Dispatchers.Main) {
                if (ok) {
                    if (toastText != null) showTip(toastText)
                } else {
                    showTip("保存失败（需 Root 授权）：$err")
                }
            }
        }
    }

    fun refreshAll() {
        scope.launch {
            refreshing = true
            withContext(Dispatchers.IO) {
                val rootOk = RootBridge.checkRootAvailable()
                val loadedCfg = RootBridge.loadConfig(context)
                val bypass = RootBridge.getBypassUntilMs(context)
                val health = if (rootOk) RootBridge.fetchHookHealth() else emptyList()
                val events = if (rootOk) RootBridge.syncAndLoadAuditEvents(context) else emptyList()
                withContext(Dispatchers.Main) {
                    rootReady = rootOk
                    config = loadedCfg
                    configVersion++
                    bypassUntilMs = bypass
                    healthList = health
                    auditEvents = events
                    refreshing = false
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshAll()
        withContext(Dispatchers.IO) {
            val apps = RootBridge.loadInstalledApps(context)
            withContext(Dispatchers.Main) {
                installedApps = apps
                appsLoading = false
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHost) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("PrivacyGuard", fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                        Text(
                            "零常驻 · 2 秒热加载 · 仅系统作用域",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { refreshAll() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "刷新")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                MainTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.title) },
                        label = { Text(tab.title) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            key(configVersion) {
                when (currentTab) {
                    MainTab.OVERVIEW -> OverviewScreen(
                        config = config,
                        bypassUntilMs = bypassUntilMs,
                        rootReady = rootReady,
                        healthList = healthList,
                        auditEvents = auditEvents,
                        refreshing = refreshing,
                        onUpdateConfig = { cfg, msg -> persistConfig(cfg, msg) },
                        onToggleBypass = {
                            scope.launch(Dispatchers.IO) {
                                val now = System.currentTimeMillis()
                                val next = if (bypassUntilMs > now) 0L else now + 5 * 60_000L
                                val (ok, _) = RootBridge.setBypassUntilMs(next)
                                withContext(Dispatchers.Main) {
                                    if (ok) {
                                        bypassUntilMs = next
                                        showTip(if (next > 0L) "剪贴板免问 5 分钟已开启" else "已恢复剪贴板读前询问")
                                    } else {
                                        showTip("需要 Root 授权才能切换")
                                    }
                                }
                            }
                        },
                        onClearClipboard = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            runCatching { cm?.clearPrimaryClip() }
                                .onFailure { runCatching { cm?.setPrimaryClip(ClipData.newPlainText("", "")) } }
                            showTip("剪贴板已清空")
                        },
                        onExportJson = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("PrivacyGuardConfig", config.toJson()))
                            showTip("配置 JSON 已复制到剪贴板")
                        },
                        onImportJson = { raw ->
                            val imported = GuardConfig.fromJson(raw)
                            persistConfig(imported, "已导入配置，2 秒内热生效")
                        },
                        onResetDefaults = {
                            persistConfig(GuardConfig.defaults(), "已恢复默认配置与白名单")
                        }
                    )

                    MainTab.CLIPBOARD -> ClipboardScreen(
                        config = config,
                        apps = installedApps,
                        loading = appsLoading,
                        onUpdateConfig = { cfg, msg -> persistConfig(cfg, msg) }
                    )

                    MainTab.DOT -> PrivacyDotScreen(
                        config = config,
                        apps = installedApps,
                        loading = appsLoading,
                        onUpdateConfig = { cfg, msg -> persistConfig(cfg, msg) }
                    )

                    MainTab.AUDIT -> AuditScreen(
                        events = auditEvents,
                        appLabelMap = appLabelMap,
                        appIconMap = appIconMap,
                        onRefresh = { refreshAll() },
                        onClear = {
                            scope.launch(Dispatchers.IO) {
                                RootBridge.clearAuditHistory(context)
                                withContext(Dispatchers.Main) {
                                    auditEvents = emptyList()
                                    showTip("审计记录已清空")
                                }
                            }
                        },
                        onAddClipWhitelist = { pkg ->
                            val next = GuardConfig.fromJson(config.toJson())
                            next.clipboardBlacklist.remove(pkg)
                            next.clipboardWhitelist.add(pkg)
                            persistConfig(next, "已将 ${appLabelMap[pkg] ?: pkg} 加入剪贴板白名单")
                        },
                        onAddClipBlacklist = { pkg ->
                            val next = GuardConfig.fromJson(config.toJson())
                            next.clipboardWhitelist.remove(pkg)
                            next.clipboardBlacklist.add(pkg)
                            persistConfig(next, "已将 ${appLabelMap[pkg] ?: pkg} 加入剪贴板黑名单（静默给空）")
                        },
                        onAddDotWhitelist = { pkg ->
                            val next = GuardConfig.fromJson(config.toJson())
                            next.dotLocationWhitelist.add(pkg)
                            persistConfig(next, "已将 ${appLabelMap[pkg] ?: pkg} 加入蓝点定位白名单")
                        },
                        onOpenAppSettings = { pkg ->
                            runCatching {
                                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.parse("package:$pkg")
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun OverviewScreen(
    config: GuardConfig,
    bypassUntilMs: Long,
    rootReady: Boolean?,
    healthList: List<HookHealth>,
    auditEvents: List<AuditEvent>,
    refreshing: Boolean,
    onUpdateConfig: (GuardConfig, String?) -> Unit,
    onToggleBypass: () -> Unit,
    onClearClipboard: () -> Unit,
    onExportJson: () -> Unit,
    onImportJson: (String) -> Unit,
    onResetDefaults: () -> Unit
) {
    var showImportDialog by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }

    val now = System.currentTimeMillis()
    val startOfDay = now - 24L * 3600L * 1000L
    val clipBlocked24h = auditEvents.count { it.ts >= startOfDay && it.cat == "clip" && it.action != "allow" && it.action != "bypass" }
    val dotCaught24h = auditEvents.count { it.ts >= startOfDay && (it.cat == "loc" || it.cat == "scan") }
    val allHooksOk = healthList.isNotEmpty() && healthList.all { it.ok }
    val bypassActive = bypassUntilMs > now

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (allHooksOk) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceVariant
                ),
                shape = RoundedCornerShape(20.dp)
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (allHooksOk) Icons.Rounded.VerifiedUser else Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(30.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = when {
                                    rootReady == false -> "未获取 Root 授权"
                                    allHooksOk -> "全链路隐私守卫运行中"
                                    else -> "部分系统 Hook 待激活（请重启手机）"
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp
                            )
                            Text(
                                text = "近 24h 拦截剪贴板 $clipBlocked24h 次 · 捕获蓝点/扫描 $dotCaught24h 次",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (refreshing) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FilledTonalButton(
                            onClick = onClearClipboard,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("清空剪贴板", maxLines = 1)
                        }
                        Button(
                            onClick = onToggleBypass,
                            modifier = Modifier.weight(1f),
                            colors = if (bypassActive) ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.tertiary
                            ) else ButtonDefaults.buttonColors()
                        ) {
                            Icon(Icons.Rounded.Timer, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (bypassActive) "恢复询问" else "免问 5 分钟", maxLines = 1)
                        }
                    }
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("核心总开关（2 秒热生效）", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    SwitchRow(
                        title = "剪贴板读前 2 键询问",
                        subtitle = "跨 App 读取前弹出「拒绝 / 允许本次」确认窗",
                        checked = config.clipboardEnabled,
                        onCheckedChange = {
                            val next = GuardConfig.fromJson(config.toJson())
                            next.clipboardEnabled = it
                            onUpdateConfig(next, if (it) "已开启剪贴板读前询问" else "已暂停剪贴板询问")
                        }
                    )
                    HorizontalDivider(Modifier.padding(vertical = 2.dp))
                    SwitchRow(
                        title = "隐私蓝点与胶囊无豁免",
                        subtitle = "撕掉系统包与 57 条加密白名单、恢复蓝色胶囊",
                        checked = config.dotEnabled,
                        onCheckedChange = {
                            val next = GuardConfig.fromJson(config.toJson())
                            next.dotEnabled = it
                            onUpdateConfig(next, if (it) "已开启蓝点无豁免" else "已恢复原厂蓝点策略")
                        }
                    )
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Hook 实时健康体检灯", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    healthList.forEach { item ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(if (item.ok) Color(0xFF1E8E3E) else Color(0xFFD93025))
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    item.proc,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (item.ok) Color(0xFF1E8E3E).copy(alpha = 0.14f)
                                else Color(0xFFD93025).copy(alpha = 0.14f)
                            ) {
                                Text(
                                    text = "${item.installed}/${item.expected}",
                                    color = if (item.ok) Color(0xFF1E8E3E) else Color(0xFFD93025),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("配置备份与迁移", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onExportJson, modifier = Modifier.weight(1f)) {
                            Text("导出 JSON")
                        }
                        OutlinedButton(
                            onClick = {
                                importText = ""
                                showImportDialog = true
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("导入 JSON")
                        }
                        TextButton(onClick = onResetDefaults) {
                            Text("重置默认")
                        }
                    }
                    Text(
                        "白名单统计：剪贴板白名单 ${config.clipboardWhitelist.size} · 剪贴板黑名单 ${config.clipboardBlacklist.size} · 蓝点定位白名单 ${config.dotLocationWhitelist.size}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("导入配置 JSON") },
            text = {
                OutlinedTextField(
                    value = importText,
                    onValueChange = { importText = it },
                    placeholder = { Text("粘贴此前导出的 JSON 文本") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (importText.isNotBlank()) onImportJson(importText)
                    showImportDialog = false
                }) { Text("导入并应用") }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun ClipboardScreen(
    config: GuardConfig,
    apps: List<AppEntry>,
    loading: Boolean,
    onUpdateConfig: (GuardConfig, String?) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var filterMode by remember { mutableIntStateOf(0) } // 0=全部 1=已配置 2=第三方 3=系统
    var timeoutSlider by remember(config.clipboardTimeoutSec) { mutableFloatStateOf(config.clipboardTimeoutSec.toFloat()) }
    var cooldownSlider by remember(config.clipboardCooldownSec) { mutableFloatStateOf(config.clipboardCooldownSec.toFloat()) }

    val filtered = remember(apps, query, filterMode, config.clipboardWhitelist, config.clipboardBlacklist) {
        val q = query.trim().lowercase()
        apps.filter { app ->
            val matchQ = q.isEmpty() || app.label.lowercase().contains(q) || app.packageName.lowercase().contains(q)
            val isWl = config.clipboardWhitelist.contains(app.packageName)
            val isBl = config.clipboardBlacklist.contains(app.packageName)
            val matchF = when (filterMode) {
                1 -> isWl || isBl
                2 -> !app.isSystem
                3 -> app.isSystem
                else -> true
            }
            matchQ && matchF
        }.sortedWith(
            compareByDescending<AppEntry> {
                config.clipboardBlacklist.contains(it.packageName) || config.clipboardWhitelist.contains(it.packageName)
            }.thenBy { it.isSystem }.thenBy { it.label.lowercase() }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Card(shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("弹窗行为参数（2 键：拒绝 / 允许本次）", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text("无操作超时自动拒绝：${timeoutSlider.roundToInt()} 秒", fontSize = 13.sp)
                    Slider(
                        value = timeoutSlider,
                        onValueChange = { timeoutSlider = it },
                        valueRange = 3f..15f,
                        steps = 11,
                        onValueChangeFinished = {
                            val next = GuardConfig.fromJson(config.toJson())
                            next.clipboardTimeoutSec = timeoutSlider.roundToInt()
                            onUpdateConfig(next, "弹窗超时已设为 ${next.clipboardTimeoutSec} 秒")
                        }
                    )
                    Text("拒绝后防轰炸冷却：${cooldownSlider.roundToInt()} 秒", fontSize = 13.sp)
                    Slider(
                        value = cooldownSlider,
                        onValueChange = { cooldownSlider = it },
                        valueRange = 1f..15f,
                        steps = 13,
                        onValueChangeFinished = {
                            val next = GuardConfig.fromJson(config.toJson())
                            next.clipboardCooldownSec = cooldownSlider.roundToInt()
                            onUpdateConfig(next, "拒绝冷却已设为 ${next.clipboardCooldownSec} 秒")
                        }
                    )
                }
            }
        }

        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索应用名或包名（配置独立白/黑名单）") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("全部", "已配置", "第三方", "系统").forEachIndexed { idx, label ->
                    FilterChip(
                        selected = filterMode == idx,
                        onClick = { filterMode = idx },
                        label = { Text(label) }
                    )
                }
            }
        }

        if (loading) {
            item {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
        } else {
            items(filtered, key = { it.packageName }) { app ->
                val state = when {
                    config.clipboardWhitelist.contains(app.packageName) -> 1 // 白名单
                    config.clipboardBlacklist.contains(app.packageName) -> 2 // 黑名单
                    else -> 0 // 每次询问
                }
                ClipboardAppPolicyRow(
                    app = app,
                    state = state,
                    onSelect = { newState ->
                        val next = GuardConfig.fromJson(config.toJson())
                        next.clipboardWhitelist.remove(app.packageName)
                        next.clipboardBlacklist.remove(app.packageName)
                        when (newState) {
                            1 -> next.clipboardWhitelist.add(app.packageName)
                            2 -> next.clipboardBlacklist.add(app.packageName)
                        }
                        onUpdateConfig(next, null)
                    }
                )
            }
        }
    }
}

@Composable
private fun ClipboardAppPolicyRow(app: AppEntry, state: Int, onSelect: (Int) -> Unit) {
    Card(shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIconView(app.icon, Modifier.size(36.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(app.label, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        app.packageName,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                PolicyChip("白名单放行", selected = state == 1, color = Color(0xFF1E8E3E), modifier = Modifier.weight(1f)) {
                    onSelect(1)
                }
                PolicyChip("每次询问", selected = state == 0, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f)) {
                    onSelect(0)
                }
                PolicyChip("黑名单给空", selected = state == 2, color = Color(0xFFD93025), modifier = Modifier.weight(1f)) {
                    onSelect(2)
                }
            }
        }
    }
}

@Composable
private fun PrivacyDotScreen(
    config: GuardConfig,
    apps: List<AppEntry>,
    loading: Boolean,
    onUpdateConfig: (GuardConfig, String?) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var filterMode by remember { mutableIntStateOf(1) } // 默认优先看“已白名单”或全部
    var holdSlider by remember(config.dotHoldMs) { mutableFloatStateOf(config.dotHoldMs / 1000f) }

    val filtered = remember(apps, query, filterMode, config.dotLocationWhitelist) {
        val q = query.trim().lowercase()
        apps.filter { app ->
            val matchQ = q.isEmpty() || app.label.lowercase().contains(q) || app.packageName.lowercase().contains(q)
            val isWl = config.dotLocationWhitelist.contains(app.packageName)
            val matchF = when (filterMode) {
                1 -> isWl
                2 -> app.isSystem
                3 -> !app.isSystem
                else -> true
            }
            matchQ && matchF
        }.sortedWith(
            compareByDescending<AppEntry> { config.dotLocationWhitelist.contains(it.packageName) }
                .thenBy { !it.isSystem }
                .thenBy { it.label.lowercase() }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Card(shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("蓝点与胶囊细粒度开关", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    SwitchRow(
                        title = "强制恢复纯定位蓝色胶囊",
                        subtitle = "改写 StatusBarManager.setStatus 免内联兜底",
                        checked = config.forceLocationCapsule,
                        onCheckedChange = {
                            val next = GuardConfig.fromJson(config.toJson())
                            next.forceLocationCapsule = it
                            onUpdateConfig(next, null)
                        }
                    )
                    SwitchRow(
                        title = "Wi-Fi 扫描触发蓝点",
                        subtitle = "捕获 WIFI_SCAN (op=10) 定位侧信道",
                        checked = config.includeWifiScan,
                        onCheckedChange = {
                            val next = GuardConfig.fromJson(config.toJson())
                            next.includeWifiScan = it
                            onUpdateConfig(next, null)
                        }
                    )
                    SwitchRow(
                        title = "蓝牙扫描触发蓝点",
                        subtitle = "捕获 BLUETOOTH_SCAN (op=77) 定位侧信道",
                        checked = config.includeBluetoothScan,
                        onCheckedChange = {
                            val next = GuardConfig.fromJson(config.toJson())
                            next.includeBluetoothScan = it
                            onUpdateConfig(next, null)
                        }
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "快闪定位最短留存：${String.format(Locale.US, "%.1f", holdSlider)} 秒",
                        fontSize = 13.sp
                    )
                    Slider(
                        value = holdSlider,
                        onValueChange = { holdSlider = it },
                        valueRange = 1.5f..6.0f,
                        steps = 8,
                        onValueChangeFinished = {
                            val next = GuardConfig.fromJson(config.toJson())
                            next.dotHoldMs = (holdSlider * 1000f).roundToInt()
                            onUpdateConfig(next, "胶囊留存已设为 ${next.dotHoldMs} ms")
                        }
                    )
                }
            }
        }

        item {
            Text(
                "定位蓝点独立白名单（仅过滤定位与扫描，相机/麦克风仍全量曝光）",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索系统服务或应用包名") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("全部", "已白名单", "系统", "第三方").forEachIndexed { idx, label ->
                    FilterChip(
                        selected = filterMode == idx,
                        onClick = { filterMode = idx },
                        label = { Text(label) }
                    )
                }
            }
        }

        if (loading) {
            item {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
        } else {
            items(filtered, key = { it.packageName }) { app ->
                val checked = config.dotLocationWhitelist.contains(app.packageName)
                Card(shape = RoundedCornerShape(14.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val next = GuardConfig.fromJson(config.toJson())
                                if (checked) next.dotLocationWhitelist.remove(app.packageName)
                                else next.dotLocationWhitelist.add(app.packageName)
                                onUpdateConfig(next, null)
                            }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AppIconView(app.icon, Modifier.size(34.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(app.label, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                app.packageName,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(
                            checked = checked,
                            onCheckedChange = { on ->
                                val next = GuardConfig.fromJson(config.toJson())
                                if (on) next.dotLocationWhitelist.add(app.packageName)
                                else next.dotLocationWhitelist.remove(app.packageName)
                                onUpdateConfig(next, null)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AuditScreen(
    events: List<AuditEvent>,
    appLabelMap: Map<String, String>,
    appIconMap: Map<String, Drawable?>,
    onRefresh: () -> Unit,
    onClear: () -> Unit,
    onAddClipWhitelist: (String) -> Unit,
    onAddClipBlacklist: (String) -> Unit,
    onAddDotWhitelist: (String) -> Unit,
    onOpenAppSettings: (String) -> Unit
) {
    var mode by remember { mutableIntStateOf(0) } // 0=时间线 1=偷窥排行
    var catFilter by remember { mutableStateOf("all") }
    var selectedEvent by remember { mutableStateOf<AuditEvent?>(null) }

    val fmt = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA) }
    val filtered = remember(events, catFilter) {
        if (catFilter == "all") events else events.filter { it.cat == catFilter }
    }
    val ranked = remember(filtered) {
        filtered.groupBy { it.pkg }
            .map { (pkg, list) -> Triple(pkg, list.size, list.maxOf { it.ts }) }
            .sortedByDescending { it.second }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = mode == 0, onClick = { mode = 0 }, label = { Text("时间线") })
                    FilterChip(selected = mode == 1, onClick = { mode = 1 }, label = { Text("排行榜") })
                }
                Row {
                    TextButton(onClick = onRefresh) { Text("同步") }
                    TextButton(onClick = onClear) { Text("清空") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("all" to "全部", "clip" to "剪贴板", "loc" to "定位", "scan" to "扫描").forEach { (k, label) ->
                    FilterChip(
                        selected = catFilter == k,
                        onClick = { catFilter = k },
                        label = { Text(label) }
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Column(
                        Modifier.fillMaxWidth().padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
                        Text("暂无触发记录", fontWeight = FontWeight.Medium)
                        Text("模块激活后，跨 App 读剪贴板或隐藏定位会自动记录在这里", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else if (mode == 0) {
            items(filtered, key = { it.uniqueKey() }) { ev ->
                val (tagText, tagColor) = eventBadge(ev)
                Card(
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.clickable { selectedEvent = ev }
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        AppIconView(appIconMap[ev.pkg], Modifier.size(34.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    appLabelMap[ev.pkg] ?: ev.pkg,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (ev.userId != 0) {
                                    Spacer(Modifier.width(6.dp))
                                    Text("U${ev.userId}", fontSize = 10.sp, color = MaterialTheme.colorScheme.tertiary)
                                }
                                Spacer(Modifier.width(6.dp))
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = tagColor.copy(alpha = 0.14f)
                                ) {
                                    Text(
                                        tagText,
                                        fontSize = 10.sp,
                                        color = tagColor,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                "${fmt.format(Date(ev.ts))} · ${ev.op}${if (ev.detail.isNotEmpty()) " · ${ev.detail}" else ""}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        } else {
            items(ranked, key = { it.first }) { (pkg, count, lastTs) ->
                Card(
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.clickable {
                        selectedEvent = filtered.firstOrNull { it.pkg == pkg }
                    }
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        AppIconView(appIconMap[pkg], Modifier.size(34.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(appLabelMap[pkg] ?: pkg, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("最近：${fmt.format(Date(lastTs))}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("$count 次", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }

    selectedEvent?.let { ev ->
        val label = appLabelMap[ev.pkg] ?: ev.pkg
        AlertDialog(
            onDismissRequest = { selectedEvent = null },
            title = { Text(label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("包名：${ev.pkg}", fontSize = 12.sp)
                    Text("事件：${ev.op} (${ev.action})", fontSize = 12.sp)
                    if (ev.detail.isNotEmpty()) Text("详情：${ev.detail}", fontSize = 12.sp)
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    if (ev.cat == "clip") {
                        TextButton(onClick = {
                            onAddClipWhitelist(ev.pkg)
                            selectedEvent = null
                        }) { Text("加入剪贴板白名单（始终放行）") }
                        TextButton(onClick = {
                            onAddClipBlacklist(ev.pkg)
                            selectedEvent = null
                        }) { Text("加入剪贴板黑名单（静默给空）") }
                    } else {
                        TextButton(onClick = {
                            onAddDotWhitelist(ev.pkg)
                            selectedEvent = null
                        }) { Text("加入蓝点定位白名单") }
                    }
                    TextButton(onClick = {
                        onOpenAppSettings(ev.pkg)
                        selectedEvent = null
                    }) { Text("打开系统应用详情") }
                }
            },
            dismissButton = {
                TextButton(onClick = { selectedEvent = null }) { Text("关闭") }
            }
        )
    }
}

private fun eventBadge(ev: AuditEvent): Pair<String, Color> {
    return when (ev.cat) {
        "clip" -> when (ev.action) {
            "allow" -> "剪贴板·允许" to Color(0xFF1E8E3E)
            "bypass" -> "剪贴板·免问" to Color(0xFF1B6EF3)
            "block" -> "剪贴板·黑名单" to Color(0xFFD93025)
            "timeout" -> "剪贴板·超时拒" to Color(0xFFE37400)
            else -> "剪贴板·拒绝" to Color(0xFFD93025)
        }
        "scan" -> "侧信道扫描" to Color(0xFFE37400)
        else -> "定位蓝点" to Color(0xFF1B6EF3)
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun PolicyChip(
    text: String,
    selected: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) color.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
            Text(
                text = text,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) color else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun AppIconView(drawable: Drawable?, modifier: Modifier = Modifier) {
    val bmp = remember(drawable) { drawable?.toBitmapSafe(96) }
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = null,
            modifier = modifier.clip(RoundedCornerShape(8.dp))
        )
    } else {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.Android, contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }
}

private fun Drawable.toBitmapSafe(sizePx: Int): Bitmap? {
    return runCatching {
        if (this is BitmapDrawable && bitmap != null && !bitmap.isRecycled) {
            return bitmap
        }
        val b = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(b)
        setBounds(0, 0, sizePx, sizePx)
        draw(canvas)
        b
    }.getOrNull()
}
