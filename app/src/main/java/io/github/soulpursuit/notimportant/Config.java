package io.github.soulpursuit.notimportant;

import android.content.ContentResolver;
import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;

/**
 * 模块全局配置。存储在 Settings.Secure，Settings 与 SystemUI 两个进程共享。
 *
 * 正式版默认直接生效；dry-run 仅作为排查开关保留（adb 或内部调试使用）。
 */
public final class Config {

    public static final String KEY_ENABLED = "hyperos_notimportant_enabled";
    public static final String KEY_AUTO = "hyperos_notimportant_auto";
    public static final String KEY_DRY_RUN = "hyperos_notimportant_dry_run";
    public static final String KEY_VERBOSE = "hyperos_notimportant_verbose";
    public static final String KEY_FIRST_COUNT = "hyperos_notimportant_first_count";
    public static final String KEY_LEARNING_DAYS = "hyperos_notimportant_learning_days";
    public static final String KEY_THRESHOLD = "hyperos_notimportant_threshold";
    public static final String KEY_RESPECT_NATIVE_FOLD =
            "hyperos_notimportant_respect_native_fold";
    /** 设置页「立即重新分类」触发器，值为时间戳。 */
    public static final String KEY_RECLASSIFY = "hyperos_notimportant_reclassify";
    /** 设置页「清除学习数据」触发器，值为时间戳。 */
    public static final String KEY_CLEAR_STATS = "hyperos_notimportant_clear_stats";

    public static final int DEFAULT_FIRST_COUNT = 3;
    public static final int DEFAULT_LEARNING_DAYS = 7;
    public static final int DEFAULT_THRESHOLD = 40;

    private static final long CACHE_MS = 1000L;

    private static volatile Context sContext;
    private static volatile long sLastLoad;
    private static volatile boolean sEnabled = true;
    private static volatile boolean sAuto = true;
    private static volatile boolean sDryRun = false;
    private static volatile boolean sVerbose = false;
    private static volatile int sFirstCount = DEFAULT_FIRST_COUNT;
    private static volatile int sLearningDays = DEFAULT_LEARNING_DAYS;
    private static volatile int sThreshold = DEFAULT_THRESHOLD;
    private static volatile boolean sRespectNativeFold = true;

    private Config() {
    }

    public static synchronized void init(Context context) {
        if (context != null) {
            Context app = context.getApplicationContext();
            sContext = app != null ? app : context;
        }
        reloadLocked();
    }

    public static synchronized void reload() {
        reloadLocked();
    }

    private static void reloadLocked() {
        Context context = sContext;
        if (context == null) {
            return;
        }
        ContentResolver cr = context.getContentResolver();
        sEnabled = readBool(cr, KEY_ENABLED, true);
        sAuto = readBool(cr, KEY_AUTO, true);
        sDryRun = readBool(cr, KEY_DRY_RUN, false);
        sVerbose = readBool(cr, KEY_VERBOSE, false);
        sFirstCount = readInt(cr, KEY_FIRST_COUNT, 3, 0, 50);
        sLearningDays = readInt(cr, KEY_LEARNING_DAYS, 7, 0, 90);
        sThreshold = readInt(cr, KEY_THRESHOLD, 40, 0, 200);
        sRespectNativeFold = readBool(cr, KEY_RESPECT_NATIVE_FOLD, true);
        sLastLoad = SystemClock.elapsedRealtime();
    }

    private static void ensureFresh() {
        if (SystemClock.elapsedRealtime() - sLastLoad > CACHE_MS) {
            reload();
        }
    }

    private static boolean readBool(ContentResolver cr, String key, boolean def) {
        try {
            String value = Settings.Secure.getString(cr, key);
            if (value == null) {
                return def;
            }
            return "1".equals(value) || "true".equalsIgnoreCase(value);
        } catch (Throwable t) {
            return def;
        }
    }

    private static int readInt(ContentResolver cr, String key, int def, int min, int max) {
        try {
            String value = Settings.Secure.getString(cr, key);
            if (value == null) {
                return def;
            }
            int parsed = Integer.parseInt(value.trim());
            return Math.max(min, Math.min(max, parsed));
        } catch (Throwable t) {
            return def;
        }
    }

    public static boolean enabled() {
        ensureFresh();
        return sEnabled;
    }

    public static boolean auto() {
        ensureFresh();
        return sAuto;
    }

    public static boolean dryRun() {
        ensureFresh();
        return sDryRun;
    }

    public static boolean verbose() {
        if (sContext == null) {
            return false;
        }
        ensureFresh();
        return sVerbose;
    }

    public static int firstCount() {
        ensureFresh();
        return sFirstCount;
    }

    public static int learningDays() {
        ensureFresh();
        return sLearningDays;
    }

    public static int threshold() {
        ensureFresh();
        return sThreshold;
    }

    public static boolean respectNativeFold() {
        ensureFresh();
        return sRespectNativeFold;
    }

    public static String describe() {
        ensureFresh();
        return "enabled=" + sEnabled
                + " auto=" + sAuto
                + " dryRun=" + sDryRun
                + " verbose=" + sVerbose
                + " first=" + sFirstCount
                + " learnDays=" + sLearningDays
                + " threshold=" + sThreshold
                + " respectNative=" + sRespectNativeFold;
    }
}
