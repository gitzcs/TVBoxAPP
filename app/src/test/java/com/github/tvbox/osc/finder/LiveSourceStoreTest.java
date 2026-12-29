package com.github.tvbox.osc.finder;

import android.content.Context;
import android.content.ContextWrapper;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class LiveSourceStoreTest {
    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private Context context() {
        return new ContextWrapper(null) {
            @Override
            public File getFilesDir() {
                return temp.getRoot();
            }
        };
    }

    private String playlist(String name) {
        return "[{\"group\":\"央视卫视\",\"channels\":[{\"name\":\"" + name
                + "\",\"urls\":[\"https://example.com/live.m3u8\"]}]}]";
    }

    @Test
    public void savesAllVerifiedSourcesForOfflineReloadWithoutApplyingThem() {
        String firstUrl = "https://example.com/first.m3u";
        String secondUrl = "https://example.com/second.m3u";
        LiveSourceStore.SavedSource first = LiveSourceStore.saveVerified(
                context(), "第一源", firstUrl, playlist("CCTV1"));
        LiveSourceStore.SavedSource second = LiveSourceStore.saveVerified(
                context(), "第二源", secondUrl, playlist("湖南卫视"));
        assertNotNull(first);
        assertNotNull(second);

        // 新建 Context 从磁盘加载，已保存列表和正文不依赖查找页面或联网状态。
        List<LiveSourceStore.SavedSource> loaded = LiveSourceStore.listSaved(context());
        assertEquals(2, loaded.size());
        assertEquals(playlist("CCTV1"), LiveSourceStore.read(context(), first.getLocalUrl()));
        assertEquals(playlist("湖南卫视"), LiveSourceStore.read(context(), second.getLocalUrl()));
        assertEquals("第二源", loaded.get(0).getName());
        assertEquals(1, loaded.get(0).getVerifiedStreams());
        assertEquals(1, loaded.get(0).getPreferredChannels());
        assertTrue(loaded.get(0).toCandidate().isSaved());
    }

    @Test
    public void repeatedDiscoveryUpdatesOneSourceAndPreservesOtherSources() {
        String url = "https://example.com/first.m3u";
        LiveSourceStore.saveVerified(context(), "原名称", url, playlist("CCTV1"));
        LiveSourceStore.saveVerified(context(), "另一源",
                "https://example.com/other.m3u", playlist("东方卫视"));
        LiveSourceStore.saveVerified(context(), "更新名称", url, playlist("CCTV13"));

        List<LiveSourceStore.SavedSource> loaded = LiveSourceStore.listSaved(context());
        assertEquals(2, loaded.size());
        assertEquals("更新名称", loaded.get(0).getName());
        assertEquals(playlist("CCTV13"),
                LiveSourceStore.read(context(), LiveSourceStore.urlFor(url)));
        assertEquals("另一源", loaded.get(1).getName());
    }

    @Test
    public void failedDiscoveryKeepsPreviousPlaylistAndIndex() {
        String url = "https://example.com/first.m3u";
        LiveSourceStore.saveVerified(context(), "原源", url, playlist("CCTV1"));
        assertNull(LiveSourceStore.saveVerified(context(), "失败结果", url, null));
        assertNull(LiveSourceStore.saveVerified(context(), "失败结果", url, "<html>error</html>"));
        assertNull(LiveSourceStore.saveVerified(context(), "失败结果", url, "[]"));
        assertNull(LiveSourceStore.saveVerified(context(), "非法地址",
                "file:///test.m3u", playlist("CCTV1")));
        assertEquals(1, LiveSourceStore.listSaved(context()).size());
        assertEquals("原源", LiveSourceStore.listSaved(context()).get(0).getName());
        assertEquals(playlist("CCTV1"),
                LiveSourceStore.read(context(), LiveSourceStore.urlFor(url)));
    }

    @Test
    public void writeFailureIsNotReportedAsSaved() throws Exception {
        assertTrue(new File(temp.getRoot(), "finder").createNewFile());
        assertNull(LiveSourceStore.saveVerified(context(), "源",
                "https://example.com/live.m3u", playlist("CCTV1")));
    }
}
