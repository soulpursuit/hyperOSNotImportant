package io.github.soulpursuit.notimportant;

import de.robv.android.xposed.XposedBridge;

/** 统一日志。所有输出进 LSPosed 日志，异常绝不向宿主抛出。 */
public final class QLog {

    private static final String TAG = "hyperOSNotImportant";

    private QLog() {
    }

    public static void i(String msg) {
        XposedBridge.log(TAG + ": " + msg);
    }

    public static void w(String msg) {
        XposedBridge.log(TAG + " W: " + msg);
    }

    public static void e(String msg, Throwable t) {
        XposedBridge.log(TAG + " E: " + msg + " | " + t);
    }

    public static void d(String msg) {
        if (Config.verbose()) {
            i(msg);
        }
    }
}
