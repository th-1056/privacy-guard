package com.th1056.privacyguard.xposed;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.Context;
import android.content.DialogInterface;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Handler;
import android.os.PersistableBundle;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.view.Window;
import android.view.WindowManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * system_server（system/0）剪贴板读前 2 键询问 Hook。
 * 支持热加载 GuardConfig（白名单始终放行 / 黑名单静默给空 / 默认 2 键弹窗）以及 5 分钟免问磁贴。
 */
public final class ClipboardGuardHook {

    private static final int OP_READ_CLIPBOARD = 29;

    private static final AtomicLong sClipGeneration = new AtomicLong(1L);
    private static final Map<String, Boolean> sAllowedCache = new ConcurrentHashMap<>();
    private static final Map<String, Long> sDenyCooldown = new ConcurrentHashMap<>();
    private static final Map<Integer, PendingPrompt> sInFlight = new ConcurrentHashMap<>();

    private static Field fImplThis0;
    private static Field fServiceLock;
    private static Field fServicePm;
    private static Field fClipData;
    private static Field fClipUid;

    private static Method mGetIntendingUid;
    private static Method mGetIntendingDeviceId;
    private static Method mIsDeviceLocked;
    private static Method mIsDefaultIme;
    private static Method mGetClipboardLocked;
    private static Method mClipboardAccessAllowed;
    private static Method mUiThreadGetHandler;
    private static Method mCurrentActivityThread;
    private static Method mGetSystemUiContext;
    private static Method mGetUserId;
    private static Method mGetAppId;

    private static final class PendingPrompt {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean resolved = new AtomicBoolean(false);
        volatile boolean allowed = false;

        void resolve(boolean allow) {
            if (resolved.compareAndSet(false, true)) {
                this.allowed = allow;
                latch.countDown();
            }
        }
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        final ClassLoader cl = lpparam.classLoader;
        try {
            initReflection(cl);
        } catch (Throwable t) {
            GuardConfig.logDebug("ClipboardGuard initReflection failed: " + t);
            GuardConfig.logHealth("system", lpparam.processName, 0, 2, "reflect:" + t);
            return;
        }

        int installed = 0;

        // 1. 写入新剪贴板时递增代次并清空单次放行缓存
        try {
            Class<?> svcCls = XposedHelpers.findClass(
                    "com.android.server.clipboard.ClipboardService", cl);
            Class<?> clipCls = XposedHelpers.findClass(
                    "com.android.server.clipboard.ClipboardService$Clipboard", cl);
            XposedHelpers.findAndHookMethod(svcCls, "setPrimaryClipInternalLocked",
                    clipCls, ClipData.class, int.class, String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            ClipData clip = (ClipData) param.args[1];
                            if (clip != null && clip.getItemCount() > 0) {
                                sClipGeneration.incrementAndGet();
                                sAllowedCache.clear();
                                sDenyCooldown.clear();
                            }
                        }
                    });
            installed++;
        } catch (Throwable t) {
            GuardConfig.logDebug("hook setPrimaryClipInternalLocked failed: " + t);
        }

        // 2. 在锁外拦截 getPrimaryClip
        try {
            Class<?> implCls = XposedHelpers.findClass(
                    "com.android.server.clipboard.ClipboardService$ClipboardImpl", cl);
            XposedHelpers.findAndHookMethod(implCls, "getPrimaryClip",
                    String.class, String.class, int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            handleBeforeGetPrimaryClip(param);
                        }
                    });
            installed++;
        } catch (Throwable t) {
            GuardConfig.logDebug("hook ClipboardImpl.getPrimaryClip failed: " + t);
        }

        GuardConfig.logHealth("system", lpparam.processName, installed, 2, "ClipboardGuard");
    }

    private static void initReflection(ClassLoader cl) throws Throwable {
        Class<?> svcCls = XposedHelpers.findClass("com.android.server.clipboard.ClipboardService", cl);
        Class<?> implCls = XposedHelpers.findClass("com.android.server.clipboard.ClipboardService$ClipboardImpl", cl);
        Class<?> clipCls = XposedHelpers.findClass("com.android.server.clipboard.ClipboardService$Clipboard", cl);

        fImplThis0 = implCls.getDeclaredField("this$0");
        fImplThis0.setAccessible(true);
        fServiceLock = svcCls.getDeclaredField("mLock");
        fServiceLock.setAccessible(true);
        fServicePm = svcCls.getDeclaredField("mPm");
        fServicePm.setAccessible(true);
        fClipData = clipCls.getDeclaredField("primaryClip");
        fClipData.setAccessible(true);
        fClipUid = clipCls.getDeclaredField("primaryClipUid");
        fClipUid.setAccessible(true);

        mGetIntendingUid = svcCls.getDeclaredMethod("getIntendingUid", String.class, int.class);
        mGetIntendingUid.setAccessible(true);
        mGetIntendingDeviceId = svcCls.getDeclaredMethod("getIntendingDeviceId", int.class, int.class);
        mGetIntendingDeviceId.setAccessible(true);
        mIsDeviceLocked = svcCls.getDeclaredMethod("isDeviceLocked", int.class, int.class);
        mIsDeviceLocked.setAccessible(true);
        mIsDefaultIme = svcCls.getDeclaredMethod("isDefaultIme", int.class, String.class);
        mIsDefaultIme.setAccessible(true);
        mGetClipboardLocked = svcCls.getDeclaredMethod("getClipboardLocked", int.class, int.class);
        mGetClipboardLocked.setAccessible(true);
        mClipboardAccessAllowed = svcCls.getDeclaredMethod("clipboardAccessAllowed",
                int.class, String.class, String.class, int.class, int.class, int.class,
                boolean.class, boolean.class);
        mClipboardAccessAllowed.setAccessible(true);

        Class<?> uiThreadCls = XposedHelpers.findClass("com.android.server.UiThread", cl);
        mUiThreadGetHandler = uiThreadCls.getDeclaredMethod("getHandler");
        mUiThreadGetHandler.setAccessible(true);

        Class<?> atCls = Class.forName("android.app.ActivityThread");
        mCurrentActivityThread = atCls.getDeclaredMethod("currentActivityThread");
        mCurrentActivityThread.setAccessible(true);
        mGetSystemUiContext = atCls.getDeclaredMethod("getSystemUiContext");
        mGetSystemUiContext.setAccessible(true);

        mGetUserId = UserHandle.class.getMethod("getUserId", int.class);
        mGetAppId = UserHandle.class.getMethod("getAppId", int.class);
    }

    private static void handleBeforeGetPrimaryClip(XC_MethodHook.MethodHookParam param) {
        if (Binder.getCallingPid() == Process.myPid()) return;

        final String pkg = (String) param.args[0];
        final String attributionTag = (String) param.args[1];
        final int userId = (Integer) param.args[2];
        final int deviceId = (Integer) param.args[3];
        if (pkg == null) return;

        try {
            final Context sysUiCtx = getSystemUiContextSafe();
            final GuardConfig cfg = GuardConfig.getCached(sysUiCtx);
            if (!cfg.clipboardEnabled) return;

            final Object service = fImplThis0.get(param.thisObject);
            if (service == null) return;

            final int callingUid = (Integer) mGetIntendingUid.invoke(service, pkg, userId);
            final int appId = (Integer) mGetAppId.invoke(null, callingUid);
            if (appId <= 2000) return;

            final int callingUserId = (Integer) mGetUserId.invoke(null, callingUid);
            final int callingDeviceId = (Integer) mGetIntendingDeviceId.invoke(service, deviceId, callingUid);

            // 默认输入法或用户白名单直接放行
            if (cfg.clipboardWhitelist.contains(pkg)
                    || Boolean.TRUE.equals(mIsDefaultIme.invoke(service, callingUserId, pkg))) {
                return;
            }

            if (Boolean.TRUE.equals(mIsDeviceLocked.invoke(service, callingUserId, deviceId))) {
                return;
            }
            boolean wouldAllow = Boolean.TRUE.equals(mClipboardAccessAllowed.invoke(
                    service, OP_READ_CLIPBOARD, pkg, attributionTag,
                    callingUid, callingUserId, callingDeviceId,
                    Boolean.FALSE, Boolean.FALSE));
            if (!wouldAllow) return;

            // 微秒级持有 mLock 读取快照后立即释放
            final ClipData snapshotClip;
            final int primaryClipUid;
            final Object lock = fServiceLock.get(service);
            synchronized (lock) {
                Object clipObj = mGetClipboardLocked.invoke(service, callingUserId, callingDeviceId);
                if (clipObj == null) return;
                snapshotClip = (ClipData) fClipData.get(clipObj);
                primaryClipUid = (Integer) fClipUid.get(clipObj);
            }

            if (snapshotClip == null || snapshotClip.getItemCount() == 0) return;
            if (primaryClipUid == callingUid) return;

            final String safePreview = buildSafePreview(snapshotClip);

            // 用户黑名单：静默返回空剪贴板，不弹询问窗
            if (cfg.clipboardBlacklist.contains(pkg)) {
                GuardConfig.logEvent("clip", "block", pkg, callingUid, callingUserId, "READ_CLIPBOARD", safePreview);
                param.setResult(null);
                return;
            }

            // 5 分钟免问磁贴生效期间直接放行
            long bypassUntil = GuardConfig.getCachedBypassUntilMs(sysUiCtx);
            if (bypassUntil > System.currentTimeMillis()) {
                GuardConfig.logEvent("clip", "bypass", pkg, callingUid, callingUserId, "READ_CLIPBOARD", safePreview);
                return;
            }

            final long gen = sClipGeneration.get();
            final String cacheKey = callingUid + ":" + gen;
            if (Boolean.TRUE.equals(sAllowedCache.get(cacheKey))) {
                return;
            }

            long cooldownMs = cfg.clipboardCooldownSec * 1000L;
            Long lastDenyMs = sDenyCooldown.get(cacheKey);
            if (lastDenyMs != null && (SystemClock.elapsedRealtime() - lastDenyMs) < cooldownMs) {
                param.setResult(null);
                return;
            }

            if (sysUiCtx == null) return;
            long idToken = Binder.clearCallingIdentity();
            boolean interactive;
            String appLabel;
            try {
                PowerManager pm = (PowerManager) sysUiCtx.getSystemService(Context.POWER_SERVICE);
                interactive = (pm == null) || pm.isInteractive();
                appLabel = resolveAppLabel(service, sysUiCtx, pkg);
            } finally {
                Binder.restoreCallingIdentity(idToken);
            }

            if (!interactive) {
                GuardConfig.logEvent("clip", "deny", pkg, callingUid, callingUserId, "READ_CLIPBOARD", "screen_off");
                param.setResult(null);
                return;
            }

            PendingPrompt created = new PendingPrompt();
            PendingPrompt existing = sInFlight.putIfAbsent(callingUid, created);
            final PendingPrompt prompt = (existing != null) ? existing : created;
            final boolean isOwner = (existing == null);
            final long timeoutMs = cfg.clipboardTimeoutSec * 1000L;

            if (isOwner) {
                showPromptOnUiThread(sysUiCtx, appLabel, pkg, safePreview, timeoutMs, prompt);
            }

            boolean completed = false;
            boolean decision = false;
            try {
                completed = prompt.latch.await(timeoutMs + 500L, TimeUnit.MILLISECONDS);
                decision = completed && prompt.allowed;
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } finally {
                if (isOwner) {
                    sInFlight.remove(callingUid, prompt);
                }
            }

            if (decision) {
                sAllowedCache.put(cacheKey, Boolean.TRUE);
                sDenyCooldown.remove(cacheKey);
                GuardConfig.logEvent("clip", "allow", pkg, callingUid, callingUserId, "READ_CLIPBOARD", safePreview);
            } else {
                sDenyCooldown.put(cacheKey, SystemClock.elapsedRealtime());
                String act = completed ? "deny" : "timeout";
                GuardConfig.logEvent("clip", act, pkg, callingUid, callingUserId, "READ_CLIPBOARD", safePreview);
                param.setResult(null);
            }
        } catch (Throwable t) {
            GuardConfig.logDebug("handleBeforeGetPrimaryClip error: " + t);
        }
    }

    private static void showPromptOnUiThread(
            final Context sysUiCtx,
            final String appLabel,
            final String pkg,
            final String preview,
            final long timeoutMs,
            final PendingPrompt prompt) {
        try {
            final Handler uiHandler = (Handler) mUiThreadGetHandler.invoke(null);
            uiHandler.post(new Runnable() {
                @Override
                public void run() {
                    long token = Binder.clearCallingIdentity();
                    try {
                        AlertDialog.Builder builder = new AlertDialog.Builder(
                                sysUiCtx, android.R.style.Theme_DeviceDefault_Dialog_Alert);
                        builder.setTitle("剪贴板读取请求");
                        builder.setMessage("「" + appLabel + "」想要读取剪贴板\n\n内容预览：" + preview);
                        builder.setCancelable(true);
                        builder.setPositiveButton("允许本次", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                prompt.resolve(true);
                            }
                        });
                        builder.setNegativeButton("拒绝", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                prompt.resolve(false);
                            }
                        });
                        builder.setOnCancelListener(new DialogInterface.OnCancelListener() {
                            @Override
                            public void onCancel(DialogInterface dialog) {
                                prompt.resolve(false);
                            }
                        });

                        final AlertDialog dialog = builder.create();
                        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                            @Override
                            public void onDismiss(DialogInterface d) {
                                prompt.resolve(false);
                            }
                        });

                        Window win = dialog.getWindow();
                        if (win != null) {
                            win.setType(WindowManager.LayoutParams.TYPE_SYSTEM_ERROR);
                            WindowManager.LayoutParams lp = win.getAttributes();
                            lp.flags |= WindowManager.LayoutParams.FLAG_DIM_BEHIND;
                            lp.dimAmount = 0.35f;
                            lp.setTitle("PrivacyGuardClip:" + pkg);
                            win.setAttributes(lp);
                        }

                        dialog.show();

                        uiHandler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (!prompt.resolved.get()) {
                                    prompt.resolve(false);
                                    try {
                                        if (dialog.isShowing()) dialog.dismiss();
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                        }, timeoutMs);
                    } catch (Throwable t) {
                        GuardConfig.logDebug("showPromptOnUiThread error: " + t);
                        prompt.resolve(false);
                    } finally {
                        Binder.restoreCallingIdentity(token);
                    }
                }
            });
        } catch (Throwable t) {
            GuardConfig.logDebug("post to UiThread failed: " + t);
            prompt.resolve(false);
        }
    }

    private static Context getSystemUiContextSafe() {
        try {
            Object at = mCurrentActivityThread.invoke(null);
            if (at == null) return null;
            return (Context) mGetSystemUiContext.invoke(at);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String resolveAppLabel(Object service, Context sysUiCtx, String pkg) {
        try {
            PackageManager pm = (PackageManager) fServicePm.get(service);
            if (pm == null) pm = sysUiCtx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence label = pm.getApplicationLabel(ai);
            if (label != null && label.length() > 0) return label.toString();
        } catch (Throwable ignored) {
        }
        return pkg;
    }

    private static String buildSafePreview(ClipData clip) {
        try {
            ClipDescription desc = clip.getDescription();
            if (desc != null) {
                PersistableBundle extras = desc.getExtras();
                if (extras != null && extras.getBoolean("android.content.extra.IS_SENSITIVE", false)) {
                    return "[敏感/密码内容，已隐藏预览]";
                }
            }
            ClipData.Item item = clip.getItemAt(0);
            if (item == null) return "[非文本内容]";
            CharSequence text = item.getText();
            if (text != null && text.length() > 0) {
                String s = text.toString().replace('\r', ' ').replace('\n', ' ').trim();
                if (s.length() > 42) {
                    return "「" + s.substring(0, 42) + "…」";
                }
                return "「" + s + "」";
            }
            if (item.getUri() != null) return "[文件/图片 URI]";
            if (item.getIntent() != null) return "[Intent 数据]";
        } catch (Throwable ignored) {
        }
        return "[剪贴板内容]";
    }
}
