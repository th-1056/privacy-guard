package com.th1056.privacyguard.xposed;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * PrivacyGuard v1.0.0 统一 Vector (LSPosed) 入口。
 * 作用域仅限：system/0、com.miui.securitycenter/0、com.android.systemui/0。
 */
public final class HookEntry implements IXposedHookLoadPackage {

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.packageName == null) return;
        switch (lpparam.packageName) {
            case "android":
                ClipboardGuardHook.install(lpparam);
                break;
            case "com.miui.securitycenter":
                PrivacyDotHook.hookSecurityCenter(lpparam);
                break;
            case "com.android.systemui":
                PrivacyDotHook.hookSystemUi(lpparam);
                break;
            default:
                break;
        }
    }
}
