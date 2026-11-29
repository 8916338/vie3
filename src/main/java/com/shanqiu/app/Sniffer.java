package com.shanqiu.app;

import android.content.Context;
import android.text.TextUtils;
import android.webkit.WebView;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/**
 * 视频嗅探 + 页面内播放。
 *
 * 网页里的播放器有两种情况壳管不了：
 *   1. 播放器是第三方 iframe，全屏按钮走的是它自己的逻辑，点了没反应；
 *   2. 视频地址是动态拼出来的（HLS 的 m3u8），页面里根本没有 &lt;video src&gt;。
 *
 * 与其去猜各家播放器的全屏实现，不如把「真正的视频地址」抓出来，
 * 交给壳内置的播放器全屏播 —— 这条路对任何站点都成立。
 *
 * 抓取来源四处：
 *   · WebView 的网络请求（shouldInterceptRequest）：m3u8 / mp4 / mpd 等；
 *   · 页面 DOM：video / source 的 src、currentSrc；
 *   · performance 资源列表：blob 播放、JS 拉的播放列表也能抓到；
 *   · 页面里的 player_aaaa（苹果 CMS 系站点）：进页面就有地址，不用等播放。
 *
 * 只记地址，不改网页。列表按抓到的先后倒序，最多 40 条。
 *
 * 另有「页面内播放」（playInPage）：有些站点的视频是加密流，地址抓到了
 * 也播不了；那就别抓地址，把壳自己的播放器直接叠在网页那块视频的位置上 ——
 * 它看着还在网页原来的地方，但全屏按钮是我们自己画的了。
 */
public final class Sniffer {

    private Sniffer() {
    }

    private static final int MAX = 40;

    /** 视频类后缀（.ts 是 HLS 的分片，不单独列，否则一屏全是碎片） */
    private static final String[] EXT = {
            ".m3u8", ".mp4", ".m4v", ".webm", ".flv", ".mkv", ".mov", ".mpd", ".avi", ".3gp",
    };

    public static final class Hit {
        public String url;
        public String kind;
        public long time;
        /** 发现这条资源时所在网页的地址（来源页）；空串表示不知道 */
        public String page;
    }

    /** 抓到过的地址：key = 去掉参数的地址，value = 最近一次完整地址 */
    private static final LinkedHashMap<String, Hit> HITS = new LinkedHashMap<>();

    /**
     * 嗅探活动号：每出现一个「新的」地址 +1（已抓到过的重复请求不算）。
     * 嗅探球跟着它显隐 —— 有新活动亮一分钟，一分钟无新活动就收起。
     */
    private static volatile long epoch = 0L;

    /* ------------------------------------------------------------
     * HITS 落盘（备忘 §二：嗅探地址持久化，带时间戳）。
     * 杀掉应用记录不丢；时间戳用于面板的相对时间显示与排序。
     * ------------------------------------------------------------ */
    private static final String PREF = "sniff_hits";
    private static final String KEY = "hits";
    private static boolean loaded = false;

    private static void ensureLoaded(Context c) {
        if (loaded || c == null) return;
        loaded = true;
        try {
            android.content.SharedPreferences p =
                    c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            JSONArray arr = new JSONArray(p.getString(KEY, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.getJSONObject(i);
                Hit h = new Hit();
                h.url = o.optString("u");
                h.kind = o.optString("k", "mp4");
                h.time = o.optLong("t", 0);
                h.page = o.optString("p", "");
                if (!TextUtils.isEmpty(h.url) && !HITS.containsKey(stripQuery(h.url))) {
                    HITS.put(stripQuery(h.url), h);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void persist(Context c) {
        if (c == null) return;
        try {
            JSONArray arr = new JSONArray();
            synchronized (Sniffer.class) {
                for (Hit h : HITS.values()) {
                    org.json.JSONObject o = new org.json.JSONObject();
                    o.put("u", h.url);
                    o.put("k", h.kind);
                    o.put("t", h.time);
                    o.put("p", h.page == null ? "" : h.page);
                    arr.put(o);
                }
            }
            c.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putString(KEY, arr.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    private static Context appCtx() {
        try {
            return MainActivity.current != null ? MainActivity.current.getApplicationContext()
                    : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 当前网页地址（来源页）。
     * 只在主线程取 —— 网络线程里读 WebView 会崩，取不到就返回上次记下的。
     */
    private static volatile String lastPage = "";

    private static String currentPageUrl() {
        String p = "";
        try {
            MainActivity m = MainActivity.current;
            if (m != null) {
                // pageUrl() 内部读 WebView：放到主线程跑
                final String[] slot = new String[1];
                final java.util.concurrent.CountDownLatch latch =
                        new java.util.concurrent.CountDownLatch(1);
                m.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        try {
                            slot[0] = MainActivity.current == null
                                    ? "" : MainActivity.current.pageUrl();
                        } catch (Throwable ignored) {
                        }
                        latch.countDown();
                    }
                });
                // 最多等 80ms：宁可没有来源页，也不能卡住网络线程
                if (latch.await(80, java.util.concurrent.TimeUnit.MILLISECONDS)) p = slot[0];
            }
        } catch (Throwable ignored) {
        }
        if (!TextUtils.isEmpty(p) && !p.startsWith("http")) p = "";
        if (!TextUtils.isEmpty(p)) lastPage = p;
        return TextUtils.isEmpty(p) ? lastPage : p;
    }

    /** 网络线程往里写，主线程读，统一加锁 */
    private static synchronized void put(String url, String kind) {
        if (TextUtils.isEmpty(url)) return;
        ensureLoaded(appCtx());
        String key = stripQuery(url);
        Hit h = new Hit();
        h.url = url;
        h.kind = kind;
        h.time = System.currentTimeMillis();
        h.page = currentPageUrl();
        // 重新放一次，保证「最近出现的在最前面」；全新地址才算一次「活动」
        boolean isNew = !HITS.containsKey(key);
        HITS.remove(key);
        HITS.put(key, h);
        if (isNew) epoch++;
        while (HITS.size() > MAX) {
            String first = HITS.keySet().iterator().next();
            HITS.remove(first);
        }
        persist(appCtx());
    }

    /** 网络层回调：任何一条请求都过一遍，命中视频特征就记下来 */
    public static void note(String url) {
        if (TextUtils.isEmpty(url)) return;
        String u = url.toLowerCase(Locale.US);
        if (!(u.startsWith("http://") || u.startsWith("https://"))) return;
        for (String e : EXT) {
            int at = u.indexOf(e);
            if (at < 0) continue;
            // 后缀后面只能是结尾、? 或 #，避免 xxx.mp4.html 这种误判
            int after = at + e.length();
            if (after < u.length()) {
                char c = u.charAt(after);
                if (c != '?' && c != '#' && c != '&') continue;
            }
            put(url, e.substring(1));
            return;
        }
        // 没有扩展名但明显是 HLS 清单的也收
        if (u.contains("format=m3u8") || u.contains("type=m3u8")
                || u.contains("/hls/") || u.contains("playlist.m3u")) {
            put(url, "m3u8");
        }
    }

    /** 页面加载完后问一次 DOM + performance，补上网络层看不到的地址 */
    public static void collect(final WebView w) {
        if (w == null) return;
        final String js = "(function(){try{var out=[];"
                + "function add(u){if(u&&typeof u==='string'&&u.indexOf('http')===0&&out.indexOf(u)<0)out.push(u);}"
                // ① 播放器数据：苹果 CMS（MacCMS）系的站点会把地址写在 player_aaaa 里，
                //    encrypt 0 = 明文，1 = escape，2 = base64(escape)
                //    这一类网页从头到尾没有一个 <video>，全靠播放器脚本自己拼，
                //    网络层也只在点了播放之后才看得到 —— 这里提前拿现成的
                + "function dec(u,e){try{"
                + "if(!u)return '';"
                + "if(e==1)return unescape(u);"
                + "if(e==2)return unescape(atob(u));"
                + "return u;}catch(x){return u;}}"
                + "try{var pd=window.player_aaaa;"
                + "if(pd&&pd.url){add(dec(pd.url,pd.encrypt));add(dec(pd.url_next,pd.encrypt));}}catch(e){}"
                // ② 页面里的 video / audio
                + "var vs=document.querySelectorAll('video,audio');"
                + "for(var i=0;i<vs.length;i++){var v=vs[i];add(v.currentSrc);add(v.src);"
                + "var s=v.querySelectorAll?v.querySelectorAll('source'):[];"
                + "for(var j=0;j<s.length;j++)add(s[j].src);}"
                // ③ 加载过的资源：blob 播放、JS 拉的播放列表都在这里
                + "try{var es=performance.getEntriesByType('resource');"
                + "for(var k=0;k<es.length;k++){var n=es[k].name||'';"
                + "if(/\\.(m3u8|mp4|m4v|webm|flv|mkv|mov|mpd)(\\?|#|$)/i.test(n)||n.indexOf('format=m3u8')>0)add(n);}}catch(e){}"
                + "return JSON.stringify(out.slice(0,30));}catch(e){return '[]';}})()";
        try {
            w.evaluateJavascript(js, new android.webkit.ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    try {
                        JSONArray arr = new JSONArray(unquote(value));
                        for (int i = 0; i < arr.length(); i++) note(arr.optString(i));
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** 最近抓到的地址（新的在前）；首次调用先把落盘记录捞回来 */
    public static synchronized List<Hit> hits() {
        ensureLoaded(appCtx());
        ArrayList<Hit> out = new ArrayList<>(HITS.values());
        java.util.Collections.reverse(out);
        return out;
    }

    public static synchronized int count() {
        return HITS.size();
    }

    /** 当前嗅探活动号（新地址出现才 +1；嗅探球显隐的依据） */
    public static long activityEpoch() {
        return epoch;
    }

    public static synchronized void clear() {
        HITS.clear();
        persist(appCtx());
    }

    /** 删掉单条（嗅探面板的 🗑 按钮） */
    public static synchronized void removeHit(String url) {
        if (TextUtils.isEmpty(url)) return;
        HITS.remove(stripQuery(url));
        persist(appCtx());
    }

    // ---------------------------------------------------------- 相对时间

    /**
     * 「多久之前」：刚刚 / N 分钟前 / N 小时前 / 昨天 / 周几 / M月d日。
     * 用户要求：本周内显示星期几，上周起显示日期。
     */
    static String agoText(long t) {
        if (t <= 0) return "";
        long diff = System.currentTimeMillis() - t;
        if (diff < 0) diff = 0;
        if (diff < 60_000L) return "刚刚";
        if (diff < 3_600_000L) return (diff / 60_000L) + "分钟前";
        java.util.Calendar now = java.util.Calendar.getInstance();
        java.util.Calendar that = java.util.Calendar.getInstance();
        that.setTimeInMillis(t);
        // 按自然日算差（跨过几个午夜）
        long dayDiff = floorDay(now) - floorDay(that);
        if (dayDiff <= 0) return (diff / 3_600_000L) + "小时前";
        if (dayDiff == 1) return "昨天";
        if (dayDiff < 7) {
            String[] wk = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
            return wk[that.get(java.util.Calendar.DAY_OF_WEEK) - 1];
        }
        return (that.get(java.util.Calendar.MONTH) + 1) + "月"
                + that.get(java.util.Calendar.DAY_OF_MONTH) + "日";
    }

    /** 当天 0 点的毫秒数（算自然日差用） */
    private static long floorDay(java.util.Calendar c) {
        java.util.Calendar d = (java.util.Calendar) c.clone();
        d.set(java.util.Calendar.HOUR_OF_DAY, 0);
        d.set(java.util.Calendar.MINUTE, 0);
        d.set(java.util.Calendar.SECOND, 0);
        d.set(java.util.Calendar.MILLISECOND, 0);
        return d.getTimeInMillis();
    }

    // ------------------------------------------------------------ 面板

    /** 当前打开的嗅探面板（删除条目后关掉重建，保持原位刷新） */
    private static android.app.AlertDialog panel;

    /** 关掉当前面板重开（内容变了） */
    private static void refresh(final MainActivity a) {
        try {
            if (panel != null && panel.isShowing()) panel.dismiss();
        } catch (Throwable ignored) {
        }
        panel = null;
        a.getWindow().getDecorView().postDelayed(new Runnable() {
            @Override public void run() { show(a); }
        }, 120);
    }

    /**
     * 嗅探面板：单窗口、每行固定容器、行内操作，无二级三级对话框。
     *
     * 每行：名称缩写（带后缀）+ 副行（时长 · 分辨率 · 来源）
     *       ▶ 独立播放器播放本条 / ⬇ 下载（边下边播跑通后启用，先置灰）/
     *       ⧉ 复制链接。
     * 时长和分辨率由 MediaProbe 异步探测：先显示占位，3 秒超时拿不到就留空。
     */
    public static void show(final MainActivity a) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;
        // 打开面板前再补一次 DOM / performance，减少「刚进页面还没抓到」的空白
        collect(a.currentWeb());

        final List<Hit> list = hits();
        if (list.isEmpty()) {
            Ui.show(new android.app.AlertDialog.Builder(a)
                    .setTitle("视频嗅探")
                    .setMessage("这一页还没抓到视频地址。\n\n"
                            + "先让视频播起来（哪怕只播几秒），再回来看这里。\n"
                            + "抓不到的情况：视频走的是加密流、或者播放器把地址藏在加密脚本里。")
                    .setNegativeButton("知道了", null)
                    .create());
            return;
        }

        final android.content.Context ctx = a;
        final int pad = Ui.dp(a, 12);

        final android.widget.LinearLayout box = new android.widget.LinearLayout(a);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setPadding(pad, Ui.dp(a, 6), pad, Ui.dp(a, 6));

        // 每行的副行引用：探测完刷新文案
        final ArrayList<android.widget.TextView> metaViews = new ArrayList<>();
        final ArrayList<String> urls = new ArrayList<>();

        for (int i = 0; i < list.size(); i++) {
            final Hit h = list.get(i);
            box.addView(sniffRow(a, h, metaViews, urls, list));
        }

        // 底部：删除全部
        android.widget.LinearLayout foot = new android.widget.LinearLayout(a);
        foot.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        foot.setGravity(android.view.Gravity.CENTER);
        foot.setPadding(0, Ui.dp(a, 8), 0, Ui.dp(a, 4));
        android.widget.TextView clearAll = new android.widget.TextView(a);
        clearAll.setText("删除全部");
        clearAll.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f);
        clearAll.setTextColor(0xFFD23B3B);
        clearAll.setPadding(Ui.dp(a, 16), Ui.dp(a, 6), Ui.dp(a, 16), Ui.dp(a, 6));
        android.graphics.drawable.GradientDrawable cd = new android.graphics.drawable.GradientDrawable();
        cd.setColor(0x14D23B3B);
        cd.setCornerRadius(Ui.dp(a, 10));
        clearAll.setBackground(cd);
        clearAll.setOnClickListener(new android.view.View.OnClickListener() {
            @Override public void onClick(android.view.View v) {
                Sniffer.clear();
                Ui.toast(a, "已删除全部嗅探条目");
                refresh(a);
            }
        });
        foot.addView(clearAll);
        box.addView(foot);

        final android.widget.ScrollView sv = new android.widget.ScrollView(a);
        sv.setVerticalScrollBarEnabled(true);
        sv.addView(box, new android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));

        android.app.AlertDialog d = new android.app.AlertDialog.Builder(a)
                .setTitle("视频嗅探 · " + list.size() + " 个地址")
                .setView(sv)
                .setNegativeButton("关闭", null)
                .setPositiveButton("重新嗅探", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dlg, int w) {
                        collect(a.currentWeb());
                        a.getWindow().getDecorView().postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                show(a);
                            }
                        }, 350);
                    }
                })
                .create();
        panel = d;
        Ui.show(d);

        // 对每条地址起异步探测，起一个轻量轮询把结果刷进第二行（全部完成即停）
        for (String u : urls) MediaProbe.probe(u);
        // 网页窗口自己送来的时长/分辨率（比网络探测快，也不用再请求一次）
        collectMeta(a.currentWeb());
        final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
        final Runnable[] poll = new Runnable[1];
        poll[0] = new Runnable() {
            @Override
            public void run() {
                boolean all = true;
                for (int i = 0; i < urls.size() && i < metaViews.size(); i++) {
                    String u = urls.get(i);
                    MediaProbe.Meta m = MediaProbe.get(u);
                    boolean done = m != null && m.done;
                    if (!done) all = false;
                    long sec = m == null ? 0 : m.seconds;
                    int w = m == null ? 0 : m.width;
                    int hh = m == null ? 0 : m.height;
                    // 探测没拿到的，用网页里 video 自己报的
                    PageMeta pm = pageMetaOf(u);
                    if (sec <= 0 && pm != null) sec = pm.seconds;
                    if (w <= 0 && pm != null) { w = pm.width; hh = pm.height; }
                    String line = metaLine(i < list.size() ? list.get(i).time : 0, sec, w, hh);
                    android.widget.TextView tv = metaViews.get(i);
                    if (!line.equals(tv.getText().toString())) tv.setText(line);
                }
                // 相对时间会自己走（「刚刚」→「1分钟前」），面板开着就一直刷
                if (a.getWindow() != null && !a.isFinishing()) {
                    ui.postDelayed(poll[0], all ? 3000 : 500);
                }
            }
        };
        ui.postDelayed(poll[0], 300);
    }

    /**
     * 第二行文案：相对时间 → 播放时长 → 分辨率（用户定稿的顺序）。
     * 拿不到的项直接不占位，不留「--」这种噪音。
     */
    static String metaLine(long hitTime, long seconds, int w, int h) {
        StringBuilder b = new StringBuilder();
        String ago = agoText(hitTime);
        if (ago.length() > 0) b.append(ago);
        if (seconds > 0) {
            if (b.length() > 0) b.append(" · ");
            b.append(fmtDur(seconds));
        }
        if (w > 0 && h > 0) {
            if (b.length() > 0) b.append(" · ");
            b.append(w).append("×").append(h);
        }
        return b.length() == 0 ? "—" : b.toString();
    }

    /** 秒 → 12:34 / 1:02:03 */
    static String fmtDur(long sec) {
        if (sec <= 0) return "";
        long h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        if (h > 0) return h + ":" + two(m) + ":" + two(s);
        return m + ":" + two(s);
    }

    private static String two(long v) {
        return v < 10 ? "0" + v : String.valueOf(v);
    }

    // ---------------------------------------------------- 网页窗口里的时长/分辨率

    /** 网页里 video 自己报的一组数 */
    static final class PageMeta {
        long seconds;
        int width, height;
    }

    /** 按「地址去 query」索引，面板第二行查它 */
    private static final java.util.HashMap<String, PageMeta> PAGE_META =
            new java.util.HashMap<String, PageMeta>();

    static synchronized PageMeta pageMetaOf(String url) {
        if (TextUtils.isEmpty(url)) return null;
        return PAGE_META.get(stripQuery(url));
    }

    static synchronized void putPageMeta(String url, PageMeta m) {
        if (TextUtils.isEmpty(url) || m == null) return;
        PAGE_META.put(stripQuery(url), m);
        if (PAGE_META.size() > 200) PAGE_META.clear();   // 别无限涨
    }

    /**
     * 让网页把它自己知道的「时长 / 分辨率」交上来。
     *
     * 为什么不靠网络探测：MSE/blob 流的地址壳根本拿不到，探测也就无从谈起；
     * 而 video 元素上的 duration / videoWidth / videoHeight 是**现成的**，
     * 一个 IPC 就回来了，还比 Range 探 mp4 头快得多。
     */
    static void collectMeta(final android.webkit.WebView w) {
        if (w == null) return;
        final String js = "(function(){try{var out=[],vs=document.querySelectorAll('video');"
                + "for(var i=0;i<vs.length;i++){var v=vs[i];"
                + "var u=v.currentSrc||v.src||'';"
                + "if(!u){var so=v.querySelector&&v.querySelector('source');if(so)u=so.src||'';}"
                + "var d=v.duration;if(!d||!isFinite(d))d=0;"
                + "out.push({u:u,d:d,w:v.videoWidth||0,h:v.videoHeight||0});}"
                + "return JSON.stringify(out);}catch(e){return '[]';}})()";
        try {
            w.evaluateJavascript(js, new android.webkit.ValueCallback<String>() {
                @Override public void onReceiveValue(String value) {
                    try {
                        JSONArray arr = new JSONArray(unquote(value));
                        for (int i = 0; i < arr.length(); i++) {
                            org.json.JSONObject o = arr.optJSONObject(i);
                            if (o == null) continue;
                            String u = o.optString("u");
                            if (TextUtils.isEmpty(u)) continue;
                            PageMeta m = new PageMeta();
                            m.seconds = (long) o.optDouble("d", 0);
                            m.width = o.optInt("w", 0);
                            m.height = o.optInt("h", 0);
                            putPageMeta(u, m);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** 从地址猜 kind（探测结果里没有 kind，用 HITS 里的反查不到就按后缀猜） */
    private static String kindOf(String url, List<Hit> list) {
        String u = stripQuery(url).toLowerCase();
        if (u.endsWith(".m3u8") || u.contains(".m3u8")) return "M3U8";
        if (u.endsWith(".mp4")) return "MP4";
        if (u.endsWith(".mpd")) return "MPD";
        if (u.endsWith(".flv")) return "FLV";
        for (Hit h : list) {
            if (h.url.equals(url)) return h.kind.toUpperCase(Locale.US);
        }
        return "视频";
    }

    /**
     * 一条卡片：固定三行 + 按钮行（用户定稿）。
     *
     *   第一行：名称(省略)                      🔗来源页
     *   第二行：相对时间 · 播放时长 · 分辨率
     *   第三行：⬇下载(含入队)  ▶播放  ⧉复制  🗑
     */
    private static android.view.View sniffRow(final MainActivity a, final Hit h,
                                              final ArrayList<android.widget.TextView> metaViews,
                                              final ArrayList<String> urls,
                                              final List<Hit> list) {
        int pad = Ui.dp(a, 6);

        android.widget.LinearLayout card = new android.widget.LinearLayout(a);
        card.setOrientation(android.widget.LinearLayout.VERTICAL);
        card.setPadding(pad, Ui.dp(a, 8), pad, pad);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0x0DFFFFFF);
        bg.setCornerRadius(Ui.dp(a, 10));
        card.setBackground(bg);
        android.widget.LinearLayout.LayoutParams cardLp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = pad;
        card.setLayoutParams(cardLp);

        // ---- 第一行：名称 · 来源 ----
        android.widget.LinearLayout r1 = new android.widget.LinearLayout(a);
        r1.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        r1.setGravity(android.view.Gravity.CENTER_VERTICAL);

        android.widget.TextView t = new android.widget.TextView(a);
        t.setText(abbrevName(h));
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f);
        t.setTextColor(Shell.of(a).text);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        r1.addView(t, new android.widget.LinearLayout.LayoutParams(
                0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 来源页：第一行右侧（用户定稿：第一行 = 名称 + 来源）
        final String page = h.page == null ? "" : h.page;
        if (page.length() > 0) {
            android.widget.TextView link = new android.widget.TextView(a);
            link.setText("🔗 " + abbrevUrl(page));
            link.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10.5f);
            link.setTextColor(0xFF4C8DFF);
            link.setSingleLine(true);
            link.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            link.setPadding(Ui.dp(a, 8), Ui.dp(a, 1), Ui.dp(a, 2), Ui.dp(a, 1));
            android.widget.LinearLayout.LayoutParams llp =
                    new android.widget.LinearLayout.LayoutParams(
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.leftMargin = Ui.dp(a, 8);
            // 来源页占位有限：短域名优先，满了让名称先缩
            llp.width = Math.min(Ui.dp(a, 150), android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            link.setOnClickListener(new android.view.View.OnClickListener() {
                @Override public void onClick(android.view.View v) {
                    a.openInside(page);
                }
            });
            r1.addView(link, llp);
        }
        card.addView(r1);

        // ---- 第二行：相对时间 · 时长 · 分辨率（用户定稿的顺序） ----
        android.widget.LinearLayout r2 = new android.widget.LinearLayout(a);
        r2.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        r2.setGravity(android.view.Gravity.CENTER_VERTICAL);
        android.widget.LinearLayout.LayoutParams r2lp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.topMargin = Ui.dp(a, 3);
        card.addView(r2, r2lp);

        // 时间/时长/分辨率合成一条：网页里拿到的和探测到的谁先到填谁
        final android.widget.TextView meta = new android.widget.TextView(a);
        meta.setText("…");
        meta.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f);
        meta.setTextColor(Shell.of(a).sub);
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        r2.addView(meta, new android.widget.LinearLayout.LayoutParams(
                0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        metaViews.add(meta);
        urls.add(h.url);

        // ---- 按钮行 ----
        android.widget.LinearLayout r3 = new android.widget.LinearLayout(a);
        r3.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        r3.setGravity(android.view.Gravity.END);
        android.widget.LinearLayout.LayoutParams r3lp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        r3lp.topMargin = Ui.dp(a, 6);
        card.addView(r3, r3lp);

        // 用户定稿：两个出口指向同一个功能 ——
        // 「下载」默认加入队列，「列队」默认开始下载，所以只需要一颗按钮。
        // 内存流（blob / MSE）壳拉不到字节，这颗按钮就不给，改提示；播放不受影响。
        if (storable(h.url)) {
            r3.addView(sniffBtn(a, "⬇ 下载", 0xFF2B8B3D, false, new Runnable() {
                @Override public void run() {
                    downloadExternal(a, h);
                }
            }));
        } else {
            android.widget.TextView dis = new android.widget.TextView(a);
            dis.setText("内存流 · 不可下载");
            dis.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10.5f);
            dis.setTextColor(Shell.of(a).sub);
            dis.setPadding(Ui.dp(a, 4), 0, Ui.dp(a, 2), 0);
            r3.addView(dis);
        }
        // ▶ 只播这一条：不缓存、不入列表（用户定稿）
        r3.addView(sniffBtn(a, "▶", 0xFF2B5FD9, false, new Runnable() {
            @Override public void run() {
                playOne(a, h.url, nameOf(h));
            }
        }));
        // ⧉ 复制
        r3.addView(sniffBtn(a, "⧉", 0x33888888, true, new Runnable() {
            @Override public void run() {
                Route.copyText(a, h.url);
            }
        }));
        // 🗑 删除本条
        r3.addView(sniffBtn(a, "🗑", 0x33D23B3B, true, new Runnable() {
            @Override public void run() {
                removeHit(h.url);
                refresh(a);
            }
        }));
        return card;
    }

    /**
     * 这条地址能不能自己存下来。
     *
     * blob:/data:/mediasource: 是播放器在内存里拼出来的流，壳拿到字符串也拉不到字节 ——
     * 面板上就不给「下载」，免得点了以后干等。
     */
    static boolean storable(String url) {
        if (url == null || url.length() == 0) return false;
        String u = url.toLowerCase(Locale.US);
        return u.startsWith("http://") || u.startsWith("https://");
    }

    /** 卡片按钮；ghost=true 时是半透明次级按钮（复制/删除），否则是实心主按钮 */
    private static android.widget.TextView sniffBtn(MainActivity a, String glyph, int bg,
                                                    boolean ghost, final Runnable act) {
        android.widget.TextView b = new android.widget.TextView(a);
        b.setText(glyph);
        b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f);
        b.setTextColor(ghost ? Shell.of(a).text : 0xFFFFFFFF);
        b.setGravity(android.view.Gravity.CENTER);
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(Ui.dp(a, 9));
        b.setBackground(d);
        b.setPadding(Ui.dp(a, 11), Ui.dp(a, 6), Ui.dp(a, 11), Ui.dp(a, 6));
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(a, 5);
        if (act != null) {
            b.setOnClickListener(new android.view.View.OnClickListener() {
                @Override
                public void onClick(android.view.View v) {
                    act.run();
                }
            });
        } else {
            b.setClickable(false);
            b.setFocusable(false);
        }
        b.setLayoutParams(lp);
        return b;
    }

    /** 来源页缩写：域名 + 路径尾段，太长中间省略 */
    private static String abbrevUrl(String url) {
        try {
            String u = url;
            int q = u.indexOf('?');
            if (q > 0) u = u.substring(0, q);
            u = u.replace("https://", "").replace("http://", "");
            if (u.length() <= 28) return u;
            return u.substring(0, 14) + "…" + u.substring(u.length() - 11);
        } catch (Throwable t) {
            return "来源页";
        }
    }

    /**
     * 只播这一条：不进播放列表、不缓存（用户定稿）。
     * 与 playStandalone 的区别就在这——那个会整份入队。
     */
    public static void playOne(final MainActivity a, final String url, final String title) {
        if (a == null || TextUtils.isEmpty(url)) return;
        PlayerActivity.play(a, url, title == null ? "" : title);
    }

    /** 名称缩写：URL 末段去参数、保后缀，超长中间省略 */
    private static String abbrevName(Hit h) {
        String name = nameOf(h);
        if (name.length() <= 36) return name;
        int dot = name.lastIndexOf('.');
        String ext = dot > 0 ? name.substring(dot) : "";
        String base = dot > 0 ? name.substring(0, dot) : name;
        int keep = Math.max(4, 32 - ext.length());
        return base.substring(0, keep) + "…" + ext;
    }

    private static String nameOf(Hit h) {
        try {
            String p = h.url;
            int cut = p.indexOf('?');
            if (cut > 0) p = p.substring(0, cut);
            int slash = p.lastIndexOf('/');
            String name = slash >= 0 ? p.substring(slash + 1) : p;
            return TextUtils.isEmpty(name) ? h.kind.toUpperCase(Locale.US) : name;
        } catch (Throwable t) {
            return h.kind;
        }
    }

    private static String hostOf(String url) {
        try {
            android.net.Uri u = android.net.Uri.parse(url);
            String h = u.getHost();
            return TextUtils.isEmpty(h) ? "" : h;
        } catch (Throwable t) {
            return "";
        }
    }

    private static String stripQuery(String url) {
        int q = url.indexOf('?');
        return q > 0 ? url.substring(0, q) : url;
    }

    // ------------------------------------------------------------ 稍后看

    /** 稍后看队列：壳的 SharedPreferences 持久化，与插件无关 */
    private static final String LATER_PREFS = "watchlater";
    private static final String LATER_KEY = "urls";
    private static final int LATER_MAX = 50;

    private static void addLater(MainActivity a, String url) {
        try {
            android.content.SharedPreferences p =
                    a.getSharedPreferences(LATER_PREFS, Context.MODE_PRIVATE);
            org.json.JSONArray arr = new org.json.JSONArray(
                    TextUtils.isEmpty(p.getString(LATER_KEY, "")) ? "[]" : p.getString(LATER_KEY, "[]"));
            // 去重：先移掉旧的再插到最前
            for (int i = arr.length() - 1; i >= 0; i--) {
                if (url.equals(arr.optString(i))) arr.remove(i);
            }
            org.json.JSONArray out = new org.json.JSONArray();
            out.put(url);
            for (int i = 0; i < arr.length() && out.length() < LATER_MAX; i++) out.put(arr.get(i));
            p.edit().putString(LATER_KEY, out.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 稍后看队列（新的在前），供菜单/面板读取 */
    public static List<String> laterList(MainActivity a) {
        List<String> out = new ArrayList<>();
        try {
            android.content.SharedPreferences p =
                    a.getSharedPreferences(LATER_PREFS, Context.MODE_PRIVATE);
            org.json.JSONArray arr = new org.json.JSONArray(p.getString(LATER_KEY, "[]"));
            for (int i = 0; i < arr.length(); i++) out.add(arr.optString(i));
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static void removeLater(MainActivity a, int index) {
        try {
            android.content.SharedPreferences p =
                    a.getSharedPreferences(LATER_PREFS, Context.MODE_PRIVATE);
            org.json.JSONArray arr = new org.json.JSONArray(p.getString(LATER_KEY, "[]"));
            if (index < 0 || index >= arr.length()) return;
            arr.remove(index);
            p.edit().putString(LATER_KEY, arr.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 一键在网页里看

    /** 页面上有没有视频（有才让点，没有就直说） */
    public static void watch(final MainActivity a) {
        if (a == null) return;
        final WebView w = a.currentWeb();
        if (w == null) {
            Ui.toast(a, "页面还没准备好");
            return;
        }

        // ① 已经抓到地址了：直接用，不必再问页面
        List<Hit> hits = hits();
        if (!hits.isEmpty()) {
            Hit h = hits.get(0);
            playInPage(a, h.url, nameOf(h));
            return;
        }

        // ② 没抓到：问页面里有没有 video，有的话就地接管它的地址
        String js = "(function(){try{"
                + "var v=document.querySelector('video');"
                + "if(!v)return 'none';"
                + "var s=v.currentSrc||v.src||'';"
                + "if(!s){var so=v.querySelector('source');if(so)s=so.src||'';}"
                + "return s||'blank';}catch(e){return 'none';}})()";
        try {
            w.evaluateJavascript(js, new android.webkit.ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    String v = unquote(value);
                    if ("none".equals(v) || TextUtils.isEmpty(v)) {
                        Ui.show(new android.app.AlertDialog.Builder(a)
                                .setTitle("这一页没找到视频")
                                .setMessage("先把视频播起来（哪怕只播几秒），再从菜单里点"
                                        + "「视频嗅探」选地址播放。\n\n"
                                        + "有些站点的播放器藏在 iframe 里，"
                                        + "长按那个播放区域、在浏览器里打开它再试。")
                                .setNegativeButton("知道了", null)
                                .create());
                        return;
                    }
                    if ("blank".equals(v)) {
                        Ui.toast(a, "视频还在加载，先让画面出来再点");
                        return;
                    }
                    playInPage(a, v, "网页视频");
                }
            });
        } catch (Throwable t) {
            Ui.toast(a, "这一页没法接管播放");
        }
    }

    /**
     * 「⬇ 下载」唯一出口（1.0.29 定稿）：链接交给外部应用下载。
     *
     * 本应用不再自建缓存、不再落盘分片、也不写下载记录 —— 嗅探只负责把
     * 真正的媒体地址找出来，具体怎么下由用户装的下载工具决定（IDM、ADM、
     * 浏览器自带下载器都行）。选不到应用就把链接复制到剪贴板，不让人白点。
     */
    private static void downloadExternal(final MainActivity a, final Hit h) {
        if (a == null || h == null || TextUtils.isEmpty(h.url)) return;
        try {
            android.content.Intent i = new android.content.Intent(
                    android.content.Intent.ACTION_VIEW, android.net.Uri.parse(h.url));
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            AppPicker.show(a, i, "交给外部应用下载");
        } catch (Throwable t) {
            Route.copyText(a, h.url);
            Ui.toast(a, "没有可用的下载应用，链接已复制");
        }
    }

    /** 用独立播放器播：把整份嗅探列表塞进播放队列，当前这条排到队首 */
    public static void playStandalone(final MainActivity a, final String url, final String title) {
        if (a == null || TextUtils.isEmpty(url)) return;
        // 先列队缓存：整份列表进队列，当前点的这条设为起点
        final java.util.List<Hit> all = hits();
        java.util.ArrayList<PlayerActivity.Item> q = new java.util.ArrayList<PlayerActivity.Item>();
        int start = 0;
        for (int i = 0; i < all.size(); i++) {
            Hit h = all.get(i);
            q.add(new PlayerActivity.Item(h.url, nameOf(h)));
            if (h.url.equals(url)) start = i;
        }
        if (q.isEmpty()) q.add(new PlayerActivity.Item(url, title));
        PlayerActivity.setQueue(q, start);
        // 兜底旗标：handoff 回调一旦执行过就不再走超时直开
        final boolean[] handed = new boolean[1];
        a.handoffToShellPlayer(new MainActivity.Handoff() {
            @Override
            public void onHandoff(String webUrl, long webPosMs) {
                handed[0] = true;
                PlayerActivity.play(a, url, title, webPosMs, webUrl);
            }
        });
        // 保险丝：个别页面 evaluateJavascript 回调迟迟不来（WebView 忙/被暂停），
        // 900ms 后还没交接就放弃接力直接开播 —— 点了 ▶ 必须有反应。
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                new Runnable() {
                    @Override public void run() {
                        if (!handed[0]
                                && a != null && !a.isFinishing() && !a.isDestroyed()) {
                            PlayerActivity.play(a, url, title, 0, null);
                        }
                    }
                }, 900);
    }

    // ------------------------------------------------------------ 页面内播放

    /** 当前被接管播放的 WebView（换页 / 切窗口时收回） */
    private static final java.util.WeakHashMap<WebView, Boolean> BOUND =
            new java.util.WeakHashMap<>();

    /**
     * 把网页里的视频接管过来：量出那块 video 的屏幕坐标，
     * 让壳把自己的播放器叠在同一个位置上。
     *
     * 为什么不能靠网页自己全屏：全屏权限归浏览器宿主，网页只能「请求」，
     * WebView 又默认不理会这个请求（第三方 iframe 更是完全不认）——
     * 所以干脆不请求，我们自己就是宿主。
     *
     * 实现上不在页面里插任何节点，只量坐标。少动 DOM 就少一半出错的机会
     * （站点一刷新、一改样式，插进去的节点就错位了）。
     */
    public static void playInPage(final MainActivity a, final String url, final String title) {
        if (a == null || TextUtils.isEmpty(url)) return;
        final WebView w = a.currentWeb();
        if (w == null) {
            Ui.toast(a, "页面还没准备好");
            return;
        }
        // 先让网页那路停下来并把进度带出来，再量位置。
        // 顺序不能反：先量后停的话，暂停那一下可能触发站点改布局（有些站会
        // 在暂停时弹出推荐浮层），量到的坐标就偏了。
        a.handoffToShellPlayer(new MainActivity.Handoff() {
            @Override
            public void onHandoff(final String webUrl, final long webPosMs) {
                // 宁可量到别的东西也别量不到 —— 短视频站点常常整页找不出一个 <video>
                // （播放器全在 iframe 里），所以退路一路铺到「整屏」。
                String js = "(function(){"
                        + "function box(el){try{var b=el.getBoundingClientRect();"
                        + "if(b&&b.width>=40&&b.height>=40)return b;}catch(e){}return null;}"
                        + "function byTag(t){try{var a=document.querySelectorAll(t);"
                        + "for(var i=0;i<a.length;i++){var b=box(a[i]);if(b)return b;}}catch(e){}return null;}"
                        + "var r=byTag('video')||byTag('iframe')||byTag('canvas');"
                        + "if(!r)return 'full';"
                        + "return JSON.stringify([Math.round(Math.max(0,r.left)),"
                        + "Math.round(Math.max(0,r.top)),Math.round(r.width),Math.round(r.height)]);"
                        + "})()";
                try {
                    w.evaluateJavascript(js, new android.webkit.ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String value) {
                            String v = unquote(value);
                            // 页面里量不到视频位置：铺满整个可用区域（0,0 当作左上角，
                            // 播放器那边会按根布局的尺寸夹一次）
                            int[] rect = "full".equals(v) ? new int[]{0, 0, 0, 0} : parseRect(v);
                            if (rect == null) {
                                // 没有画布可叠：用独立播放器，进度一样接上
                                PlayerActivity.play(a, url, title, webPosMs, webUrl);
                                return;
                            }
                            BOUND.put(w, Boolean.TRUE);
                            PlayerActivity.embed(a, url, title, rect, webPosMs, webUrl);
                        }
                    });
                } catch (Throwable t) {
                    PlayerActivity.play(a, url, title, webPosMs, webUrl);
                }
            }
        });
    }

    /** 收回：只清状态，页面上本来就没留东西 */
    public static void unembed(WebView w) {
        if (w == null) return;
        BOUND.remove(w);
    }

    /** 这个 WebView 当前是否被接管在播放 */
    public static boolean isEmbedded(WebView w) {
        return w != null && BOUND.containsKey(w);
    }

    /** evaluateJavascript 回来的是带引号的 JSON 字符串，拆两层 */
    private static String unquote(String v) {
        if (v == null) return "";
        String s = v.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1)
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\")
                    .replace("\\/", "/");
        }
        return s;
    }

    private static int[] parseRect(String json) {
        if (TextUtils.isEmpty(json) || "none".equals(json)) return null;
        try {
            JSONArray arr = new JSONArray(json);
            if (arr.length() < 4) return null;
            return new int[]{arr.getInt(0), arr.getInt(1), arr.getInt(2), arr.getInt(3)};
        } catch (Throwable t) {
            return null;
        }
    }
}
