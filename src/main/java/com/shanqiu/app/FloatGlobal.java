package com.shanqiu.app;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 浮块「始终」档（全局）：所有网站所有页面都按这个档处置浮块。
 *
 * 存储在壳的 SharedPreferences —— 不能放页面 localStorage（那是每个站点
 * 一份，互相隔离，存不了"全局"）。壳每次注入引擎时把它作为
 * window.__shGlobal 带进页面；引擎里的优先级是：本站明确设置 > 全局档 > 默认。
 */
public final class FloatGlobal {

    private FloatGlobal() {
    }

    private static final String PREFS = "floatglobal";
    private static final String KEY = "mode";
    /** 代际戳：每次「始终」档变动就 +1，注入页面后引擎据此清掉各站点的旧记忆 */
    private static final String KEY_EPOCH = "epoch";

    /** 合法档位：'' / block / allow / rebase / pierce */
    public static String get(Context c) {
        try {
            return c.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY, "");
        } catch (Throwable t) {
            return "";
        }
    }

    public static void set(Context c, String mode) {
        if (mode == null) mode = "";
        try {
            android.content.SharedPreferences sp = c.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            sp.edit().putString(KEY, mode)
                    .putLong(KEY_EPOCH, sp.getLong(KEY_EPOCH, 0) + 1).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 当前代际戳：引擎用它判断本站记忆是否过期（变了就清） */
    public static long epoch(Context c) {
        try {
            return c.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getLong(KEY_EPOCH, 0);
        } catch (Throwable t) {
            return 0;
        }
    }
}
