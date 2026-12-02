package io.github.soulpursuit.notimportant;

import android.os.Build;

import de.robv.android.xposed.XposedHelpers;

/** 构建/设备检查，以及目标 ROM 能力探测。 */
public final class BuildCheck {

    public static final String PKG_SYSTEMUI = "com.android.systemui";
    public static final String PKG_SETTINGS = "com.android.settings";

    private static ClassLoader sCachedLoader;
    private static boolean sFoldAvailable;

    private BuildCheck() {
    }

    public static boolean isTargetPackage(String pkg) {
        return PKG_SYSTEMUI.equals(pkg) || PKG_SETTINGS.equals(pkg);
    }

    /**
     * OS4 中国版 shouldSuppressFold() == false。国际版/Lite 版原生折叠被禁用，
     * 模块不接管，避免与不存在的能力冲突。
     */
    public static synchronized boolean isFoldAvailable(ClassLoader cl) {
        if (sCachedLoader == cl) {
            return sFoldAvailable;
        }
        sCachedLoader = cl;
        sFoldAvailable = false;
        try {
            Class<?> cls = XposedHelpers.findClass(
                    "com.miui.systemui.notification.MiuiBaseNotifUtil", cl);
            Object result = XposedHelpers.callStaticMethod(cls, "shouldSuppressFold");
            sFoldAvailable = result instanceof Boolean && !((Boolean) result);
        } catch (Throwable t) {
            QLog.w("MiuiBaseNotifUtil.shouldSuppressFold unavailable: " + t);
        }
        return sFoldAvailable;
    }

    public static void logEnvironment(String packageName, ClassLoader cl) {
        String incremental = getProperty(cl,
                "ro.mi.os.version.incremental");
        String device = getProperty(cl, "ro.product.device");
        QLog.i("loaded in " + packageName
                + " sdk=" + Build.VERSION.SDK_INT
                + " release=" + Build.VERSION.RELEASE
                + " device=" + device
                + " incremental=" + incremental
                + " foldAvailable=" + BuildCheck.isFoldAvailable(cl));
    }

    private static String getProperty(ClassLoader cl, String key) {
        try {
            Class<?> cls = XposedHelpers.findClass("android.os.SystemProperties", cl);
            Object value = XposedHelpers.callStaticMethod(cls, "get", key);
            return value == null ? "?" : String.valueOf(value);
        } catch (Throwable t) {
            return "?";
        }
    }
}
