package io.github.soulpursuit.notimportant;

import android.app.Notification;

/** 硬重要规则：任何分类器信号都不能把下面这些折叠/静音。 */
public final class HardRules {

    private HardRules() {
    }

    public static boolean isImportant(Object sbn, Notification n) {
        if (n == null) {
            return true;
        }
        int flags = n.flags;
        if ((flags & (Notification.FLAG_ONGOING_EVENT
                | Notification.FLAG_FOREGROUND_SERVICE
                | Notification.FLAG_NO_CLEAR)) != 0) {
            return true;
        }
        if (n.fullScreenIntent != null) {
            return true;
        }

        String category = n.category;
        if (Notification.CATEGORY_CALL.equals(category)
                || Notification.CATEGORY_ALARM.equals(category)
                || Notification.CATEGORY_REMINDER.equals(category)
                || Notification.CATEGORY_EVENT.equals(category)
                || "missed_call".equals(category)) {
            return true;
        }

        if (n.extras != null
                && (n.extras.getBoolean("miui.isPersistent", false)
                || n.extras.getBoolean("android.isForegroundService", false))) {
            return true;
        }

        return Eligibility.isMedia(sbn, n);
    }
}
