package com.shanqiu.app;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 插件下载的接收端：网页把拼装好的文件按 512KB 一片（base64）传过来，
 * 这里攒成一个临时文件，收尾时放进系统「下载」目录。
 *
 * Android 10+ 走 MediaStore.Downloads（无需存储权限）；
 * 旧版本直接写公共下载目录，写不进去就退回应用私有目录，至少文件还在。
 *
 * 为什么必须有这条通道：WebView 的 &lt;a download&gt; 对 blob: 地址不会触发
 * DownloadListener，插件拼好的视频点了保存毫无反应 —— 这就是
 * 「嗅探出来的资源没有保存入口」的根因。
 */
public final class BlobSaver {

    private static final Map<String, Sink> SINKS = new HashMap<>();

    /** 一次保存会话：临时文件 + 输出流 + 累计字节数 */
    public static final class Sink {
        String name;
        File tmp;
        FileOutputStream out;
        long bytes;
    }

    /** 开始一次保存，返回句柄；失败返回 null */
    public static String begin(Context c, String name) {
        try {
            Sink s = new Sink();
            s.name = Ui.safeName(TextUtils.isEmpty(name) ? "video.mp4" : name, "video");
            s.tmp = new File(c.getCacheDir(), "vie_save_" + UUID.randomUUID().toString());
            s.out = new FileOutputStream(s.tmp);
            String h = UUID.randomUUID().toString();
            synchronized (SINKS) {
                SINKS.put(h, s);
            }
            return h;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 追加一段 base64（JavascriptInterface 在后台线程跑，直接写文件没问题） */
    public static boolean append(String handle, String base64) {
        Sink s;
        synchronized (SINKS) {
            s = SINKS.get(handle);
        }
        if (s == null || s.out == null || TextUtils.isEmpty(base64)) return false;
        try {
            byte[] data = Base64.decode(base64, Base64.DEFAULT);
            s.out.write(data);
            s.bytes += data.length;
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 收尾：关流、补扩展名，返回待落盘的 Sink；句柄无效返回 null */
    public static Sink finish(String handle, String mime) {
        Sink s;
        synchronized (SINKS) {
            s = SINKS.remove(handle);
        }
        if (s == null) return null;
        try {
            s.out.flush();
            s.out.close();
        } catch (Throwable ignored) {
        }
        s.out = null;
        if (s.tmp.length() == 0) {
            s.tmp.delete();
            return null;
        }
        s.name = ensureExt(s.name, TextUtils.isEmpty(mime) ? Mimes.guess(s.name, null) : mime);
        return s;
    }

    /** 落盘（主线程调用）：放进系统「下载」目录并提示 */
    public static void publish(Context c, Sink s) {
        String saved = null;
        String savedPath = null;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, s.name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, Mimes.guess(s.name, null));
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = c.getContentResolver().insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                OutputStream os = c.getContentResolver().openOutputStream(uri);
                copy(s.tmp, os);
                saved = Environment.DIRECTORY_DOWNLOADS + "/" + s.name;
                savedPath = saved;
            } else {
                File dir = Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS);
                File dst = new File(dir, Ui.safeName(s.name, "video"));
                copy(s.tmp, new FileOutputStream(dst));
                saved = dst.getPath();
                savedPath = saved;
            }
            s.tmp.delete();
        } catch (Throwable t) {
            // 公共目录写不进去（旧机型没存储权限等）：退回应用私有目录，至少文件还在
            try {
                File dir = c.getExternalFilesDir(null);
                File dst = new File(dir == null ? c.getCacheDir() : dir, s.name);
                copy(s.tmp, new FileOutputStream(dst));
                Ui.toast(c, "已保存到应用目录：" + dst.getName());
                // 退回私有目录也要进下载记录，否则用户找不到文件
                record(c, s, dst.length(), dst.getAbsolutePath());
                s.tmp.delete();
                return;
            } catch (Throwable t2) {
                Ui.toast(c, "保存失败：文件写入出错");
                recordFailed(c, s, "文件写入出错");
                return;
            }
        }
        record(c, s, s.name == null ? 0 : sizeOf(savedPath), savedPath);
        Ui.toast(c, "已保存：" + saved);
    }

    /**
     * 拼装出来的文件也要进「下载内容」。
     *
     * 以前只有系统下载器的任务才有记录，插件拼的 HLS→MP4 存完了哪儿都查不到，
     * 用户以为没保存成功。这里补一条台账，状态直接写 done。
     */
    private static void record(Context c, Sink s, long size, String path) {
        try {
            long id = -System.currentTimeMillis();   // 负数 id：不和系统下载器撞
            Downloader.remember(c, id, s.name, "", Mimes.guess(s.name, null), size, path, null);
            Downloader.markStatus(c, id, "done", null);
        } catch (Throwable ignored) {
        }
    }

    private static void recordFailed(Context c, Sink s, String why) {
        try {
            long id = -System.currentTimeMillis();
            Downloader.remember(c, id, s.name, "", Mimes.guess(s.name, null), 0, null, null);
            Downloader.markStatus(c, id, "failed", why);
        } catch (Throwable ignored) {
        }
    }

    private static long sizeOf(String path) {
        try {
            return new File(path).length();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void copy(File src, OutputStream os) throws Exception {
        FileInputStream is = new FileInputStream(src);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = is.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
            os.flush();
        } finally {
            try {
                is.close();
            } catch (Throwable ignored) {
            }
            try {
                os.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 名字没扩展名时按 MIME 补一个，文件管理器才认得出类型 */
    private static String ensureExt(String name, String mime) {
        if (name.indexOf('.') > 0) return name;
        String ext = ".bin";
        if (!TextUtils.isEmpty(mime)) {
            String m = mime.toLowerCase(java.util.Locale.US);
            if (m.contains("mp4")) ext = ".mp4";
            else if (m.contains("mpeg")) ext = ".mp3";
            else if (m.contains("webm")) ext = ".webm";
            else if (m.contains("matroska")) ext = ".mkv";
            else if (m.contains("mp2t")) ext = ".ts";
        }
        return name + ext;
    }
}
