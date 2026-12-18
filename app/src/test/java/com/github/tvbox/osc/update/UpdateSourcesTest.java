package com.github.tvbox.osc.update;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * GitHub 更新加速线路、慢线切换、网络受限判定与标签的纯函数测试。
 */
public class UpdateSourcesTest {

    private static final String OFFICIAL_APK =
            "https://raw.githubusercontent.com/gitzcs/TVBoxApp-release/main/apk/TVBoxApp-1.3.0.apk";
    private static final String RELEASE_APK =
            "https://github.com/gitzcs/TVBoxApp-release/releases/download/v1.3.0/TVBoxApp.apk";

    @Test
    public void acceleratorsAreOrderedByMeasuredThroughput() {
        assertEquals(Arrays.asList(
                "https://ghfast.top/",
                "https://gh-proxy.org/",
                "https://gh-proxy.com/",
                "https://ghproxy.net/"
        ), UpdateSources.ACCELERATORS);
    }

    @Test
    public void defaultManifestTriesEveryAcceleratorBeforeOfficial() {
        List<String> lines = UpdateSources.manifestCandidates(null, null, true);
        assertEquals(UpdateSources.ACCELERATORS.size() + 1, lines.size());
        for (int i = 0; i < UpdateSources.ACCELERATORS.size(); i++) {
            assertEquals(UpdateSources.ACCELERATORS.get(i) + UpdateSources.OFFICIAL_MANIFEST, lines.get(i));
        }
        assertEquals(UpdateSources.OFFICIAL_MANIFEST, lines.get(lines.size() - 1));
        assertEquals(lines, UpdateSources.manifestCandidates("", null, true));
    }

    @Test
    public void rememberedLineMovesToFrontAndUnknownLineChangesNothing() {
        List<String> lines = UpdateSources.manifestCandidates(null, "gh-proxy.org", true);
        assertEquals("https://gh-proxy.org/" + UpdateSources.OFFICIAL_MANIFEST, lines.get(0));
        assertEquals("https://ghfast.top/" + UpdateSources.OFFICIAL_MANIFEST, lines.get(1));
        assertEquals(UpdateSources.OFFICIAL_MANIFEST, lines.get(lines.size() - 1));
        assertEquals(UpdateSources.ACCELERATORS.size() + 1, lines.size());
        assertEquals(UpdateSources.manifestCandidates(null, null, true),
                UpdateSources.manifestCandidates(null, "mirror.example", true));
    }

    @Test
    public void officialOnlyManifestLeavesOfficialAddressAlone() {
        assertEquals(Collections.singletonList(UpdateSources.OFFICIAL_MANIFEST),
                UpdateSources.manifestCandidates(null, "ghfast.top", false));
        assertEquals(Collections.singletonList(UpdateSources.OFFICIAL_MANIFEST),
                UpdateSources.manifestCandidates(
                        "https://gh-proxy.com/" + UpdateSources.OFFICIAL_MANIFEST + "," + UpdateSources.OFFICIAL_MANIFEST,
                        "ghfast.top", false));
    }

    @Test
    public void customManifestExpandsDirectGithubAndPreservesNonGithub() {
        List<String> mixed = UpdateSources.manifestCandidates(
                "https://backup.example/update.json, " + UpdateSources.OFFICIAL_MANIFEST,
                null, true);
        assertEquals(Arrays.asList(
                "https://backup.example/update.json",
                "https://ghfast.top/" + UpdateSources.OFFICIAL_MANIFEST,
                "https://gh-proxy.org/" + UpdateSources.OFFICIAL_MANIFEST,
                "https://gh-proxy.com/" + UpdateSources.OFFICIAL_MANIFEST,
                "https://ghproxy.net/" + UpdateSources.OFFICIAL_MANIFEST,
                UpdateSources.OFFICIAL_MANIFEST
        ), mixed);

        assertEquals(Collections.singletonList("https://backup.example/update.json"),
                UpdateSources.manifestCandidates("https://backup.example/update.json", null, false));
    }

    @Test
    public void publishedDownloadsKeepOrderAndDirectFilesGainAcceleratedCopies() {
        assertEquals(Arrays.asList(
                "https://gh-proxy.com/" + OFFICIAL_APK,
                "https://ghfast.top/" + OFFICIAL_APK,
                "https://gh-proxy.org/" + OFFICIAL_APK,
                "https://ghproxy.net/" + OFFICIAL_APK,
                OFFICIAL_APK
        ), UpdateSources.apkCandidates(
                Arrays.asList("https://gh-proxy.com/" + OFFICIAL_APK, OFFICIAL_APK),
                null, true));
    }

    @Test
    public void fiveUrlPublishedManifestStaysMirrorFirstAndDeduplicated() {
        List<String> published = Arrays.asList(
                "https://ghfast.top/" + OFFICIAL_APK,
                "https://gh-proxy.org/" + OFFICIAL_APK,
                "https://gh-proxy.com/" + OFFICIAL_APK,
                "https://ghproxy.net/" + OFFICIAL_APK,
                OFFICIAL_APK
        );
        List<String> lines = UpdateSources.apkCandidates(published, null, true);
        assertEquals(published, lines);
        assertEquals(Collections.singletonList(OFFICIAL_APK),
                UpdateSources.apkCandidates(published, "ghfast.top", false));
    }

    @Test
    public void releaseAssetsAreAcceleratedAndOtherHostsAreNeverWrapped() {
        assertEquals(Arrays.asList(
                "https://backup.example/releases/app.apk",
                "https://ghfast.top/" + RELEASE_APK,
                "https://gh-proxy.org/" + RELEASE_APK,
                "https://gh-proxy.com/" + RELEASE_APK,
                "https://ghproxy.net/" + RELEASE_APK,
                RELEASE_APK
        ), UpdateSources.apkCandidates(Arrays.asList("https://backup.example/releases/app.apk", RELEASE_APK),
                null, true));
    }

    @Test
    public void rememberedLineIsTriedFirstForDownloadsToo() {
        List<String> lines = UpdateSources.apkCandidates(
                Collections.singletonList(OFFICIAL_APK), "ghproxy.net", true);
        assertEquals("https://ghproxy.net/" + OFFICIAL_APK, lines.get(0));
        assertEquals("https://ghfast.top/" + OFFICIAL_APK, lines.get(1));
        assertEquals(OFFICIAL_APK, lines.get(lines.size() - 1));
        assertEquals(UpdateSources.ACCELERATORS.size() + 1, lines.size());
    }

    @Test
    public void officialOnlyDownloadsKeepDirectFilesAndNeverEmptyList() {
        assertEquals(Collections.singletonList(OFFICIAL_APK), UpdateSources.officialOnly(
                Arrays.asList("https://ghfast.top/" + OFFICIAL_APK, OFFICIAL_APK)));
        assertEquals(Collections.singletonList("https://ghfast.top/" + OFFICIAL_APK),
                UpdateSources.officialOnly(Collections.singletonList("https://ghfast.top/" + OFFICIAL_APK)));
    }

    @Test
    public void slowLineNeedsGracePeriodAndMinimumRate() {
        long rate = UpdateSources.SLOW_LINE_BYTES_PER_SECOND;
        assertFalse(UpdateSources.tooSlow(UpdateSources.SLOW_LINE_AFTER_MS - 1L, 0L));
        assertTrue(UpdateSources.tooSlow(UpdateSources.SLOW_LINE_AFTER_MS, 0L));
        assertTrue(UpdateSources.tooSlow(20_000L, rate * 20L - 1L));
        assertFalse(UpdateSources.tooSlow(20_000L, rate * 20L));
        assertFalse(UpdateSources.tooSlow(60_000L, rate * 60L));
    }

    @Test
    public void slowLineNoFasterThanEarlierOneMeansNetworkLimited() {
        assertFalse(UpdateSources.networkLimited(0L, 100L));
        assertTrue(UpdateSources.networkLimited(200L, 100L));
        assertTrue(UpdateSources.networkLimited(200L, 200L));
        assertFalse(UpdateSources.networkLimited(200L, 99L));
        assertFalse(UpdateSources.networkLimited(200L, 0L));
    }

    @Test
    public void lineLabelsNameAcceleratorHostAndOfficialService() {
        assertEquals("gh-proxy.com", UpdateSources.lineLabel("https://gh-proxy.com/" + OFFICIAL_APK));
        assertEquals("ghfast.top", UpdateSources.lineLabel("https://ghfast.top/" + OFFICIAL_APK));
        assertEquals("GitHub 官方", UpdateSources.lineLabel(OFFICIAL_APK));
        assertEquals("GitHub 官方", UpdateSources.lineLabel(RELEASE_APK));
        assertEquals("raw.githubusercontent.com", UpdateSources.host(OFFICIAL_APK));
        assertEquals("", UpdateSources.host("not a url"));
    }

    @Test
    public void wrappingNeverExceedsMaxUrlLength() {
        String prefix = "https://raw.githubusercontent.com/gitzcs/TVBoxApp-release/main/apk/";
        StringBuilder address = new StringBuilder(prefix);
        while (address.length() < 2048) {
            address.append('a');
        }
        assertEquals(Collections.singletonList(address.toString()),
                UpdateSources.apkCandidates(Collections.singletonList(address.toString()), null, true));
    }
}
