package io.github.soulpursuit.notimportant;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** LSPosed 入口。 */
public final class NotImportantEntry implements IXposedHookLoadPackage {

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (!BuildCheck.isTargetPackage(lp.packageName)) {
            return;
        }
        try {
            BuildCheck.logEnvironment(lp.packageName, lp.classLoader);
            if (BuildCheck.PKG_SYSTEMUI.equals(lp.packageName)) {
                if (!BuildCheck.isFoldAvailable(lp.classLoader)) {
                    QLog.w("native fold is suppressed on this build; SystemUI hooks skipped");
                    return;
                }
                new SystemUiHooks(lp.classLoader).install();
            } else {
                new SettingsHooks(lp.classLoader).install();
            }
            QLog.i("module loaded in " + lp.packageName);
        } catch (Throwable t) {
            QLog.e("install failed in " + lp.packageName, t);
            XposedBridge.log(t);
        }
    }
}
