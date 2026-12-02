package io.github.soulpursuit.notimportant;

import android.content.Context;
import android.provider.Settings;

/** 逐应用模块规则：1=重要，0=自动（覆盖原生旧规则），-1=不重要。 */
public final class Rules {

    public static final int UNSET = Integer.MIN_VALUE;
    public static final int AUTO = 0;
    public static final int IMPORTANT = 1;
    public static final int UNIMPORTANT = -1;

    public static final String RULE_PREFIX = "hyperos_notimportant_rule_";

    private Rules() {
    }

    public static int read(Context context, String pkg) {
        if (context == null || pkg == null || pkg.isEmpty()) {
            return UNSET;
        }
        try {
            String value = Settings.Secure.getString(
                    context.getContentResolver(), RULE_PREFIX + pkg);
            if (value == null) {
                return UNSET;
            }
            if ("1".equals(value)) {
                return IMPORTANT;
            }
            if ("-1".equals(value)) {
                return UNIMPORTANT;
            }
            // "0" 或无法识别的值都视为显式自动，避免回退到原生旧规则。
            return AUTO;
        } catch (Throwable t) {
            QLog.e("read rule " + pkg, t);
            return UNSET;
        }
    }

    public static String readString(Context context, String pkg) {
        int rule = read(context, pkg);
        return rule == UNSET ? "0" : String.valueOf(rule);
    }

    public static void write(Context context, String pkg, String value) {
        if (context == null || pkg == null || pkg.isEmpty()) {
            return;
        }
        try {
            Settings.Secure.putString(
                    context.getContentResolver(), RULE_PREFIX + pkg, value);
            QLog.i("rule " + pkg + " -> " + value);
        } catch (Throwable t) {
            QLog.e("write rule " + pkg, t);
        }
    }

    public static void remove(Context context, String pkg) {
        if (context == null || pkg == null || pkg.isEmpty()) {
            return;
        }
        try {
            Settings.Secure.putString(
                    context.getContentResolver(), RULE_PREFIX + pkg, null);
        } catch (Throwable t) {
            QLog.e("remove rule " + pkg, t);
        }
    }

    public static String label(String value) {
        if ("1".equals(value)) {
            return "重要（始终提醒）";
        }
        if ("-1".equals(value)) {
            return "不重要（收纳）";
        }
        return "自动（智能判断）";
    }
}
