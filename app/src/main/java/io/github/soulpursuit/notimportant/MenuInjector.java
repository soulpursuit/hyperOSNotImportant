package io.github.soulpursuit.notimportant;

import android.app.Notification;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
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

    private static final String TAG_BUTTONS = "hyperos_notimportant_buttons";
    private static final String TAG_CHANNEL_ROW = "hyperos_notimportant_channel_row";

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
        Channels.Info channel = Channels.of(entry, n);

        // 显式规则优先；否则读取系统折叠状态。一个按钮按当前状态切换语义。
        int rule = Rules.read(context, pkg);
        boolean folded = rule == Rules.UNIMPORTANT
                || (rule != Rules.IMPORTANT && Ref.isFolded(entry));
        String label = folded ? "设为重要" : "设为不重要";
        int ruleValue = folded ? Rules.IMPORTANT : Rules.UNIMPORTANT;
        Object item = createItem(row, cl, context, pkg, label, ruleValue);
        if (item == null) {
            // 创建失败时保持原生菜单状态（原生折叠项已被移除，重新布局剩余项）。
            layout(row, container, items, context, channel, pkg, entry);
            return;
        }
        insertBeforeMoreSettings(items, context, item);

        layout(row, container, items, context, channel, pkg, entry);
        QLog.i("menu button injected pkg=" + pkg
                + " channel=" + channel.name + " folded=" + folded
                + " label=" + label);
    }

    /** 原生 createMenuViews 重建前，把两行结构还原成原生单行，避免视图重复挂载。 */
    static void restore(Object row) {
        Object value = Ref.get(row, "mMenuContainer");
        if (!(value instanceof LinearLayout)) {
            return;
        }
        LinearLayout container = (LinearLayout) value;
        try {
            container.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = container.getChildCount() - 1; i >= 0; i--) {
                View child = container.getChildAt(i);
                Object tag = child.getTag();
                if (TAG_BUTTONS.equals(tag) && child instanceof ViewGroup) {
                    ViewGroup wrapper = (ViewGroup) child;
                    while (wrapper.getChildCount() > 0) {
                        View item = wrapper.getChildAt(0);
                        wrapper.removeViewAt(0);
                        container.addView(item);
                    }
                    container.removeView(child);
                } else if (TAG_CHANNEL_ROW.equals(tag)) {
                    container.removeView(child);
                }
            }
        } catch (Throwable t) {
            QLog.d("restore menu container: " + t);
        }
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

    /** 复刻原生 createMenuViews 末尾的布局逻辑（宽度按当前按钮数均分）；
     *  有通知类别时把按钮行包成上下两行：原生按钮 + 类别操作条。 */
    private static void layout(Object row, ViewGroup container, ArrayList<Object> items,
            Context context, Channels.Info channel, String pkg, Object entry) {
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
        if (container instanceof LinearLayout) {
            ((LinearLayout) container).setOrientation(LinearLayout.HORIZONTAL);
        }

        LinearLayout buttons = new LinearLayout(context);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER_HORIZONTAL);
        buttons.setTag(TAG_BUTTONS);
        Integer textColor = null;
        for (Object item : items) {
            View view = (View) Ref.call(item, "getMenuView");
            if (view == null) {
                continue;
            }
            ViewParent oldParent = view.getParent();
            if (oldParent instanceof ViewGroup) {
                ((ViewGroup) oldParent).removeView(view);
            }
            if (titleId != 0) {
                View title = view.findViewById(titleId);
                if (title instanceof TextView) {
                    ((TextView) title).setMaxWidth(maxWidth);
                    if (textColor == null) {
                        textColor = ((TextView) title).getCurrentTextColor();
                    }
                }
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = margin;
            lp.rightMargin = margin;
            buttons.addView(view, lp);
        }

        boolean withChannel = container instanceof LinearLayout;
        if (!withChannel) {
            while (buttons.getChildCount() > 0) {
                View child = buttons.getChildAt(0);
                buttons.removeViewAt(0);
                ViewGroup.LayoutParams lp = child.getLayoutParams();
                container.addView(child, lp);
            }
            return;
        }

        LinearLayout linear = (LinearLayout) container;
        linear.setOrientation(LinearLayout.VERTICAL);
        linear.addView(buttons, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        View channelRow = createChannelRow(context, row, pkg, entry, channel,
                textColor == null ? Color.WHITE : textColor);
        channelRow.setTag(TAG_CHANNEL_ROW);
        LinearLayout.LayoutParams channelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        channelLp.topMargin = dp(context, 6);
        linear.addView(channelRow, channelLp);
    }

    /** 类别操作条：第一行「类别：名称」，第二行切换重要/不重要；无类别时禁用。 */
    private static View createChannelRow(final Context context, final Object row,
            final String pkg, final Object entry, final Channels.Info channel,
            int baseColor) {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int padH = dp(context, 14);
        int padV = dp(context, 9);
        box.setPadding(padH, padV, padH, padV);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor((baseColor & 0x00FFFFFF) | 0x1F000000);
        bg.setCornerRadius(dp(context, 22));
        box.setBackground(bg);

        TextView nameLine = new TextView(context);
        nameLine.setText("类别：" + (channel.available ? channel.name : "无"));
        nameLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        nameLine.setTextColor((baseColor & 0x00FFFFFF) | 0xB3000000);
        nameLine.setSingleLine(true);
        nameLine.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        nameLine.setMarqueeRepeatLimit(-1);
        nameLine.setSelected(true);
        nameLine.setGravity(Gravity.CENTER);
        nameLine.setHorizontallyScrolling(true);
        box.addView(nameLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView actionLine = new TextView(context);
        actionLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        actionLine.setTypeface(Typeface.DEFAULT_BOLD);
        actionLine.setGravity(Gravity.CENTER);
        actionLine.setSingleLine(true);
        LinearLayout.LayoutParams actionLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        actionLp.topMargin = dp(context, 1);
        box.addView(actionLine, actionLp);

        if (channel.available) {
            boolean important = isChannelImportant(context, pkg, entry, channel.id);
            final int next = important
                    ? ChannelRules.UNIMPORTANT : ChannelRules.IMPORTANT;
            actionLine.setText(important ? "设为不重要" : "设为重要");
            actionLine.setTextColor(baseColor);
            View.OnClickListener click = new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        ChannelRules.write(context, pkg, channel.id,
                                String.valueOf(next));
                        ModuleState.reclassifyPackage(pkg, "menu_channel");
                        exitModal(row);
                        Toast.makeText(context,
                                next == ChannelRules.UNIMPORTANT
                                        ? "「" + channel.name + "」已设为不重要"
                                        : "「" + channel.name + "」已设为重要",
                                Toast.LENGTH_SHORT).show();
                        QLog.i("menu channel rule " + pkg + " / " + channel.id
                                + " -> " + next);
                    } catch (Throwable t) {
                        QLog.e("menu channel click " + pkg, t);
                    }
                }
            };
            box.setOnClickListener(click);
            box.setClickable(true);
            box.setContentDescription("类别：" + channel.name + "，"
                    + (important ? "设为不重要" : "设为重要"));
        } else {
            actionLine.setText("无法单独设置");
            actionLine.setTextColor((baseColor & 0x00FFFFFF) | 0x59000000);
            box.setClickable(false);
        }
        return box;
    }

    private static boolean isChannelImportant(Context context, String pkg,
            Object entry, String channelId) {
        int channelRule = ChannelRules.read(context, pkg, channelId);
        if (channelRule == ChannelRules.IMPORTANT) {
            return true;
        }
        if (channelRule == ChannelRules.UNIMPORTANT) {
            return false;
        }
        int appRule = Rules.read(context, pkg);
        if (appRule == Rules.IMPORTANT) {
            return true;
        }
        if (appRule == Rules.UNIMPORTANT) {
            return false;
        }
        return !Ref.isFolded(entry);
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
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
