package io.github.soulpursuit.notimportant;

import android.app.Notification;

import de.robv.android.xposed.XposedHelpers;

/** 反射封装。所有方法都可能抛异常，调用方按需捕获。 */
public final class Ref {

    private Ref() {
    }

    public static Object get(Object target, String field) {
        return XposedHelpers.getObjectField(target, field);
    }

    public static boolean getBool(Object target, String field) {
        return XposedHelpers.getBooleanField(target, field);
    }

    public static int getInt(Object target, String field) {
        return XposedHelpers.getIntField(target, field);
    }

    public static long getLong(Object target, String field) {
        return XposedHelpers.getLongField(target, field);
    }

    public static Object call(Object target, String method, Object... args) {
        return XposedHelpers.callMethod(target, method, args);
    }

    public static boolean callBool(Object target, String method, Object... args) {
        Object result = call(target, method, args);
        return result instanceof Boolean && (Boolean) result;
    }

    public static int callInt(Object target, String method, Object... args) {
        Object result = call(target, method, args);
        return result instanceof Number ? ((Number) result).intValue() : 0;
    }

    public static long callLong(Object target, String method, Object... args) {
        Object result = call(target, method, args);
        return result instanceof Number ? ((Number) result).longValue() : 0L;
    }

    public static String callString(Object target, String method, Object... args) {
        Object result = call(target, method, args);
        return result == null ? null : String.valueOf(result);
    }

    public static Object sbn(Object entry) {
        return get(entry, "mSbn");
    }

    public static Notification notification(Object entry) {
        Object sbn = sbn(entry);
        if (sbn == null) {
            return null;
        }
        Object notification = call(sbn, "getNotification");
        return notification instanceof Notification ? (Notification) notification : null;
    }

    public static String packageName(Object entry) {
        Object sbn = sbn(entry);
        if (sbn == null) {
            return null;
        }
        Object value = call(sbn, "getPackageName");
        return value == null ? null : String.valueOf(value);
    }

    public static String groupKey(Object entry) {
        try {
            Object sbn = sbn(entry);
            if (sbn == null) {
                return null;
            }
            Object value = call(sbn, "getGroupKey");
            return value == null ? null : String.valueOf(value);
        } catch (Throwable t) {
            return null;
        }
    }

    public static String key(Object entry) {
        try {
            Object value = get(entry, "key");
            if (value != null) {
                return String.valueOf(value);
            }
        } catch (Throwable ignored) {
        }
        try {
            Object sbn = sbn(entry);
            if (sbn != null) {
                Object value = call(sbn, "getKey");
                if (value != null) {
                    return String.valueOf(value);
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    public static long postTime(Object entry) {
        try {
            Object sbn = sbn(entry);
            if (sbn != null) {
                return callLong(sbn, "getPostTime");
            }
        } catch (Throwable ignored) {
        }
        return 0L;
    }

    public static boolean isFolded(Object entry) {
        try {
            Object sbn = sbn(entry);
            return sbn != null && getBool(sbn, "mIsFold");
        } catch (Throwable t) {
            return false;
        }
    }
}
