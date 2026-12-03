package io.github.soulpursuit.notimportant;

import android.app.Notification;
import android.content.Context;
import android.os.SystemClock;

/** 分类器：规则 > 原生兼容 > 硬重要 > 学习期 > 原生折叠意图 > 打分。 */
public final class Classifier {

    private static final long DAY_MS = 24L * 60L * 60L * 1000L;

    private Classifier() {
    }

    public static Decision decide(Context context, Object coordinator, Object entry) {
        Object sbn = Ref.sbn(entry);
        Notification n = Ref.notification(entry);
        String pkg = Ref.packageName(entry);
        if (sbn == null || n == null || pkg == null) {
            return Decision.important("invalid_entry");
        }

        // 优先级：通知类别规则 > 应用规则 > 原生/自动规则。
        String channelId = Channels.of(entry, n).id;
        int channelRule = ChannelRules.read(context, pkg, channelId);
        if (channelRule == ChannelRules.IMPORTANT) {
            return Decision.important("channel_rule");
        }
        if (channelRule == ChannelRules.UNIMPORTANT) {
            return Decision.unimportant("channel_rule");
        }

        int rule = Rules.read(context, pkg);
        if (rule == Rules.IMPORTANT) {
            return Decision.important("user_rule");
        }
        if (rule == Rules.UNIMPORTANT) {
            return Decision.unimportant("user_rule");
        }
        if (rule == Rules.UNSET) {
            Integer customFold = NativeRules.readCustomFold(context, pkg);
            if (customFold != null) {
                return customFold == -1
                        ? Decision.unimportant("native_custom_fold")
                        : Decision.important("native_custom_fold");
            }
            Integer importance = NativeRules.readImportance(context, pkg);
            if (importance != null && importance != 0) {
                return importance == -1
                        ? Decision.unimportant("native_importance")
                        : Decision.important("native_importance");
            }
        }

        // 无 contentView 的通知只做自动保守处理；显式规则和原生规则已在前面返回。
        if (n.contentView == null) {
            return Decision.important("no_content_view");
        }

        if (HardRules.isImportant(sbn, n)) {
            return Decision.important("hard_important");
        }

        // 关闭“智能自动分类”后，模块只执行显式规则与原生规则，其余一律视为重要。
        if (!Config.auto()) {
            return Decision.important("auto_off");
        }

        Stats.Snapshot st = Stats.get(context, pkg);
        if (st.sent < Config.firstCount()) {
            return Decision.important("first_" + Config.firstCount());
        }
        int learningDays = Config.learningDays();
        if (learningDays > 0 && st.firstSeen > 0
                && System.currentTimeMillis() - st.firstSeen < learningDays * DAY_MS) {
            return Decision.important("learning");
        }

        if (Config.respectNativeFold() && Ref.getBool(sbn, "mShouldCustomFold")) {
            return Decision.unimportant("native_runtime_fold");
        }

        int score = Score.compute(entry, sbn, n, st);
        return score >= Config.threshold()
                ? Decision.unimportant("score=" + score, score)
                : Decision.important("score=" + score, score);
    }

    /** 新通知进入 pipeline 时的入口，负责统计与真正落地。 */
    public static void onNewEntry(Context context, Object coordinator, Object entry) {
        if (context == null || coordinator == null || entry == null) {
            return;
        }
        if (!Eligibility.canManage(coordinator, entry)) {
            String skippedPkg = Ref.packageName(entry);
            if (skippedPkg != null && Rules.read(context, skippedPkg) == Rules.UNIMPORTANT) {
                QLog.i("skip(unimportant rule) pkg=" + skippedPkg + " key=" + Ref.key(entry));
            } else {
                QLog.d("skip " + skippedPkg + " key=" + Ref.key(entry));
            }
            return;
        }

        String pkg = Ref.packageName(entry);
        String key = Ref.key(entry);
        long postTime = Ref.postTime(entry);
        Notification n = Ref.notification(entry);
        if (n == null) {
            return;
        }
        Stats.Snapshot st = Stats.get(context, pkg);
        Decision decision = decide(context, coordinator, entry);

        String detail = "pkg=" + pkg
                + " key=" + key
                + " group=" + Ref.groupKey(entry)
                + " fold=" + decision.fold
                + " reason=" + decision.reason
                + " score=" + decision.score
                + " nativeFold=" + Ref.isFolded(entry)
                + " nativeWantFold=" + safeNativeWantFold(entry)
                + " " + Score.describe(n, st);

        if (Config.dryRun()) {
            QLog.i("DRY " + detail);
            Stats.recordSent(context, pkg, key, postTime);
            return;
        }

        try {
            boolean current = Ref.isFolded(entry);
            if (decision.fold != current) {
                Ref.call(coordinator, "markEntryInfoWhenConfigChanged",
                        entry, decision.fold);
            }
            Ref.call(coordinator, "cancelScheduledTask", entry);
        } catch (Throwable t) {
            QLog.e("apply decision " + pkg, t);
        }
        Stats.recordSent(context, pkg, key, postTime);
        ModuleState.record(entry, decision);
        QLog.i("APPLY " + detail);
    }

    static boolean safeNativeWantFold(Object entry) {
        try {
            Object sbn = Ref.sbn(entry);
            return sbn != null && Ref.getBool(sbn, "mShouldCustomFold");
        } catch (Throwable t) {
            return false;
        }
    }

    static long now() {
        return SystemClock.elapsedRealtime();
    }
}
