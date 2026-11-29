package com.shanqiu.app;

import android.content.Context;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * HLS 清单本地垫片（1.0.29）。
 *
 * ── 解决什么问题 ────────────────────────────────────────────────────────
 * 形如 {@code https://host/m3u8/12354/index_domain.m3u8?260203} 的直链，
 * 安卓 MediaPlayer 判断「是不是 HLS」时看的是地址结尾 —— query 一挂上去，
 * 结尾就不再是 .m3u8，于是被当成普通文件硬解，直接报「无法播放」。
 * （换 ExoPlayer 能绕开，但为一个后缀换播放内核不值得。）
 *
 * ── 做法 ────────────────────────────────────────────────────────────────
 * 把清单文本拉下来（一次几 KB），把所有相对地址改写成绝对地址，
 * 存成一个真正的 .m3u8 文件交给播放器。播放器看到 .m3u8 就按 HLS 处理，
 * 分片仍然直接从源站拉 —— **不落盘、不进缓存、不做任何转码**。
 *
 * 只处理清单本身，所以：
 *   · 主清单（master）会顺着第一条子清单拉一层，拿媒体清单去垫；
 *   · #EXT-X-KEY / #EXT-X-MAP 的 URI 也改写成绝对地址（key 走直链取）；
 *   · 拉不到 / 不是 #EXTM3U → 返回 null，调用方退回直链原地址。
 */
public final class HlsShim {

    private HlsShim() {
    }

    private static final int TIMEOUT_MS = 6000;

    /** 这条地址要不要走垫片：路径（去 query/#）以 .m3u8 / .m3u 结尾 */
    static boolean isHls(String url) {
        if (url == null) return false;
        String p = url;
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        int h = p.indexOf('#');
        if (h >= 0) p = p.substring(0, h);
        p = p.toLowerCase(java.util.Locale.US);
        return p.endsWith(".m3u8") || p.endsWith(".m3u");
    }

    /**
     * 生成可播的本地清单。成功返回 file:// 地址，失败返回 null。
     *
     * @param page 来源页（有就带上当 Referer，防盗链站点才肯给清单）
     */
    public static String localize(Context c, String url, String ua, String page) {
        if (c == null || url == null) return null;
        try {
            String text = fetch(url, ua, page);
            if (text == null || !text.trim().startsWith("#EXTM3U")) return null;

            // 主清单：顺着第一条子清单再拉一层，垫片只垫媒体清单
            String variant = firstVariant(text);
            if (variant != null) {
                String vurl = abs(url, variant);
                String sub = fetch(vurl, ua, page);
                if (sub != null && sub.trim().startsWith("#EXTM3U")) {
                    text = sub;
                    url = vurl;
                }
            }

            String out = absolutize(text, url);
            File dir = new File(c.getCacheDir(), "hls");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            File f = new File(dir, md5(url) + ".m3u8");
            FileOutputStream os = new FileOutputStream(f);
            try {
                os.write(out.getBytes(StandardCharsets.UTF_8));
                os.flush();
            } finally {
                os.close();
            }
            return "file://" + f.getAbsolutePath();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 主清单里第一条子清单地址（没有 #EXT-X-STREAM-INF 就不是主清单） */
    private static String firstVariant(String text) {
        if (text.contains("#EXTINF")) return null;      // 已经是媒体清单
        try {
            BufferedReader r = new BufferedReader(new StringReader(text));
            String line;
            boolean next = false;
            while ((line = r.readLine()) != null) {
                String t = line.trim();
                if (t.startsWith("#EXT-X-STREAM-INF")) {
                    next = true;
                    continue;
                }
                if (next) {
                    if (t.length() == 0) continue;
                    if (t.startsWith("#")) {
                        next = false;
                        continue;
                    }
                    return t;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 相对地址全部改写成绝对地址。
     * 分片行、#EXT-X-KEY/#EXT-X-MAP 的 URI 属性都要改 —— 垫片文件在本地，
     * 相对地址会相对到 /data/... 上，不改必然全 404。
     */
    static String absolutize(String text, String base) {
        StringBuilder b = new StringBuilder(text.length() + 256);
        try {
            BufferedReader r = new BufferedReader(new StringReader(text));
            String line;
            while ((line = r.readLine()) != null) {
                String t = line.trim();
                if (t.length() == 0) {
                    b.append(line).append('\n');
                    continue;
                }
                if (t.startsWith("#")) {
                    if (t.startsWith("#EXT-X-KEY") || t.startsWith("#EXT-X-MAP")) {
                        b.append(rewriteUri(line, base));
                    } else {
                        b.append(line);
                    }
                    b.append('\n');
                    continue;
                }
                b.append(abs(base, t)).append('\n');
            }
        } catch (Throwable t) {
            return text;
        }
        return b.toString();
    }

    /** 改写一行的 URI="…" 属性（只用于 KEY / MAP） */
    private static String rewriteUri(String line, String base) {
        int i = line.indexOf("URI=\"");
        if (i < 0) return line;
        int a = i + 5;
        int z = line.indexOf('"', a);
        if (z <= a) return line;
        String uri = line.substring(a, z);
        return line.substring(0, a) + abs(base, uri) + line.substring(z);
    }

    /** 相对地址 → 绝对地址（base 是清单自己的地址） */
    private static String abs(String base, String rel) {
        if (rel == null) return "";
        String r = rel.trim();
        if (r.length() == 0) return "";
        String low = r.toLowerCase(java.util.Locale.US);
        if (low.startsWith("http://") || low.startsWith("https://")
                || low.startsWith("data:") || low.startsWith("blob:")) {
            return r;
        }
        try {
            return new URL(new URL(base), r).toString();
        } catch (Throwable t) {
            return r;
        }
    }

    private static String fetch(String url, String ua, String referer) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent",
                    ua == null || ua.length() == 0 ? "Mozilla/5.0 (Linux; Android)" : ua);
            if (referer != null && referer.length() > 0) {
                c.setRequestProperty("Referer", referer);
            }
            if (c.getResponseCode() / 100 != 2) return null;
            InputStream in = c.getInputStream();
            try {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0 && total < 2 * 1024 * 1024) {
                    bo.write(buf, 0, n);
                    total += n;
                }
                return new String(bo.toByteArray(), StandardCharsets.UTF_8);
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String md5(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format("%02x", x));
            return b.toString();
        } catch (Throwable t) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
