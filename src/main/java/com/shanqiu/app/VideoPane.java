package com.shanqiu.app;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * 视频显示区：画面位置由自己算，不靠 VideoView 的默认行为。
 *
 * 为什么不用 VideoView：
 *   · 部分机型上 VideoView 的 surface 尺寸和 view 不同步，画面会贴顶 / 贴左，
 *     用户看到的就是「视频靠边靠顶」；
 *   · VideoView 没有拉伸 / 裁剪的能力，只能等比留黑边。
 *
 * 这里用 SurfaceView + MediaPlayer：SurfaceView 的矩形在 onLayout 里按显示模式
 * 精确算出来（居中），MediaPlayer 把画面填满这个矩形（比例对齐时不失真）。
 *
 * 模式（点一次换一个）：
 *   FIT     适应 —— 完整显示，等比缩放，居中留黑边
 *   STRETCH 拉伸 —— 强行铺满屏幕（可能变形，胖瘦随屏幕）
 *   CROP    裁剪 —— 等比放大到铺满，超出屏幕的部分居中裁掉
 *   RATIO   比例 —— 装进 16:9（竖屏 9:16）的框里，等比显示
 */
public class VideoPane extends FrameLayout {

    public static final int FIT = 0, STRETCH = 1, CROP = 2, RATIO = 3;

    /** 用户上次选的模式，整机记住（换视频不跳回默认） */
    private static int lastMode = FIT;

    private final SurfaceView surface;
    private MediaPlayer mp;

    private int videoW = 0, videoH = 0;
    private int mode = lastMode;
    /** RATIO 模式用哪种比例：横屏 16:9，竖屏 9:16 */
    private boolean landscape = true;

    private MediaPlayer.OnPreparedListener onPrepared;
    private MediaPlayer.OnInfoListener onInfo;
    private MediaPlayer.OnErrorListener onError;
    private MediaPlayer.OnCompletionListener onCompletion;
    private MediaPlayer.OnBufferingUpdateListener onBuffering;

    public VideoPane(Context c) {
        super(c);
        setBackgroundColor(0xFF000000);
        surface = new SurfaceView(c);
        surface.setZOrderOnTop(false);
        addView(surface, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setClipChildren(true);
    }

    // ------------------------------------------------------------ 显示模式

    public int displayMode() {
        return mode;
    }

    public void setDisplayMode(int m) {
        if (m < FIT || m > RATIO) m = FIT;
        mode = m;
        lastMode = m;
        requestLayout();
    }

    /** 切下一个模式，返回新的模式号 */
    public int cycleDisplayMode() {
        setDisplayMode((mode + 1) % 4);
        return mode;
    }

    /** 竖屏时 RATIO 模式用 9:16，横屏用 16:9 */
    public void setLandscape(boolean land) {
        if (landscape == land) return;
        landscape = land;
        if (mode == RATIO) requestLayout();
    }

    public static String modeName(int m, boolean land) {
        switch (m) {
            case STRETCH: return "拉伸";
            case CROP: return "裁剪";
            case RATIO: return land ? "16:9" : "9:16";
            default: return "适应";
        }
    }

    // ------------------------------------------------------------ 布局

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int[] box = layoutOf(r - l, b - t, videoW, videoH, mode, landscape);
        surface.layout(box[0], box[1], box[0] + box[2], box[1] + box[3]);
    }

    /**
     * 画布位置计算（纯函数，便于单测）。
     * 返回 {left, top, width, height}，四个模式都保证水平/垂直居中。
     *
     * 这里单独拆出来，是因为「视频靠边靠顶」这类问题只能靠算得准不准来保证 ——
     * 真机上肉眼很难判断偏了几个像素，写成纯函数就能逐个模式断言。
     */
    static int[] layoutOf(int W, int H, int vw, int vh, int mode, boolean land) {
        int dw = W, dh = H, dl = 0, dt = 0;
        if (vw > 0 && vh > 0 && W > 0 && H > 0) {
            switch (mode) {
                case STRETCH:
                    dw = W;
                    dh = H;
                    break;
                case CROP: {
                    float s = Math.max((float) W / vw, (float) H / vh);
                    dw = Math.round(vw * s);
                    dh = Math.round(vh * s);
                    dl = (W - dw) / 2;
                    dt = (H - dh) / 2;
                    break;
                }
                case RATIO: {
                    float target = land ? (16f / 9f) : (9f / 16f);
                    int bw, bh;
                    if (W / (float) H > target) {
                        bh = H;
                        bw = Math.round(H * target);
                    } else {
                        bw = W;
                        bh = Math.round(W / target);
                    }
                    float s = Math.min((float) bw / vw, (float) bh / vh);
                    dw = Math.round(vw * s);
                    dh = Math.round(vh * s);
                    dl = (W - dw) / 2;
                    dt = (H - dh) / 2;
                    break;
                }
                case FIT:
                default: {
                    float s = Math.min((float) W / vw, (float) H / vh);
                    dw = Math.round(vw * s);
                    dh = Math.round(vh * s);
                    dl = (W - dw) / 2;
                    dt = (H - dh) / 2;
                    break;
                }
            }
            // 就近铺满：素材比例和屏幕几乎一致时，浮点取整会剩 1px 黑边，
            // 视觉上就是「画面有一道细缝」。差 1px 以内直接对齐到边。
            if (mode != STRETCH && mode != CROP) {
                if (dw >= W - 1 && dh >= H - 1) {
                    dw = W;
                    dh = H;
                } else if (dw >= W - 1) {
                    dw = W;
                } else if (dh >= H - 1) {
                    dh = H;
                }
                dl = (W - dw) / 2;
                dt = (H - dh) / 2;
            }
        }
        return new int[]{dl, dt, dw, dh};
    }

    // ------------------------------------------------------------ 播放接口（与 VideoView 同名）

    /** 当前画面尺寸（onPrepared 之后有效） */
    public int videoWidth() {
        return videoW;
    }

    public int videoHeight() {
        return videoH;
    }

    public void setOnPreparedListener(MediaPlayer.OnPreparedListener l) {
        onPrepared = l;
    }

    public void setOnInfoListener(MediaPlayer.OnInfoListener l) {
        onInfo = l;
    }

    public void setOnErrorListener(MediaPlayer.OnErrorListener l) {
        onError = l;
    }

    public void setOnCompletionListener(MediaPlayer.OnCompletionListener l) {
        onCompletion = l;
    }

    public void setOnBufferingUpdateListener(MediaPlayer.OnBufferingUpdateListener l) {
        onBuffering = l;
    }

    /**
     * 挂地址并异步准备。
     * 注意：Surface 还没创建也能调 —— MediaPlayer 自己会在 surfaceCreated 后接上，
     * 和 VideoView 的时序一致，不会出现「第一帧黑屏永远不亮」。
     */
    public void setVideoURI(Uri uri) {
        releasePlayer();
        MediaPlayer p = new MediaPlayer();
        mp = p;
        videoW = 0;
        videoH = 0;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 21) {
                p.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build());
            }
            p.setDisplay(surface.getHolder());
            p.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override public void onPrepared(MediaPlayer m) {
                    try {
                        videoW = m.getVideoWidth();
                        videoH = m.getVideoHeight();
                        if (videoW > 0 && videoH > 0) {
                            // RATIO 的框跟着屏幕方向走（横屏 16:9 / 竖屏 9:16），
                            // 不按视频自身比例 —— 由播放器 setLandscape 决定
                            requestLayout();
                        }
                    } catch (Throwable ignored) {
                    }
                    if (onPrepared != null) onPrepared.onPrepared(m);
                }
            });
            p.setOnInfoListener(new MediaPlayer.OnInfoListener() {
                @Override public boolean onInfo(MediaPlayer m, int what, int extra) {
                    return onInfo != null && onInfo.onInfo(m, what, extra);
                }
            });
            p.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override public boolean onError(MediaPlayer m, int what, int extra) {
                    return onError == null || onError.onError(m, what, extra);
                }
            });
            p.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer m) {
                    if (onCompletion != null) onCompletion.onCompletion(m);
                }
            });
            p.setOnBufferingUpdateListener(new MediaPlayer.OnBufferingUpdateListener() {
                @Override public void onBufferingUpdate(MediaPlayer m, int percent) {
                    if (onBuffering != null) onBuffering.onBufferingUpdate(m, percent);
                }
            });
            p.setDataSource(getContext(), uri);
            p.prepareAsync();
        } catch (Throwable t) {
            // 交给上层 onError 兜底：直接回调，别让画面停在黑屏无反应
            if (onError != null) {
                try { onError.onError(p, MediaPlayer.MEDIA_ERROR_UNKNOWN, 0); } catch (Throwable ignored) {}
            }
        }
    }

    public void start() {
        try {
            if (mp != null) mp.start();
        } catch (Throwable ignored) {
        }
    }

    public void pause() {
        try {
            if (mp != null) mp.pause();
        } catch (Throwable ignored) {
        }
    }

    public boolean isPlaying() {
        try {
            return mp != null && mp.isPlaying();
        } catch (Throwable t) {
            return false;
        }
    }

    public void seekTo(int ms) {
        try {
            if (mp == null) return;
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                mp.seekTo((long) ms, MediaPlayer.SEEK_CLOSEST);
            } else {
                mp.seekTo(ms);
            }
        } catch (Throwable ignored) {
        }
    }

    public int getCurrentPosition() {
        try {
            return mp == null ? 0 : mp.getCurrentPosition();
        } catch (Throwable t) {
            return 0;
        }
    }

    public int getDuration() {
        try {
            return mp == null ? 0 : mp.getDuration();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 与 VideoView.stopPlayback 同义：停掉并释放 */
    public void stopPlayback() {
        releasePlayer();
        videoW = 0;
        videoH = 0;
    }

    private void releasePlayer() {
        MediaPlayer p = mp;
        mp = null;
        if (p == null) return;
        try {
            p.setOnPreparedListener(null);
            p.setOnInfoListener(null);
            p.setOnErrorListener(null);
            p.setOnCompletionListener(null);
            p.setOnBufferingUpdateListener(null);
            p.reset();
            p.release();
        } catch (Throwable ignored) {
        }
    }
}
