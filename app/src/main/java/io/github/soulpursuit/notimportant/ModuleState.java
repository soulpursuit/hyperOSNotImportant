package io.github.soulpursuit.notimportant;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 跨 hook 的运行时状态、Secure 观察者与批量重分类。 */
public final class ModuleState {

    private static final Map<String, Boolean> sModuleFolded = new HashMap<>();

    private static volatile boolean sShadeReclassifyPending;

    private static volatile Object sCoordinator;
    private static volatile Context sContext;
    private static volatile ContentObserver sObserver;
    private static volatile Handler sHandler;

    private ModuleState() {
    }

    public static Context context() {
        return sContext;
    }

    public static Object coordinator() {
        return sCoordinator;
    }

    public static void ensureContext(Context context) {
        if (context == null) {
            return;
        }
        if (sContext != context) {
            sContext = context;
            Config.init(context);
        }
    }

    public static void onCoordinatorAttached(Object coordinator) {
        sCoordinator = coordinator;
        try {
            Object context = Ref.get(coordinator, "context");
            if (context instanceof Context) {
                ensureContext((Context) context);
            }
        } catch (Throwable t) {
            QLog.e("coordinator context", t);
        }
        QLog.i("FoldCoordinator attached, notifs=" + all(coordinator).size()
                + " " + Config.describe());
        installObserver();
        // 进程重建/模块热加载后，等 pipeline 稳定再对已有条目重算一次。
        Handler handler = sHandler;
        if (handler != null) {
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    reclassifyAll("attach");
                }
            }, 1500L);
        }
    }

    private static synchronized void installObserver() {
        if (sObserver != null || sContext == null) {
            return;
        }
        sHandler = new Handler(Looper.getMainLooper());
        sObserver = new ContentObserver(sHandler) {
            @Override
            public void onChange(boolean selfChange, Uri uri) {
                handleSecureChange(uri);
            }
        };
        try {
            ContentResolver cr = sContext.getContentResolver();
            cr.registerContentObserver(Settings.Secure.CONTENT_URI, true, sObserver);
            QLog.i("secure observer installed");
        } catch (Throwable t) {
            QLog.e("secure observer", t);
        }
    }

    private static void handleSecureChange(Uri uri) {
        String key = uri == null ? null : uri.getLastPathSegment();
        if (key == null) {
            return;
        }
        try {
            if (key.startsWith(Rules.RULE_PREFIX)) {
                String pkg = key.substring(Rules.RULE_PREFIX.length());
                Config.reload();
                if (Config.enabled() && !Config.dryRun()) {
                    reclassifyPackage(pkg, "secure_rule");
                }
            } else if (key.startsWith(ChannelRules.PREFIX)) {
                String pkg = key.substring(ChannelRules.PREFIX.length());
                if (Config.enabled() && !Config.dryRun()) {
                    reclassifyPackage(pkg, "secure_channel_rule");
                }
            } else if (Config.KEY_ENABLED.equals(key)) {
                Config.reload();
                if (!Config.enabled()) {
                    unfoldAll();
                } else {
                    reclassifyAll("enabled");
                }
            } else if (Config.KEY_RECLASSIFY.equals(key)) {
                Config.reload();
                QLog.i("manual reclassify requested");
                reclassifyAll("manual");
            } else if (Config.KEY_CLEAR_STATS.equals(key)) {
                Stats.clearAll(sContext);
                reclassifyAll("stats_cleared");
            } else if (Config.KEY_AUTO.equals(key)
                    || Config.KEY_DRY_RUN.equals(key)
                    || Config.KEY_VERBOSE.equals(key)
                    || Config.KEY_FIRST_COUNT.equals(key)
                    || Config.KEY_LEARNING_DAYS.equals(key)
                    || Config.KEY_THRESHOLD.equals(key)
                    || Config.KEY_RESPECT_NATIVE_FOLD.equals(key)) {
                Config.reload();
                reclassifyAll("config");
            }
        } catch (Throwable t) {
            QLog.e("secure change " + key, t);
        }
    }

    public static void record(Object entry, Decision decision) {
        String key = Ref.key(entry);
        if (key == null || key.isEmpty()) {
            return;
        }
        if (decision.fold) {
            sModuleFolded.put(key, Boolean.TRUE);
        } else {
            sModuleFolded.remove(key);
        }
    }

    public static boolean isModuleFolded(String key) {
        return key != null && Boolean.TRUE.equals(sModuleFolded.get(key));
    }

    public static void reclassifyAll(String reason) {
        Object coordinator = sCoordinator;
        Context context = sContext;
        if (coordinator == null || context == null) {
            return;
        }
        if (!Config.enabled() || Config.dryRun()) {
            QLog.d("reclassify skipped (" + reason + ") " + Config.describe());
            return;
        }
        int changed = 0;
        List<Object> entries = all(coordinator);
        if (entries.isEmpty() && "attach".equals(reason)) {
            // OS4 上 attach 往往早于通知列表灌入，等通知栏第一次创建行时再补一次。
            sShadeReclassifyPending = true;
        }
        for (Object entry : entries) {
            try {
                if (!Eligibility.canManage(coordinator, entry)) {
                    continue;
                }
                Decision decision = Classifier.decide(context, coordinator, entry);
                apply(coordinator, entry, decision);
                changed++;
            } catch (Throwable t) {
                QLog.e("reclassify entry", t);
            }
        }
        invalidate(coordinator, reason);
        QLog.i("reclassified " + changed + "/" + entries.size() + " (" + reason + ")");
    }

    /** attach 时列表为空时登记的补偿：第一次打开通知栏后补一次全量分类。 */
    public static void reclassifyOnShadeIfPending() {
        if (!sShadeReclassifyPending) {
            return;
        }
        Object coordinator = sCoordinator;
        Context context = sContext;
        if (coordinator == null || context == null) {
            return;
        }
        sShadeReclassifyPending = false;
        Handler handler = sHandler;
        if (handler == null) {
            reclassifyAll("shade");
            return;
        }
        handler.post(new Runnable() {
            @Override
            public void run() {
                reclassifyAll("shade");
            }
        });
    }

    /**
     * 通知栏列表已经重建（FoldCoordinator.shouldShow 被调用）时再补一次分类。
     * 这样即使 attach 时列表为空、用户又没有长按通知，打开通知栏也能恢复折叠状态。
     */
    public static void onShadeBuilt(Object coordinator) {
        if (!sShadeReclassifyPending || coordinator == null) {
            return;
        }
        if (!Config.enabled() || Config.dryRun()) {
            return;
        }
        if (all(coordinator).isEmpty()) {
            return;
        }
        reclassifyOnShadeIfPending();
    }

    public static void reclassifyPackage(String pkg, String reason) {
        Object coordinator = sCoordinator;
        Context context = sContext;
        if (coordinator == null || context == null || pkg == null) {
            return;
        }
        if (!Config.enabled() || Config.dryRun()) {
            return;
        }
        int changed = 0;
        List<Object> entries = all(coordinator);
        for (Object entry : entries) {
            try {
                if (!pkg.equals(Ref.packageName(entry))) {
                    continue;
                }
                if (!Eligibility.canManage(coordinator, entry)) {
                    continue;
                }
                Decision decision = Classifier.decide(context, coordinator, entry);
                apply(coordinator, entry, decision);
                changed++;
            } catch (Throwable t) {
                QLog.e("reclassify pkg " + pkg, t);
            }
        }
        invalidate(coordinator, reason);
        QLog.i("reclassified pkg=" + pkg + " n=" + changed + " (" + reason + ")");
    }

    private static void apply(Object coordinator, Object entry, Decision decision) {
        boolean current = Ref.isFolded(entry);
        if (decision.fold != current) {
            Ref.call(coordinator, "markEntryInfoWhenConfigChanged", entry, decision.fold);
        }
        Ref.call(coordinator, "cancelScheduledTask", entry);
        record(entry, decision);
        QLog.d("  " + Ref.packageName(entry) + " " + decision);
    }

    private static void unfoldAll() {
        Object coordinator = sCoordinator;
        if (coordinator == null) {
            return;
        }
        int unfolded = 0;
        for (Object entry : all(coordinator)) {
            try {
                String key = Ref.key(entry);
                if (!isModuleFolded(key)) {
                    continue;
                }
                if (Ref.isFolded(entry)) {
                    Ref.call(coordinator, "markEntryInfoWhenConfigChanged", entry, false);
                    unfolded++;
                }
                Ref.call(coordinator, "cancelScheduledTask", entry);
            } catch (Throwable t) {
                QLog.e("unfold entry", t);
            }
        }
        sModuleFolded.clear();
        invalidate(coordinator, "disabled");
        QLog.i("module disabled, unfolded " + unfolded);
    }

    static List<Object> all(Object coordinator) {
        List<Object> result = new ArrayList<>();
        try {
            Object pipeline = Ref.get(coordinator, "mPipeline");
            if (pipeline == null) {
                return result;
            }
            Object value = Ref.call(pipeline, "getAllNotifs");
            if (value instanceof Collection) {
                for (Object item : (Collection<?>) value) {
                    result.add(item);
                }
            }
        } catch (Throwable t) {
            QLog.e("getAllNotifs", t);
        }
        return result;
    }

    private static void invalidate(Object coordinator, String reason) {
        try {
            Ref.call(coordinator, "invalidateListWithFold", "notimportant_" + reason);
        } catch (Throwable t) {
            QLog.e("invalidateListWithFold", t);
        }
        boolean show = false;
        try {
            show = Ref.callBool(coordinator, "shouldShow");
        } catch (Throwable ignored) {
        }
        try {
            Object tracker = Ref.get(coordinator, "userTracker");
            Object userHandle = Ref.call(tracker, "getUserHandle");
            Object controller = Ref.get(coordinator, "foldEntranceController");
            Ref.call(controller, "checkFoldEntrance", show, userHandle);
        } catch (Throwable t) {
            QLog.d("checkFoldEntrance: " + t);
        }
        try {
            Object manager = Ref.get(coordinator, "foldManager");
            if (Ref.getBool(manager, "isShowingFold") && !show) {
                Ref.call(manager, "back2Shade", true);
            }
        } catch (Throwable ignored) {
        }
    }
}
