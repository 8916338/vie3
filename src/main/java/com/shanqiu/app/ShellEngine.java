package com.shanqiu.app;

import android.webkit.WebView;

/**
 * 壳内置引擎：把「视频助手 + 浮块拦截」从用户插件收编为浏览器壳自带的能力。
 *
 * 为什么还要往网页里注脚本？壳对网页内容的干预通道只有两条：
 * 网络层（shouldInterceptRequest，见 NetBlock）和页面脚本。
 * 视频坐标探测、钉住浮块的隐藏/塞回，都必须在页面里动手 —— 这部分
 * 无法原生化，原生化的是「策略与界面」：按钮是原生 View、面板是原生
 * 对话框、规则是壳存的清单，脚本只负责壳够不到的那一步。
 *
 * 与旧插件形态的区别：
 *   · 不再有插件管理器、安装检查、站点匹配 —— 页面加载即注入，无条件生效；
 *   · 脚本由壳随身携带（assets/shell-engine.js），随版本升级，不受安装状态影响；
 *   · 界面动作（全屏按钮、嗅探列表、浮块管理）全部是壳的原生控件。
 */
public final class ShellEngine {

    private ShellEngine() {
    }

    private static final String FILE = "shell-engine.js";
    private static volatile String cached = null;

    /** 引擎脚本全文（读一次缓存） */
    public static String script() {
        String s = cached;
        if (s == null) {
            try {
                s = FileOps.readAsset(MainActivity.current, FILE);
            } catch (Throwable t) {
                s = null;
            }
            cached = s;
        }
        return s;
    }

    /** 页面加载早期注入：onPageStarted 时 DOM 还没就绪，脚本先挂好监听 */
    public static void injectEarly(WebView w) {
        if (w == null) return;
        String s = script();
        if (TextUtilsx.isEmpty(s)) return;
        try {
            // 全局档随注入带进页面（block/allow/rebase/pierce，空串=关）。
            // 代际戳一并带上：引擎发现戳变了就清掉本站记忆，让「始终」档解除
            // 所有站点的历史记忆（localStorage 按站点隔离，壳够不到，只能靠戳）。
            String g = FloatGlobal.get(MainActivity.current);
            long ep = FloatGlobal.epoch(MainActivity.current);
            w.evaluateJavascript(s + ";try{window.__shGlobal="
                    + org.json.JSONObject.quote(g)
                    + ";window.__shEpoch=" + ep + ";}catch(e){}", null);
        } catch (Throwable ignored) {
        }
    }

    /** 页面加载完成后补一次：覆盖 DOM 重建导致的全局丢失 */
    public static void inject(WebView w) {
        injectEarly(w);
    }

    /** 心跳间隔：轮询主视频状态，驱动原生全屏按钮 */
    public static final long HEARTBEAT_MS = 1200;

    /** 少量字符串判空，避免为了两个方法引依赖 */
    private static final class TextUtilsx {
        static boolean isEmpty(String s) {
            return s == null || s.length() == 0;
        }
    }
}
