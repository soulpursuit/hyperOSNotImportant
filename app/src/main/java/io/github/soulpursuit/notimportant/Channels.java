package io.github.soulpursuit.notimportant;

import android.app.Notification;
import android.app.NotificationChannel;

/** 从通知条目读取 NotificationChannel 信息，带空值兜底。 */
final class Channels {

    static final class Info {
        final String id;
        final String name;
        final boolean available;

        Info(String id, String name, boolean available) {
            this.id = id;
            this.name = name;
            this.available = available;
        }
    }

    private static final Info NONE = new Info(null, null, false);

    private Channels() {
    }

    static Info of(Object entry, Notification n) {
        String id = null;
        String name = null;
        try {
            Object ranking = Ref.get(entry, "mRanking");
            if (ranking != null) {
                Object channel = Ref.call(ranking, "getChannel");
                if (channel instanceof NotificationChannel) {
                    NotificationChannel c = (NotificationChannel) channel;
                    id = c.getId();
                    CharSequence label = c.getName();
                    if (label != null) {
                        name = String.valueOf(label);
                    }
                }
            }
        } catch (Throwable t) {
            QLog.d("read ranking channel: " + t);
        }
        if (id == null || id.isEmpty()) {
            try {
                id = n == null ? null : n.getChannelId();
            } catch (Throwable t) {
                QLog.d("read notification channel: " + t);
            }
        }
        if (id == null || id.isEmpty()) {
            return NONE;
        }
        if (name == null || name.trim().isEmpty()) {
            name = "未命名类别";
        }
        return new Info(id, name, true);
    }
}
