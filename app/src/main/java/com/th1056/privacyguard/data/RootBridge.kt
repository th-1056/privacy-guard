package com.th1056.privacyguard.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.provider.Settings
import com.th1056.privacyguard.xposed.GuardConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class AppEntry(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val icon: Drawable?
)

data class HookHealth(
    val scope: String,
    val title: String,
    val installed: Int,
    val expected: Int,
    val ok: Boolean,
    val proc: String,
    val timestampMs: Long
)

data class AuditEvent(
    val ts: Long,
    val cat: String,      // clip | loc | scan
    val action: String,   // allow | deny | block | timeout | bypass | show
    val pkg: String,
    val uid: Int,
    val userId: Int,
    val op: String,
    val detail: String
) {
    fun uniqueKey(): String = "$ts|$cat|$action|$pkg|$op"
}

object RootBridge {

    private const val HISTORY_FILE = "audit_history.json"
    private const val MAX_HISTORY = 500

    fun loadConfig(context: Context): GuardConfig {
        val raw = runCatching {
            Settings.Global.getString(context.contentResolver, GuardConfig.SETTINGS_KEY_CONFIG)
        }.getOrNull()
        return GuardConfig.fromJson(raw)
    }

    fun getBypassUntilMs(context: Context): Long {
        return runCatching {
            Settings.Global.getLong(context.contentResolver, GuardConfig.SETTINGS_KEY_BYPASS_UNTIL, 0L)
        }.getOrDefault(0L)
    }

    fun saveConfig(config: GuardConfig): Pair<Boolean, String> {
        val json = config.toJson()
        val escaped = json.replace("'", "'\\''")
        return runSu("settings put global ${GuardConfig.SETTINGS_KEY_CONFIG} '$escaped' </dev/null")
    }

    fun setBypassUntilMs(untilMs: Long): Pair<Boolean, String> {
        return runSu("settings put global ${GuardConfig.SETTINGS_KEY_BYPASS_UNTIL} $untilMs </dev/null")
    }

    fun checkRootAvailable(): Boolean {
        val (ok, out) = runSu("id")
        return ok && out.contains("uid=0")
    }

    fun fetchHookHealth(): List<HookHealth> {
        val map = LinkedHashMap<String, HookHealth>()
        map["system"] = HookHealth("system", "剪贴板守卫 (system_server)", 0, 2, false, "未检测到注入", 0L)
        map["securitycenter"] = HookHealth("securitycenter", "蓝点引擎 (安全中心)", 0, 13, false, "未检测到注入", 0L)
        map["systemui"] = HookHealth("systemui", "隐私历史 (SystemUI)", 0, 1, false, "未检测到注入", 0L)

        // 同时读取当前启动的 Vector 模块日志与 logcat，确保 logcat 滚出后依然可见开机健康态
        val script = """
            latest=${'$'}(ls -t /data/adb/lspd/log/modules_*.log 2>/dev/null | head -n 1)
            if [ -n "${'$'}latest" ]; then
              grep "PrivacyGuardHealth" "${'$'}latest" 2>/dev/null | tail -n 30
            fi
            logcat -d -s ${GuardConfig.LOG_TAG_HEALTH} 2>/dev/null | tail -n 30
        """.trimIndent()
        val (ok, out) = runSu(script)
        if (!ok || out.isBlank()) return map.values.toList()

        for (line in out.lineSequence()) {
            val idx = line.indexOf('{')
            if (idx < 0) continue
            runCatching {
                val obj = JSONObject(line.substring(idx))
                val scope = obj.optString("scope", "")
                val existing = map[scope] ?: return@runCatching
                val ts = obj.optLong("ts", 0L)
                if (ts >= existing.timestampMs) {
                    map[scope] = existing.copy(
                        installed = obj.optInt("installed", 0),
                        expected = obj.optInt("expected", existing.expected),
                        ok = obj.optBoolean("ok", false),
                        proc = obj.optString("proc", scope),
                        timestampMs = ts
                    )
                }
            }
        }
        return map.values.toList()
    }

    fun syncAndLoadAuditEvents(context: Context): List<AuditEvent> {
        val merged = LinkedHashMap<String, AuditEvent>()
        for (ev in readStoredHistory(context)) {
            merged[ev.uniqueKey()] = ev
        }

        val (ok, out) = runSu("logcat -d -s ${GuardConfig.LOG_TAG_EVENT} 2>/dev/null | tail -n 300")
        if (ok && out.isNotBlank()) {
            for (line in out.lineSequence()) {
                val idx = line.indexOf('{')
                if (idx < 0) continue
                runCatching {
                    val o = JSONObject(line.substring(idx))
                    val ev = AuditEvent(
                        ts = o.optLong("ts", 0L),
                        cat = o.optString("cat", ""),
                        action = o.optString("action", ""),
                        pkg = o.optString("pkg", ""),
                        uid = o.optInt("uid", -1),
                        userId = o.optInt("u", 0),
                        op = o.optString("op", ""),
                        detail = o.optString("detail", "")
                    )
                    if (ev.ts > 0L && ev.pkg.isNotEmpty()) {
                        merged[ev.uniqueKey()] = ev
                    }
                }
            }
        }

        val sorted = merged.values.sortedByDescending { it.ts }.take(MAX_HISTORY)
        writeStoredHistory(context, sorted)
        return sorted
    }

    fun clearAuditHistory(context: Context) {
        runCatching { File(context.filesDir, HISTORY_FILE).delete() }
        runSu("logcat -c 2>/dev/null || true")
    }

    fun loadInstalledApps(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val list = pm.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES)
        val result = ArrayList<AppEntry>(list.size)
        for (ai in list) {
            val label = runCatching { pm.getApplicationLabel(ai)?.toString() }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: ai.packageName
            val isSys = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val icon = runCatching { pm.getApplicationIcon(ai) }.getOrNull()
            result.add(AppEntry(ai.packageName, label, isSys, icon))
        }
        result.sortWith(compareBy<AppEntry> { it.isSystem }.thenBy { it.label.lowercase() })
        return result
    }

    private fun readStoredHistory(context: Context): List<AuditEvent> {
        val file = File(context.filesDir, HISTORY_FILE)
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            val out = ArrayList<AuditEvent>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    AuditEvent(
                        ts = o.optLong("ts", 0L),
                        cat = o.optString("cat", ""),
                        action = o.optString("action", ""),
                        pkg = o.optString("pkg", ""),
                        uid = o.optInt("uid", -1),
                        userId = o.optInt("u", 0),
                        op = o.optString("op", ""),
                        detail = o.optString("detail", "")
                    )
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun writeStoredHistory(context: Context, events: List<AuditEvent>) {
        runCatching {
            val arr = JSONArray()
            for (ev in events) {
                val o = JSONObject()
                o.put("ts", ev.ts)
                o.put("cat", ev.cat)
                o.put("action", ev.action)
                o.put("pkg", ev.pkg)
                o.put("uid", ev.uid)
                o.put("u", ev.userId)
                o.put("op", ev.op)
                o.put("detail", ev.detail)
                arr.put(o)
            }
            File(context.filesDir, HISTORY_FILE).writeText(arr.toString())
        }
    }

    fun runSu(command: String): Pair<Boolean, String> {
        return runCatching {
            val proc = ProcessBuilder("su").redirectErrorStream(true).start()
            proc.outputStream.bufferedWriter().use { w ->
                w.write(command)
                w.write("\nexit\n")
                w.flush()
            }
            val output = proc.inputStream.bufferedReader().use { it.readText() }
            val code = proc.waitFor()
            Pair(code == 0, output)
        }.getOrElse { e ->
            Pair(false, e.message ?: "su failed")
        }
    }
}
