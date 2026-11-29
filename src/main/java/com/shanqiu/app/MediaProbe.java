package com.shanqiu.app;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 媒体元数据探测：给嗅探面板补「播放时长 / 分辨率」。
 *
 * 怎么探（都是轻量请求，不带用户流量）：
 *   · m3u8：拉一次清单文本，#EXTINF: 秒数求和 = 时长；RESOLUTION=WxH 标签 = 分辨率；
 *     清单里嵌套子清单（#EXT-X-STREAM-INF）就顺着拉一层。
 *   · mp4：Range 请求读文件头，在 moov → tkhd box 里取宽高与时长（duration/timescale）。
 *     moov 在尾部（未 faststart）的文件拿不到就放弃，不硬拉全片。
 *
 * 结果按 URL 缓存（进程内），面板重复打开不重复探测；
 * 每次探测 3 秒超时，拿不到就留空，绝不拖慢面板。
 */
public final class MediaProbe {

    private MediaProbe() {
    }

    /** 一条探测结果：秒数与 宽x高，拿不到就是 0 */
    public static final class Meta {
        public long seconds;
        public int width, height;
        public boolean done;

        String brief() {
            String t = seconds > 0 ? fmt(seconds) : "";
            String r = width > 0 ? width + "×" + height : "";
            if (t.length() == 0 && r.length() == 0) return "";
            if (t.length() == 0) return r;
            if (r.length() == 0) return t;
            return t + " · " + r;
        }
    }

    private static final Map<String, Meta> CACHE = new LinkedHashMap<>();
    private static final int TIMEOUT_MS = 3000;
    private static final Pattern P_EXTINF = Pattern.compile("#EXTINF:([0-9.]+)");
    private static final Pattern P_RES = Pattern.compile("RESOLUTION=(\\d+)x(\\d+)");
    private static final Pattern P_STREAM = Pattern.compile("#EXT-X-STREAM-INF.*?\\n([^#\\n]+)");

    /** 取结果（可能还没探完）；没有缓存条目 = 还没探或拿不到 */
    public static synchronized Meta get(String url) {
        return url == null ? null : CACHE.get(strip(url));
    }

    /** 异步探测（已有结果或已在队列就跳过）。探完不回调，面板轮询 get() 刷新 */
    public static void probe(final String url) {
        if (url == null || url.length() == 0) return;
        final String key = strip(url);
        synchronized (MediaProbe.class) {
            if (CACHE.containsKey(key)) return;
            Meta placeholder = new Meta();
            CACHE.put(key, placeholder);
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                Meta m = null;
                try {
                    m = url.toLowerCase().contains(".m3u8") ? probeHls(url) : probeMp4(url);
                } catch (Throwable ignored) {
                }
                if (m == null) m = new Meta();
                m.done = true;
                synchronized (MediaProbe.class) {
                    CACHE.put(key, m);
                }
            }
        }, "mediaprobe").start();
    }

    private static String strip(String url) {
        int q = url.indexOf('?');
        return q > 0 ? url.substring(0, q) : url;
    }

    // ------------------------------------------------------------ HLS

    private static Meta probeHls(String url) throws IOException {
        String text = fetchText(url);
        if (text == null) return null;
        Meta m = new Meta();
        Matcher res = P_RES.matcher(text);
        if (res.find()) {
            m.width = parseInt(res.group(1));
            m.height = parseInt(res.group(2));
        }
        // 主清单（有 STREAM-INF 没EXTINF）：顺着拉一层子清单求时长
        if (!P_EXTINF.matcher(text).find()) {
            Matcher st = P_STREAM.matcher(text);
            if (st.find()) {
                String child = st.group(1).trim();
                if (child.length() > 0) {
                    m = probeHls(absolutize(url, child));
                    if (m != null && m.width == 0) {
                        // 分辨率在主清单的 STREAM-INF 上，别丢
                        Matcher r2 = P_RES.matcher(text);
                        if (r2.find()) {
                            m.width = parseInt(r2.group(1));
                            m.height = parseInt(r2.group(2));
                        }
                    }
                    return m;
                }
            }
            return null;
        }
        Matcher ext = P_EXTINF.matcher(text);
        double sum = 0;
        while (ext.find()) {
            try {
                sum += Double.parseDouble(ext.group(1));
            } catch (Throwable ignored) {
            }
        }
        m.seconds = Math.round(sum);
        return m;
    }

    // ------------------------------------------------------------ MP4

    private static Meta probeMp4(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setRequestMethod("GET");
            c.setRequestProperty("Range", "bytes=0-" + (2 * 1024 * 1024 - 1));
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36");
            int code = c.getResponseCode();
            if (code != 200 && code != 206) return null;
            java.io.InputStream in = code == 206
                    ? c.getInputStream() : c.getInputStream();
            byte[] buf = readUpTo(in, 2 * 1024 * 1024);
            return parseMp4Boxes(buf);
        } finally {
            try {
                c.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 在缓冲里找 moov → tkhd，取宽高和时长。box 结构见 ISO 14496-12/14 */
    private static Meta parseMp4Boxes(byte[] b) {
        Meta m = new Meta();
        int i = 0;
        while (i + 8 <= b.length) {
            long size = ((b[i] & 0xFFL) << 24) | ((b[i + 1] & 0xFFL) << 16)
                    | ((b[i + 2] & 0xFFL) << 8) | (b[i + 3] & 0xFFL);
            if (size < 8) break;
            String type = new String(b, i + 4, 4).toLowerCase();
            if ("moov".equals(type)) {
                Meta t = parseMoov(b, i + 8, (int) Math.min(size, b.length - i));
                if (t != null) return t;
            }
            i += (int) size;
        }
        return null;
    }

    private static Meta parseMoov(byte[] b, int from, int to) {
        int i = from;
        while (i + 8 <= to && i + 8 <= b.length) {
            long size = ((b[i] & 0xFFL) << 24) | ((b[i + 1] & 0xFFL) << 16)
                    | ((b[i + 2] & 0xFFL) << 8) | (b[i + 3] & 0xFFL);
            if (size < 8) break;
            String type = new String(b, i + 4, 4).toLowerCase();
            if ("mvhd".equals(type)) {
                // version 0: creation(4)+modification(4)+timescale(4)+duration(4)
                // version 1: creation(8)+modification(8)+timescale(4)+duration(8)
                int p = i + 8;
                int ver = b[p] & 0xFF;
                long timescale, duration;
                if (ver == 1) {
                    timescale = u32(b, p + 20);
                    duration = (u32(b, p + 24) << 32) | u32(b, p + 28);
                } else {
                    timescale = u32(b, p + 12);
                    duration = u32(b, p + 16);
                }
                Meta m = new Meta();
                if (timescale > 0 && duration > 0) {
                    m.seconds = Math.round(duration / (double) timescale);
                    return m;
                }
            }
            i += (int) size;
        }
        return null;
    }

    private static long u32(byte[] b, int off) {
        if (off + 4 > b.length) return 0;
        return ((b[off] & 0xFFL) << 24) | ((b[off + 1] & 0xFFL) << 16)
                | ((b[off + 2] & 0xFFL) << 8) | (b[off + 3] & 0xFFL);
    }

    // ------------------------------------------------------------ 工具

    private static String fetchText(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36");
            int code = c.getResponseCode();
            if (code != 200) return null;
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            long total = 0;
            while ((n = r.read(buf)) > 0 && total < 512 * 1024) {
                sb.append(buf, 0, n);
                total += n;
            }
            return sb.toString();
        } finally {
            try {
                c.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }

    private static byte[] readUpTo(java.io.InputStream in, int max) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while (out.size() < max && (n = in.read(buf)) > 0) {
            out.write(buf, 0, Math.min(n, max - out.size()));
        }
        return out.toByteArray();
    }

    private static String absolutize(String base, String rel) {
        if (rel.startsWith("http")) return rel;
        try {
            return new URL(new URL(base), rel).toString();
        } catch (Throwable t) {
            return rel;
        }
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 秒 → mm:ss / hh:mm:ss */
    public static String fmt(long sec) {
        if (sec <= 0) return "";
        long h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        if (h > 0) return String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(java.util.Locale.US, "%d:%02d", m, s);
    }
}
