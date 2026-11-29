package com.shanqiu.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import android.webkit.ValueCallback;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 网页拦截的站点白名单 / 黑名单。
 *
 * 存储在本机 SharedPreferences（JSON 数组），站点一律按主机名归一化
 * （小写、去掉协议和路径），example.com 和 https://www.Example.com/a
 * 算同一个站点。一个站点只能待在一张名单里，加进一边会自动从另一边挪走。
 *
 * 决策（NavGuard 的跳转 / 弹窗拦截点都用它）：
 *   白名单 → 直接执行（跳转照常加载、弹窗照常显示），只在底部按钮上闪一句
 *   黑名单 → 直接丢弃，同样只在底部按钮上闪一句
 *   都不在 → 交给用户：点的当场问，自动的排队等
 *
 * 名单只由用户自己维护 —— 要么在决策框里勾「记住这个站点」，要么在
 * 「最近处理」里点一条历史加进去，要么在名单页手动添加。壳不会自己往里写。
 */
public final class GuardLists {

    public static final int WHITE = 0;
    public static final int BLACK = 1;

    private static final String PREF = "guard_lists";
    private static final String K_WHITE = "whitelist";
    private static final String K_BLACK = "blacklist";

    /** 决策值 */
    public static final String ALLOW = "allow";
    public static final String BLOCK = "block";
    public static final String ASK = "ask";

    private GuardLists() {
    }

    private static android.content.SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static String keyOf(int which) {
        return which == WHITE ? K_WHITE : K_BLACK;
    }

    /** 主机名归一化：小写、去协议、去路径、去端口后缀不处理（保持原样） */
    public static String normalize(String h) {
        if (h == null) return "";
        h = h.trim().toLowerCase();
        if (h.startsWith("https://")) h = h.substring(8);
        else if (h.startsWith("http://")) h = h.substring(7);
        int i = h.indexOf('/');
        if (i > 0) h = h.substring(0, i);
        return h.trim();
    }

    // ------------------------------------------------------------ 读写

    public static ArrayList<String> get(Context c, int which) {
        ArrayList<String> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(sp(c).getString(keyOf(which), "[]"));
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "").trim();
                if (!TextUtils.isEmpty(s)) out.add(s);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 加进一张名单，同时从另一张里挪走（一个站点只能在一侧） */
    public static void add(Context c, int which, String host) {
        host = normalize(host);
        if (TextUtils.isEmpty(host)) return;
        ArrayList<String> cur = get(c, which);
        cur.remove(host);
        cur.add(0, host);   // 新加的放最前，方便马上看到
        save(c, which, cur);
        ArrayList<String> other = get(c, which == WHITE ? BLACK : WHITE);
        if (other.remove(host)) save(c, which == WHITE ? BLACK : WHITE, other);
    }

    public static void remove(Context c, int which, String host) {
        host = normalize(host);
        ArrayList<String> cur = get(c, which);
        if (cur.remove(host)) save(c, which, cur);
    }

    private static void save(Context c, int which, ArrayList<String> list) {
        try {
            JSONArray arr = new JSONArray();
            for (String s : list) arr.put(s);
            sp(c).edit().putString(keyOf(which), arr.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 这个站点的弹窗该怎么办：allow / block / ask */
    public static String decision(Context c, String host) {
        host = normalize(host);
        if (TextUtils.isEmpty(host)) return ASK;
        if (get(c, WHITE).contains(host)) return ALLOW;
        if (get(c, BLACK).contains(host)) return BLOCK;
        return ASK;
    }

    // ------------------------------------------------------------ 站点决策对话框

    /**
     * 一个站点攒下的待处理条目（跳转 + 弹窗混在一起），点开后由用户决定：
     * 放行 / 拦截 / 先放着。
     *
     * 勾选「记住这个站点」就把站点写进对应名单，以后该站的跳转和弹窗
     * 都按这次的选择直接处理（只留一句底部标语，不再问）。
     *
     * 注意：这里只负责问和记，真正执行交给 NavGuard.releaseItems /
     * blockItems —— 放行弹窗是显示原文，放行跳转是加载页面。
     */
    public static void decideSite(final MainActivity a, final String host,
                                  final List<NavGuard.Item> items) {
        if (a == null || a.isFinishing() || a.isDestroyed() || items.isEmpty()) return;

        final int pad = Ui.dp(a, 20);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Ui.dp(a, 10), pad, Ui.dp(a, 2));

        // 明细：跳转给网址，弹窗给原文
        StringBuilder msg = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) msg.append("\n\n―――――\n\n");
            msg.append(items.get(i).popup ? "【弹窗】\n" : "【跳转】\n");
            msg.append(items.get(i).url);
        }
        TextView body = new TextView(a);
        body.setText(msg.toString());
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        body.setTextColor(Shell.of(a).text);
        body.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(a);
        sv.addView(body, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 190));
        box.addView(sv, slp);

        TextView site = new TextView(a);
        site.setText("来自站点：" + host + "（" + items.size() + " 条）");
        site.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        site.setTextColor(Shell.of(a).sub);
        LinearLayout.LayoutParams sitelp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sitelp.topMargin = Ui.dp(a, 8);
        box.addView(site, sitelp);

        final CheckBox remember = new CheckBox(a);
        remember.setText("记住这个站点，以后都按这次的选择处理");
        remember.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        remember.setTextColor(Shell.of(a).text);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = Ui.dp(a, 6);
        box.addView(remember, rlp);

        AlertDialog.Builder b = new AlertDialog.Builder(a);
        b.setTitle(NavGuard.shortHost(host));
        b.setView(box);
        b.setPositiveButton("放行", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int w) {
                if (remember.isChecked()) {
                    GuardLists.add(a, WHITE, host);
                    Ui.toast(a, NavGuard.shortHost(host) + " → 白名单，以后直接放行");
                }
                for (NavGuard.Item it : items) {
                    NavGuard.noteManualRec(host, it.popup, true, it.url);
                }
                NavGuard.releaseItems(a, items);
            }
        });
        b.setNegativeButton("拦截", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int w) {
                if (remember.isChecked()) {
                    GuardLists.add(a, BLACK, host);
                    Ui.toast(a, NavGuard.shortHost(host) + " → 黑名单，以后直接丢弃");
                }
                for (NavGuard.Item it : items) {
                    NavGuard.noteManualRec(host, it.popup, false, it.url);
                }
                NavGuard.blockItems(a, items);
                Ui.toast(a, "已拦截 " + items.size() + " 条");
            }
        });
        b.setNeutralButton("先放着", null);
        Ui.show(b.create());
    }

    // ------------------------------------------------------------ 管理面板

    /** 「更多 → 跳转拦截」点开的主面板：开关 + 两张名单的入口 */
    public static void manage(final MainActivity a) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;

        final int pad = Ui.dp(a, 20);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Ui.dp(a, 10), pad, Ui.dp(a, 4));

        // 最上面一行：浮块管理（浮块是网页的事，和视频无关，所以放这儿）
        box.addView(listEntry(a, "浮块管理",
                "藏掉挡住正文的浮球、贴边广告条，可随时恢复",
                new Runnable() {
                    @Override
                    public void run() {
                        floatManager(a);
                    }
                }));

        // 开关行：拦截弹窗与自动跳转
        LinearLayout swRow = new LinearLayout(a);
        swRow.setOrientation(LinearLayout.HORIZONTAL);
        swRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView swLabel = new TextView(a);
        swLabel.setText("拦截网页跳转与弹窗");
        swLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        swLabel.setTextColor(Shell.of(a).text);
        swRow.addView(swLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final Switch sw = new Switch(a);
        sw.setChecked(Prefs.guard(a));
        swRow.addView(sw, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(swRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView swSub = new TextView(a);
        swSub.setText(Prefs.guard(a)
                ? "已开启：网页的跳转和弹窗先停下来，由你点底部按钮决定"
                : "已关闭：网页照常跳转、照常弹窗");
        swSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        swSub.setTextColor(Shell.of(a).sub);
        LinearLayout.LayoutParams swSubLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swSubLp.topMargin = Ui.dp(a, 2);
        box.addView(swSub, swSubLp);

        // 拦截全部 / 放行全部 / 阅读模式在悬浮球面板里三选一
        TextView tip = new TextView(a);
        tip.setText("拦截全部 / 放行全部 / 阅读模式三选一，在网页底部那颗按钮的面板里，"
                + "网页有事时它会自己浮出来。");
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tip.setTextColor(Shell.of(a).sub);
        tip.setLineSpacing(0, 1.18f);
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tipLp.topMargin = Ui.dp(a, 14);
        box.addView(tip, tipLp);

        // 名单入口行
        box.addView(listEntry(a, "白名单",
                "这些站点的跳转和弹窗直接放行（" + get(a, WHITE).size() + " 个站点）",
                new Runnable() {
                    @Override
                    public void run() {
                        manageList(a, WHITE);
                    }
                }));
        box.addView(listEntry(a, "黑名单",
                "这些站点的跳转和弹窗直接丢弃（" + get(a, BLACK).size() + " 个站点）",
                new Runnable() {
                    @Override
                    public void run() {
                        manageList(a, BLACK);
                    }
                }));

        // 壳网络拦截清单：广告种子脚本在请求层直接回 403，横幅根本不出生
        box.addView(listEntry(a, "脚本拦截清单",
                "命中规则的请求在下载前就被掐掉（" + NetBlock.count(a) + " 条规则）",
                new Runnable() {
                    @Override
                    public void run() {
                        netBlockManager(a);
                    }
                }));

        AlertDialog.Builder b = new AlertDialog.Builder(a);
        b.setTitle("网页拦截");
        b.setView(box);
        b.setNegativeButton("完成", null);
        final AlertDialog d = b.create();

        // 开关直接生效；关掉顺手把队列和临时决策清了
        sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton btn, boolean checked) {
                if (checked == Prefs.guard(a)) return;
                Prefs.toggleGuard(a);
            }
        });

        Ui.show(d);
    }

    /**
     * 壳网络拦截清单管理：总开关 + 规则增删开关。
     *
     * 规则两种写法：域名（kptxt.com，命中该域及子域）或 域名+路径
     * （cdn.x.com/ad/，只掐该路径开头）。写成一行字，用户看得懂也改得了。
     */
    public static void netBlockManager(final MainActivity a) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;

        final int pad = Ui.dp(a, 20);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Ui.dp(a, 10), pad, Ui.dp(a, 4));

        // 总开关
        LinearLayout swRow = new LinearLayout(a);
        swRow.setOrientation(LinearLayout.HORIZONTAL);
        swRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView swLabel = new TextView(a);
        swLabel.setText("启用网络拦截");
        swLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        swLabel.setTextColor(Shell.of(a).text);
        swRow.addView(swLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final Switch sw = new Switch(a);
        sw.setChecked(NetBlock.enabled(a));
        swRow.addView(sw, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(swRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView tip = new TextView(a);
        tip.setText("命中规则的请求（广告种子脚本、统计上报）在下载前就被掐掉，"
                + "对应的浮块横幅根本不会出生。漏网的再交给浮块管理兜底。\n"
                + "添加规则：填域名（如 kptxt.com）或 域名/路径（如 cdn.x.com/ad/）。");
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tip.setTextColor(Shell.of(a).sub);
        tip.setLineSpacing(0, 1.18f);
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tipLp.topMargin = Ui.dp(a, 2);
        box.addView(tip, tipLp);

        // 规则列表区
        final LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, Ui.dp(a, 6), 0, 0);
        box.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 添加行
        final EditText input = new EditText(a);
        input.setHint("kptxt.com 或 cdn.x.com/ad/");
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        input.setSingleLine(true);
        box.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(act(a, list, "＋ 添加规则", new Runnable() {
            @Override
            public void run() {
                String s = input.getText() == null ? "" : input.getText().toString().trim();
                if (!TextUtils.isEmpty(s)) {
                    NetBlock.addRule(a, s);
                    input.setText("");
                    reloadNet(a, list);
                }
            }
        }), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final AlertDialog.Builder b = new AlertDialog.Builder(a);
        b.setTitle("脚本拦截清单");
        b.setView(box);
        b.setNegativeButton("完成", null);
        final AlertDialog d = b.create();

        sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton btn, boolean checked) {
                NetBlock.setEnabled(a, checked);
            }
        });

        reloadNet(a, list);
        Ui.show(d);
    }

    private static View act(final MainActivity a, final LinearLayout list,
                            String text, final Runnable r) {
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        t.setTextColor(Shell.of(a).accent);
        t.setPadding(0, Ui.dp(a, 12), 0, Ui.dp(a, 4));
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                r.run();
            }
        });
        return t;
    }

    private static void reloadNet(final MainActivity a, final LinearLayout list) {
        list.removeAllViews();
        try {
            org.json.JSONArray arr = new org.json.JSONArray(NetBlock.rulesJson(a));
            for (int i = arr.length() - 1; i >= 0; i--) {
                final int idx = i;
                final JSONObject o = arr.getJSONObject(i);
                final String rule = o.optString("host")
                        + (o.optString("path", "").isEmpty() ? "" : o.optString("path"));
                LinearLayout row = new LinearLayout(a);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                TextView label = new TextView(a);
                label.setText((o.optBoolean("on", true) ? "✓ " : "✗ ") + rule);
                label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                label.setTextColor(o.optBoolean("on", true)
                        ? Shell.of(a).text : Shell.of(a).sub);
                label.setSingleLine(true);
                label.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                row.addView(label, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView del = new TextView(a);
                del.setText("删除");
                del.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                del.setTextColor(Shell.of(a).sub);
                del.setPadding(Ui.dp(a, 12), Ui.dp(a, 8), 0, Ui.dp(a, 8));
                del.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        NetBlock.removeRule(a, idx);
                        reloadNet(a, list);
                    }
                });
                row.addView(del);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        NetBlock.toggleRule(a, idx);
                        reloadNet(a, list);
                    }
                });
                list.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        } catch (Throwable ignored) {
        }
    }

    private static View listEntry(Context a, String title, String sub, final Runnable open) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setClickable(true);
        row.setFocusable(true);
        row.setBackground(Ui.pressBackground(a));
        int pad = Ui.dp(a, 8);
        row.setPadding(pad, pad * 3 / 2, pad, pad * 3 / 2);

        TextView t = new TextView(a);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        t.setTextColor(Shell.of(a).text);
        row.addView(t);

        TextView s = new TextView(a);
        s.setText(sub);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        s.setTextColor(Shell.of(a).sub);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(a, 2);
        row.addView(s, slp);

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                open.run();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(a, 10);
        // 行与行之间画一条细分割线
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.TRANSPARENT);
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackground(divider(a));
        wrap.setPadding(0, Ui.dp(a, 1), 0, 0);
        wrap.addView(row, lp);
        return wrap;
    }

    private static android.graphics.drawable.Drawable divider(Context a) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(0x1F888888);
        d.setSize(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(a, 1)));
        return d;
    }

    // ------------------------------------------------------------ 浮块管理

    /**
     * 浮块管理：藏掉网页上乱飘的浮球和贴边广告条。
     *
     * 界面在壳这边（不在视频插件面板里）—— 浮块是网页的事，非视频页面一样有。
     * 真正的 DOM 操作由插件做（只有它能碰到页面），壳通过 floatBridge 调它。
     *
     * 按需求只给「隐藏 / 恢复」两种动作，没有黑白名单：
     * 前两排是全部隐藏、全部恢复，之后每个浮块一行，各自一个按钮。
     * 不做自动隐藏 —— 登录按钮、客服浮球在尺寸上和广告浮球一模一样，
     * 自动藏一定会误伤，得让人自己点。
     */
    /**
     * 浮块管理：4 档处置 × 3 层作用域。
     *
     * 处置：拦截（藏）/ 允许（放行）/ 塞回（挪回文档流）/ 穿透（点不到）。
     * 作用域：本页（一次）/ 本站（按域记忆）/ 始终（全局，壳持久化，注入时带进页面）。
     * 优先级：本站明确设置 > 全局档 > 默认行为判定。
     *
     * 已识别列表每行只留「拦截 / 恢复」两档 —— 元素已经定位到具体一个了，
     * 不再需要穿透和塞回这类"面"上的温和手段。
     */
    public static void floatManager(final MainActivity a) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;

        final int pad = Ui.dp(a, 12);
        // 整体可滚动：按钮矩阵 + 已识别列表都放进同一个 ScrollView，
        // 不再把列表钉死 300dp，内容多时整窗一起滚。
        ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(true);

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Ui.dp(a, 6), pad, Ui.dp(a, 6));

        // ---- 12 按钮：三列四行。行 = 拦截/允许/塞回/穿透；列 = 本站/本页/全部 ----
        // 第五轮改版：删行标签和提示文字，按钮直接写「本站拦截」这类完整汉字；
        // 「始终」档按用户口径改叫「全部」（壳持久化的全局档，机制不变）
        // MATRIX[r] = {档名, 本站op, 本页op, 全部op}
        final String[][] MATRIX = {
                {"拦截", "autoBlock",   "hideAll",    "gBlock"},
                {"允许", "autoAllow",   "showAll",    "gAllow"},
                {"塞回", "autoRebase",  "rebaseAll",  "gRebase"},
                {"穿透", "autoPierce",  "pierceAll",  "gPierce"},
        };
        final String[] CODES = {"block", "allow", "rebase", "pierce"};
        final String[] SCOPES = {"本站", "本页", "全部"};

        final Runnable[] markRef = new Runnable[1];
        final TextView[][] cells = new TextView[4][3]; // [行][列]，列0本站/1本页/2全部
        final TextView counter = new TextView(a); // 状态只做内部传递，不再显示提示文字
        counter.setVisibility(View.GONE);
        final LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);

        for (int r = 0; r < 4; r++) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setWeightSum(3f);
            for (int c = 0; c < 3; c++) {
                final int rr = r, cc = c;
                TextView btn = bulkBtn(a, SCOPES[c] + MATRIX[r][0], 0x33888888);
                btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                btn.setPadding(Ui.dp(a, 3), Ui.dp(a, 8), Ui.dp(a, 3), Ui.dp(a, 8));
                cells[r][c] = btn;
                btn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String op = MATRIX[rr][cc + 1];
                        if (cc == 2) {
                            // 全部档：壳持久化（连带更新代际戳，清所有站点记忆）
                            FloatGlobal.set(a, CODES[rr]);
                        }
                        act(a, list, counter, op, null, markRef[0]);
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (c > 0) lp.leftMargin = Ui.dp(a, 5);
                row.addView(btn, lp);
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (r > 0) rlp.topMargin = Ui.dp(a, 5);
            box.addView(row, rlp);
        }

        // 高亮：本站列(c=0)按 report.mode，本页列(c=1)不高亮，全部列(c=2)按壳存全局档
        markRef[0] = new Runnable() {
            @Override
            public void run() {
                String host = counter.getTag() instanceof String[]
                        ? ((String[]) counter.getTag())[0] : "";
                String glob = FloatGlobal.get(a);
                for (int r = 0; r < 4; r++) {
                    setCell(a, cells[r][0], CODES[r].equals(host));
                    setCell(a, cells[r][2], CODES[r].equals(glob));
                }
            }
        };

        box.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.addView(box, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog.Builder b = new AlertDialog.Builder(a);
        b.setTitle("浮块拦截");
        b.setView(sv);
        b.setNegativeButton("关闭", null);
        Ui.show(b.create());

        reload(a, list, counter, markRef[0]);
    }

    private static void setCell(MainActivity a, TextView cell, boolean active) {
        if (cell == null) return;
        int bg = active ? 0xFF2B5FD9 : 0x33888888;
        cell.setBackground(bulkBg(a, bg));
        cell.setTextColor(active ? 0xFFFFFFFF : Shell.of(a).text);
    }

    private static GradientDrawable bulkBg(MainActivity a, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(Ui.dp(a, 9));
        return d;
    }

    private static void act(final MainActivity a, final LinearLayout list,
                            final TextView counter, final String op, final String id,
                            final Runnable mark) {
        a.floatBridge(op, id, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String v) {
                render(a, list, counter, v, mark);
            }
        });
    }

    private static void reload(final MainActivity a, final LinearLayout list,
                               final TextView counter, final Runnable mark) {
        a.floatBridge("scan", null, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String v) {
                render(a, list, counter, v, mark);
            }
        });
    }

    /** 把引擎返回的 JSON 画成列表；mark = 按钮高亮刷新 */
    private static void render(final MainActivity a, final LinearLayout list,
                               final TextView counter, String raw, final Runnable mark) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;
        list.removeAllViews();
        JSONObject o = parseObj(raw);
        if (o == null) {
            counter.setText("这个页面还没有加载完，等页面出来再试一次。");
            mark.run();
            return;
        }
        if (o.optInt("ok", 0) != 1) {
            String err = o.optString("err", "");
            counter.setText("没成功：" + (err.isEmpty() ? "未知原因" : err));
            mark.run();
            return;
        }
        JSONArray items = o.optJSONArray("items");
        int n = items == null ? 0 : items.length();
        int hidden = o.optInt("hidden", 0);
        int pierced = o.optInt("pierced", 0);
        final String mode = o.optString("mode", "");
        final String glob = o.optString("global", "");
        counter.setTag(new String[]{mode, glob});
        if (n == 0) {
            counter.setText("这个页面上没找到浮块。有些浮块要滚动一下才出现，滚完再点进来看看。");
            mark.run();
            return;
        }
        String st = "识别到 " + n + " 个浮块，已处置 " + hidden + " 个";
        if (pierced > 0) st += "（其中穿透 " + pierced + " 个）";
        st += "。本页动作刷新即恢复。";
        counter.setText(st);

        for (int i = 0; i < n; i++) {
            JSONObject it = items.optJSONObject(i);
            if (it == null) continue;
            final String id = it.optString("id", "");
            final boolean isHidden = it.optBoolean("hidden", false);
            final boolean isPierced = it.optBoolean("pierced", false);
            String label = it.optString("label", "浮块");
            int w = it.optInt("w", 0), h = it.optInt("h", 0);
            list.addView(floatRow(a, list, counter, id, label, w, h,
                    isHidden, isPierced, mark));
        }
        mark.run();
    }

    private static View floatRow(final MainActivity a, final LinearLayout list,
                                 final TextView counter, final String id, String label,
                                 int w, int h, boolean isHidden, boolean isPierced,
                                 final Runnable mark) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Ui.dp(a, 5);
        row.setPadding(pad, Ui.dp(a, 4), pad, Ui.dp(a, 4));

        LinearLayout textCol = new LinearLayout(a);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(a);
        t.setText(label);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        t.setTextColor(Shell.of(a).text);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(t);

        String st = isHidden ? (isPierced ? "已穿透" : "已隐藏") : "显示中";
        TextView s = new TextView(a);
        s.setText(st + (w > 0 ? "  ·  " + w + "×" + h : ""));
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        s.setTextColor(isHidden ? 0xFF16A34A : Shell.of(a).sub);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(a, 2);
        textCol.addView(s, slp);
        row.addView(textCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 只留两档：拦截 / 恢复 —— 元素已经定位到具体一个了
        TextView btn = bulkBtn(a, isHidden ? "恢复" : "拦截",
                isHidden ? 0x33888888 : 0xFF2B5FD9);
        btn.setPadding(Ui.dp(a, 12), Ui.dp(a, 5), Ui.dp(a, 12), Ui.dp(a, 5));
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                a.floatBridge(isHidden ? "show" : "hide", id, new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String v) {
                        render(a, list, counter, v, mark);
                    }
                });
            }
        });
        row.addView(btn);

        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackground(divider(a));
        wrap.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    private static TextView bulkBtn(Context a, String text, int bg) {
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        t.setTextColor(bg == 0x33888888 ? Shell.of(a).text : 0xFFFFFFFF);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(a, 10), Ui.dp(a, 9), Ui.dp(a, 10), Ui.dp(a, 9));
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(Ui.dp(a, 9));
        t.setBackground(d);
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    /** 插件返回的可能是对象 JSON，也可能是被当字符串又转义了一层的 JSON */
    private static JSONObject parseObj(String raw) {
        if (raw == null || raw.isEmpty() || "null".equals(raw)) return null;
        try {
            if (raw.startsWith("\"")) {
                Object v = new org.json.JSONTokener(raw).nextValue();
                if (v instanceof String) raw = (String) v;
            }
            return new JSONObject(raw);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------ 名单编辑

    /** 单张名单的编辑页：列出站点（点一个删一个），顶部「添加站点」 */
    public static void manageList(final MainActivity a, final int which) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;

        final int pad = Ui.dp(a, 12);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);

        View add = addRow(a, which);
        box.addView(add, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(pad, Ui.dp(a, 2), pad, Ui.dp(a, 6));

        ArrayList<String> hosts = get(a, which);
        if (hosts.isEmpty()) {
            TextView empty = new TextView(a);
            empty.setText(which == WHITE ? "还没有放行站点" : "还没有拦截站点");
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            empty.setTextColor(Shell.of(a).sub);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, Ui.dp(a, 18), 0, Ui.dp(a, 10));
            list.addView(empty);
        } else {
            for (final String h : hosts) {
                list.addView(hostRow(a, h, which));
            }
        }
        sv.addView(list, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 300)));

        AlertDialog.Builder b = new AlertDialog.Builder(a);
        b.setTitle(which == WHITE ? "白名单" : "黑名单");
        b.setView(box);
        b.setNegativeButton("完成", null);
        Ui.show(b.create());
    }

    private static View hostRow(final MainActivity a, final String host, final int which) {
        TextView t = new TextView(a);
        t.setText(host);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        t.setTextColor(Shell.of(a).text);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        int pad = Ui.dp(a, 10);
        t.setPadding(pad, pad, pad, pad);
        t.setClickable(true);
        t.setFocusable(true);
        t.setBackground(Ui.pressBackground(a));
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Ui.confirm(a, "从名单移除？", host,
                        which == WHITE ? "移出白名单" : "移出黑名单",
                        new Runnable() {
                            @Override
                            public void run() {
                                remove(a, which, host);
                                Ui.toast(a, "已移除 " + host);
                                manageList(a, which);   // 重建刷新
                            }
                        }, null);
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(a, 1);
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackground(divider(a));
        wrap.addView(t, lp);
        return wrap;
    }

    private static View addRow(final MainActivity a, final int which) {
        TextView t = new TextView(a);
        t.setText("＋ 添加站点");
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        t.setTextColor(Shell.of(a).accent);
        t.setGravity(Gravity.CENTER);
        int pad = Ui.dp(a, 10);
        t.setPadding(0, pad, 0, pad);
        t.setClickable(true);
        t.setFocusable(true);
        t.setBackground(Ui.pressBackground(a));
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                inputHost(a, which);
            }
        });
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackground(divider(a));
        wrap.addView(t, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    private static void inputHost(final MainActivity a, final int which) {
        final int pad = Ui.dp(a, 20);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Ui.dp(a, 6), pad, Ui.dp(a, 2));

        final EditText et = new EditText(a);
        et.setSingleLine(true);
        et.setHint("例如 example.com 或 https://a.example.com/page");
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        et.setInputType(android.text.InputType.TYPE_TEXT_VARIATION_URI);
        box.addView(et);

        AlertDialog.Builder b = new AlertDialog.Builder(a);
        b.setTitle(which == WHITE ? "添加到白名单" : "添加到黑名单");
        b.setView(box);
        b.setNegativeButton("取消", null);
        b.setPositiveButton("添加", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int w) {
                String h = normalize(String.valueOf(et.getText()));
                if (TextUtils.isEmpty(h)) {
                    Ui.toast(a, "站点不能为空");
                    return;
                }
                add(a, which, h);
                Ui.toast(a, "已添加 " + h + " 到"
                        + (which == WHITE ? "白名单" : "黑名单"));
                manageList(a, which);   // 重建刷新
            }
        });
        AlertDialog d = b.create();
        Ui.show(d);
        et.requestFocus();
    }
}
