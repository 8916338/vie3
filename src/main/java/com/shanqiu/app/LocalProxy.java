package com.shanqiu.app;

import android.content.Context;
import android.net.Uri;
import android.text.TextUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 本机文件服务：127.0.0.1:随机端口，只服务 /fs/ 路由。
 *
 * 用途：WebView 打不开 file:// 链接，本地网页、图片、音视频、m3u8 预览
 * 都通过 http://127.0.0.1:端口/fs/<路径> 交给网页加载。
 *
 * 1.0.29 起「缓存 / 代理播放」整条线已删除：
 *   · 不再有 /p/<原URL> 转发；
 *   · 不再落盘分片、不写索引、不生成离线清单；
 *   · 独立播放器只播直链（带 query 的 m3u8 由 HlsShim 做本地清单垫片）。
 */
public final class LocalProxy {

    private static final String TAG = "LocalProxy";
    private static ServerSocket server;
    private static Thread acceptor;
    private static int port = 0;
    /** 进程级 Context：独立播放器在前台时 MainActivity.current 可能为空，
     *  代理里的缓存目录 / 权限判断不能被它卡住 */
    private static Context appCtx;
    private static String ua = "Mozilla/5.0";
    private static String referer = "";

    /** 分片原地址 → 任务文件夹里的 0001.ts（新布局的反查表，见 mappedSegFile） */
    private LocalProxy() {
    }

    /** 启动代理（幂等），返回形如 http://127.0.0.1:12345/p/ 的前缀 */
    public static synchronized String start(Context c, String userAgent, String pageUrl) {
        ua = (userAgent == null || userAgent.length() == 0) ? "Mozilla/5.0" : userAgent;
        referer = pageUrl == null ? "" : pageUrl;
        if (c != null) {
            try { appCtx = c.getApplicationContext(); } catch (Throwable ignored) {}
        }
        if (server != null && !server.isClosed()) return prefix();
        try {
            server = new ServerSocket();
            server.bind(new InetSocketAddress("127.0.0.1", 0), 32);
            port = server.getLocalPort();
            acceptor = new Thread(new Runnable() {
                @Override public void run() {
                    while (server != null && !server.isClosed()) {
                        try {
                            Socket s = server.accept();
                            new Thread(new Handler(s)).start();
                        } catch (Throwable t) {
                            break;
                        }
                    }
                }
            }, "local-proxy");
            acceptor.setDaemon(true);
            acceptor.start();
            return prefix();
        } catch (Throwable t) {
            return null;
        }
    }

    public static String prefix() {
        return "http://127.0.0.1:" + port + "/p/";
    }

    /** 代理根（不带 /p/）：/fs/ 本机直通路由挂在根下，与 /p/ 并列 */
    public static String base() {
        return "http://127.0.0.1:" + port;
    }

    /** 把原始 URL 转成代理 URL */

    /**
     * 后台预热缓存：把整份视频拉完落盘（m3u8=所有分片，mp4=整个文件）。
     * 本应用缓存机制的核心入口；每个分片原样落盘，不打包 MP4。
     */

    /**
     * @param name 缓存完了写进「下载」页显示的名字（空则用 URL 末段）
     */

    /** 缓存结果：给播放器回话用（同步版，跑在调用方的线程里） */

    /**
     * 同步把一条地址整份缓存下来（m3u8 = 清单 + 全部分片，mp4 = 整个文件）。
     * 调用方必须自己在后台线程里跑 —— 里面是真的联网下载。
     *
     * 这是「加入列表」才走的路径：嗅探窗口的 ▶ 和手输直链都不经过这里。
     */


    // ============================================================ 落盘布局（标准 HLS）
    //
    // 用户定的规矩，也是**别的播放器和打包工具能直接用**的唯一排法：
    //
    //   Download/shandianqiu/<任务>/
    //       <任务>.m3u8        ← 清单在文件夹**外面**这一层，分片地址写 ./<任务>/0001.ts
    //       <任务>/            ← 分片全在这一个文件夹里，按播放次序编号
    //           0001.ts
    //           0002.ts
    //           …
    //
    // 为什么这么排：
    //   · 清单里的地址全是相对路径，拷到哪都能播（VLC、MX、PotPlayer 都认）；
    //   · 分片只占一个文件夹，打包 / 上传 / 分享就是一个目录；
    //   · 清单在上一层，用户可以只把 .m3u8 拖进播放器，点开就能播。
    //
    // 早期是把分片按 keyOf(分片URL) 撒进几百个 md5 目录，谁也没法用 —— 已废弃。

    /** 分片清单里的一条 */


    /** 分片文件夹：和清单同名、套在同名目录里 */

    /** 下载后的清单文件名：任务目录名 + .m3u8（用户能认出是哪部片） */

    /**
     * 按用户给的名字生成文件夹名（也就是清单文件名）：
     * 「第01集」→「第01集.m3u8」+「第01集/0001.ts」。
     * 去掉非法字符与太长尾巴；空名/纯符号退回到 hash，保证不重名不报错。
     */

    /** 分片文件名：0001 + 原后缀（.ts/.m4s/.aac…），序号就是播放次序 */



    /** 读 segment.json；没有就返回 null */


    /** 全字段版索引（1.0.28）：把加密信息/init 段一起存，断点续传不联网也能接着解密 */

    /**
     * 写一份「离线可播」的清单。
     *
     * 关键点：分片一律写成 {@code ./<任务>/0001.ts} 这种相对地址，
     * 不写绝对路径、不写 127.0.0.1 —— 这样整份拷到电脑、丢进任何播放器都对得上。
     * 时长沿用原清单的 #EXTINF，拖动进度条才不会乱跳。
     */




    /**
     * 离线清单生成（1.0.28 全字段版）。
     *
     * 分片已在缓存时统一解密成明文，所以这里**不写 #EXT-X-KEY**；
     * fMP4 的 init 段用 #EXT-X-MAP 行指到分片文件夹里的 init.mp4
     * （init 段在哪条媒体段前出现，MAP 行就写在哪条前面 —— 标准写法，hls.js/ExoPlayer 都认）。
     */

    /** 某 init 段对应的本地文件名（和 assignNames 同一套编号规则） */

    /** 拉取 m3u8 清单并逐片下载落盘 */

    /**
     * 逐片下载一条 HLS，返回 {媒体分片总数, 成功落盘数}。
     *
     * 落盘布局见上面「落盘布局（标准 HLS）」：清单在外、分片在内，全是相对地址。
     * 1.0.28 起支持 AES-128 加密流：缓存时把 key 一并取回，**解密成明文再落盘**
     * —— 产出的就是最普通的 HLS，任何播放器 / ffmpeg / 打包工具零门槛直接用，
     * 不再要求播放器自己会解密（这正是「下载后打不开」的根因：分片是密文）。
     * 断点续传：原始清单存 origin.txt（改写版清单没有 KEY 行，不能拿来续传）；
     * 密文分片先落 .enc，解密成功才转正。
     */


    /** 给每条分片分配本地文件名：init 段 init.mp4/init2.mp4…，媒体段 0001.ts… */

    /** 下载密文分片 → AES-128-CBC 解密 → 明文落盘（init 段同样处理） */

    /** IV：清单里写了的按十六进制解；没写的按 mediaSequence 推导（HLS 规范默认行为） */

    /** AES-128-CBC 解密；PKCS5 解不动就退 NoPadding（个别站 padding 不规范） */

    /** 取 key：内存没有就联网，落盘 .keys/ 目录一份（续传时不再联网） */


    /**
     * 从清单文本里取分片地址 + 每片时长。
     * 返回 true 表示这份清单自己就是分片表（有 #EXTINF）；
     * false 表示是 master，调用方要顺着子清单再拉一层（depth 控制层数）。
     */

    /**
     * 断点续传下载一个文件。
     *
     * 约定：下到一半叫 xxx.part，完整了才 rename 成正式名。
     * 用户中途退出浏览器/被杀进程 → 下次看到 .part 就用 Range 从已下字节接着要，
     * 而不是从 0 重来（长视频差几分钟很常见）。
     * 服务器不认 Range（回 200 全量）就老老实实从头写，不会把整份接在半截后面。
     */

    /** 单测入口：不联网，只验证清单解析与相对地址解析 */

    /**
     * 带加密信息的清单解析（1.0.28 AES-128 缓存的核心前置）。
     *
     * 在旧 collectSegs 的基础上多记四样东西：
     *   · #EXT-X-KEY     → key 绝对地址 + IV（没写 IV 就用 mediaSequence 推导）
     *   · #EXT-X-MAP     → fMP4 的 init 段（当作独立条目收进来，落盘叫 init.mp4）
     *   · #EXT-X-MEDIA-SEQUENCE → IV 缺省推导的起点
     *   · METHOD=NONE    → 从这行起分片是明文，清掉钥匙状态
     * 返回 true 表示这份清单自己就是分片表；false 表示是 master，顺子清单再拉一层。
     */

    /** 单测入口：AES-128 解析（不联网，只测媒体清单；master 递归那层测不到） */

    /** 解析 #EXT-X-KEY / #EXT-X-MAP 标签属性 → {METHOD, URI, IV}，缺的为 null */


    /** 代理 URL 还原成原始 URL */

    // ------------------------------------------------------------ 本机文件直通（/fs/）

    /** 直通根目录：默认限 shandianqiu，不出这个圈（安全红线） */
    public static File fsRoot(Context c) {
        File base = new File(android.os.Environment.getExternalStorageDirectory(), "shandianqiu");
        if (!base.exists()) {
            //noinspection ResultOfMethodCallIgnored
            base.mkdirs();
        }
        return base;
    }

    /**
     * 把本机绝对路径包成代理 /fs/ 地址。
     *
     * 一律转成「相对 shandianqiu 根」的地址：以前直接把绝对路径塞进来，
     * 列表页点文件走的是 /fs/%2Fstorage%2F...，服务端却按相对根解析，
     * 于是每个文件都 404 —— 用户看到的就是「只有文件夹，点不进文件」。
     */
    public static String fsUrl(String absPath) {
        try {
            File root = fsRoot(null);
            String rp = new File(absPath).getCanonicalPath();
            String rr = root.getCanonicalPath();
            String rel;
            if (rp.equals(rr)) {
                rel = "";
            } else if (rp.startsWith(rr + File.separator)) {
                rel = rp.substring(rr.length() + 1).replace(File.separatorChar, '/');
            } else {
                // 根目录外的（理论上不该出现）：保留绝对编码，serveFs 会再校验一次
                return base() + "/fs/" + java.net.URLEncoder.encode(rp, "UTF-8");
            }
            return base() + "/fs/" + enc(rel);
        } catch (Throwable t) {
            return base() + "/fs/";
        }
    }

    /** file://shandianqiu/xxx → 本机绝对路径；null = 不是这个皮 */
    public static String fsPathFromFake(String fakeUrl) {
        if (fakeUrl == null) return null;
        String u = fakeUrl.trim();
        if (!u.startsWith("file://shandianqiu")) return null;
        String rest = u.substring("file://shandianqiu".length());
        while (rest.startsWith("/")) rest = rest.substring(1);
        if (rest.length() == 0) return null;   // 根目录走列表页
        try {
            rest = java.net.URLDecoder.decode(rest, "UTF-8");
        } catch (Throwable ignored) {
        }
        // 只许往下走，不许 .. 逃出根目录
        if (rest.contains("..")) return null;
        return new File(fsRoot(null), rest).getAbsolutePath();
    }

    /**
     * /fs/ 后面的子路径 → 真实文件。
     *
     * 只接受「相对 shandianqiu 根」的路径；老版本拼出来的绝对路径也兼容，
     * 但必须落在根里，否则一律 null（越界/不存在）。纯函数，便于单测。
     */
    static File resolveFs(File root, String sub) {
        if (root == null) return null;
        if (sub == null || sub.length() == 0 || sub.equals("/")) return root;
        if (sub.contains("..")) return null;
        File t = sub.startsWith("/") ? new File(sub) : new File(root, sub);
        try {
            String rp = t.getCanonicalPath();
            String rr = root.getCanonicalPath();
            if (!rp.equals(rr) && !rp.startsWith(rr + File.separator)) return null;
            return t;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 目录列表页 + 文件直读（Range 支持，视频可直接点开） */
    private static void serveFs(Socket s, String path, boolean allowBody) throws Exception {
        serveFs(s, path, allowBody, null);
    }

    /**
     * @param reqHeaders 请求头（用来区分「用户点开文件」和「网页取子资源」）
     */
    private static void serveFs(Socket s, String path, boolean allowBody,
                                Map<String, String> reqHeaders) throws Exception {
        Context c = appCtx != null ? appCtx : MainActivity.current;
        File root = fsRoot(c);
        String sub = path.equals("/fs") ? "" : path.substring(4);
        try {
            sub = java.net.URLDecoder.decode(sub, "UTF-8");
        } catch (Throwable ignored) {
        }
        File target = resolveFs(root, sub);
        if (target == null) {
            send(s, 403, "text/plain", null, "forbidden".getBytes("UTF-8"), null);
            return;
        }

        if (target.isDirectory()) {
            send(s, 200, "text/html; charset=utf-8", null,
                    dirListing(root, target).getBytes("UTF-8"), null);
            return;
        }
        if (!target.exists() || !target.isFile()) {
            send(s, 404, "text/plain", null, "not found".getBytes("UTF-8"), null);
            return;
        }

        String name = target.getName();
        String lower = name.toLowerCase(Locale.US);
        String rel = relOf(root, target);

        // ---- m3u8：本机清单 → 代理重写，hls.js 才吃得下（方案 A） ----
        if (lower.endsWith(".m3u8") || lower.endsWith(".m3u")) {
            if (!allowBody) {
                Map<String, String> hs = new HashMap<String, String>();
                hs.put("Content-Type", "application/vnd.apple.mpegurl");
                sendFile(s, 200, target, 0, 0, hs);
                return;
            }
            serveLocalHls(s, target);
            return;
        }

        // ---- HTML：当网站服务（原样返回 text/html），点开就是网页本身 ----
        // 以前 html 被上面的 isText 分支吃掉、走「代码预览页」，用户看到一堆源码。
        // 现在按真站点处理：Content-Type 给 text/html，页面里的相对地址
        // （style.css、app.js、图片、子页面）都由 /fs/ 正常取，就是能打开的网页。
        if (isHtml(lower)) {
            long len = target.length();
            Map<String, String> hs = new HashMap<String, String>();
            hs.put("Content-Type", htmlType(target));
            hs.put("Accept-Ranges", "bytes");
            hs.put("Cache-Control", "no-store");   // 本机文件改了立刻生效
            if (!allowBody) {
                sendFile(s, 200, target, 0, 0, hs);
                return;
            }
            sendFile(s, 200, target, 0, len, hs);
            return;
        }

        // ---- 媒体：两层路由，像真站点一样 ----
        //   · 用户点开（document 导航）→ 播放外壳页（<video> 原生控件，
        //     内核解不了的自动换壳播放器）；
        //   · 网页里的 <video src>/<audio src>、播放器的 Range 请求 →
        //     原样回文件字节（带 Range 断点续传）。以前一律给外壳页，
        //     用户自己网页里的 <video> 拿到的是 HTML，当然放不出来。
        if (isMedia(lower)) {
            String dest = headerOf(reqHeaders, "sec-fetch-dest");
            String range = headerOf(reqHeaders, "range");
            boolean rawFetch = !allowBody
                    || "video".equals(dest) || "audio".equals(dest) || "track".equals(dest)
                    || range != null
                    || (dest == null && !wantsPreview(reqHeaders));
            if (rawFetch) {
                sendFsFile(s, target, reqHeaders);
                return;
            }
            send(s, 200, "text/html; charset=utf-8", null,
                    mediaPage(rel, lower).getBytes("UTF-8"), null);
            return;
        }

        // ---- 文本 / 代码：带编码探测的预览页（html 已经在上面按网页返回了） ----
        if (isCodePreview(lower) && allowBody) {
            // 关键：子资源请求不能给预览页 —— 网页里 <link href=style.css>、
            // <script src=app.js> 拿到 HTML 会当样式/脚本解析，整站就裸奔了。
            // 判定方式：请求带 Sec-Fetch-Dest（iframe/frame/空）时才当「用户点开看」；
            // 1 为 style/script/img/font 之类，一律原样返回文件。
            if (!wantsPreview(reqHeaders)) {
                sendFsFile(s, target, reqHeaders);
                return;
            }
            String body = readTextSmart(target);
            if (body != null) {
                send(s, 200, "text/html; charset=utf-8", null,
                        textPage(rel, name, body).getBytes("UTF-8"), null);
                return;
            }
        }

        // 其余（图片/字体/二进制/子资源）：原样直读，交给浏览器自己处理
        sendFsFile(s, target, reqHeaders);
    }

    /** 取请求头（全小写 key），null 安全 */
    private static String headerOf(Map<String, String> h, String key) {
        if (h == null || key == null) return null;
        return h.get(key);
    }

    /**
     * /fs/ 文件直读：带 Range 断点续传（视频拖进度条必用）。
     * 请求带 Range: bytes=a-b / bytes=a- / bytes=-N → 206 分段回；
     * 没有 → 200 全量。
     */
    private static void sendFsFile(Socket s, File target, Map<String, String> reqHeaders)
            throws Exception {
        long len = target.length();
        long from = 0;
        long to = len - 1;
        boolean partial = false;
        String r = headerOf(reqHeaders, "range");
        if (r != null && r.toLowerCase(Locale.US).startsWith("bytes=")) {
            try {
                String spec = r.substring(6).trim();
                String[] seg = spec.split("-", 2);
                String a = seg[0].trim();
                String b = seg.length > 1 ? seg[1].trim() : "";
                if (a.length() > 0) {
                    from = Long.parseLong(a);
                    if (b.length() > 0) to = Long.parseLong(b);
                } else if (b.length() > 0) {
                    // bytes=-N：取末尾 N 字节
                    from = Math.max(0, len - Long.parseLong(b));
                }
                if (to >= len) to = len - 1;
                if (from < 0 || from > to || from >= len) {
                    send(s, 416, "text/plain", null,
                            "range not satisfiable".getBytes("UTF-8"), null);
                    return;
                }
                partial = true;
            } catch (NumberFormatException bad) {
                // Range 头格式烂：当全量回，别把请求整死
            }
        }
        long n = to - from + 1;
        Map<String, String> hs = new HashMap<String, String>();
        hs.put("Content-Type", mimeOf(target.getName()));
        hs.put("Accept-Ranges", "bytes");
        if (partial) {
            hs.put("Content-Range", "bytes " + from + "-" + to + "/" + len);
        }
        sendFile(s, partial ? 206 : 200, target, from, n, hs);
    }

    /** 相对根的路径（用于拼子资源地址） */
    private static String relOf(File root, File f) {
        try {
            String rp = f.getCanonicalPath(), rr = root.getCanonicalPath();
            return rp.equals(rr) ? "" : rp.substring(rr.length() + 1).replace(File.separatorChar, '/');
        } catch (Throwable t) {
            return f.getName();
        }
    }

    private static boolean isMedia(String lower) {
        return lower.matches(".*\\.(mp4|m4v|webm|mkv|mov|3gp|ts|flv|ogv|mp3|m4a|aac|flac|wav|ogg|opus)$");
    }

    /** 给壳判断：这个地址是不是媒体文件（/fs/ 里点媒体 → 播放外壳页，不弹下载确认） */
    public static boolean isMediaFile(String url) {
        if (url == null) return false;
        int q = url.indexOf('?');
        String u = (q >= 0 ? url.substring(0, q) : url).toLowerCase(Locale.US);
        return isMedia(u);
    }

    /** 网页文件：原样按站点返回，不套代码预览壳 */
    private static boolean isHtml(String lower) {
        return lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".xhtml");
    }

    /**
     * html 的 Content-Type。带 BOM 或 <meta charset> 写 GBK 的老页面，
     * 手机浏览器按 utf-8 解会满屏乱码，这里跟着文件自己的声明走。
     */
    private static String htmlType(File f) {
        String cs = "utf-8";
        try {
            byte[] head = new byte[2048];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int n;
            try {
                n = in.read(head);
            } finally {
                in.close();
            }
            String s = new String(head, 0, Math.max(0, n), "ISO-8859-1").toLowerCase(Locale.US);
            int i = s.indexOf("charset=");
            if (i > 0) {
                String t = s.substring(i + 8).replace("\"", "").replace("'", "").trim();
                StringBuilder sb = new StringBuilder();
                for (int k = 0; k < t.length() && sb.length() < 16; k++) {
                    char ch = t.charAt(k);
                    if (Character.isLetterOrDigit(ch) || ch == '-' || ch == '_') sb.append(ch);
                    else break;
                }
                if (sb.length() > 0) cs = sb.toString();
            }
        } catch (Throwable ignored) {
        }
        return "text/html; charset=" + cs;
    }

    private static boolean isAudio(String lower) {
        return lower.matches(".*\\.(mp3|m4a|aac|flac|wav|ogg|opus)$");
    }

    private static boolean isText(String lower) {
        return lower.matches(".*\\.(txt|md|markdown|json|xml|html|htm|css|js|mjs|ts|jsx|tsx|"
                + "java|kt|py|sh|c|h|cpp|hpp|go|rs|php|sql|yml|yaml|ini|conf|cfg|properties|"
                + "log|csv|srt|ass|vtt|gitignore|gradle|m3u|plist|toml)$");
    }

    /** 还能按「代码预览」显示的（html 已经单独走站点服务，不在此列） */
    private static boolean isCodePreview(String lower) {
        return isText(lower) && !isHtml(lower);
    }

    /**
     * 这次请求是不是「用户主动点开一个文本文件看」。
     *
     * 关键区别：网页里 <link href=style.css> 和 <script src=app.js> 也走 /fs/，
     * 如果给它们回一个 HTML 预览页，样式和脚本就全废了 —— 网页点开是白板。
     * 判据用 Chromium 的 Sec-Fetch-Dest：
     *   document / iframe / frame / 空（老内核、顶层导航）→ 用户点开 → 给预览页
     *   style / script / image / font / audio / video / empty → 子资源 → 原样返回
     */
    static boolean wantsPreview(Map<String, String> h) {
        if (h == null) return true;      // 没有头信息（单测 / 老调用）：按「点开看」处理
        String dest = h.get("sec-fetch-dest");
        if (dest == null) {
            // 老内核没有 Sec-Fetch-*：靠 Accept 判断，浏览器顶层导航一定带 text/html
            String acc = h.get("accept");
            if (acc == null) return true;
            acc = acc.toLowerCase(Locale.US);
            return acc.contains("text/html") || acc.contains("application/xhtml");
        }
        dest = dest.toLowerCase(Locale.US).trim();
        if (dest.length() == 0) return true;
        return dest.equals("document") || dest.equals("iframe")
                || dest.equals("frame") || dest.equals("object") || dest.equals("embed");
    }

    /** 读文本：先按 UTF-8 严格解，失败退 GBK；都失败返回 null */
    private static String readTextSmart(File f) {
        try {
            long size = f.length();
            if (size > 4L * 1024 * 1024) return "(文件太大，" + human(size) + "，不预览，点下方直链查看)";
            byte[] raw = readAll(f);
            java.nio.charset.CharsetDecoder dec = java.nio.charset.StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
            try {
                return dec.decode(java.nio.ByteBuffer.wrap(raw)).toString();
            } catch (Throwable notUtf8) {
                try {
                    return new String(raw, "GBK");
                } catch (Throwable t2) {
                    return null;
                }
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** 本机 m3u8：把分片地址改成 /fs/ 直链（系统播放器与 hls.js 都认） */
    private static void serveLocalHls(Socket s, File f) throws Exception {
        String text = readTextSmart(f);
        if (text == null) {
            send(s, 500, "text/plain", null, "read failed".getBytes("UTF-8"), null);
            return;
        }
        // 基准目录：优先按 /fs 根算相对路径；取不到根就退回"清单所在目录的相对名"
        String baseDir = "";
        try {
            File root = fsRoot(appCtx != null ? appCtx : MainActivity.current);
            baseDir = relOf(root, f.getParentFile());
            if (baseDir.equals("/") || baseDir.equals(".")) baseDir = "";
        } catch (Throwable ignored) {
            File p = f.getParentFile();
            baseDir = p == null ? "" : p.getName();
        }
        send(s, 200, "application/vnd.apple.mpegurl", null,
                rewriteLocalHls(text, baseDir).getBytes("UTF-8"), null);
    }

    /**
     * 本机 m3u8 全文改写（纯函数，便于单测）：
     *   · 相对分片 / 子清单 → /fs/<清单所在目录>/<名字>
     *   · 远端分片（http/https）原样保留
     *   · #EXT-X-KEY / #EXT-X-MAP / #EXT-X-MEDIA 的 URI= 同步改写
     */
    static String rewriteLocalHls(String text, String baseDir) {
        if (text == null) return "";
        String dir = baseDir == null ? "" : baseDir;
        if (dir.equals("/") || dir.equals(".")) dir = "";
        StringBuilder out = new StringBuilder(text.length() + 128);
        BufferedReader r = new BufferedReader(new java.io.StringReader(text));
        String line;
        try {
            while ((line = r.readLine()) != null) {
                String t = line.trim();
                if (t.length() > 0 && !t.startsWith("#")) {
                    String abs;
                    if (t.startsWith("http://") || t.startsWith("https://")) {
                        abs = t;                        // 远端分片：播放器直连
                    } else if (t.startsWith("/fs/")) {
                        abs = t;
                    } else if (t.startsWith("/")) {
                        abs = "/fs" + t;
                    } else {
                        abs = "/fs/" + (dir.length() == 0 ? "" : dir + "/") + t;
                    }
                    line = abs;
                } else if (t.startsWith("#")) {
                    // KEY / MAP / MEDIA 的 URI="xx"，不改写会解不开 AES、拉不到音轨
                    line = rewriteUriAttr(t, dir);
                }
                out.append(line).append('\n');
            }
        } catch (Throwable ignored) {
        }
        return out.toString();
    }

    /** 改写 #EXT-X-KEY:...URI="xxx" 里的相对地址 */
    private static String rewriteUriAttr(String line, String baseDir) {
        int i = line.indexOf("URI=\"");
        if (i < 0) return line;
        int a = i + 5;
        int b = line.indexOf('"', a);
        if (b < 0) return line;
        String uri = line.substring(a, b);
        if (uri.startsWith("http") || uri.startsWith("/fs")) return line;
        String abs = uri.startsWith("/") ? "/fs" + uri
                : "/fs/" + (baseDir.length() == 0 ? "" : baseDir + "/") + uri;
        return line.substring(0, a) + abs + line.substring(b);
    }

    /**
     * 媒体外壳页：视频/音频直接内嵌播放。
     *
     * 用户反馈「点击媒体文件提示用其他播放器打开，这是不对的」——
     * 以前这里只有 <video>，手机 WebView 解不了的封装（mkv / flv / ts）
     * 会直接报「无法播放」，系统就弹「用其他应用打开」。现在分三层：
     *   ① 能原生解的（mp4/webm/mp3…）：直接 <video>/<audio> 播；
     *   ② 解不了的：页面自动跳到「壳内播放器」——系统 MediaPlayer 那一套
     *      （独立播放器 /fs/ 地址本来就能播），用户不会跳出浏览器；
     *   ③ 都不行才在页面里列一条直链，仍然是页内点，不弹系统选择框。
     */
    private static String mediaPage(String rel, String lower) {
        boolean audio = isAudio(lower);
        String src = "/fs/" + enc(rel);
        // WebView 能直接解的类型：mp4 / m4v / webm / mp3 / m4a / aac / wav / ogg
        boolean nativeOk = lower.matches(".*\\.(mp4|m4v|webm|mp3|m4a|aac|wav|ogg|opus)$");
        StringBuilder b = new StringBuilder();
        b.append("<!doctype html><html><head><meta charset='utf-8'>");
        b.append("<meta name='viewport' content='width=device-width,initial-scale=1,viewport-fit=cover'>");
        b.append("<title>").append(esc(nameOfRel(rel))).append("</title>");
        b.append("<style>html,body{margin:0;height:100%;background:#000;color:#bbb;");
        b.append("font:14px/1.6 sans-serif;display:flex;flex-direction:column;}");
        b.append(".wrap{flex:1;display:flex;align-items:center;justify-content:center;min-height:0;}");
        b.append("video,audio{width:100%;max-height:100%;background:#000;}");
        b.append("audio{width:92%;}");
        b.append(".bar{padding:10px 14px;font-size:12px;color:#888;word-break:break-all;}");
        b.append(".bar a{color:#4c8dff;text-decoration:none;margin-right:12px;}");
        b.append(".tip{padding:16px;color:#ddd;text-align:center;}");
        b.append(".tip b{display:block;margin-bottom:8px;font-size:15px;color:#fff;}");
        b.append(".tip a{display:inline-block;margin:10px 6px 0;padding:9px 16px;border-radius:20px;");
        b.append("background:#2b3340;color:#fff;text-decoration:none;}");
        b.append("</style></head><body><div class='wrap'>");
        if (nativeOk) {
            if (audio) {
                b.append("<audio src='").append(src).append("' controls autoplay></audio>");
            } else {
                b.append("<video src='").append(src)
                        .append("' controls autoplay playsinline webkit-playsinline ")
                        .append("x5-playsinline preload='metadata'></video>");
            }
        } else {
            // 容器/编码 WebView 解不了：页内直接换成壳播放器，不弹系统选择框
            b.append("<div class='tip'><b>这个格式浏览器内核解不了</b>")
                    .append(esc(nameOfRel(rel)))
                    .append("<br><a id='go' href='").append(src).append("'>用内置播放器播放</a>")
                    .append("<a href='").append(src).append("' download>存到手机</a></div>");
            b.append("<script>(function(){setTimeout(function(){try{")
                    .append("if(window.vieShell&&window.vieShell.playLocal)")
                    .append("window.vieShell.playLocal('").append(esc(rel)).append("');")
                    .append("}catch(e){}},60);})();</script>");
        }
        b.append("</div><div class='bar'>")
                .append(esc(nameOfRel(rel)))
                .append(" · <a href='").append(src).append("'>直链</a>")
                .append("<a href='javascript:(function(){var m=document.querySelector(\"video,audio\");")
                .append("if(m){m.play();}else{location.href=\"").append(src).append("\";}})()'>播放</a>")
                .append("</div></body></html>");
        return b.toString();
    }

    /** 文本/代码预览页：行号 + 等宽字体 + UTF-8 声明 */
    private static String textPage(String rel, String name, String body) {
        StringBuilder b = new StringBuilder();
        b.append("<!doctype html><html><head><meta charset='utf-8'>");
        b.append("<meta name='viewport' content='width=device-width,initial-scale=1'>");
        b.append("<title>").append(esc(name)).append("</title>");
        b.append("<style>body{margin:0;background:#0d1117;color:#c9d1d9;");
        b.append("font:13px/1.55 ui-monospace,Menlo,Consolas,monospace;}");
        b.append(".hd{position:sticky;top:0;background:#161b22;border-bottom:1px solid #30363d;");
        b.append("padding:8px 12px;font:12px/1.5 sans-serif;color:#8b949e;}");
        b.append(".hd a{color:#58a6ff;text-decoration:none;margin-right:10px;}");
        b.append("pre{margin:0;padding:12px;white-space:pre-wrap;word-break:break-word;}");
        b.append("</style></head><body><div class='hd'>")
                .append(esc(name))
                .append(" · <a href='/fs/").append(enc(rel)).append("'>原文</a>")
                .append("<a href='javascript:location.reload()'>刷新</a>")
                .append("</div><pre>").append(esc(body)).append("</pre>");
        b.append("</body></html>");
        return b.toString();
    }

    private static String nameOfRel(String rel) {
        int i = rel.lastIndexOf('/');
        return i >= 0 ? rel.substring(i + 1) : rel;
    }

    /** HTML 转义（不依赖 android.text.Html，便于单测） */
    static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                case '\'': b.append("&#39;"); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }

    private static String enc(String rel) {
        try {
            StringBuilder sb = new StringBuilder();
            for (String seg : rel.split("/")) {
                if (sb.length() > 0) sb.append('/');
                sb.append(java.net.URLEncoder.encode(seg, "UTF-8").replace("+", "%20"));
            }
            return sb.toString();
        } catch (Throwable t) {
            return rel;
        }
    }

    /** 目录列表页（仿网站服务器：目录=索引页，文件=直链） */
    private static String dirListing(File root, File dir) {
        boolean noPerm = true;
        try {
            noPerm = !FileOps.hasAccess(appCtx != null ? appCtx : MainActivity.current);
        } catch (Throwable ignored) {
        }
        StringBuilder b = new StringBuilder();
        b.append("<!doctype html><html><head><meta charset='utf-8'>");
        b.append("<meta name='viewport' content='width=device-width,initial-scale=1'>");
        b.append("<title>本机文件</title><style>");
        b.append("body{background:#101418;color:#e8eaed;font:15px/1.7 sans-serif;margin:0;padding:18px;}");
        b.append("h2{font-size:17px;margin:0 0 4px;} .crumb{color:#8ab4f8;font-size:13px;margin-bottom:14px;}");
        b.append("a{color:#e8eaed;text-decoration:none;display:block;padding:9px 10px;border-radius:8px;}");
        b.append("a:active{background:#1e242b;} .dir{color:#8ab4f8;font-weight:600;}");
        b.append(".size{color:#5f6368;font-size:12px;margin-left:8px;}");
        b.append(".empty{color:#5f6368;text-align:center;padding:40px 0;}");
        b.append(".warn{background:#2a1f10;border:1px solid #6b4a17;color:#ffcf8a;border-radius:10px;");
        b.append("padding:10px 12px;font-size:13px;line-height:1.65;margin:0 0 14px;}");
        b.append(".warn a{display:inline;color:#ffb454;text-decoration:underline;padding:0;}");
        b.append("</style></head><body>");
        String rel = "";
        try {
            String rp = dir.getCanonicalPath(), rr = root.getCanonicalPath();
            rel = rp.equals(rr) ? "" : rp.substring(rr.length() + 1);
        } catch (Throwable ignored) {
        }
        b.append("<h2>📁 本机文件</h2>");
        b.append("<div class='crumb'>/shandianqiu").append(rel.length() == 0 ? ""
                : "/" + rel).append("</div>");
        if (noPerm) {
            b.append("<div class='warn'>只显示本应用自己创建的文件。");
            b.append("手机里原有的视频 / 字幕 / m3u8 被系统藏起来了 —— ");
            b.append("点这里<a href='shandianqiu://grant'>打开「所有文件访问权限」</a>，");
            b.append("授权后回来刷新本页即可看到全部文件。</div>");
        }
        // 上级目录
        if (rel.length() > 0) {
            try {
                File parent = dir.getParentFile();
                String up = parent == null
                        || parent.getCanonicalPath().equals(root.getCanonicalPath())
                        ? "" : parent.getCanonicalPath()
                        .substring(root.getCanonicalPath().length() + 1);
                b.append("<a class='dir' href='/fs/").append(enc(up))
                        .append("'>⬆️ 上级目录</a>");
            } catch (Throwable ignored) {
            }
        }
        File[] kids = dir.listFiles();
        if (kids == null || kids.length == 0) {
            b.append("<div class='empty'>这个目录是空的");
            if (noPerm) b.append("<br>（也可能是文件被系统权限挡住了，见上面的提示）");
            b.append("</div>");
        } else {
            java.util.Arrays.sort(kids, new java.util.Comparator<File>() {
                @Override public int compare(File a, File b2) {
                    if (a.isDirectory() != b2.isDirectory()) return a.isDirectory() ? -1 : 1;
                    return a.getName().compareToIgnoreCase(b2.getName());
                }
            });
            for (File k : kids) {
                // 目录和文件统一走相对根的地址，服务端好解析、也不会拼出 /p//fs/
                String href = "/fs/" + enc(relOf(root, k));
                String size = k.isDirectory() ? "" :
                        "<span class='size'>" + human(k.length()) + "</span>";
                String icon = iconOf(k);
                b.append("<a class='").append(k.isDirectory() ? "dir" : "file")
                        .append("' href='").append(href).append("'>")
                        .append(icon).append(' ')
                        .append(esc(k.getName()))
                        .append(size).append("</a>");
            }
        }
        b.append("<div class='crumb' style='margin-top:18px'>")
                .append("点文件即预览：视频/音频/图片/文本/代码。")
                .append("m3u8 清单可直接播放；整站调试把文件放这儿，")
                .append("输入 file://shandianqiu/目录/文件 访问。</div>");
        b.append("</body></html>");
        return b.toString();
    }

    /** 按扩展名给图标，一眼能分辨 */
    private static String iconOf(File f) {
        if (f.isDirectory()) return "📂";
        String n = f.getName().toLowerCase(Locale.US);
        if (n.endsWith(".m3u8") || n.endsWith(".m3u")) return "🎬";
        if (isMedia(n)) return isAudio(n) ? "🎵" : "🎬";
        if (n.matches(".*\\.(png|jpg|jpeg|gif|webp|bmp|svg)$")) return "🖼️";
        if (n.matches(".*\\.(html|htm)$")) return "🌐";
        if (n.matches(".*\\.(js|mjs|ts|css|json|xml|yml|yaml)$")) return "⚙️";
        if (isText(n)) return "📝";
        if (n.matches(".*\\.(apk|zip|rar|7z|tar|gz)$")) return "📦";
        return "📄";
    }

    private static String human(long n) {
        if (n < 1024) return n + "B";
        if (n < 1048576) return String.format(Locale.US, "%.1fK", n / 1024.0);
        if (n < 1073741824L) return String.format(Locale.US, "%.1fM", n / 1048576.0);
        return String.format(Locale.US, "%.2fG", n / 1073741824.0);
    }

    // ------------------------------------------------------------ 请求处理

    private static final class Handler implements Runnable {
        private final Socket s;

        Handler(Socket s) {
            this.s = s;
        }

        @Override public void run() {
            try {
                s.setSoTimeout(15000);
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream()));
                String line = in.readLine();
                if (line == null) {
                    s.close();
                    return;
                }
                String[] parts = line.split(" ");
                String method = parts.length > 0 ? parts[0] : "GET";
                String path = parts.length > 1 ? parts[1] : "";
                Map<String, String> headers = new HashMap<String, String>();
                String h;
                while ((h = in.readLine()) != null && h.length() > 0) {
                    int c = h.indexOf(':');
                    if (c > 0) headers.put(h.substring(0, c).toLowerCase(Locale.US),
                            h.substring(c + 1).trim());
                }

                // /fs/ 路由：本机文件直通（file://shandianqiu 的底层实现）。
                // 相对链接常带 query / hash（page.html?v=1），先剥掉再找文件，
                // 否则按 "page.html?v=1" 找文件必然 404 —— 相对链接就全断了
                if (path.startsWith("/fs/") || path.equals("/fs")) {
                    String p = path;
                    int q = p.indexOf('?');
                    if (q >= 0) p = p.substring(0, q);
                    int fg = p.indexOf('#');
                    if (fg >= 0) p = p.substring(0, fg);
                    serveFs(s, p, "GET".equals(method), headers);
                    return;
                }

                // 1.0.29：代理只服务本机文件与内置网页（/fs/），
                // 不再做「地址转发 / 分片缓存 / 离线清单」那条线。
                send(s, 404, "text/plain", null,
                        "only /fs/ is served".getBytes("UTF-8"), null);
            } catch (Throwable t) {
                try { s.close(); } catch (Throwable ignored) {}
            }
        }
    }

    // ------------------------------------------------------------ 响应

    private static void send(Socket s, int status, String type, Map<String, String> extra,
                             byte[] body, Map<String, String> ignore) throws Exception {
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(status).append(' ').append(status == 200 ? "OK" : "Error").append("\r\n");
        h.append("Content-Type: ").append(type).append("\r\n");
        h.append("Content-Length: ").append(body.length).append("\r\n");
        h.append("Access-Control-Allow-Origin: *\r\n");   // hls.js 的 XHR 要跨到代理来
        h.append("Connection: close\r\n");
        h.append("Cache-Control: no-store\r\n");
        h.append("\r\n");
        OutputStream os = s.getOutputStream();
        os.write(h.toString().getBytes("ASCII"));
        os.write(body);
        os.flush();
        s.close();
    }

    private static void sendFile(Socket s, int status, File f, long from, long len,
                                 Map<String, String> headers) throws Exception {
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(status).append(' ')
                .append(status == 200 ? "OK" : "Partial Content").append("\r\n");
        for (Map.Entry<String, String> e : headers.entrySet()) {
            h.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        }
        h.append("Content-Length: ").append(len).append("\r\n");
        h.append("Access-Control-Allow-Origin: *\r\n");
        h.append("Access-Control-Allow-Headers: Range, Origin, Content-Type\r\n");
        h.append("Connection: close\r\n");
        h.append("Cache-Control: no-store\r\n");
        h.append("\r\n");
        OutputStream os = s.getOutputStream();
        os.write(h.toString().getBytes("ASCII"));
        FileInputStream in = new FileInputStream(f);
        try {
            if (from > 0) {
                long skipped = 0;
                while (skipped < from) {
                    long n = in.skip(from - skipped);
                    if (n <= 0) break;
                    skipped += n;
                }
            }
            byte[] buf = new byte[16384];
            long left = len;
            while (left > 0) {
                int want = (int) Math.min(buf.length, left);
                int n = in.read(buf, 0, want);
                if (n <= 0) break;
                os.write(buf, 0, n);
                left -= n;
            }
            os.flush();
        } finally {
            in.close();
            s.close();
        }
    }

    // ------------------------------------------------------------ 小工具





    private static String mimeOf(String url) {
        String u = url.toLowerCase(Locale.US);
        if (u.contains(".m3u8")) return "application/vnd.apple.mpegurl";
        if (u.contains(".ts")) return "video/mp2t";
        if (u.contains(".mp4")) return "video/mp4";
        if (u.contains(".key")) return "application/octet-stream";
        // 网页子资源：类型不对浏览器会拒用（样式不生效、脚本不执行）
        if (u.endsWith(".css")) return "text/css; charset=utf-8";
        if (u.endsWith(".js") || u.endsWith(".mjs")) return "application/javascript; charset=utf-8";
        if (u.endsWith(".json")) return "application/json; charset=utf-8";
        if (u.endsWith(".svg")) return "image/svg+xml";
        if (u.matches(".*\\.(png)$")) return "image/png";
        if (u.matches(".*\\.(jpg|jpeg)$")) return "image/jpeg";
        if (u.matches(".*\\.(gif)$")) return "image/gif";
        if (u.matches(".*\\.(webp)$")) return "image/webp";
        if (u.matches(".*\\.(woff2)$")) return "font/woff2";
        if (u.matches(".*\\.(woff)$")) return "font/woff";
        if (u.matches(".*\\.(ttf)$")) return "font/ttf";
        if (u.endsWith(".xml")) return "text/xml; charset=utf-8";
        if (u.endsWith(".txt") || u.endsWith(".md")) return "text/plain; charset=utf-8";
        return "application/octet-stream";
    }

    private static byte[] readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n <= 0) break;
                off += n;
            }
            return b;
        } finally {
            in.close();
        }
    }

}
