package com.github.tvbox.osc.finder;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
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
}
