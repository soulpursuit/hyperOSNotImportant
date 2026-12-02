package io.github.soulpursuit.notimportant;

import java.util.List;

/** 提醒/锁屏抑制判断，支持“summary 的所有子通知都已折叠”。 */
public final class AlertPolicy {

    private AlertPolicy() {
    }

    public static boolean isEffectivelyUnimportant(Object entry) {
        if (entry == null) {
            return false;
        }
        if (Ref.isFolded(entry)) {
            return true;
        }
        try {
            Object summary = Ref.call(entry, "isSummaryWithChildren");
            if (!(summary instanceof Boolean) || !(Boolean) summary) {
                return false;
            }
            Object value = Ref.call(entry, "getAttachedNotifChildren");
            if (!(value instanceof List)) {
                return false;
            }
            List<?> children = (List<?>) value;
            if (children.isEmpty()) {
                return false;
            }
            for (Object child : children) {
                if (!Ref.isFolded(child)) {
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
