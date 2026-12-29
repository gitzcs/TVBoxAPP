package com.github.tvbox.osc.finder;

import android.content.Context;
import android.content.ContextWrapper;

import com.github.tvbox.osc.bean.LiveChannelItem;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

import static org.junit.Assert.*;

public class LiveFavoriteStoreTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private Context context() {
        return new ContextWrapper(null) {
            @Override public File getFilesDir() { return temp.getRoot(); }
        };
    }

    private LiveChannelItem channel(String name) {
        LiveChannelItem item = new LiveChannelItem();
        item.setChannelName(name);
        item.setChannelTvgId("cctv1");
        item.setChannelUrls(new ArrayList<>(Arrays.asList(
                "https://example.com/main.m3u8", "https://example.com/backup.m3u8")));
        item.setChannelSourceNames(new ArrayList<>(Arrays.asList("主线", "备用")));
        return item;
    }

    private JsonArray channels() throws IOException {
        return JsonParser.parseString(LiveFavoriteStore.playlist(context()))
                .getAsJsonArray().get(0).getAsJsonObject().getAsJsonArray("channels");
    }

    @Test public void snapshotSurvivesRestartAndPreservesEveryPlaybackField() throws Exception {
        LiveChannelItem item = channel("央视一套");
        item.setChannelLogo("https://example.com/logo.png");
        item.setChannelEpg("https://example.com/epg.xml");
        item.setChannelUa("TVBox");
        item.setChannelOrigin("https://example.com");
        item.setChannelReferer("https://example.com/live");
        item.setChannelHeader(new HashMap<String, String>() {{ put("Authorization", "local-test-token"); }});
        item.setChannelTvgName("CCTV-1");
        item.setChannelParse(1);
        item.setChannelClick("click");
        item.setChannelFormat("hls");
        JsonObject catchup = new JsonObject();
        catchup.addProperty("source", "?start={utc}");
        item.setChannelCatchup(catchup);
        JsonObject snapshot = LiveFavoriteStore.snapshot("source-A", "第一源", item);
        LiveFavoriteStore.add(context(), snapshot);
        // 原频道对象后来发生变化，不能改变已经写入的独立快照。
        item.getChannelUrls().clear();
        catchup.addProperty("source", "changed");
        JsonObject loaded = channels().get(0).getAsJsonObject();
        assertEquals(snapshot, loaded);
        assertEquals(2, loaded.getAsJsonArray("urls").size());
        assertEquals("TVBox", loaded.getAsJsonObject("header").get("User-Agent").getAsString());
        assertEquals("https://example.com/live", loaded.getAsJsonObject("header").get("Referer").getAsString());
        assertEquals("?start={utc}", loaded.getAsJsonObject("catchup").get("source").getAsString());
        assertTrue(LiveFavoriteStore.ids(context()).contains(snapshot.get("favoriteId").getAsString()));
    }

    @Test public void identityIgnoresPositionCurrentLineAndRotatingUrls() {
        LiveChannelItem item = channel("央视一套");
        String id = LiveFavoriteStore.key("source-A", item);
        item.setSourceIndex(1);
        item.setChannelIndex(50);
        item.setChannelUrls(new ArrayList<>(Arrays.asList("https://example.com/new-token.m3u8")));
        assertEquals(id, LiveFavoriteStore.key("source-A", item));
        assertNotEquals(id, LiveFavoriteStore.key("source-B", item));
        item.setFavoriteId(id);
        assertEquals(id, LiveFavoriteStore.key(LiveFavoriteStore.URL, item));
    }

    @Test public void repeatsUpdateInPlaceWhileCrossSourceNamesRemainSeparate() throws Exception {
        LiveChannelItem item = channel("央视一套");
        LiveFavoriteStore.add(context(), LiveFavoriteStore.snapshot("A", "源A", item));
        LiveFavoriteStore.add(context(), LiveFavoriteStore.snapshot("B", "源B", item));
        item.setChannelLogo("updated-logo");
        LiveFavoriteStore.add(context(), LiveFavoriteStore.snapshot("A", "源A", item));
        assertEquals(2, channels().size());
        assertEquals("updated-logo", channels().get(0).getAsJsonObject().get("logo").getAsString());
        assertEquals("源B", channels().get(1).getAsJsonObject().get("favoriteSource").getAsString());
    }

    @Test public void removalPreservesOtherSourcesAndLastRemovalProducesValidEmptyPlaylist() throws Exception {
        LiveChannelItem item = channel("央视一套");
        LiveFavoriteStore.add(context(), LiveFavoriteStore.snapshot("A", "A", item));
        LiveFavoriteStore.add(context(), LiveFavoriteStore.snapshot("B", "B", item));
        LiveFavoriteStore.remove(context(), LiveFavoriteStore.key("A", item));
        assertEquals(1, LiveFavoriteStore.count(context()));
        assertEquals("B", channels().get(0).getAsJsonObject().get("favoriteSource").getAsString());
        LiveFavoriteStore.remove(context(), LiveFavoriteStore.key("B", item));
        assertEquals(0, channels().size());
        assertEquals(1, JsonParser.parseString(LiveFavoriteStore.playlist(context())).getAsJsonArray().size());
    }

    @Test public void favoriteSourceIsFirstEvenWhenEmptyAndNeverDuplicatedByDiscovery() throws Exception {
        LiveSourceFinder.Candidate other = new LiveSourceFinder.Candidate("另一个源", "https://example.com/live", 3, 1);
        List<LiveSourceFinder.Candidate> sources = LiveFavoriteStore.withFavoriteFirst(context(),
                Arrays.asList(other, LiveFavoriteStore.candidate(context())));
        assertEquals(2, sources.size());
        assertEquals(LiveFavoriteStore.URL, sources.get(0).getVisitUrl());
        assertEquals(0, sources.get(0).getChannels());
        assertTrue(sources.get(0).matchesUrl(LiveFavoriteStore.URL));
        assertSame(other, sources.get(1));
        assertEquals(2, LiveFavoriteStore.withFavoriteFirst(context(), sources).size());
    }

    @Test public void failedWriteKeepsPreviouslySavedFavorites() throws Exception {
        LiveChannelItem item = channel("央视一套");
        LiveFavoriteStore.add(context(), LiveFavoriteStore.snapshot("A", "A", item));
        File blocked = new File(temp.getRoot(), "live_favorites.json.tmp");
        assertTrue(blocked.mkdir());
        assertThrows(IOException.class, () -> LiveFavoriteStore.add(context(),
                LiveFavoriteStore.snapshot("B", "B", item)));
        assertEquals(1, channels().size());
        assertEquals("A", channels().get(0).getAsJsonObject().get("favoriteSource").getAsString());
    }

    @Test public void interruptedSaveRestoresCompleteOldFile() throws Exception {
        LiveFavoriteStore.add(context(), LiveFavoriteStore.snapshot("A", "A", channel("央视一套")));
        File original = new File(temp.getRoot(), "live_favorites.json");
        File backup = new File(temp.getRoot(), "live_favorites.json.bak");
        assertTrue(original.renameTo(backup));
        Files.write(original.toPath(), "[broken".getBytes(StandardCharsets.UTF_8));
        assertEquals(1, LiveFavoriteStore.count(context()));
        assertFalse(backup.exists());
    }

    @Test public void corruptedFileIsNeverOverwrittenWithNewOrEmptyData() throws Exception {
        File original = new File(temp.getRoot(), "live_favorites.json");
        Files.write(original.toPath(), "[broken".getBytes(StandardCharsets.UTF_8));
        assertThrows(IOException.class, () -> LiveFavoriteStore.add(context(),
                LiveFavoriteStore.snapshot("A", "A", channel("央视一套"))));
        assertEquals("[broken", new String(Files.readAllBytes(original.toPath()), StandardCharsets.UTF_8));
    }
}
