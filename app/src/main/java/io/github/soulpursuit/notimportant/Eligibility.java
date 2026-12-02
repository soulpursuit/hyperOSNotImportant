package io.github.soulpursuit.notimportant;

import android.app.Notification;

import de.robv.android.xposed.XposedHelpers;

/** 判断一条通知是否允许模块接管。 */
public final class Eligibility {

    private static Class<?> sMiuiBaseNotifUtil;

    private Eligibility() {
    }

    public static synchronized void init(ClassLoader cl) {
        if (sMiuiBaseNotifUtil != null) {
            return;
        }
        try {
            sMiuiBaseNotifUtil = XposedHelpers.findClass(
                    "com.miui.systemui.notification.MiuiBaseNotifUtil", cl);
        } catch (Throwable t) {
            QLog.w("MiuiBaseNotifUtil missing: " + t);
        }
    }

    public static boolean canManage(Object coordinator, Object entry) {
        try {
            Object sbn = Ref.sbn(entry);
            if (sbn == null) {
                return false;
            }
            Notification n = Ref.notification(entry);
            String pkg = Ref.packageName(entry);
            if (n == null || pkg == null) {
                return false;
            }
            if ("android".equals(pkg) || "com.android.systemui".equals(pkg)) {
                return false;
            }
            if (n.extras != null && n.extras.getBoolean("miui_unimportant", false)) {
                return false;
            }
            if (isFoldEntrance(n)) {
                return false;
            }
            if (Ref.getBool(sbn, "mIsFocusNotification")) {
                return false;
            }
            if (isGroupSummary(n)) {
                return false;
            }
            if (isMedia(sbn, n)) {
                return false;
            }
            if (isHighPriority(coordinator, entry)) {
                return false;
            }
            if (!isSameUser(coordinator, sbn)) {
                return false;
            }
            // contentView 为空只影响“自动判定”，显式规则/native 规则仍可折叠；
            // 具体保守逻辑放在 Classifier.decide 里。
            return true;
        } catch (Throwable t) {
            QLog.d("eligibility error: " + t);
            return false;
        }
    }

    static boolean isFoldEntrance(Notification n) {
        if (sMiuiBaseNotifUtil != null) {
            try {
                Object result = XposedHelpers.callStaticMethod(
                        sMiuiBaseNotifUtil, "isFoldEntrance", n);
                if (result instanceof Boolean) {
                    return (Boolean) result;
                }
            } catch (Throwable ignored) {
            }
        }
        return n.extras != null && n.extras.getBoolean("miui_unimportant", false);
    }

    static boolean isGroupSummary(Notification n) {
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
            return true;
        }
        try {
            Object result = XposedHelpers.callMethod(n, "isGroupSummary");
            return result instanceof Boolean && (Boolean) result;
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean isMedia(Object sbn, Notification n) {
        try {
            if (Ref.getBool(sbn, "isMediaNotification")) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            Object result = XposedHelpers.callMethod(n, "isMediaNotification");
            if (result instanceof Boolean && (Boolean) result) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return Notification.CATEGORY_TRANSPORT.equals(n.category);
    }

    static boolean isHighPriority(Object coordinator, Object entry) {
        try {
            Object helper = Ref.get(coordinator, "highPriorityHelper");
            if (helper == null) {
                return false;
            }
            Object result = Ref.call(helper, "isHighPriority", entry);
            return result instanceof Boolean && (Boolean) result;
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean isSameUser(Object coordinator, Object sbn) {
        if (sMiuiBaseNotifUtil == null) {
            return true;
        }
        try {
            Object tracker = Ref.get(coordinator, "userTracker");
            int userId = Ref.callInt(tracker, "getUserId");
            Object result = XposedHelpers.callStaticMethod(
                    sMiuiBaseNotifUtil, "isSameUser", sbn, userId);
            return !(result instanceof Boolean) || (Boolean) result;
        } catch (Throwable t) {
            return true;
        }
    }
}
