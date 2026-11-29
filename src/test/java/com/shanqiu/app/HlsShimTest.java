package com.shanqiu.app;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * HLS 垫片单测（1.0.29）。
 *
 * 重点验两件事：
 *   · 带 query 的 .m3u8 能被识别成 HLS（安卓 MediaPlayer 只看地址结尾，认不出）；
 *   · 清单里的相对地址 / KEY / MAP 的 URI 全部改写成绝对地址
 *     （垫片文件落在本地，相对地址会相对到 /data/... 上，不改必然 404）。
 */
public class HlsShimTest {

    @Test
    public void queryDoesNotHideHls() {
        assertTrue(HlsShim.isHls("https://a.com/m3u8/12354/index_domain.m3u8?260203"));
        assertTrue(HlsShim.isHls("https://a.com/v/index.m3u8"));
        assertTrue(HlsShim.isHls("http://a.com/v/index.M3U?x=1"));
        assertFalse(HlsShim.isHls("https://a.com/v/video.mp4?token=1"));
        assertFalse(HlsShim.isHls("https://a.com/m3u8/index_domain.m3u8x?260203"));
    }

    @Test
    public void relativeSegmentsBecomeAbsolute() {
        String in = "#EXTM3U\n"
                + "#EXT-X-TARGETDURATION:8\n"
                + "#EXTINF:8.0,\n"
                + "0001.ts\n"
                + "#EXTINF:8.0,\n"
                + "/root/0002.ts\n"
                + "#EXTINF:8.0,\n"
                + "https://cdn.b.com/0003.ts\n";
        String out = HlsShim.absolutize(in, "https://a.com/m3u8/12354/index_domain.m3u8?260203");
        assertTrue(out.contains("https://a.com/m3u8/12354/0001.ts"));
        assertTrue(out.contains("https://a.com/root/0002.ts"));
        assertTrue(out.contains("https://cdn.b.com/0003.ts"));
        // 清单头部原样保留
        assertTrue(out.startsWith("#EXTM3U"));
    }

    @Test
    public void keyAndMapUriBecomeAbsolute() {
        String in = "#EXTM3U\n"
                + "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=0x51319530860563460037711008049562\n"
                + "#EXT-X-MAP:URI=\"init.mp4\"\n"
                + "#EXTINF:8.0,\n"
                + "0001.m4s\n";
        String out = HlsShim.absolutize(in, "https://a.com/v/index.m3u8");
        assertTrue(out.contains("URI=\"https://a.com/v/key.bin\""));
        assertTrue(out.contains("URI=\"https://a.com/v/init.mp4\""));
        // IV 不能被改坏
        assertTrue(out.contains("IV=0x51319530860563460037711008049562"));
        // 绝对地址保持原样，不重复拼
        assertTrue(out.contains("METHOD=AES-128"));
    }

    @Test
    public void absoluteUrlsAreUntouched() {
        String in = "#EXTM3U\n#EXTINF:4.0,\nhttps://cdn.b.com/a.ts?t=1\n";
        String out = HlsShim.absolutize(in, "https://a.com/v/i.m3u8");
        assertTrue(out.contains("https://cdn.b.com/a.ts?t=1"));
        assertFalse(out.contains("https://a.com/v/https"));
    }
}
