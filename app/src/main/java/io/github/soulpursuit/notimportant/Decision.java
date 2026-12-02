package io.github.soulpursuit.notimportant;

public final class Decision {

    public final boolean fold;
    public final String reason;
    public final int score;

    private Decision(boolean fold, String reason, int score) {
        this.fold = fold;
        this.reason = reason;
        this.score = score;
    }

    public static Decision unimportant(String reason) {
        return new Decision(true, reason, 0);
    }

    public static Decision unimportant(String reason, int score) {
        return new Decision(true, reason, score);
    }

    public static Decision important(String reason) {
        return new Decision(false, reason, 0);
    }

    public static Decision important(String reason, int score) {
        return new Decision(false, reason, score);
    }

    @Override
    public String toString() {
        return "fold=" + fold + " reason=" + reason + " score=" + score;
    }
}
