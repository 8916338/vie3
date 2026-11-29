package com.shanqiu.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 播放列表落盘（1.0.29 起从缓存模块里独立出来）。
 *
 * 之前借用 CacheStore 的目录，缓存模块整个删掉后不能跟着走，
 * 这里固定放应用私有目录：不依赖存储权限、不受分区存储影响，
 * 代价是用户看不到这个文件（播放列表本来也不该让用户去手改）。
 */
public final class QueueStore {

    private QueueStore() {
    }

    private static File file(Context c) {
        return new File(c.getFilesDir(), "playlist.json");
    }

    /** 读播放列表。条目格式 {url, title, pageUrl}；没有/坏了返回空表 */
    public static synchronized List<String[]> load(Context c) {
        ArrayList<String[]> out = new ArrayList<String[]>();
        File f = file(c);
        if (!f.exists() || f.length() == 0) return out;
        try {
            byte[] b = new byte[(int) f.length()];
            FileInputStream in = new FileInputStream(f);
            try {
                int off = 0;
                while (off < b.length) {
                    int n = in.read(b, off, b.length - off);
                    if (n <= 0) break;
                    off += n;
                }
            } finally {
                in.close();
            }
            JSONArray a = new JSONArray(new String(b, StandardCharsets.UTF_8));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new String[]{
                        o.optString("url"),
                        o.optString("title"),
                        o.optString("page", "")
                });
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 同步写（增/删/改名要立刻生效，异步写会让用户「删了又回来」） */
    public static synchronized boolean save(Context c, List<String[]> items) {
        try {
            JSONArray a = new JSONArray();
            for (String[] it : items) {
                JSONObject o = new JSONObject();
                o.put("url", it[0]);
                o.put("title", it.length > 1 ? it[1] : it[0]);
                o.put("page", it.length > 2 && it[2] != null ? it[2] : "");
                a.put(o);
            }
            File f = file(c);
            File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(a.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
            } finally {
                out.close();
            }
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            return tmp.renameTo(f);
        } catch (Throwable t) {
            return false;
        }
    }
}
