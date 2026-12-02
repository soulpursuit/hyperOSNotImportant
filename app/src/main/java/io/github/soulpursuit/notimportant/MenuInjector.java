package io.github.soulpursuit.notimportant;

import android.app.Notification;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Constructor;
import java.util.ArrayList;

import de.robv.android.xposed.XposedHelpers;

/**
 * 在 MIUI 通知长按菜单中注入一个状态按钮：
 * 当前已折叠/设为不重要时显示「设为重要」，否则显示「设为不重要」。
 *
 * 原生 canCustomFold 要求 contentView != null，很多第三方推送恰好没有 contentView，
 * 因此这里只做模块侧的保守排除（硬重要、媒体、系统、通话等），不依赖原生判定。
 */
final class MenuInjector {

    private static final String CLS_ITEM =
            "com.android.systemui.statusbar.notification.row.MiuiNotificationMenuRow$MiuiNotificationMenuItem";
    private static final String CLS_SNOOZE =
            "com.android.systemui.statusbar.notification.row.NotificationSnooze";
    private static final String CLS_VIEW_TYPE =
            "com.miui.systemui.material.NotificationViewType";
    private static final String CLS_BINDER =
            "com.android.systemui.statusbar.notification.style.view.NotificationMenuViewBinder";

    private MenuInjector() {
    }

    static void inject(Object row, ClassLoader cl, Context context) {
        Object sbn = Ref.get(row, "mSbn");
        Object parent = Ref.get(row, "mParent");
        Object entry = parent == null ? null : Ref.call(parent, "getEntry");
        if (sbn == null || entry == null) {
            return;
        }
        Object notification = Ref.call(sbn, "getNotification");
        if (!(notification instanceof Notification)) {
            return;
        }
        Notification n = (Notification) notification;
        String pkg = Ref.callString(sbn, "getPackageName");
        if (pkg == null || pkg.isEmpty()) {
            return;
        }
        if (!canManage(entry, sbn, n, pkg)) {
            return;
        }

        Object itemsValue = Ref.get(row, "mMenuItems");
        Object containerValue = Ref.get(row, "mMenuContainer");
        if (!(itemsValue instanceof ArrayList) || !(containerValue instanceof ViewGroup)) {
            return;
        }
        @SuppressWarnings("unchecked")
        ArrayList<Object> items = (ArrayList<Object>) itemsValue;
        ViewGroup container = (ViewGroup) containerValue;
        if (items.isEmpty()) {
            return;
        }
        // 超小屏时原生只显示一条提示，不插入按钮。
        if (Ref.get(row, "mFlipTipItem") != null) {
            return;
        }

        removeNativeFoldItems(items, context);

        // 显式规则优先；否则读取系统折叠状态。一个按钮按当前状态切换语义。
        int rule = Rules.read(context, pkg);
        boolean folded = rule == Rules.UNIMPORTANT
                || (rule != Rules.IMPORTANT && Ref.isFolded(entry));
        String label = folded ? "设为重要" : "设为不重要";
        int ruleValue = folded ? Rules.IMPORTANT : Rules.UNIMPORTANT;
        Object item = createItem(row, cl, context, pkg, label, ruleValue);
        if (item == null) {
            // 创建失败时保持原生菜单状态（原生折叠项已被移除，重新布局剩余项）。
            layout(row, container, items, context);
            return;
        }
        insertBeforeMoreSettings(items, context, item);

        layout(row, container, items, context);
        QLog.i("menu button injected pkg=" + pkg + " folded=" + folded
                + " label=" + label);
    }

    private static boolean canManage(Object entry, Object sbn, Notification n, String pkg) {
        if ("android".equals(pkg) || "com.android.systemui".equals(pkg)) {
            return false;
        }
        if (Eligibility.isFoldEntrance(n)) {
            return false;
        }
        if (Ref.getBool(sbn, "mIsFocusNotification")) {
            return false;
        }
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
            return false;
        }
        if (HardRules.isImportant(sbn, n)) {
            return false;
        }
        Object coordinator = ModuleState.coordinator();
        if (coordinator != null) {
            return Eligibility.canManage(coordinator, entry);
        }
        return true;
    }

    private static void removeNativeFoldItems(ArrayList<Object> items, Context context) {
        String fold = stringRes(context, "miui_notification_menu_custom_fold");
        String unfold = stringRes(context, "miui_notification_menu_custom_unfold");
        for (int i = items.size() - 1; i >= 0; i--) {
            Object item = items.get(i);
            String desc = Ref.callString(item, "getContentDescription");
            if (desc != null && (desc.equals(fold) || desc.equals(unfold))) {
                items.remove(i);
            }
        }
    }

    /** 保持「更多设置」在最右侧，把状态按钮插到它前面。 */
    private static void insertBeforeMoreSettings(ArrayList<Object> items, Context context,
            Object item) {
        String more = stringRes(context, "miui_notification_menu_more_setting");
        int index = -1;
        if (more != null) {
            for (int i = 0; i < items.size(); i++) {
                if (more.equals(Ref.callString(items.get(i), "getContentDescription"))) {
                    index = i;
                    break;
                }
            }
        }
        if (index < 0) {
            index = items.size();
        }
        items.add(index, item);
    }

    private static Object createItem(final Object row, ClassLoader cl,
            final Context context, final String pkg, String label, final int ruleValue) {
        try {
            int titleRes = stringId(context, "miui_notification_menu_custom_fold");
            if (titleRes == 0) {
                titleRes = android.R.string.ok;
            }
            int iconRes = drawableId(context, ruleValue < 0
                    ? "miui_notification_menu_ic_fold"
                    : "miui_notification_menu_ic_un_fold");

            Class<?> itemClass = XposedHelpers.findClass(CLS_ITEM, cl);
            Class<?> snoozeClass = XposedHelpers.findClass(CLS_SNOOZE, cl);
            Constructor<?> ctor = itemClass.getDeclaredConstructor(
                    Context.class, int.class, snoozeClass, int.class);
            ctor.setAccessible(true);
            final Object item = ctor.newInstance(context, titleRes, null, iconRes);
            XposedHelpers.setObjectField(item, "mContentDescription", label);

            View view = (View) Ref.call(item, "getMenuView");
            if (view != null) {
                int titleId = idRes(context, "modal_menu_title");
                if (titleId != 0) {
                    View title = view.findViewById(titleId);
                    if (title instanceof TextView) {
                        ((TextView) title).setText(label);
                    }
                }
            }

            View.OnClickListener click = new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        Rules.write(context, pkg, String.valueOf(ruleValue));
                        ModuleState.reclassifyPackage(pkg, "menu");
                        exitModal(row);
                        Toast.makeText(context,
                                ruleValue < 0
                                        ? "已设为不重要，收纳到「更多通知」"
                                        : "已设为重要，始终显示",
                                Toast.LENGTH_SHORT).show();
                        QLog.i("menu rule " + pkg + " -> " + ruleValue);
                    } catch (Throwable t) {
                        QLog.e("menu click " + pkg, t);
                    }
                }
            };
            itemClass.getMethod("setOnClickListener", View.OnClickListener.class)
                    .invoke(item, click);
            if (view != null) {
                view.setOnClickListener(click);
            }
            bindStyle(item, row, cl);
            return item;
        } catch (Throwable t) {
            QLog.e("menu item create", t);
            return null;
        }
    }

    private static void exitModal(Object row) {
        try {
            Object controller = Ref.get(row, "mModalController");
            if (controller != null) {
                Ref.call(controller, "animExitModal", "FOLD");
            }
        } catch (Throwable t) {
            QLog.d("exitModal: " + t);
        }
    }

    private static void bindStyle(Object item, Object row, ClassLoader cl) {
        try {
            Class<?> typeClass = XposedHelpers.findClass(CLS_VIEW_TYPE, cl);
            Object modalMenu = XposedHelpers.getStaticObjectField(typeClass, "ModalMenu");
            Object interactor = Ref.get(row, "mNotificationMaterialStateInteractor");
            Class<?> binder = XposedHelpers.findClass(CLS_BINDER, cl);
            Class<?> menuItem = XposedHelpers.findClass(
                    "com.android.systemui.plugins.statusbar.NotificationMenuRowPlugin$MenuItem", cl);
            Class<?> interactorClass = XposedHelpers.findClass(
                    "com.android.systemui.statusbar.notification.style.domain.NotificationMaterialStateInteractor",
                    cl);
            binder.getMethod("bind", menuItem, typeClass, interactorClass)
                    .invoke(null, item, modalMenu, interactor);
        } catch (Throwable t) {
            QLog.d("menu bindStyle: " + t);
        }
    }

    /** 复刻原生 createMenuViews 末尾的布局逻辑（宽度按当前按钮数均分）。 */
    private static void layout(Object row, ViewGroup container, ArrayList<Object> items,
            Context context) {
        int panel = dimen(context, "notification_panel_width");
        int side = dimen(context, "notification_side_paddings");
        if (panel <= 0) {
            panel = context.getResources().getDisplayMetrics().widthPixels;
        }
        int margin = Ref.getInt(row, "mMenuMargin");
        int count = Math.max(items.size(), 1);
        int maxWidth = (panel - side * 2) / count - margin * 2;
        if (maxWidth <= 0) {
            maxWidth = panel / count;
        }
        int titleId = idRes(context, "modal_menu_title");
        container.removeAllViews();
        for (Object item : items) {
            View view = (View) Ref.call(item, "getMenuView");
            if (view == null) {
                continue;
            }
            if (titleId != 0) {
                View title = view.findViewById(titleId);
                if (title instanceof TextView) {
                    ((TextView) title).setMaxWidth(maxWidth);
                }
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = margin;
            lp.rightMargin = margin;
            container.addView(view, lp);
        }
    }

    private static int stringId(Context context, String name) {
        return context.getResources().getIdentifier(name, "string", "com.android.systemui");
    }

    private static int drawableId(Context context, String name) {
        return context.getResources().getIdentifier(name, "drawable", "com.android.systemui");
    }

    private static int idRes(Context context, String name) {
        return context.getResources().getIdentifier(name, "id", "com.android.systemui");
    }

    private static int dimen(Context context, String name) {
        try {
            int id = context.getResources().getIdentifier(name, "dimen", "com.android.systemui");
            return id == 0 ? 0 : context.getResources().getDimensionPixelSize(id);
        } catch (Throwable t) {
            return 0;
        }
    }

    private static String stringRes(Context context, String name) {
        try {
            int id = stringId(context, name);
            return id == 0 ? null : context.getString(id);
        } catch (Throwable t) {
            return null;
        }
    }
}
