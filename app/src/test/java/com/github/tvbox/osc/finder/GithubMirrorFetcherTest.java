package com.github.tvbox.osc.finder;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * GitHub 加速下载器的候选排序、非 GitHub 透传与 JAR 魔数校验测试。
 */
public class GithubMirrorFetcherTest {
    @After
    public void resetStore() {
        GithubAcceleratorStore.reset(null);
    }

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void candidateUrlsPutsAcceleratorsFirstWhenMirrorPreferred() {
        String raw = "https://raw.githubusercontent.com/gaotianliuyun/gao/master/jar/fan.txt";
        List<String> urls = GithubMirrorFetcher.candidateUrls(raw, true);
        assertEquals("https://ghfast.top/" + raw, urls.get(0));
        assertEquals("https://gh-proxy.org/" + raw, urls.get(1));
        assertEquals(raw, urls.get(urls.size() - 1));
    }

    @Test
    public void apiCandidateUrlsUseAcceleratorsBeforeOfficialEndpoint() {
        String api = "https://api.github.com/search/repositories?q=IPTV";
        List<String> urls = GithubMirrorFetcher.candidateUrls(api, true);
        assertEquals("https://ghfast.top/" + api, urls.get(0));
        assertEquals("https://gh-proxy.org/" + api, urls.get(1));
        assertEquals(api, urls.get(urls.size() - 1));
    }

    @Test
    public void preferHostMovesRememberedAcceleratorToFront() {
        String raw = "https://raw.githubusercontent.com/gaotianliuyun/gao/master/jar/fan.txt";
        List<String> ordered = GithubMirrorFetcher.candidateUrls(raw, true);
        List<String> preferred = GithubMirrorFetcher.preferHost(ordered, "gh-proxy.com");
        assertEquals("https://gh-proxy.com/" + raw, preferred.get(0));
        assertEquals("https://ghfast.top/" + raw, preferred.get(1));
    }

    @Test
    public void nonGithubUrlIsNeverWrapped() {
        List<String> urls = GithubMirrorFetcher.candidateUrls("https://example.com/a.jar", true);
        assertEquals(Arrays.asList("https://example.com/a.jar"), urls);
    }

    @Test
    public void savedAcceleratorOrderAndDirectFirstAreRespected() {
        String raw = "https://raw.githubusercontent.com/user/repo/main/live.m3u";
        GithubAcceleratorStore.save(null, Arrays.asList("b.example", "a.example"));
        assertEquals(Arrays.asList("https://b.example/" + raw,
                "https://a.example/" + raw, raw),
                GithubMirrorFetcher.candidateUrls(raw, true));
        assertEquals(raw, GithubMirrorFetcher.candidateUrls(raw, false).get(0));
        GithubAcceleratorStore.save(null, Collections.<String>emptyList());
        assertEquals(Collections.singletonList(raw),
                GithubMirrorFetcher.candidateUrls(raw, true));
    }

    @Test
    public void unsupportedAndInvalidApiMirrorsFallBackToOfficialWithHeaders() {
        final String api = "https://api.github.com/search/repositories?q=IPTV";
        final Map<String, String> headers = Collections.singletonMap(
                "Accept", "application/vnd.github+json");
        final List<String> attempts = new ArrayList<>();
        FinderResult result = GithubMirrorFetcher.fetchText(api, headers, 8,
                new GithubMirrorFetcher.TextRequest() {
                    @Override
                    public FinderResult get(String url, Map<String, String> actualHeaders,
                                            long timeoutMs) {
                        assertSame(headers, actualHeaders);
                        assertTrue(timeoutMs >= 1000L && timeoutMs <= 8000L);
                        attempts.add(url);
                        if (url.equals(api)) {
                            return FinderResult.ok("{\"items\":[]}");
                        }
                        switch (attempts.size()) {
                            case 1: return FinderResult.fail(404, "API unsupported");
                            case 2: return FinderResult.ok("<html>Access denied</html>");
                            case 3: return FinderResult.ok("{\"message\":\"Rate limited\"}");
                            default: return FinderResult.ok("Not a GitHub API response");
                        }
                    }
                });
        assertTrue(result.isOk());
        assertEquals("{\"items\":[]}", result.getData());
        assertEquals(5, attempts.size());
        assertEquals(api, attempts.get(4));
    }

    @Test
    public void htmlPlaylistMirrorFallsBackToRealPlaylist() {
        final String raw = "https://raw.githubusercontent.com/user/repo/main/live.m3u";
        final String playlist = "#EXTM3U\n#EXTINF:-1,CCTV1\nhttps://example.com/live.m3u8";
        final List<String> attempts = new ArrayList<>();
        FinderResult result = GithubMirrorFetcher.fetchText(raw, null, 12,
                new GithubMirrorFetcher.TextRequest() {
                    @Override
                    public FinderResult get(String url, Map<String, String> headers,
                                            long timeoutMs) {
                        attempts.add(url);
                        return FinderResult.ok(attempts.size() == 1
                                ? "\uFEFF <!DOCTYPE html><html>Unavailable</html>" : playlist);
                    }
                });
        assertTrue(result.isOk());
        assertEquals(playlist, result.getData());
        assertEquals(2, attempts.size());
    }

    @Test
    public void officialNotFoundIsReturnedAfterTryingMirrors() {
        final String raw = "https://raw.githubusercontent.com/user/repo/main/missing.m3u";
        final List<String> attempts = new ArrayList<>();
        FinderResult result = GithubMirrorFetcher.fetchText(raw, null, 8,
                new GithubMirrorFetcher.TextRequest() {
                    @Override
                    public FinderResult get(String url, Map<String, String> headers,
                                            long timeoutMs) {
                        attempts.add(url);
                        return FinderResult.fail(404, "Not found");
                    }
                });
        assertTrue(result.isNotFound());
        assertEquals(5, attempts.size());
        assertEquals(raw, attempts.get(4));
    }

    @Test
    public void looksLikeValidJarAcceptsZipAndRejectsHtmlErrorPage() throws Exception {
        File good = tempFolder.newFile("good.jar");
        try (FileOutputStream out = new FileOutputStream(good)) {
            out.write(new byte[]{0x50, 0x4B, 0x03, 0x04});
        }
        assertTrue(GithubMirrorFetcher.looksLikeValidJar(good));

        File html = tempFolder.newFile("bad.jar");
        try (FileOutputStream out = new FileOutputStream(html)) {
            out.write("<html>403 rate limit</html>".getBytes("UTF-8"));
        }
        assertFalse(GithubMirrorFetcher.looksLikeValidJar(html));
    }

    @Test
    public void extractFirstVodIdParsesJsonAndXml() {
        assertEquals("10086", FinderProbe.extractFirstVodId(
                "{\"code\":1,\"list\":[{\"vod_id\":\"10086\",\"vod_name\":\"测试\"}]}"));
        assertEquals("8899", FinderProbe.extractFirstVodId(
                "<?xml version=\"1.0\"?><rss><list><video><id>8899</id><name>片名</name></video></list></rss>"));
    }
}
