package io.github.soulpursuit.notimportant;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.service.notification.NotificationListenerService;

import java.util.Locale;

/** 打分模型。分数越高越可能是不重要通知。 */
public final class Score {

    private static final String[] PROMO_KEYWORDS = {
            "优惠", "促销", "推荐", "活动", "限时", "红包", "领券", "折扣", "特价",
            "满减", "包邮", "秒杀", "抢购", "上新", "直播", "广告", "推广", "抽奖",
            "会员", "福利", "签到", "金币", "奖励", "任务", "试用", "体验课",
            "下载", "安装", "升级", "续费", "充值", "贷款", "理财", "保险",
            "购房", "看房", "课程", "报名", "退订", "点击", "立即领取"
    };

    private static final String[] IMPORTANT_KEYWORDS = {
            "验证码", "校验码", "动态码", "登录验证", "支付", "扣款", "转账", "到账",
            "账单", "还款", "逾期", "欠费", "停机", "快递", "取件", "派送", "签收",
            "骑手", "司机", "航班", "车次", "登机", "预约", "挂号", "会议", "日程",
            "报警", "警告", "异常", "失败", "电量不足", "流量不足", "到期", "续保",
            "保单", "面试", "入职", "考试", "成绩", "录取", "就医", "复诊", "用药"
    };

    private static final String[] PROMO_CHANNELS = {
            "promo", "promotion", "marketing", "recommend", "advert", "coupon",
            "sale", "campaign", "activity", "discount", "优惠", "促销", "推荐", "活动"
    };

    private static final long DAY_MS = 24L * 60L * 60L * 1000L;

    private Score() {
    }

    public static int compute(Object entry, Object sbn, Notification n, Stats.Snapshot st) {
        int score = 0;
        String category = n.category == null ? "" : n.category;

        if (Notification.CATEGORY_PROMO.equals(category)
                || Notification.CATEGORY_RECOMMENDATION.equals(category)
                || Notification.CATEGORY_SOCIAL.equals(category)) {
            score += 30;
        }
        if (Notification.CATEGORY_MESSAGE.equals(category)) {
            score -= 20;
        }
        if (Notification.CATEGORY_EMAIL.equals(category)) {
            score -= 10;
        }

        NotificationListenerService.Ranking ranking = ranking(entry);
        NotificationChannel channel = ranking == null ? null : ranking.getChannel();

        if (ranking != null
                && ranking.getImportance() >= NotificationManager.IMPORTANCE_HIGH) {
            score -= 25;
        }
        if (channel != null && channel.isImportantConversation()) {
            score -= 40;
        }
        if (isPromoChannel(channel)) {
            score += 15;
        }

        String text = text(n);
        if (containsAny(text, PROMO_KEYWORDS)) {
            score += 30;
        }
        if (containsAny(text, IMPORTANT_KEYWORDS)) {
            score -= 30;
        }

        if (st != null && st.sent >= 10) {
            double ctr = Stats.ctr(st);
            if (ctr < 0.05d) {
                score += 30;
            } else if (ctr >= 0.30d) {
                score -= 30;
            }
            if (st.clicks == 0) {
                score += 10;
            }
        }
        if (st != null && st.sent >= 20) {
            score += 15;
        }
        if (st != null && st.lastClick > 0
                && System.currentTimeMillis() - st.lastClick < DAY_MS) {
            score -= 20;
        }
        return score;
    }

    public static String describe(Notification n, Stats.Snapshot st) {
        return "cat=" + (n == null ? null : n.category)
                + " sent=" + (st == null ? 0 : st.sent)
                + " clicks=" + (st == null ? 0 : st.clicks)
                + " ctr=" + (st == null ? 0 : String.format(Locale.US, "%.2f", Stats.ctr(st)));
    }

    private static NotificationListenerService.Ranking ranking(Object entry) {
        try {
            Object value = Ref.get(entry, "mRanking");
            return value instanceof NotificationListenerService.Ranking
                    ? (NotificationListenerService.Ranking) value : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isPromoChannel(NotificationChannel channel) {
        if (channel == null) {
            return false;
        }
        String id = channel.getId();
        String name = channel.getName() == null ? "" : String.valueOf(channel.getName());
        String haystack = (id + " " + name).toLowerCase(Locale.ROOT);
        return containsAny(haystack, PROMO_CHANNELS);
    }

    private static String text(Notification n) {
        StringBuilder sb = new StringBuilder();
        append(sb, n.extras == null ? null : n.extras.getCharSequence(Notification.EXTRA_TITLE));
        append(sb, n.extras == null ? null : n.extras.getCharSequence(Notification.EXTRA_TITLE_BIG));
        append(sb, n.extras == null ? null : n.extras.getCharSequence(Notification.EXTRA_TEXT));
        append(sb, n.extras == null ? null : n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        append(sb, n.extras == null ? null : n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT));
        append(sb, n.extras == null ? null : n.extras.getCharSequence(Notification.EXTRA_INFO_TEXT));
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    private static void append(StringBuilder sb, CharSequence value) {
        if (value != null) {
            sb.append(value).append(' ');
        }
    }

    private static boolean containsAny(String haystack, String[] needles) {
        if (haystack == null || haystack.isEmpty()) {
            return false;
        }
        for (String needle : needles) {
            if (haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }
}
