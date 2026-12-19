package com.github.tvbox.osc.finder;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * GitHub 加速下载器的候选排序、非 GitHub 透传与 JAR 魔数校验测试。
 */
public class GithubMirrorFetcherTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void candidateUrlsPutsAcceleratorsFirstWhenMirrorPreferred() {
        String raw = "https://raw.githubusercontent.com/gaotianliuyun/gao/master/jar/fan.txt";
        List<String> urls = GithubMirrorFetcher.candidateUrls(raw, true);
        assertEquals("https://gh-proxy.org/" + raw, urls.get(0));
        assertEquals("https://gh-proxy.com/" + raw, urls.get(1));
        assertEquals(raw, urls.get(urls.size() - 1));
    }

    @Test
    public void preferHostMovesRememberedAcceleratorToFront() {
        String raw = "https://raw.githubusercontent.com/gaotianliuyun/gao/master/jar/fan.txt";
        List<String> ordered = GithubMirrorFetcher.candidateUrls(raw, true);
        List<String> preferred = GithubMirrorFetcher.preferHost(ordered, "gh-proxy.com");
        assertEquals("https://gh-proxy.com/" + raw, preferred.get(0));
        assertEquals("https://gh-proxy.org/" + raw, preferred.get(1));
    }

    @Test
    public void nonGithubUrlIsNeverWrapped() {
        List<String> urls = GithubMirrorFetcher.candidateUrls("https://example.com/a.jar", true);
        assertEquals(Arrays.asList("https://example.com/a.jar"), urls);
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
