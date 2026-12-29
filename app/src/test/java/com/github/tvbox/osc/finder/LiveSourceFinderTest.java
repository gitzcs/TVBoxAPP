package com.github.tvbox.osc.finder;

import com.github.tvbox.osc.util.live.TxtSubscribe;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LiveSourceFinderTest {
    @Test
    public void m3uWithChannelsIsAccepted() {
        String content = "#EXTM3U\n#EXTINF:-1,测试频道\nhttps://example.com/live.m3u8\n";
        assertEquals(1, LiveSourceFinder.countChannels(content));
    }

    @Test
    public void txtWithChannelsIsAccepted() {
        String content = "央视,#genre#\nCCTV1,https://example.com/1.m3u8#https://example.com/2.m3u8\n";
        assertEquals(2, LiveSourceFinder.countChannels(content));
    }

    @Test
    public void htmlAndEmptyContentAreRejected() {
        assertEquals(0, LiveSourceFinder.countChannels("<html><body>login</body></html>"));
        assertEquals(0, LiveSourceFinder.countChannels(""));
    }

    @Test
    public void indexKeepsIndependentLiveEntries() {
        LiveSourceIndex index = LiveSourceIndex.parse(
                "{\"sources\":[{\"name\":\"直播\",\"url\":\"https://example.com/a.m3u\"}]}");
        assertEquals(1, index.getSources().size());
        assertEquals("https://example.com/a.m3u", index.getSources().get(0).getUrl());
        assertTrue(LiveSourceStore.isLocal("live://1.m3u"));
    }

    @Test
    public void builtInIndexStartsWithMainlandCctvProvinceSources() {
        LiveSourceIndex index = LiveSourceIndex.parse(
                "{\"sources\":["
                        + "{\"name\":\"大陆\",\"url\":\"https://example.com/cn.m3u\"},"
                        + "{\"name\":\"全球\",\"url\":\"https://example.com/global.m3u\"}]}");
        assertEquals("https://example.com/cn.m3u", index.getSources().get(0).getUrl());
        assertEquals("https://example.com/global.m3u", index.getSources().get(1).getUrl());
    }

    @Test
    public void jsonLivesContentCountsNestedChannelAddresses() {
        String content = "{\"lives\":[{\"group\":\"央视\",\"channels\":[{"
                + "\"name\":\"CCTV-1\",\"urls\":[\"https://example.com/1.m3u8\"]}]}]}";
        assertEquals(1, LiveSourceFinder.countChannels(content));
    }

    @Test
    public void localPlaylistSummaryNeedsNoNetwork() {
        String content = "{\"lives\":["
                + "{\"group\":\"央视频道\",\"channels\":[{"
                + "\"name\":\"CCTV-1\",\"urls\":[\"https://example.com/1.m3u8\"]}]},"
                + "{\"group\":\"卫视频道\",\"channels\":[{"
                + "\"name\":\"湖南卫视\",\"urls\":[\"https://example.com/2.m3u8\"]}]},"
                + "{\"group\":\"USA\",\"channels\":[{"
                + "\"name\":\"CNN\",\"urls\":[\"https://example.com/3.m3u8\"]}]}]}";
        LiveSourceFinder.PlaylistSummary summary =
                LiveSourceFinder.summarizePlaylist(content);
        assertEquals(3, summary.getChannels());
        assertEquals(2, summary.getMainlandChannels());
        assertEquals(2, summary.getPreferredChannels());
    }

    @Test
    public void savedCandidateUsesLocalPlaylistWithoutValidation() {
        LiveSourceFinder.Candidate saved = LiveSourceFinder.Candidate.saved(
                "大陆源", "https://example.com/source.m3u", "live://abc.m3u",
                56, 56, 56, 53, 123L);
        assertTrue(saved.isSaved());
        assertEquals("live://abc.m3u", saved.getVisitUrl());
        assertEquals(53, saved.getPreferredChannels());
    }

    @Test
    public void currentSourceFollowsBothLocalAndRemoteSettings() {
        String firstUrl = "https://example.com/first.m3u";
        String secondUrl = "https://example.com/second.m3u";
        LiveSourceFinder.Candidate first = LiveSourceFinder.Candidate.saved(
                "第一", firstUrl, LiveSourceStore.urlFor(firstUrl), 5, 5, 5, 5, 1L);
        LiveSourceFinder.Candidate second = LiveSourceFinder.Candidate.saved(
                "第二", secondUrl, LiveSourceStore.urlFor(secondUrl), 5, 5, 5, 5, 2L);

        assertTrue(first.matchesUrl(LiveSourceStore.urlFor(firstUrl)));
        assertFalse(second.matchesUrl(LiveSourceStore.urlFor(firstUrl)));
        assertTrue(second.matchesUrl("  " + secondUrl + "  "));
        assertFalse(first.matchesUrl(secondUrl));
        assertFalse(first.matchesUrl(null));
        assertFalse(first.matchesUrl(""));
    }

    @Test
    public void discoveredCandidateMatchesItsSavedPlaylist() {
        String url = "https://example.com/live.m3u";
        LiveSourceFinder.Candidate candidate =
                new LiveSourceFinder.Candidate("新源", url, 20, 10);
        assertTrue(candidate.matchesUrl(url));
        assertTrue(candidate.matchesUrl(LiveSourceStore.urlFor(url)));
        assertFalse(candidate.matchesUrl("live://other.m3u"));
    }

    @Test
    public void candidateWithReachableStreamIsPreferredOverLargeDeadList() {
        LiveSourceFinder.Candidate playable =
                new LiveSourceFinder.Candidate("可用", "https://a", 20, 2);
        LiveSourceFinder.Candidate largeDead =
                new LiveSourceFinder.Candidate("失效大表", "https://b", 2000, 0);
        java.util.List<LiveSourceFinder.Candidate> list = new java.util.ArrayList<>();
        list.add(largeDead);
        list.add(playable);
        java.util.Collections.sort(list, new java.util.Comparator<LiveSourceFinder.Candidate>() {
            @Override
            public int compare(LiveSourceFinder.Candidate a, LiveSourceFinder.Candidate b) {
                return LiveSourceFinder.compareCandidates(a, b);
            }
        });
        assertEquals("可用", list.get(0).getName());
    }

    @Test
    public void workingMainlandCandidateIsPreferredOverGlobalCandidate() {
        LiveSourceFinder.Candidate mainland = new LiveSourceFinder.Candidate(
                "大陆央视卫视", "https://cn", 120, 10, 1, 60, 50, 10);
        LiveSourceFinder.Candidate global = new LiveSourceFinder.Candidate(
                "全球源", "https://global", 2200, 16, 0, 0, 0, 0);
        assertTrue(LiveSourceFinder.compareCandidates(mainland, global) < 0);
    }

    @Test
    public void sourceIndexBreaksEqualCandidateTie() {
        LiveSourceFinder.Candidate first = new LiveSourceFinder.Candidate(
                "第一", "https://a", 40, 8, 0, 30, 25, 8);
        LiveSourceFinder.Candidate second = new LiveSourceFinder.Candidate(
                "第二", "https://b", 40, 8, 1, 30, 25, 8);
        assertTrue(LiveSourceFinder.compareCandidates(first, second) < 0);
    }

    @Test
    public void channelTierRecognizesCctvProvinceAndGlobalChannels() {
        assertEquals(3, LiveSourceFinder.channelTier(
                "CCTV-1 (1080p)", "央视频道", "CCTV1.cn"));
        assertEquals(2, LiveSourceFinder.channelTier(
                "湖南卫视高清", "卫视频道", ""));
        assertEquals(2, LiveSourceFinder.channelTier(
                "东方卫视", TxtSubscribe.DEFAULT_GROUP_NAME, ""));
        assertEquals(1, LiveSourceFinder.channelTier(
                "长沙新闻综合", "湖南台", ""));
        assertEquals(0, LiveSourceFinder.channelTier(
                "凤凰卫视", "港澳台", ""));
        assertEquals(0, LiveSourceFinder.channelTier(
                "CNN International", "USA", "CNN.us"));
    }

    @Test
    public void channelKeyNormalizesQualityAndCctvAliases() {
        assertEquals("CCTV1", LiveSourceFinder.normalizeChannelKey("CCTV-1 (1080p)"));
        assertEquals("CCTV1", LiveSourceFinder.normalizeChannelKey("CCTV1 综合"));
        assertEquals("CCTV5+", LiveSourceFinder.normalizeChannelKey("CCTV-5+ 高清"));
        assertEquals("北京卫视", LiveSourceFinder.normalizeChannelKey("BRTV 北京卫视"));
    }
}
