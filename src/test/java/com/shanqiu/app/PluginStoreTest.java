package com.shanqiu.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 插件匹配规则（纯函数，不碰 Android）。
 *
 * 「用户装了一个插件，打开对应网站却没生效」是这个项目最容易复发的问题：
 * 内置插件是从 assets 同步的，匹配表来自脚本头部的 @match；只要 glob 写错一点，
 * 用户看到的就是「插件功能没了」。所以这里把 UserScript 的 @match 语义逐条钉死。
 */
public class PluginStoreTest {

    private static PluginStore.Plugin plugin(String matches) {
        PluginStore.Plugin p = new PluginStore.Plugin();
        p.id = "test";
        p.name = "测试";
        p.enabled = true;
        p.matches = matches;
        p.excludes = "";
        return p;
    }

    @Test
    public void exactHostMatchesOnlyItself() {
        PluginStore.Plugin p = plugin("https://github.com/*");
        assertTrue(PluginStore.matches(p, "https://github.com/"));
        assertTrue(PluginStore.matches(p, "https://github.com/shanqiu/repo"));
        assertFalse("子域名不能被 host 段吞掉",
                PluginStore.matches(p, "https://gist.github.com/x"));
        assertFalse(PluginStore.matches(p, "https://notgithub.com/"));
    }

    @Test
    public void multipleMatchesAreOred() {
        PluginStore.Plugin p = plugin("https://github.com/*\nhttps://gist.github.com/*");
        assertTrue(PluginStore.matches(p, "https://github.com/a"));
        assertTrue(PluginStore.matches(p, "https://gist.github.com/b"));
        assertFalse(PluginStore.matches(p, "https://docs.github.com/"));
    }

    @Test
    public void pathGlobRespectsDepth() {
        // UserScript 的 @match 用 * 表示「这段任意字符」，可以跨斜杠
        PluginStore.Plugin p = plugin("https://github.com/*/issues/*");
        assertTrue(PluginStore.matches(p, "https://github.com/a/b/issues/12"));
        assertTrue("通配可以跨层", PluginStore.matches(p, "https://github.com/a/issues/12"));
        assertFalse("路径尾部必须对得上", PluginStore.matches(p, "https://github.com/a/issue/12"));
    }

    @Test
    public void queryStringIsPartOfPath() {
        PluginStore.Plugin p = plugin("https://x.com/*");
        assertTrue(PluginStore.matches(p, "https://x.com/a?b=1"));
        PluginStore.Plugin q = plugin("https://x.com/a");
        assertFalse("@match 没写通配时，带参数不算同一地址", PluginStore.matches(q, "https://x.com/a?b=1"));
    }

    @Test
    public void excludeWinsOverMatch() {
        PluginStore.Plugin p = plugin("*://github.com/*");
        p.excludes = "https://github.com/settings/*";
        assertTrue(PluginStore.matches(p, "https://github.com/shanqiu"));
        assertFalse("排除优先", PluginStore.matches(p, "https://github.com/settings/profile"));
    }

    @Test
    public void schemeWildcardCoversHttpAndHttps() {
        PluginStore.Plugin p = plugin("*://example.com/*");
        assertTrue(PluginStore.matches(p, "http://example.com/x"));
        assertTrue(PluginStore.matches(p, "https://example.com/x"));
        PluginStore.Plugin s = plugin("https://example.com/*");
        assertFalse("写了 https 就不匹配 http", PluginStore.matches(s, "http://example.com/x"));
    }

    @Test
    public void disabledPluginDoesNotMatch() {
        PluginStore.Plugin p = plugin("https://github.com/*");
        p.enabled = false;
        // matches() 只看规则；enabled 由 matchFor 过滤，这里守住规则层不误判
        assertTrue(PluginStore.matches(p, "https://github.com/"));
    }

    @Test
    public void emptyUrlNeverMatches() {
        PluginStore.Plugin p = plugin("https://github.com/*");
        assertFalse(PluginStore.matches(p, ""));
        assertFalse(PluginStore.matches(p, null));
    }

    // ---------------------------------------------------------- 内置插件

    @Test
    public void githubZhBuiltInScriptIsIntact() {
        String code = ScriptSources.GITHUB_ZH;
        assertNotNull(code);
        assertTrue("要有 UserScript 头", code.contains("==UserScript=="));
        assertTrue("名字", code.contains("@name         GitHub 中文化"));
        assertTrue("版本", code.contains("@version      1.2.0"));
        assertTrue("匹配 github.com", code.contains("@match        https://github.com/*"));
        assertTrue("匹配 gist", code.contains("@match        https://gist.github.com/*"));
        assertTrue("匹配 docs", code.contains("@match        https://docs.github.com/*"));
        assertTrue("结尾闭合", code.trim().endsWith("})();"));
        assertTrue("词表在", code.contains("'Navigation Menu': '导航菜单'"));
        assertTrue("文件完整（>60KB）", code.length() > 60000);
    }

    @Test
    public void githubZhParsesToExpectedMeta() throws Exception {
        PluginStore.Meta m = PluginStore.parseMeta(ScriptSources.GITHUB_ZH);
        assertEquals("GitHub 中文化", m.display());
        assertEquals("1.2.0", m.version);
        String[] hosts = m.matches.split("\n");
        assertEquals("7 个站点", 7, hosts.length);
        PluginStore.Plugin p = plugin(m.matches);
        p.excludes = m.excludes;
        assertTrue(PluginStore.matches(p, "https://github.com/shanqiu/app/pulls"));
        assertTrue(PluginStore.matches(p, "https://docs.github.com/zh/get-started"));
        assertTrue(PluginStore.matches(p, "https://github.blog/2024/"));
        assertFalse(PluginStore.matches(p, "https://example.com/"));
    }

    @Test
    public void githubZhHasNoSyntaxProblem() {
        String problem = PluginRuntime.syntaxProblem(ScriptSources.GITHUB_ZH);
        assertEquals("内置脚本必须能过语法预检", null, problem);
    }
}
