package io.github.soulpursuit.notimportant;

import android.app.Notification;
import android.content.Context;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/** SystemUI 进程内的全部 hook。 */
public final class SystemUiHooks {

    private static final String CLS_FOLD_COORDINATOR =
            "com.android.systemui.statusbar.notification.collection.coordinator.FoldCoordinator";
    private static final String CLS_COLLECTION_LISTENER =
            "com.android.systemui.statusbar.notification.collection.coordinator.FoldCoordinator$collectionListener$1";
    private static final String CLS_FOLD_FILTER =
            "com.android.systemui.statusbar.notification.collection.coordinator.FoldCoordinator$foldFilter$1";
    private static final String CLS_MIUI_FILTER =
            "com.android.systemui.statusbar.notification.collection.coordinator.MiuiNotifCoordinator$miuiNotifFilter$1";
    private static final String CLS_MIUI_PROMOTER =
            "com.android.systemui.statusbar.notification.collection.coordinator.MiuiNotifCoordinator$notifPromoter$1";
    private static final String CLS_GROUP_RENDER =
            "com.android.systemui.statusbar.notification.collection.coordinator.GroupWhenCoordinator$attach$2";
    private static final String CLS_ROW_CONTROLLER =
            "com.android.systemui.statusbar.notification.row.ExpandableNotificationRowController";
    private static final String CLS_GROUP_ENTRY =
            "com.android.systemui.statusbar.notification.collection.GroupEntry";
    private static final String CLS_ENTRY =
            "com.android.systemui.statusbar.notification.collection.NotificationEntry";
    private static final String CLS_PIPELINE =
            "com.android.systemui.statusbar.notification.collection.NotifPipeline";
    private static final String CLS_ALERT =
            "com.android.systemui.statusbar.notification.policy.MiuiAlertManager";
    private static final String CLS_INTERRUPT =
            "com.android.systemui.statusbar.notification.interruption.VisualInterruptionDecisionProviderImpl";
    private static final String CLS_DECISION =
            "com.android.systemui.statusbar.notification.interruption.VisualInterruptionDecisionProviderImpl$DecisionImpl";
    private static final String CLS_KEYGUARD =
            "com.android.systemui.statusbar.notification.interruption.KeyguardNotificationVisibilityProviderImpl";
    private static final String CLS_STAT =
            "com.android.systemui.statusbar.notification.analytics.NotificationStatImpl";
    private static final String CLS_MENU =
            "com.android.systemui.statusbar.notification.row.MiuiNotificationMenuRow";
    private static final String CLS_ROW =
            "com.android.systemui.statusbar.notification.row.ExpandableNotificationRow";
    private static final String CLS_EXPANDED =
            "com.android.systemui.statusbar.notification.ExpandedNotification";

    private final ClassLoader cl;

    public SystemUiHooks(ClassLoader cl) {
        this.cl = cl;
    }

    public void install() {
        Eligibility.init(cl);
        QLog.i("installing SystemUI hooks");
        hookScheduleHistory();
        hookCollectionListener();
        hookFoldFilter();
        hookFoldPromoter();
        hookFoldProbes();
        hookShadeRecovery();
        hookTransfer();
        hookAttach();
        hookAlert();
        hookHeadsUp();
        hookKeyguard();
        hookStatClick();
        hookMenuRow();
        hookMenuViews();
    }

    private void hookScheduleHistory() {
        try {
            Class<?> entry = XposedHelpers.findClass(CLS_ENTRY, cl);
            XposedHelpers.findAndHookMethod(CLS_FOLD_COORDINATOR, cl,
                    "scheduleHistoryNotification", entry,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object coordinator = param.thisObject;
                                Object entryObject = param.args[0];
                                Context context = contextFrom(coordinator);
                                if (context == null || entryObject == null) {
                                    return;
                                }
                                if (!Config.enabled()) {
                                    return;
                                }
                                Classifier.onNewEntry(context, coordinator, entryObject);
                            } catch (Throwable t) {
                                QLog.e("scheduleHistoryNotification", t);
                            }
                        }
                    });
            QLog.i("hook scheduleHistoryNotification ok");
        } catch (Throwable t) {
            QLog.e("hook scheduleHistoryNotification", t);
        }
    }

    /**
     * OS4 上 scheduleHistoryNotification 会被 ART 内联，按方法 hook 实际不触发。
     * 直接挂 FoldCoordinator 的 collection listener：新通知、通知更新，以及
     * SystemUI 重启后系统重新灌入的存量通知都会重新走一次分类。
     */
    private void hookCollectionListener() {
        try {
            Class<?> entry = XposedHelpers.findClass(CLS_ENTRY, cl);
            XC_MethodHook hook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!Config.enabled()) {
                            return;
                        }
                        Object entryObject = param.args[0];
                        Object coordinator = ModuleState.coordinator();
                        Context context = ModuleState.context();
                        if (entryObject == null || coordinator == null || context == null) {
                            return;
                        }
                        Classifier.onNewEntry(context, coordinator, entryObject);
                    } catch (Throwable t) {
                        QLog.e("collection entry", t);
                    }
                }
            };
            XposedHelpers.findAndHookMethod(CLS_COLLECTION_LISTENER, cl,
                    "onEntryAdded", entry, hook);
            XposedHelpers.findAndHookMethod(CLS_COLLECTION_LISTENER, cl,
                    "onEntryUpdated", entry, hook);
            QLog.i("hook collection listener ok");
        } catch (Throwable t) {
            QLog.e("hook collection listener", t);
        }
    }

    /**
     * 方案A：折叠视图打开时，原生 foldFilter 会过滤掉所有 group summary，
     * 导致「更多通知」里全是散列通知。这里只对「同组内确实有折叠子通知」的
     * summary 放行，让 ShadeListBuilder 原生 GroupEntry 继续把它当作组头，
     * 点击展开、按时间排序、组间按最新通知重排全部沿用系统行为。
     */
    private void hookFoldFilter() {
        try {
            Class<?> entry = XposedHelpers.findClass(CLS_ENTRY, cl);
            XposedHelpers.findAndHookMethod(CLS_FOLD_FILTER, cl,
                    "shouldFilterOut", entry, long.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!Config.enabled() || Config.dryRun()) {
                                    return;
                                }
                                if (!Boolean.TRUE.equals(param.getResult())) {
                                    return;
                                }
                                Object entryObject = param.args[0];
                                if (entryObject == null) {
                                    return;
                                }
                                Object coordinator = null;
                                try {
                                    coordinator = Ref.get(param.thisObject, "this$0");
                                } catch (Throwable ignored) {
                                }
                                if (coordinator == null) {
                                    coordinator = ModuleState.coordinator();
                                }
                                if (coordinator == null) {
                                    return;
                                }
                                Object manager = Ref.get(coordinator, "foldManager");
                                if (manager == null
                                        || !Ref.getBool(manager, "isShowingFold")) {
                                    return;
                                }
                                Notification n = Ref.notification(entryObject);
                                if (n == null || !Eligibility.isGroupSummary(n)) {
                                    return;
                                }
                                String groupKey = Ref.groupKey(entryObject);
                                String pkg = Ref.packageName(entryObject);
                                FoldPeek peek = peekFolded(coordinator, entryObject,
                                        groupKey, pkg);
                                boolean keep = groupKey != null && !groupKey.isEmpty()
                                        && peek.sameGroup > 0;
                                QLog.i("foldFilter summary pkg=" + pkg
                                        + " key=" + Ref.key(entryObject)
                                        + " group=" + groupKey
                                        + " rawGroup=" + rawField(entryObject, "mGroupKey")
                                        + " override=" + rawField(entryObject, "mOverrideGroupKey")
                                        + " sameGroup=" + peek.sameGroup
                                        + " samePkg=" + peek.samePkg
                                        + " sample=" + peek.sample
                                        + " keep=" + keep);
                                if (!keep) {
                                    return;
                                }
                                param.setResult(Boolean.FALSE);
                                QLog.i("fold group keep group=" + groupKey
                                        + " key=" + Ref.key(entryObject));
                            } catch (Throwable t) {
                                QLog.e("foldFilter", t);
                            }
                        }
                    });
            QLog.i("hook fold filter ok");
        } catch (Throwable t) {
            QLog.e("hook fold filter", t);
        }
    }

    /**
     * 折叠视图打开时，MIUI 的 notifPromoter 会把 mIsFold 的子通知提升到顶层
     * （shouldPromoteToTopLevel 返回 true），ShadeListBuilder 随后把它们从
     * GroupEntry 里移除；组头 summary 因没有子通知被 prune 成普通通知，
     * 「更多通知」里就变成了散列。这里只在折叠视图打开时压制这次提升，
     * 让原生分组保留；退出后恢复系统行为，不重要通知在外面仍然平铺。
     */
    private void hookFoldPromoter() {
        try {
            Class<?> entry = XposedHelpers.findClass(CLS_ENTRY, cl);
            XposedHelpers.findAndHookMethod(CLS_MIUI_PROMOTER, cl,
                    "shouldPromoteToTopLevel", entry,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!Boolean.TRUE.equals(param.getResult())
                                        || !Config.enabled() || Config.dryRun()
                                        || !isFoldShowing()) {
                                    return;
                                }
                                Object entryObject = param.args[0];
                                if (entryObject == null || !Ref.isFolded(entryObject)) {
                                    return;
                                }
                                String groupKey = Ref.groupKey(entryObject);
                                if (groupKey == null || groupKey.isEmpty()) {
                                    return;
                                }
                                param.setResult(Boolean.FALSE);
                                QLog.i("fold promote hold key=" + Ref.key(entryObject)
                                        + " group=" + groupKey);
                            } catch (Throwable t) {
                                QLog.e("fold promoter", t);
                            }
                        }
                    });
            QLog.i("hook fold promoter ok");
        } catch (Throwable t) {
            QLog.e("hook fold promoter", t);
        }
    }

    private static FoldPeek peekFolded(Object coordinator, Object summary,
            String groupKey, String pkg) {
        FoldPeek peek = new FoldPeek();
        for (Object candidate : ModuleState.all(coordinator)) {
            try {
                if (candidate == summary || !Ref.isFolded(candidate)) {
                    continue;
                }
                Notification n = Ref.notification(candidate);
                if (n == null || Eligibility.isGroupSummary(n)) {
                    continue;
                }
                String candidateGroup = Ref.groupKey(candidate);
                String candidatePkg = Ref.packageName(candidate);
                boolean sameGroup = groupKey != null && groupKey.equals(candidateGroup);
                boolean samePkg = pkg != null && pkg.equals(candidatePkg);
                if (sameGroup) {
                    peek.sameGroup++;
                }
                if (samePkg) {
                    peek.samePkg++;
                }
                if (peek.sample == null && (sameGroup || samePkg)) {
                    peek.sample = candidatePkg + "@" + candidateGroup
                            + "/" + rawField(candidate, "mGroupKey")
                            + "/" + rawField(candidate, "mOverrideGroupKey");
                }
            } catch (Throwable ignored) {
            }
        }
        return peek;
    }

    private static String rawField(Object entry, String field) {
        try {
            Object sbn = Ref.sbn(entry);
            if (sbn == null) {
                return "?";
            }
            Object value = Ref.get(sbn, field);
            return value == null ? "null" : String.valueOf(value);
        } catch (Throwable t) {
            return "?";
        }
    }

    private static final class FoldPeek {
        int sameGroup;
        int samePkg;
        String sample;
    }

    /**
     * 诊断用：确认「放行的 summary 是否真的留在最终列表里」。
     * - MIUI 的 SummaryFilter 在 finalize 阶段执行，如果它把 summary 再过滤掉，
     *   组头就不会出现；
     * - GroupEntry.setSummary 能确认 summary 是否真的和子通知组成了组。
     * 只在折叠视图打开时输出，平时没有开销。
     */
    private void hookFoldProbes() {
        try {
            Class<?> entry = XposedHelpers.findClass(CLS_ENTRY, cl);
            XposedHelpers.findAndHookMethod(CLS_MIUI_FILTER, cl,
                    "shouldFilterOut", entry, long.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!Boolean.TRUE.equals(param.getResult())
                                        || !isFoldShowing()) {
                                    return;
                                }
                                Object entryObject = param.args[0];
                                Notification n = Ref.notification(entryObject);
                                if (n == null || !Eligibility.isGroupSummary(n)) {
                                    return;
                                }
                                QLog.i("miui summary filtered pkg=" + Ref.packageName(entryObject)
                                        + " key=" + Ref.key(entryObject)
                                        + " group=" + Ref.groupKey(entryObject)
                                        + " flags=0x" + Integer.toHexString(n.flags));
                            } catch (Throwable t) {
                                QLog.e("miui filter probe", t);
                            }
                        }
                    });
            QLog.i("hook miui filter probe ok");
        } catch (Throwable t) {
            QLog.e("hook miui filter probe", t);
        }

        try {
            Class<?> entry = XposedHelpers.findClass(CLS_ENTRY, cl);
            XposedHelpers.findAndHookMethod(CLS_GROUP_ENTRY, cl,
                    "setSummary", entry,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object summary = param.args[0];
                                if (summary == null || !isFoldShowing()) {
                                    return;
                                }
                                QLog.i("fold group attach group=" + Ref.key(param.thisObject)
                                        + " summary=" + Ref.key(summary)
                                        + " pkg=" + Ref.packageName(summary));
                            } catch (Throwable t) {
                                QLog.e("group probe", t);
                            }
                        }
                    });
            QLog.i("hook group probe ok");
        } catch (Throwable t) {
            QLog.e("hook group probe", t);
        }

        try {
            Class<?> group = XposedHelpers.findClass(CLS_GROUP_ENTRY, cl);
            Class<?> controller = XposedHelpers.findClass(CLS_ROW_CONTROLLER, cl);
            XposedHelpers.findAndHookMethod(CLS_GROUP_RENDER, cl,
                    "onAfterRenderGroup", group, controller,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!isFoldShowing()) {
                                    return;
                                }
                                Object groupEntry = param.args[0];
                                Object summary = Ref.get(groupEntry, "mSummary");
                                if (summary == null) {
                                    return;
                                }
                                Object children = Ref.call(groupEntry, "getRawChildren");
                                int count = children instanceof java.util.List
                                        ? ((java.util.List<?>) children).size() : -1;
                                if (count <= 0) {
                                    return;
                                }
                                Object view = Ref.get(param.args[1], "mView");
                                boolean asGroup = Ref.getBool(view, "mIsSummaryWithChildren");
                                QLog.i("fold group render group=" + Ref.groupKey(summary)
                                        + " pkg=" + Ref.packageName(summary)
                                        + " children=" + count
                                        + " renderedAsGroup=" + asGroup);
                            } catch (Throwable t) {
                                QLog.e("group render probe", t);
                            }
                        }
                    });
            QLog.i("hook group render probe ok");
        } catch (Throwable t) {
            QLog.e("hook group render probe", t);
        }
    }

    private static boolean isFoldShowing() {
        Object coordinator = ModuleState.coordinator();
        if (coordinator == null) {
            return false;
        }
        try {
            Object manager = Ref.get(coordinator, "foldManager");
            return manager != null && Ref.getBool(manager, "isShowingFold");
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 折叠列表每次重建都会调用 FoldCoordinator.shouldShow。SystemUI 重启后
     * attach 时列表可能还是空的，这里在列表真正有内容后再补一次全量分类，
     * 避免必须长按通知或产生新通知才恢复。
     */
    private void hookShadeRecovery() {
        try {
            XposedHelpers.findAndHookMethod(CLS_FOLD_COORDINATOR, cl,
                    "shouldShow",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                ModuleState.onShadeBuilt(param.thisObject);
                            } catch (Throwable t) {
                                QLog.e("shouldShow recovery", t);
                            }
                        }
                    });
            QLog.i("hook shouldShow recovery ok");
        } catch (Throwable t) {
            QLog.e("hook shouldShow recovery", t);
        }
    }

    private void hookTransfer() {
        try {
            XposedHelpers.findAndHookMethod(CLS_FOLD_COORDINATOR, cl,
                    "transferNotifications",
                    int.class, String.class, String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!Config.enabled()) {
                                    return;
                                }
                                String tag = (String) param.args[1];
                                String reason = (String) param.args[2];
                                QLog.i("transfer mode=" + param.args[0]
                                        + " tag=" + tag + " reason=" + reason);
                                if (Config.dryRun() || reason == null) {
                                    return;
                                }
                                Context context = contextFrom(param.thisObject);
                                if (context == null) {
                                    return;
                                }
                                if ("enable_fold".equals(reason)
                                        || "disable_fold".equals(reason)) {
                                    // 原生全局开关只会把所有条目展开，模块不采用。
                                    param.setResult(null);
                                    return;
                                }
                                if ("recoverPkg".equals(reason)
                                        || "foldPkg".equals(reason)
                                        || "fold_sys_commend".equals(reason)) {
                                    if (tag == null || tag.isEmpty()) {
                                        return;
                                    }
                                    String value = "recoverPkg".equals(reason) ? "1"
                                            : "foldPkg".equals(reason) ? "-1" : "0";
                                    Rules.write(context, tag, value);
                                    param.setResult(null);
                                    QLog.i("native transfer -> module rule " + tag
                                            + "=" + value + " (" + reason + ")");
                                }
                            } catch (Throwable t) {
                                QLog.e("transferNotifications", t);
                            }
                        }
                    });
            QLog.i("hook transferNotifications ok");
        } catch (Throwable t) {
            QLog.e("hook transferNotifications", t);
        }
    }

    private void hookAttach() {
        try {
            Class<?> pipeline = XposedHelpers.findClass(CLS_PIPELINE, cl);
            XposedHelpers.findAndHookMethod(CLS_FOLD_COORDINATOR, cl,
                    "attach", pipeline,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                ModuleState.onCoordinatorAttached(param.thisObject);
                            } catch (Throwable t) {
                                QLog.e("attach", t);
                            }
                        }
                    });
            QLog.i("hook attach ok");
        } catch (Throwable t) {
            QLog.e("hook attach", t);
        }
    }

    private void hookAlert() {
        try {
            Class<?> entry = XposedHelpers.findClass(CLS_ENTRY, cl);
            XposedHelpers.findAndHookMethod(CLS_ALERT, cl,
                    "buzzBeepBlink", entry,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!Config.enabled() || Config.dryRun()) {
                                    return;
                                }
                                Object entryObject = param.args[0];
                                if (AlertPolicy.isEffectivelyUnimportant(entryObject)) {
                                    param.setResult(null);
                                    QLog.i("suppress alert key=" + Ref.key(entryObject));
                                }
                            } catch (Throwable t) {
                                QLog.e("buzzBeepBlink", t);
                            }
                        }
                    });
            QLog.i("hook buzzBeepBlink ok");
        } catch (Throwable t) {
            QLog.e("hook buzzBeepBlink", t);
        }
    }

    private void hookHeadsUp() {
        final Class<?> decision;
        try {
            decision = XposedHelpers.findClass(CLS_DECISION, cl);
        } catch (Throwable t) {
            QLog.e("find DecisionImpl", t);
            return;
        }
        hookHeadsUpMethod("makeUnloggedHeadsUpDecision", decision);
        hookHeadsUpMethod("makeAndLogHeadsUpDecision", decision);
    }

    private void hookHeadsUpMethod(String method, final Class<?> decisionClass) {
        try {
            Class<?> entry = XposedHelpers.findClass(CLS_ENTRY, cl);
            XposedHelpers.findAndHookMethod(CLS_INTERRUPT, cl, method, entry,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!Config.enabled() || Config.dryRun()) {
                                    return;
                                }
                                Object entryObject = param.args[0];
                                if (!AlertPolicy.isEffectivelyUnimportant(entryObject)) {
                                    return;
                                }
                                Object result = param.getResult();
                                if (result == null) {
                                    return;
                                }
                                boolean shouldInterrupt = Ref.getBool(
                                        result, "shouldInterrupt");
                                if (!shouldInterrupt) {
                                    return;
                                }
                                Object replacement = XposedHelpers.newInstance(
                                        decisionClass, param.thisObject,
                                        "module: unimportant", false);
                                param.setResult(replacement);
                                QLog.i("suppress HUN key=" + Ref.key(entryObject));
                            } catch (Throwable t) {
                                QLog.e("HUN " + method, t);
                            }
                        }
                    });
            QLog.i("hook " + method + " ok");
        } catch (Throwable t) {
            QLog.e("hook " + method, t);
        }
    }

    private void hookKeyguard() {
        try {
            Class<?> entry = XposedHelpers.findClass(CLS_ENTRY, cl);
            XposedHelpers.findAndHookMethod(CLS_KEYGUARD, cl,
                    "shouldHideNotification", entry, boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!Config.enabled() || Config.dryRun()) {
                                    return;
                                }
                                boolean locked = (Boolean) param.args[1];
                                if (locked && AlertPolicy.isEffectivelyUnimportant(
                                        param.args[0])) {
                                    param.setResult(true);
                                    QLog.i("hide keyguard key=" + Ref.key(param.args[0]));
                                }
                            } catch (Throwable t) {
                                QLog.e("keyguard hide (2)", t);
                            }
                        }
                    });
            XposedHelpers.findAndHookMethod(CLS_KEYGUARD, cl,
                    "shouldHideNotification", entry,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!Config.enabled() || Config.dryRun()) {
                                    return;
                                }
                                boolean locked = Ref.callBool(
                                        param.thisObject, "isLockedOrLocking");
                                if (locked && AlertPolicy.isEffectivelyUnimportant(
                                        param.args[0])) {
                                    param.setResult(true);
                                    QLog.i("hide keyguard key=" + Ref.key(param.args[0]));
                                }
                            } catch (Throwable t) {
                                QLog.e("keyguard hide (1)", t);
                            }
                        }
                    });
            QLog.i("hook keyguard ok");
        } catch (Throwable t) {
            QLog.e("hook keyguard", t);
        }
    }

    private void hookStatClick() {
        try {
            Class<?> row = XposedHelpers.findClass(CLS_ROW, cl);
            XposedHelpers.findAndHookMethod(CLS_STAT, cl,
                    "onClick", row, String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!Config.enabled()) {
                                    return;
                                }
                                Context context = ModuleState.context();
                                if (context == null) {
                                    return;
                                }
                                Object entry = null;
                                try {
                                    entry = Ref.call(param.args[0], "getEntry");
                                } catch (Throwable ignored) {
                                }
                                if (entry == null) {
                                    try {
                                        entry = Ref.get(param.args[0], "mEntry");
                                    } catch (Throwable ignored) {
                                    }
                                }
                                if (entry == null) {
                                    return;
                                }
                                Notification n = Ref.notification(entry);
                                if (n != null && Eligibility.isGroupSummary(n)) {
                                    return;
                                }
                                String pkg = Ref.packageName(entry);
                                if (pkg == null || "android".equals(pkg)
                                        || "com.android.systemui".equals(pkg)) {
                                    return;
                                }
                                Stats.recordClick(context, pkg);
                                QLog.d("click " + pkg + " key=" + Ref.key(entry));
                            } catch (Throwable t) {
                                QLog.e("stat onClick", t);
                            }
                        }
                    });
            QLog.i("hook stat onClick ok");
        } catch (Throwable t) {
            QLog.e("hook stat onClick", t);
        }
    }

    private void hookMenuRow() {
        try {
            Class<?> expanded = XposedHelpers.findClass(CLS_EXPANDED, cl);
            XposedHelpers.findAndHookMethod(CLS_MENU, cl,
                    "saveCustomFold", expanded, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!Config.enabled() || Config.dryRun()) {
                                    return;
                                }
                                Context context = ModuleState.context();
                                if (context == null) {
                                    return;
                                }
                                Object sbn = param.args[0];
                                int value = (Integer) param.args[1];
                                String pkg = Ref.callString(sbn, "getTargetPackageName");
                                if (pkg == null || pkg.isEmpty()) {
                                    return;
                                }
                                Rules.write(context, pkg, value == -1 ? "-1" : "1");
                                param.setResult(null);
                                QLog.i("custom fold menu " + pkg + " -> "
                                        + (value == -1 ? "-1" : "1"));
                            } catch (Throwable t) {
                                QLog.e("saveCustomFold", t);
                            }
                        }
                    });
            QLog.i("hook saveCustomFold ok");
        } catch (Throwable t) {
            QLog.e("hook saveCustomFold", t);
        }
    }

    /** 长按菜单创建后，追加「设为不重要 / 设为重要」按钮。 */
    private void hookMenuViews() {
        try {
            XposedHelpers.findAndHookMethod(CLS_MENU, cl,
                    "createMenuViews", boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                MenuInjector.restore(param.thisObject);
                            } catch (Throwable t) {
                                QLog.d("restore menu views: " + t);
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!Config.enabled()) {
                                    return;
                                }
                                Context context = null;
                                Object value = Ref.get(param.thisObject, "mContext");
                                if (value instanceof Context) {
                                    context = (Context) value;
                                    ModuleState.ensureContext(context);
                                }
                                if (context == null) {
                                    context = ModuleState.context();
                                }
                                if (context == null) {
                                    return;
                                }
                                ModuleState.reclassifyOnShadeIfPending();
                                MenuInjector.inject(param.thisObject, cl, context);
                            } catch (Throwable t) {
                                QLog.e("createMenuViews", t);
                            }
                        }
                    });
            QLog.i("hook createMenuViews ok");
        } catch (Throwable t) {
            QLog.e("hook createMenuViews", t);
        }
    }

    private Context contextFrom(Object coordinator) {
        try {
            Object context = Ref.get(coordinator, "context");
            if (context instanceof Context) {
                ModuleState.ensureContext((Context) context);
                return (Context) context;
            }
        } catch (Throwable ignored) {
        }
        return ModuleState.context();
    }
}
