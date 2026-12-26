package com.th1056.privacyguard.xposed;

import android.content.ContentResolver;
import android.content.Context;
import android.os.Binder;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import de.robv.android.xposed.XposedBridge;

/**
 * 共享配置模型、2 秒热加载缓存与结构化事件日志工具。
 * 同时供 Xposed Hook（纯 Java、零第三方依赖）与 Compose UI 复用。
 */
public final class GuardConfig {

    public static final String SETTINGS_KEY_CONFIG = "privacy_guard_config_v1";
    public static final String SETTINGS_KEY_BYPASS_UNTIL = "privacy_guard_clip_bypass_until";
    public static final String LOG_TAG_EVENT = "PrivacyGuardEvent";
    public static final String LOG_TAG_HEALTH = "PrivacyGuardHealth";
    public static final String LOG_TAG_DEBUG = "PrivacyGuard";

    public static final Set<String> DEFAULT_CLIPBOARD_WHITELIST = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "android",
                    "com.android.shell",
                    "com.android.systemui",
                    "com.android.settings",
                    "com.miui.securitycenter",
                    "com.miui.home",
                    "com.miui.contentextension",
                    "com.miui.screenshot",
                    "com.xiaomi.mirror",
                    "com.google.android.inputmethod.latin",
                    "org.fcitx.fcitx5.android",
                    "com.miui.securityinputmethod",
                    "com.th1056.privacyguard"
            ))
    );

    public static final Set<String> DEFAULT_DOT_LOCATION_WHITELIST = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "android",
                    "com.android.phone",
                    "com.xiaomi.metoknlp",
                    "com.google.android.gms",
                    "com.xiaomi.bluetooth",
                    "com.android.bluetooth",
                    "com.qualcomm.qti.cne"
            ))
    );

    public static final Set<String> DEFAULT_DOT_BT_SCAN_QUIET = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "com.android.systemui",
                    "com.android.settings",
                    "com.xiaomi.mi_connect_service",
                    "com.miui.mishare.connectivity"
            ))
    );

    // 剪贴板读前询问配置
    public boolean clipboardEnabled = true;
    public int clipboardTimeoutSec = 8;
    public int clipboardCooldownSec = 4;
    public Set<String> clipboardWhitelist = new HashSet<>(DEFAULT_CLIPBOARD_WHITELIST);
    public Set<String> clipboardBlacklist = new HashSet<>();

    // 隐私蓝点与胶囊配置
    public boolean dotEnabled = true;
    public boolean forceLocationCapsule = true;
    public boolean includeWifiScan = true;
    public boolean includeBluetoothScan = true;
    public int dotHoldMs = 4000;
    public Set<String> dotLocationWhitelist = new HashSet<>(DEFAULT_DOT_LOCATION_WHITELIST);
    public Set<String> dotBtScanQuiet = new HashSet<>(DEFAULT_DOT_BT_SCAN_QUIET);

    // 热加载缓存（1.5s TTL，避免每次事件都做 JSON 解析，又能在 2 秒内实时生效）
    private static volatile GuardConfig sCached = new GuardConfig();
    private static volatile String sLastRaw = null;
    private static volatile long sLastCheckMs = 0L;
    private static volatile long sBypassUntilMs = 0L;
    private static final long CACHE_TTL_MS = 1500L;

    public static GuardConfig defaults() {
        return new GuardConfig();
    }

    public static GuardConfig getCached(Context ctx) {
        if (ctx == null) return sCached;
        long now = SystemClock.elapsedRealtime();
        if (now - sLastCheckMs < CACHE_TTL_MS) {
            return sCached;
        }
        sLastCheckMs = now;
        long token = Binder.clearCallingIdentity();
        try {
            ContentResolver cr = ctx.getContentResolver();
            if (cr == null) return sCached;
            String raw = Settings.Global.getString(cr, SETTINGS_KEY_CONFIG);
            if (raw != null && !raw.equals(sLastRaw)) {
                sCached = fromJson(raw);
                sLastRaw = raw;
            } else if (raw == null && sLastRaw != null) {
                sCached = defaults();
                sLastRaw = null;
            }
            sBypassUntilMs = Settings.Global.getLong(cr, SETTINGS_KEY_BYPASS_UNTIL, 0L);
        } catch (Throwable ignored) {
        } finally {
            Binder.restoreCallingIdentity(token);
        }
        return sCached;
    }

    public static long getCachedBypassUntilMs(Context ctx) {
        getCached(ctx);
        return sBypassUntilMs;
    }

    public String toJson() {
        try {
            JSONObject obj = new JSONObject();
            obj.put("v", 1);
            obj.put("clipboardEnabled", clipboardEnabled);
            obj.put("clipboardTimeoutSec", clamp(clipboardTimeoutSec, 3, 15));
            obj.put("clipboardCooldownSec", clamp(clipboardCooldownSec, 1, 15));
            obj.put("clipboardWhitelist", setToJson(clipboardWhitelist));
            obj.put("clipboardBlacklist", setToJson(clipboardBlacklist));
            obj.put("dotEnabled", dotEnabled);
            obj.put("forceLocationCapsule", forceLocationCapsule);
            obj.put("includeWifiScan", includeWifiScan);
            obj.put("includeBluetoothScan", includeBluetoothScan);
            obj.put("dotHoldMs", clamp(dotHoldMs, 1500, 6000));
            obj.put("dotLocationWhitelist", setToJson(dotLocationWhitelist));
            obj.put("dotBtScanQuiet", setToJson(dotBtScanQuiet));
            return obj.toString();
        } catch (Throwable t) {
            return "{}";
        }
    }

    public static GuardConfig fromJson(String raw) {
        GuardConfig cfg = defaults();
        if (raw == null || raw.trim().isEmpty()) return cfg;
        try {
            JSONObject obj = new JSONObject(raw);
            cfg.clipboardEnabled = obj.optBoolean("clipboardEnabled", true);
            cfg.clipboardTimeoutSec = clamp(obj.optInt("clipboardTimeoutSec", 8), 3, 15);
            cfg.clipboardCooldownSec = clamp(obj.optInt("clipboardCooldownSec", 4), 1, 15);
            if (obj.has("clipboardWhitelist")) {
                cfg.clipboardWhitelist = jsonToSet(obj.optJSONArray("clipboardWhitelist"));
            }
            if (obj.has("clipboardBlacklist")) {
                cfg.clipboardBlacklist = jsonToSet(obj.optJSONArray("clipboardBlacklist"));
            }
            cfg.dotEnabled = obj.optBoolean("dotEnabled", true);
            cfg.forceLocationCapsule = obj.optBoolean("forceLocationCapsule", true);
            cfg.includeWifiScan = obj.optBoolean("includeWifiScan", true);
            cfg.includeBluetoothScan = obj.optBoolean("includeBluetoothScan", true);
            cfg.dotHoldMs = clamp(obj.optInt("dotHoldMs", 4000), 1500, 6000);
            if (obj.has("dotLocationWhitelist")) {
                cfg.dotLocationWhitelist = jsonToSet(obj.optJSONArray("dotLocationWhitelist"));
            }
            if (obj.has("dotBtScanQuiet")) {
                cfg.dotBtScanQuiet = jsonToSet(obj.optJSONArray("dotBtScanQuiet"));
            }
        } catch (Throwable ignored) {
        }
        return cfg;
    }

    private static JSONArray setToJson(Set<String> set) {
        JSONArray arr = new JSONArray();
        if (set != null) {
            for (String s : set) {
                if (s != null && !s.isEmpty()) arr.put(s);
            }
        }
        return arr;
    }

    private static Set<String> jsonToSet(JSONArray arr) {
        Set<String> out = new HashSet<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "");
                if (!s.isEmpty()) out.add(s);
            }
        }
        return out;
    }

    private static int clamp(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }

    public static void logEvent(String cat, String action, String pkg, int uid, int userId, String op, String detail) {
        try {
            JSONObject o = new JSONObject();
            o.put("ts", System.currentTimeMillis());
            o.put("cat", cat);
            o.put("action", action);
            o.put("pkg", pkg != null ? pkg : "");
            o.put("uid", uid);
            o.put("u", userId);
            o.put("op", op != null ? op : "");
            if (detail != null && !detail.isEmpty()) {
                o.put("detail", detail);
            }
            Log.i(LOG_TAG_EVENT, o.toString());
        } catch (Throwable ignored) {
        }
    }

    public static void logHealth(String scope, String proc, int installed, int expected, String extra) {
        try {
            JSONObject o = new JSONObject();
            o.put("ts", System.currentTimeMillis());
            o.put("scope", scope);
            o.put("proc", proc);
            o.put("installed", installed);
            o.put("expected", expected);
            o.put("ok", installed >= expected);
            if (extra != null) o.put("extra", extra);
            String line = o.toString();
            Log.i(LOG_TAG_HEALTH, line);
            XposedBridge.log("[" + LOG_TAG_HEALTH + "] " + line);
        } catch (Throwable ignored) {
        }
    }

    public static void logDebug(String msg) {
        Log.i(LOG_TAG_DEBUG, msg);
        XposedBridge.log("[" + LOG_TAG_DEBUG + "] " + msg);
    }
}
