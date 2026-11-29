package com.shanqiu.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import org.json.JSONObject;

import java.util.List;

/**
 * 视频播放器。两种出场方式：
 *
 *   play()  —— 独立全屏 Activity（黑底 + 系统 MediaController），
 *               适合 mp4 这类「抓到就能直接播」的地址。
 *   embed() —— 叠在网页上原位播（由 Sniffer.playInPage 调）：
 *               页面里那块视频的位置被一个黑块占住，我们把播放器盖在上面，
 *               底下一层网页还在（不动页面 DOM 坐标），关掉就恢复原样。
 *
 * 为什么要有 embed：
 *   网页播放器的全屏按钮走的是「请求浏览器宿主全屏」，而 WebView 默认
 *   不理会这个请求（第三方 iframe 更是完全不认）—— 这就是「点了没反应」。
 *   我们不请求了，直接当宿主自己画全屏：播放器本身就是全屏的，只是位置对齐。
 *
 * 全屏手势：双击画面进 / 出全屏（最常见的习惯），右上角也有按钮。
 */
public final class PlayerActivity extends Activity {

    private static final String EXTRA_URL = "url";
    private static final String EXTRA_TITLE = "title";
    private static final String EXTRA_START = "startMs";

    // ================================================================ 播放列表（队列）

    /** 队列条目：地址 + 名称 + 来源页（加入列队时的网页地址，播放器里可回跳） */
    public static final class Item {
        public final String url;
        public final String title;
        /** 来源页地址；空串表示没有（手输链接 / 本地文件） */
        public final String page;

        public Item(String url, String title) {
            this(url, title, "");
        }

        public Item(String url, String title, String page) {
            this.url = url;
            this.title = TextUtils.isEmpty(title) ? url : title;
            this.page = page == null ? "" : page;
        }
    }

    /** 全局播放队列（进程内；关掉播放器不丢，退出 APP 才清） */
    private static final java.util.ArrayList<Item> QUEUE =
            new java.util.ArrayList<Item>();
    private static int queueIndex = -1;

    /** 队列变动即落盘（用户删了播放列表文件才没）；返回是否写成功 */
    private static boolean persistQueue() {
        Context c = MainActivity.current;
        if (c == null) return false;
        java.util.List<String[]> rows = new java.util.ArrayList<String[]>();
        for (Item it : QUEUE) rows.add(new String[]{it.url, it.title, it.page});
        // 同步写：编辑动作（增/删/改名/清空）必须立刻生效，
        // 异步写的后果是用户删完退出、下次又读回旧文件
        return QueueStore.save(c, rows);
    }

    public static synchronized void setQueue(java.util.List<Item> items, int startIndex) {
        QUEUE.clear();
        if (items != null) QUEUE.addAll(items);
        queueIndex = startIndex >= 0 && startIndex < QUEUE.size() ? startIndex : -1;
        persistQueue();
    }

    public static synchronized void queueAdd(Item it) {
        if (it != null && !TextUtils.isEmpty(it.url)) {
            QUEUE.add(it);
            persistQueue();
        }
    }

    public static synchronized boolean queueRemove(int i) {
        if (i < 0 || i >= QUEUE.size()) return true;
        QUEUE.remove(i);
        if (queueIndex > i) queueIndex--;
        else if (queueIndex == i) queueIndex = Math.min(queueIndex, QUEUE.size() - 1);
        // 只删记录与工作进程：M3U8 清单和缓存分片留在盘上，用户要打包还能用
        return persistQueue();
    }

    public static synchronized boolean queueClear() {
        QUEUE.clear();
        queueIndex = -1;
        return persistQueue();
    }

    public static synchronized java.util.List<Item> queue() {
        return new java.util.ArrayList<Item>(QUEUE);
    }

    public static synchronized int queuePos() {
        return queueIndex;
    }

    /** 当前播完后是否还有下一条 */
    private static synchronized Item nextItem() {
        if (QUEUE.isEmpty()) return null;
        int n = queueIndex + 1;
        if (n >= QUEUE.size()) return null;
        queueIndex = n;
        return QUEUE.get(n);
    }

    /** 独立播放 */
    public static void play(Context c, String url, String title) {
        play(c, url, title, 0, null);
    }

    /**
     * 独立播放（带接力）。
     *
     * @param startMs    网页那边播到的毫秒数
     * @param fromWebUrl 网页那边正在播的地址；和 url 是同一路才用 startMs
     */
    public static void play(Context c, String url, String title,
                            long startMs, String fromWebUrl) {
        if (c == null || TextUtils.isEmpty(url)) return;
        try {
            Intent i = new Intent(c, PlayerActivity.class);
            i.putExtra(EXTRA_URL, url);
            i.putExtra(EXTRA_TITLE, title == null ? "" : title);
            i.putExtra(EXTRA_START, sameMedia(fromWebUrl, url) ? Math.max(0, startMs) : 0);
            if (!(c instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Throwable t) {
            Ui.toast(c, "打不开播放器");
        }
    }

    // ================================================================ 叠在网页上播

    /** 当前那层播放器（同一时间只留一个，换视频先收掉旧的） */
    private static View overlay;
    private static VideoPane overlayVv;

    /* ------------------------------------------------------------
     * 播放交接：网页播到哪儿，壳从哪儿接；壳收工时把进度还回去。
     * 以前两边各播各的（壳叠层 + 网页 video 同时出声），用户听到的是双音轨。
     * ------------------------------------------------------------ */
    /** 开这层播放器的页面（收工时要把进度还给它） */
    private static MainActivity host;
    /** 进这层之前网页在放的那个地址 —— 只跟同一路视频交接进度 */
    private static String handoffUrl;
    /** 收工时要不要把进度还给网页（独立播放器被系统杀掉时就不还） */
    private static boolean returnOnClose = true;

    /**
     * @param anchor 目标区域的屏幕坐标 {x, y, w, h}（由页面里的占位块量出来）
     */
    public static void embed(final MainActivity a, final String url,
                             final String title, final int[] anchor) {
        embed(a, url, title, anchor, 0, null);
    }

    /**
     * @param startMs    从这一毫秒接着播（网页那边播到的位置）
     * @param fromWebUrl 网页那边正在播的地址；和 url 是同一路时才用 startMs
     */
    public static void embed(final MainActivity a, final String url,
                             final String title, final int[] anchor,
                             final long startMs, final String fromWebUrl) {
        if (a == null || TextUtils.isEmpty(url)) return;
        ViewGroup root = a.overlayRoot();
        closeOverlay();
        host = a;
        handoffUrl = sameMedia(fromWebUrl, url) ? fromWebUrl : null;
        returnOnClose = true;
        // 互锁：壳这层占用期间，网页那路锁死（想播也被摁停）
        a.webLock(true);
        final long seekTo = sameMedia(fromWebUrl, url) ? Math.max(0, startMs) : 0;

        // 根布局带系统栏内边距，子 View 的坐标是相对内沿的：
        // 宽高不传（=0）就表示「铺满可用区域」，交给 placeOverlay 去算。
        final int[] rect = anchor == null || anchor.length < 4
                ? new int[]{0, 0, 0, 0} : anchor;

        FrameLayout layer = new FrameLayout(a);
        layer.setBackgroundColor(Color.BLACK);

        final VideoPane vv = new VideoPane(a);
        layer.addView(vv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 顶部：文件名 + 关闭
        LinearLayout top = new LinearLayout(a);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(Ui.dp(a, 14), Ui.dp(a, 8), Ui.dp(a, 8), Ui.dp(a, 8));

        TextView name = new TextView(a);
        name.setText(TextUtils.isEmpty(title) ? url : title);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        name.setTextColor(0xE6FFFFFF);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        top.addView(name, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView full = glass(a, "全屏");
        top.addView(full);

        TextView close = glass(a, "关闭");
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = Ui.dp(a, 8);
        top.addView(close, clp);

        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.TOP;
        // 半透明渐变压一层，免得白字压在亮画面上看不见
        GradientDrawable scrim = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xCC000000, 0x00000000});
        top.setBackground(scrim);
        layer.addView(top, tlp);

        // 底部：进度条 + 时间 + 播放暂停
        LinearLayout bottom = new LinearLayout(a);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setPadding(Ui.dp(a, 12), Ui.dp(a, 6), Ui.dp(a, 12), Ui.dp(a, 8));

        final TextView playBtn = glass(a, "暂停");
        bottom.addView(playBtn);

        final SeekBar sb = new SeekBar(a);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        slp.leftMargin = Ui.dp(a, 10);
        slp.rightMargin = Ui.dp(a, 10);
        bottom.addView(sb, slp);

        final TextView clock = new TextView(a);
        clock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        clock.setTextColor(0xCCFFFFFF);
        clock.setText("00:00 / 00:00");
        bottom.addView(clock);

        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.BOTTOM;
        GradientDrawable scrim2 = new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xCC000000, 0x00000000});
        bottom.setBackground(scrim2);
        layer.addView(bottom, blp);

        // 加载中的转圈
        final ProgressBar spin = new ProgressBar(a);
        spin.setIndeterminate(true);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                Ui.dp(a, 40), Ui.dp(a, 40));
        plp.gravity = Gravity.CENTER;
        layer.addView(spin, plp);

        // 顶部/底部控件点一下才显示，平时让画面干净
        final View[] bars = {top, bottom};
        final boolean[] showing = {true};
        // 手势层：左右半屏上下滑调亮度/音量，水平滑快进快退；
        // 单击显隐控件，双击全屏 / 还原
        vv.setOnTouchListener(gestures(a, vvCtl(vv), layer,
                new Runnable() {
                    @Override
                    public void run() {
                        if (vv.isPlaying()) {
                            showing[0] = !showing[0];
                            for (View b : bars) b.setVisibility(showing[0] ? View.VISIBLE : View.GONE);
                        }
                    }
                },
                new Runnable() {
                    @Override
                    public void run() {
                        doToggleFull(a, rect, layer);
                    }
                }));

        overlay = layer;
        overlayVv = vv;

        placeOverlay(layer, rect, root);
        root.addView(layer);

        full.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doToggleFull(a, rect, layer);
            }
        });
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeAll(a);
            }
        });

        // 播放器自身
        try {
            vv.setVideoURI(Uri.parse(url));
            vv.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer mp) {
                    spin.setVisibility(View.GONE);
                    mp.setLooping(false);
                    sb.setMax(mp.getDuration());
                    // 接着网页那边的进度往下播（同一路视频才 seek）
                    if (seekTo > 0 && seekTo < mp.getDuration() - 1000) {
                        try {
                            vv.seekTo((int) seekTo);
                        } catch (Throwable ignored) {
                        }
                    }
                    vv.start();
                    playBtn.setText("暂停");
                }
            });
            vv.setOnInfoListener(new MediaPlayer.OnInfoListener() {
                @Override
                public boolean onInfo(MediaPlayer mp, int what, int extra) {
                    if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) spin.setVisibility(View.VISIBLE);
                    else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) spin.setVisibility(View.GONE);
                    return false;
                }
            });
            vv.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer mp, int what, int extra) {
                    spin.setVisibility(View.GONE);
                    embedFail(a, url, title);
                    return true;
                }
            });
            vv.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer mp) {
                    playBtn.setText("重播");
                }
            });
        } catch (Throwable t) {
            spin.setVisibility(View.GONE);
            embedFail(a, url, title);
        }

        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    if (vv.isPlaying()) {
                        vv.pause();
                        playBtn.setText("播放");
                    } else {
                        vv.start();
                        playBtn.setText("暂停");
                    }
                } catch (Throwable ignored) {
                }
            }
        });

        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) {
                    try {
                        vv.seekTo(p);
                    } catch (Throwable ignored) {
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
            }
        });

        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (overlay != layer) return;
                try {
                    int cur = vv.getCurrentPosition();
                    int dur = vv.getDuration();
                    if (dur > 0 && sb.getMax() != dur) sb.setMax(dur);
                    sb.setProgress(cur);
                    clock.setText(clockOf(cur) + " / " + clockOf(dur));
                } catch (Throwable ignored) {
                }
                layer.postDelayed(this, 500);
            }
        };
        layer.postDelayed(tick, 500);
    }

    /** 把播放器层贴到目标区域上；宽或高为 0 表示铺满可用区域 */
    private static void placeOverlay(View layer, int[] rect, ViewGroup root) {
        FrameLayout.LayoutParams f;
        ViewGroup.LayoutParams lp = layer.getLayoutParams();
        if (lp instanceof FrameLayout.LayoutParams) {
            f = (FrameLayout.LayoutParams) lp;
        } else {
            f = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        int availW = 0, availH = 0;
        if (root != null) {
            availW = root.getWidth() - root.getPaddingLeft() - root.getPaddingRight();
            availH = root.getHeight() - root.getPaddingTop() - root.getPaddingBottom();
        }
        f.width = rect[2] > 0 ? rect[2] : availW;
        f.height = rect[3] > 0 ? rect[3] : availH;
        f.leftMargin = rect[0];
        f.topMargin = rect[1];
        f.gravity = Gravity.TOP | Gravity.START;
        layer.setLayoutParams(f);
        layer.requestLayout();
    }

    private static void doToggleFull(final Activity a, final int[] rect, View layer) {
        final ViewGroup root = (ViewGroup) layer.getParent();
        if (root == null) return;
        boolean isFull = layer.getTag() != null && Boolean.TRUE.equals(layer.getTag());
        FrameLayout.LayoutParams f = (FrameLayout.LayoutParams) layer.getLayoutParams();
        if (isFull) {
            layer.setTag(null);
            placeOverlay(layer, rect, root);
            try {
                a.getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_VISIBLE);
                a.setRequestedOrientation(android.content.pm.ActivityInfo
                        .SCREEN_ORIENTATION_UNSPECIFIED);
            } catch (Throwable ignored) {
            }
        } else {
            layer.setTag(Boolean.TRUE);
            f.width = ViewGroup.LayoutParams.MATCH_PARENT;
            f.height = ViewGroup.LayoutParams.MATCH_PARENT;
            f.leftMargin = 0;
            f.topMargin = 0;
            layer.setLayoutParams(f);
            try {
                a.getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_FULLSCREEN);
                a.setRequestedOrientation(android.content.pm.ActivityInfo
                        .SCREEN_ORIENTATION_SENSOR);
            } catch (Throwable ignored) {
            }
        }
        layer.bringToFront();
    }

    /** 网页原位播不了：给个明确的出口，别让用户对着黑屏发呆 */
    private static void embedFail(final Activity a, final String url, final String title) {
        AlertDialog d = new AlertDialog.Builder(a)
                .setTitle("这个地址播不了")
                .setMessage("可能是加密流（地址对，但播放时要加解密参数），"
                        + "也可能是格式不支持。\n\n换一种方式试试？")
                .setNegativeButton("复制链接", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int w) {
                        Route.copyText(a, url);
                    }
                })
                .setNeutralButton("独立播放器", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int w) {
                        closeOverlay();
                        play(a, url, title);
                    }
                })
                .setPositiveButton("收起", null)
                .create();
        Ui.show(d);
    }

    /** 叠层是不是还开着（返回键要先收它） */
    public static boolean isOverlayOpen() {
        return overlay != null;
    }

    /** 叫停网页里的播放器并撤掉那层 */
    public static void closeOverlay() {
        View v = overlay;
        VideoPane playing = overlayVv;
        overlay = null;
        overlayVv = null;

        // 先记进度再停：用户从壳播放器退回网页，应该接着刚才那里往下播
        long resumeAt = -1;
        if (playing != null) {
            try {
                resumeAt = playing.getCurrentPosition();
            } catch (Throwable ignored) {
            }
            try {
                playing.stopPlayback();
            } catch (Throwable ignored) {
            }
        }
        if (v != null && v.getParent() instanceof ViewGroup) {
            try {
                ((ViewGroup) v.getParent()).removeView(v);
            } catch (Throwable ignored) {
            }
        }
        // 先解锁再还进度：__vieResumeAt 要让网页重新 play，锁着会被拦
        if (host != null) {
            try {
                host.webLock(false);
            } catch (Throwable ignored) {
            }
        }
        // 还回网页：只还进度，不重新加载页面（同一个播放轨道，只是换窗口）
        if (returnOnClose && host != null && resumeAt > 0) {
            try {
                host.handoffBackToWeb(resumeAt);
            } catch (Throwable ignored) {
            }
        }
        if (overlay == null) {
            returnOnClose = true;
            handoffUrl = null;
        }
    }

    /** 两个地址是不是同一路媒体（只看 host + path，不看查询串和片段时间戳） */
    private static boolean sameMedia(String a, String b) {
        if (TextUtils.isEmpty(a) || TextUtils.isEmpty(b)) return false;
        if (a.equals(b)) return true;
        try {
            Uri ua = Uri.parse(a), ub = Uri.parse(b);
            String ha = ua.getHost(), hb = ub.getHost();
            String pa = ua.getPath(), pb = ub.getPath();
            return ha != null && ha.equalsIgnoreCase(hb)
                    && pa != null && pa.equals(pb);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 网页那边自己开始播了：壳这层让路。
     * 和 closeOverlay 的区别是不归还进度 —— 网页已经在自己播了，
     * 再 seek 一下会把用户刚拖到的位置打断。
     */
    public static void yieldToWeb() {
        View v = overlay;
        VideoPane playing = overlayVv;
        overlay = null;
        overlayVv = null;
        if (playing != null) {
            try {
                playing.stopPlayback();
            } catch (Throwable ignored) {
            }
        }
        if (v != null && v.getParent() instanceof ViewGroup) {
            try {
                ((ViewGroup) v.getParent()).removeView(v);
            } catch (Throwable ignored) {
            }
        }
        if (host != null) {
            try {
                host.webLock(false);
            } catch (Throwable ignored) {
            }
        }
        host = null;
        handoffUrl = null;
        returnOnClose = true;
    }

    /** 网页换页 / 窗口切换时整体收回：撤播放器 + 撤占位块 */
    public static void closeAll(Activity a) {
        closeOverlay();
        if (a instanceof MainActivity) {
            try {
                Sniffer.unembed(((MainActivity) a).currentWeb());
            } catch (Throwable ignored) {
            }
        }
    }

    private static String clockOf(int ms) {
        if (ms < 0) ms = 0;
        int s = ms / 1000;
        return String.format(java.util.Locale.US, "%02d:%02d", s / 60, s % 60);
    }

    /** 半透明玻璃胶囊（播放器界面用，不走主题色：黑底上必须够亮） */
    private static TextView glass(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        t.setTextColor(0xFFFFFFFF);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(c, 12), Ui.dp(c, 6), Ui.dp(c, 12), Ui.dp(c, 6));
        GradientDrawable d = new GradientDrawable();
        d.setColor(0x33FFFFFF);
        d.setCornerRadius(Ui.dp(c, 999));
        t.setBackground(d);
        t.setClickable(true);
        return t;
    }

    // ================================================================ 控件工厂（参考图风格）

    /** 字符按钮：‹ 返回等 */
    private static TextView glyphBtn(Context c, String s, float sp) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(0xFFFFFFFF);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(c, 6), Ui.dp(c, 2), Ui.dp(c, 6), Ui.dp(c, 2));
        t.setClickable(true);
        return t;
    }

    /** 中央大圆按钮：半透明灰底 + 白色字（照参考图） */
    private static TextView roundBtn(Context c, String glyph) {
        TextView t = new TextView(c);
        t.setText(glyph);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        t.setTextColor(0xFFFFFFFF);
        t.setGravity(Gravity.CENTER);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(0x9A666666);
        t.setBackground(d);
        t.setClickable(true);
        return t;
    }

    /** 右侧小圆按钮：锁 / 旋转 / 列表 */
    private static TextView roundBtnSmall(Context c, String glyph) {
        TextView t = new TextView(c);
        t.setText(glyph);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        t.setTextColor(0xE6FFFFFF);
        t.setGravity(Gravity.CENTER);
        int s = Ui.dp(c, 40);
        t.setWidth(s);
        t.setHeight(s);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(0x88444444);
        t.setBackground(d);
        t.setClickable(true);
        return t;
    }

    private static TextView timeTv(Context c) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        t.setTextColor(0xE6FFFFFF);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }

    private static GradientDrawable topScrim() {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x99000000, 0x00000000});
    }

    private static GradientDrawable bottomScrim() {
        return new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xBB000000, 0x00000000});
    }

    // ================================================================ 手势层

    /** 手势阶段：0=还没定性 1=亮度 2=音量 3=快进快退 */
    private static final int G_NONE = 0, G_BRIGHT = 1, G_VOLUME = 2, G_SEEK = 3;

    /** 播放进度控制抽象：VideoView 直接查，WebView 版读桥回传的缓存（同步手势需要同步值） */
    interface Ctl {
        int pos();
        int dur();
        void seekTo(int ms);
    }

    /** VideoView 版 Ctl */
    private static Ctl vvCtl(final VideoPane vv) {
        return new Ctl() {
            @Override public int pos() {
                try { return vv.getCurrentPosition(); } catch (Throwable t) { return 0; }
            }
            @Override public int dur() {
                try { int d = vv.getDuration(); return d > 0 ? d : 0; } catch (Throwable t) { return 0; }
            }
            @Override public void seekTo(int ms) {
                try { vv.seekTo(ms); } catch (Throwable ignored) {}
            }
        };
    }

    /**
     * 播放画面手势（独立播放器与网页叠层共用）：
     *   左半屏上下滑 → 亮度；右半屏上下滑 → 音量；
     *   水平滑 → 快进/快退（松手才 seek，路上只刷提示，不打断画面）；
     *   单击 → onSingleTap（显隐控制条）；双击 → onDoubleTap
     *          （叠层=全屏切换，独立=播放/暂停）。
     *
     * 为什么松手才 seek：拖动途中反复 seek 对 HTTP 流是灾难
     * （每次都要重新发 Range 请求），路上只显示目标位置。
     */
    private static View.OnTouchListener gestures(final Activity a, final Ctl ctl,
            final ViewGroup hudHost, final Runnable onSingleTap, final Runnable onDoubleTap) {
        return gestures(a, ctl, hudHost, onSingleTap, onDoubleTap, true);
    }

    /**
     * consumeAll=false（WebView 版）：没定性成手势的触摸放行给网页，
     * 控制层按钮/进度条才能点；只有定性为亮度/音量/快进快退的滑动才拦截。
     */
    private static View.OnTouchListener gestures(final Activity a, final Ctl ctl,
            final ViewGroup hudHost, final Runnable onSingleTap, final Runnable onDoubleTap,
            final boolean consumeAll) {
        final android.media.AudioManager am = (android.media.AudioManager)
                a.getSystemService(Context.AUDIO_SERVICE);
        final TextView[] hud = {null};
        final int[] mode = {G_NONE};
        final float[] down = {0f, 0f};
        final float[] acc = {0f};          // 手势主轴累计位移
        final int[] seekFrom = {0};        // 水平滑起点对应的时间
        final long[] lastTap = {0};
        final Runnable[] pendingTap = {null};
        // ★ 起始值快照：DOWN 时记一次，MOVE 从起始值线性算，
        //   绝不能每次读「当前值」再叠加（那样越滑越快，一滑就 0→100）
        final float[] startBright = {0.5f};
        final int[] startVol = {0};

        return new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        mode[0] = G_NONE;
                        acc[0] = 0f;
                        down[0] = e.getX();
                        down[1] = e.getY();
                        seekFrom[0] = ctl.pos();
                        startBright[0] = brightness(a);
                        try {
                            startVol[0] = am.getStreamVolume(
                                    android.media.AudioManager.STREAM_MUSIC);
                        } catch (Throwable ignored) {
                        }
                        return consumeAll;

                    case MotionEvent.ACTION_MOVE: {
                        float dx = e.getX() - down[0];
                        float dy = e.getY() - down[1];
                        if (mode[0] == G_NONE) {
                            // 死区：动了 12dp 才定性，免得轻轻一碰就误触发（12dp 手感更灵）
                            if (Math.abs(dx) < Ui.dp(a, 12) && Math.abs(dy) < Ui.dp(a, 12)) {
                                return consumeAll;   // 死区内放行（WebView 控件要拖动）
                            }
                            mode[0] = Math.abs(dx) > Math.abs(dy)
                                    ? G_SEEK
                                    : (e.getX() < v.getWidth() / 2f ? G_BRIGHT : G_VOLUME);
                        }
                        if (mode[0] == G_SEEK) {
                            acc[0] = dx;
                            int dur = ctl.dur();
                            // 步长自适应：整屏宽扫过多大时间段随片长走 ——
                            // 短片 30 秒起、45 分钟剧集一屏约 5 分钟、上限 10 分钟，
                            // 避免长视频「滑半天进度条才动一点」
                            long span = seekSpan(dur);
                            long delta = Math.round(dx / Math.max(1, v.getWidth()) * span);
                            long target = clampMs(seekFrom[0] + delta, dur);
                            hud(a, hudHost, hud,
                                    (delta >= 0 ? "快进 " : "快退 ")
                                            + clockOf((int) Math.abs(delta))
                                            + " · " + clockOf((int) target));
                        } else if (mode[0] == G_BRIGHT) {
                            acc[0] = dy;
                            // 从起始值线性算；滑过 1.5 个屏高才走完 0→100，手感更细腻
                            float span = Math.max(1, v.getHeight()) * 1.5f;
                            float b = startBright[0] + (-dy / span);
                            b = Math.min(1f, Math.max(0.02f, b));
                            WindowManager.LayoutParams wp = a.getWindow().getAttributes();
                            wp.screenBrightness = b;
                            a.getWindow().setAttributes(wp);
                            hud(a, hudHost, hud, "亮度 " + Math.round(b * 100) + "%");
                        } else if (mode[0] == G_VOLUME) {
                            acc[0] = dy;
                            int max = am.getStreamMaxVolume(
                                    android.media.AudioManager.STREAM_MUSIC);
                            // 同上：1.5 屏高走完整个音量区间，一小段滑动只动几格
                            float span = Math.max(1, v.getHeight()) * 1.5f;
                            int nv = Math.round(startVol[0] + (-dy / span) * max);
                            nv = Math.min(max, Math.max(0, nv));
                            try {
                                am.setStreamVolume(
                                        android.media.AudioManager.STREAM_MUSIC, nv, 0);
                            } catch (Throwable ignored) {
                            }
                            hud(a, hudHost, hud, "音量 " + Math.round(nv * 100f / max) + "%");
                        }
                        break;
                    }

                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        if (mode[0] == G_SEEK) {
                            int dur = ctl.dur();
                            long span = seekSpan(dur);
                            long delta = Math.round(acc[0] / Math.max(1, v.getWidth()) * span);
                            long target = clampMs(seekFrom[0] + delta, dur);
                            ctl.seekTo((int) target);
                            hideHud(hudHost, hud);
                            return true;
                        }
                        if (mode[0] != G_NONE) {
                            hideHud(hudHost, hud);
                            return true;
                        }
                        if (!consumeAll) {
                            // WebView 版：没定性 = 普通点击，放行给网页控件自己处理
                            return false;
                        }
                        // 没定性 = 按点击算：单击显隐，双击切换
                        boolean tap = Math.abs(e.getX() - down[0]) < Ui.dp(a, 14)
                                && Math.abs(e.getY() - down[1]) < Ui.dp(a, 14);
                        if (!tap) break;
                        long now = System.currentTimeMillis();
                        if (now - lastTap[0] < 300) {
                            lastTap[0] = 0;
                            if (pendingTap[0] != null) {
                                v.removeCallbacks(pendingTap[0]);   // 撤掉还没生效的单击
                                pendingTap[0] = null;
                            }
                            if (onDoubleTap != null) onDoubleTap.run();
                        } else {
                            lastTap[0] = now;
                            final Runnable r = new Runnable() {
                                @Override
                                public void run() {
                                    pendingTap[0] = null;
                                    if (onSingleTap != null) onSingleTap.run();
                                }
                            };
                            pendingTap[0] = r;
                            // 单击延迟判定：等 320ms 看是不是双击的前半下
                            v.postDelayed(r, 320);
                        }
                        break;
                    }

                    default:
                        break;
                }
                return true;
            }
        };
    }

    private static long clampMs(long ms, int dur) {
        if (dur > 0) return Math.min(Math.max(0, ms), dur - 200);
        return Math.max(0, ms);
    }

    /** 水平滑整屏对应的时间跨度：随片长自适应（30 秒 ~ 10 分钟，默认片长 1/4） */
    private static long seekSpan(int dur) {
        if (dur <= 0) return 90000L;
        long span = dur / 4L;
        return Math.min(600000L, Math.max(30000L, span));
    }

    /** 当前亮度：先看窗口覆盖值，没有（跟随系统）就读系统设置 */
    private static float brightness(Activity a) {
        try {
            float b = a.getWindow().getAttributes().screenBrightness;
            if (b >= 0) return b;
            b = android.provider.Settings.System.getInt(a.getContentResolver(),
                    android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f;
            return b < 0.02f ? 0.02f : Math.min(1f, b);
        } catch (Throwable t) {
            return 0.5f;
        }
    }

    /** 手势 HUD：画面中央的半透明提示块（亮度/音量/快进快退都走它） */
    private static void hud(final Activity a, final ViewGroup host,
            final TextView[] slot, String text) {
        TextView t = slot[0];
        if (t == null) {
            t = new TextView(a);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            t.setTextColor(0xFFFFFFFF);
            t.setGravity(Gravity.CENTER);
            t.setPadding(Ui.dp(a, 16), Ui.dp(a, 10), Ui.dp(a, 16), Ui.dp(a, 10));
            GradientDrawable d = new GradientDrawable();
            d.setColor(0xB3000000);
            d.setCornerRadius(Ui.dp(a, 10));
            t.setBackground(d);
            host.addView(t, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER));
            slot[0] = t;
        }
        t.setText(text);
        t.setVisibility(View.VISIBLE);
    }

    private static void hideHud(final ViewGroup host, final TextView[] slot) {
        final TextView t = slot[0];
        if (t == null) return;
        host.postDelayed(new Runnable() {
            @Override
            public void run() {
                t.setVisibility(View.GONE);
            }
        }, 500);
    }

    // ================================================================ 独立播放（Activity）

    /**
     * 播放内核：系统 MediaPlayer（VideoView）。
     *
     * 为什么不再用 WebView + hls.js：Android WebView 没有 MSE（MediaSource），
     * hls.js 完全依赖 MSE —— 桌面 Chromium 上测着是通的，装进真机就黑屏，
     * 这正是「独立播放器一直播不了 M3U8」的根因。系统播放器从 API 14 起
     * 原生支持 HLS（ts 分片、AES-128 都能解），交给它才是能播的那条路。
     *
     * 两条地址按顺序试：
     *   1. 原地址直连（最快，嗅探来的链接多数能直连）；
     *   2. 失败 → 走本地代理（带页面 UA / Referer，专门对付防盗链），只试一次。
     */
    private VideoPane vv;
    private String url;
    private String title;
    /** 从网页那边接过来的进度（毫秒），0 表示从头播 */
    private long startMs;
    /** 页面实例：收工时把进度还给它 */
    private MainActivity returnTo;

    private volatile int curMs = 0, durMs = 0;
    private boolean locked = false;
    private boolean orientationManual = false;   // 用户手动切过方向后，不再自动判定
    private boolean land = false;
    private boolean controlsShown = true;
    private boolean failed = false;
    private boolean prepared = false;            // 这一路地址已经出画面
    private long playSeq = 0;                    // 换源序号：旧保险丝不许打新请求

    private FrameLayout root;
    private View topBar, bottomBar, centerBox, lockPill;
    private TextView titleTv, orientTv, clockTv, prevTv, nextTv, modeTv;
    /** 底栏「➕ 列表」按钮：只入播放列表（1.0.29 起不再缓存） */
    private TextView addBtn;
    private FrameLayout bigBtn;
    private android.widget.ImageView bigIcon;
    private SeekBar seek;
    private ProgressBar spin;
    private AlertDialog panel;
    /** 开播 2.6 秒后自动收控件，画面干净（点一下再出来） */
    private final Runnable autoHide = new Runnable() {
        @Override public void run() {
            if (locked || !controlsShown) return;
            controlsShown = false;
            applyControls();
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        url = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_URL);
        title = getIntent() == null ? "" : getIntent().getStringExtra(EXTRA_TITLE);
        startMs = getIntent() == null ? 0 : getIntent().getLongExtra(EXTRA_START, 0);
        returnTo = MainActivity.current;
        live = this;
        if (returnTo != null) returnTo.webLock(true);   // 互锁：独立播放期间锁住网页
        if (TextUtils.isEmpty(url)) {
            finish();
            return;
        }
        // 播放列表落盘：优先读文件，没文件才补当前条
        synchronized (PlayerActivity.class) {
            if (QUEUE.isEmpty()) {
                List<String[]> saved = QueueStore.load(this);
                if (!saved.isEmpty()) {
                    for (String[] it : saved) {
                        QUEUE.add(new Item(it[0], it[1], it.length > 2 ? it[2] : ""));
                    }
                    queueIndex = 0;
                    for (int i = 0; i < QUEUE.size(); i++) {
                        if (QUEUE.get(i).url.equals(url)) { queueIndex = i; break; }
                    }
                } else {
                    queueIndex = 0;
                    QUEUE.add(new Item(url, title));
                }
            }
        }

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(Color.BLACK);
            getWindow().setNavigationBarColor(Color.BLACK);
        }
        hideBars();
        buildUi();
        playUrl(url);
    }

    // ------------------------------------------------------------ 界面

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        vv = new VideoPane(this);
        root.addView(vv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- 控件层（整层不拦截触摸，只有按钮自己吃事件） ----
        FrameLayout ctl = new FrameLayout(this);

        // 顶栏：返回 + 标题 + 横竖屏
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 10));
        top.setBackground(topScrim());

        TextView back = glyphBtn(this, "‹", 30f);
        back.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), Ui.dp(this, 4));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        top.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 40)));

        titleTv = new TextView(this);
        titleTv.setText(TextUtils.isEmpty(title) ? url : title);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        titleTv.setTextColor(0xE6FFFFFF);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = Ui.dp(this, 2);
        top.addView(titleTv, tlp);

        // 显示模式：适应 → 拉伸 → 裁剪 → 16:9(竖屏 9:16)，点一次换一个
        modeTv = glass(this, VideoPane.modeName(vv.displayMode(), land));
        modeTv.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cycleMode(); }
        });
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.rightMargin = Ui.dp(this, 8);
        top.addView(modeTv, mlp);

        orientTv = glass(this, "横屏");
        orientTv.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleOrientation(); }
        });
        top.addView(orientTv);

        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.gravity = Gravity.TOP;
        ctl.addView(top, topLp);
        topBar = top;

        // 中央：上一集 + 大圆 + 下一集
        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.HORIZONTAL);
        center.setGravity(Gravity.CENTER);

        prevTv = roundBtnSmall(this, "‹‹");
        prevTv.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { step(-1); }
        });
        center.addView(prevTv, new LinearLayout.LayoutParams(
                Ui.dp(this, 46), Ui.dp(this, 46)));

        bigBtn = new FrameLayout(this);
        GradientDrawable bgBig = new GradientDrawable();
        bgBig.setShape(GradientDrawable.OVAL);
        bgBig.setColor(0xD9FFFFFF);   // 白 85%，黑图标
        bigBtn.setBackground(bgBig);
        bigBtn.setClickable(true);
        bigIcon = new android.widget.ImageView(this);
        bigIcon.setImageResource(android.R.drawable.ic_media_play);
        bigIcon.setColorFilter(0xFF111111);
        bigBtn.addView(bigIcon, new FrameLayout.LayoutParams(
                Ui.dp(this, 34), Ui.dp(this, 34), Gravity.CENTER));
        bigBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggle(); }
        });
        LinearLayout.LayoutParams bigLp = new LinearLayout.LayoutParams(
                Ui.dp(this, 84), Ui.dp(this, 84));
        bigLp.leftMargin = Ui.dp(this, 34);
        bigLp.rightMargin = Ui.dp(this, 34);
        center.addView(bigBtn, bigLp);

        nextTv = roundBtnSmall(this, "››");
        nextTv.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { step(1); }
        });
        center.addView(nextTv, new LinearLayout.LayoutParams(
                Ui.dp(this, 46), Ui.dp(this, 46)));

        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.gravity = Gravity.CENTER;
        ctl.addView(center, cLp);
        centerBox = center;

        // 底栏：进度条 + 时间 + 列表 + 锁
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16),
                Ui.dp(this, 12) + (Build.VERSION.SDK_INT >= 21 ? 0 : 0));
        bottom.setBackground(bottomScrim());

        seek = new SeekBar(this);
        seek.setMax(1000);
        seek.setPadding(0, 0, 0, 0);
        bottom.addView(seek, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 40));
        rowLp.topMargin = Ui.dp(this, 2);
        bottom.addView(row, rowLp);

        clockTv = timeTv(this);
        clockTv.setText("00:00 / 00:00");
        row.addView(clockTv);

        View spacer = new View(this);
        row.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        // 「➕ 列表」：用户要求「播放界面设置一个增加列表按钮」。
        // 这是唯一的缓存入口 —— 只有加进列表才缓存、才写进「下载」页；
        // 嗅探窗口的 ▶ 和手输直链都只播不入列队、不缓存。
        addBtn = glyphBtn(this, "➕", 15f);
        addBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { addCurrentToList(); }
        });
        row.addView(addBtn, new LinearLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 40)));

        TextView listBtn = glyphBtn(this, "☰", 17f);
        listBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showQueue(); }
        });
        row.addView(listBtn, new LinearLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 40)));

        TextView lockBtn = glyphBtn(this, "🔒", 14f);
        lockBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setLocked(!locked); }
        });
        row.addView(lockBtn, new LinearLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 40)));

        FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.gravity = Gravity.BOTTOM;
        ctl.addView(bottom, bLp);
        bottomBar = bottom;

        // 加载圈
        spin = new ProgressBar(this);
        spin.setIndeterminate(true);
        FrameLayout.LayoutParams sLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 42), Ui.dp(this, 42), Gravity.CENTER);
        ctl.addView(spin, sLp);

        // 锁定时屏幕左侧常亮的一把小锁（点它解锁）
        lockPill = roundBtnSmall(this, "🔒");
        ((TextView) lockPill).setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        lockPill.setVisibility(View.GONE);
        lockPill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setLocked(false); }
        });
        FrameLayout.LayoutParams lLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 40), Ui.dp(this, 40));
        lLp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        lLp.leftMargin = Ui.dp(this, 12);
        ctl.addView(lockPill, lLp);

        root.addView(ctl, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 手势：亮度 / 音量 / 快进快退在原生；单击显隐控件，双击播放暂停
        vv.setOnTouchListener(gestures(this, vvCtl(vv), root,
                new Runnable() {
                    @Override public void run() {
                        if (locked) {
                            Ui.toast(PlayerActivity.this, "已锁定 · 点左侧小锁解锁");
                            return;
                        }
                        controlsShown = !controlsShown;
                        applyControls();
                    }
                },
                new Runnable() {
                    @Override public void run() { toggle(); }
                }));

        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (!fromUser) return;
                int dur = durMs > 0 ? durMs : (int) Math.max(0, safeDuration());
                if (dur > 0) {
                    clockTv.setText(clockOf(p * dur / 1000) + " / " + clockOf(dur));
                }
            }

            @Override public void onStartTrackingTouch(SeekBar s) {
            }

            @Override public void onStopTrackingTouch(SeekBar s) {
                int dur = durMs > 0 ? durMs : (int) Math.max(0, safeDuration());
                if (dur <= 0) return;
                int ms = s.getProgress() * dur / 1000;
                try {
                    vv.seekTo(ms);
                    curMs = ms;
                } catch (Throwable ignored) {
                }
            }
        });

        setContentView(root);
        applyControls();
        startTick();
    }

    /** 控件显隐（锁定时整层收掉，只留左侧小锁） */
    private void applyControls() {
        boolean show = controlsShown && !locked;
        topBar.setVisibility(show ? View.VISIBLE : View.GONE);
        bottomBar.setVisibility(show ? View.VISIBLE : View.GONE);
        centerBox.setVisibility(show ? View.VISIBLE : View.GONE);
        lockPill.setVisibility(locked ? View.VISIBLE : View.GONE);
    }

    private void setLocked(boolean on) {
        locked = on;
        applyControls();
        Ui.toast(this, on ? "已锁定 · 点左侧小锁解锁" : "已解锁");
    }

    private void toggleOrientation() {
        orientationManual = true;
        land = !land;
        setOrientation(land);
        orientTv.setText(land ? "竖屏" : "横屏");
    }

    // ------------------------------------------------------------ 播放

    /** 本机假协议统一成能被 MediaPlayer 打开的地址；http(s) 原样直连 */
    private String prepareUrl(String u) {
        if (u == null) return null;
        if (u.startsWith("file://shandianqiu")) {
            try {
                String p = LocalProxy.fsPathFromFake(u);
                if (p != null) {
                    LocalProxy.start(this,
                            returnTo == null ? null : returnTo.userAgent(),
                            returnTo == null ? null : returnTo.pageUrl());
                    return LocalProxy.fsUrl(p);
                }
            } catch (Throwable ignored) {
            }
        }
        // 1.0.29 起独立播放器只做直链：不再把地址塞给内置代理去转，
        // 也不再顺手落盘缓存（缓存模块整个已删除）。
        return u;
    }

    private void playUrl(String raw) {
        if (TextUtils.isEmpty(raw)) return;
        final String u = prepareUrl(raw);
        url = raw;
        failed = false;
        prepared = false;
        curMs = 0;
        durMs = 0;
        final long mySeq = ++playSeq;
        spin.setVisibility(View.VISIBLE);
        setPlaying(false);
        titleTv.setText(TextUtils.isEmpty(title) ? u : title);
        try {
            vv.stopPlayback();
        } catch (Throwable ignored) {
        }
        // 带 query 的 m3u8（…/index_domain.m3u8?260203）：安卓 MediaPlayer 只看
        // 地址结尾判断 HLS，query 一挂上就认不出，直接报「无法播放」。
        // 先把清单拉成本地 .m3u8（相对地址改绝对、只几 KB），分片照旧直连源站。
        if (HlsShim.isHls(u) && (u.startsWith("http://") || u.startsWith("https://"))) {
            final String ua = returnTo == null ? null : returnTo.userAgent();
            final String page = returnTo == null ? null : returnTo.pageUrl();
            new Thread(new Runnable() {
                @Override public void run() {
                    final String local = HlsShim.localize(PlayerActivity.this, u, ua, page);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (mySeq != playSeq || isFinishing()) return;
                            startPlay(mySeq, local == null ? u : local);
                        }
                    });
                }
            }, "hls-shim").start();
            return;
        }
        startPlay(mySeq, u);
    }

    /** 真正挂地址起播；10 秒还没出画面就判失败（不再换代理重试） */
    private void startPlay(final long mySeq, final String u) {
        if (mySeq != playSeq || isFinishing()) return;
        if (!openDataSource(u)) {
            fail();
            return;
        }
        root.postDelayed(new Runnable() {
            @Override public void run() {
                if (mySeq != playSeq || prepared || failed || isFinishing()) return;
                failed = true;
                fail();
            }
        }, 10000);
    }

    /** 给 VideoView 挂上地址与回调；返回 false 表示这一路没起来 */
    private boolean openDataSource(final String u) {
        try {
            vv.setVideoURI(Uri.parse(u));
        } catch (Throwable t) {
            return false;
        }
        vv.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer mp) {
                prepared = true;
                spin.setVisibility(View.GONE);
                mp.setLooping(false);
                durMs = mp.getDuration();
                // 视频宽高比自动判横竖屏（用户没手动切过才生效）
                try {
                    int vw = mp.getVideoWidth(), vh = mp.getVideoHeight();
                    if (!orientationManual && vw > 0 && vh > 0) {
                        land = vw >= vh;
                        setOrientation(land);
                        orientTv.setText(land ? "竖屏" : "横屏");
                    }
                } catch (Throwable ignored) {
                }
                try {
                    vv.setLandscape(land);
                } catch (Throwable ignored) {
                }
                if (startMs > 0 && startMs < durMs - 1000) {
                    try {
                        vv.seekTo((int) startMs);
                        curMs = (int) startMs;
                    } catch (Throwable ignored) {
                    }
                }
                startMs = 0;
                vv.start();
                setPlaying(true);
                if (root != null) {
                    root.removeCallbacks(autoHide);
                    root.postDelayed(autoHide, 2600);
                }
            }
        });
        vv.setOnInfoListener(new MediaPlayer.OnInfoListener() {
            @Override
            public boolean onInfo(MediaPlayer mp, int what, int extra) {
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                    spin.setVisibility(View.VISIBLE);
                } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                    spin.setVisibility(View.GONE);
                }
                return false;
            }
        });
        vv.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mp, int what, int extra) {
                spin.setVisibility(View.GONE);
                failed = true;
                fail();
                return true;
            }
        });
        vv.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(MediaPlayer mp) {
                setPlaying(false);
                Item next = nextItem();
                if (next != null) {
                    playItem(next);
                    Ui.toast(PlayerActivity.this, "下一集 · " + next.title);
                }
            }
        });
        return true;
    }

    private void playItem(Item it) {
        url = it.url;
        title = it.title;
        startMs = 0;
        playUrl(it.url);
    }

    // ================================================================ 列表 / 缓存入口

    /**
     * 迟到的进度校正（网页那边回话晚了几百毫秒）。
     *
     * 全屏按钮已经不等网页、当场起播了；如果网页随后报来一个更准的进度，
     * 这里只「微调位置」，不重新起播 —— 用户看不到二次加载。
     * 只在当前播的确实是同一条地址时才动。
     */
    public static void nudgeSeek(final String forUrl, final long ms) {
        final PlayerActivity a = live;
        if (a == null || ms <= 0) return;
        a.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (a.isFinishing() || !a.prepared || a.url == null) return;
                if (!sameMedia(forUrl, a.url)) return;
                if (Math.abs(ms - a.curMs) < 1500) return;   // 差得不多，别抖
                try {
                    a.vv.seekTo((int) ms);
                    a.curMs = (int) ms;
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /** 当前这个 Activity 实例（静态方法要回调到界面用） */
    private static PlayerActivity live;

    /**
     * 「➕ 列表」：把正在播的这条加进播放列表。
     *
     * 1.0.29 起入列队就只是入列队 —— 不再顺手缓存（缓存模块已整体删除），
     * 也不写下载记录。要离线保存请用嗅探面板的「⬇ 下载」交给外部下载工具。
     */
    private void addCurrentToList() {
        if (TextUtils.isEmpty(url)) return;
        String t = TextUtils.isEmpty(title) ? nameFromUrl(url) : title;
        for (Item it : queue()) {
            if (it.url.equals(url)) {
                Ui.toast(this, "这条已经在列表里了");
                return;
            }
        }
        queueAdd(new Item(url, t, returnTo == null ? "" : returnTo.pageUrl()));
        flash(addBtn, "✓");
        Ui.toast(this, "已加入播放列表");
    }

    /** 按钮按一下闪个勾，给用户即时反馈 */
    private static void flash(final TextView b, final String done) {
        if (b == null) return;
        final CharSequence old = b.getText();
        b.setText(done);
        b.postDelayed(new Runnable() {
            @Override public void run() {
                b.setText(old);
            }
        }, 1200);
    }

    private void toggle() {
        try {
            if (vv.isPlaying()) {
                vv.pause();
                setPlaying(false);
            } else {
                if (durMs > 0 && curMs >= durMs - 500) vv.seekTo(0);
                vv.start();
                setPlaying(true);
            }
        } catch (Throwable ignored) {
        }
    }

    private void setPlaying(boolean playing) {
        bigIcon.setImageResource(playing
                ? android.R.drawable.ic_media_pause
                : android.R.drawable.ic_media_play);
    }

    private long safeDuration() {
        try {
            int d = vv.getDuration();
            return d > 0 ? d : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 500ms 心跳：进度、时间、缓冲圈 */
    private void startTick() {
        root.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (root == null || isFinishing()) return;
                try {
                    int cur = vv.getCurrentPosition();
                    int dur = safeDuration() > 0 ? (int) safeDuration() : durMs;
                    curMs = cur;
                    if (dur > 0) durMs = dur;
                    if (dur > 0 && !seek.isPressed()) {
                        seek.setProgress((int) (cur * 1000L / dur));
                    }
                    clockTv.setText(clockOf(cur) + " / " + clockOf(dur));
                } catch (Throwable ignored) {
                }
                root.postDelayed(this, 500);
            }
        }, 500);
    }

    /** 队列内手动切集：dir=-1 上一集 / 1 下一集（边界给提示，不循环） */
    private void step(int dir) {
        int target;
        synchronized (PlayerActivity.class) { target = queueIndex + dir; }
        if (target < 0) {
            Ui.toast(this, "已经是第一集了");
            return;
        }
        List<Item> items = queue();
        if (target >= items.size()) {
            Ui.toast(this, "已经是最后一集了");
            return;
        }
        synchronized (PlayerActivity.class) { queueIndex = target; }
        playItem(items.get(target));
        Ui.toast(this, (dir < 0 ? "上一集 · " : "下一集 · ") + items.get(target).title);
    }

    private void setOrientation(boolean landscape) {
        try {
            setRequestedOrientation(landscape
                    ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
        } catch (Throwable ignored) {}
        // 比例模式跟着横竖屏走：横屏 16:9、竖屏 9:16
        try {
            if (vv != null) vv.setLandscape(landscape);
            if (modeTv != null) modeTv.setText(VideoPane.modeName(vv.displayMode(), landscape));
        } catch (Throwable ignored) {
        }
    }

    /** 显示模式按钮：点一次换一个（适应 → 拉伸 → 裁剪 → 16:9/9:16） */
    private void cycleMode() {
        if (vv == null) return;
        int m = vv.cycleDisplayMode();
        if (modeTv != null) modeTv.setText(VideoPane.modeName(m, land));
        Ui.toast(this, "画面：" + VideoPane.modeName(m, land));
    }

    private void leftHint(String text) {
        Ui.toast(this, text);
    }

    // ------------------------------------------------------------ 播放列表

    /** 播放列表面板：可跳转、改名、删除单条、添加链接、清空（全部落盘） */
    private void showQueue() {
        final List<Item> items = queue();
        if (items.isEmpty()) {
            Ui.toast(this, "播放列表是空的 · 从嗅探面板点 ➕ 加入");
            return;
        }
        final int pad = Ui.dp(this, 8);
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Ui.dp(this, 4), pad, Ui.dp(this, 4));
        final int cur = queuePos();

        for (int i = 0; i < items.size(); i++) {
            final int idx = i;
            final Item it = items.get(i);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(pad, pad, pad, pad);

            TextView name = new TextView(this);
            name.setText((i == cur ? "\u25B6 " : "   ") + (i + 1) + ". " + it.title);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            name.setTextColor(i == cur ? 0xFF2B5FD9 : 0xDDFFFFFF);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.addView(name, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            row.addView(miniBtn(this, "改名", new Runnable() {
                @Override public void run() { renameQueueItem(idx, it); }
            }));
            // 来源页：加入列队时记下的网页地址，点一下跳回去
            if (!TextUtils.isEmpty(it.page)) {
                TextView src = miniBtn(this, "来源", new Runnable() {
                    @Override public void run() {
                        final MainActivity m = MainActivity.current;
                        if (m == null) {
                            Route.copyText(PlayerActivity.this, it.page);
                            Ui.toast(PlayerActivity.this, "已复制来源页链接");
                            return;
                        }
                        Ui.confirm(PlayerActivity.this, "打开来源页", it.page,
                                "打开", new Runnable() {
                                    @Override
                                    public void run() {
                                        finish();
                                        m.openInside(it.page);
                                    }
                                }, null);
                    }
                });
                row.addView(src);
            }
            row.addView(miniBtn(this, "删除", new Runnable() {
                @Override
                public void run() {
                    boolean ok = queueRemove(idx);
                    // 只删记录与工作进程：M3U8 与缓存分片留在盘上
                    Ui.toast(PlayerActivity.this, ok ? "已删除"
                            : "删除失败：列表文件写不进去");
                    rebuiltQueue();
                }
            }));
            box.addView(row);

            // 点标题跳集
            name.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    synchronized (PlayerActivity.class) { queueIndex = idx; }
                    playItem(it);
                }
            });
        }

        TextView tail = new TextView(this);
        tail.setText("点标题播放 · 改名/删除在条目右侧");
        tail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tail.setTextColor(0x66FFFFFF);
        tail.setPadding(pad, pad, pad, pad);
        box.addView(tail);

        LinearLayout acts = new LinearLayout(this);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        acts.setGravity(Gravity.CENTER);
        acts.addView(miniBtn(this, "添加链接", new Runnable() {
            @Override public void run() { addQueueLink(); }
        }));
        acts.addView(miniBtn(this, "清空列表", new Runnable() {
            @Override public void run() {
                boolean ok = queueClear();
                // 只清记录：缓存分片与 M3U8 留在盘上，外部工具照样能打包
                Ui.toast(PlayerActivity.this, ok ? "播放列表已清空"
                        : "清空失败：列表文件写不进去");
                rebuiltQueue();
            }
        }));
        box.addView(acts);

        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        panel = Ui.show(new AlertDialog.Builder(this)
                .setTitle("播放列表（" + items.size() + "）")
                .setView(sv)
                .setNegativeButton("关闭", null)
                .create());
    }

    private void rebuiltQueue() {
        try {
            if (panel != null && panel.isShowing()) panel.dismiss();
        } catch (Throwable ignored) {
        }
        panel = null;
        // 等旧窗口收干净再弹新的，避免同 id 窗口叠加
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                new Runnable() {
                    @Override public void run() {
                        if (!isFinishing() && !isDestroyed()) showQueue();
                    }
                }, 120);
    }

    /** 面板小按钮 */
    private static TextView miniBtn(final Activity a, String text, final Runnable act) {
        TextView b = new TextView(a);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        b.setTextColor(0xFF2B5FD9);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dp(a, 10), Ui.dp(a, 4), Ui.dp(a, 10), Ui.dp(a, 4));
        GradientDrawable d = new GradientDrawable();
        d.setColor(0x142B5FD9);
        d.setCornerRadius(Ui.dp(a, 8));
        b.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(a, 6);
        b.setLayoutParams(lp);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { act.run(); }
        });
        return b;
    }

    /** 改名：输入框替换标题，落盘 */
    private void renameQueueItem(final int idx, final Item it) {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setText(it.title);
        et.setSelection(et.getText().length());
        Ui.show(new AlertDialog.Builder(this)
                .setTitle("改名")
                .setView(et)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String t = et.getText().toString().trim();
                        if (TextUtils.isEmpty(t)) return;
                        boolean ok;
                        synchronized (PlayerActivity.class) {
                            QUEUE.set(idx, new Item(it.url, t, it.page));
                            ok = persistQueue();
                        }
                        Ui.toast(PlayerActivity.this, ok ? "已改名" : "改名失败：列表文件写不进去");
                        if (ok) rebuiltQueue();
                    }
                })
                .setNegativeButton("取消", null)
                .create());
    }

    /** 添加：粘贴一条链接入队 */
    private void addQueueLink() {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setHint("粘贴视频链接（m3u8 / mp4）");
        Ui.show(new AlertDialog.Builder(this)
                .setTitle("添加到播放列表")
                .setView(et)
                .setPositiveButton("添加", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String u = et.getText().toString().trim();
                        if (TextUtils.isEmpty(u)) return;
                        queueAdd(new Item(u, nameFromUrl(u)));
                        Ui.toast(PlayerActivity.this, "已加入列表");
                    }
                })
                .setNegativeButton("取消", null)
                .create());
    }

    /** 从地址取末段当名字 */
    private static String nameFromUrl(String u) {
        try {
            String p = u.split("\\?")[0];
            int s = p.lastIndexOf('/');
            return s >= 0 && s < p.length() - 1 ? p.substring(s + 1) : u;
        } catch (Throwable t) {
            return u;
        }
    }

    /** 播不了：不装作没事，给几条能走的路 */
    private void fail() {
        if (isFinishing()) return;
        spin.setVisibility(View.GONE);
        TextView tip = new TextView(this);
        tip.setText("这个地址内置播放器打不开。\n"
                + "常见原因：链接带时效签名（过期了）、需要网页里的加密参数、"
                + "或是 fMP4 封装（系统解码器不支持）。");
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tip.setTextColor(0xFF333333);
        int pad = Ui.dp(this, 20);
        tip.setPadding(pad, Ui.dp(this, 10), pad, 0);
        Ui.show(new AlertDialog.Builder(this)
                .setTitle("播放失败")
                .setView(tip)
                .setPositiveButton("重试", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        failed = false;
                        playUrl(url);
                    }
                })
                .setNeutralButton("复制链接", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        Route.copyText(PlayerActivity.this, url);
                    }
                })
                .setNegativeButton("用其他应用打开", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        try {
                            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                            AppPicker.show(PlayerActivity.this, i, "用其他应用打开");
                        } catch (Throwable t) {
                            Ui.toast(PlayerActivity.this, "没有能打开这个地址的应用");
                        }
                    }
                })
                .create());
    }

    private void hideBars() {
        try {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onBackPressed() {
        finish();
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            if (vv != null && vv.isPlaying()) vv.pause();
        } catch (Throwable ignored) {
        }
        // 离开独立播放器 = 把画面还给网页，进度接着来
        handBack();
    }

    /** 把当前进度还给网页（只还一次，避免 onPause/onDestroy 重复触发） */
    private void handBack() {
        if (returnTo == null) return;
        long at = curMs;
        try {
            if (vv != null) {
                int p = vv.getCurrentPosition();
                if (p > 0) at = p;
            }
        } catch (Throwable ignored) {
        }
        MainActivity a = returnTo;
        returnTo = null;
        try {
            if (a != null) a.webLock(false);   // 先解锁，网页才能接着播
        } catch (Throwable ignored) {
        }
        if (at > 0) {
            try {
                a.handoffBackToWeb(at);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onDestroy() {
        if (live == this) live = null;
        try {
            if (vv != null) vv.stopPlayback();
        } catch (Throwable ignored) {
        }
        closeOverlay();
        super.onDestroy();
    }
}
