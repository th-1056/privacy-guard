package com.th1056.privacyguard.xposed;

import android.app.AppOpsManager;
import android.app.Application;
import android.app.StatusBarManager;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.os.UserHandle;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 安全中心（com.miui.securitycenter）+ SystemUI（com.android.systemui）隐私蓝点与胶囊无豁免 Hook。
 * 支持热加载 GuardConfig：定位蓝点白名单、Wi-Fi/蓝牙侧信道开关、胶囊留存时长与总开关实时生效。
 */
public final class PrivacyDotHook {

    private static final int OP_COARSE_LOCATION = 0;
    private static final int OP_FINE_LOCATION = 1;
    private static final int OP_MONITOR_LOCATION = 41;
    private static final int OP_MONITOR_HIGH_POWER_LOCATION = 42;

    private static final Map<String, Long> sActiveStartMs = new ConcurrentHashMap<>();
    private static final Map<String, Runnable> sPendingHideRunnables = new ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> sBypassDelay = new ThreadLocal<>();

    private static volatile Handler sMainHandler;
    private static volatile int sOpWifiScan = 10;
    private static volatile int sOpBluetoothScan = 77;
    private static volatile long sPermIdLocation = -1L;

    private static Handler getMainHandler() {
        Handler h = sMainHandler;
        if (h == null) {
            Looper looper = Looper.getMainLooper();
            if (looper == null) looper = Looper.myLooper();
            if (looper != null) {
                h = new Handler(looper);
                sMainHandler = h;
            }
        }
        return h;
    }

    private static Context getAppContextSafe() {
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Method m = atCls.getDeclaredMethod("currentApplication");
            m.setAccessible(true);
            return (Application) m.invoke(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void hookSecurityCenter(XC_LoadPackage.LoadPackageParam lpparam) {
        final ClassLoader cl = lpparam.classLoader;
        resolveOpCodesAndPermIds(cl);

        int installed = 0;
        installed += hookAppOpsUtilsCompat(cl);
        installed += hookWhitelistClasses(cl);
        installed += hookFlaresMonitorAndRenderer(cl);
        installed += hookNoteDurationHandler();

        if ("com.miui.securitycenter.remote".equals(lpparam.processName)
                || "com.miui.securitycenter".equals(lpparam.processName)) {
            GuardConfig.logHealth("securitycenter", lpparam.processName, installed, 13,
                    "wifi=" + sOpWifiScan + ",bt=" + sOpBluetoothScan + ",loc=" + sPermIdLocation);
        }
    }

    private static void resolveOpCodesAndPermIds(ClassLoader cl) {
        try {
            Method strOpToOp = AppOpsManager.class.getMethod("strOpToOp", String.class);
            Object w = strOpToOp.invoke(null, "android:wifi_scan");
            if (w instanceof Integer && (Integer) w >= 0) sOpWifiScan = (Integer) w;
            Object b = strOpToOp.invoke(null, "android:bluetooth_scan");
            if (b instanceof Integer && (Integer) b >= 0) sOpBluetoothScan = (Integer) b;
        } catch (Throwable ignored) {
        }
        try {
            Class<?> pmCls = XposedHelpers.findClass("com.miui.permission.PermissionManager", cl);
            Field f = pmCls.getField("PERM_ID_LOCATION");
            sPermIdLocation = f.getLong(null);
        } catch (Throwable ignored) {
        }
    }

    private static int hookAppOpsUtilsCompat(ClassLoader cl) {
        int count = 0;
        try {
            Class<?> compatCls = XposedHelpers.findClass(
                    "com.miui.permcenter.compact.AppOpsUtilsCompat", cl);
            for (Method m : compatCls.getDeclaredMethods()) {
                if (!"startWatchingNoted".equals(m.getName())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 3 && p[0] == AppOpsManager.class && p[1] == int[].class) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            int[] ops = (int[]) param.args[1];
                            if (ops == null) return;
                            boolean hasLoc = false, hasWifi = false, hasBt = false;
                            for (int op : ops) {
                                if (op == OP_FINE_LOCATION || op == OP_COARSE_LOCATION) hasLoc = true;
                                if (op == sOpWifiScan) hasWifi = true;
                                if (op == sOpBluetoothScan) hasBt = true;
                            }
                            if (!hasLoc || (hasWifi && hasBt)) return;
                            int extra = (hasWifi ? 0 : 1) + (hasBt ? 0 : 1);
                            int[] extended = Arrays.copyOf(ops, ops.length + extra);
                            int idx = ops.length;
                            if (!hasWifi) extended[idx++] = sOpWifiScan;
                            if (!hasBt) extended[idx] = sOpBluetoothScan;
                            param.args[1] = extended;
                        }
                    });
                    count++;
                }
            }
            XposedHelpers.findAndHookMethod(compatCls, "switchOpToMiuiFlaresPermission", int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            int op = (Integer) param.args[0];
                            if ((op == sOpWifiScan || op == sOpBluetoothScan) && sPermIdLocation > 0L) {
                                param.setResult(sPermIdLocation);
                            }
                        }
                    });
            count++;
        } catch (Throwable t) {
            GuardConfig.logDebug("hookAppOpsUtilsCompat failed: " + t);
        }
        return count;
    }

    private static int hookWhitelistClasses(ClassLoader cl) {
        int count = 0;
        try {
            Class<?> tfc = XposedHelpers.findClass("tf.c", cl);
            XposedHelpers.findAndHookMethod(tfc, "s",
                    Context.class, String.class, int.class, long.class, boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Context ctx = (Context) param.args[0];
                            GuardConfig cfg = GuardConfig.getCached(ctx != null ? ctx : getAppContextSafe());
                            if (!cfg.dotEnabled) return;
                            String pkg = (String) param.args[1];
                            long permId = (Long) param.args[3];
                            if (pkg != null && sPermIdLocation > 0L
                                    && permId == sPermIdLocation
                                    && cfg.dotLocationWhitelist.contains(pkg)) {
                                param.setResult(Boolean.TRUE);
                                return;
                            }
                            param.setResult(Boolean.FALSE);
                        }
                    });
            count++;
        } catch (Throwable t) {
            GuardConfig.logDebug("hook tf.c.s failed: " + t);
        }

        try {
            Class<?> tfd = XposedHelpers.findClass("tf.d", cl);
            XposedHelpers.findAndHookMethod(tfd, "f",
                    Context.class, String.class, long.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Context ctx = (Context) param.args[0];
                            if (!GuardConfig.getCached(ctx != null ? ctx : getAppContextSafe()).dotEnabled) return;
                            param.setResult(Boolean.FALSE);
                        }
                    });
            count++;
            XposedHelpers.findAndHookMethod(tfd, "h",
                    Context.class, String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Context ctx = (Context) param.args[0];
                            if (!GuardConfig.getCached(ctx != null ? ctx : getAppContextSafe()).dotEnabled) return;
                            param.setResult(Boolean.FALSE);
                        }
                    });
            count++;
        } catch (Throwable t) {
            GuardConfig.logDebug("hook tf.d failed: " + t);
        }
        return count;
    }

    private static int hookFlaresMonitorAndRenderer(ClassLoader cl) {
        int count = 0;

        // (a) Lrf/y$c;.onOpNoted
        try {
            Class<?> rfy = XposedHelpers.findClass("rf.y", cl);
            Class<?> rfyC = XposedHelpers.findClass("rf.y$c", cl);
            final Method methodP0 = rfy.getDeclaredMethod(
                    "P0", int.class, int.class, String.class, boolean.class, boolean.class);
            methodP0.setAccessible(true);
            final Method methodI0 = rfy.getDeclaredMethod("i0", int.class);
            methodI0.setAccessible(true);
            final Field fieldOuter = rfyC.getDeclaredField("a");
            fieldOuter.setAccessible(true);

            XposedHelpers.findAndHookMethod(rfyC, "onOpNoted",
                    int.class, int.class, String.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            GuardConfig cfg = GuardConfig.getCached(getAppContextSafe());
                            if (!cfg.dotEnabled) return;

                            int op = (Integer) param.args[0];
                            int uid = (Integer) param.args[1];
                            String pkg = (String) param.args[2];
                            int result = (Integer) param.args[3];

                            if (result != AppOpsManager.MODE_ALLOWED || pkg == null) {
                                param.setResult(null);
                                return;
                            }
                            if (op == sOpWifiScan && !cfg.includeWifiScan) {
                                param.setResult(null);
                                return;
                            }
                            if (op == sOpBluetoothScan && (!cfg.includeBluetoothScan || cfg.dotBtScanQuiet.contains(pkg))) {
                                param.setResult(null);
                                return;
                            }
                            if (isLocationOrScanOp(op) && cfg.dotLocationWhitelist.contains(pkg)) {
                                param.setResult(null);
                                return;
                            }

                            try {
                                Object outer = fieldOuter.get(param.thisObject);
                                if (outer == null) return;
                                boolean userMatch = (Boolean) methodI0.invoke(outer, uid);
                                if (!userMatch) {
                                    param.setResult(null);
                                    return;
                                }
                                int userId = getUserIdFromUid(uid);
                                String cat = (op == sOpWifiScan || op == sOpBluetoothScan) ? "scan" : "loc";
                                GuardConfig.logEvent(cat, "show", pkg, uid, userId, opName(op), "noted");
                                methodP0.invoke(outer, op, userId, pkg, Boolean.TRUE, Boolean.TRUE);
                                param.setResult(null);
                            } catch (Throwable t) {
                                GuardConfig.logDebug("onOpNoted dispatch error: " + t);
                            }
                        }
                    });
            count++;
        } catch (Throwable t) {
            GuardConfig.logDebug("hook rf.y$c.onOpNoted failed: " + t);
        }

        // (b) Lrf/y;.P0
        try {
            Class<?> rfy = XposedHelpers.findClass("rf.y", cl);
            XposedHelpers.findAndHookMethod(rfy, "P0",
                    int.class, int.class, String.class, boolean.class, boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            GuardConfig cfg = GuardConfig.getCached(getAppContextSafe());
                            if (!cfg.dotEnabled) return;
                            int op = (Integer) param.args[0];
                            int userId = (Integer) param.args[1];
                            String pkg = (String) param.args[2];
                            boolean active = (Boolean) param.args[3];
                            boolean isNote = (Boolean) param.args[4];

                            if (pkg != null && isLocationOrScanOp(op) && cfg.dotLocationWhitelist.contains(pkg)) {
                                param.setResult(Boolean.FALSE);
                                return;
                            }
                            if (active && !isNote && pkg != null && isLocationOrScanOp(op)) {
                                String cat = (op == sOpWifiScan || op == sOpBluetoothScan) ? "scan" : "loc";
                                GuardConfig.logEvent(cat, "show", pkg, -1, userId, opName(op), "active");
                            }
                        }
                    });
            count++;
        } catch (Throwable t) {
            GuardConfig.logDebug("hook rf.y.P0 failed: " + t);
        }

        // (c) Lrf/y;.K0
        try {
            Class<?> rfy = XposedHelpers.findClass("rf.y", cl);
            XposedHelpers.findAndHookMethod(rfy, "K0",
                    int.class, String.class, long.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            GuardConfig cfg = GuardConfig.getCached(getAppContextSafe());
                            if (!cfg.dotEnabled || !cfg.forceLocationCapsule) return;
                            long permId = (Long) param.args[2];
                            if (sPermIdLocation > 0L && permId == sPermIdLocation) {
                                param.setResult(Boolean.FALSE);
                            }
                        }
                    });
            count++;
        } catch (Throwable t) {
            GuardConfig.logDebug("hook rf.y.K0 failed: " + t);
        }

        // (d) Lrf/h;.s
        try {
            Class<?> rfh = XposedHelpers.findClass("rf.h", cl);
            XposedHelpers.findAndHookMethod(rfh, "s", List.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    GuardConfig cfg = GuardConfig.getCached(getAppContextSafe());
                    if (!cfg.dotEnabled || !cfg.forceLocationCapsule) return;
                    param.setResult(Boolean.FALSE);
                }
            });
            count++;
        } catch (Throwable t) {
            GuardConfig.logDebug("hook rf.h.s failed: " + t);
        }

        // (d2) 免内联边界：StatusBar.isSkipCapsuleAnimation + StatusBarManager.setStatus
        try {
            Class<?> sbCls = XposedHelpers.findClass(
                    "com.miui.permcenter.privacymanager.StatusBar", cl);
            XposedHelpers.findAndHookMethod(sbCls, "isSkipCapsuleAnimation", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    GuardConfig cfg = GuardConfig.getCached(getAppContextSafe());
                    if (!cfg.dotEnabled || !cfg.forceLocationCapsule) return;
                    param.setResult(Boolean.FALSE);
                }
            });
            count++;
        } catch (Throwable t) {
            GuardConfig.logDebug("hook StatusBar.isSkipCapsuleAnimation failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(StatusBarManager.class, "setStatus",
                    int.class, String.class, Bundle.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            GuardConfig cfg = GuardConfig.getCached(getAppContextSafe());
                            if (!cfg.dotEnabled || !cfg.forceLocationCapsule) return;
                            int event = (Integer) param.args[0];
                            String action = (String) param.args[1];
                            Bundle bundle = (Bundle) param.args[2];
                            if (event == 1 && "action_update_prompt".equals(action) && bundle != null) {
                                bundle.putBoolean("key_skip_capsule_animation", false);
                            }
                        }
                    });
            count++;
        } catch (Throwable t) {
            GuardConfig.logDebug("hook StatusBarManager.setStatus failed: " + t);
        }

        // (e) Lrf/y;.Q0 — 持续态短闪补齐
        try {
            Class<?> rfy = XposedHelpers.findClass("rf.y", cl);
            final Method methodQ0 = rfy.getDeclaredMethod(
                    "Q0", int.class, String.class, int.class, boolean.class, boolean.class, boolean.class);
            methodQ0.setAccessible(true);

            XposedBridge.hookMethod(methodQ0, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(sBypassDelay.get())) return;
                    GuardConfig cfg = GuardConfig.getCached(getAppContextSafe());
                    if (!cfg.dotEnabled) return;

                    final int userId = (Integer) param.args[0];
                    final String pkg = (String) param.args[1];
                    final int op = (Integer) param.args[2];
                    final boolean active = (Boolean) param.args[3];
                    final boolean isTerminal = (Boolean) param.args[4];
                    final boolean isNote = (Boolean) param.args[5];

                    if (isNote || isTerminal || pkg == null || !isLocationOrScanOp(op)) return;

                    final long minActiveMs = Math.max(1500L, cfg.dotHoldMs - 500L);
                    final String key = userId + ":" + pkg + ":" + op;
                    final Handler mainHandler = getMainHandler();
                    if (active) {
                        Runnable pending = sPendingHideRunnables.remove(key);
                        if (pending != null && mainHandler != null) mainHandler.removeCallbacks(pending);
                        sActiveStartMs.put(key, SystemClock.elapsedRealtime());
                    } else {
                        Long startMs = sActiveStartMs.get(key);
                        if (startMs == null || mainHandler == null) return;
                        long elapsed = SystemClock.elapsedRealtime() - startMs;
                        long remain = minActiveMs - elapsed;
                        if (remain > 100L) {
                            final Object target = param.thisObject;
                            Runnable old = sPendingHideRunnables.remove(key);
                            if (old != null) mainHandler.removeCallbacks(old);
                            Runnable delayedHide = new Runnable() {
                                @Override
                                public void run() {
                                    sPendingHideRunnables.remove(key);
                                    sActiveStartMs.remove(key);
                                    sBypassDelay.set(Boolean.TRUE);
                                    try {
                                        methodQ0.invoke(target, userId, pkg, op,
                                                Boolean.FALSE, Boolean.FALSE, Boolean.FALSE);
                                    } catch (Throwable ignored) {
                                    } finally {
                                        sBypassDelay.remove();
                                    }
                                }
                            };
                            sPendingHideRunnables.put(key, delayedHide);
                            mainHandler.postDelayed(delayedHide, remain);
                            param.setResult(null);
                        } else {
                            sActiveStartMs.remove(key);
                        }
                    }
                }
            });
            count++;
        } catch (Throwable t) {
            GuardConfig.logDebug("hook rf.y.Q0 failed: " + t);
        }

        return count;
    }

    private static int hookNoteDurationHandler() {
        try {
            XposedHelpers.findAndHookMethod(Handler.class, "sendMessageDelayed",
                    Message.class, long.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            long delay = (Long) param.args[1];
                            if (delay != 1000L) return;
                            Message msg = (Message) param.args[0];
                            if (msg == null || msg.arg2 != 11 || msg.obj == null) return;
                            if (msg.obj.getClass().getName().endsWith(".StatusBar")) {
                                GuardConfig cfg = GuardConfig.getCached(getAppContextSafe());
                                if (cfg.dotEnabled) {
                                    param.args[1] = (long) cfg.dotHoldMs;
                                }
                            }
                        }
                    });
            return 1;
        } catch (Throwable t) {
            GuardConfig.logDebug("hook Handler.sendMessageDelayed failed: " + t);
            return 0;
        }
    }

    public static void hookSystemUi(XC_LoadPackage.LoadPackageParam lpparam) {
        final ClassLoader cl = lpparam.classLoader;
        Class<?> filterCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.privacy.MiuiPrivacyOpFilter", cl);
        if (filterCls == null) return;

        int count = 0;
        try {
            for (Method m : filterCls.getDeclaredMethods()) {
                if (!"shouldFilter".equals(m.getName())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        GuardConfig cfg = GuardConfig.getCached(getAppContextSafe());
                        if (!cfg.dotEnabled) return;
                        if (param.args != null && param.args.length >= 2) {
                            String pkg = (String) param.args[1];
                            if (pkg == null) return;
                            boolean isLocation = false;
                            if (param.args.length >= 3 && param.args[2] != null) {
                                isLocation = param.args[2].toString().contains("LOCATION");
                            }
                            if (isLocation && cfg.dotLocationWhitelist.contains(pkg)) {
                                param.setResult(Boolean.TRUE);
                                return;
                            }
                            param.setResult(Boolean.FALSE);
                        }
                    }
                });
                count++;
            }
        } catch (Throwable t) {
            GuardConfig.logDebug("hook MiuiPrivacyOpFilter failed: " + t);
        }

        GuardConfig.logHealth("systemui", lpparam.processName, count, 1, "MiuiPrivacyOpFilter");
    }

    private static boolean isLocationOrScanOp(int op) {
        return op == OP_COARSE_LOCATION
                || op == OP_FINE_LOCATION
                || op == OP_MONITOR_LOCATION
                || op == OP_MONITOR_HIGH_POWER_LOCATION
                || op == sOpWifiScan
                || op == sOpBluetoothScan;
    }

    private static int getUserIdFromUid(int uid) {
        try {
            Method m = UserHandle.class.getMethod("getUserId", int.class);
            return (Integer) m.invoke(null, uid);
        } catch (Throwable ignored) {
            return uid / 100000;
        }
    }

    private static String opName(int op) {
        if (op == OP_COARSE_LOCATION) return "COARSE_LOC";
        if (op == OP_FINE_LOCATION) return "FINE_LOC";
        if (op == OP_MONITOR_LOCATION) return "MONITOR_LOC";
        if (op == OP_MONITOR_HIGH_POWER_LOCATION) return "HIGH_PWR_LOC";
        if (op == sOpWifiScan) return "WIFI_SCAN";
        if (op == sOpBluetoothScan) return "BT_SCAN";
        return "OP_" + op;
    }
}
