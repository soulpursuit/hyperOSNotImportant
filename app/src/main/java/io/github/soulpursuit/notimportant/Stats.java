package io.github.soulpursuit.notimportant;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Process;

import java.util.HashMap;
import java.util.Map;

/**
 * 发送/点击统计，用于 CTR 与学习期。仅 SystemUI 进程写入。
 *
 * 30 天无活动视为“新应用”：清空统计并重新进入学习期。
 */
public final class Stats {

    private static final String PREFS = "hyperos_notimportant_stats";
    private static final String META_PREFS = "hyperos_notimportant_meta";
    private static final String META_CLEARED_AT = "stats_cleared_at";
    private static final long DAY_MS = 24L * 60L * 60L * 1000L;
    private static final long INACTIVITY_MS = 30L * DAY_MS;

    private static final Map<String, Snapshot> CACHE = new HashMap<>();

    private Stats() {
    }

    public static final class Snapshot {
        public int sent;
        public int clicks;
        public long firstSeen;
        public long lastSeen;
        public long lastClick;
        public String lastKey;
        public long lastPostTime;

        Snapshot copy() {
            Snapshot s = new Snapshot();
            s.sent = sent;
            s.clicks = clicks;
            s.firstSeen = firstSeen;
            s.lastSeen = lastSeen;
            s.lastClick = lastClick;
            s.lastKey = lastKey;
            s.lastPostTime = lastPostTime;
            return s;
        }
    }

    public static synchronized Snapshot get(Context context, String pkg) {
        Snapshot s = getInternal(context, pkg);
        maybeReset(context, pkg, s);
        return s.copy();
    }

    public static synchronized void recordSent(
            Context context, String pkg, String key, long postTime) {
        if (pkg == null) {
            return;
        }
        Snapshot s = getInternal(context, pkg);
        maybeReset(context, pkg, s);
        if (key != null && !key.isEmpty()
                && key.equals(s.lastKey) && postTime == s.lastPostTime) {
            return;
        }
        long now = System.currentTimeMillis();
        s.sent++;
        s.lastSeen = now;
        if (s.firstSeen <= 0) {
            s.firstSeen = now;
        }
        if (key != null) {
            s.lastKey = key;
            s.lastPostTime = postTime;
        }
        save(context, pkg, s);
    }

    public static synchronized void recordClick(Context context, String pkg) {
        if (pkg == null) {
            return;
        }
        Snapshot s = getInternal(context, pkg);
        long now = System.currentTimeMillis();
        s.clicks++;
        s.lastClick = now;
        s.lastSeen = now;
        save(context, pkg, s);
    }

    public static double ctr(Snapshot s) {
        if (s == null || s.sent <= 0) {
            return 0d;
        }
        return (double) s.clicks / (double) s.sent;
    }

    /** 清空所有应用的学习统计（由设置页触发器调用）。 */
    public static synchronized void clearAll(Context context) {
        CACHE.clear();
        if (context == null) {
            return;
        }
        try {
            prefs(context).edit().clear().apply();
            metaPrefs(context).edit()
                    .putLong(META_CLEARED_AT, System.currentTimeMillis())
                    .apply();
            QLog.i("stats cleared by user");
        } catch (Throwable t) {
            QLog.e("stats clear", t);
        }
    }

    private static Snapshot getInternal(Context context, String pkg) {
        String cacheKey = cacheKey(pkg);
        Snapshot cached = CACHE.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        Snapshot s = new Snapshot();
        if (context != null && pkg != null) {
            try {
                SharedPreferences prefs = prefs(context);
                String prefix = prefix(pkg);
                s.sent = prefs.getInt(prefix + "sent", 0);
                s.clicks = prefs.getInt(prefix + "clicks", 0);
                s.firstSeen = prefs.getLong(prefix + "firstSeen", 0L);
                s.lastSeen = prefs.getLong(prefix + "lastSeen", 0L);
                s.lastClick = prefs.getLong(prefix + "lastClick", 0L);
                s.lastKey = prefs.getString(prefix + "lastKey", null);
                s.lastPostTime = prefs.getLong(prefix + "lastPostTime", 0L);
            } catch (Throwable t) {
                QLog.e("stats load " + pkg, t);
            }
            if (s.firstSeen <= 0) {
                s.firstSeen = installTime(context, pkg);
            }
            long clearedAt = metaPrefs(context).getLong(META_CLEARED_AT, 0L);
            if (clearedAt > 0 && clearedAt > s.firstSeen) {
                s.firstSeen = clearedAt;
            }
        }
        CACHE.put(cacheKey, s);
        return s;
    }

    private static void maybeReset(Context context, String pkg, Snapshot s) {
        long now = System.currentTimeMillis();
        if (s.lastSeen > 0 && now - s.lastSeen > INACTIVITY_MS) {
            s.sent = 0;
            s.clicks = 0;
            s.firstSeen = now;
            s.lastClick = 0L;
            s.lastKey = null;
            s.lastPostTime = 0L;
            save(context, pkg, s);
            QLog.i("stats reset after inactivity: " + pkg);
        }
    }

    private static void save(Context context, String pkg, Snapshot s) {
        if (context == null || pkg == null) {
            return;
        }
        try {
            String prefix = prefix(pkg);
            prefs(context).edit()
                    .putInt(prefix + "sent", s.sent)
                    .putInt(prefix + "clicks", s.clicks)
                    .putLong(prefix + "firstSeen", s.firstSeen)
                    .putLong(prefix + "lastSeen", s.lastSeen)
                    .putLong(prefix + "lastClick", s.lastClick)
                    .putString(prefix + "lastKey", s.lastKey)
                    .putLong(prefix + "lastPostTime", s.lastPostTime)
                    .apply();
        } catch (Throwable t) {
            QLog.e("stats save " + pkg, t);
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static SharedPreferences metaPrefs(Context context) {
        return context.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE);
    }

    private static String prefix(String pkg) {
        return userId() + ":" + pkg + ":";
    }

    private static String cacheKey(String pkg) {
        return userId() + ":" + pkg;
    }

    private static int userId() {
        return Process.myUid() / 100000;
    }

    private static long installTime(Context context, String pkg) {
        try {
            PackageManager pm = context.getPackageManager();
            PackageInfo info = pm.getPackageInfo(pkg, 0);
            long time = info.firstInstallTime;
            if (time > 0 && time <= System.currentTimeMillis()) {
                return time;
            }
        } catch (Throwable ignored) {
        }
        return System.currentTimeMillis();
    }
}
