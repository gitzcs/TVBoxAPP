package com.github.tvbox.osc.finder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class SearchIndexScannerTest {

    @Test
    public void parsesWrappedSearchResponse() {
        String json = "{"
                + "\"code\":0,\"message\":\"ok\",\"data\":{"
                + "\"total_count\":2,\"items\":["
                + "{\"full_name\":\"owner/a\",\"default_branch\":\"master\","
                + "\"stargazers_count\":12,\"description\":\"TVBox config\"},"
                + "{\"full_name\":\"owner/b\",\"default_branch\":null,"
                + "\"stargazers_count\":\"7\",\"description\":null}"
                + "]}}";

        List<RepoScanner.Repo> repos = SearchIndexScanner.parseRepos(json, 10);

        assertEquals(2, repos.size());
        assertEquals("owner/a", repos.get(0).fullName());
        assertEquals("master", repos.get(0).branch());
        assertEquals(12, repos.get(0).stars());
        assertEquals("owner/b", repos.get(1).fullName());
        assertEquals("缺省分支应回落到 main", "main", repos.get(1).branch());
        assertEquals(7, repos.get(1).stars());
    }

    @Test
    public void acceptsUnwrappedItemsAndDeduplicates() {
        String json = "{\"items\":["
                + "{\"full_name\":\"owner/a\",\"default_branch\":\"main\"},"
                + "{\"full_name\":\"owner/a\",\"default_branch\":\"dev\"},"
                + "{\"full_name\":\"bad\"},"
                + "{\"full_name\":\"too/many/parts\"}"
                + "]}";

        List<RepoScanner.Repo> repos = SearchIndexScanner.parseRepos(json, 10);

        assertEquals(1, repos.size());
        assertEquals("owner/a", repos.get(0).fullName());
        assertEquals("main", repos.get(0).branch());
    }

    @Test
    public void respectsResultLimit() {
        String json = "{\"data\":{\"items\":["
                + "{\"full_name\":\"owner/a\"},"
                + "{\"full_name\":\"owner/b\"},"
                + "{\"full_name\":\"owner/c\"}"
                + "]}}";

        List<RepoScanner.Repo> repos = SearchIndexScanner.parseRepos(json, 2);

        assertEquals(2, repos.size());
        assertEquals("owner/a", repos.get(0).fullName());
        assertEquals("owner/b", repos.get(1).fullName());
    }

    @Test
    public void rejectsErrorAndMalformedResponses() {
        assertTrue(SearchIndexScanner.parseRepos(
                "{\"code\":403,\"message\":\"rate limited\"}", 5).isEmpty());
        assertTrue(SearchIndexScanner.parseRepos("not-json", 5).isEmpty());
        assertTrue(SearchIndexScanner.parseRepos("", 5).isEmpty());
        assertTrue(SearchIndexScanner.parseRepos("{\"data\":{}}", 0).isEmpty());
    }

    @Test
    public void buildsSearchUrlWithScopeAndPaging() {
        SourceIndex.IndexSite site = SourceIndex.parse("{"
                + "\"indexSites\":[{"
                + "\"baseUrl\":\"https://bdnb.cn/\","
                + "\"maxRepos\":8,\"perPage\":16,\"sort\":\"stars\",\"order\":\"desc\""
                + "}]}").indexSites().get(0);

        String url = SearchIndexScanner.searchUrl(site, "tvbox 接口", 8);

        assertTrue(url.startsWith("https://bdnb.cn/api/search?q=tvbox+%E6%8E%A5%E5%8F%A3"));
        assertTrue(url.contains("&sort=stars&order=desc&page=1"));
        assertTrue(url.contains("&per_page=16&scope=github"));
        assertFalse(url.contains("//api/search"));
    }

    @Test
    public void filtersOutIptvHardwareAndAppNoiseRepos() {
        assertFalse(SearchIndexScanner.isLikelyConfigRepo("youhunwl/TVAPP", "TV app list"));
        assertFalse(SearchIndexScanner.isLikelyConfigRepo("j4Uq/TVBoxOSC", "TVBox client"));
        assertFalse(SearchIndexScanner.isLikelyConfigRepo("dongyubin/IPTV", "IPTV m3u list"));
        assertFalse(SearchIndexScanner.isLikelyConfigRepo("dongyubin/IPTV", "IPTV 直播源 点播汇总"));
        assertFalse(SearchIndexScanner.isLikelyConfigRepo("qirenzhidao/tvbox18", "tvbox 18+ 接口"));
        assertFalse(SearchIndexScanner.isLikelyConfigRepo("ilyakurdyukov/rk3528-tvbox", "Linux kernel"));
        assertFalse(SearchIndexScanner.isLikelyConfigRepo("hoyittvggfh45/fanren-apk-plugins", "APK plugins"));

        assertTrue(SearchIndexScanner.isLikelyConfigRepo("qist/tvbox", "tvbox config"));
        assertTrue(SearchIndexScanner.isLikelyConfigRepo("2hacc/TVBox", "tvbox 接口"));
        assertTrue(SearchIndexScanner.isLikelyConfigRepo("Zhou-Li-Bin/Tvbox-QingNing", "TVBox 接口"));
        assertTrue(SearchIndexScanner.isLikelyConfigRepo("Dong-learn9/TVBox-zyjk", "资源接口"));
        assertTrue(SearchIndexScanner.isLikelyConfigRepo("Lightconer/tvbox-ysc-config", "tvbox config"));
    }

    @Test
    public void filterQualityReposPrefersHigherStarsAndDedupsTemplateForks() {
        List<RepoScanner.Repo> input = java.util.Arrays.asList(
                new RepoScanner.Repo("oiybu/tvbox-ysc-config", "main", 1, "tvbox"),
                new RepoScanner.Repo("Lightconer/tvbox-ysc-config", "main", 781, "tvbox"),
                new RepoScanner.Repo("dongyubin/IPTV", "main", 4795, "IPTV"),
                new RepoScanner.Repo("2hacc/TVBox", "main", 5968, "tvbox 接口"),
                new RepoScanner.Repo("cluntop/tvbox", "master", 815, "tvbox")
        );
        List<RepoScanner.Repo> filtered = SearchIndexScanner.filterQualityRepos(input, 5);
        assertEquals(3, filtered.size());
        assertEquals("2hacc/TVBox", filtered.get(0).fullName());
        assertEquals("cluntop/tvbox", filtered.get(1).fullName());
        assertEquals("Lightconer/tvbox-ysc-config", filtered.get(2).fullName());
    }

    @Test
    public void liveIndexFilterKeepsIptvAndRejectsClientAndFirmware() {
        assertTrue(SearchIndexScanner.isLikelyLiveRepo(
                "vbskycn/iptv", "中国 IPv4 IPTV 直播源"));
        assertTrue(SearchIndexScanner.isLikelyLiveRepo(
                "best-fan/iptv-sources", "CCTV m3u8 playlist"));
        assertFalse(SearchIndexScanner.isLikelyLiveRepo(
                "HTWMedia/HTV", "Free IPTV live TV player for Android"));
        assertFalse(SearchIndexScanner.isLikelyLiveRepo(
                "vendor/rk3588-iptv", "Linux kernel firmware"));
        assertFalse(SearchIndexScanner.isLikelyLiveRepo(
                "qist/tvbox", "TVBox config"));
    }
}
