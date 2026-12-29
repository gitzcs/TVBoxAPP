package com.github.tvbox.osc.finder;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * GitHub 加速镜像候选地址的生成规则（配置探测、JAR 下载与更新共用）。
 */
public class SourceFinderMirrorTest {

    @Test
    public void rawGithubUrlWithMd5_skipsJsdelivrAndKeepsPrefixAccelerators() {
        List<String> mirrors = SourceFinder.mirrorsFor(
                "https://raw.githubusercontent.com/qist/tvbox/master/jar/custom_spider.jar;md5;abc");
        assertEquals(4, mirrors.size());
        assertEquals("https://ghfast.top/https://raw.githubusercontent.com/qist/tvbox/master/jar/custom_spider.jar;md5;abc",
                mirrors.get(0));
        assertEquals("https://gh-proxy.org/https://raw.githubusercontent.com/qist/tvbox/master/jar/custom_spider.jar;md5;abc",
                mirrors.get(1));
        assertEquals("https://gh-proxy.com/https://raw.githubusercontent.com/qist/tvbox/master/jar/custom_spider.jar;md5;abc",
                mirrors.get(2));
        assertEquals("https://ghproxy.net/https://raw.githubusercontent.com/qist/tvbox/master/jar/custom_spider.jar;md5;abc",
                mirrors.get(3));
    }

    @Test
    public void rawGithubJsonUrl_includesPrefixAcceleratorsAndJsdelivr() {
        List<String> mirrors = SourceFinder.mirrorsFor(
                "https://raw.githubusercontent.com/qist/tvbox/master/jsm.json");
        assertEquals(4, mirrors.size());
        assertEquals("https://ghfast.top/https://raw.githubusercontent.com/qist/tvbox/master/jsm.json",
                mirrors.get(0));
        assertEquals("https://gh-proxy.org/https://raw.githubusercontent.com/qist/tvbox/master/jsm.json",
                mirrors.get(1));
        assertEquals("https://gh-proxy.com/https://raw.githubusercontent.com/qist/tvbox/master/jsm.json",
                mirrors.get(2));
        assertEquals("https://ghproxy.net/https://raw.githubusercontent.com/qist/tvbox/master/jsm.json",
                mirrors.get(3));
    }

    @Test
    public void webRawAndBlobUrls_getMirrors() {
        List<String> rawMirrors = SourceFinder.mirrorsFor(
                "https://github.com/qist/tvbox/raw/master/jsm.json");
        assertEquals("https://ghfast.top/https://raw.githubusercontent.com/qist/tvbox/master/jsm.json",
                rawMirrors.get(0));

        List<String> blobMirrors = SourceFinder.mirrorsFor(
                "https://github.com/qist/tvbox/blob/master/jsm.json");
        assertEquals("https://ghfast.top/https://raw.githubusercontent.com/qist/tvbox/master/jsm.json",
                blobMirrors.get(0));
    }

    @Test
    public void githubReleaseAsset_getsPrefixAccelerators() {
        String release = "https://github.com/gitzcs/TVBoxApp-release/releases/download/v1.3.0/app.apk";
        List<String> mirrors = SourceFinder.mirrorsFor(release);
        assertEquals(4, mirrors.size());
        assertEquals("https://ghfast.top/" + release, mirrors.get(0));
        assertEquals("https://gh-proxy.org/" + release, mirrors.get(1));
        assertEquals("https://gh-proxy.com/" + release, mirrors.get(2));
        assertEquals("https://ghproxy.net/" + release, mirrors.get(3));
    }

    @Test
    public void githubApiUrl_getsPrefixAcceleratorsWithoutJsdelivr() {
        String api = "https://api.github.com/search/repositories?q=IPTV";
        List<String> mirrors = SourceFinder.mirrorsFor(api);
        assertEquals(4, mirrors.size());
        assertEquals("https://ghfast.top/" + api, mirrors.get(0));
        assertEquals("https://gh-proxy.org/" + api, mirrors.get(1));
        assertEquals("https://gh-proxy.com/" + api, mirrors.get(2));
        assertEquals("https://ghproxy.net/" + api, mirrors.get(3));
        assertFalse(mirrors.contains("https://cdn.jsdelivr.net/" + api));
    }

    @Test
    public void customAcceleratorsAreSharedByVodAndLiveUrls() {
        List<String> custom = java.util.Arrays.asList(
                "https://a.example/", "https://b.example/");
        List<String> raw = SourceFinder.mirrorsFor(
                "https://raw.githubusercontent.com/best-fan/iptv-sources/master/cn_all.m3u8",
                custom);
        assertEquals("https://a.example/https://raw.githubusercontent.com/best-fan/iptv-sources/master/cn_all.m3u8",
                raw.get(0));
        assertEquals(2, raw.size());

        List<String> api = SourceFinder.mirrorsFor(
                "https://api.github.com/search/repositories?q=IPTV", custom);
        assertEquals(2, api.size());
        assertEquals("https://b.example/https://api.github.com/search/repositories?q=IPTV",
                api.get(1));
    }

    @Test
    public void nonGithubUrl_hasNoMirror() {
        assertTrue(SourceFinder.mirrorsFor("https://raw.giteeusercontent.com/gaoops404/tvbox-config/raw/main/tvbox.json").isEmpty());
        assertTrue(SourceFinder.mirrorsFor("http://tv.nxog.top/m/jar.php?id=ou").isEmpty());
    }

    @Test
    public void nullOrEmpty_hasNoMirror() {
        assertTrue(SourceFinder.mirrorsFor(null).isEmpty());
        assertTrue(SourceFinder.mirrorsFor("  ").isEmpty());
    }

    @Test
    public void noDuplicateMirrors() {
        List<String> mirrors = SourceFinder.mirrorsFor(
                "https://raw.githubusercontent.com/a/b/main/c.json");
        assertEquals(mirrors.size(), new java.util.HashSet<String>(mirrors).size());
        assertFalse(mirrors.contains("https://raw.gitmirror.com/a/b/main/c.json"));
    }
}
