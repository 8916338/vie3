package com.shanqiu.app;

import android.content.Context;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/**
 * 视频网页聚合框架 · 占位实现（v1.0.26 只留接口，不接界面）。
 *
 * ── 用户定的方向（原话整理） ──────────────────────────────────────────────
 *   「壳只做容器，插件过滤抓取网站视频并播放。」
 *
 *   ① 站点信息模板：标题 / Logo / 简介 / 允许的链接 / 说明
 *   ② 导航分类：一级 → 二级 → 三级
 *   ③ 海报墙：封面 / 剧名 / 评分；单击进详情，长按全局搜索
 *   ④ 全局搜索：跨站点聚合出一个结果列表
 *   ⑤ 详情页容器：剧名 / 线路 / 剧集三块是**固定**的，简介、演员、状态
 *      这些由插件定义（不同站点字段不一样，壳不去猜）
 *   ⑥ 实现思路：壳已有插件功能 + 本机站点服务器，结合 JS 爬取；
 *      真实互联网在后台跑，前台只显示想要的内容（顺便把广告挡在容器外）
 *
 * ── 现在做到了哪一步 ────────────────────────────────────────────────────
 *   · 插件元数据已经能声明站点模板（@site-name / @site-logo / @site-desc / @nav）；
 *   · 数据结构（{@link Site} / {@link Item} / {@link Detail}）已定型，
 *     插件按这个 JSON 契约回数据，壳这边不用改就能接；
 *   · {@link #capability()} 给插件探测「这个版本支不支持聚合」，
 *     插件可以据此优雅降级成普通脚本；
 *   · 采集/渲染/导航/搜索的**动作**还是桩：真跑起来会去拉数据，
 *     现在一律返回「未启用」，绝不假装成功。
 *
 * 一句话：契约和后端骨架都定了，界面与抓取留给下一版。这样插件作者现在
 * 就可以按这份契约写，壳升级后不用改插件。
 */
public final class Aggregator {

    private Aggregator() {
    }

    /** 当前能力位：插件用 window.vieShell.aggCap() 读它决定降级与否 */
    public static final int CAP_NONE = 0;      // 只会普通注入
    public static final int CAP_META = 1;      // 认识站点模板（本版）
    public static final int CAP_BOARD = 2;     // 海报墙 + 导航
    public static final int CAP_DETAIL = 4;    // 详情页容器
    public static final int CAP_SEARCH = 8;    // 全局搜索

    /** 本版能力：只到「认识模板」，UI 与抓取未接 */
    public static int capability() {
        return CAP_META;
    }

    // ================================================================ 数据结构

    /**
     * 站点（一条插件对上层呈现的一张「卡片」，也是一套模板的实例）。
     * 对应插件头的 @site-name / @site-logo / @site-desc / @match / @nav。
     */
    public static final class Site {
        /** 插件 id（PluginStore.Plugin.id），用来回查插件 */
        public String pluginId = "";
        public String name = "";
        public String logo = "";
        public String desc = "";
        /** 允许的链接（@match 规则，原样保留，壳只做展示与匹配） */
        public String matches = "";
        /** 导航树：一级 → 二级 → 三级 */
        public final List<Nav> navs = new ArrayList<Nav>();

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("pluginId", pluginId);
                o.put("name", name);
                o.put("logo", logo);
                o.put("desc", desc);
                o.put("matches", matches);
                JSONArray a = new JSONArray();
                for (Nav n : navs) a.put(n.toJson());
                o.put("navs", a);
            } catch (Throwable ignored) {
            }
            return o;
        }
    }

    /** 一个导航节点；children 为空就是叶子（点它去列表页） */
    public static final class Nav {
        public String title = "";
        /** 插件给这个分类的链接（壳只负责打开，不拼地址） */
        public String url = "";
        public final List<Nav> children = new ArrayList<Nav>();

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("title", title);
                o.put("url", url);
                JSONArray a = new JSONArray();
                for (Nav c : children) a.put(c.toJson());
                o.put("children", a);
            } catch (Throwable ignored) {
            }
            return o;
        }
    }

    /** 海报墙上的一格：封面 / 剧名 / 评分 */
    public static final class Item {
        public String title = "";
        public String cover = "";
        /** 评分，0 表示没有（不在界面上画假分数） */
        public double score = 0;
        /** 详情页链接；长按全局搜索用 title 作关键词 */
        public String url = "";
        /** 副标题位（更新集数 / 年份之类，插件说了算） */
        public String extra = "";

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("title", title);
                o.put("cover", cover);
                o.put("score", score);
                o.put("url", url);
                o.put("extra", extra);
            } catch (Throwable ignored) {
            }
            return o;
        }
    }

    /**
     * 详情页：前半固定（剧名 / 线路 / 剧集），后半交给插件。
     *
     * 固定的三块是壳画的 —— 这样不同站点的详情页长得一样，用户不用重新学；
     * {@link #fields} 是插件自定义的键值（简介、演员、状态、更新时间…），
     * 顺序就是插件给 JSON 里的顺序，壳原样排，不认识的键也不丢。
     */
    public static final class Detail {
        public String title = "";
        public String cover = "";
        /** 线路：一条线路一组剧集（多线路是常见形态） */
        public final List<Line> lines = new ArrayList<Line>();
        /** 插件自定义字段（LinkedHashMap 保序） */
        public final LinkedHashMap<String, String> fields = new LinkedHashMap<String, String>();

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("title", title);
                o.put("cover", cover);
                JSONArray a = new JSONArray();
                for (Line l : lines) a.put(l.toJson());
                o.put("lines", a);
                JSONObject f = new JSONObject();
                for (String k : fields.keySet()) f.put(k, fields.get(k));
                o.put("fields", f);
            } catch (Throwable ignored) {
            }
            return o;
        }
    }

    /** 一条线路 + 它下面的剧集 */
    public static final class Line {
        public String name = "";
        public final List<Episode> episodes = new ArrayList<Episode>();

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("name", name);
                JSONArray a = new JSONArray();
                for (Episode e : episodes) a.put(e.toJson());
                o.put("episodes", a);
            } catch (Throwable ignored) {
            }
            return o;
        }
    }

    /** 一集：名字 + 去播放的链接（壳不解析，直接交给网页播） */
    public static final class Episode {
        public String name = "";
        public String url = "";

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("name", name);
                o.put("url", url);
            } catch (Throwable ignored) {
            }
            return o;
        }
    }

    // ================================================================ 从插件声明里读模板

    /**
     * 把一个插件声明翻译成站点模板。没写 @site-* 字段也认 —— 用插件名当站名、
     * 第一个 @match 当允许链接，最小可用。
     */
    public static Site siteOf(PluginStore.Plugin p) {
        Site s = new Site();
        if (p == null) return s;
        s.pluginId = p.id == null ? "" : p.id;
        s.name = p.name == null ? "" : p.name;
        s.matches = p.matches == null ? "" : p.matches;
        return s;
    }

    /** 从原始插件源码里读模板字段（@site-name 等），给「预览插件」用 */
    public static Site siteOf(Context c, PluginStore.Plugin p) {
        Site s = siteOf(p);
        try {
            String code = PluginStore.code(c, p);
            if (code == null) return s;
            PluginStore.Meta m = PluginStore.parseMeta(code);
            if (!TextUtils.isEmpty(m.siteName)) s.name = m.siteName;
            s.logo = m.siteLogo;
            s.desc = m.siteDesc;
            for (String line : m.nav.split("\n")) {
                Nav n = parseNav(line);
                if (n != null) s.navs.add(n);
            }
        } catch (Throwable ignored) {
        }
        return s;
    }

    /**
     * 解析一行导航：{@code 电影>动作片>2026}。
     * 按 &gt; 分级，空的段直接跳过；行里带 url= 就用它当叶子链接。
     */
    static Nav parseNav(String line) {
        if (line == null) return null;
        String t = line.trim();
        if (t.length() == 0) return null;
        String url = "";
        int at = t.indexOf(" url=");
        if (at > 0) {
            url = t.substring(at + 5).trim();
            t = t.substring(0, at).trim();
        }
        String[] parts = t.split(">");
        Nav root = null, cur = null;
        for (String raw : parts) {
            String name = raw.trim();
            if (name.length() == 0) continue;
            Nav n = new Nav();
            n.title = name;
            if (root == null) {
                root = n;
            } else {
                cur.children.add(n);
            }
            cur = n;
        }
        if (root == null) return null;
        if (url.length() > 0 && cur != null) cur.url = url;
        return root;
    }

    // ================================================================ 动作（占位）

    /**
     * 采集一个站点的导航与首页海报墙。
     *
     * <p>下一版实现：起一个后台 WebView（不可见）打开站点的 @match 首页，
     * 注入插件里的 {@code window.__agg.home()} 让它回 JSON，
     * 壳只做「解析 + 渲染」，不碰站点 DOM —— 这样站点改版只需要改插件。
     *
     * @return 本版恒为 null（未启用）
     */
    public static List<Item> home(Context c, Site site) {
        return null;
    }

    /**
     * 拉详情页。
     *
     * <p>同上：后台 WebView + {@code window.__agg.detail(url)}。
     *
     * @return 本版恒为 null（未启用）
     */
    public static Detail detail(Context c, Site site, String url) {
        return null;
    }

    /**
     * 全局搜索：把关键词分给所有「支持搜索」的插件，各自回一批，壳合并去重。
     *
     * <p>合并规则先定死，免得下一版各人想法不一样：
     *   · 剧名归一（去空格、全角转半角、小写）后相同即视为同一条；
     *   · 同一条保留评分高的那个，来源站点合并成「多个」；
     *   · 排序按「有几个站点有」优先，再看评分。
     *
     * @return 本版恒为 null（未启用）
     */
    public static List<Item> search(Context c, String keyword) {
        return null;
    }

    /**
     * 全局搜索的去重合并（纯函数，**已实现**，下一版直接复用）。
     *
     * 之所以现在就写：这部分不依赖网络，先定契约、先有测试，
     * 免得到时候边写边改口径。
     */
    public static List<Item> merge(List<List<Item>> groups) {
        ArrayList<Item> out = new ArrayList<Item>();
        if (groups == null) return out;
        LinkedHashMap<String, Item> byKey = new LinkedHashMap<String, Item>();
        LinkedHashMap<String, Integer> hits = new LinkedHashMap<String, Integer>();
        for (List<Item> g : groups) {
            if (g == null) continue;
            for (Item it : g) {
                if (it == null || it.title == null || it.title.length() == 0) continue;
                String k = norm(it.title);
                Integer n = hits.get(k);
                hits.put(k, n == null ? 1 : n + 1);
                Item old = byKey.get(k);
                if (old == null || it.score > old.score) byKey.put(k, it);
            }
        }
        out.addAll(byKey.values());
        // 站点多的排前面，同样多按评分，都相同就保持插件给的顺序（稳定）
        final LinkedHashMap<String, Item> base = byKey;
        java.util.Collections.sort(out, new java.util.Comparator<Item>() {
            @Override public int compare(Item a, Item b) {
                String ka = norm(a.title), kb = norm(b.title);
                int na = hits.get(ka) == null ? 0 : hits.get(ka);
                int nb = hits.get(kb) == null ? 0 : hits.get(kb);
                if (na != nb) return nb - na;
                if (a.score != b.score) return a.score > b.score ? -1 : 1;
                return new ArrayList<String>(base.keySet()).indexOf(ka)
                        - new ArrayList<String>(base.keySet()).indexOf(kb);
            }
        });
        return out;
    }

    /** 剧名归一：去空白、全角转半角、大小写并到小写 */
    static String norm(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= '\uFF01' && ch <= '\uFF5E') ch = (char) (ch - 0xFEE0);
            if (Character.isWhitespace(ch)) continue;
            b.append(Character.toLowerCase(ch));
        }
        return b.toString().toLowerCase(Locale.US);
    }
}
