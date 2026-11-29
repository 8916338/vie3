package com.shanqiu.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 壳网络拦截清单：在 shouldInterceptRequest 层直接掐掉广告/弹窗种子请求。
 *
 * 与浮块行为判定（shell-engine.js 的钉住检测）的分工：
 *   · 网络层拦的是「源头」—— 种子脚本不下载、不执行，横幅根本不出生；
 *   · 脚本层兜的是「漏网」—— 已出生的浮块靠滚动判定隐藏/塞回。
 * 两层都归壳管，不依赖任何网页插件。
 *
 * 规则两种形态：
 *   · host 后缀： "@example.com"        → 命中 example.com 及所有子域
 *   · host+路径： "@cdn.x.com/ad/"      → 命中该 host 下以 /ad/ 开头的路径
 * 规则持久化在 SharedPreferences，GuardLists 里可以增删开关。
 */
public final class NetBlock {

    private NetBlock() {
    }

    private static final String PREFS = "netblock";
    private static final String KEY_RULES = "rules";
    private static final String KEY_ON = "on";

    /**
     * 默认规则：常见广告联盟/统计种子域名（host 后缀匹配）。
     *
     * 注意：曾把 @kptxt.com 当广告域名加进来，结果整个站点（连同正文页）
     * 全被 403，用户看到的就是「网页白板」—— 这是测试站，不是广告。
     * 已移除；老用户本地存过这条规则的，load() 里会顺手清掉。
     */
    private static final String[] DEFAULTS = {
            "@zz.wxcity.cc", "@52bd.com", "@cnzz.com",
            "@umeng.com", "@baidu.com/hm.js", "@googletagmanager.com",
            "@google-analytics.com", "@doubleclick.net", "@pos.baidu.com",
    };

    private static volatile List<Rule> cache;

    private static final class Rule {
        final String host;
        final String pathPrefix; // null = 只按 host
        boolean on;

        Rule(String h, String p, boolean o) {
            host = h;
            pathPrefix = p;
            on = o;
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 是否启用（壳设置里一个总开关） */
    public static boolean enabled(Context c) {
        return prefs(c).getBoolean(KEY_ON, true);
    }

    public static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_ON, on).apply();
    }

    /** 当前启用的规则条数（清单页标题用） */
    public static synchronized int count(Context c) {
        load(c);
        int n = 0;
        for (Rule r : cache) if (r.on) n++;
        return n;
    }

    /** 规则列表，JSON 数组：[{host, path(可空), on}] */
    public static synchronized String rulesJson(Context c) {
        load(c);
        try {
            JSONArray arr = new JSONArray();
            for (Rule r : cache) {
                JSONObject o = new JSONObject();
                o.put("host", r.host);
                if (r.pathPrefix != null) o.put("path", r.pathPrefix);
                o.put("on", r.on);
                arr.put(o);
            }
            return arr.toString();
        } catch (Throwable t) {
            return "[]";
        }
    }

    /** 覆盖保存规则清单 */
    public static synchronized void saveRules(Context c, String json) {
        try {
            SharedPreferences.Editor ed = prefs(c).edit();
            ed.putString(KEY_RULES, json);
            ed.apply();
            cache = null;
            load(c);
        } catch (Throwable ignored) {
        }
    }

    public static synchronized void addRule(Context c, String rule) {
        if (rule == null) return;
        rule = rule.trim();
        if (rule.isEmpty()) return;
        if (!rule.startsWith("@")) rule = "@" + rule;
        try {
            JSONArray arr = new JSONArray(rulesJson(c));
            // 去重
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String h = o.optString("host");
                String p = o.optString("path", null);
                if (h.equals(hostOf(rule)) && java.util.Objects.equals(p, pathOf(rule))) return;
            }
            JSONObject o = new JSONObject();
            o.put("host", hostOf(rule));
            String p = pathOf(rule);
            if (p != null) o.put("path", p);
            o.put("on", true);
            arr.put(o);
            saveRules(c, arr.toString());
        } catch (Throwable ignored) {
        }
    }

    public static synchronized void removeRule(Context c, int index) {
        try {
            JSONArray arr = new JSONArray(rulesJson(c));
            if (index < 0 || index >= arr.length()) return;
            arr.remove(index);
            saveRules(c, arr.toString());
        } catch (Throwable ignored) {
        }
    }

    public static synchronized void toggleRule(Context c, int index) {
        try {
            JSONArray arr = new JSONArray(rulesJson(c));
            if (index < 0 || index >= arr.length()) return;
            JSONObject o = arr.getJSONObject(index);
            o.put("on", !o.optBoolean("on", true));
            saveRules(c, arr.toString());
        } catch (Throwable ignored) {
        }
    }

    private static String hostOf(String rule) {
        String s = rule.startsWith("@") ? rule.substring(1) : rule;
        int slash = s.indexOf('/');
        return slash > 0 ? s.substring(0, slash) : s;
    }

    private static String pathOf(String rule) {
        int slash = rule.indexOf('/');
        return slash > 0 ? rule.substring(slash) : null;
    }

    private static synchronized void load(Context c) {
        if (cache != null) return;
        List<Rule> list = new ArrayList<>();
        try {
            String raw = prefs(c).getString(KEY_RULES, null);
            if (raw == null) {
                for (String d : DEFAULTS) list.add(new Rule(hostOf(d), pathOf(d), true));
            } else {
                JSONArray arr = new JSONArray(raw);
                boolean dropped = false;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    String h = o.optString("host");
                    // 误拦的测试站：老版本把 kptxt.com 当广告存进了本地规则
                    if ("kptxt.com".equals(h)) {
                        dropped = true;
                        continue;
                    }
                    list.add(new Rule(h, o.optString("path", null),
                            o.optBoolean("on", true)));
                }
                if (dropped) {
                    JSONArray keep = new JSONArray();
                    for (Rule r : list) {
                        JSONObject o = new JSONObject();
                        o.put("host", r.host == null ? "" : r.host);
                        if (r.pathPrefix != null) o.put("path", r.pathPrefix);
                        o.put("on", r.on);
                        keep.put(o);
                    }
                    prefs(c).edit().putString(KEY_RULES, keep.toString()).apply();
                }
            }
        } catch (Throwable t) {
            for (String d : DEFAULTS) list.add(new Rule(hostOf(d), pathOf(d), true));
        }
        cache = list;
    }

    private static boolean hostMatches(String ruleHost, String urlHost) {
        if (ruleHost == null || urlHost == null) return false;
        String r = ruleHost.toLowerCase();
        String u = urlHost.toLowerCase();
        return u.equals(r) || u.endsWith("." + r);
    }

    /**
     * 该请求是否应被拦截（返回 true 则壳回 403 空响应）。
     * 在 WebViewClient.shouldInterceptRequest 里调用。
     */
    public static boolean blocked(Context c, String url) {
        if (url == null || url.length() == 0) return false;
        if (!url.startsWith("http")) return false;
        if (!enabled(c)) return false;
        load(c);
        String host;
        String path;
        try {
            java.net.URL u = new java.net.URL(url);
            host = u.getHost();
            path = u.getPath() == null ? "" : u.getPath();
        } catch (Throwable t) {
            return false;
        }
        for (Rule r : cache) {
            if (!r.on || r.host == null || r.host.isEmpty()) continue;
            if (!hostMatches(r.host, host)) continue;
            if (r.pathPrefix == null) return true;
            if (path.startsWith(r.pathPrefix)) return true;
        }
        return false;
    }

    /** 构造 403 空响应（shouldInterceptRequest 命中时返回） */
    public static android.webkit.WebResourceResponse deny() {
        try {
            return new android.webkit.WebResourceResponse(
                    "text/plain", "utf-8", new java.io.ByteArrayInputStream(new byte[0]));
        } catch (Throwable t) {
            return null;
        }
    }
}
