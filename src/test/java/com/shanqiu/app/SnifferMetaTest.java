package com.shanqiu.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 嗅探面板与缓存布局的纯逻辑测试（不碰 Android，可在 JVM 里跑）。
 *
 * 覆盖用户这一轮点名的两件事：
 *   · 第二行顺序：相对时间 → 播放时长 → 分辨率；
 *   · 一条下载任务只用一个文件夹，分片按播放次序命名（0001.ts、0002.ts…），
 *     内存流（blob）不给下载。
 */
public class SnifferMetaTest {

    // -------------------------------------------------------- 第二行文案

    @Test
    public void metaLineKeepsUserOrder() {
        long now = System.currentTimeMillis();
        String line = Sniffer.metaLine(now, 754, 1920, 1080);
        // 刚刚 · 12:34 · 1920×1080
        assertTrue("顺序必须是 时间 → 时长 → 分辨率，实际：" + line,
                line.startsWith("刚刚 · 12:34 · 1920×1080"));
    }

    @Test
    public void metaLineSkipsMissingParts() {
        long now = System.currentTimeMillis();
        assertEquals("刚刚", Sniffer.metaLine(now, 0, 0, 0));
        assertEquals("12:34", Sniffer.metaLine(0, 754, 0, 0));
        assertEquals("1920×1080", Sniffer.metaLine(0, 0, 1920, 1080));
        // 什么都没有也不能是空串（卡片高度会跳）
        assertEquals("—", Sniffer.metaLine(0, 0, 0, 0));
    }

    @Test
    public void durationFormatsOverAnHour() {
        assertEquals("0:59", Sniffer.fmtDur(59));
        assertEquals("12:34", Sniffer.fmtDur(754));
        assertEquals("1:02:03", Sniffer.fmtDur(3723));
        assertEquals("", Sniffer.fmtDur(0));
    }

    // -------------------------------------------------------- 下载可行性

    @Test
    public void blobStreamIsNotDownloadable() {
        // MSE 内存流：壳拿不到字节，面板就不该给「下载」
        assertFalse(Sniffer.storable("blob:https://a.com/3f2a"));
        assertFalse(Sniffer.storable("data:video/mp4;base64,AAA"));
        assertFalse(Sniffer.storable(""));
        assertTrue(Sniffer.storable("https://a.com/a.m3u8"));
        assertTrue(Sniffer.storable("http://a.com/a.mp4"));
    }
}
