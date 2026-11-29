package com.shanqiu.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 聚合框架的契约测试。
 *
 * 这一版只留了骨架（数据结构 + 模板解析 + 搜索合并），但契约要先钉死：
 * 插件作者现在就能按这个写，壳升级后不用改插件。
 * 动作（home / detail / search）还没接，所以这里明确断言它们返回 null ——
 * 「未启用」必须是明确的 null，不能是空列表假装成功。
 */
public class AggregatorTest {

    @Test
    public void navTreeParsesThreeLevels() {
        Aggregator.Nav n = Aggregator.parseNav("电影>动作片>2026");
        assertNotNull(n);
        assertEquals("电影", n.title);
        assertEquals(1, n.children.size());
        assertEquals("动作片", n.children.get(0).title);
        assertEquals("2026", n.children.get(0).children.get(0).title);
    }

    @Test
    public void navKeepsLeafUrl() {
        Aggregator.Nav n = Aggregator.parseNav("剧集>美剧 url=https://a.com/tv/us");
        assertNotNull(n);
        assertEquals("剧集", n.title);
        Aggregator.Nav leaf = n.children.get(0);
        assertEquals("美剧", leaf.title);
        assertEquals("https://a.com/tv/us", leaf.url);
        assertTrue(leaf.children.isEmpty());
    }

    @Test
    public void navIgnoresEmptySegments() {
        Aggregator.Nav n = Aggregator.parseNav("电影 >> 科幻 >");
        assertNotNull(n);
        assertEquals("电影", n.title);
        assertEquals("科幻", n.children.get(0).title);
        assertNull(Aggregator.parseNav("   "));
    }

    @Test
    public void searchMergeDedupesAcrossSites() {
        Aggregator.Item a = item("流浪地球 2", 8.1, "https://a.com/1");
        Aggregator.Item b = item("流浪地球2", 9.0, "https://b.com/2");   // 只差空格
        Aggregator.Item c = item("满江红", 7.2, "https://a.com/3");
        List<List<Aggregator.Item>> groups = new ArrayList<List<Aggregator.Item>>();
        groups.add(Arrays.asList(a, c));
        groups.add(Arrays.asList(b));

        List<Aggregator.Item> out = Aggregator.merge(groups);
        assertEquals(2, out.size());
        // 同一部片：留评分高的那条（b 的 9.0）
        assertEquals("流浪地球2", out.get(0).title);
        assertEquals(9.0, out.get(0).score, 0.001);
    }

    @Test
    public void mergePrefersTitleWithMoreSites() {
        Aggregator.Item only = item("冷门片", 9.9, "https://a.com/x");
        Aggregator.Item hot1 = item("热门剧", 6.0, "https://a.com/y");
        Aggregator.Item hot2 = item("热门剧", 6.0, "https://b.com/y");
        List<List<Aggregator.Item>> groups = new ArrayList<List<Aggregator.Item>>();
        groups.add(Arrays.asList(only, hot1));
        groups.add(Arrays.asList(hot2));
        List<Aggregator.Item> out = Aggregator.merge(groups);
        assertEquals("两个站都有的排前面", "热门剧", out.get(0).title);
    }

    @Test
    public void mergeToleratesGarbage() {
        assertTrue(Aggregator.merge(null).isEmpty());
        List<List<Aggregator.Item>> groups = new ArrayList<List<Aggregator.Item>>();
        groups.add(null);
        groups.add(Arrays.asList(null, item("", 5, ""), item(null, 0, "")));
        assertTrue("空标题不该被当成一条结果", Aggregator.merge(groups).isEmpty());
    }

    @Test
    public void normHandlesFullWidthAndCase() {
        assertEquals("abc123", Aggregator.norm(" ＡＢＣ 123 "));
        assertEquals("流浪地球", Aggregator.norm("流浪 地球"));
    }

    @Test
    public void actionsAreHonestAboutBeingUnfinished() {
        Aggregator.Site s = new Aggregator.Site();
        s.name = "示例站";
        assertNull("首页采集这一版没接，必须明确返回 null", Aggregator.home(null, s));
        assertNull(Aggregator.detail(null, s, "https://a.com/v/1"));
        assertNull(Aggregator.search(null, "关键词"));
        assertEquals(Aggregator.CAP_META, Aggregator.capability());
    }

    @Test
    public void siteTemplateParsesFromMeta() {
        String code = "// ==UserScript==\n"
                + "// @name        demo\n"
                + "// @match       https://a.com/*\n"
                + "// @site-name   示例影视\n"
                + "// @site-logo   https://a.com/logo.png\n"
                + "// @site-desc   高清在线\n"
                + "// @nav         电影>动作\n"
                + "// @nav         剧集>美剧\n"
                + "// ==/UserScript==\n";
        PluginStore.Meta m = PluginStore.parseMeta(code);
        assertEquals("示例影视", m.siteName);
        assertEquals("https://a.com/logo.png", m.siteLogo);
        assertEquals("高清在线", m.siteDesc);
        assertEquals(2, m.nav.split("\n").length);
    }

    private static Aggregator.Item item(String title, double score, String url) {
        Aggregator.Item it = new Aggregator.Item();
        it.title = title;
        it.score = score;
        it.url = url;
        return it;
    }
}
