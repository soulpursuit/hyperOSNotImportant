package io.github.soulpursuit.notimportant;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 兼容原生 MIUI 的逐应用数据（app_notification，MODE_MULTI_PROCESS）。
 * 只在模块没有显式规则时作为兜底。
 */
public final class NativeRules {

    public static final String PREFS = "app_notification";

    private NativeRules() {
    }

    /** @return -1 折叠 / 1 展开 / null 未设置 */
    public static Integer readCustomFold(Context context, String pkg) {
        if (context == null || pkg == null) {
            return null;
        }
        try {
            SharedPreferences prefs = context.getSharedPreferences(
                    PREFS, Context.MODE_MULTI_PROCESS);
            String key = pkg + "_customFold";
            if (!prefs.contains(key)) {
                return null;
            }
            int value = prefs.getInt(key, 0);
            return value == -1 || value == 1 ? value : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** @return -1 不重要 / 0 自动 / 1 重要 / null 未设置 */
    public static Integer readImportance(Context context, String pkg) {
        if (context == null || pkg == null) {
            return null;
        }
        try {
            SharedPreferences prefs = context.getSharedPreferences(
                    PREFS, Context.MODE_MULTI_PROCESS);
            String key = pkg + "_importance";
            if (!prefs.contains(key)) {
                return null;
            }
            int value = prefs.getInt(key, 0);
            return value == -1 || value == 0 || value == 1 ? value : null;
        } catch (Throwable t) {
            return null;
        }
    }
}
