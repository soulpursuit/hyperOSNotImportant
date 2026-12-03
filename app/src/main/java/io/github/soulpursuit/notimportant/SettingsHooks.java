package io.github.soulpursuit.notimportant;

import android.app.NotificationChannel;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/** Settings 进程：逐应用规则 UI、全局开关入口拦截。 */
public final class SettingsHooks {

    private static final String CLS_APP_NOTIFICATION =
            "com.android.settings.notification.app.AppNotificationSettings";
    private static final String CLS_CHANNEL_NOTIFICATION =
            "com.android.settings.notification.ChannelNotificationSettings";
    private static final String CLS_STATUS_BAR =
            "com.android.settings.MiuiStatusBarSettings";
    private static final String CLS_NOTIFICATION_STATUS_BAR =
            "com.android.settings.NotificationStatusBarSettings";

    private final ClassLoader cl;

    public SettingsHooks(ClassLoader cl) {
        this.cl = cl;
    }

    public void install() {
        QLog.i("installing Settings hooks");
        hookAppNotificationResume();
        hookChannelNotificationResume();
        hookStatusBarResume();
        hookNotificationStatusBarResume();
        hookStatusBarUpdate();
        hookStatusBarClick();
    }

    private void hookAppNotificationResume() {
        try {
            XposedHelpers.findAndHookMethod(CLS_APP_NOTIFICATION, cl, "onResume",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                injectRuleUi(param.thisObject);
                            } catch (Throwable t) {
                                QLog.e("inject rule ui", t);
                            }
                        }
                    });
            QLog.i("hook AppNotificationSettings.onResume ok");
        } catch (Throwable t) {
            QLog.e("hook AppNotificationSettings.onResume", t);
        }
    }
    private void hookChannelNotificationResume() {
        try {
            XposedHelpers.findAndHookMethod(CLS_CHANNEL_NOTIFICATION, cl, "onResume",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                injectChannelRuleUi(param.thisObject);
                            } catch (Throwable t) {
                                QLog.e("inject channel rule ui", t);
                            }
                        }
                    });
            QLog.i("hook ChannelNotificationSettings.onResume ok");
        } catch (Throwable t) {
            QLog.e("hook ChannelNotificationSettings.onResume", t);
        }
    }

    /** 在「通知类别」设置页底部注入类别级规则。 */
    private void injectChannelRuleUi(Object fragment) {
        Object pkgValue = XposedHelpers.getObjectField(fragment, "mPkg");
        Object channelValue = XposedHelpers.getObjectField(fragment, "mChannel");
        if (!(pkgValue instanceof String) || ((String) pkgValue).isEmpty()) {
            return;
        }
        if (!(channelValue instanceof NotificationChannel)) {
            return;
        }
        final String pkg = (String) pkgValue;
        final NotificationChannel channel = (NotificationChannel) channelValue;
        final String channelId = channel.getId();
        if (channelId == null || channelId.isEmpty()) {
            return;
        }
        CharSequence labelValue = channel.getName();
        final String channelName = labelValue == null || labelValue.length() == 0
                ? "未命名类别" : String.valueOf(labelValue);

        Object contextValue = Ref.call(fragment, "getContext");
        if (!(contextValue instanceof Context)) {
            return;
        }
        final Context context = (Context) contextValue;
        Object screen = Ref.call(fragment, "getPreferenceScreen");
        if (screen == null) {
            return;
        }

        Object existing = Ref.call(fragment, "findPreference", PREF_CHANNEL_RULE);
        if (existing != null) {
            String value = ChannelRules.readString(context, pkg, channelId);
            try {
                Ref.call(existing, "setValue", value);
            } catch (Throwable ignored) {
            }
            try {
                Ref.call(existing, "setSummary", channelRuleSummary(value, channelName));
            } catch (Throwable ignored) {
            }
            return;
        }

        Class<?> categoryClass = XposedHelpers.findClass(
                "androidx.preference.PreferenceCategory", cl);
        Class<?> listClass = XposedHelpers.findClass(
                "androidx.preference.ListPreference", cl);

        Object category = Ref.call(fragment, "findPreference", CAT_CHANNEL);
        if (category == null) {
            category = XposedHelpers.newInstance(categoryClass, context);
            Ref.call(category, "setKey", CAT_CHANNEL);
            Ref.call(category, "setTitle", "不重要通知");
            Ref.call(category, "setOrder", 1000);
            Ref.call(screen, "addPreference", category);
        }

        final Object list = XposedHelpers.newInstance(listClass, context);
        Ref.call(list, "setKey", PREF_CHANNEL_RULE);
        Ref.call(list, "setTitle", "类别过滤规则");
        Ref.call(list, "setEntries", (Object) new CharSequence[]{
                "自动（跟随应用规则）",
                "重要（始终提醒）",
                "不重要（收纳到「更多通知」）"
        });
        Ref.call(list, "setEntryValues", (Object) new CharSequence[]{"0", "1", "-1"});
        Ref.call(list, "setPersistent", false);
        Ref.call(list, "setDefaultValue", "0");
        String value = ChannelRules.readString(context, pkg, channelId);
        Ref.call(list, "setValue", value);
        Ref.call(list, "setSummary", channelRuleSummary(value, channelName));

        Class<?> listenerClass = XposedHelpers.findClass(
                "androidx.preference.Preference$OnPreferenceChangeListener", cl);
        Object listener = Proxy.newProxyInstance(cl,
                new Class<?>[]{listenerClass},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String name = method.getName();
                        if ("onPreferenceChange".equals(name)) {
                            String newValue = args != null && args.length > 1
                                    ? String.valueOf(args[1]) : "0";
                            ChannelRules.write(context, pkg, channelId, newValue);
                            try {
                                Ref.call(list, "setSummary",
                                        channelRuleSummary(newValue, channelName));
                            } catch (Throwable ignored) {
                            }
                            Toast.makeText(context,
                                    "「" + channelName + "」" + ChannelRules.label(newValue),
                                    Toast.LENGTH_SHORT).show();
                            return true;
                        }
                        return proxyObject(proxy, method, args);
                    }
                });
        Ref.call(list, "setOnPreferenceChangeListener", listener);
        Ref.call(category, "addPreference", list);
        QLog.i("injected channel rule ui " + pkg + " / " + channelId);
    }

    private static String channelRuleSummary(String value, String channelName) {
        return "仅对「" + channelName + "」生效\n当前：" + ChannelRules.label(value)
                + "；优先级高于应用规则";
    }


    private void injectRuleUi(Object fragment) {
        Object pkgValue = XposedHelpers.getObjectField(fragment, "mPkg");
        if (!(pkgValue instanceof String) || ((String) pkgValue).isEmpty()) {
            return;
        }
        final String pkg = (String) pkgValue;
        Object contextValue = Ref.call(fragment, "getContext");
        if (!(contextValue instanceof Context)) {
            return;
        }
        final Context context = (Context) contextValue;
        Object screen = Ref.call(fragment, "getPreferenceScreen");
        if (screen == null) {
            return;
        }

        Object existing = Ref.call(fragment, "findPreference", "hyperos_fold_rule");
        if (existing != null) {
            String value = Rules.readString(context, pkg);
            try {
                Ref.call(existing, "setValue", value);
            } catch (Throwable ignored) {
            }
            try {
                Ref.call(existing, "setSummary", ruleSummary(value));
            } catch (Throwable ignored) {
            }
            return;
        }

        Class<?> categoryClass = XposedHelpers.findClass(
                "androidx.preference.PreferenceCategory", cl);
        Class<?> listClass = XposedHelpers.findClass(
                "androidx.preference.ListPreference", cl);

        Object category = Ref.call(fragment, "findPreference", "hyperos_fold_category");
        if (category == null) {
            category = XposedHelpers.newInstance(categoryClass, context);
            Ref.call(category, "setKey", "hyperos_fold_category");
            Ref.call(category, "setTitle", "不重要通知");
            Ref.call(category, "setOrder", 1000);
            Ref.call(screen, "addPreference", category);
        }

        final Object list = XposedHelpers.newInstance(listClass, context);
        Ref.call(list, "setKey", "hyperos_fold_rule");
        Ref.call(list, "setTitle", "通知过滤规则");
        Ref.call(list, "setEntries", (Object) new CharSequence[]{
                "自动（智能判断）",
                "重要（始终提醒）",
                "不重要（收纳到「更多通知」）"
        });
        Ref.call(list, "setEntryValues", (Object) new CharSequence[]{"0", "1", "-1"});
        Ref.call(list, "setPersistent", false);
        Ref.call(list, "setDefaultValue", "0");
        String value = Rules.readString(context, pkg);
        Ref.call(list, "setValue", value);
        Ref.call(list, "setSummary", ruleSummary(value));

        Class<?> listenerClass = XposedHelpers.findClass(
                "androidx.preference.Preference$OnPreferenceChangeListener", cl);
        Object listener = Proxy.newProxyInstance(cl,
                new Class<?>[]{listenerClass},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String name = method.getName();
                        if ("onPreferenceChange".equals(name)) {
                            String newValue = args != null && args.length > 1
                                    ? String.valueOf(args[1]) : "0";
                            Rules.write(context, pkg, newValue);
                            try {
                                Ref.call(list, "setSummary", ruleSummary(newValue));
                            } catch (Throwable ignored) {
                            }
                            return true;
                        }
                        if ("toString".equals(name)) {
                            return "FoldRuleListener";
                        }
                        if ("hashCode".equals(name)) {
                            return System.identityHashCode(proxy);
                        }
                        if ("equals".equals(name)) {
                            return proxy == (args == null ? null : args[0]);
                        }
                        return null;
                    }
                });
        Ref.call(list, "setOnPreferenceChangeListener", listener);
        Ref.call(category, "addPreference", list);
        QLog.i("injected rule ui for " + pkg);
    }

    private void hookStatusBarResume() {
        try {
            XposedHelpers.findAndHookMethod(CLS_STATUS_BAR, cl, "onResume",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                handleSettingsPage(param.thisObject);
                            } catch (Throwable t) {
                                QLog.e("inject settings entry", t);
                            }
                        }
                    });
            QLog.i("hook MiuiStatusBarSettings.onResume ok");
        } catch (Throwable t) {
            QLog.e("hook MiuiStatusBarSettings.onResume", t);
        }
    }

    /** OS4 实际入口：设置 → 通知与状态栏（NotificationStatusBarSettings）。 */
    private void hookNotificationStatusBarResume() {
        try {
            XposedHelpers.findAndHookMethod(CLS_NOTIFICATION_STATUS_BAR, cl, "onResume",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                handleSettingsPage(param.thisObject);
                            } catch (Throwable t) {
                                QLog.e("inject settings entry", t);
                            }
                        }
                    });
            QLog.i("hook NotificationStatusBarSettings.onResume ok");
        } catch (Throwable t) {
            QLog.e("hook NotificationStatusBarSettings.onResume", t);
        }
    }

    /** 一级页只放「不重要通知」入口；二级页展示模块全部设置。 */
    private void handleSettingsPage(Object fragment) {
        if (isModulePage(fragment)) {
            showModulePage(fragment);
        } else {
            ensureEntry(fragment);
        }
    }

    private boolean isModulePage(Object fragment) {
        try {
            Object value = Ref.call(fragment, "getArguments");
            return value instanceof Bundle
                    && ((Bundle) value).getBoolean(ARG_MODULE_PAGE, false);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 在「通知与状态栏」一级页底部注入「不重要通知」入口。 */
    private void ensureEntry(Object fragment) {
        Object contextValue = Ref.call(fragment, "getContext");
        if (!(contextValue instanceof Context)) {
            return;
        }
        final Context context = (Context) contextValue;
        Config.init(context);
        final Object screen = Ref.call(fragment, "getPreferenceScreen");
        if (screen == null) {
            return;
        }

        // 升级后清理 0.3.0 留在页面上的旧分组。
        Object legacy = Ref.call(fragment, "findPreference", LEGACY_CATEGORY_KEY);
        if (legacy != null) {
            try {
                Ref.call(screen, "removePreference", legacy);
            } catch (Throwable ignored) {
            }
        }

        Object entry = Ref.call(fragment, "findPreference", PREF_ENTRY);
        if (entry == null) {
            Class<?> clickClass = XposedHelpers.findClass(
                    "androidx.preference.Preference$OnPreferenceClickListener", cl);

            final Object created = newEntryPreference(context);
            Ref.call(created, "setKey", PREF_ENTRY);
            Ref.call(created, "setTitle", "不重要通知");
            Ref.call(created, "setOrder", Integer.MAX_VALUE);
            Ref.call(created, "setPersistent", false);
            try {
                Ref.call(created, "setShowRightArrow", true);
            } catch (Throwable ignored) {
            }

            Object listener = Proxy.newProxyInstance(cl,
                    new Class<?>[]{clickClass},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if ("onPreferenceClick".equals(method.getName())) {
                                openModulePage(fragment, context);
                                return true;
                            }
                            return proxyObject(proxy, method, args);
                        }
                    });
            Ref.call(created, "setOnPreferenceClickListener", listener);
            Ref.call(screen, "addPreference", created);
            entry = created;
            QLog.i("injected settings entry");
        }
        try {
            Ref.call(entry, "setSummary", entrySummary());
        } catch (Throwable ignored) {
        }
    }

    private static String entrySummary() {
        return Config.enabled()
                ? "已开启 · 智能收纳、静音与折叠规则"
                : "已关闭 · 点击进入设置";
    }

    /** 优先使用 MIUI 偏好行（带右箭头），失败则退回 androidx 原生实现。 */
    private Object newEntryPreference(Context context) {
        try {
            Class<?> miui = XposedHelpers.findClass(
                    "com.android.settingslib.miuisettings.preference.Preference", cl);
            return XposedHelpers.newInstance(miui, context);
        } catch (Throwable t) {
            QLog.d("miui preference row: " + t);
        }
        Class<?> prefClass = XposedHelpers.findClass(
                "androidx.preference.Preference", cl);
        return XposedHelpers.newInstance(prefClass, context);
    }

    /** 打开模块二级设置页（复用通知与状态栏页面，清空后只显示模块设置）。 */
    private void openModulePage(Object fragment, final Context context) {
        Bundle args = new Bundle();
        args.putBoolean(ARG_MODULE_PAGE, true);
        args.putString(":settings:show_fragment_title", "不重要通知");
        try {
            Object result = Ref.call(fragment, "startFragment", fragment,
                    CLS_NOTIFICATION_STATUS_BAR, 0, args, 0);
            if (!(result instanceof Boolean) || (Boolean) result) {
                return;
            }
        } catch (Throwable t) {
            QLog.d("startFragment: " + t);
        }
        try {
            Intent intent = new Intent();
            intent.setClassName("com.android.settings", "com.android.settings.SubSettings");
            intent.putExtra(":settings:show_fragment", CLS_NOTIFICATION_STATUS_BAR);
            intent.putExtra(":settings:show_fragment_args", args);
            intent.putExtra(":settings:show_fragment_title", "不重要通知");
            intent.putExtra(":settings:source_metrics", 0);
            context.startActivity(intent);
        } catch (Throwable t) {
            QLog.e("open module page", t);
        }
    }

    /** 二级页：清空原生「通知与状态栏」内容，只保留模块设置。 */
    private void showModulePage(Object fragment) {
        Object contextValue = Ref.call(fragment, "getContext");
        if (!(contextValue instanceof Context)) {
            return;
        }
        final Context context = (Context) contextValue;
        Config.init(context);
        final Object screen = Ref.call(fragment, "getPreferenceScreen");
        if (screen == null) {
            return;
        }

        Object marker = Ref.call(fragment, "findPreference", PREF_SWITCH);
        if (marker == null) {
            try {
                Ref.call(screen, "removeAll");
            } catch (Throwable t) {
                QLog.e("clear module page", t);
                return;
            }
            try {
                Ref.call(screen, "setTitle", "不重要通知");
            } catch (Throwable ignored) {
            }

            Object general = ensureCategory(fragment, context, CAT_GENERAL, "常规", 0);
            ensureMasterSwitch(fragment, general, context);
            ensureCheckBox(fragment, general, context, PREF_AUTO,
                    "智能自动分类",
                    "根据通知类别、关键词与点击历史自动判断。关闭后只执行逐应用规则，其余通知一律按重要显示。",
                    Config.KEY_AUTO, true, 1);
            ensureCheckBox(fragment, general, context, PREF_NATIVE,
                    "沿用系统折叠设置",
                    "保留系统或旧版 MIUI 保存的逐应用折叠状态，并把「更多通知」里的通知视为不重要。",
                    Config.KEY_RESPECT_NATIVE_FOLD, true, 2);

            Object tuning = ensureCategory(fragment, context, CAT_TUNING, "分类参数", 10);
            ensureListPreference(fragment, tuning, context, PREF_FIRST,
                    "首次通知保护",
                    "新应用最初的几条通知始终按重要显示，避免刚安装的应用漏消息",
                    Config.KEY_FIRST_COUNT, FIRST_ENTRIES, FIRST_VALUES,
                    String.valueOf(Config.DEFAULT_FIRST_COUNT), 0);
            ensureListPreference(fragment, tuning, context, PREF_LEARNING,
                    "新应用学习期",
                    "安装后的学习期内不自动收纳，只观察使用习惯",
                    Config.KEY_LEARNING_DAYS, LEARNING_ENTRIES, LEARNING_VALUES,
                    String.valueOf(Config.DEFAULT_LEARNING_DAYS), 1);
            ensureListPreference(fragment, tuning, context, PREF_THRESHOLD,
                    "收纳阈值",
                    "重要度评分低于该值才收纳；值越高，收纳越少",
                    Config.KEY_THRESHOLD, THRESHOLD_ENTRIES, THRESHOLD_VALUES,
                    String.valueOf(Config.DEFAULT_THRESHOLD), 2);

            Object maintenance = ensureCategory(fragment, context, CAT_MAINTENANCE,
                    "维护与诊断", 20);
            ensureAction(fragment, maintenance, context, PREF_ACTION_RECLASSIFY,
                    "立即重新分类",
                    "对通知栏中的现有通知重新套用规则，修改设置后一般会自动执行。",
                    ACTION_RECLASSIFY, 0);
            ensureAction(fragment, maintenance, context, PREF_ACTION_CLEAR,
                    "清除学习数据",
                    "清空各应用的发送与点击统计，重新开始学习；不会删除逐应用规则。",
                    ACTION_CLEAR_STATS, 1);
            ensureCheckBox(fragment, maintenance, context, PREF_VERBOSE,
                    "详细日志",
                    "在 LSPosed 日志中输出判定细节，仅排查问题时开启。",
                    Config.KEY_VERBOSE, false, 2);
            ensureAction(fragment, maintenance, context, PREF_ACTION_RESET,
                    "恢复默认设置",
                    "只重置本页开关与参数，不清除逐应用规则和学习数据。",
                    ACTION_RESET, 3);

            ensureAbout(fragment, context);
            QLog.i("module settings page built");
        } else {
            refreshInjected(fragment, context);
        }
        overrideActionBarTitle(fragment);
    }

    private Object ensureCategory(Object fragment, Context context,
            String key, String title, int order) {
        Object category = Ref.call(fragment, "findPreference", key);
        if (category != null) {
            return category;
        }
        Class<?> categoryClass = XposedHelpers.findClass(
                "androidx.preference.PreferenceCategory", cl);
        Object created = XposedHelpers.newInstance(categoryClass, context);
        Ref.call(created, "setKey", key);
        Ref.call(created, "setTitle", title);
        Ref.call(created, "setOrder", order);
        Ref.call(Ref.call(fragment, "getPreferenceScreen"), "addPreference", created);
        return created;
    }

    private void ensureAbout(Object fragment, Context context) {
        Object category = ensureCategory(fragment, context, CAT_ABOUT, "说明", 30);
        if (Ref.call(fragment, "findPreference", PREF_ABOUT) != null) {
            return;
        }
        Class<?> prefClass = XposedHelpers.findClass(
                "androidx.preference.Preference", cl);
        Object about = XposedHelpers.newInstance(prefClass, context);
        Ref.call(about, "setKey", PREF_ABOUT);
        Ref.call(about, "setTitle", "澎湃OS-不重要通知 " + moduleVersion(context));
        Ref.call(about, "setSummary",
                "不会拦截通知，只调用系统原生的折叠与静音能力；"
                        + "被收纳的通知可在通知栏「更多通知」中找到，长按可随时设为重要。");
        Ref.call(about, "setOrder", 0);
        Ref.call(about, "setPersistent", false);
        Ref.call(about, "setSelectable", false);
        Ref.call(category, "addPreference", about);
    }

    private static String moduleVersion(Context context) {
        try {
            return context.getPackageManager()
                    .getPackageInfo("io.github.soulpursuit.notimportant", 0).versionName;
        } catch (Throwable t) {
            return "";
        }
    }

    private void overrideActionBarTitle(Object fragment) {
        try {
            Object bar = Ref.call(fragment, "getActionBar");
            if (bar == null) {
                bar = Ref.call(fragment, "getAppCompatActionBar");
            }
            if (bar != null) {
                Ref.call(bar, "setTitle", "不重要通知");
                return;
            }
        } catch (Throwable t) {
            QLog.d("override title bar: " + t);
        }
        try {
            Object activity = Ref.call(fragment, "getActivity");
            if (activity != null) {
                Ref.call(activity, "setTitle", "不重要通知");
            }
        } catch (Throwable t) {
            QLog.d("override title activity: " + t);
        }
    }

    private static final String PREF_ENTRY = "hyperos_notimportant_entry";
    private static final String LEGACY_CATEGORY_KEY = "hyperos_notimportant_category";
    private static final String ARG_MODULE_PAGE = "hyperos_notimportant_page";

    private static final String CAT_CHANNEL = "hyperos_notimportant_channel_category";
    private static final String PREF_CHANNEL_RULE = "hyperos_notimportant_channel_rule";

    private static final String CAT_GENERAL = "hyperos_notimportant_cat_general";
    private static final String CAT_TUNING = "hyperos_notimportant_cat_tuning";
    private static final String CAT_MAINTENANCE = "hyperos_notimportant_cat_maintenance";
    private static final String CAT_ABOUT = "hyperos_notimportant_cat_about";
    private static final String PREF_ABOUT = "hyperos_notimportant_about";
    private static final String PREF_SWITCH = "hyperos_notimportant_switch";
    private static final String PREF_AUTO = "hyperos_notimportant_auto_switch";
    private static final String PREF_FIRST = "hyperos_notimportant_first_count";
    private static final String PREF_LEARNING = "hyperos_notimportant_learning_days";
    private static final String PREF_THRESHOLD = "hyperos_notimportant_threshold";
    private static final String PREF_NATIVE = "hyperos_notimportant_respect_native";
    private static final String PREF_VERBOSE = "hyperos_notimportant_verbose";
    private static final String PREF_ACTION_RECLASSIFY =
            "hyperos_notimportant_action_reclassify";
    private static final String PREF_ACTION_CLEAR = "hyperos_notimportant_action_clear";
    private static final String PREF_ACTION_RESET = "hyperos_notimportant_action_reset";

    private static final String ACTION_RECLASSIFY = "reclassify";
    private static final String ACTION_CLEAR_STATS = "clear_stats";
    private static final String ACTION_RESET = "reset";

    private static final CharSequence[] FIRST_ENTRIES = {
            "不保护", "1 条", "2 条", "3 条", "5 条", "10 条"
    };
    private static final CharSequence[] FIRST_VALUES = {
            "0", "1", "2", "3", "5", "10"
    };
    private static final CharSequence[] LEARNING_ENTRIES = {
            "关闭", "3 天", "7 天", "14 天", "30 天"
    };
    private static final CharSequence[] LEARNING_VALUES = {
            "0", "3", "7", "14", "30"
    };
    private static final CharSequence[] THRESHOLD_ENTRIES = {
            "宽松（20 分）", "较宽松（30 分）", "标准（40 分）",
            "较严格（50 分）", "严格（60 分）", "很严格（80 分）"
    };
    private static final CharSequence[] THRESHOLD_VALUES = {
            "20", "30", "40", "50", "60", "80"
    };

    private void ensureMasterSwitch(Object fragment, Object group, final Context context) {
        Object toggle = Ref.call(fragment, "findPreference", PREF_SWITCH);
        if (toggle == null) {
            Class<?> switchClass = XposedHelpers.findClass(
                    "androidx.preference.CheckBoxPreference", cl);
            Class<?> listenerClass = XposedHelpers.findClass(
                    "androidx.preference.Preference$OnPreferenceChangeListener", cl);

            final Object created = XposedHelpers.newInstance(switchClass, context);
            Ref.call(created, "setKey", PREF_SWITCH);
            Ref.call(created, "setTitle", "启用不重要通知");
            Ref.call(created, "setOrder", 0);
            Ref.call(created, "setPersistent", false);
            Ref.call(created, "setChecked", Config.enabled());
            updateSwitchSummary(created, Config.enabled());

            Object listener = Proxy.newProxyInstance(cl,
                    new Class<?>[]{listenerClass},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            String name = method.getName();
                            if ("onPreferenceChange".equals(name)) {
                                boolean next = args != null && args.length > 1
                                        && Boolean.TRUE.equals(args[1]);
                                try {
                                    Settings.Secure.putString(context.getContentResolver(),
                                            Config.KEY_ENABLED, next ? "1" : "0");
                                    Config.reload();
                                    updateSwitchSummary(created, next);
                                    Toast.makeText(context,
                                            next ? "不重要通知已开启" : "不重要通知已关闭",
                                            Toast.LENGTH_SHORT).show();
                                    QLog.i("global switch pref -> " + next);
                                } catch (Throwable t) {
                                    QLog.e("global switch pref", t);
                                }
                                return true;
                            }
                            return proxyObject(proxy, method, args);
                        }
                    });
            Ref.call(created, "setOnPreferenceChangeListener", listener);
            Ref.call(group, "addPreference", created);
            toggle = created;
        }
        setCheckedQuiet(toggle, Config.enabled());
        updateSwitchSummary(toggle, Config.enabled());
    }

    private void ensureCheckBox(Object fragment, Object group, final Context context,
            String prefKey, String title, String summary, final String configKey,
            boolean defValue, int order) {
        Object pref = Ref.call(fragment, "findPreference", prefKey);
        final boolean current = readSecureBool(context, configKey, defValue);
        if (pref == null) {
            Class<?> switchClass = XposedHelpers.findClass(
                    "androidx.preference.CheckBoxPreference", cl);
            Class<?> listenerClass = XposedHelpers.findClass(
                    "androidx.preference.Preference$OnPreferenceChangeListener", cl);

            final Object created = XposedHelpers.newInstance(switchClass, context);
            Ref.call(created, "setKey", prefKey);
            Ref.call(created, "setTitle", title);
            Ref.call(created, "setSummary", summary);
            Ref.call(created, "setOrder", order);
            Ref.call(created, "setPersistent", false);
            Ref.call(created, "setChecked", current);

            Object listener = Proxy.newProxyInstance(cl,
                    new Class<?>[]{listenerClass},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            String name = method.getName();
                            if ("onPreferenceChange".equals(name)) {
                                boolean next = args != null && args.length > 1
                                        && Boolean.TRUE.equals(args[1]);
                                try {
                                    Settings.Secure.putString(context.getContentResolver(),
                                            configKey, next ? "1" : "0");
                                    Config.reload();
                                    QLog.i("pref " + configKey + " -> " + next);
                                } catch (Throwable t) {
                                    QLog.e("write pref " + configKey, t);
                                }
                                return true;
                            }
                            return proxyObject(proxy, method, args);
                        }
                    });
            Ref.call(created, "setOnPreferenceChangeListener", listener);
            Ref.call(group, "addPreference", created);
            pref = created;
        }
        setCheckedQuiet(pref, current);
    }

    private void ensureListPreference(Object fragment, Object group, final Context context,
            String prefKey, String title, String summaryPrefix, final String configKey,
            CharSequence[] entries, CharSequence[] values, String defaultValue, int order) {
        Object pref = Ref.call(fragment, "findPreference", prefKey);
        String current = readSecure(context, configKey);
        if (!containsValue(values, current)) {
            current = defaultValue;
        }
        if (pref == null) {
            Class<?> listClass = XposedHelpers.findClass(
                    "androidx.preference.ListPreference", cl);
            Class<?> listenerClass = XposedHelpers.findClass(
                    "androidx.preference.Preference$OnPreferenceChangeListener", cl);

            final Object created = XposedHelpers.newInstance(listClass, context);
            Ref.call(created, "setKey", prefKey);
            Ref.call(created, "setTitle", title);
            Ref.call(created, "setOrder", order);
            Ref.call(created, "setEntries", (Object) entries);
            Ref.call(created, "setEntryValues", (Object) values);
            Ref.call(created, "setPersistent", false);
            Ref.call(created, "setDefaultValue", defaultValue);
            Ref.call(created, "setValue", current);
            updateListSummary(created, summaryPrefix, entries, values, current);

            Object listener = Proxy.newProxyInstance(cl,
                    new Class<?>[]{listenerClass},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            String name = method.getName();
                            if ("onPreferenceChange".equals(name)) {
                                String next = args != null && args.length > 1
                                        ? String.valueOf(args[1]) : defaultValue;
                                try {
                                    Settings.Secure.putString(context.getContentResolver(),
                                            configKey, next);
                                    Config.reload();
                                    updateListSummary(created, summaryPrefix,
                                            entries, values, next);
                                    QLog.i("pref " + configKey + " -> " + next);
                                } catch (Throwable t) {
                                    QLog.e("write pref " + configKey, t);
                                }
                                return true;
                            }
                            return proxyObject(proxy, method, args);
                        }
                    });
            Ref.call(created, "setOnPreferenceChangeListener", listener);
            Ref.call(group, "addPreference", created);
            pref = created;
        } else {
            Ref.call(pref, "setValue", current);
            updateListSummary(pref, summaryPrefix, entries, values, current);
        }
    }

    private void ensureAction(final Object fragment, Object group, final Context context,
            String prefKey, String title, String summary, final String action, int order) {
        final Object existing = Ref.call(fragment, "findPreference", prefKey);
        if (existing != null) {
            try {
                Ref.call(existing, "setSummary", summary);
            } catch (Throwable ignored) {
            }
            return;
        }
        Class<?> prefClass = XposedHelpers.findClass(
                "androidx.preference.Preference", cl);
        Class<?> clickClass = XposedHelpers.findClass(
                "androidx.preference.Preference$OnPreferenceClickListener", cl);

        final Object pref = XposedHelpers.newInstance(prefClass, context);
        Ref.call(pref, "setKey", prefKey);
        Ref.call(pref, "setTitle", title);
        Ref.call(pref, "setSummary", summary);
        Ref.call(pref, "setOrder", order);
        Ref.call(pref, "setPersistent", false);

        Object listener = Proxy.newProxyInstance(cl,
                new Class<?>[]{clickClass},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String name = method.getName();
                        if ("onPreferenceClick".equals(name)) {
                            performAction(fragment, context, action);
                            return true;
                        }
                        return proxyObject(proxy, method, args);
                    }
                });
        Ref.call(pref, "setOnPreferenceClickListener", listener);
        Ref.call(group, "addPreference", pref);
    }

    private void performAction(Object fragment, Context context, String action) {
        try {
            if (ACTION_RECLASSIFY.equals(action)) {
                Settings.Secure.putString(context.getContentResolver(),
                        Config.KEY_RECLASSIFY, String.valueOf(System.currentTimeMillis()));
                Toast.makeText(context, "已请求重新分类，请稍后查看通知栏",
                        Toast.LENGTH_SHORT).show();
                QLog.i("action: reclassify");
            } else if (ACTION_CLEAR_STATS.equals(action)) {
                Settings.Secure.putString(context.getContentResolver(),
                        Config.KEY_CLEAR_STATS, String.valueOf(System.currentTimeMillis()));
                Toast.makeText(context, "学习数据已清除，新通知将重新学习",
                        Toast.LENGTH_SHORT).show();
                QLog.i("action: clear stats");
            } else if (ACTION_RESET.equals(action)) {
                String[] keys = {
                        Config.KEY_ENABLED, Config.KEY_AUTO, Config.KEY_VERBOSE,
                        Config.KEY_FIRST_COUNT, Config.KEY_LEARNING_DAYS,
                        Config.KEY_THRESHOLD, Config.KEY_RESPECT_NATIVE_FOLD
                };
                for (String key : keys) {
                    Settings.Secure.putString(context.getContentResolver(), key, null);
                }
                Config.reload();
                refreshInjected(fragment, context);
                Toast.makeText(context, "已恢复默认设置",
                        Toast.LENGTH_SHORT).show();
                QLog.i("action: reset defaults");
            }
        } catch (Throwable t) {
            QLog.e("action " + action, t);
        }
    }

    private void refreshInjected(Object fragment, Context context) {
        Object pref = Ref.call(fragment, "findPreference", PREF_SWITCH);
        if (pref != null) {
            setCheckedQuiet(pref, Config.enabled());
            updateSwitchSummary(pref, Config.enabled());
        }
        pref = Ref.call(fragment, "findPreference", PREF_AUTO);
        if (pref != null) {
            setCheckedQuiet(pref, Config.auto());
        }
        String first = String.valueOf(Config.firstCount());
        pref = Ref.call(fragment, "findPreference", PREF_FIRST);
        if (pref != null) {
            setValueQuiet(pref, first);
            updateListSummary(pref, "新应用最初的几条通知始终按重要显示，避免刚安装的应用漏消息",
                    FIRST_ENTRIES, FIRST_VALUES, first);
        }
        String learn = String.valueOf(Config.learningDays());
        pref = Ref.call(fragment, "findPreference", PREF_LEARNING);
        if (pref != null) {
            setValueQuiet(pref, learn);
            updateListSummary(pref, "安装后的学习期内不自动收纳，只观察使用习惯",
                    LEARNING_ENTRIES, LEARNING_VALUES, learn);
        }
        String threshold = String.valueOf(Config.threshold());
        pref = Ref.call(fragment, "findPreference", PREF_THRESHOLD);
        if (pref != null) {
            setValueQuiet(pref, threshold);
            updateListSummary(pref, "重要度评分低于该值才收纳；值越高，收纳越少",
                    THRESHOLD_ENTRIES, THRESHOLD_VALUES, threshold);
        }
        pref = Ref.call(fragment, "findPreference", PREF_NATIVE);
        if (pref != null) {
            setCheckedQuiet(pref, Config.respectNativeFold());
        }
        pref = Ref.call(fragment, "findPreference", PREF_VERBOSE);
        if (pref != null) {
            setCheckedQuiet(pref, Config.verbose());
        }
    }

    private static void updateListSummary(Object pref, String prefix,
            CharSequence[] entries, CharSequence[] values, String value) {
        String label = value;
        for (int i = 0; i < values.length; i++) {
            if (String.valueOf(values[i]).equals(value)) {
                label = String.valueOf(entries[i]);
                break;
            }
        }
        try {
            Ref.call(pref, "setSummary", prefix + "\n当前：" + label);
        } catch (Throwable ignored) {
        }
    }

    private static String ruleSummary(String value) {
        return "当前：" + Rules.label(value) + "\n手动选择会覆盖智能自动判断";
    }

    private static boolean containsValue(CharSequence[] values, String value) {
        if (value == null) {
            return false;
        }
        for (CharSequence item : values) {
            if (value.equals(String.valueOf(item))) {
                return true;
            }
        }
        return false;
    }

    private static String readSecure(Context context, String key) {
        try {
            return Settings.Secure.getString(context.getContentResolver(), key);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean readSecureBool(Context context, String key, boolean def) {
        String value = readSecure(context, key);
        if (value == null) {
            return def;
        }
        return "1".equals(value) || "true".equalsIgnoreCase(value);
    }

    private static void setCheckedQuiet(Object pref, boolean checked) {
        try {
            Ref.call(pref, "setChecked", checked);
        } catch (Throwable ignored) {
        }
    }

    private static void setValueQuiet(Object pref, String value) {
        try {
            Ref.call(pref, "setValue", value);
        } catch (Throwable ignored) {
        }
    }

    /** Proxy 的通用兜底方法。 */
    private static Object proxyObject(Object proxy, Method method, Object[] args) {
        String name = method.getName();
        if ("toString".equals(name)) {
            return "PreferenceListener";
        }
        if ("hashCode".equals(name)) {
            return System.identityHashCode(proxy);
        }
        if ("equals".equals(name)) {
            return proxy == (args == null ? null : args[0]);
        }
        return null;
    }

    private static void updateSwitchSummary(Object pref, boolean enabled) {
        String summary;
        if (!enabled) {
            summary = "总开关已关闭：系统恢复原生通知行为";
        } else if (Config.dryRun()) {
            summary = "试运行中：只记录判定日志，不改变通知";
        } else {
            summary = "已开启：自动判断并收纳不重要通知，可在「更多通知」中查看";
        }
        try {
            Ref.call(pref, "setSummary", summary);
        } catch (Throwable ignored) {
        }
    }

    private void hookStatusBarUpdate() {
        try {
            XposedHelpers.findAndHookMethod(CLS_STATUS_BAR, cl,
                    "updateNotificationFold",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                updateGlobalRow(param.thisObject);
                            } catch (Throwable t) {
                                QLog.e("update global row", t);
                            }
                        }
                    });
            QLog.i("hook updateNotificationFold ok");
        } catch (Throwable t) {
            QLog.e("hook updateNotificationFold", t);
        }
    }

    private void updateGlobalRow(Object fragment) {
        Object pref = XposedHelpers.getObjectField(fragment, "mNotificationFold");
        if (pref == null) {
            return;
        }
        Object contextValue = Ref.call(fragment, "getContext");
        if (contextValue instanceof Context) {
            Config.init((Context) contextValue);
        }
        boolean enabled = Config.enabled();
        boolean dryRun = Config.dryRun();
        String value = enabled ? (dryRun ? "开启（试运行）" : "开启") : "关闭";
        setPreferenceValue(pref, value);
        String summary = enabled
                ? (dryRun ? "只记录判定日志，不改变通知" : "智能收纳不重要通知")
                : "点击开启不重要通知";
        try {
            Ref.call(pref, "setSummary", summary);
        } catch (Throwable ignored) {
        }
    }

    private void hookStatusBarClick() {
        try {
            Class<?> screenClass = XposedHelpers.findClass(
                    "androidx.preference.PreferenceScreen", cl);
            Class<?> prefClass = XposedHelpers.findClass(
                    "androidx.preference.Preference", cl);
            XposedHelpers.findAndHookMethod(CLS_STATUS_BAR, cl,
                    "onPreferenceTreeClick", screenClass, prefClass,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object pref = param.args[1];
                                if (pref == null) {
                                    return;
                                }
                                String key = Ref.callString(pref, "getKey");
                                if (!"notification_fold".equals(key)) {
                                    return;
                                }
                                Object contextValue = Ref.call(param.thisObject, "getContext");
                                if (!(contextValue instanceof Context)) {
                                    return;
                                }
                                Context context = (Context) contextValue;
                                Config.init(context);
                                boolean next = !Config.enabled();
                                Settings.Secure.putString(
                                        context.getContentResolver(),
                                        Config.KEY_ENABLED,
                                        next ? "1" : "0");
                                Config.reload();
                                Toast.makeText(context,
                                        next ? "不重要通知已开启" : "不重要通知已关闭",
                                        Toast.LENGTH_SHORT).show();
                                try {
                                    Ref.call(param.thisObject, "updateNotificationFold");
                                } catch (Throwable ignored) {
                                }
                                param.setResult(true);
                                QLog.i("global switch -> " + next);
                            } catch (Throwable t) {
                                QLog.e("notification_fold click", t);
                            }
                        }
                    });
            QLog.i("hook MiuiStatusBarSettings click ok");
        } catch (Throwable t) {
            QLog.e("hook MiuiStatusBarSettings click", t);
        }
    }

    private static void setPreferenceValue(Object pref, String value) {
        try {
            Method[] methods = pref.getClass().getMethods();
            for (Method method : methods) {
                if (!"setValue".equals(method.getName())
                        || method.getParameterCount() != 1) {
                    continue;
                }
                Class<?> type = method.getParameterTypes()[0];
                if (type.isAssignableFrom(String.class)) {
                    method.invoke(pref, value);
                    return;
                }
            }
        } catch (Throwable t) {
            QLog.d("setPreferenceValue: " + t);
        }
        try {
            Ref.call(pref, "setSummary", value);
        } catch (Throwable ignored) {
        }
    }
}
