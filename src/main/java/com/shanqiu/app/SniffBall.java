package com.shanqiu.app;

import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * 原生嗅探球：页面嗅到视频资源后亮出，点开原生嗅探面板。
 *
 * 第七轮改造（修「这回嗅探按钮没了」）：
 *   · 定位 —— 之前用 Gravity.START + setX(dockX())，而 setX 依赖
 *     ball.getWidth()，初始 post 跑在首次布局之前宽度是 0，
 *     x = 屏宽 - 8dp，40dp 的球被推到屏幕外只露 8dp 边 = 看不见。
 *     现在改回 Gravity.END + rightMargin：贴边交给 FrameLayout 排，
 *     不依赖任何测量结果，旋转/布局变化都自动保持贴边；
 *     垂直方向用 OnLayoutChangeListener 在量到尺寸后落位，只上下拖。
 *   · 显隐 —— 跟着「嗅探活动」走：Sniffer.activityEpoch() 只在
 *     出现新地址时 +1。有新活动 → 亮出并给一分钟；一分钟内没点没拖、
 *     也没新地址进来 → 收起；再出现新地址 → 再亮一分钟。
 *     （1.0.23 的写法是「收起后下个心跳只要还有旧条目就再亮」，
 *     等于永远亮着，不符合「无操作一分钟就隐藏」。）
 *
 * 外观沿用 1.0.11 规格：圆底 + 数字外一圈白边，常亮不淡化。
 */
public final class SniffBall {

    private SniffBall() {
    }

    private static TextView ball;
    private static MainActivity host;
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final long TICK = ShellEngine.HEARTBEAT_MS;
    /** 亮出后无操作多久收起 */
    private static final long IDLE_MS = 60_000L;
    /** 贴边留的空隙：球右边缘离屏幕边 8dp，太贴了不好按 */
    private static final int DOCK_DP = 8;
    /** 上次看到的活动号 / 条数：判断「有没有新活动」用 */
    private static long lastEpoch = 0;
    private static int lastCount = 0;
    private static boolean placed = false;
    private static final Runnable idleHide = new Runnable() {
        @Override public void run() {
            hide();
        }
    };
    private static final Runnable tick = new Runnable() {
        @Override
        public void run() {
            final MainActivity a = host;
            if (a == null || a.isFinishing()) return;
            refresh(a);
            UI.postDelayed(this, TICK);
        }
    };

    public static void attach(MainActivity a) {
        detach();
        if (a == null || a.overlayRoot() == null) return;
        host = a;
        lastCount = 0;
        lastEpoch = Sniffer.activityEpoch();   // 启动那刻之前的都不算新活动
        placed = false;
        ball = new TextView(a);
        ball.setText("0");
        ball.setTextSize(13f);
        ball.setTextColor(Color.WHITE);
        ball.setTypeface(null, Typeface.BOLD);
        ball.setGravity(Gravity.CENTER);
        ball.setAlpha(0.95f);
        // 圆底 + 白圈：外描边 2dp 白色，内部深色玻璃
        android.graphics.drawable.GradientDrawable bg =
                new android.graphics.drawable.GradientDrawable();
        bg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        bg.setColor(0x88000000);
        bg.setStroke(Ui.dp(a, 2), Color.WHITE);
        ball.setBackground(bg);
        ball.setVisibility(View.GONE);

        // 贴边交给布局：Gravity.END + 右边距 8dp，不依赖测量，永远贴右。
        // 垂直位置等量到尺寸再落位（OnLayoutChangeListener，见下）。
        final FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Ui.dp(a, 40), Ui.dp(a, 40));
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.rightMargin = Ui.dp(a, DOCK_DP);
        a.overlayRoot().addView(ball, lp);

        // 量到尺寸后落位：右侧黄金分割点；之后每次布局变化（转屏、insets）
        // 把当前 Y 夹回可视区，避免球被顶出屏幕
        ball.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                 int ol, int ot, int or2, int ob) {
                if (v.getHeight() <= 0) return;
                View root = (View) v.getParent();
                if (root == null || root.getHeight() <= 0) return;
                if (!placed) {
                    placed = true;
                    v.setY(defaultY(root, v));
                } else {
                    v.setY(clampY(root, v, v.getY()));
                }
            }
        });

        // 拖动：按住就挪（只上下）；位移小于阈值按点击算（弹嗅探面板）。
        // 不用 OnClickListener——拖动结束的 UP 会被系统当 click，误弹面板。
        ball.setOnTouchListener(new View.OnTouchListener() {
            private float downY, ballY;
            private boolean dragged;

            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downY = e.getRawY();
                        ballY = v.getY();
                        dragged = false;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dy = e.getRawY() - downY;
                        if (!dragged && Math.abs(dy) < Ui.dp(host, 6)) return true;
                        dragged = true;
                        View root = (View) v.getParent();
                        float ny = ballY + dy;
                        if (root != null) ny = clampY(root, v, ny);
                        v.setY(ny);
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                        if (dragged) {
                            View root = (View) v.getParent();
                            if (root != null) v.setY(clampY(root, v, v.getY()));
                            armIdle();          // 挪了一下也算操作
                        } else if (host != null) {
                            armIdle();          // 点开面板 = 用户查看过了
                            Sniffer.show(host);
                        }
                        return true;
                    default:
                        return true;
                }
            }
        });
        UI.postDelayed(tick, TICK);
    }

    public static void detach() {
        UI.removeCallbacks(tick);
        UI.removeCallbacks(idleHide);
        if (ball != null && host != null && host.overlayRoot() != null) {
            try {
                host.overlayRoot().removeView(ball);
            } catch (Throwable ignored) {
            }
        }
        ball = null;
        host = null;
        lastCount = 0;
        lastEpoch = 0;
        placed = false;
    }

    /**
     * 心跳刷数字与显隐。跟着嗅探活动走：
     *   · 有新活动（活动号变了 / 条数变多）→ 亮出；已亮则续一分钟；
     *   · 一分钟内没点没拖也没新地址 → idleHide 收起；
     *   · 收起后只有再来新地址才会再亮（旧条目重复请求不算活动）。
     */
    public static void refresh(MainActivity a) {
        if (ball == null || a == null || a.isFinishing()) return;
        int n;
        long ep;
        try {
            n = Sniffer.count();
            ep = Sniffer.activityEpoch();
        } catch (Throwable t) {
            return;
        }
        if (n <= 0) {
            hide();
            lastEpoch = ep;
            return;
        }
        String txt = n > 99 ? "99+" : String.valueOf(n);
        if (!txt.equals(ball.getText().toString())) ball.setText(txt);
        boolean activity = ep != lastEpoch || n > lastCount;
        boolean visible = ball.getVisibility() == View.VISIBLE;
        if (activity) {
            if (!visible) ball.setVisibility(View.VISIBLE);
            armIdle();                       // 新活动 / 新条目：亮出或续一分钟
            lastEpoch = ep;
        }
        // 没有新活动：亮着就沿用当前倒计时，藏着就继续藏着
        lastCount = Math.max(lastCount, n);
    }

    /** 重置 60 秒收起倒计时 */
    private static void armIdle() {
        UI.removeCallbacks(idleHide);
        UI.postDelayed(idleHide, IDLE_MS);
    }

    /** 收起：清倒计时。lastCount 保留 —— 旧条目不算活动，不把球重新顶出来 */
    private static void hide() {
        UI.removeCallbacks(idleHide);
        if (ball != null && ball.getVisibility() != View.GONE) {
            ball.setVisibility(View.GONE);
        }
    }

    /** 初始落位：可用高度的黄金分割点（考虑 root 的上下 padding） */
    private static float defaultY(View root, View v) {
        int top = root.getPaddingTop();
        int usable = root.getHeight() - top - root.getPaddingBottom();
        if (usable <= 0) usable = root.getHeight();
        float y = usable * 0.618f - v.getHeight() / 2f;
        return Math.max(0, Math.min(y, usable - v.getHeight()));
    }

    /** 把 Y 夹回可视区（拖动 / 布局变化共用） */
    private static float clampY(View root, View v, float y) {
        int top = root.getPaddingTop();
        int usable = root.getHeight() - top - root.getPaddingBottom();
        if (usable <= 0) return y;
        return Math.max(0, Math.min(y, usable - v.getHeight()));
    }
}
