package com.shanqiu.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * 网页拦截（「更多 → 网页拦截」里的开关，Prefs.guard）。
 *
 * 核心约定：开关打开后，只拦「网页自己发起」的跳转和弹窗；用户亲手点的
 * 链接一律直接放行，只记进「你点过的链接」（误触了能一键拉黑），不打扰。
 *
 * 每次事件只有四种走向：
 *
 *   站点在白名单   → 直接执行，底部按钮浮出 5 秒标语「已按白名单放行 · a.com」
 *   站点在黑名单   → 直接丢弃，底部按钮浮出 5 秒标语「已按黑名单拦截 · a.com」
 *   不在名单 + 用户点的  → 直接放行并记账，不弹框、不显按钮
 *   不在名单 + 自动发生的 → 进待处理队列，底部按钮常驻「待处理 N 条」
 *
 * 底部按钮只在「真有事」的时候出现：有待处理项、或正在等用户处理说明时
 * 常驻；白名单 / 黑名单 / 临时决策 / 阅读模式命中，只闪 5 秒标语就收起来。
 * 临时放行、临时拦截、阅读模式的开关都在「悬浮球 → 拦截管理」里，
 * 不靠这颗按钮当常驻入口 —— 它挂在网页底部，常驻就是挡视线。
 *
 * 「是不是用户点的」决定放不放行：用户点的直接过，网页自己跳的才等用户决定。
 */
public final class NavGuard {

    // ------------------------------------------------------------ 数据结构

    /** 一条被拦下的跳转或弹窗 */
    public static final class Item {
        public final String url;
        /** true = JS 弹窗（内容存的是弹窗文案）；false = 页面跳转 */
        public final boolean popup;
        /** 站点主机名：弹窗是来源站点，跳转是目标站点 */
        public final String host;
        public final long at;

        Item(String url, boolean popup, String host) {
            this.url = url;
            this.popup = popup;
            String h = GuardLists.normalize(host);
            this.host = TextUtils.isEmpty(h) ? UNKNOWN_HOST : h;
            this.at = System.currentTimeMillis();
        }
    }

    /** 一条处理记录（「最近处理」里显示，点开可以把站点加进 / 移出名单） */
    public static final class Rec {
        public final String host;
        public final boolean popup;
        /** true = 白/黑名单自动处理；false = 用户手动决定 */
        public final boolean auto;
        public final boolean allowed;
        /** 来源文案：白名单 / 黑名单 / 临时 / 手动 / 点击 */
        public final String mode;
        public final String detail;
        public final long at;

        Rec(String host, boolean popup, boolean auto, boolean allowed, String mode, String detail) {
            this.host = GuardLists.normalize(host);
            this.popup = popup;
            this.auto = auto;
            this.allowed = allowed;
            this.mode = mode;
            this.detail = detail == null ? "" : detail;
            this.at = System.currentTimeMillis();
        }
    }

    /** 拿不到站点名时的占位（about:blank / data: 这类） */
    static final String UNKNOWN_HOST = "未知站点";

    /** 待处理队列（包内可见：GuardLists 决策完要摘条目） */
    static final ArrayList<Item> QUEUE = new ArrayList<>();

    /** 最近处理：自动（白/黑名单命中）、手动决定、用户亲手点的链接，各留 5 条 */
    private static final int HIST_MAX = 5;
    static final ArrayDeque<Rec> AUTO_HIST = new ArrayDeque<>();
    static final ArrayDeque<Rec> MANUAL_HIST = new ArrayDeque<>();
    /** 用户点开过的链接（没被拦、直接加载的）。误触隐藏块就靠这里一键加黑 */
    static final ArrayDeque<Rec> CLICK_HIST = new ArrayDeque<>();

    /** 三选一互锁状态机：逐条问 / 拦截全部 / 放行全部 / 阅读模式（共用一套，永远最多一个生效） */
    public static final int TEMP_NONE = 0;
    public static final int TEMP_BLOCK = 1;
    public static final int TEMP_ALLOW = 2;
    public static final int TEMP_READ = 3;
    private static volatile int tempMode = TEMP_NONE;

    /** 当前生效档（拦截全部 / 放行全部 / 阅读模式之一，或 NONE 逐条问） */
    public static int mode() {
        return tempMode;
    }

    private static final int MAX_PENDING = 12;
    /** 点击后多少毫秒内的跳转算「用户点的」——拦截全部下据此放行用户点击，别和阅读模式一样 */
    private static final long TOUCH_WINDOW_MS = 400;
    /** 白/黑名单自动处理时，底部标语停留时长 */
    private static final long FLASH_MS = 5000;

    private static volatile long lastTouchAt;
    /** 正在弹「要打开这个链接吗」的框，避免连跳叠出好几层 */
    private static boolean asking;

    /** 底部那颗胶囊按钮（挂在 MainActivity 的根布局上） */
    private static TextView pill;

    /** 5 秒临时标语（白/黑名单命中、阅读模式拦截） */
    private static String flashText;
    /** 最近一条标语，说明弹窗关掉后要补放一遍 */
    private static String lastFlash;
    private static long flashUntil;
    private static int flashSeq;

    /** 用户主动在面板里把按钮藏了（下一次有事自动冒出来） */
    private static boolean hiddenByUser;

    private NavGuard() {
    }

    // ------------------------------------------------------------ 开关

    public static boolean on(Context c) {
        return c != null && Prefs.guard(c);
    }

    // ------------------------------------------------------------ 拦截点

    /** 用户手指碰到网页（ACTION_DOWN）时记一笔，只用于「当场问 / 排队问」的分流 */
    public static void noteTouch() {
        lastTouchAt = System.currentTimeMillis();
    }

    /** 这次跳转是不是刚被用户点出来的（只用来分「当场问」还是「排队问」） */
    public static boolean userTouched() {
        return System.currentTimeMillis() - lastTouchAt < TOUCH_WINDOW_MS;
    }

    /**
     * 页面跳转拦截点（MainActivity.handleUrl 里调用）。
     * 返回 true = 这次跳转被拦下了，调用方不要再加载它。
     */
    public static boolean maybeHold(MainActivity a, String url) {
        if (a == null || TextUtils.isEmpty(url)) return false;
        if (!on(a)) return false;
        // 壳自己的虚拟地址和特殊协议不拦
        if (url.startsWith("hjk://") || Route.isSpecial(url)) return false;
        // 只拦 http / https
        if (!Route.isHttp(url)) return false;
        // 内置页面之间随便跳，不拦
        if (Site.HOST.equals(Route.hostOf(url))) return false;

        String host = GuardLists.normalize(Route.hostOf(url));

        // 1. 三选一互锁档最优先：用户自己按下的开关，对所有站点一视同仁
        if (tempMode == TEMP_ALLOW) {
            noteAutoRec(host, false, true, "放行全部", url);
            flash(a, "放行全部 · " + shortHost(host));
            return false;
        }
        if (tempMode == TEMP_BLOCK) {
            // 拦截全部只丢「网页自己发起」的跳转；用户刚碰过屏（400ms 内）说明
            // 这一跳是他亲手点的链接，必须放行——否则就等同阅读模式，连正常
            // 点链接都点不动了。放行的同时记进「你点过的链接」，误触还能找回拉黑。
            if (userTouched()) {
                noteUserClickRec(host, url);
                return false;
            }
            noteAutoRec(host, false, false, "拦截全部", url);
            flash(a, "拦截全部 · " + shortHost(host));
            return true;
        }

        // 2. 用户亲手维护的名单：直接执行，只在底部按钮上留 5 秒标语
        String d = GuardLists.decision(a, host);
        if (GuardLists.ALLOW.equals(d)) {
            noteAutoRec(host, false, true, "白名单", url);
            flash(a, "已按白名单放行 · " + shortHost(host));
            return false;
        }
        if (GuardLists.BLOCK.equals(d)) {
            noteAutoRec(host, false, false, "黑名单", url);
            flash(a, "已按黑名单拦截 · " + shortHost(host));
            return true;
        }

        // 3. 没名单：用户亲手点开的直接放行（记进「你点过的链接」，
        //    误触了还能在底部按钮的「最近处理」里一键拉黑）；网页自己跳的才拦下排队
        if (userTouched()) {
            noteUserClickRec(host, url);
            return false;
        }
        hold(a, new Item(url, false, host));
        return true;
    }

    /**
     * JS 弹窗拦截点（WebChromeClient.onJsAlert 里调用）。
     * 返回 true = 这次别走默认弹窗（拦下 / 丢弃了）。
     *
     * 弹窗一律进队列：它没有「用户点的」这种来源可判断，
     * 与其猜，不如统一排队等用户点开看。
     */
    public static boolean holdPopup(MainActivity a, String pageUrl, String message) {
        if (a == null || TextUtils.isEmpty(message)) return false;
        if (!on(a)) return false;
        // 内置页面的弹窗是自己人，不拦
        if (!TextUtils.isEmpty(pageUrl) && pageUrl.startsWith(Site.ORIGIN)) return false;

        String host = GuardLists.normalize(Route.hostOf(pageUrl));

        if (tempMode == TEMP_ALLOW) {
            noteAutoRec(host, true, true, "放行全部", message);
            flash(a, "放行全部 · 弹窗 · " + shortHost(host));
            return false;
        }
        if (tempMode == TEMP_BLOCK) {
            noteAutoRec(host, true, false, "拦截全部", message);
            flash(a, "拦截全部 · 弹窗 · " + shortHost(host));
            return true;
        }

        String d = GuardLists.decision(a, host);
        if (GuardLists.ALLOW.equals(d)) {
            noteAutoRec(host, true, true, "白名单", message);
            flash(a, "白名单放行弹窗 · " + shortHost(host));
            return false;
        }
        if (GuardLists.BLOCK.equals(d)) {
            noteAutoRec(host, true, false, "黑名单", message);
            flash(a, "黑名单拦截弹窗 · " + shortHost(host));
            return true;
        }

        hold(a, new Item(message, true, host));
        return true;
    }

    /**
     * 拦下一条（网页自己发起的跳转 / JS 弹窗）。
     * 入队让胶囊常驻「待处理」，同时当场弹出决策框 —— 按钮和对话框同时出现，
     * 用户随手点「放行 / 拦截」就行；关掉对话框还有胶囊兜底。
     * 第一次用时先把「底部这颗按钮」讲清楚，讲完才入队。
     */
    private static void hold(final MainActivity a, final Item it) {
        if (needIntro(a)) {
            showIntro(a, new Runnable() {
                @Override
                public void run() {
                    enqueue(a, it);
                    askPending(a, it);
                }
            });
            return;
        }
        enqueue(a, it);
        askPending(a, it);
    }

    private static void enqueue(MainActivity a, Item it) {
        // 去重：同一条反复触发只留最新一份，挪到队尾
        for (int i = 0; i < QUEUE.size(); i++) {
            Item p = QUEUE.get(i);
            if (p.popup == it.popup && p.url.equals(it.url)) {
                QUEUE.remove(i);
                break;
            }
        }
        QUEUE.add(it);
        while (QUEUE.size() > MAX_PENDING) QUEUE.remove(0);
        hiddenByUser = false;
        sync(a);
    }

    /** 换页了：上一页拦下的跳转 / 弹窗已经过时，清掉（临时决策和名单不受影响） */
    public static void onPageStart(MainActivity a) {
        if (!QUEUE.isEmpty()) {
            QUEUE.clear();
        }
        sync(a);
    }

    /** 关掉开关时把队列、临时决策、标语一起清掉 */
    public static void clear(MainActivity a) {
        QUEUE.clear();
        tempMode = TEMP_NONE;
        flashText = null;
        lastFlash = null;
        flashUntil = 0;
        hiddenByUser = false;
        AUTO_HIST.clear();
        MANUAL_HIST.clear();
        CLICK_HIST.clear();
        sync(a);
    }

    // ------------------------------------------------------------ 放行 / 拦截

    /**
     * 放行若干条：弹窗内容拼起来当场亮出来，跳转只打开最后一条
     * （一连串跳转互相覆盖，全开会绕圈）。
     */
    static void releaseItems(MainActivity a, List<Item> items) {
        StringBuilder pop = new StringBuilder();
        String jump = null;
        for (Item it : items) {
            if (it.popup) {
                if (pop.length() > 0) pop.append("\n\n―――――\n\n");
                pop.append(it.url);
            } else {
                jump = it.url;
            }
        }
        QUEUE.removeAll(items);
        sync(a);
        if (jump != null) {
            a.openInside(jump);
        }
        if (pop.length() > 0) showPopupContent(a, pop.toString());
    }

    /** 拦截若干条：网页本来就没跳，摘掉队列 + 记一笔就行 */
    static void blockItems(MainActivity a, List<Item> items) {
        if (items.isEmpty()) return;
        QUEUE.removeAll(items);
        sync(a);
    }

    /**
     * 待处理条目的当场决策框：放行 / 拦截 / 关闭拦截。
     * 拦下一条时和底部胶囊同时出现 —— 对话框负责这一条，胶囊负责兜底和批量。
     * 已经有一个框在等（intro / 上一条）就不再叠层，胶囊上继续攒。
     */
    private static void askPending(final MainActivity a, final Item it) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;
        if (asking) return;
        asking = true;
        // 这条跳转已经在路上（WebView 可能已经离开原页面走到一半），
        // 先停掉，别让它一边问一边继续加载
        a.stopLoadingNow();

        android.widget.LinearLayout box = new android.widget.LinearLayout(a);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = Ui.dp(a, 20);
        box.setPadding(pad, Ui.dp(a, 10), pad, Ui.dp(a, 2));

        TextView site = new TextView(a);
        site.setText(shortHost(it.host) + (it.popup ? " · 网页弹窗" : " · 网页跳转"));
        site.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        site.setTextColor(Shell.of(a).text);
        box.addView(site);

        TextView link = new TextView(a);
        link.setText(it.url);
        link.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        link.setTextColor(Shell.of(a).sub);
        link.setPadding(0, Ui.dp(a, 4), 0, 0);
        box.addView(link);

        // 记住本站：勾上后这次的选择写成白/黑名单，以后这个站不再问
        final CheckBox remember = new CheckBox(a);
        remember.setText("记住这个站点，以后都按这次的选择处理");
        remember.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        remember.setTextColor(Shell.of(a).text);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = Ui.dp(a, 8);
        box.addView(remember, rlp);

        AlertDialog.Builder b = new AlertDialog.Builder(a);
        b.setTitle(it.popup ? "这个网页要弹窗" : "这个网页要跳转");
        b.setView(box);
        b.setPositiveButton("放行", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int w) {
                if (remember.isChecked()) {
                    GuardLists.add(a, GuardLists.WHITE, it.host);
                    Ui.toast(a, "已把 " + shortHost(it.host) + " 加进白名单");
                }
                noteManualRec(it.host, it.popup, true, it.url);
                ArrayList<Item> one = new ArrayList<>();
                one.add(it);
                releaseItems(a, one);
            }
        });
        b.setNegativeButton("拦截", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int w) {
                if (remember.isChecked()) {
                    GuardLists.add(a, GuardLists.BLACK, it.host);
                    Ui.toast(a, "已把 " + shortHost(it.host) + " 加进黑名单");
                }
                noteManualRec(it.host, it.popup, false, it.url);
                ArrayList<Item> one = new ArrayList<>();
                one.add(it);
                blockItems(a, one);
                // 跳转已经 commit 的话页面会停在半路，退回拦截前那个页面
                if (!it.popup) a.restoreAnchor();
            }
        });
        b.setNeutralButton("关闭拦截", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int w) {
                // 一次关掉整个拦截功能：队列清空、网页照常跳转弹窗
                Prefs.turnOffGuard(a);
            }
        });
        AlertDialog d = b.create();
        d.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dlg) {
                asking = false;
                sync(a);
            }
        });
        Ui.show(d);
    }

    static void releaseAll(final MainActivity a) {        if (QUEUE.isEmpty()) return;
        ArrayList<Item> all = new ArrayList<>(QUEUE);
        for (Item it : all) noteManualRec(it.host, it.popup, true, it.url);
        releaseItems(a, all);
    }

    static void blockAll(final MainActivity a) {
        if (QUEUE.isEmpty()) {
            Ui.toast(a, "没有待处理的东西");
            return;
        }
        ArrayList<Item> all = new ArrayList<>(QUEUE);
        for (Item it : all) noteManualRec(it.host, it.popup, false, it.url);
        blockItems(a, all);
        Ui.toast(a, "已拦截 " + all.size() + " 条");
    }

    // ------------------------------------------------------------ 历史

    private static void noteAutoRec(String host, boolean popup, boolean allowed, String mode, String detail) {
        push(AUTO_HIST, new Rec(host, popup, true, allowed, mode, detail));
    }

    /** 用户亲手点开的链接（没被拦、直接加载）：进「最近处理」第三本 */
    static void noteUserClickRec(String host, String url) {
        String h = GuardLists.normalize(host);
        if (TextUtils.isEmpty(h)) h = UNKNOWN_HOST;
        push(CLICK_HIST, new Rec(h, false, false, true, "点击", url));
    }

    static void noteManualRec(String host, boolean popup, boolean allowed, String detail) {
        push(MANUAL_HIST, new Rec(host, popup, false, allowed, "手动", detail));
    }

    private static void push(ArrayDeque<Rec> q, Rec r) {
        // 同站点 + 同类型 + 同结果只留最新的，免得 5 条全是同一个站
        Iterator<Rec> it = q.iterator();
        while (it.hasNext()) {
            Rec e = it.next();
            if (e.host.equals(r.host) && e.popup == r.popup && e.allowed == r.allowed) it.remove();
        }
        q.addFirst(r);
        while (q.size() > HIST_MAX) q.removeLast();
    }

    // ------------------------------------------------------------ 底部胶囊按钮

    /**
     * 创建胶囊按钮（MainActivity.onCreate 里调一次）。
     * 贴网页底部居中，宽度尽量窄；平时藏起来，有事才浮出来。
     */
    public static void attach(final MainActivity a) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;
        if (pill != null && pill.getParent() == a.overlayRoot()) return;

        TextView p = new TextView(a);
        p.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        p.setTextColor(0xFFFFFFFF);
        p.setGravity(Gravity.CENTER);
        p.setIncludeFontPadding(false);
        p.setSingleLine(true);
        p.setEllipsize(TextUtils.TruncateAt.END);
        p.setPadding(Ui.dp(a, 10), Ui.dp(a, 6), Ui.dp(a, 10), Ui.dp(a, 6));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Ui.dp(a, 14));
        bg.setColor(0xE62196F3);
        bg.setStroke(Math.max(1, Ui.dp(a, 0.8f)), 0x33FFFFFF);
        p.setBackground(bg);
        p.setClickable(true);
        p.setFocusable(true);
        p.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showPanel(a);
            }
        });

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        // 底部居中；再往下压半行，贴近网页底边，不挡正文
        lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        lp.bottomMargin = Ui.dp(a, 8);
        // 长文案别一直往右长，左右各给闪电球留出位置
        p.setMaxWidth(a.getResources().getDisplayMetrics().widthPixels
                - Ui.dp(a, 2 * (14 + 48 + 8)));

        pill = p;
        a.overlayRoot().addView(pill, lp);
        pill.setVisibility(View.GONE);
        sync(a);
    }

    /** 队列 / 模式变化就调：更新胶囊按钮的可见性和文字 */
    public static void sync(final MainActivity a) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;
        a.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                TextView p = pill;
                if (p == null) return;
                String text = label(a);
                if (text == null || hiddenByUser) {
                    p.setVisibility(View.GONE);
                    return;
                }
                p.setText(text);
                p.setVisibility(View.VISIBLE);
                p.bringToFront();
                // 球永远在最上面
                if (a.fab() != null) a.fab().bringToFront();
            }
        });
    }

    /** 按钮当前该显示什么；null = 该藏起来 */
    private static String label(MainActivity a) {
        if (!on(a)) return null;
        // 有说明框/决策框正在等人处理：按钮必须露出来（常驻，不自动藏），
        // 否则用户点了放行/拦截后找不到回管理面板的入口。
        if (introShowing || asking) return "待处理 · 点这里查看";
        if (flashText != null && System.currentTimeMillis() < flashUntil) return flashText;

        int jumps = 0;
        int pops = 0;
        for (Item i : QUEUE) {
            if (i.popup) pops++;
            else jumps++;
        }
        if (jumps + pops > 0) {
            StringBuilder t = new StringBuilder("待处理 ").append(jumps + pops).append(" 条");
            if (jumps > 0) t.append(" · 跳转 ").append(jumps);
            if (pops > 0) t.append(" · 弹窗 ").append(pops);
            t.append(" · 点这里处理");
            return t.toString();
        }
        // 临时放行 / 临时拦截 / 阅读模式都不再让按钮常驻。
        // 它们生效时，每拦下或放过一次跳转、弹窗本来就会在按钮上闪 5 秒标语
        // （见 maybeHold / holdPopup / toastReadBlocked），常驻只会一直挡着网页底部。
        // 要取消这几个模式：悬浮球 →「拦截管理」里点一下。
        return null;
    }

    /** 白/黑名单命中、阅读模式拦下：只在按钮上闪一句，不弹框 */
    private static void flash(MainActivity a, String text) {
        flashText = text;
        lastFlash = text;
        flashUntil = System.currentTimeMillis() + FLASH_MS;
        hiddenByUser = false;
        sync(a);

        final TextView p = pill;
        if (p == null) return;
        final int seq = ++flashSeq;
        p.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (seq != flashSeq) return;                  // 又来了一条，让它继续计时
                if (System.currentTimeMillis() < flashUntil) return;
                flashText = null;
                sync(a);
            }
        }, FLASH_MS + 120);
    }

    /** 阅读模式下点了链接：拦下来，标语放按钮上（节流，连点不刷屏） */
    public static void toastReadBlocked(MainActivity a) {
        if (a == null) return;
        long now = System.currentTimeMillis();
        if (now - lastReadAt < 1200) return;
        lastReadAt = now;
        flash(a, "阅读模式：已阻止跳转");
    }

    private static long lastReadAt;

    /**
     * 要不要弹首次说明。走统一教程闸门：三个节点（网页拦截 / 装插件 /
     * 网页首次载入插件）各只弹一次，10 秒内只放一个，后到的被合并掉。
     * 老版本的 guardIntro 标记也兼容：它为真就当讲过了。
     */
    private static boolean needIntro(MainActivity a) {
        if (a == null || introShowing || Prefs.guardIntro(a)) return false;
        return Prefs.tutorialOnce(a, Prefs.TUT_GUARD);
    }

    /**
     * 第一次真要处理跳转 / 弹窗时，先把底部按钮讲一遍（点「知道了」才关）。
     * 关掉之后才走 after —— 也就是「用户退出提示之后，才选择是否放行本条」。
     */
    private static void showIntro(final MainActivity a, final Runnable after) {
        if (a == null || a.isFinishing() || a.isDestroyed()) {
            if (after != null) after.run();
            return;
        }
        introShowing = true;
        // 说明占着屏幕，这期间不再弹决策框（后来的事件排队等）
        asking = true;
        try {
            AlertDialog d = new AlertDialog.Builder(a)
                    .setTitle("底部这颗按钮")
                    .setMessage("网页要跳转、或者要弹窗的时候，会被它先拦下来，网页停在原地。\n\n"
                            + "点它就能处理：放行、拦截，或者记住这个站点以后都这么办。\n\n"
                            + "· 处理完它自己会消失，不挡你看网页\n"
                            + "· 它可以收起来，下次有事还会出现\n"
                            + "· 拦截全部 / 放行全部 / 阅读模式在悬浮球「拦截管理」里三选一开关\n"
                            + "· 白名单 / 黑名单命中的，只在它上面闪一句，不打扰你")
                    .setPositiveButton("知道了", null)
                    .create();
            d.setOnDismissListener(new DialogInterface.OnDismissListener() {
                @Override
                public void onDismiss(DialogInterface dlg) {
                    introShowing = false;
                    asking = false;
                    Prefs.setGuardIntro(a);
                    // 说明期间可能正好闪过白/黑名单标语，计时被它吃掉；
                    // 这里补回 5 秒，用户关掉说明后仍然看得见。
                    if (flashText != null) {
                        flashText = null;
                        flash(a, lastFlash);
                    }
                    if (after != null) after.run();
                    sync(a);
                }
            });
            Ui.show(d);
        } catch (Throwable t) {
            introShowing = false;
            asking = false;
            Prefs.setGuardIntro(a);
            if (after != null) after.run();
        }
    }

    private static boolean introShowing;

    /** Activity 销毁时摘掉按钮，别把销毁掉的 View 留在静态变量里 */
    public static void detach(MainActivity a) {
        if (pill != null && a != null && pill.getParent() == a.overlayRoot()) {
            try {
                a.overlayRoot().removeView(pill);
            } catch (Throwable ignored) {
            }
        }
        pill = null;
        QUEUE.clear();
        tempMode = TEMP_NONE;
        flashText = null;
        flashUntil = 0;
        hiddenByUser = false;
        asking = false;
    }

    // ------------------------------------------------------------ 处理面板

    /** 点胶囊按钮呼出的面板 */
    public static void showPanel(final MainActivity a) {
        showPanel(a, false);
    }

    /**
     * 拦截管理面板。
     *
     * 从上到下：
     *   浮块拦截 → 拦截全部 → 放行全部 → 阅读模式
     *   → 待处理条目（有才出现）→ 白名单 / 黑名单 → 处理记录（平铺）
     *
     * 拦截全部 / 放行全部 / 阅读模式 三选一互锁，共用一套状态机；
     * 首行总开关已去掉，这三个本身就是开关。没有分类标题、没有占位提示、
     * 没有副说明文案——只留干脆的条目和当前生效档的 ✓。
     *
     * 已处理记录平铺进主面板，点一条直接改黑白名单，方便刚放行的站点马上找回。
     *
     * @param manual 兼容旧调用；现在不再区分手动进入，面板长得一样
     */
    public static void showPanel(final MainActivity a, boolean manual) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;

        final ArrayList<QuickMenu.Row> rows = new ArrayList<>();

        // ① 浮块拦截
        rows.add(new QuickMenu.Row(R.drawable.ic_q_layer, "浮块拦截", null, "guard_float", null));

        // ② 拦截全部 / ③ 放行全部 / ④ 阅读模式：三选一互锁
        rows.add(new QuickMenu.Row(R.drawable.ic_q_delete,
                tempMode == TEMP_BLOCK ? "✓ 拦截全部" : "拦截全部", null, "guard_temp_block", null));
        rows.add(new QuickMenu.Row(R.drawable.ic_q_link,
                tempMode == TEMP_ALLOW ? "✓ 放行全部" : "放行全部", null, "guard_temp_allow", null));
        rows.add(new QuickMenu.Row(R.drawable.ic_q_link,
                tempMode == TEMP_READ ? "✓ 阅读模式" : "阅读模式", null, "guard_read", null));

        // ⑤ 待处理的跳转 / 弹窗：按站点归组，一个站点一行。没有就整段不出现。
        if (!QUEUE.isEmpty()) {
            LinkedHashMap<String, ArrayList<Item>> byHost = new LinkedHashMap<>();
            for (Item it : QUEUE) {
                ArrayList<Item> g = byHost.get(it.host);
                if (g == null) {
                    g = new ArrayList<>();
                    byHost.put(it.host, g);
                }
                g.add(it);
            }
            for (String host : byHost.keySet()) {
                ArrayList<Item> g = byHost.get(host);
                int j = 0, p2 = 0;
                for (Item it : g) {
                    if (it.popup) p2++;
                    else j++;
                }
                StringBuilder sub = new StringBuilder();
                if (j > 0) sub.append("跳转 ").append(j);
                if (p2 > 0) {
                    if (sub.length() > 0) sub.append(" · ");
                    sub.append("弹窗 ").append(p2);
                }
                rows.add(new QuickMenu.Row(
                        GuardLists.decision(a, host).equals(GuardLists.BLOCK)
                                ? R.drawable.ic_q_delete : R.drawable.ic_q_web,
                        shortHost(host), sub.toString(), "guard_site", host));
            }
        }

        // ⑥ 名单
        rows.add(new QuickMenu.Row(R.drawable.ic_q_bookmark,
                "白名单（" + GuardLists.get(a, GuardLists.WHITE).size() + "）", null, "guard_white", null));
        rows.add(new QuickMenu.Row(R.drawable.ic_q_delete,
                "黑名单（" + GuardLists.get(a, GuardLists.BLACK).size() + "）", null, "guard_black", null));

        // ⑦ 已处理记录：直接平铺，点一条进 showRec 改名单
        ArrayList<Rec> recs = new ArrayList<>();
        recs.addAll(AUTO_HIST);
        recs.addAll(MANUAL_HIST);
        recs.addAll(CLICK_HIST);
        for (Rec r : recs) {
            rows.add(new QuickMenu.Row(iconOf(r),
                    autoLabel(r).replace("自动", ""),
                    recDetail(r), "guard_rec", r));
        }

        QuickMenu.show(a, a.fab(), rows, false, new QuickMenu.Pick() {
            @Override
            public void onPick(String id, Object data) {
                if (id == null) return;
                act(a, id, data);
            }
        });
    }

    /** 已处理条目的副行：只留内容本身，不带提示文案 */
    private static String recDetail(Rec r) {
        String tail = r.detail == null ? "" : r.detail.replace('\n', ' ');
        if (tail.length() > 34) tail = tail.substring(0, 34) + "…";
        return tail;
    }

    /** 「已处理记录」子面板：自动 / 手动 / 你点过的，点一条能改名单 */
    private static void showRecords(final MainActivity a) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;
        ArrayList<QuickMenu.Row> rows = new ArrayList<>();
        for (Rec r : AUTO_HIST) {
            rows.add(new QuickMenu.Row(iconOf(r), autoLabel(r), recSub(a, r), "guard_rec", r));
        }
        for (Rec r : MANUAL_HIST) {
            rows.add(new QuickMenu.Row(iconOf(r), manualLabel(r), recSub(a, r), "guard_rec", r));
        }
        for (Rec r : CLICK_HIST) {
            rows.add(new QuickMenu.Row(iconOf(r), clickLabel(r), recSub(a, r), "guard_rec", r));
        }
        if (rows.isEmpty()) {
            Ui.toast(a, "还没有处理记录");
            return;
        }
        QuickMenu.show(a, a.fab(), rows, false, new QuickMenu.Pick() {
            @Override
            public void onPick(String id, Object data) {
                if ("guard_rec".equals(id) && data instanceof Rec) {
                    showRec(a, (Rec) data);
                }
            }
        });
    }

    /** 面板里的点击都走这里：主面板和记录子面板共用一套动作 */
    private static void act(final MainActivity a, String id, Object data) {
        if ("guard_site".equals(id)) {
            final String host = String.valueOf(data);
            ArrayList<Item> items = new ArrayList<>();
            for (Item it : QUEUE) {
                if (it.host.equals(host)) items.add(it);
            }
            if (items.isEmpty()) return;
            GuardLists.decideSite(a, host, items);
            return;
        }
        if ("guard_float".equals(id)) {
            GuardLists.floatManager(a);
            return;
        }
        if ("guard_records".equals(id)) {
            showRecords(a);
            return;
        }
        if ("guard_rec".equals(id)) {
            if (data instanceof Rec) showRec(a, (Rec) data);
            return;
        }
        if ("guard_white".equals(id)) {
            GuardLists.manageList(a, GuardLists.WHITE);
            return;
        }
        if ("guard_black".equals(id)) {
            GuardLists.manageList(a, GuardLists.BLACK);
            return;
        }
        if ("guard_temp_allow".equals(id)) {
            setMode(a, TEMP_ALLOW);
            return;
        }
        if ("guard_temp_block".equals(id)) {
            setMode(a, TEMP_BLOCK);
            return;
        }
        if ("guard_read".equals(id)) {
            setMode(a, TEMP_READ);
            return;
        }
    }

    /** 三选一互锁：拦截全部 / 放行全部 / 阅读模式，永远最多一个生效；再按当前档=退回逐条问 */
    private static void setMode(final MainActivity a, int want) {
        if (tempMode == want) {
            tempMode = TEMP_NONE;
            Ui.toast(a, "已关闭，恢复逐条问");
        } else {
            tempMode = want;
            if (want == TEMP_ALLOW) {
                // 放行全部：已经排队的那批也直接放掉
                if (!QUEUE.isEmpty()) releaseAll(a);
                Ui.toast(a, "放行全部：跳转和弹窗都直接过");
            } else if (want == TEMP_BLOCK) {
                QUEUE.clear();
                Ui.toast(a, "拦截全部：网页自己跳的直接丢（你点的链接照常放行）");
            } else {
                QUEUE.clear();
                Ui.toast(a, "阅读模式：网页里的链接点了不跳，防误触");
            }
        }
        // 阅读模式同时兼容旧的持久化位，别的地方若还按 Prefs.read 判断不至于打架
        try {
            Prefs.setRead(a, tempMode == TEMP_READ);
        } catch (Throwable ignored) {
        }
        sync(a);
        reopen(a);
    }

    /** 点完开关把面板原地再摆一次：让「✓」和副行文案立刻反映新状态 */
    private static void reopen(final MainActivity a) {
        a.getWindow().getDecorView().post(new Runnable() {
            @Override
            public void run() {
                showPanel(a);
            }
        });
    }

    private static int iconOf(Rec r) {
        if (r.popup) return R.drawable.ic_q_layer;
        return R.drawable.ic_q_link;
    }

    private static String autoLabel(Rec r) {
        return r.mode + (r.allowed ? "放行 · " : "拦截 · ") + shortHost(r.host);
    }

    private static String manualLabel(Rec r) {
        return (r.allowed ? "手动放行 · " : "手动拦截 · ") + shortHost(r.host);
    }

    private static String clickLabel(Rec r) {
        return "你点过 · " + shortHost(r.host);
    }

    private static String recSub(MainActivity a, Rec r) {
        String kind = r.popup ? "弹窗" : "跳转";
        String tail = r.detail == null ? "" : r.detail.replace('\n', ' ');
        if (tail.length() > 34) tail = tail.substring(0, 34) + "…";
        if (TextUtils.isEmpty(tail)) return kind + " · 点一条可调名单";
        return kind + " · " + tail;
    }

    /** 点一条历史：加进白/黑名单，或从现有名单里移出来 */
    private static void showRec(final MainActivity a, final Rec r) {
        String inWhite = GuardLists.get(a, GuardLists.WHITE).contains(r.host) ? "（已在白名单）" : "";
        String inBlack = GuardLists.get(a, GuardLists.BLACK).contains(r.host) ? "（已在黑名单）" : "";
        boolean listed = GuardLists.decision(a, r.host) != GuardLists.ASK;

        StringBuilder msg = new StringBuilder();
        msg.append(r.allowed ? "处理：放行" : "处理：拦截");
        if ("点击".equals(r.mode)) msg.append("（你点开的链接）");
        else if (r.auto) msg.append("（" + r.mode + "自动处理）");
        else msg.append("（你手动定的）");
        msg.append("\n类型：").append(r.popup ? "弹窗" : "跳转");
        msg.append("\n站点：").append(r.host);
        if (!TextUtils.isEmpty(r.detail)) {
            String tail = r.detail.replace('\n', ' ');
            if (tail.length() > 120) tail = tail.substring(0, 120) + "…";
            msg.append("\n内容：").append(tail);
        }

        AlertDialog.Builder b = new AlertDialog.Builder(a);
        b.setTitle(("点击".equals(r.mode) ? "你点过的链接" : "最近一次处理") + inWhite + inBlack);
        b.setMessage(msg.toString());
        b.setPositiveButton("加进白名单", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int w) {
                GuardLists.add(a, GuardLists.WHITE, r.host);
                Ui.toast(a, shortHost(r.host) + " → 白名单：以后直接放行");
            }
        });
        b.setNeutralButton("加进黑名单", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int w) {
                GuardLists.add(a, GuardLists.BLACK, r.host);
                Ui.toast(a, shortHost(r.host) + " → 黑名单：以后直接丢弃");
            }
        });
        if (listed) {
            b.setNegativeButton("从名单移出", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) {
                    GuardLists.remove(a, GuardLists.WHITE, r.host);
                    GuardLists.remove(a, GuardLists.BLACK, r.host);
                    Ui.toast(a, shortHost(r.host) + " 已移出名单，以后会再问你");
                }
            });
        } else {
            b.setNegativeButton("关闭", null);
        }
        Ui.show(b.create());
    }

    // ------------------------------------------------------------ 小工具

    /** 站点名字太长塞不下，截一下 */
    static String shortHost(String host) {
        if (host == null) return "";
        String h = host;
        if (h.startsWith("www.")) h = h.substring(4);
        if (h.length() > 26) h = h.substring(0, 26) + "…";
        return h;
    }

    /** 放行弹窗：把内容原样亮出来（一条或多条拼好传进来） */
    public static void showPopupContent(MainActivity a, String message) {
        try {
            new AlertDialog.Builder(a)
                    .setTitle("网页弹窗")
                    .setMessage(message)
                    .setPositiveButton("知道了", null)
                    .show();
        } catch (Throwable t) {
            Ui.toast(a, message);
        }
    }

    /** 调试用：把当前队列倒成 JSON（暂未接界面，留作扩展点） */
    public static String dumpJson() {
        try {
            org.json.JSONArray arr = new org.json.JSONArray();
            for (Item i : QUEUE) {
                JSONObject o = new JSONObject();
                o.put("url", i.url);
                o.put("popup", i.popup);
                arr.put(o);
            }
            return arr.toString();
        } catch (Throwable t) {
            return "[]";
        }
    }
}
