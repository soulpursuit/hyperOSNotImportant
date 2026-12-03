package io.github.soulpursuit.notimportant;

import android.content.Context;
import android.provider.Settings;

import org.json.JSONObject;

import java.util.Iterator;

/**
 * 逐「通知类别」（NotificationChannel）规则，优先级高于逐应用规则。
 * 存储为每个应用一个 JSON：{"channelId": 1|-1}，未出现即自动。
 */
public final class ChannelRules {

    public static final int UNSET = Integer.MIN_VALUE;
    public static final int IMPORTANT = 1;
    public static final int UNIMPORTANT = -1;

    public static final String PREFIX = "hyperos_notimportant_channels_";

    private ChannelRules() {
    }

    public static int read(Context context, String pkg, String channelId) {
        if (context == null || pkg == null || pkg.isEmpty()
                || channelId == null || channelId.isEmpty()) {
            return UNSET;
        }
        JSONObject json = readAll(context, pkg);
        if (json == null) {
            return UNSET;
        }
        int value = json.optInt(channelId, UNSET);
        return value == IMPORTANT || value == UNIMPORTANT ? value : UNSET;
    }

    public static String readString(Context context, String pkg, String channelId) {
        int rule = read(context, pkg, channelId);
        return rule == UNSET ? "0" : String.valueOf(rule);
    }

    /** value 为 "1"/"-1" 时写入；"0" 表示跟随应用规则，直接移除。 */
    public static void write(Context context, String pkg, String channelId, String value) {
        if (context == null || pkg == null || pkg.isEmpty()
                || channelId == null || channelId.isEmpty()) {
            return;
        }
        try {
            JSONObject json = readAll(context, pkg);
            if (json == null) {
                json = new JSONObject();
            }
            if ("1".equals(value) || "-1".equals(value)) {
                json.put(channelId, Integer.parseInt(value));
            } else {
                json.remove(channelId);
            }
            String stored = json.length() == 0 ? null : json.toString();
            Settings.Secure.putString(context.getContentResolver(), PREFIX + pkg, stored);
            QLog.i("channel rule " + pkg + " / " + channelId + " -> " + value);
        } catch (Throwable t) {
            QLog.e("write channel rule " + pkg, t);
        }
    }

    private static JSONObject readAll(Context context, String pkg) {
        try {
            String raw = Settings.Secure.getString(
                    context.getContentResolver(), PREFIX + pkg);
            if (raw == null || raw.isEmpty()) {
                return null;
            }
            return new JSONObject(raw);
        } catch (Throwable t) {
            QLog.e("read channel rules " + pkg, t);
            return null;
        }
    }

    public static String label(String value) {
        if ("1".equals(value)) {
            return "重要（始终提醒）";
        }
        if ("-1".equals(value)) {
            return "不重要（收纳）";
        }
        return "自动（跟随应用规则）";
    }

    /** 仅用于诊断输出。 */
    public static String describe(Context context, String pkg) {
        JSONObject json = context == null || pkg == null ? null : readAll(context, pkg);
        if (json == null) {
            return "{}";
        }
        StringBuilder sb = new StringBuilder("{");
        Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            sb.append(key).append('=').append(json.optInt(key, UNSET)).append(", ");
        }
        return sb.append('}').toString();
    }
}
